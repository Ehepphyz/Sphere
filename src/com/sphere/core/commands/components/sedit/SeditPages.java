package com.sphere.core.commands.components.sedit;

import com.sphere.core.commands.components.editor.EditorTheme;
import com.sphere.core.commands.components.g4editor.Icons;
import com.sphere.core.commands.components.g4editor.SphereCreo;
import com.sphere.core.commands.components.g4editor.SphereCreo.Button;
import com.sphere.core.commands.components.g4editor.SphereCreo.Size;
import com.sphere.core.commands.components.sedit.SeditRelations.Quantity;
import com.sphere.core.commands.components.sedit.TexModel.Edit;
import com.sphere.core.commands.components.sedit.TexModel.Entry;
import com.sphere.core.commands.components.sedit.TexWords.Symbol;
import java.awt.BasicStroke;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.event.ActionEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.Path2D;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.Icon;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JMenu;
import javax.swing.JMenuItem;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.ToolTipManager;

/**
 * The pages of the navigator beside the document tree: the symbols, found by name or drawn with the mouse; the
 * references, those of the document and those INSPIRE knows; the quantities and their relations; the files.
 */
final class SeditPages {

    private SeditPages() {
    }

    interface Host {
        /** The text being written, or null. */
        SeditDoc doc();

        TexModel model();

        List<Quantity> relations();

        /** Makes edits in the files they belong to, and says what was done. */
        void apply(List<Edit> edits, String what);

        void go(Path file, int offset);

        void open(Path file);

        /** Puts entries among the references of the document, and cites the first when asked. */
        void references(String bib, boolean cite);

        void cite(String key);

        void figure(List<Path> pictures);

        void say(String words);

        void browse(String address);

        /** Asks INSPIRE what it knows of the references cited: where they were published, their DOI. */
        default void doctor() {
        }
    }

    /** A page: what it shows is made anew when the document was read again. */
    abstract static class Page extends JPanel {
        private static final long serialVersionUID = 1L;

        final transient Host host;

        Page(Host host) {
            super(new BorderLayout());
            this.host = host;
            setBackground(SphereCreo.palette().navBg());
        }

        abstract void renew();

        static JScrollPane scrolled(JComponent c) {
            final JScrollPane s = new JScrollPane(c);
            s.setBorder(BorderFactory.createEmptyBorder());
            s.getViewport().setBackground(SphereCreo.palette().navBg());
            s.getVerticalScrollBar().setUnitIncrement(24);
            s.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
            return s;
        }

        static JPanel row(JComponent middle, JComponent... right) {
            final JPanel p = new JPanel(new BorderLayout(4, 0));
            p.setOpaque(false);
            p.setBorder(BorderFactory.createEmptyBorder(4, 6, 4, 4));
            p.add(middle, BorderLayout.CENTER);
            final JPanel r = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
            r.setOpaque(false);
            for (JComponent c : right) {
                r.add(c);
            }
            p.add(r, BorderLayout.EAST);
            return p;
        }
    }

    // ------------------------------------------------------------------
    // Symbols
    // ------------------------------------------------------------------

    static final class SymbolsPage extends Page {
        private static final long serialVersionUID = 1L;

        private static final int CELL = 36;
        private final JTextField find;
        private final Table table = new Table();
        private final Slate slate = new Slate();
        private final JPanel north = new JPanel();
        private transient List<Symbol> drawn = List.of();

        private record Cell(Symbol symbol, Rectangle box) {
        }

        SymbolsPage(Host host) {
            super(host);
            find = SeditInsert.field("", "A name, or a part of one", s -> renew());
            north.setLayout(new BorderLayout());
            north.setOpaque(false);
            final Button draw = new Button(Size.ICON, Icons.sketch(16), "Draw", "Draw a symbol with the mouse: those that look like it are found", () -> {
                slate.setVisible(!slate.isVisible());
                if (!slate.isVisible()) {
                    slate.clear();
                }
                revalidate();
            });
            draw.on(slate::isVisible);
            north.add(row(find, draw), BorderLayout.NORTH);
            slate.setVisible(false);
            north.add(slate, BorderLayout.CENTER);
            add(north, BorderLayout.NORTH);
            add(scrolled(table), BorderLayout.CENTER);
        }

        @Override
        void renew() {
            table.lay();
            table.revalidate();
            table.repaint();
        }

        JComponent canvas() {
            return table;
        }

        /** Finds what was drawn, as the slate does when a stroke ends. */
        List<Symbol> like(List<List<Point>> strokes) {
            return Shapes.like(strokes, 18);
        }

        private final class Table extends JComponent {
            private static final long serialVersionUID = 1L;

            private final transient List<Cell> cells = new ArrayList<>();
            private final transient Map<String, Integer> titles = new LinkedHashMap<>();
            private int height = 40;
            private transient Cell hot;

            Table() {
                setOpaque(true);
                ToolTipManager.sharedInstance().registerComponent(this);
                final MouseAdapter m = new MouseAdapter() {
                    @Override
                    public void mousePressed(MouseEvent e) {
                        final Cell c = at(e.getPoint());
                        final SeditDoc d = host.doc();
                        if (c != null && d != null) {
                            d.insertMath("\\" + c.symbol.name(), c.symbol.pkg());
                            d.pane.requestFocusInWindow();
                        }
                    }

                    @Override
                    public void mouseMoved(MouseEvent e) {
                        final Cell c = at(e.getPoint());
                        if (c != hot) {
                            hot = c;
                            repaint();
                        }
                    }

                    @Override
                    public void mouseExited(MouseEvent e) {
                        hot = null;
                        repaint();
                    }
                };
                addMouseListener(m);
                addMouseMotionListener(m);
                addComponentListener(new java.awt.event.ComponentAdapter() {
                    @Override
                    public void componentResized(java.awt.event.ComponentEvent e) {
                        lay();
                        revalidate();
                        repaint();
                    }
                });
            }

            private Cell at(Point p) {
                for (Cell c : cells) {
                    if (c.box.contains(p)) {
                        return c;
                    }
                }
                return null;
            }

            @Override
            public String getToolTipText(MouseEvent e) {
                final Cell c = at(e.getPoint());
                return c == null ? null : "\\" + c.symbol.name() + (c.symbol.pkg().isEmpty() ? "" : "   needs " + c.symbol.pkg().split(",")[0]);
            }

            void lay() {
                cells.clear();
                titles.clear();
                final int across = Math.max(1, (Math.max(120, getWidth()) - 8) / CELL);
                final String q = find.getText().strip().toLowerCase(Locale.ROOT).replace("\\", "");
                final Map<String, List<Symbol>> groups = new LinkedHashMap<>();
                if (!drawn.isEmpty() && slate.isVisible()) {
                    groups.put("Looks like", drawn);
                }
                final TexModel m = host.model();
                if (q.isEmpty() && m != null) {
                    final Map<String, Integer> count = new HashMap<>();
                    for (TexModel.Use u : m.uses) {
                        if (TexWords.symbols().containsKey(u.name())) {
                            count.merge(u.name(), 1, Integer::sum);
                        }
                    }
                    final List<Symbol> used = new ArrayList<>();
                    count.entrySet().stream().sorted(Map.Entry.<String, Integer>comparingByValue().reversed()).limit(across * 2L).forEach(e -> used.add(
                        TexWords.symbols().get(e.getKey())));
                    if (!used.isEmpty()) {
                        groups.put("In this document", used);
                    }
                }
                TexWords.palettes().forEach((g, l) -> {
                    final List<Symbol> k = q.isEmpty() || g.toLowerCase(Locale.ROOT).startsWith(q) ? l : l.stream().filter(s -> s.name().toLowerCase(
                        Locale.ROOT).contains(q)).toList();
                    if (!k.isEmpty()) {
                        groups.put(g, k);
                    }
                });
                int y = 0;
                for (Map.Entry<String, List<Symbol>> g : groups.entrySet()) {
                    titles.put(g.getKey(), y);
                    y += 22;
                    for (int k = 0; k < g.getValue().size(); k++) {
                        cells.add(new Cell(g.getValue().get(k), new Rectangle(4 + k % across * CELL, y + k / across * CELL, CELL, CELL)));
                    }
                    y += (g.getValue().size() + across - 1) / across * CELL + 4;
                }
                height = y + 10;
            }

