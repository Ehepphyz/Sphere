package com.sphere.core.commands.components.sedit;

import com.sphere.core.commands.components.editor.EditorTheme;
import com.sphere.core.commands.components.g4editor.Icons;
import com.sphere.core.commands.components.g4editor.SphereCreo;
import com.sphere.core.commands.components.sedit.TexCheck.Level;
import com.sphere.fonts.FontLoader;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import javax.swing.BorderFactory;
import javax.swing.Icon;
import javax.swing.JComponent;
import javax.swing.JMenuItem;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;

/** The smaller parts of the window: the tabs of the documents, what stands below the text, the status cells, the gallery. */
final class SeditParts {

    private SeditParts() {
    }

    private static void cross(Graphics2D g, Rectangle r, Color c) {
        g.setColor(c);
        g.setStroke(SphereCreo.stroke(1.3f));
        final int x = r.x + r.width / 2, y = r.y + r.height / 2;
        g.drawLine(x - 3, y - 3, x + 3, y + 3);
        g.drawLine(x - 3, y + 3, x + 3, y - 3);
    }

    // ------------------------------------------------------------------
    // Tabs
    // ------------------------------------------------------------------

    /** A row of tabs: what each stands for is its owner's. */
    static final class Tabs<T> extends JComponent {
        private static final long serialVersionUID = 1L;

        interface Host<T> {
            List<T> all();

            T chosen();

            String name(T t);

            Icon icon(T t);

            boolean dirty(T t);

            String tip(T t);

            void choose(T t);

            void close(T t);

            void menu(T t, int x, int y);

            /** The + at the end was pressed. */
            void more(int x, int y);

            /** A tab was dragged to another place. */
            void move(T t, int to);
        }

        private record Box<T>(T of, Rectangle all, Rectangle cross) {
        }

        private final transient Host<T> host;
        private final boolean plus;
        private final transient List<Box<T>> boxes = new ArrayList<>();
        private Rectangle more = new Rectangle();
        private transient T hot;
        private boolean hotCross, hotMore;

        Tabs(Host<T> host, boolean plus) {
            this.host = host;
            this.plus = plus;
            setOpaque(true);
            final MouseAdapter m = new MouseAdapter() {
                private T held;

                @Override
                public void mousePressed(MouseEvent e) {
                    if (more.contains(e.getPoint())) {
                        host.more(more.x, more.y + more.height);
                        return;
                    }
                    final Box<T> b = at(e.getPoint());
                    if (b == null) {
                        return;
                    }
                    if (SwingUtilities.isRightMouseButton(e)) {
                        host.menu(b.of, e.getX(), e.getY());
                    } else if (SwingUtilities.isMiddleMouseButton(e) || b.cross.contains(e.getPoint())) {
                        host.close(b.of);
                    } else {
                        held = b.of;
                        host.choose(b.of);
                    }
                }

                @Override
                public void mouseDragged(MouseEvent e) {
                    final Box<T> b = at(e.getPoint());
                    if (held != null && b != null && b.of != held) {
                        final int from = host.all().indexOf(held), to = host.all().indexOf(b.of);
                        // past the middle only: two tabs of different widths would change places without end
                        if (from >= 0 && (to > from ? e.getX() > b.all.x + b.all.width / 2 : e.getX() < b.all.x + b.all.width / 2)) {
                            host.move(held, to);
                            repaint();
                        }
                    }
                }

                @Override
                public void mouseReleased(MouseEvent e) {
                    held = null;
                }

                @Override
                public void mouseMoved(MouseEvent e) {
                    final Box<T> b = at(e.getPoint());
                    hot = b == null ? null : b.of;
                    hotCross = b != null && b.cross.contains(e.getPoint());
                    hotMore = more.contains(e.getPoint());
                    repaint();
                }

                @Override
                public void mouseExited(MouseEvent e) {
                    hot = null;
                    hotMore = false;
                    repaint();
                }
            };
            addMouseListener(m);
            addMouseMotionListener(m);
            // the tip is asked where the mouse is: set to null between two tabs, it took the row off the tips
            // until the mouse had left it
            javax.swing.ToolTipManager.sharedInstance().registerComponent(this);
        }

