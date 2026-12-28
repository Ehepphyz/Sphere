package com.sphere.core.snn.graph;

import com.sphere.core.commands.components.editor.CodeTextPane;
import com.sphere.core.commands.components.editor.LanguageSpec;
import com.sphere.core.commands.components.editor.SyntaxHighlighter;
import com.sphere.core.snn.feynman.FeynCode;
import com.sphere.core.snn.feynman.FeynDiagram;
import com.sphere.core.snn.feynman.FeynExport;
import com.sphere.core.snn.feynman.FeynGeometry;
import com.sphere.core.snn.feynman.FeynMarkup;
import com.sphere.core.snn.feynman.FeynPainter;
import java.awt.BasicStroke;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GridLayout;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.awt.event.ActionEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.RoundRectangle2D;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.ButtonGroup;
import javax.swing.Icon;
import javax.swing.JCheckBox;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JRadioButton;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.SwingConstants;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;

/**
 * "Send to...": every place the studio's diagrams can go, side by side, to choose from -- a PDF (a page each, or a
 * contact sheet), a program in C++, ROOT, Python or Julia, a LaTeX document, the ':snn' graph -- each with what it
 * will make shown before it is made: the program as it will be written, the pages as they will be printed.
 */
final class FeynSendDialog extends JDialog {

    private static final long serialVersionUID = 1L;

    /** A place the diagrams can go. */
    private record Place(String key, String title, String note, Icon icon) {
    }

    private final FeynStudio studio;
    private final transient List<Place> places = new ArrayList<>();
    private final transient Map<String, Tile> tiles = new LinkedHashMap<>();
    private final JPanel details = new JPanel(new CardLayout());
    private final transient Map<String, CodeTextPane> codes = new LinkedHashMap<>();
    private final JLabel heading = new JLabel();
    private final JLabel note = new JLabel();
    private final JTextField name = new JTextField();
    private final JCheckBox embed = new JCheckBox("The library inside the program", true);
    private final JCheckBox momenta = new JCheckBox("The momenta along the lines", false);
    private final JCheckBox rootCell = new JCheckBox("The cell's C++ draws with ROOT", false);
    private final JRadioButton one = new JRadioButton("This diagram");
    private final JRadioButton all = new JRadioButton();
    private final Pages pages = new Pages();
    private final JPanel actions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
    private String chosen;