            @Override
            public Dimension getPreferredSize() {
                return new Dimension(120, height);
            }

            @Override
            protected void paintComponent(Graphics g0) {
                final SphereCreo.Palette p = SphereCreo.palette();
                final Graphics2D g = SphereCreo.smooth(g0);
                g.setColor(p.navBg());
                g.fillRect(0, 0, getWidth(), getHeight());
                final Rectangle clip = g0.getClipBounds();
                g.setFont(SphereCreo.SMALL);
                titles.forEach((t, y) -> {
                    g.setColor(p.textDim());
                    g.drawString(t, 8, y + 15);
                    g.setColor(p.line());
                    final int x = 14 + g.getFontMetrics().stringWidth(t);
                    g.drawLine(x, y + 11, getWidth() - 6, y + 11);
                });
                for (Cell c : cells) {
                    if (!c.box.intersects(clip)) {
                        continue;
                    }
                    if (c == hot) {
                        g.setColor(p.hover());
                        g.fillRoundRect(c.box.x + 1, c.box.y + 1, CELL - 2, CELL - 2, 6, 6);
                        g.setColor(p.hoverLine());
                        g.drawRoundRect(c.box.x + 1, c.box.y + 1, CELL - 3, CELL - 3, 6, 6);
                    }
                    final TexMath.Formula f = symbol(c.symbol);
                    final double k = Math.min(1, Math.min((CELL - 6) / Math.max(1, f.width), (CELL - 6) / Math.max(1, f.height + f.depth)));
                    final Graphics2D s = (Graphics2D) g.create();
                    s.translate(c.box.x + (CELL - f.width * k) / 2, c.box.y + (CELL + (f.height - f.depth) * k) / 2);
                    s.scale(k, k);
                    f.paint(s, 0, 0, p.text());
                    s.dispose();
                }
                g.dispose();
            }
        }

        private static final Map<String, TexMath.Formula> SET = new HashMap<>();

        private static TexMath.Formula symbol(Symbol s) {
            return SET.computeIfAbsent(s.name(), n -> TexMath.set("\\" + n, 20, false, Map.of()));
        }

        /** Where a symbol is drawn by hand. */
        private final class Slate extends JComponent {
            private static final long serialVersionUID = 1L;

            private final transient List<List<Point>> strokes = new ArrayList<>();
            private Rectangle wipe = new Rectangle();

            Slate() {
                setCursor(Cursor.getPredefinedCursor(Cursor.CROSSHAIR_CURSOR));
                setToolTipText(null);
                final MouseAdapter m = new MouseAdapter() {
                    @Override
                    public void mousePressed(MouseEvent e) {
                        if (wipe.contains(e.getPoint())) {
                            clear();
                            return;
                        }
                        strokes.add(new ArrayList<>(List.of(e.getPoint())));
                        repaint();
                    }

                    @Override
                    public void mouseDragged(MouseEvent e) {
                        if (!strokes.isEmpty()) {
                            strokes.get(strokes.size() - 1).add(e.getPoint());
                            repaint();
                        }
                    }

                    @Override
                    public void mouseReleased(MouseEvent e) {
                        final List<List<Point>> now = new ArrayList<>(strokes);
                        if (now.isEmpty()) {
                            return;
                        }
                        CompletableFuture.supplyAsync(() -> Shapes.like(now, 18)).thenAccept(l -> SwingUtilities.invokeLater(() -> {
                            if (strokes.size() == now.size()) {
                                drawn = l;
                                renew();
                            }
                        }));
                    }
                };
                addMouseListener(m);
                addMouseMotionListener(m);
            }

            void clear() {
                strokes.clear();
                drawn = List.of();
                renew();
                repaint();
            }

            @Override
            public Dimension getPreferredSize() {
                return new Dimension(120, 150);
            }

            @Override
            protected void paintComponent(Graphics g0) {
                final SphereCreo.Palette p = SphereCreo.palette();
                final Graphics2D g = SphereCreo.smooth(g0);
                g.setColor(p.field());
                g.fillRoundRect(6, 2, getWidth() - 12, getHeight() - 6, 8, 8);
                g.setColor(p.fieldLine());
                g.drawRoundRect(6, 2, getWidth() - 13, getHeight() - 7, 8, 8);
                g.setFont(SphereCreo.SMALL);
                if (strokes.isEmpty()) {
                    g.setColor(p.textDim());
                    final String s = "Draw the symbol here";
                    g.drawString(s, (getWidth() - g.getFontMetrics().stringWidth(s)) / 2, getHeight() / 2);
                } else {
                    wipe = new Rectangle(getWidth() - 46, 6, 36, 18);
                    g.setColor(EditorTheme.link());
                    g.drawString("Clear", wipe.x + 4, wipe.y + 13);
                }
                g.setColor(p.text());
                g.setStroke(new BasicStroke(3f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                for (List<Point> s : strokes) {
                    final Path2D.Double path = new Path2D.Double();
                    path.moveTo(s.get(0).x, s.get(0).y);
                    for (Point q : s) {
                        path.lineTo(q.x, q.y);
                    }
                    g.draw(path);
                }
                g.dispose();
            }
        }
    }

    /** Finds the symbols that look like what was drawn: each is thinned to its lines, and the lines are compared. */
    static final class Shapes {
        private static final int N = 40;

        private record Shape(Symbol symbol, List<int[]> line, float[] away, double wide) {
        }

        private static List<Shape> all;

        private Shapes() {
        }

        private static synchronized List<Shape> all() {
            if (all == null) {
                all = new ArrayList<>();
                final Set<String> seen = new HashSet<>();
                for (List<Symbol> l : TexWords.palettes().values()) {
                    for (Symbol s : l) {
                        final TexMath.Formula f = TexMath.set("\\" + s.name(), 60, false, Map.of());
                        if (f.width < 1 || !seen.add(s.text() + s.kind())) {
                            continue;
                        }
                        final BufferedImage b = new BufferedImage(220, 220, BufferedImage.TYPE_BYTE_GRAY);
                        final Graphics2D g = b.createGraphics();
                        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                        f.paint(g, 70, 130, Color.WHITE);
                        g.dispose();
                        final boolean[][] ink = new boolean[220][220];
                        for (int y = 0; y < 220; y++) {
                            for (int x = 0; x < 220; x++) {
                                ink[y][x] = (b.getRGB(x, y) & 0xff) > 110;
                            }
                        }
                        final Shape k = shape(s, thin(fit(ink)), aspect(ink));
                        if (k != null) {
                            all.add(k);
                        }
                    }
                }
            }
            return all;
        }

        private static int[] box(boolean[][] ink) {
            int x0 = 9999, y0 = 9999, x1 = -1, y1 = -1;
            for (int y = 0; y < ink.length; y++) {
                for (int x = 0; x < ink[y].length; x++) {
                    if (ink[y][x]) {
                        x0 = Math.min(x0, x);
                        x1 = Math.max(x1, x);
                        y0 = Math.min(y0, y);
                        y1 = Math.max(y1, y);
                    }
                }
            }
            return new int[] {x0, y0, x1, y1};
        }

        private static double aspect(boolean[][] ink) {
            final int[] b = box(ink);
            return Math.log((b[2] - b[0] + 6.0) / (b[3] - b[1] + 6.0));
        }