        @Override
        public String getToolTipText(MouseEvent e) {
            if (more.contains(e.getPoint())) {
                return "New document";
            }
            final Box<T> b = at(e.getPoint());
            return b == null ? null : b.cross.contains(e.getPoint()) ? "Close" : host.tip(b.of);
        }

        private Box<T> at(Point p) {
            for (Box<T> b : boxes) {
                if (b.all.contains(p)) {
                    return b;
                }
            }
            return null;
        }

        @Override
        public Dimension getPreferredSize() {
            return new Dimension(100, 28);
        }

        @Override
        protected void paintComponent(Graphics g0) {
            final SphereCreo.Palette p = SphereCreo.palette();
            final Graphics2D g = SphereCreo.smooth(g0);
            g.setColor(p.window());
            g.fillRect(0, 0, getWidth(), getHeight());
            boxes.clear();
            g.setFont(SphereCreo.UI);
            final FontMetrics fm = g.getFontMetrics();
            final List<T> all = host.all();
            final int room = getWidth() - (plus ? 34 : 4);
            int sum = 0;
            for (T t : all) {
                sum += fm.stringWidth(host.name(t)) + 54;
            }
            final double k = sum > room ? (double) room / sum : 1;
            int x = 2;
            for (T t : all) {
                final int w = Math.max(44, (int) ((fm.stringWidth(host.name(t)) + 54) * k));
                final Rectangle r = new Rectangle(x, 2, w, getHeight() - 2), c = new Rectangle(x + w - 20, 7, 16, 16);
                boxes.add(new Box<>(t, r, c));
                final boolean on = t == host.chosen(), over = t == hot;
                g.setColor(on ? EditorTheme.background() : over ? p.hover() : p.navHeader());
                g.fillRoundRect(r.x, r.y, r.width - 2, r.height + 6, 8, 8);
                if (on) {
                    g.setColor(p.accent());
                    g.fillRect(r.x + 4, r.y, r.width - 10, 2);
                }
                final Icon i = host.icon(t);
                if (i != null && w > 60) {
                    i.paintIcon(this, g, r.x + 7, r.y + 5);
                }
                final int left = r.x + (w > 60 ? 28 : 8);
                g.setFont(SphereCreo.UI);
                g.setColor(on ? EditorTheme.foreground() : p.text());
                g.drawString(SeditAssist.cut(g, host.name(t), r.x + r.width - 22 - left), left, r.y + 18);
                if (over) {
                    if (hotCross) {
                        g.setColor(p.press());
                        g.fillRoundRect(c.x, c.y, c.width, c.height, 5, 5);
                    }
                    cross(g, c, on ? EditorTheme.foreground() : p.text());
                } else if (host.dirty(t)) {
                    g.setColor(EditorTheme.link());
                    g.fillOval(c.x + 4, c.y + 4, 8, 8);
                }
                x += w;
            }
            more = plus ? new Rectangle(x + 4, 5, 22, 20) : new Rectangle();
            if (plus) {
                if (hotMore) {
                    g.setColor(p.hover());
                    g.fillRoundRect(more.x, more.y, more.width, more.height, 5, 5);
                }
                g.setColor(p.textDim());
                g.setStroke(SphereCreo.stroke(1.4f));
                g.drawLine(more.x + 6, more.y + 10, more.x + 16, more.y + 10);
                g.drawLine(more.x + 11, more.y + 5, more.x + 11, more.y + 15);
            }
            g.dispose();
        }
    }

    // ------------------------------------------------------------------
    // Below the text
    // ------------------------------------------------------------------

    /** Something to see to: what it is, where, what a click does, what mends it. */
    record Row(Level level, String words, String where, Runnable go, List<TexCheck.Fix> fixes, String code) {
    }

    /** What stands below the text: the problems, what is left to do, what LaTeX said. */
    static final class Dock extends JPanel {
        private static final long serialVersionUID = 1L;