    FeynSendDialog(FeynStudio studio, String preselect) {
        super(studio, "Send the diagrams to...", true);
        this.studio = studio;
        setSize(1120, 720);
        setMinimumSize(new Dimension(860, 560));
        setLocationRelativeTo(studio);
        places.add(new Place("pdf", "PDF", "A page each, its letters vectors: for a paper, a talk, a poster", FeynIcons.of("pdf", 30)));
        places.add(new Place("sheet", "Contact sheet", "Several diagrams to an A4 page, each with its words", FeynIcons.of("sheet", 30)));
        places.add(new Place(FeynCode.Language.CPP.name(), "C++ program", FeynCode.Language.CPP.note, CreoLook.icon("cpp", 30)));
        places.add(new Place(FeynCode.Language.ROOT.name(), "ROOT macro", FeynCode.Language.ROOT.note, FeynIcons.of("root", 30)));
        places.add(new Place(FeynCode.Language.PYTHON.name(), "Python program", FeynCode.Language.PYTHON.note, CreoLook.icon("python", 30)));
        places.add(new Place(FeynCode.Language.JULIA.name(), "Julia program", FeynCode.Language.JULIA.note, CreoLook.icon("julia", 30)));
        places.add(new Place("graph", ":snn graph", "A cell of the network drawing them at the end of a run, in the graph's language",
            FeynIcons.of("graph", 30)));
        places.add(new Place("tikz", "LaTeX (TikZ)", "A standalone document: a tikzpicture each, to paste into a paper",
            FeynIcons.of("tikz", 30)));

        final JPanel root = new JPanel(new BorderLayout());
        // the top: what is sent
        final JPanel top = new JPanel(new BorderLayout());
        top.setBorder(BorderFactory.createEmptyBorder(12, 16, 8, 16));
        final JLabel title = new JLabel("Where do the diagrams go?", FeynIcons.of("sendto", 30), SwingConstants.LEFT);
        title.setFont(CreoLook.ui(17f, true));
        title.setIconTextGap(10);
        top.add(title, BorderLayout.CENTER);
        final JPanel scope = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 4));
        scope.setOpaque(false);
        all.setText("Every diagram (" + studio.count() + ")");
        final ButtonGroup g = new ButtonGroup();
        g.add(one);
        g.add(all);
        (studio.allScope && studio.count() > 1 ? all : one).setSelected(true);
        one.addActionListener(e -> update());
        all.addActionListener(e -> update());
        for (JRadioButton b : new JRadioButton[]{one, all}) {
            b.setOpaque(false);
            b.setFont(CreoLook.ui(12f, false));
            scope.add(b);
        }
        top.add(scope, BorderLayout.EAST);
        root.add(top, BorderLayout.NORTH);

        // the left: the places, as tiles
        final JPanel list = new JPanel(new GridLayout(0, 1, 0, 4));
        list.setBorder(BorderFactory.createEmptyBorder(4, 12, 12, 8));
        for (Place p : places) {
            final Tile t = new Tile(p);
            tiles.put(p.key(), t);
            list.add(t);
        }
        final JPanel listBox = new JPanel(new BorderLayout());
        listBox.add(list, BorderLayout.NORTH);
        final JScrollPane listScroll = new JScrollPane(listBox);
        listScroll.setBorder(BorderFactory.createEmptyBorder());
        listScroll.setPreferredSize(new Dimension(330, 100));
        listScroll.getVerticalScrollBar().setUnitIncrement(16);
        root.add(listScroll, BorderLayout.WEST);

        // the right: the place chosen, what it will make, the options, the commands
        final JPanel right = new JPanel(new BorderLayout(0, 8));
        right.setBorder(BorderFactory.createEmptyBorder(4, 8, 12, 16));
        final JPanel head = new JPanel(new BorderLayout(0, 2));
        heading.setFont(CreoLook.ui(15f, true));
        note.setFont(CreoLook.ui(12f, false));
        note.putClientProperty("tone", "dim");
        head.add(heading, BorderLayout.NORTH);
        head.add(note, BorderLayout.CENTER);
        final JPanel opts = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 2));
        final JLabel nl = new JLabel("Name");
        nl.setFont(CreoLook.ui(12f, false));
        opts.add(nl);
        name.setText(studio.baseName());
        name.setColumns(18);
        name.setToolTipText("The files' name (and the ROOT macro's function): letters, digits and _");
        name.getDocument().addDocumentListener(new DocumentListener() {
            @Override
            public void insertUpdate(DocumentEvent e) {
                update();
            }

            @Override
            public void removeUpdate(DocumentEvent e) {
                update();
            }

            @Override
            public void changedUpdate(DocumentEvent e) {
            }
        });
        opts.add(name);
        embed.setSelected(studio.embed);
        momenta.setSelected(studio.drawing().momenta());
        rootCell.setSelected(studio.rootCell);
        for (JCheckBox c : new JCheckBox[]{embed, momenta, rootCell}) {
            c.setOpaque(false);
            c.setFont(CreoLook.ui(12f, false));
            c.addActionListener(e -> update());
            opts.add(c);
        }
        head.add(opts, BorderLayout.SOUTH);
        right.add(head, BorderLayout.NORTH);
        details.add(pages, "pages");
        for (Place p : places) {
            if (p.key().equals("pdf") || p.key().equals("sheet")) {
                continue;
            }
            final CodeTextPane area = new CodeTextPane();
            area.applyTheme();
            final LanguageSpec spec = p.key().equals("tikz") ? LanguageSpec.LATEX : p.key().equals("PYTHON") ? LanguageSpec.PYTHON
                : p.key().equals("JULIA") ? LanguageSpec.JULIA : LanguageSpec.CPP;
            area.setSyntax(new SyntaxHighlighter(area, spec));
            area.setLanguage(spec);
            area.setEditable(false);
            codes.put(p.key(), area);
            final JScrollPane sp = new JScrollPane(area);
            sp.setBorder(BorderFactory.createLineBorder(CreoLook.line()));
            details.add(sp, p.key());
        }
        right.add(details, BorderLayout.CENTER);
        final JPanel foot = new JPanel(new BorderLayout());
        foot.add(actions, BorderLayout.EAST);
        final GraphWindow.Flat close = CreoRibbon.small("Close", FeynIcons.of("close", 18), "Back to the studio (Esc)", this::dispose);
        final JPanel left = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        left.add(close);
        foot.add(left, BorderLayout.WEST);
        right.add(foot, BorderLayout.SOUTH);
        root.add(right, BorderLayout.CENTER);
        setContentPane(root);
        getRootPane().getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW).put(KeyStroke.getKeyStroke("ESCAPE"), "close");
        getRootPane().getActionMap().put("close", new AbstractAction() {
            private static final long serialVersionUID = 1L;

            @Override
            public void actionPerformed(ActionEvent e) {
                dispose();
            }
        });
        CreoRibbon.restyle(root, null);
        choose(preselect != null && tiles.containsKey(preselect) ? preselect : "pdf");
    }

    private List<FeynDiagram> diagrams() {
        return studio.diagrams(all.isSelected());
    }

    private FeynCode.Options options() {
        return new FeynCode.Options(name.getText().isBlank() ? studio.baseName() : name.getText(), embed.isSelected(), momenta.isSelected());
    }

    private FeynGeometry.Options drawing() {
        final FeynGeometry.Options o = studio.drawing();
        return new FeynGeometry.Options(o.labels(), momenta.isSelected(), o.vertexDots(), o.textScale(), null);
    }

    private void choose(String key) {
        chosen = key;
        for (Tile t : tiles.values()) {
            t.repaint();
        }
        update();
    }

    /** The place chosen shown again: its words, its options, what it will make, its commands. */
    private void update() {
        if (chosen == null) {
            return;
        }
        final Place p = places.stream().filter(x -> x.key().equals(chosen)).findFirst().orElse(places.get(0));
        final List<FeynDiagram> ds = diagrams();
        heading.setText(p.title() + "  ·  " + ds.size() + " diagram" + (ds.size() == 1 ? "" : "s"));
        note.setText(p.note());
        final boolean program = codes.containsKey(chosen) && !chosen.equals("graph") && !chosen.equals("tikz");
        embed.setVisible(program && !chosen.equals(FeynCode.Language.ROOT.name()));
        rootCell.setVisible(chosen.equals("graph"));
        name.setEnabled(!chosen.equals("graph"));
        actions.removeAll();
        final CardLayout cards = (CardLayout) details.getLayout();
        switch (chosen) {
            case "pdf", "sheet" -> {
                final boolean sheet = chosen.equals("sheet");
                pages.show(ds, drawing(), sheet);
                cards.show(details, "pages");
                actions.add(primary(sheet ? "Save the contact sheet..." : "Save the PDF...", FeynIcons.of(sheet ? "sheet" : "pdf", 18), () -> {
                    studio.exportPdf(ds, sheet, name.getText().isBlank() ? studio.baseName() : name.getText() + (sheet ? "_sheet" : ""));
                    dispose();
                }));
            }
            case "graph" -> {
                final FeynCode.Cell c = FeynCode.cell(ds, rootCell.isSelected());
                final StringBuilder b = new StringBuilder();
                b.append("// ").append(c.title()).append(": a cell of the :snn graph (role: result), drawing at the end of a run\n");
                b.append("// needs: ").append(c.neurons().isEmpty() ? "nothing but its library" : String.join(", ", c.neurons())).append("\n\n");
                for (Map.Entry<String, Map<String, String>> lang : c.code().entrySet()) {
                    b.append("// ======== ").append(lang.getKey()).append(" ========\n");
                    final List<String> libs = c.libraries().getOrDefault(lang.getKey(), List.of());
                    if (!libs.isEmpty()) {
                        b.append("// libraries: ").append(String.join(" · ", libs)).append('\n');
                    }
                    for (Map.Entry<String, String> sec : lang.getValue().entrySet()) {
                        b.append("// --- ").append(sec.getKey()).append(" ---\n").append(sec.getValue().strip()).append("\n\n");
                    }
                }
                setCode("graph", b.toString());
                cards.show(details, "graph");
                actions.add(primary("Insert into the graph", FeynIcons.of("graph", 18), () -> {
                    studio.rootCell = rootCell.isSelected();
                    studio.insertIntoGraph(ds, rootCell.isSelected());
                    dispose();
                }));
            }
            case "tikz" -> {
                setCode("tikz", FeynExport.tikzDocument(ds, drawing()));
                cards.show(details, "tikz");
                actions.add(CreoRibbon.small("Copy", FeynIcons.of("copy", 18), "The whole document in the clipboard", () -> {
                    Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(codes.get("tikz").getText()), null);
                    studio.hint("The TikZ document is in the clipboard");
                }));
                actions.add(primary("Save the .tex...", FeynIcons.of("tikz", 18), () -> {
                    final java.nio.file.Path f = studio.chooseSave("Save as LaTeX", name.getText().isBlank() ? studio.baseName()
                        : name.getText(), "tex", "LaTeX (TikZ)");
                    if (f != null) {
                        try {
                            FeynExport.write(f, ds, drawing());
                            studio.say("Written: " + f, false);
                            dispose();
                        } catch (java.io.IOException | RuntimeException e) {
                            studio.say(f + " could not be written: " + e.getMessage(), true);
                        }
                    }
                }));
            }
            default -> {
                final FeynCode.Language lang = FeynCode.Language.valueOf(chosen);
                final FeynCode.Options o = options();
                String code;
                try {
                    code = FeynCode.program(lang, ds, o);
                } catch (RuntimeException e) {
                    code = "// the program could not be written: " + e;
                }
                setCode(chosen, code);
                cards.show(details, chosen);
                note.setText(p.note() + "   ·   " + FeynCode.fileName(lang, o) + ", " + code.lines().count() + " lines");
                actions.add(CreoRibbon.small("Copy", FeynIcons.of("copy", 18), "The program in the clipboard", () -> {
                    studio.copyProgram(lang, ds, options());
                }));
                actions.add(CreoRibbon.small("Save as...", FeynIcons.of("save", 18), "The program in a file of your choice", () -> {
                    studio.saveProgram(lang, ds, options());
                }));
                actions.add(primary("Open in SphereCoder", CreoLook.icon("scode", 18), () -> {
                    studio.openProgram(lang, ds, options());
                    dispose();
                }));
            }
        }
        CreoRibbon.restyle(actions, null);
        actions.revalidate();
        actions.repaint();
    }

    private void setCode(String key, String text) {
        final CodeTextPane area = codes.get(key);
        if (!text.equals(area.getText())) {
            area.setText(text);
            area.setCaretPosition(0);
        }
    }

    /** The command a place is for: a button that stands out (Creo's green, as its File tab). */
    private static JComponent primary(String text, Icon icon, Runnable r) {
        final GraphWindow.Flat b = CreoRibbon.small(text, icon, text, r) ;
        b.setFont(CreoLook.ui(12.5f, true));
        b.on = true;
        b.setBorder(BorderFactory.createEmptyBorder(6, 12, 6, 14));
        return b;
    }

    /** A place to send the diagrams to: its icon, its name, its words; framed when chosen. */
    private final class Tile extends JComponent {
        private static final long serialVersionUID = 1L;
        private final transient Place place;
        private boolean hover;

        Tile(Place place) {
            this.place = place;
            setPreferredSize(new Dimension(300, 66));
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            setToolTipText(place.note());
            addMouseListener(new MouseAdapter() {
                @Override
                public void mousePressed(MouseEvent e) {
                    choose(place.key());
                }

                @Override
                public void mouseClicked(MouseEvent e) {
                    if (e.getClickCount() == 2 && actions.getComponentCount() > 0
                        && actions.getComponent(actions.getComponentCount() - 1) instanceof GraphWindow.Flat f) {
                        f.doClick();
                    }
                }

                @Override
                public void mouseEntered(MouseEvent e) {
                    hover = true;
                    repaint();
                }

                @Override
                public void mouseExited(MouseEvent e) {
                    hover = false;
                    repaint();
                }
            });
        }

        @Override
        protected void paintComponent(Graphics g0) {
            final Graphics2D g = (Graphics2D) g0.create();
            CreoLook.smooth(g);
            final boolean on = place.key().equals(chosen);
            final RoundRectangle2D r = new RoundRectangle2D.Double(1, 1, getWidth() - 3, getHeight() - 3, 10, 10);
            g.setColor(on ? CreoLook.tint(CreoLook.selected(), 0.16f) : hover ? CreoLook.tint(CreoLook.preselected(), 0.12f)
                : CreoLook.panel());
            g.fill(r);
            g.setColor(on ? CreoLook.selected() : hover ? CreoLook.preselected() : CreoLook.line());
            g.setStroke(new BasicStroke(on ? 2f : 1f));
            g.draw(r);
            place.icon().paintIcon(this, g, 12, (getHeight() - 30) / 2);
            g.setColor(CreoLook.text());
            g.setFont(CreoLook.ui(13f, true));
            CreoLook.drawString(g, place.title(), 54, 22);
            g.setFont(CreoLook.ui(11f, false));
            g.setColor(CreoLook.dim());
            // its words on two lines at most, cut between words
            final int w = getWidth() - 64;
            final String[] words = place.note().split(" ");
            final StringBuilder first = new StringBuilder();
            int k = 0;
            while (k < words.length && CreoLook.width(g, first + (first.isEmpty() ? "" : " ") + words[k]) <= w) {
                first.append(first.isEmpty() ? "" : " ").append(words[k++]);
            }
            String second = String.join(" ", java.util.Arrays.copyOfRange(words, k, words.length));
            if (CreoLook.width(g, second) > w) {
                while (second.length() > 1 && CreoLook.width(g, second + "…") > w) {
                    second = second.substring(0, second.length() - 1);
                }
                second = second + "…";
            }
            CreoLook.drawString(g, first.toString(), 54, 39);
            CreoLook.drawString(g, second, 54, 54);
            g.dispose();
        }
    }

    /** The pages a PDF will have: a diagram a page, or several to an A4 sheet. */
    private static final class Pages extends JComponent {
        private static final long serialVersionUID = 1L;
        private transient List<FeynDiagram> ds = List.of();
        private final transient List<FeynGeometry> geos = new ArrayList<>();
        private boolean sheet;

        void show(List<FeynDiagram> ds, FeynGeometry.Options o, boolean sheet) {
            this.ds = ds;
            this.sheet = sheet;
            geos.clear();
            for (FeynDiagram d : ds) {
                geos.add(FeynGeometry.of(d, o.withCaption(null)));
            }
            repaint();
        }

        @Override
        protected void paintComponent(Graphics g0) {
            final Graphics2D g = (Graphics2D) g0.create();
            CreoLook.smooth(g);
            CreoLook.background(g, getWidth(), getHeight());
            if (ds.isEmpty()) {
                g.dispose();
                return;
            }
            if (sheet) {
                // A4 pages of two columns, as the contact sheet sets them
                final int per = 6;
                final int pagesN = (ds.size() + per - 1) / per;
                final int ph = getHeight() - 40;
                final int pw = (int) (ph / 1.414);
                final int shown = Math.max(1, Math.min(pagesN, (getWidth() - 20) / (pw + 16)));
                for (int k = 0; k < shown; k++) {
                    final int x0 = 20 + k * (pw + 16);
                    paper(g, x0, 20, pw, ph);
                    for (int j = 0; j < per; j++) {
                        final int i = k * per + j;
                        if (i >= ds.size()) {
                            break;
                        }
                        final double cw = (pw - 30) / 2.0;
                        final double ch = (ph - 40) / 3.0;
                        final double cx = x0 + 12 + (j % 2) * (cw + 6);
                        final double cy = 26 + (j / 2) * ch;
                        cell(g, i, cx, cy, cw, ch - 16);
                    }
                }
                if (pagesN > shown) {
                    g.setColor(CreoLook.text());
                    g.setFont(CreoLook.ui(12f, true));
                    CreoLook.drawString(g, "+ " + (pagesN - shown) + " page" + (pagesN - shown == 1 ? "" : "s"), getWidth() - 110,
                        getHeight() - 14);
                }
            } else {
                // a page each, as many as are seen
                final int cols = Math.min(ds.size(), Math.max(1, getWidth() / 260));
                final int rows = Math.max(1, Math.min((ds.size() + cols - 1) / cols, Math.max(1, (getHeight() - 20) / 170)));
                final double cw = (getWidth() - 20.0 - (cols - 1) * 12) / cols;
                final double ch = (getHeight() - 20.0 - (rows - 1) * 12) / rows;
                for (int i = 0; i < Math.min(ds.size(), cols * rows); i++) {
                    final double x = 10 + (i % cols) * (cw + 12);
                    final double y = 10 + (i / cols) * (ch + 12);
                    paper(g, (int) x, (int) y, (int) cw, (int) ch);
                    cell(g, i, x + 6, y + 4, cw - 12, ch - 22);
                }
                if (ds.size() > cols * rows) {
                    g.setColor(CreoLook.text());
                    g.setFont(CreoLook.ui(12f, true));
                    CreoLook.drawString(g, "+ " + (ds.size() - cols * rows) + " more", getWidth() - 90, getHeight() - 14);
                }
            }
            g.dispose();
        }

        private static void paper(Graphics2D g, int x, int y, int w, int h) {
            g.setColor(new Color(0, 0, 0, 30));
            g.fillRect(x + 3, y + 4, w, h);
            g.setColor(Color.WHITE);
            g.fillRect(x, y, w, h);
            g.setColor(new Color(0xC8CED6));
            g.drawRect(x, y, w, h);
        }

        private void cell(Graphics2D g, int i, double x, double y, double w, double h) {
            final FeynGeometry geo = geos.get(i);
            final Graphics2D k = (Graphics2D) g.create();
            k.translate(x, y);
            k.clip(new java.awt.geom.Rectangle2D.Double(0, 0, w, h));
            FeynPainter.paint(k, geo, FeynPainter.fit(geo.bounds(), w, h, 6, Color.BLACK, Color.WHITE));
            k.dispose();
            final FeynDiagram d = ds.get(i);
            final String t = (i + 1) + "  " + (!d.title.isBlank() ? FeynMarkup.toPlain(d.title) : d.process);
            g.setColor(new Color(0x333333));
            g.setFont(CreoLook.ui(10.5f, false));
            String s = t;
            while (s.length() > 1 && CreoLook.width(g, s) > w) {
                s = s.substring(0, s.length() - 1);
            }
            CreoLook.drawString(g, s, (float) x, (float) (y + h + 12));
        }
    }
}