        /** The ink brought to one size, its longer side filling the square. */
        private static boolean[][] fit(boolean[][] ink) {
            final int[] b = box(ink);
            final boolean[][] out = new boolean[N][N];
            if (b[2] < 0) {
                return out;
            }
            final double w = b[2] - b[0] + 1, h = b[3] - b[1] + 1, s = (N - 4) / Math.max(w, h);
            for (int y = 0; y < N; y++) {
                for (int x = 0; x < N; x++) {
                    final int i = (int) Math.floor((x - N / 2.0 + w * s / 2) / s) + b[0], j = (int) Math.floor((y - N / 2.0 + h * s / 2) / s) + b[1];
                    out[y][x] = j >= b[1] && j <= b[3] && i >= b[0] && i <= b[2] && ink[j][i];
                }
            }
            return out;
        }

        /** The lines in the middle of thick strokes. */
        private static boolean[][] thin(boolean[][] p) {
            boolean gone = true;
            while (gone) {
                gone = false;
                for (int step = 0; step < 2; step++) {
                    final List<int[]> off = new ArrayList<>();
                    for (int y = 1; y < N - 1; y++) {
                        for (int x = 1; x < N - 1; x++) {
                            if (!p[y][x]) {
                                continue;
                            }
                            final boolean[] a = {p[y - 1][x], p[y - 1][x + 1], p[y][x + 1], p[y + 1][x + 1], p[y + 1][x], p[y + 1][x - 1], p[y][x - 1], p[y
                                - 1][x - 1]};
                            int n = 0, turns = 0;
                            for (int k = 0; k < 8; k++) {
                                n += a[k] ? 1 : 0;
                                turns += !a[k] && a[(k + 1) % 8] ? 1 : 0;
                            }
                            final boolean edge = step == 0 ? !(a[0] && a[2] && a[4]) && !(a[2] && a[4] && a[6]) : !(a[0] && a[2] && a[6]) && !(a[0] && a[4]
                                && a[6]);
                            if (n >= 2 && n <= 6 && turns == 1 && edge) {
                                off.add(new int[] {x, y});
                            }
                        }
                    }
                    for (int[] o : off) {
                        p[o[1]][o[0]] = false;
                        gone = true;
                    }
                }
            }
            return p;
        }

        private static Shape shape(Symbol s, boolean[][] p, double wide) {
            final List<int[]> line = new ArrayList<>();
            final float[] away = new float[N * N];
            java.util.Arrays.fill(away, 1e4f);
            for (int y = 0; y < N; y++) {
                for (int x = 0; x < N; x++) {
                    if (p[y][x]) {
                        line.add(new int[] {x, y});
                        away[y * N + x] = 0;
                    }
                }
            }
            if (line.isEmpty()) {
                return null;
            }
            // how far each place is from the nearest line, in two passes
            for (int pass = 0; pass < 2; pass++) {
                for (int k = 0; k < N * N; k++) {
                    final int i = pass == 0 ? k : N * N - 1 - k, x = i % N, y = i / N, d = pass == 0 ? -1 : 1;
                    float v = away[i];
                    if (x + d >= 0 && x + d < N) {
                        v = Math.min(v, away[i + d] + 1);
                    }
                    if (y + d >= 0 && y + d < N) {
                        v = Math.min(v, away[i + d * N] + 1);
                        for (int e = -1; e <= 1; e += 2) {
                            if (x + e >= 0 && x + e < N) {
                                v = Math.min(v, away[i + d * N + e] + 1.4142f);
                            }
                        }
                    }
                    away[i] = v;
                }
            }
            return new Shape(s, line, away, wide);
        }