        private final CardLayout cards = new CardLayout();
        private final JPanel pages = new JPanel(cards);
        private final transient List<String> names = List.of("Problems", "To do", "Log");
        private final Rows problems, todos;
        private final JTextArea log = new JTextArea();
        private int shown;
        private transient Runnable close = () -> {
        };

        Dock(Consumer<TexCheck.Fix> fix, BiConsumer<Row, Point> menu) {
            super(new BorderLayout());
            problems = new Rows(fix, menu, "Nothing to say against this document.");
            todos = new Rows(fix, menu, "Lines with % TODO and \\todo{...} are listed here.");
            add(new Head(), BorderLayout.NORTH);
            pages.add(scrolled(problems), "0");
            pages.add(scrolled(todos), "1");
            log.setEditable(false);
            log.setFont(FontLoader.getTerminalFont(Font.PLAIN, 12));
            log.setBorder(BorderFactory.createEmptyBorder(4, 8, 4, 8));
            pages.add(scrolled(log), "2");
            add(pages, BorderLayout.CENTER);
            setPreferredSize(new Dimension(400, 170));
            setMinimumSize(new Dimension(60, 40));
            theme();
        }

        private static JScrollPane scrolled(JComponent c) {
            final JScrollPane s = new JScrollPane(c, JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED, JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
            s.setBorder(BorderFactory.createEmptyBorder());
            s.getVerticalScrollBar().setUnitIncrement(24);
            return s;
        }

        void theme() {
            final SphereCreo.Palette p = SphereCreo.palette();
            log.setBackground(p.navBg());
            log.setForeground(p.text());
            setBackground(p.navBg());
        }

        void onClose(Runnable r) {
            close = r;
        }

        void page(int k) {
            shown = k;
            cards.show(pages, String.valueOf(k));
            repaint();
        }

        int page() {
            return shown;
        }

        void rows(List<Row> problems, List<Row> todos) {
            this.problems.set(problems);
            this.todos.set(todos);
            repaint();
        }

        void log(String text) {
            log.setText(text);
            log.setCaretPosition(0);
        }

        private final class Head extends JComponent {
            private static final long serialVersionUID = 1L;

            private final transient List<Rectangle> boxes = new ArrayList<>();
            private Rectangle shut = new Rectangle();

            Head() {
                addMouseListener(new MouseAdapter() {
                    @Override
                    public void mousePressed(MouseEvent e) {
                        if (shut.contains(e.getPoint())) {
                            close.run();
                        }
                        for (int k = 0; k < boxes.size(); k++) {
                            if (boxes.get(k).contains(e.getPoint())) {
                                page(k);
                            }
                        }
                    }
                });
            }

            @Override
            public Dimension getPreferredSize() {
                return new Dimension(100, 24);
            }

            @Override
            protected void paintComponent(Graphics g0) {
                final SphereCreo.Palette p = SphereCreo.palette();
                final Graphics2D g = SphereCreo.smooth(g0);
                g.setColor(p.navHeader());
                g.fillRect(0, 0, getWidth(), getHeight());
                boxes.clear();
                int x = 8;
                for (int k = 0; k < names.size(); k++) {
                    final int n = k == 0 ? problems.rows.size() : k == 1 ? todos.rows.size() : 0;
                    final String s = names.get(k) + (n > 0 ? "  " + n : "");
                    g.setFont(k == shown ? SphereCreo.UI_BOLD : SphereCreo.UI);
                    final int w = g.getFontMetrics().stringWidth(s);
                    boxes.add(new Rectangle(x - 6, 0, w + 12, 24));
                    g.setColor(k == shown ? p.text() : p.textDim());
                    g.drawString(s, x, 16);
                    if (k == shown) {
                        g.setColor(p.accent());
                        g.fillRect(x - 2, 21, w + 4, 2);
                    }
                    x += w + 22;
                }
                shut = new Rectangle(getWidth() - 24, 4, 18, 16);
                cross(g, shut, p.textDim());
                g.setColor(p.line());
                g.drawLine(0, 23, getWidth(), 23);
                g.dispose();
            }
        }
    }

    /** Lines that say what is wrong, where, and mend it when pressed. */
    private static final class Rows extends JComponent {
        private static final long serialVersionUID = 1L;

        private static final int H = 23;
        private final transient Consumer<TexCheck.Fix> fix;
        private final String none;
        private transient List<Row> rows = List.of();
        private int hot = -1;
        private boolean hotFix;

        Rows(Consumer<TexCheck.Fix> fix, BiConsumer<Row, Point> menu, String none) {
            this.fix = fix;
            this.none = none;
            setOpaque(true);
            final MouseAdapter m = new MouseAdapter() {
                @Override
                public void mousePressed(MouseEvent e) {
                    final int k = e.getY() / H;
                    if (k >= rows.size()) {
                        return;
                    }
                    final Row r = rows.get(k);
                    if (SwingUtilities.isRightMouseButton(e)) {
                        menu.accept(r, SwingUtilities.convertPoint(Rows.this, e.getPoint(), SwingUtilities.getRoot(Rows.this)));
                    } else if (pill(r, k).contains(e.getPoint())) {
                        mend(r, e.getX(), e.getY());
                    } else {
                        r.go.run();
                    }
                }

                @Override
                public void mouseMoved(MouseEvent e) {
                    hot = e.getY() / H;
                    hotFix = hot < rows.size() && pill(rows.get(hot), hot).contains(e.getPoint());
                    setCursor(Cursor.getPredefinedCursor(hot < rows.size() ? Cursor.HAND_CURSOR : Cursor.DEFAULT_CURSOR));
                    repaint();
                }

                @Override
                public void mouseExited(MouseEvent e) {
                    hot = -1;
                    repaint();
                }
            };
            addMouseListener(m);
            addMouseMotionListener(m);
            javax.swing.ToolTipManager.sharedInstance().registerComponent(this);
        }

        @Override
        public String getToolTipText(MouseEvent e) {
            final int k = e.getY() / H;
            return k >= 0 && k < rows.size() ? rows.get(k).words : null;
        }

        private void mend(Row r, int x, int y) {
            if (r.fixes.size() == 1) {
                fix.accept(r.fixes.get(0));
                return;
            }
            final JPopupMenu p = new JPopupMenu();
            for (TexCheck.Fix f : r.fixes) {
                final JMenuItem i = new JMenuItem(f.label());
                i.addActionListener(e -> fix.accept(f));
                p.add(i);
            }
            p.show(this, x, y);
        }

        private String mends(Row r) {
            return r.fixes.size() == 1 ? r.fixes.get(0).label() : r.fixes.get(0).label() + " ▾";
        }

        private Rectangle pill(Row r, int k) {
            if (r.fixes.isEmpty()) {
                return new Rectangle();
            }
            final FontMetrics m = getFontMetrics(SphereCreo.SMALL);
            final int where = m.stringWidth(r.where) + 20, w = Math.min(getWidth() / 3, m.stringWidth(mends(r)) + 14);
            return new Rectangle(getWidth() - where - w - 8, k * H + 3, w, H - 6);
        }

        void set(List<Row> r) {
            rows = r;
            revalidate();
            repaint();
        }

        @Override
        public Dimension getPreferredSize() {
            return new Dimension(200, Math.max(H, rows.size() * H));
        }