        static List<Symbol> like(List<List<Point>> strokes, int most) {
            final BufferedImage b = new BufferedImage(800, 400, BufferedImage.TYPE_BYTE_GRAY);
            final Graphics2D g = b.createGraphics();
            g.setColor(Color.WHITE);
            g.setStroke(new BasicStroke(5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            for (List<Point> s : strokes) {
                final Path2D.Double path = new Path2D.Double();
                path.moveTo(s.get(0).x, s.get(0).y);
                for (Point q : s) {
                    path.lineTo(q.x + 0.01, q.y);
                }
                g.draw(path);
            }
            g.dispose();
            final boolean[][] ink = new boolean[400][800];
            for (int y = 0; y < 400; y++) {
                for (int x = 0; x < 800; x++) {
                    ink[y][x] = (b.getRGB(x, y) & 0xff) > 110;
                }
            }
            if (box(ink)[2] < 0) {
                return List.of();
            }
            final Shape mine = shape(null, thin(fit(ink)), aspect(ink));
            if (mine == null) {
                return List.of();
            }
            final Map<Symbol, Double> how = new HashMap<>();
            for (Shape s : all()) {
                double near = 0, far = 0;
                for (int[] q : mine.line) {
                    near += Math.min(12, s.away[q[1] * N + q[0]]);
                }
                for (int[] q : s.line) {
                    far += Math.min(12, mine.away[q[1] * N + q[0]]);
                }
                how.put(s.symbol, near / mine.line.size() + far / s.line.size() + 2.2 * Math.abs(mine.wide - s.wide));
            }
            return how.entrySet().stream().sorted(Map.Entry.comparingByValue()).limit(most).map(Map.Entry::getKey).toList();
        }
    }

    // ------------------------------------------------------------------
    // References
    // ------------------------------------------------------------------

    static final class ReferencesPage extends Page {
        private static final long serialVersionUID = 1L;

        private final JTextField find;
        private final Rows rows = new Rows();
        private final JLabel state = new JLabel(" ");
        private transient List<Entry> found = List.of();
        private transient Map<String, String> texts = Map.of();
        private transient CompletableFuture<?> asking;

        ReferencesPage(Host host) {
            super(host);
            find = SeditInsert.field("", "Authors, words of a title, a key. For INSPIRE also: arXiv and DOI numbers, \"a surname and t word\"", s -> {
                found = List.of();
                renew();
            });
            find.getInputMap().put(KeyStroke.getKeyStroke("ENTER"), "ask");
            find.getActionMap().put("ask", new AbstractAction() {
                @Override
                public void actionPerformed(ActionEvent e) {
                    ask();
                }
            });
            final JPanel north = new JPanel(new BorderLayout());
            north.setOpaque(false);
            north.add(row(find, new Button(Size.ICON, SeditIcons.of(16, "find"), "INSPIRE", "Look for this on inspirehep.net (Enter)", this::ask), new Button(
                Size.ICON, Icons.paste(16), "Paste", "Add the BibTeX of the clipboard", this::paste), new Button(Size.ICON, SeditIcons.of(16, "wand"), "Check",
                "Check the references of the document with INSPIRE: those published since they were put on arXiv, their DOI", host::doctor)),
                BorderLayout.NORTH);
            state.setFont(SphereCreo.SMALL);
            state.setForeground(SphereCreo.palette().textDim());
            state.setBorder(BorderFactory.createEmptyBorder(0, 10, 3, 6));
            north.add(state, BorderLayout.SOUTH);
            add(north, BorderLayout.NORTH);
            add(scrolled(rows), BorderLayout.CENTER);
        }

        private void paste() {
            try {
                final Object o = java.awt.Toolkit.getDefaultToolkit().getSystemClipboard().getData(java.awt.datatransfer.DataFlavor.stringFlavor);
                if (String.valueOf(o).matches("(?s)\\s*@[A-Za-z]+\\s*\\{.*")) {
                    host.references(String.valueOf(o), false);
                    return;
                }
            } catch (java.awt.datatransfer.UnsupportedFlavorException | IOException | IllegalStateException e) {
                // said below
            }
            host.say("The clipboard holds no BibTeX entry.");
        }

        private static final Pattern ARXIV = Pattern.compile("(?i)(?:arxiv[:\\s]*)?(\\d{4}\\.\\d{4,5}|[a-z-]+(?:\\.[A-Z]{2})?/\\d{7})(?:v\\d+)?");
        private static final Pattern DOI = Pattern.compile("(?i)(?:https?://(?:dx\\.)?doi\\.org/|doi[:\\s]*)?(10\\.\\d{4,9}/\\S+)");

        /** What INSPIRE is asked for what was typed. */
        static String query(String typed) {
            final String t = typed.strip();
            final Matcher a = ARXIV.matcher(t), d = DOI.matcher(t);
            return a.matches() ? "arxiv:" + a.group(1) : d.matches() ? "doi:" + d.group(1) : t;
        }

        private void ask() {
            final String q = query(find.getText());
            if (q.length() < 3) {
                host.say("Write what to look for first: names, words of a title, an arXiv or a DOI number.");
                return;
            }
            if (asking != null) {
                asking.cancel(true);
            }
            state.setText("Asking inspirehep.net…");
            asking = CompletableFuture.supplyAsync(() -> fetch(q)).whenComplete((t, x) -> SwingUtilities.invokeLater(() -> {
                if (x != null) {
                    final Throwable why = x.getCause() == null ? x : x.getCause();
                    state.setText(x instanceof java.util.concurrent.CancellationException ? " " : "INSPIRE did not answer: " + why.getMessage());
                    return;
                }
                take(t);
            }));
        }

        private static String fetch(String q) {
            final HttpRequest r = HttpRequest.newBuilder(URI.create("https://inspirehep.net/api/literature?format=bibtex&size=12&sort="
                + (q.contains(":") ? "mostrecent" : "mostcited") + "&q=" + URLEncoder.encode(q, StandardCharsets.UTF_8))).timeout(Duration.ofSeconds(20)).header(
                "Accept", "application/x-bibtex").build();
            try (HttpClient c = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).followRedirects(HttpClient.Redirect.NORMAL).build()) {
                final HttpResponse<String> a = c.send(r, HttpResponse.BodyHandlers.ofString());
                if (a.statusCode() != 200) {
                    throw new IllegalStateException("it answered " + a.statusCode());
                }
                return a.body();
            } catch (IOException e) {
                throw new IllegalStateException(e.getMessage() == null ? "no connection" : e.getMessage());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("stopped");
            }
        }

        /** Shows entries found, each with its BibTeX. */
        void take(String bib) {
            final Map<String, String> t = new LinkedHashMap<>();
            for (String e : split(bib)) {
                final Matcher k = Pattern.compile("@[A-Za-z]+\\s*\\{\\s*([^,\\s]+)\\s*,").matcher(e);
                if (k.find()) {
                    t.put(k.group(1), e);
                }
            }
            texts = t;
            found = TexModel.parseBib(Path.of("found.bib"), bib).stream().filter(e -> t.containsKey(e.key())).toList();
            state.setText(found.isEmpty() ? "INSPIRE knows nothing of this." : found.size() + " found on INSPIRE: a click adds one and cites it.");
            renew();
        }

        /** The entries of a BibTeX text, each whole. */
        static List<String> split(String bib) {
            final List<String> out = new ArrayList<>();
            int k = bib.indexOf('@');
            while (k >= 0) {
                final int open = bib.indexOf('{', k), shut = open < 0 ? -1 : SeditDoc.closing(bib, open);
                if (shut < 0) {
                    break;
                }
                out.add(bib.substring(k, shut + 1));
                k = bib.indexOf('@', shut);
            }
            return out;
        }

        @Override
        void renew() {
            rows.lay();
            rows.revalidate();
            rows.repaint();
        }

        private record Row(Entry e, boolean outside, int cited, int y) {
        }

        private final class Rows extends JComponent {
            private static final long serialVersionUID = 1L;

            private static final int H = 52;
            private final transient List<Row> all = new ArrayList<>();
            private int hot = -1;

            Rows() {
                setOpaque(true);
                final MouseAdapter m = new MouseAdapter() {
                    @Override
                    public void mousePressed(MouseEvent e) {
                        final int k = e.getY() / H;
                        if (k < 0 || k >= all.size()) {
                            return;
                        }
                        final Row r = all.get(k);
                        if (SwingUtilities.isRightMouseButton(e)) {
                            menu(r, e.getX(), e.getY());
                        } else if (r.outside) {
                            host.references(texts.get(r.e.key()), true);
                            found = found.stream().filter(x -> x != r.e).toList();
                        } else {
                            host.cite(r.e.key());
                        }
                    }

                    @Override
                    public void mouseMoved(MouseEvent e) {
                        final int k = e.getY() / H;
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
            }

            private void menu(Row r, int x, int y) {
                final JPopupMenu p = new JPopupMenu();
                final Entry e = r.e;
                item(p, r.outside ? "Add it" : "Cite it", SeditIcons.of(16, "cite"), () -> {
                    if (r.outside) {
                        host.references(texts.get(e.key()), false);
                    } else {
                        host.cite(e.key());
                    }
                });
                if (!r.outside) {
                    item(p, "Show its entry", Icons.code(16), () -> host.go(e.file(), e.at()));
                }
                final String eprint = e.get("eprint"), doi = e.get("doi");
                if (!eprint.isEmpty()) {
                    item(p, "Open on arXiv", SeditIcons.of(16, "link"), () -> host.browse("https://arxiv.org/abs/" + eprint));
                }
                if (!doi.isEmpty()) {
                    item(p, "Open at the publisher's", SeditIcons.of(16, "link"), () -> host.browse("https://doi.org/" + doi));
                }
                p.show(this, x, y);
            }

            void lay() {
                all.clear();
                final TexModel m = host.model();
                final String q = find.getText().strip().toLowerCase(Locale.ROOT);
                for (Entry e : found) {
                    if (m == null || !m.entries.containsKey(e.key())) {
                        all.add(new Row(e, true, 0, 0));
                    }
                }
                if (m == null) {
                    return;
                }
                final Map<String, Integer> cited = new HashMap<>();
                for (TexModel.Ref r : m.cites) {
                    cited.merge(r.name(), 1, Integer::sum);
                }
                final List<Entry> mine = new ArrayList<>(m.entries.values());
                for (Entry e : mine) {
                    final String all3 = (e.key() + " " + e.get("title") + " " + e.get("author") + " " + e.get("collaboration") + " " + e.get("year") + " " + e
                        .get("eprint") + " " + e.get("journal")).toLowerCase(Locale.ROOT);
                    boolean in = found.isEmpty() || q.isEmpty();
                    for (String w : q.split("\\s+")) {
                        in &= all3.contains(w);
                    }
                    if (in) {
                        all.add(new Row(e, false, cited.getOrDefault(e.key(), 0), 0));
                    }
                }
                if (found.isEmpty() && !state.getText().startsWith("Asking") && !state.getText().startsWith("INSPIRE")) {
                    final long unused = mine.stream().filter(e -> !cited.containsKey(e.key())).count();
                    state.setText(mine.isEmpty() ? "No reference yet." : mine.size() + (mine.size() == 1 ? " reference" : " references") + (unused == 0 ? ""
                        : ", " + unused + " not cited"));
                }
            }

            @Override
            public Dimension getPreferredSize() {
                return new Dimension(120, all.size() * H + 20);
            }

            @Override
            protected void paintComponent(Graphics g0) {
                final SphereCreo.Palette p = SphereCreo.palette();
                final Graphics2D g = SphereCreo.smooth(g0);
                g.setColor(p.navBg());
                g.fillRect(0, 0, getWidth(), getHeight());
                final Rectangle clip = g0.getClipBounds();
                for (int k = Math.max(0, clip.y / H); k < all.size() && k * H < clip.y + clip.height; k++) {
                    final Row r = all.get(k);
                    final int y = k * H;
                    if (k == hot) {
                        g.setColor(p.hover());
                        g.fillRect(0, y, getWidth(), H);
                    }
                    g.setColor(r.outside ? Icons.GREEN : r.cited == 0 ? SphereCreo.alpha(p.textDim(), 90) : p.accent());
                    g.fillRect(0, y + 4, 3, H - 8);
                    g.setFont(SphereCreo.UI_BOLD);
                    final FontMetrics b = g.getFontMetrics();
                    g.setColor(r.cited == 0 && !r.outside ? p.textDim() : p.text());
                    final String right = r.outside ? "+" : r.cited == 0 ? "" : r.cited + "×";
                    g.drawString(right, getWidth() - 8 - b.stringWidth(right), y + 16);
                    g.drawString(SeditAssist.cut(g, TexModel.clean(r.e.get("title").isEmpty() ? r.e.key() : r.e.get("title")), getWidth() - 26 - b.stringWidth(
                        right)), 10, y + 16);
                    g.setFont(SphereCreo.SMALL);
                    g.setColor(p.textDim());
                    g.drawString(SeditAssist.cut(g, r.e.authors(), getWidth() - 18), 10, y + 31);
                    final String where = (r.e.get("journal").isEmpty() ? r.e.get("eprint").isEmpty() ? "" : "arXiv:" + r.e.get("eprint") : r.e.get("journal") + " "
                        + r.e.get("volume")) + (r.e.get("year").isEmpty() ? "" : " (" + r.e.get("year") + ")");
                    g.drawString(SeditAssist.cut(g, TexModel.clean(where) + "   " + r.e.key(), getWidth() - 18), 10, y + 45);
                    g.setColor(p.line());
                    g.drawLine(8, y + H - 1, getWidth() - 8, y + H - 1);
                }
                if (all.isEmpty()) {
                    g.setFont(SphereCreo.SMALL);
                    g.setColor(p.textDim());
                    g.drawString("Write an arXiv number, a DOI or a name", 12, 24);
                    g.drawString("above and press Enter: INSPIRE gives", 12, 40);
                    g.drawString("the reference, ready to cite.", 12, 56);
                }
                g.dispose();
            }
        }
    }

    private static void item(JPopupMenu p, String label, Icon icon, Runnable r) {
        final JMenuItem i = new JMenuItem(label, icon);
        i.addActionListener(e -> r.run());
        p.add(i);
    }

    // ------------------------------------------------------------------
    // Quantities and relations
    // ------------------------------------------------------------------

    static final class RelationsPage extends Page {
        private static final long serialVersionUID = 1L;

        private final JTextField line;
        private final Rows rows = new Rows();
        private transient Quantity editing;

        RelationsPage(Host host) {
            super(host);
            line = SeditInsert.field("", "lumi = 139 ± 2.4 fb^{-1}, or xsec = (Nobs - Nbkg)/(eff*lumi) [fb]", null);
            line.getInputMap().put(KeyStroke.getKeyStroke("ENTER"), "enter");
            line.getActionMap().put("enter", new AbstractAction() {
                @Override
                public void actionPerformed(ActionEvent e) {
                    enter();
                }
            });
            final Button[] fx = new Button[1];
            fx[0] = new Button(Size.ICON, Icons.relations(16), "f(x)", "What a relation may call", () -> functions(fx[0]));
            final JPanel north = new JPanel(new BorderLayout());
            north.setOpaque(false);
            north.add(row(line, fx[0], new Button(Size.ICON, Icons.ok(16), "Enter", "Write it in the document (Enter)", this::enter)), BorderLayout.NORTH);
            final JPanel tools = new JPanel(new FlowLayout(FlowLayout.LEFT, 2, 0));
            tools.setOpaque(false);
            tools.setBorder(BorderFactory.createEmptyBorder(0, 2, 3, 2));
            tools.add(new Button(Size.SMALL, Icons.regenerate(16), "Regenerate", "Works out again every number that follows from others", () -> {
                final List<Edit> e = SeditRelations.regenerate(host.relations());
                host.apply(e, e.isEmpty() ? "Every number is what its relation gives." : e.size() + (e.size() == 1 ? " number was" : " numbers were")
                    + " worked out again.");
            }));
            north.add(tools, BorderLayout.SOUTH);
            add(north, BorderLayout.NORTH);
            add(scrolled(rows), BorderLayout.CENTER);
        }

        private void functions(JComponent c) {
            final JPopupMenu m = new JPopupMenu();
            final JMenu names = new JMenu("Quantities");
            names.setIcon(SeditIcons.of(16, "quantity"));
            for (Quantity q : host.relations()) {
                final JMenuItem i = new JMenuItem(q.name + "    " + q.words());
                i.addActionListener(e -> type(q.name));
                names.add(i);
            }
            if (names.getItemCount() > 0) {
                m.add(names);
                m.addSeparator();
            }
            for (SeditRelations.Call k : SeditRelations.CALLS) {
                final JMenuItem i = new JMenuItem("<html><b>" + k.name() + "</b>(" + k.args().replace("<", "&lt;") + ")&nbsp;&nbsp; <span style='color:gray'>" + k.what()
                    + "</span>");
                i.addActionListener(e -> type(k.name() + "(" + (k.args().startsWith("\"") ? k.args() : "") + ")"));
                m.add(i);
            }
            m.addSeparator();
            final JMenu more = new JMenu("Functions");
            for (String f : new String[] {"sqrt", "exp", "log", "log10", "sin", "cos", "abs", "min", "max", "norm_sf", "erf"}) {
                final JMenuItem i = new JMenuItem(f);
                i.addActionListener(e -> type(f + "()"));
                more.add(i);
            }
            m.add(more);
            m.show(c, 0, c.getHeight());
        }

        private void type(String s) {
            final String t = line.getText();
            final int at = line.getCaretPosition();
            line.setText(t.substring(0, at) + s + t.substring(at));
            line.requestFocusInWindow();
            final int in = s.endsWith("()") ? 1 : 0;
            line.setCaretPosition(at + s.length() - in);
        }

        private static final Pattern TYPED = Pattern.compile("^\\\\?([A-Za-z]+)\\s*=\\s*(.+?)\\s*$");
        private static final Pattern GIVEN = Pattern.compile("^([-+]?\\d[\\d.]*(?:[eE][-+]?\\d+)?)\\s*(?:(?:±|\\+-|\\+/-|\\\\pm)\\s*([\\d.]+))?\\s*(?:\\[([^\\]]+)\\]|([A-Za-z%].*))?$");

        private void enter() {
            final String no = put(line.getText());
            if (no == null) {
                line.setText("");
                editing = null;
            } else {
                host.say(no);
            }
        }

        /** Writes a quantity as it was typed: null when done, else why not. */
        String put(String typed) {
            final TexModel m = host.model();
            final Matcher t = TYPED.matcher(typed.strip());
            if (!t.matches()) {
                return "Write it as name = value ± error unit, or name = formula of others [unit]; a name has letters only.";
            }
            final String name = t.group(1), rest = t.group(2);
            final Matcher g = GIVEN.matcher(rest);
            String value, unit, relation = "";
            if (g.matches()) {
                value = g.group(1) + (g.group(2) == null ? "" : " \\pm " + g.group(2));
                unit = g.group(3) != null ? g.group(3) : g.group(4) == null ? "" : g.group(4);
            } else {
                final Matcher u = Pattern.compile("^(.*?)\\s*\\[([^\\]]+)\\]$").matcher(rest);
                final boolean has = u.matches();
                relation = has ? u.group(1) : rest;
                unit = has ? u.group(2) : "";
                value = "0";
            }
            Quantity was = null;
            for (Quantity q : host.relations()) {
                if (q.name.equals(name)) {
                    was = q;
                }
            }
            if (was == null && (m.defined.containsKey(name) || TexWords.known(name))) {
                return "\\" + name + " means something else already: choose another name.";
            }
            if (m.documentAt < 0) {
                return "A quantity is defined in the preamble of a LaTeX document.";
            }
            if (was != null) {
                final List<Edit> e = new ArrayList<>();
                final String u = unit.isBlank() ? was.tail : "~" + TexMath.unit(unit) + (was.head.contains("{") ? "}" : was.head.contains("$") ? "$" : "");
                final boolean bare = was.head.isBlank() && (value + u).contains("\\");
                e.add(new Edit(was.file, was.from, was.to, (bare ? "\\ensuremath{" : was.head) + value.replace("±", "\\pm") + u + (bare ? "}" : "")));
                e.add(new Edit(was.file, was.noteFrom, was.noteTo, relation.isBlank() ? "" : "% = " + relation));
                host.apply(e, "\\" + name + " was changed.");
            } else {
                final Edit e = SeditRelations.define(m, host.relations(), SeditRelations.definition(name, value, unit, relation));
                if (e == null) {
                    return "A quantity is defined in the preamble of a LaTeX document.";
                }
                host.apply(List.of(e), "\\" + name + " is defined: the document prints it wherever \\" + name + " stands.");
            }
            return null;
        }

        @Override
        void renew() {
            rows.revalidate();
            rows.repaint();
        }

        private final class Rows extends JComponent {
            private static final long serialVersionUID = 1L;

            private static final int H = 42;
            private int hot = -1;

            Rows() {
                setOpaque(true);
                final MouseAdapter m = new MouseAdapter() {
                    @Override
                    public void mousePressed(MouseEvent e) {
                        final int k = e.getY() / H;
                        final List<Quantity> all = host.relations();
                        if (k < 0 || k >= all.size()) {
                            return;
                        }
                        final Quantity q = all.get(k);
                        if (SwingUtilities.isRightMouseButton(e)) {
                            menu(q, e.getX(), e.getY());
                        } else if (e.getClickCount() == 2) {
                            insert(q);
                        } else {
                            editing = q;
                            line.setText(q.name + " = " + (q.follows() ? q.relation + unit(q, true) : q.words().replace("±", "±")));
                            rows.repaint();
                        }
                    }

                    @Override
                    public void mouseMoved(MouseEvent e) {
                        if (hot != e.getY() / H) {
                            hot = e.getY() / H;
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

            private static String unit(Quantity q, boolean brackets) {
                final Matcher u = Pattern.compile("\\\\(?:mathrm|text)\\{([^}]*(?:\\{[^}]*\\})?[^}]*)\\}").matcher(q.tail);
                return u.find() ? brackets ? " [" + u.group(1) + "]" : " " + u.group(1) : "";
            }

            private void insert(Quantity q) {
                final SeditDoc d = host.doc();
                if (d != null) {
                    final boolean math = d.math(d.pane.getSelectionStart());
                    d.insert("\\" + q.name + (math ? " " : "{}"), false);
                    d.pane.requestFocusInWindow();
                }
            }

            private void menu(Quantity q, int x, int y) {
                final JPopupMenu p = new JPopupMenu();
                item(p, "Write it in the text", SeditIcons.of(16, "quantity"), () -> insert(q));
                item(p, "Show its definition", Icons.code(16), () -> host.go(q.file, q.from));
                if (!q.follows() && !Double.isNaN(q.value)) {
                    final String number = StatCheck.fixed(q.value, Math.max(0, q.decimals));
                    item(p, "Put it wherever " + number + " is written", SeditIcons.of(16, "wand"), () -> {
                        final List<Edit> e = SeditRelations.everywhere(host.model(), number, math -> "\\" + q.name + (math ? "" : "{}"));
                        host.apply(e, e.isEmpty() ? number + " is written nowhere else." : number + " was replaced by \\" + q.name + " in " + e.size() + (e
                            .size() == 1 ? " place." : " places."));
                    });
                }
                if (q.follows()) {
                    item(p, "Keep the number, forget the relation", Icons.cancel(16), () -> host.apply(List.of(new Edit(q.file, q.noteFrom, q.noteTo, "")), "\\"
                        + q.name + " no longer follows from others."));
                }
                p.show(this, x, y);
            }

            @Override
            public Dimension getPreferredSize() {
                return new Dimension(120, Math.max(130, host.relations().size() * H + 20));
            }

            @Override
            protected void paintComponent(Graphics g0) {
                final SphereCreo.Palette p = SphereCreo.palette();
                final Graphics2D g = SphereCreo.smooth(g0);
                g.setColor(p.navBg());
                g.fillRect(0, 0, getWidth(), getHeight());
                final List<Quantity> all = host.relations();
                for (int k = 0; k < all.size(); k++) {
                    final Quantity q = all.get(k);
                    final int y = k * H;
                    if (k == hot || editing != null && editing.name.equals(q.name)) {
                        g.setColor(k == hot ? p.hover() : SphereCreo.alpha(p.accent(), 40));
                        g.fillRect(0, y, getWidth(), H);
                    }
                    // the light of the regeneration: green what is as it should be, yellow what is late, red what cannot be known
                    g.setColor(!q.trouble.isEmpty() ? Icons.RED : q.late() ? Icons.ORANGE : q.follows() ? Icons.GREEN : p.textDim());
                    if (q.follows()) {
                        g.fillOval(8, y + 8, 8, 8);
                    } else {
                        g.drawOval(8, y + 8, 7, 7);
                    }
                    g.setFont(SphereCreo.UI_BOLD);
                    g.setColor(p.text());
                    g.drawString(q.name, 22, y + 16);
                    final int x = 22 + g.getFontMetrics().stringWidth(q.name) + 8;
                    final TexMath.Formula f = TexMath.set((q.trouble.isEmpty() ? q.due() : q.body).replace("$", ""), 14, false, Map.of());
                    final double s = Math.min(1, (getWidth() - x - 30) / Math.max(1, f.width));
                    final Graphics2D v = (Graphics2D) g.create();
                    v.translate(x, y + 16);
                    v.scale(s, s);
                    f.paint(v, 0, 0, q.late() ? Icons.ORANGE : p.text());
                    v.dispose();
                    g.setFont(SphereCreo.SMALL);
                    final String n = q.uses + "×";
                    g.setColor(p.textDim());
                    g.drawString(n, getWidth() - 8 - g.getFontMetrics().stringWidth(n), y + 15);
                    g.setColor(q.trouble.isEmpty() ? p.textDim() : EditorTheme.errorSquiggle());
                    g.drawString(SeditAssist.cut(g, !q.trouble.isEmpty() ? q.trouble : q.follows() ? "= " + q.relation : "given", getWidth() - 30), 22, y + 33);
                    g.setColor(p.line());
                    g.drawLine(8, y + H - 1, getWidth() - 8, y + H - 1);
                }
                if (all.isEmpty()) {
                    g.setFont(SphereCreo.SMALL);
                    g.setColor(p.textDim());
                    final String[] t = {"A number with a name, written once:", "lumi = 139 ± 2.4 fb^{-1}", "", "A number that follows from others,", "its error propagated:",
                        "xsec = (Nobs - Nbkg)/(eff*lumi) [fb]"};
                    for (int k = 0; k < t.length; k++) {
                        g.drawString(t[k], 12, 20 + 16 * k);
                    }
                }
                g.dispose();
            }
        }
    }

    // ------------------------------------------------------------------
    // Notation
    // ------------------------------------------------------------------

    /**
     * The symbols of the document, Latin then Greek: each drawn as it is written, with what the text says it is and how
     * many times it is used. A click goes where it is said; the button writes the list of symbols at the caret.
     */
    static final class NotationPage extends Page {
        private static final long serialVersionUID = 1L;

        private final JTextField find;
        private final Rows rows = new Rows();
        private final JLabel state = new JLabel(" ");
        private transient List<TexNotation.Symbol> shown = List.of();
        private final transient Map<String, TexMath.Formula> drawn = new HashMap<>();

        NotationPage(Host host) {
            super(host);
            find = SeditInsert.field("", "A symbol, or a word of what it is", s -> renew());
            final Button list = new Button(Size.ICON, Icons.list(16), "List of symbols", "Write the list of symbols at the caret, each with what it is: Tab"
                + " goes to those left to explain", this::writeList);
            final JPanel north = new JPanel(new BorderLayout());
            north.setOpaque(false);
            north.add(row(find, list), BorderLayout.NORTH);
            state.setFont(SphereCreo.SMALL);
            state.setForeground(SphereCreo.palette().textDim());
            state.setBorder(BorderFactory.createEmptyBorder(0, 10, 3, 6));
            north.add(state, BorderLayout.SOUTH);
            add(north, BorderLayout.NORTH);
            add(scrolled(rows), BorderLayout.CENTER);
        }

        @Override
        void renew() {
            final TexModel m = host.model();
            final String q = find.getText().strip().toLowerCase(Locale.ROOT);
            final List<TexNotation.Symbol> all = new ArrayList<>();
            int unsaid = 0;
            if (m != null) {
                final Map<String, TexNotation.Symbol> every = TexNotation.of(m);
                for (TexNotation.Symbol y : every.values()) {
                    if (TexNotation.listed(y, every) && (q.isEmpty() || (y.name + " " + y.meaning).toLowerCase(Locale.ROOT).contains(q))) {
                        all.add(y);
                        unsaid += y.meaning.isEmpty() ? 1 : 0;
                    }
                }
                all.sort(TexNotation.ORDER);
            }
            shown = all;
            if (drawn.size() > 600) {
                drawn.clear();
            }
            state.setText(m == null ? " " : all.size() + (all.size() == 1 ? " symbol" : " symbols") + (unsaid > 0 ? ", " + unsaid + " not explained" : ""));
            rows.revalidate();
            rows.repaint();
        }

        private void writeList() {
            final SeditDoc d = host.doc();
            final TexModel m = host.model();
            if (d == null || m == null || TexNotation.of(m).isEmpty()) {
                host.say(d == null ? "Open a document first." : "The formulas of this document hold no symbol yet.");
                return;
            }
            d.insert(TexNotation.list(m, d.mode == SeditDoc.Mode.MARKDOWN), true);
            d.pane.requestFocusInWindow();
            host.say("The list of symbols is written: Tab goes to each meaning left to write.");
        }

        private void menu(TexNotation.Symbol y, int x, int at) {
            final JPopupMenu p = new JPopupMenu();
            if (y.said != null) {
                item(p, "Go to where it is said", Icons.code(16), () -> host.go(y.said.file(), y.said.from()));
            }
            item(p, "Go to its first use", SeditIcons.of(16, "equation"), () -> host.go(y.first.file(), y.first.from()));
            item(p, "Write it at the caret", SeditIcons.of(16, "quantity"), () -> {
                final SeditDoc d = host.doc();
                if (d != null) {
                    final String t = y.tex();
                    d.insert(d.math(d.pane.getSelectionStart()) ? t : "$" + t + "$", false);
                    d.pane.requestFocusInWindow();
                }
            });
            if (y.spellings.size() > 1) {
                p.addSeparator();
                for (TexNotation.Spelling s : y.spellings.values()) {
                    item(p, "Write it as " + s.tex + " everywhere", SeditIcons.of(16, "wand"), () -> {
                        final List<Edit> e = new ArrayList<>();
                        for (TexNotation.Spelling o : y.spellings.values()) {
                            if (o != s) {
                                for (TexNotation.Place q : o.places) {
                                    e.add(new Edit(q.file(), q.from(), q.to(), s.tex));
                                }
                            }
                        }
                        host.apply(e, y.name + " is written " + s.tex + " everywhere: " + e.size() + (e.size() == 1 ? " place." : " places."));
                    });
                }
            }
            p.show(rows, x, at);
        }

        private final class Rows extends JComponent {
            private static final long serialVersionUID = 1L;

            private static final int H = 40;
            private int hot = -1;

            Rows() {
                setOpaque(true);
                ToolTipManager.sharedInstance().registerComponent(this);
                final MouseAdapter m = new MouseAdapter() {
                    @Override
                    public void mousePressed(MouseEvent e) {
                        final int k = e.getY() / H;
                        if (k < 0 || k >= shown.size()) {
                            return;
                        }
                        final TexNotation.Symbol y = shown.get(k);
                        if (SwingUtilities.isRightMouseButton(e)) {
                            menu(y, e.getX(), e.getY());
                        } else if (y.where() != null) {
                            host.go(y.where().file(), y.where().from());
                        }
                    }

                    @Override
                    public void mouseMoved(MouseEvent e) {
                        if (hot != e.getY() / H) {
                            hot = e.getY() / H;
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

            @Override
            public String getToolTipText(MouseEvent e) {
                final int k = e.getY() / H;
                if (k < 0 || k >= shown.size()) {
                    return null;
                }
                final TexNotation.Symbol y = shown.get(k);
                final StringBuilder b = new StringBuilder("<html>");
                b.append(y.said != null ? "Said on line " + TexNotation.line(host.model(), y.said) : "Never said what it is").append("; first used on line ")
                    .append(TexNotation.line(host.model(), y.first));
                if (y.spellings.size() > 1) {
                    b.append("<br>Written as ");
                    int n = 0;
                    for (TexNotation.Spelling s : y.spellings.values()) {
                        b.append(n++ == 0 ? "" : ", ").append(s.tex.replace("&", "&amp;").replace("<", "&lt;")).append(" (").append(s.places.size()).append(")");
                    }
                }
                for (String o : y.others.keySet()) {
                    b.append("<br>Also said to be ").append(o.replace("&", "&amp;").replace("<", "&lt;"));
                }
                return b.append("<br>Right click: go to it, write it, write it one way").toString();
            }

            @Override
            public Dimension getPreferredSize() {
                return new Dimension(120, Math.max(130, shown.size() * H + 20));
            }

            @Override
            protected void paintComponent(Graphics g0) {
                final SphereCreo.Palette p = SphereCreo.palette();
                final Graphics2D g = SphereCreo.smooth(g0);
                g.setColor(p.navBg());
                g.fillRect(0, 0, getWidth(), getHeight());
                final TexModel m = host.model();
                final Rectangle clip = g0.getClipBounds();
                for (int k = Math.max(0, clip.y / H); k < shown.size() && k * H < clip.y + clip.height; k++) {
                    final TexNotation.Symbol y = shown.get(k);
                    final int top = k * H;
                    if (k == hot) {
                        g.setColor(p.hover());
                        g.fillRect(0, top, getWidth(), H);
                    }
                    // the symbol, drawn as the document prints it
                    final String tex = y.tex();
                    final TexMath.Formula f = drawn.computeIfAbsent(tex, t -> TexMath.set(t, 17, false, m == null ? Map.of() : m.macros));
                    final double s = Math.min(1, 66 / Math.max(1, f.width));
                    final Graphics2D v = (Graphics2D) g.create();
                    v.translate(10, top + H / 2.0 + (f.height - f.depth) * s / 2);
                    v.scale(s, s);
                    f.paint(v, 0, 0, p.text());
                    v.dispose();
                    final int x = 84;
                    g.setFont(SphereCreo.UI);
                    final String n = y.uses + "×";
                    g.setFont(SphereCreo.SMALL);
                    g.setColor(p.textDim());
                    g.drawString(n, getWidth() - 8 - g.getFontMetrics().stringWidth(n), top + 16);
                    g.setFont(SphereCreo.UI);
                    g.setColor(y.meaning.isEmpty() ? Icons.ORANGE : p.text());
                    g.drawString(SeditAssist.cut(g, y.meaning.isEmpty() ? "not explained" : y.meaning, getWidth() - x - 34), x, top + 17);
                    g.setFont(SphereCreo.SMALL);
                    g.setColor(!y.others.isEmpty() || y.spellings.size() > 1 ? Icons.ORANGE : p.textDim());
                    final String under = !y.others.isEmpty() ? "also said to be " + y.others.keySet().iterator().next() : y.spellings.size() > 1 ? "written in "
                        + y.spellings.size() + " ways" : y.said != null ? "line " + TexNotation.line(m, y.said) : "first on line " + TexNotation.line(m, y.first);
                    g.drawString(SeditAssist.cut(g, under, getWidth() - x - 10), x, top + 32);
                    g.setColor(p.line());
                    g.drawLine(8, top + H - 1, getWidth() - 8, top + H - 1);
                }
                if (shown.isEmpty()) {
                    g.setFont(SphereCreo.SMALL);
                    g.setColor(p.textDim());
                    final String[] t = {"The symbols of the formulas appear here,", "each with what the text says it is:", "", "“where $\\sigma$ is the cross section”,",
                        "“the transverse momentum $p_T$”."};
                    for (int k = 0; k < t.length; k++) {
                        g.drawString(t[k], 12, 20 + 16 * k);
                    }
                }
                g.dispose();
            }
        }

        private static void item(JPopupMenu p, String label, Icon icon, Runnable r) {
            final JMenuItem i = new JMenuItem(label, icon);
            i.addActionListener(e -> r.run());
            p.add(i);
        }
    }

    // ------------------------------------------------------------------
    // Files
    // ------------------------------------------------------------------

    static final class FilesPage extends Page {
        private static final long serialVersionUID = 1L;

        private final Rows rows = new Rows();

        private record Row(Path file, String name, int depth, boolean missing) {
        }

        FilesPage(Host host) {
            super(host);
            add(scrolled(rows), BorderLayout.CENTER);
        }

        @Override
        void renew() {
            rows.lay();
            rows.revalidate();
            rows.repaint();
        }

        private static final Pattern KNOWN = Pattern.compile("(?i).*\\.(?:tex|ltx|bib|md|txt|sty|cls|csv|tsv|dat|pdf|png|jpe?g|eps)");
        private static final Pattern PICTURE = Pattern.compile("(?i).*\\.(?:pdf|png|jpe?g|eps)");

        private final class Rows extends JComponent {
            private static final long serialVersionUID = 1L;

            private final transient List<Row> all = new ArrayList<>();
            private int hot = -1;
            private transient Path read;
            private long when;

            Rows() {
                setOpaque(true);
                final MouseAdapter m = new MouseAdapter() {
                    @Override
                    public void mousePressed(MouseEvent e) {
                        final int k = at(e.getY());
                        if (k < 0 || all.get(k).missing || Files.isDirectory(all.get(k).file)) {
                            return;
                        }
                        final Path f = all.get(k).file;
                        if (SwingUtilities.isRightMouseButton(e) && PICTURE.matcher(f.toString()).matches()) {
                            final JPopupMenu p = new JPopupMenu();
                            item(p, "Put it in the document", SeditIcons.of(16, "figure"), () -> host.figure(List.of(f)));
                            item(p, "Show it", SeditIcons.of(16, "pdf"), () -> host.open(f));
                            p.show(Rows.this, e.getX(), e.getY());
                        } else if (e.getClickCount() == 2) {
                            if (PICTURE.matcher(f.toString()).matches() && !f.toString().toLowerCase(Locale.ROOT).endsWith(".pdf")) {
                                host.figure(List.of(f));
                            } else {
                                host.open(f);
                            }
                        }
                    }

                    @Override
                    public void mouseMoved(MouseEvent e) {
                        if (at(e.getY()) != hot) {
                            hot = at(e.getY());
                            setToolTipText(hot < 0 ? null : all.get(hot).file.toString());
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

            private int tall(Row r) {
                return PICTURE.matcher(r.name).matches() && !r.missing ? 44 : 23;
            }

            private int at(int y) {
                int top = 0;
                for (int k = 0; k < all.size(); k++) {
                    top += tall(all.get(k));
                    if (y < top) {
                        return k;
                    }
                }
                return -1;
            }

            void lay() {
                final TexModel m = host.model();
                if (m == null) {
                    all.clear();
                    return;
                }
                final Path folder = m.folder();
                // the disk is looked at now and then only: this is called as one types
                if (folder.equals(read) && System.currentTimeMillis() - when < 3000) {
                    return;
                }
                read = folder;
                when = System.currentTimeMillis();
                all.clear();
                for (TexModel.Ref g : m.graphics) {
                    if (m.picture(g.name()) == null && !g.name().isBlank()) {
                        all.add(new Row(folder.resolve(g.name()), g.name(), 0, true));
                    }
                }
                final List<Path> in = new ArrayList<>();
                list(folder, in);
                final List<Path> folders = in.stream().filter(Files::isDirectory).sorted(Comparator.comparing(p -> p.toString().toLowerCase(Locale.ROOT))).toList();
                for (Path p : in) {
                    if (!Files.isDirectory(p)) {
                        all.add(new Row(p, p.getFileName().toString(), 0, false));
                    }
                }
                for (Path d : folders) {
                    final List<Path> under = new ArrayList<>();
                    list(d, under);
                    under.removeIf(Files::isDirectory);
                    if (!under.isEmpty()) {
                        all.add(new Row(d, d.getFileName() + "/", 0, false));
                        under.stream().limit(80).forEach(p -> all.add(new Row(p, p.getFileName().toString(), 1, false)));
                    }
                }
            }

            private static void list(Path folder, List<Path> out) {
                try (Stream<Path> s = Files.list(folder)) {
                    s.filter(p -> !p.getFileName().toString().startsWith(".") && (Files.isDirectory(p) || KNOWN.matcher(p.toString()).matches())).sorted(Comparator
                        .comparing(p -> p.getFileName().toString().toLowerCase(Locale.ROOT))).limit(300).forEach(out::add);
                } catch (IOException | java.io.UncheckedIOException e) {
                    // a folder that cannot be read shows nothing
                }
            }

            @Override
            public Dimension getPreferredSize() {
                return new Dimension(120, all.stream().mapToInt(this::tall).sum() + 20);
            }

            @Override
            protected void paintComponent(Graphics g0) {
                final SphereCreo.Palette p = SphereCreo.palette();
                final Graphics2D g = SphereCreo.smooth(g0);
                g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
                g.setColor(p.navBg());
                g.fillRect(0, 0, getWidth(), getHeight());
                final TexModel m = host.model();
                final Rectangle clip = g0.getClipBounds();
                int y = 0;
                for (int k = 0; k < all.size(); k++) {
                    final Row r = all.get(k);
                    final int h = tall(r);
                    if (y + h >= clip.y && y <= clip.y + clip.height) {
                        if (k == hot) {
                            g.setColor(p.hover());
                            g.fillRect(0, y, getWidth(), h);
                        }
                        int x = 8 + 14 * r.depth;
                        final boolean folder = r.name.endsWith("/"), used = m != null && m.sources.containsKey(r.file);
                        if (h > 30) {
                            final BufferedImage b = SeditAssist.thumbnail(r.file, 120, this::repaint);
                            g.setColor(Color.WHITE);
                            g.fillRect(x, y + 3, 52, 38);
                            if (b != null) {
                                final double s = Math.min(52.0 / b.getWidth(), 38.0 / b.getHeight());
                                final int w = (int) (b.getWidth() * s), t = (int) (b.getHeight() * s);
                                g.drawImage(b, x + (52 - w) / 2, y + 3 + (38 - t) / 2, w, t, null);
                            }
                            g.setColor(p.line());
                            g.drawRect(x, y + 3, 52, 38);
                            x += 60;
                        } else {
                            (folder ? Icons.file(16, "open") : SeditIcons.of(16, r.name.endsWith(".bib") ? "references" : r.name.endsWith(".md") ? "markdown"
                                : r.name.matches(".*\\.(?:csv|tsv|dat)") ? "table" : "paper")).paintIcon(this, g, x, y + 3);
                            x += 22;
                        }
                        g.setFont(used || folder ? SphereCreo.UI_BOLD : SphereCreo.UI);
                        g.setColor(r.missing ? EditorTheme.errorSquiggle() : p.text());
                        g.drawString(SeditAssist.cut(g, r.name + (r.missing ? "  is missing" : ""), getWidth() - x - 6), x, y + h / 2 + 5);
                    }
                    y += h;
                }
                g.dispose();
            }
        }
    }
}