        @Override
        protected void paintComponent(Graphics g0) {
            final SphereCreo.Palette p = SphereCreo.palette();
            final Graphics2D g = SphereCreo.smooth(g0);
            g.setColor(p.navBg());
            g.fillRect(0, 0, getWidth(), getHeight());
            final Rectangle clip = g0.getClipBounds();
            for (int k = Math.max(0, clip.y / H); k < rows.size() && k * H < clip.y + clip.height; k++) {
                final Row r = rows.get(k);
                final int y = k * H;
                if (k == hot) {
                    g.setColor(p.hover());
                    g.fillRect(0, y, getWidth(), H);
                }
                if (r.level != null) {
                    g.setColor(color(r.level));
                    g.fillOval(10, y + 8, 8, 8);
                }
                g.setFont(SphereCreo.SMALL);
                final FontMetrics sm = g.getFontMetrics();
                g.setColor(p.textDim());
                g.drawString(r.where, getWidth() - 12 - sm.stringWidth(r.where), y + 15);
                int right = getWidth() - 24 - sm.stringWidth(r.where);
                if (!r.fixes.isEmpty()) {
                    final Rectangle b = pill(r, k);
                    g.setColor(k == hot && hotFix ? p.press() : SphereCreo.alpha(p.accent(), 26));
                    g.fillRoundRect(b.x, b.y, b.width, b.height, 10, 10);
                    g.setColor(EditorTheme.link());
                    g.drawString(SeditAssist.cut(g, mends(r), b.width - 10), b.x + 7, b.y + 12);
                    right = b.x - 8;
                }
                g.setFont(SphereCreo.UI);
                g.setColor(p.text());
                g.drawString(SeditAssist.cut(g, r.words, right - 26), 26, y + 16);
            }
            if (rows.isEmpty()) {
                g.setFont(SphereCreo.UI);
                g.setColor(p.textDim());
                g.drawString(none, 12, 18);
            }
            g.dispose();
        }
    }

    static Color color(Level l) {
        return l == Level.ERROR ? EditorTheme.errorSquiggle() : l == Level.WARNING ? Icons.ORANGE : EditorTheme.link();
    }

    // ------------------------------------------------------------------
    // The status line
    // ------------------------------------------------------------------

    /** A cell of the status line: a color when it has one, its words, what a click does. */
    record Cell(Color dot, String words, String tip, Runnable click) {
    }

    /** The cells at the right of the status line. */
    static final class Cells extends JComponent {
        private static final long serialVersionUID = 1L;

        private transient List<Cell> cells = List.of();
        private final transient List<Rectangle> boxes = new ArrayList<>();
        private int hot = -1;

        Cells() {
            final MouseAdapter m = new MouseAdapter() {
                @Override
                public void mousePressed(MouseEvent e) {
                    final int k = at(e.getX());
                    if (k >= 0 && cells.get(k).click != null) {
                        cells.get(k).click.run();
                    }
                }

                @Override
                public void mouseMoved(MouseEvent e) {
                    final int k = at(e.getX());
                    if (k != hot) {
                        hot = k;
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
            javax.swing.ToolTipManager.sharedInstance().registerComponent(this);
        }

        @Override
        public String getToolTipText(MouseEvent e) {
            final int k = at(e.getX());
            return k < 0 ? null : cells.get(k).tip;
        }

        private int at(int x) {
            for (int k = 0; k < boxes.size() && k < cells.size(); k++) {
                if (x >= boxes.get(k).x && x < boxes.get(k).x + boxes.get(k).width) {
                    return k;
                }
            }
            return -1;
        }

        void set(List<Cell> c) {
            // the cells are made again at each move of the caret, their actions new each time, so they never were
            // equal: the whole window was laid out again for each key. Only what is seen counts now.
            boolean same = c.size() == cells.size();
            for (int k = 0; same && k < c.size(); k++) {
                same = java.util.Objects.equals(c.get(k).dot, cells.get(k).dot) && c.get(k).words.equals(cells.get(k).words)
                    && java.util.Objects.equals(c.get(k).tip, cells.get(k).tip);
            }
            final int wide = getPreferredSize().width;
            cells = c;
            if (same) {
                return;
            }
            if (getPreferredSize().width != wide) {
                revalidate();
            }
            repaint();
        }

        private int width(Cell c) {
            return getFontMetrics(SphereCreo.UI).stringWidth(c.words) + (c.dot == null ? 18 : 32);
        }

        @Override
        public Dimension getPreferredSize() {
            return new Dimension(cells.stream().mapToInt(this::width).sum() + 6, 26);
        }

        @Override
        protected void paintComponent(Graphics g0) {
            final SphereCreo.Palette p = SphereCreo.palette();
            final Graphics2D g = SphereCreo.smooth(g0);
            g.setColor(p.statusBg());
            g.fillRect(0, 0, getWidth(), getHeight());
            g.setColor(p.line());
            g.drawLine(0, 0, getWidth(), 0);
            boxes.clear();
            int x = 0;
            g.setFont(SphereCreo.UI);
            for (int k = 0; k < cells.size(); k++) {
                final Cell c = cells.get(k);
                final int w = width(c);
                boxes.add(new Rectangle(x, 0, w, getHeight()));
                if (k == hot && c.click != null) {
                    g.setColor(p.hover());
                    g.fillRect(x + 1, 1, w - 1, getHeight() - 1);
                }
                g.setColor(p.line());
                g.drawLine(x, 5, x, getHeight() - 5);
                if (c.dot != null) {
                    g.setColor(c.dot);
                    g.fillOval(x + 9, 9, 8, 8);
                }
                g.setColor(p.statusText());
                g.drawString(c.words, x + (c.dot == null ? 9 : 23), 17);
                x += w;
            }
            g.dispose();
        }
    }

    // ------------------------------------------------------------------
    // Formulas in use, drawn
    // ------------------------------------------------------------------

    /** The formulas written again and again, drawn as they are printed; a click puts one in the text. */
    static final class Gallery extends JPanel {
        private static final long serialVersionUID = 1L;

        private static final int W = 520;
        private final transient List<SeditInsert.Usual> shown = new ArrayList<>();
        private final transient Map<String, TexMath.Formula> set = new HashMap<>();
        private final JTextField find;
        private final transient Consumer<SeditInsert.Usual> take;
        private final JComponent list = new Listed();
        private int hot = -1;

        Gallery(Consumer<SeditInsert.Usual> take) {
            super(new BorderLayout());
            this.take = take;
            setBackground(SphereCreo.palette().navBg());
            find = SeditInsert.field("", "A word of its name", s -> {
                fill();
                list.revalidate();
                list.repaint();
            });
            final JPanel top = new JPanel(new BorderLayout());
            top.setOpaque(false);
            top.setBorder(BorderFactory.createEmptyBorder(6, 8, 6, 8));
            top.add(find, BorderLayout.CENTER);
            add(top, BorderLayout.NORTH);
            final JScrollPane s = new JScrollPane(list, JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED, JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
            s.setBorder(BorderFactory.createEmptyBorder());
            s.getVerticalScrollBar().setUnitIncrement(30);
            add(s, BorderLayout.CENTER);
            setPreferredSize(new Dimension(W, 470));
            fill();
        }

        JTextField first() {
            return find;
        }

        private void fill() {
            shown.clear();
            final String q = find == null ? "" : find.getText().strip().toLowerCase(Locale.ROOT);
            for (SeditInsert.Usual u : SeditInsert.USUAL) {
                if (q.isEmpty() || (u.group() + " " + u.name()).toLowerCase(Locale.ROOT).contains(q)) {
                    shown.add(u);
                }
            }
        }

        private TexMath.Formula formula(SeditInsert.Usual u) {
            return set.computeIfAbsent(u.name(), n -> TexMath.set(u.tex(), 15, true, Map.of()));
        }

        private double scale(TexMath.Formula f) {
            return Math.min(1, (W - 50.0) / Math.max(1, f.width));
        }

        private int height(int k) {
            final TexMath.Formula f = formula(shown.get(k));
            final boolean head = k == 0 || !shown.get(k - 1).group().equals(shown.get(k).group());
            return (int) ((f.height + f.depth) * scale(f)) + 34 + (head ? 22 : 0);
        }

        private final class Listed extends JComponent {
            private static final long serialVersionUID = 1L;

            Listed() {
                final MouseAdapter m = new MouseAdapter() {
                    @Override
                    public void mouseReleased(MouseEvent e) {
                        final int k = at(e.getY());
                        if (k >= 0) {
                            take.accept(shown.get(k));
                        }
                    }

                    @Override
                    public void mouseMoved(MouseEvent e) {
                        if (at(e.getY()) != hot) {
                            hot = at(e.getY());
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
            }

            private int at(int y) {
                int top = 0;
                for (int k = 0; k < shown.size(); k++) {
                    top += height(k);
                    if (y < top) {
                        return k;
                    }
                }
                return -1;
            }

            @Override
            public Dimension getPreferredSize() {
                int h = 8;
                for (int k = 0; k < shown.size(); k++) {
                    h += height(k);
                }
                return new Dimension(W - 20, h);
            }

            @Override
            protected void paintComponent(Graphics g0) {
                final SphereCreo.Palette p = SphereCreo.palette();
                final Graphics2D g = SphereCreo.smooth(g0);
                g.setColor(p.navBg());
                g.fillRect(0, 0, getWidth(), getHeight());
                int y = 0;
                for (int k = 0; k < shown.size(); k++) {
                    final SeditInsert.Usual u = shown.get(k);
                    final int h = height(k);
                    int top = y;
                    if (k == 0 || !shown.get(k - 1).group().equals(u.group())) {
                        g.setFont(SphereCreo.UI_BOLD);
                        g.setColor(p.text());
                        g.drawString(u.group(), 10, top + 16);
                        g.setColor(p.line());
                        g.drawLine(18 + g.getFontMetrics().stringWidth(u.group()), top + 12, getWidth() - 10, top + 12);
                        top += 22;
                    }
                    if (k == hot) {
                        g.setColor(p.hover());
                        g.fillRoundRect(6, top, getWidth() - 12, y + h - top, 8, 8);
                    }
                    g.setFont(SphereCreo.SMALL);
                    g.setColor(p.textDim());
                    g.drawString(u.name(), 14, top + 14);
                    final TexMath.Formula f = formula(u);
                    final double s = scale(f);
                    final Graphics2D d = (Graphics2D) g.create();
                    d.translate(24, top + 20 + f.height * s);
                    d.scale(s, s);
                    f.paint(d, 0, 0, p.text());
                    d.dispose();
                    y += h;
                }
                g.dispose();
            }
        }
    }

    // ------------------------------------------------------------------
    // The size of a table
    // ------------------------------------------------------------------

    /** Rows and columns chosen with the mouse over a little table. */
    static final class Pick extends JComponent {
        private static final long serialVersionUID = 1L;

        private static final int S = 20, N = 8;
        private int rows = 2, columns = 2;

        Pick(BiConsumer<Integer, Integer> take) {
            final MouseAdapter m = new MouseAdapter() {
                @Override
                public void mouseMoved(MouseEvent e) {
                    columns = Math.max(1, Math.min(N, e.getX() / S + 1));
                    rows = Math.max(1, Math.min(N, e.getY() / S + 1));
                    repaint();
                }

                @Override
                public void mouseReleased(MouseEvent e) {
                    take.accept(rows, columns);
                }
            };
            addMouseListener(m);
            addMouseMotionListener(m);
        }

        @Override
        public Dimension getPreferredSize() {
            return new Dimension(N * S + 1, N * S + 22);
        }

        @Override
        protected void paintComponent(Graphics g0) {
            final SphereCreo.Palette p = SphereCreo.palette();
            final Graphics2D g = SphereCreo.smooth(g0);
            for (int r = 0; r < N; r++) {
                for (int c = 0; c < N; c++) {
                    g.setColor(r < rows && c < columns ? p.press() : p.field());
                    g.fillRect(c * S + 2, r * S + 2, S - 3, S - 3);
                    g.setColor(r < rows && c < columns ? p.pressLine() : p.fieldLine());
                    g.drawRect(c * S + 2, r * S + 2, S - 4, S - 4);
                }
            }
            g.setFont(SphereCreo.UI);
            g.setColor(p.text());
            final String s = rows + " × " + columns;
            g.drawString(s, (getWidth() - g.getFontMetrics().stringWidth(s)) / 2, N * S + 16);
            g.dispose();
        }
    }
}
