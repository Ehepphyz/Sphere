package com.sphere.core.commands.components.sedit;

import com.sphere.core.commands.components.editor.EditorTheme;
import com.sphere.core.commands.components.g4editor.Icons;
import com.sphere.core.commands.components.g4editor.SphereCreo;
import com.sphere.core.commands.components.g4editor.SphereCreo.Button;
import com.sphere.core.commands.components.g4editor.SphereCreo.Group;
import com.sphere.core.commands.components.g4editor.SphereCreo.Size;
import com.sphere.fonts.FontLoader;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Frame;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Image;
import java.awt.RenderingHints;
import java.awt.Toolkit;
import java.awt.datatransfer.Clipboard;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.StringSelection;
import java.awt.event.ActionEvent;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.KeyEvent;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.imageio.ImageIO;
import javax.swing.AbstractAction;
import javax.swing.AbstractCellEditor;
import javax.swing.BorderFactory;
import javax.swing.Icon;
import javax.swing.JComponent;
import javax.swing.JFileChooser;
import javax.swing.JMenuItem;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JScrollPane;
import javax.swing.JSlider;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.ListSelectionModel;
import javax.swing.SwingUtilities;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.filechooser.FileNameExtensionFilter;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.TableCellEditor;

/**
 * The tools that put a figure, a table or a measured quantity in the document, worked as the features of a CAD program:
 * a tab of the ribbon holds their settings, what they write stands in the text (and in the PDF) while it is being set,
 * ✓ keeps it, ✗ leaves the text as it was. The same tools open again on what is there already: "Edit definition".
 */
final class SeditInsert {

    private SeditInsert() {
    }

    /** What the tools ask of the window. */
    interface Host {
        TexModel model();

        /** Shows a tool in the ribbon, and below the text what it has to show there. */
        void dashboard(Dash dash);

        void over(Dash dash);

        void need(SeditDoc d, String packages);

        /** Defines a quantity in the preamble: null when done, else why not. */
        String define(String name, String value, String unit, String relation);

        void say(String words);
    }

    // ------------------------------------------------------------------
    // Fields
    // ------------------------------------------------------------------

    static JTextField field(String text, String tip, Consumer<String> now) {
        final SphereCreo.Palette p = SphereCreo.palette();
        final JTextField f = new JTextField(text);
        f.setFont(SphereCreo.UI);
        f.setBackground(p.field());
        f.setForeground(p.text());
        f.setCaretColor(p.text());
        f.setToolTipText(tip);
        f.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(p.fieldLine()), BorderFactory.createEmptyBorder(1, 4, 1,
            4)));
        if (now != null) {
            f.getDocument().addDocumentListener(new DocumentListener() {
                @Override
                public void insertUpdate(DocumentEvent e) {
                    now.accept(f.getText());
                }

                @Override
                public void removeUpdate(DocumentEvent e) {
                    now.accept(f.getText());
                }

                @Override
                public void changedUpdate(DocumentEvent e) {
                    // attributes only
                }
            });
        }
        return f;
    }

    private static void menu(JPopupMenu m, String label, Icon icon, Runnable r) {
        final JMenuItem i = new JMenuItem(label, icon);
        i.addActionListener(e -> r.run());
        m.add(i);
    }

    private static String number(double v) {
        final String s = String.format(Locale.ROOT, "%.3f", v).replaceAll("0+$", "").replaceAll("\\.$", "");
        return s.isEmpty() ? "0" : s;
    }

    // ------------------------------------------------------------------
    // A tool at work
    // ------------------------------------------------------------------

    abstract static class Dash extends JPanel {
        private static final long serialVersionUID = 1L;

        final transient Host host;
        final SeditDoc d;
        final String old;
        final int at;
        private int length;
        private boolean open, busy;
        final JPanel groups = new JPanel(new Side());
        private JComponent wide;
        private int least, most;

        /** The caption and the label: they take the room the other groups leave. */
        final Group words(JComponent caption, JComponent label) {
            final JPanel p = new JPanel(new java.awt.GridLayout(3, 1, 0, 1));
            p.setOpaque(false);
            p.add(SphereCreo.labeled("Caption", caption, 100));
            p.add(SphereCreo.labeled("Label", label, 100));
            final Group g = new Group("Caption");
            g.add(p);
            stretch(p, 150, 560);
            return g;
        }

        /** One part takes the room the others leave, within bounds. */
        final void stretch(JComponent c, int from, int to) {
            wide = c;
            least = from;
            most = to;
        }

        /** The groups side by side, one of them as wide as there is room. */
        private final class Side implements java.awt.LayoutManager {
            @Override
            public void addLayoutComponent(String name, Component c) {
                // each stands where it was added
            }

            @Override
            public void removeLayoutComponent(Component c) {
                // nothing is kept of it
            }

            @Override
            public Dimension preferredLayoutSize(Container p) {
                int w = 0, h = 0;
                for (Component c : p.getComponents()) {
                    w += c.getPreferredSize().width;
                    h = Math.max(h, c.getPreferredSize().height);
                }
                return new Dimension(w, h);
            }

            @Override
            public Dimension minimumLayoutSize(Container p) {
                return new Dimension(0, preferredLayoutSize(p).height);
            }

            @Override
            public void layoutContainer(Container p) {
                if (wide != null) {
                    final Dimension now = wide.getPreferredSize();
                    final int w = Math.max(least, Math.min(most, p.getWidth() - preferredLayoutSize(p).width + now.width));
                    if (w != now.width) {
                        wide.setPreferredSize(new Dimension(w, now.height));
                        wide.invalidate();
                    }
                }
                int x = 0;
                for (Component c : p.getComponents()) {
                    final int w = c.getPreferredSize().width;
                    c.setBounds(x, 0, w, p.getHeight());
                    x += w;
                }
            }
        }

        Dash(Host host, SeditDoc d, int from, int to) {
            super(new BorderLayout());
            this.host = host;
            this.d = d;
            this.at = from;
            this.length = to - from;
            this.old = d.text().substring(from, to);
            setOpaque(false);
            groups.setOpaque(false);
        }

        abstract String title();

        abstract Icon icon();

        /** What it writes, as it is set now. */
        abstract String text();

        String packages() {
            return "";
        }

        JComponent dock() {
            return null;
        }

        JComponent first() {
            return null;
        }

        final void start() {
            final JComponent sign = new JComponent() {
                @Override
                public Dimension getPreferredSize() {
                    return new Dimension(Math.max(64, getFontMetrics(SphereCreo.BIG).stringWidth(title()) + 26), 84);
                }

                @Override
                protected void paintComponent(Graphics g0) {
                    final Graphics2D g = SphereCreo.smooth(g0);
                    icon().paintIcon(this, g, (getWidth() - 32) / 2, 10);
                    g.setFont(SphereCreo.BIG);
                    g.setColor(SphereCreo.palette().text());
                    final FontMetrics m = g.getFontMetrics();
                    g.drawString(title(), (getWidth() - m.stringWidth(title())) / 2, 64);
                    g.setColor(SphereCreo.palette().groupLine());
                    g.drawLine(getWidth() - 1, 6, getWidth() - 1, getHeight() - 6);
                    g.dispose();
                }
            };
            groups.add(sign, 0);
            add(groups, BorderLayout.CENTER);
            final Group done = new Group("Done");
            done.add(new Button(Size.LARGE, Icons.ok(32), "OK", "Keep it in the document (Ctrl+Enter)", this::accept));
            done.add(new Button(Size.LARGE, Icons.cancel(32), "Cancel", "Leave the document as it was (Esc)", this::cancel));
            add(done, BorderLayout.EAST);
            key("ESCAPE", this::cancel);
            key("control ENTER", this::accept);
            open = true;
            d.undo.closeTyping();
            d.undo.begin();
            d.settle = this::accept;
            host.dashboard(this);
            write();
            final java.awt.Rectangle r = d.where(at);
            if (r != null) {
                d.pane.scrollRectToVisible(new java.awt.Rectangle(0, Math.max(0, r.y - 40), 10, 260));
            }
            final JComponent f = first();
            if (f != null) {
                SwingUtilities.invokeLater(f::requestFocusInWindow);
            }
        }

        final void key(String key, Runnable r) {
            getInputMap(WHEN_ANCESTOR_OF_FOCUSED_COMPONENT).put(KeyStroke.getKeyStroke(key), key);
            getActionMap().put(key, new AbstractAction() {
                @Override
                public void actionPerformed(ActionEvent e) {
                    r.run();
                }
            });
        }

        /** Writes what it stands for in the place it holds. */
        final void write() {
            if (!open) {
                return;
            }
            busy = true;
            try {
                final String t = text();
                if (!t.equals(d.text().substring(at, at + length))) {
                    d.replace(at, at + length, t);
                    length = t.length();
                }
                d.pane.setPlaceholders(List.of(new int[] {at, at + length}), 0);
            } finally {
                busy = false;
            }
        }

        boolean open() {
            return open;
        }

        /** The text was changed by another hand: what is there is kept. */
        final void touched() {
            if (open && !busy) {
                accept();
            }
        }

        final void accept() {
            if (!open) {
                return;
            }
            open = false;
            d.settle = null;
            d.pane.setPlaceholders(List.of(), -1);
            final int end = Math.min(d.pane.getDocument().getLength(), at + length);
            final int caret = end > at && d.text().charAt(end - 1) == '\n' ? end - 1 : end;
            d.pane.setCaretPosition(caret);
            if (!packages().isEmpty()) {
                host.need(d, packages());
            }
            d.undo.end();
            host.over(this);
            d.pane.requestFocusInWindow();
        }

        final void cancel() {
            if (!open) {
                return;
            }
            open = false;
            d.settle = null;
            d.pane.setPlaceholders(List.of(), -1);
            busy = true;
            d.undo.end();
            if (d.undo.canUndo() && !d.text().substring(at, at + length).equals(old)) {
                d.undo.undo();
            }
            busy = false;
            d.pane.setCaretPosition(Math.min(at, d.pane.getDocument().getLength()));
            host.over(this);
            d.pane.requestFocusInWindow();
        }
    }

    /**
     * Where a figure or a table goes: after the paragraph the caret is in, on a line of its own. The place, and 1 when a
     * line must be left before it.
     */
    static int place(SeditDoc d) {
        final String t = d.text();
        int at = d.pane.getCaretPosition();
        int line = t.lastIndexOf('\n', at - 1) + 1;
        while (line < t.length()) {
            final int end = t.indexOf('\n', line) < 0 ? t.length() : t.indexOf('\n', line);
            final String l = t.substring(line, end).strip();
            if (l.isEmpty() || l.matches("\\\\(?:end\\{(?!itemize|enumerate|equation|align|gather).*|(?:sub)*section.*|chapter.*|appendix.*|bibliography.*|printbib.*)")) {
                return line;
            }
            if (end == t.length()) {
                return end;
            }
            line = end + 1;
        }
        return t.length();
    }

    /** A block for a place: lines left around it, so that it stands apart from the text. */
    static String apart(SeditDoc d, int at, String block) {
        final String t = d.text();
        final String before = at == 0 || at >= 2 && t.startsWith("\n\n", at - 2) ? "" : t.charAt(at - 1) == '\n' ? "\n" : "\n\n";
        return before + block + "\n";
    }

    // ------------------------------------------------------------------
    // Figure
    // ------------------------------------------------------------------

    private static final Pattern PICTURE = Pattern.compile("\\\\includegraphics\\*?\\s*(?:\\[([^\\]]*)\\])?\\s*\\{([^{}]*)\\}");
    private static final Pattern ACROSS = Pattern.compile("width\\s*=\\s*([\\d.]*)\\s*(\\\\[A-Za-z]+|cm|mm|in|pt|em)");
    private static final Pattern SUB = Pattern.compile("(?s)\\\\begin\\{(subfigure|minipage)\\}.*?\\\\end\\{\\1\\}(?:\\s*(?:\\\\hfill|\\\\hspace\\{[^}]*\\}|\\\\quad|%))*");

    static final class FigureDash extends Dash {
        private static final long serialVersionUID = 1L;

        private record Pic(String file, String caption, String label, double width) {
        }

        private final transient List<Pic> pics = new ArrayList<>();
        private final int was;
        private double width = 0.8;
        private String unit = "\\textwidth", place = "htb", caption = "", label = "";
        private boolean wide, own, changed;
        private int side = 2;
        private JTextField captionField, labelField, widthField;
        private JSlider slider;
        private final JComponent shown;

        FigureDash(Host host, SeditDoc d, int from, int to, List<Path> files) {
            super(host, d, from, to);
            if (!old.isEmpty()) {
                read();
            }
            was = pics.size();
            for (Path p : files) {
                add(p);
            }
            if (files.size() > 2) {
                side = files.size() == 4 ? 2 : Math.min(3, files.size());
            }
            changed = !files.isEmpty();
            shown = new Thumbs();
            build();
        }

        @Override
        String title() {
            return "Figure";
        }

        @Override
        Icon icon() {
            return SeditIcons.of(32, "figure");
        }

        private void read() {
            wide = old.startsWith("\\begin{figure*}");
            final Matcher o = Pattern.compile("\\\\begin\\{figure\\*?\\}\\s*\\[([^\\]]*)\\]").matcher(old);
            place = o.lookingAt() ? o.group(1) : "";
            final Matcher p = PICTURE.matcher(old);
            final String plain = masked(old);
            while (p.find()) {
                final boolean sub = plain.charAt(p.start()) == ' ';
                double w = 0.8;
                final Matcher in = ACROSS.matcher(p.group(1) == null ? "" : p.group(1));
                if (in.find()) {
                    w = in.group(1).isEmpty() ? 1 : parse(in.group(1), 0.8);
                    if (!sub) {
                        unit = in.group(2);
                    }
                }
                if (sub) {
                    final Matcher box = Pattern.compile("\\\\begin\\{(?:subfigure|minipage)\\}(?:\\[[^\\]]*\\])?\\{([\\d.]*)(\\\\[A-Za-z]+)\\}").matcher(old);
                    while (box.find() && box.end() <= p.start()) {
                        w = parse(box.group(1), 0.48);
                        unit = box.group(2);
                    }
                }
                pics.add(new Pic(p.group(2), "", "", w));
                width = w;
            }
            if (pics.size() > 1) {
                side = Math.max(1, (int) Math.floor(1.0 / Math.max(0.1, width)));
            }
            caption = content(old, plain, "caption");
            label = content(old, plain, "label");
            own = !label.isEmpty();
        }

        private static double parse(String s, double or) {
            try {
                return Double.parseDouble(s);
            } catch (NumberFormatException e) {
                return or;
            }
        }

        /** The same text with what stands in the subfigures left blank. */
        private static String masked(String t) {
            final StringBuilder b = new StringBuilder(t);
            final Matcher m = SUB.matcher(t);
            while (m.find()) {
                for (int k = m.start(); k < m.end(); k++) {
                    b.setCharAt(k, ' ');
                }
            }
            return b.toString();
        }

        private void add(Path p) {
            final String rel = relative(host.model(), d, p);
            if (!pics.contains(new Pic(rel, "", "", 0))) {
                pics.add(new Pic(rel, "", "", 0));
            }
            changed = true;
        }

        private void build() {
            final Group g = new Group("Picture");
            g.add(new Button(Size.LARGE, Icons.image(32), "Choose", "Pictures: PDF, PNG, JPG, EPS. Several make subfigures", this::choose));
            final Button[] from = new Button[1];
            from[0] = new Button(Size.SMALL, Icons.pane(16), "From Sphere", "The plot of a window of Sphere, as it is now", () -> windows(from[0])).menu();
            g.stack(new Button(Size.SMALL, Icons.paste(16), "Paste", "The picture of the clipboard, saved beside the document", this::paste),
                from[0], new Button(Size.SMALL, Icons.trash(16), "Remove", "Take the last picture away", () -> {
                    if (!pics.isEmpty()) {
                        pics.remove(pics.size() - 1);
                        changed = true;
                        pictured();
                    }
                }));
            g.add(shown);
            groups.add(g);
            final Group s = new Group("Size");
            slider = new JSlider(10, 100, (int) Math.round(Math.max(10, Math.min(100, 100 * width))));
            slider.setOpaque(false);
            slider.setFocusable(false);
            slider.addChangeListener(e -> {
                if (slider.isFocusOwner() || slider.getValueIsAdjusting()) {
                    widthField.setText(number(slider.getValue() / 100.0));
                }
            });
            widthField = field(number(width), "The width, as a part of the text's", v -> {
                final double w = parse(v, -1);
                if (w > 0 && w <= 40) {
                    width = w;
                    write();
                }
            });
            s.stack(SphereCreo.labeled("Width", widthField, 60), slider, sideButtons());
            groups.add(s);
            final Group w = new Group("Place");
            w.stack(toggle("Here", "Where it is in the text, if there is room", () -> place.contains("h"), () -> place('h')), toggle("Top of a page",
                "At the top of a page", () -> place.contains("t"), () -> place('t')), toggle("Bottom of a page", "At the bottom of a page",
                () -> place.contains("b"), () -> place('b')));
            w.stack(toggle("Page of its own", "On a page of figures", () -> place.contains("p"), () -> place('p')), toggle("Both columns",
                "Across the two columns of the page (figure*)", () -> wide, () -> {
                    wide = !wide;
                    write();
                }));
            groups.add(w);
            captionField = field(caption, "What the figure shows", v -> {
                caption = v;
                name();
            });
            labelField = field(label, "The name the text refers to it by", v -> {
                if (!busyLabel) {
                    own = true;
                    label = v;
                    write();
                }
            });
            groups.add(words(captionField, labelField));
            name();
        }

        private boolean busyLabel;

        /** The label follows the caption until another is written. */
        private void name() {
            if (!own) {
                final String from = caption.isBlank() ? pics.isEmpty() ? "" : pics.get(0).file.replaceAll("^.*/|\\.[A-Za-z]+$", "") : caption;
                label = TexCheck.freeLabel(host.model(), "fig:", from);
                busyLabel = true;
                labelField.setText(label);
                busyLabel = false;
            }
            write();
        }

        private JComponent sideButtons() {
            final JPanel p = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
            p.setOpaque(false);
            for (int k = 1; k <= 4; k++) {
                final int n = k;
                final Button b = new Button(Size.ICON, Icons.of(16, g -> {
                    g.setColor(SphereCreo.palette().text());
                    for (int i = 0; i < n; i++) {
                        final double w = (18.0 - 2 * (n - 1)) / n;
                        g.draw(new java.awt.geom.Rectangle2D.Double(1 + i * (w + 2), 5, w, 10));
                    }
                }), "", n == 1 ? "One below the other" : n + " side by side", () -> {
                    side = n;
                    changed = pics.size() > 1;
                    write();
                });
                b.on(() -> side == n && pics.size() > 1);
                p.add(b);
            }
            return p;
        }

        private Button toggle(String label, String tip, BooleanSupplier on, Runnable r) {
            return new Button(Size.SMALL, Icons.of(16, g -> {
                g.setColor(SphereCreo.palette().fieldLine());
                g.draw(new java.awt.geom.Rectangle2D.Double(3, 3, 13, 13));
                if (on.getAsBoolean()) {
                    g.setColor(Icons.GREEN);
                    g.setStroke(SphereCreo.stroke(2.4f));
                    g.drawLine(5, 10, 9, 14);
                    g.drawLine(9, 14, 17, 4);
                }
            }), label, tip, r).on(on);
        }

        private void place(char c) {
            place = place.indexOf(c) >= 0 ? place.replace(String.valueOf(c), "") : place + c;
            // the order LaTeX's books write them in
            final StringBuilder b = new StringBuilder(place.contains("H") ? "H" : "");
            for (char k : "!htbp".toCharArray()) {
                if (place.indexOf(k) >= 0) {
                    b.append(k);
                }
            }
            place = c != 'H' ? b.toString().replace("H", "") : "H";
            write();
            repaint();
        }

        private void pictured() {
            shown.revalidate();
            shown.repaint();
            name();
        }

        private void choose() {
            final JFileChooser c = new JFileChooser(host.model().folder().toFile());
            c.setMultiSelectionEnabled(true);
            c.setFileFilter(new FileNameExtensionFilter("Pictures (PDF, PNG, JPG, EPS)", "pdf", "png", "jpg", "jpeg", "eps"));
            if (c.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
                for (File f : c.getSelectedFiles()) {
                    add(f.toPath());
                }
                pictured();
            }
        }

        private void paste() {
            final Clipboard b = Toolkit.getDefaultToolkit().getSystemClipboard();
            try {
                if (b.isDataFlavorAvailable(DataFlavor.imageFlavor)) {
                    final Path p = save((Image) b.getData(DataFlavor.imageFlavor), host.model().folder(), "figure");
                    add(p);
                    pictured();
                    return;
                }
                if (b.isDataFlavorAvailable(DataFlavor.javaFileListFlavor)) {
                    for (Object f : (List<?>) b.getData(DataFlavor.javaFileListFlavor)) {
                        add(((File) f).toPath());
                    }
                    pictured();
                    return;
                }
            } catch (java.awt.datatransfer.UnsupportedFlavorException | IOException | IllegalStateException e) {
                host.say("The picture could not be taken: " + e.getMessage());
                return;
            }
            host.say("There is no picture in the clipboard.");
        }

        private void windows(Component c) {
            final JPopupMenu m = new JPopupMenu();
            for (Frame f : Frame.getFrames()) {
                if (f.isShowing() && f != SwingUtilities.getWindowAncestor(this)) {
                    final List<Component> plots = new ArrayList<>();
                    plots(f, plots);
                    for (int k = 0; k < Math.min(6, plots.size()); k++) {
                        final Component plot = plots.get(k);
                        final String name = f.getTitle() + (plots.size() > 1 ? "  (" + (k + 1) + ")" : "");
                        menu(m, name, thumb(plot), () -> take(plot, f.getTitle()));
                    }
                }
            }
            if (m.getComponentCount() == 0) {
                menu(m, "No window of Sphere shows a plot", null, () -> {
                });
                m.getComponent(0).setEnabled(false);
            }
            m.show(c, 0, c.getHeight());
        }

        private void take(Component plot, String title) {
            try {
                final int k = plot.getWidth() > 1400 ? 2 : 3;
                final BufferedImage b = new BufferedImage(plot.getWidth() * k, plot.getHeight() * k, BufferedImage.TYPE_INT_RGB);
                final Graphics2D g = b.createGraphics();
                g.scale(k, k);
                g.setColor(Color.WHITE);
                g.fillRect(0, 0, plot.getWidth(), plot.getHeight());
                plot.printAll(g);
                g.dispose();
                final String name = title.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("^-|-$", "");
                add(save(b, host.model().folder(), name.isEmpty() ? "figure" : name.length() > 30 ? name.substring(0, 30) : name));
                pictured();
            } catch (IOException e) {
                host.say("The picture could not be written: " + e.getMessage());
            }
        }

        // ---------------- what it writes

        private String pictures(String in) {
            final StringBuilder b = new StringBuilder();
            if (pics.size() == 1) {
                return in + "\\includegraphics[width=" + number(width).replaceAll("^1$", "") + unit + "]{" + pics.get(0).file + "}";
            }
            final String w = number(Math.floor(100 * (1.0 / side - (side == 1 ? 0.2 : 0.02))) / 100);
            for (int k = 0; k < pics.size(); k++) {
                final Pic p = pics.get(k);
                final char letter = (char) ('a' + k);
                final boolean last = k == pics.size() - 1, row = (k + 1) % side == 0;
                b.append(in).append("\\begin{subfigure}{").append(w).append(unit).append("}\n").append(in).append("  \\includegraphics[width=\\textwidth]{")
                    .append(p.file).append("}\n").append(in).append("  \\caption{").append(p.caption).append("}\n").append(in).append("  \\label{")
                    .append(label.isEmpty() ? "fig:" : label).append('-').append(letter).append("}\n").append(in).append("\\end{subfigure}").append(
                        last ? "" : row ? "\n\n" : side == 1 ? "\n\n" : "\\hfill\n");
            }
            return b.toString();
        }

        @Override
        String text() {
            final String env = wide ? "figure*" : "figure";
            if (old.isEmpty()) {
                return apart(d, at, "\\begin{" + env + "}" + (place.isEmpty() ? "" : "[" + place + "]") + "\n  \\centering\n" + (pics.isEmpty()
                    ? "  \\includegraphics[width=" + number(width) + unit + "]{}" : pictures("  ")) + "\n  \\caption{" + caption + "}\n  \\label{" + label
                    + "}\n\\end{" + env + "}");
            }
            // what is there is changed at its places only: the rest stays as it was written
            String t = old;
            final Matcher o = Pattern.compile("\\\\begin\\{figure\\*?\\}\\s*(?:\\[[^\\]]*\\])?").matcher(t);
            if (o.lookingAt()) {
                t = "\\begin{" + env + "}" + (place.isEmpty() ? "" : "[" + place + "]") + t.substring(o.end());
            }
            t = t.replaceAll("\\\\end\\{figure\\*?\\}\\s*$", Matcher.quoteReplacement("\\end{" + env + "}"));
            if (changed && pics.size() != was || changed && pics.size() > 1) {
                int a = -1, b = -1;
                final String plain = masked(t);
                final Matcher p = PICTURE.matcher(t);
                while (p.find()) {
                    int from = p.start(), to = p.end();
                    if (plain.charAt(from) == ' ') {
                        final Matcher s = SUB.matcher(t);
                        while (s.find()) {
                            if (s.start() <= from && s.end() >= to) {
                                from = s.start();
                                to = s.end();
                                break;
                            }
                        }
                    }
                    a = a < 0 ? from : a;
                    b = Math.max(b, to);
                }
                if (a >= 0) {
                    final int line = t.lastIndexOf('\n', a - 1) + 1;
                    final String in = t.substring(line, a).isBlank() ? t.substring(line, a) : "  ";
                    t = t.substring(0, a) + pictures(in).strip() + t.substring(b);
                } else {
                    final Matcher c = Pattern.compile("\\\\centering[^\\n]*|\\\\begin\\{figure\\*?\\}(?:\\[[^\\]]*\\])?").matcher(t);
                    int at = 0;
                    while (c.find()) {
                        at = c.end();
                    }
                    t = t.substring(0, at) + "\n" + pictures("  ") + t.substring(at);
                }
            } else if (pics.size() == 1) {
                final Matcher p = PICTURE.matcher(t);
                if (p.find()) {
                    String options = p.group(1) == null ? "" : p.group(1);
                    final Matcher w = ACROSS.matcher(options);
                    final String now = "width=" + number(width).replaceAll("^1$", "") + unit;
                    options = w.find() ? options.substring(0, w.start()) + now + options.substring(w.end()) : options.isBlank() ? now : now + "," + options;
                    t = t.substring(0, p.start()) + "\\includegraphics[" + options + "]{" + pics.get(0).file + "}" + t.substring(p.end());
                }
            }
            t = filled(t, "caption", caption, "\\end{" + env + "}");
            return filled(t, "label", label, "\\end{" + env + "}");
        }

        @Override
        String packages() {
            return pics.size() > 1 ? "graphicx subcaption" : "graphicx";
        }

        @Override
        JComponent first() {
            return pics.isEmpty() ? null : captionField;
        }

        /** The pictures, small. */
        private final class Thumbs extends JComponent {
            private static final long serialVersionUID = 1L;

            @Override
            public Dimension getPreferredSize() {
                return new Dimension(Math.max(1, Math.min(4, pics.size())) * 92 + 6, 66);
            }

            @Override
            protected void paintComponent(Graphics g0) {
                final Graphics2D g = SphereCreo.smooth(g0);
                g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
                final SphereCreo.Palette p = SphereCreo.palette();
                if (pics.isEmpty()) {
                    g.setColor(p.fieldLine());
                    g.setStroke(new java.awt.BasicStroke(1.2f, java.awt.BasicStroke.CAP_ROUND, java.awt.BasicStroke.JOIN_ROUND, 1, new float[] {4, 4}, 0));
                    g.drawRoundRect(4, 2, getWidth() - 10, getHeight() - 6, 8, 8);
                    g.setFont(SphereCreo.SMALL);
                    g.setColor(p.textDim());
                    g.drawString("no picture", 16, getHeight() / 2 + 2);
                }
                for (int k = 0; k < Math.min(4, pics.size()); k++) {
                    final int x = 4 + 92 * k;
                    final Path f = host.model().picture(pics.get(k).file);
                    final BufferedImage b = f == null ? null : SeditAssist.thumbnail(f, 180, this::repaint);
                    if (b == null) {
                        g.setColor(p.fieldLine());
                        g.drawRect(x, 2, 86, 60);
                    } else {
                        final double s = Math.min(86.0 / b.getWidth(), 60.0 / b.getHeight());
                        final int w = (int) (b.getWidth() * s), h = (int) (b.getHeight() * s);
                        g.setColor(Color.WHITE);
                        g.fillRect(x + (86 - w) / 2, 2 + (60 - h) / 2, w, h);
                        g.drawImage(b, x + (86 - w) / 2, 2 + (60 - h) / 2, w, h, null);
                    }
                    if (pics.size() > 1) {
                        g.setFont(SphereCreo.UI_BOLD);
                        g.setColor(Icons.ORANGE);
                        g.drawString("(" + (char) ('a' + k) + ")", x + 2, 14);
                    }
                }
                g.dispose();
            }
        }
    }

    /** What stands in the braces of a command of a float, outside its subfigures. */
    private static String content(String t, String masked, String command) {
        final Matcher m = Pattern.compile("\\\\" + command + "\\s*(?:\\[[^\\]]*\\])?\\s*\\{").matcher(masked);
        if (!m.find()) {
            return "";
        }
        final int shut = SeditDoc.closing(t, m.end() - 1);
        return shut < 0 ? "" : t.substring(m.end(), shut);
    }

    /** Changes what stands in the braces of a command of a float, or writes the command before its end. */
    private static String filled(String t, String command, String with, String end) {
        final Matcher m = Pattern.compile("\\\\" + command + "\\s*(?:\\[[^\\]]*\\])?\\s*\\{").matcher(FigureDash.masked(t));
        if (m.find()) {
            final int shut = SeditDoc.closing(t, m.end() - 1);
            return shut < 0 ? t : t.substring(0, m.end()) + with + t.substring(shut);
        }
        final int at = t.lastIndexOf(end);
        return with.isBlank() || at < 0 ? t : t.substring(0, at) + "  \\" + command + "{" + with + "}\n" + t.substring(at);
    }

    /** A picture's name as the document writes it: from its folder, without the folder \graphicspath gives. */
    static String relative(TexModel m, SeditDoc d, Path p) {
        final Path folder = m == null ? d.path().getParent() : m.folder();
        final Path full = p.toAbsolutePath().normalize();
        for (Path g : m == null ? List.<Path>of() : folders(m)) {
            if (full.getParent() != null && full.getParent().equals(g)) {
                return full.getFileName().toString();
            }
        }
        try {
            return folder.toAbsolutePath().normalize().relativize(full).toString().replace('\\', '/');
        } catch (IllegalArgumentException e) {
            return full.toString().replace('\\', '/');
        }
    }

    private static List<Path> folders(TexModel m) {
        final List<Path> out = new ArrayList<>();
        for (Object g : m.graphicsPath) {
            out.add(m.folder().resolve(g.toString()).toAbsolutePath().normalize());
        }
        return out;
    }

    /** Writes a picture beside the document, under a name not taken. */
    static Path save(Image image, Path folder, String name) throws IOException {
        final Path to = Files.createDirectories(folder.resolve("figures"));
        Path p = to.resolve(name + ".png");
        for (int k = 2; Files.exists(p); k++) {
            p = to.resolve(name + "-" + k + ".png");
        }
        final BufferedImage b;
        if (image instanceof BufferedImage i) {
            b = i;
        } else {
            final int w = image.getWidth(null), h = image.getHeight(null);
            if (w <= 0 || h <= 0) {
                throw new IOException("it has no size");
            }
            b = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
            final Graphics2D g = b.createGraphics();
            g.drawImage(image, 0, 0, null);
            g.dispose();
        }
        ImageIO.write(b, "png", p.toFile());
        return p;
    }

    /** What a window shows that is drawn by code of its own: its plots, the largest first. */
    static void plots(Container c, List<Component> out) {
        find(c, out);
        out.sort((a, b) -> Integer.compare(b.getWidth() * b.getHeight(), a.getWidth() * a.getHeight()));
        // a part of one already there is not another plot
        for (int k = out.size() - 1; k >= 0; k--) {
            for (int j = 0; j < k; j++) {
                if (SwingUtilities.isDescendingFrom(out.get(k), out.get(j))) {
                    out.remove(k);
                    break;
                }
            }
        }
    }

    private static void find(Container c, List<Component> out) {
        for (Component k : c.getComponents()) {
            if (!k.isShowing() || k.getWidth() < 160 || k.getHeight() < 120) {
                continue;
            }
            if (k instanceof JComponent j && draws(j) && j.getComponentCount() < 3) {
                out.add(j);
            }
            if (k instanceof Container in) {
                find(in, out);
            }
        }
    }

    private static final Pattern PLOT = Pattern.compile("(?i).*(?:plot|graph|canvas|chart|histo|pad|view|diagram|scene|spectr|curve|figure).*");

    /** True for a component of Sphere that paints itself, and whose name says it is a drawing. */
    private static boolean draws(JComponent c) {
        for (Class<?> k = c.getClass(); k != null && k.getName().startsWith("com.sphere"); k = k.getSuperclass()) {
            for (String m : new String[] {"paintComponent", "paint"}) {
                try {
                    k.getDeclaredMethod(m, Graphics.class);
                    return PLOT.matcher(c.getClass().getName().replaceAll("^.*\\.", "")).matches() && !(c instanceof javax.swing.text.JTextComponent);
                } catch (NoSuchMethodException e) {
                    // the class above may
                }
            }
        }
        return false;
    }

    private static Icon thumb(Component c) {
        final int h = 48, w = Math.min(90, Math.max(20, c.getWidth() * h / Math.max(1, c.getHeight())));
        final BufferedImage b = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        final Graphics2D g = b.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.scale((double) w / c.getWidth(), (double) h / c.getHeight());
        c.printAll(g);
        g.dispose();
        return new javax.swing.ImageIcon(b);
    }

    // ------------------------------------------------------------------
    // Table
    // ------------------------------------------------------------------

    /** A row read from a table, with the room asked for after it. */
    private static final class Line extends ArrayList<String> {
        private static final long serialVersionUID = 1L;
        private String gap = "";
    }

    /** The cells of a table, its columns and its rules. */
    static final class Grid {
        final List<List<String>> rows = new ArrayList<>();
        /** The rules before each row, as they are written; one more for what follows the last. */
        final List<String> rules = new ArrayList<>();
        final List<String> columns = new ArrayList<>();
        String env = "tabular", options = "";

        int width() {
            int w = columns.size();
            for (List<String> r : rows) {
                w = Math.max(w, r.size());
            }
            return w;
        }

        void even() {
            final int w = Math.max(1, width());
            for (List<String> r : rows) {
                while (r.size() < w) {
                    r.add("");
                }
            }
            while (columns.size() < w) {
                columns.add(columns.isEmpty() ? "l" : "c");
            }
            while (rules.size() < rows.size() + 1) {
                rules.add("");
            }
        }

        /** Reads the body of a table. */
        static Grid read(String spec, String body) {
            final Grid g = new Grid();
            final Matcher c = Pattern.compile("[lcrXSsjJLCR](?:\\[[^\\]]*\\])?|[pmbw](?:\\[[^\\]]*\\])?(?:\\{[^{}]*\\})+|\\|+|[@!><]\\{(?:[^{}]|\\{[^{}]*\\})*\\}").matcher(spec);
            String before = "";
            while (c.find()) {
                final String s = c.group();
                if (s.startsWith("|") || s.startsWith("@") || s.startsWith("!") || s.startsWith(">")) {
                    before += s;
                } else if (s.startsWith("<")) {
                    g.columns.set(g.columns.size() - 1, g.columns.get(g.columns.size() - 1) + s);
                } else {
                    g.columns.add(before + s);
                    before = "";
                }
            }
            if (!before.isEmpty() && !g.columns.isEmpty()) {
                g.columns.set(g.columns.size() - 1, g.columns.get(g.columns.size() - 1) + before);
            }
            Line row = new Line();
            StringBuilder rule = new StringBuilder();
            final Matcher r = Pattern.compile("\\s*((?:\\\\(?:hline|toprule|bottomrule|midrule|addlinespace)(?:\\[[^\\]]*\\])?|\\\\c(?:mid)?rule(?:\\([^)]*\\))?\\{[^}]*\\}"
                + "|\\\\cline\\{[^}]*\\}))\\s*").matcher(body);
            int from = 0, depth = 0;
            for (int k = 0; k <= body.length(); k++) {
                final boolean end = k == body.length();
                if (from == k && row.isEmpty() && !end) {
                    r.region(k, body.length());
                    if (r.lookingAt()) {
                        rule.append(rule.isEmpty() ? "" : " ").append(r.group(1));
                        k = r.end() - 1;
                        from = r.end();
                        continue;
                    }
                }
                final char x = end ? 0 : body.charAt(k);
                if (x == '%') {
                    while (k < body.length() && body.charAt(k) != '\n') {
                        k++;
                    }
                } else if (x == '{') {
                    depth++;
                } else if (x == '}') {
                    depth--;
                } else if (x == '&' && depth == 0) {
                    cell(row, body.substring(from, k));
                    from = k + 1;
                } else if (x == '\\' && k + 1 < body.length() && body.charAt(k + 1) == '\\' && depth == 0) {
                    cell(row, body.substring(from, k));
                    k++;
                    final Matcher gap = Pattern.compile("(\\*?(?:\\[[^\\]]*\\])?)[ \\t]*(%[^\\n]*)?").matcher(body).region(k + 1, body.length());
                    if (gap.lookingAt()) {
                        row.gap = gap.group(1) + (gap.group(2) == null ? "" : " " + gap.group(2).strip());
                        k = gap.end() - 1;
                    }
                    from = k + 1;
                    g.rules.add(rule.toString());
                    rule = new StringBuilder();
                    g.rows.add(row);
                    row = new Line();
                } else if (x == '\\') {
                    k++;
                } else if (end && (!row.isEmpty() || !body.substring(Math.min(from, body.length())).isBlank())) {
                    cell(row, body.substring(from));
                    g.rules.add(rule.toString());
                    rule = new StringBuilder();
                    g.rows.add(row);
                }
            }
            g.rules.add(rule.toString());
            g.even();
            return g;
        }

        private static void cell(List<String> row, String s) {
            final String t = s.replaceAll("(?<!\\\\)%[^\\n]*", "").strip().replaceAll("\\s*\\n\\s*", " ");
            row.add(t);
            final Matcher m = Pattern.compile("\\\\multicolumn\\s*\\{(\\d+)\\}").matcher(t);
            if (m.lookingAt()) {
                for (int k = 1; k < Integer.parseInt(m.group(1)); k++) {
                    row.add(COVERED);
                }
            }
        }

        /** What a cell holds when the one before it spreads over it. */
        static final String COVERED = "\u0000";

        /** Cells copied from a sheet, a file of values or a Markdown table. */
        static Grid cells(String text) {
            final Grid g = new Grid();
            final List<String> lines = new ArrayList<>(Arrays.asList(text.replace("\r\n", "\n").replace('\r', '\n').split("\n")));
            lines.removeIf(String::isBlank);
            if (lines.isEmpty()) {
                return g;
            }
            final boolean md = lines.get(0).strip().startsWith("|") && lines.size() > 1;
            final String first = lines.get(0);
            final char by = first.contains("\t") ? '\t' : first.contains(";") ? ';' : ',';
            for (String l : lines) {
                final List<String> row = new ArrayList<>();
                if (md) {
                    final String s = l.strip().replaceAll("^\\||\\|$", "");
                    if (s.matches("[\\s|:-]+")) {
                        for (String c : s.split("\\|", -1)) {
                            g.columns.add(c.strip().endsWith(":") ? c.strip().startsWith(":") ? "c" : "r" : "l");
                        }
                        continue;
                    }
                    for (String c : s.split("(?<!\\\\)\\|", -1)) {
                        row.add(latex(c.strip()));
                    }
                } else {
                    // values between quotes may hold the separator
                    final StringBuilder b = new StringBuilder();
                    boolean in = false;
                    for (char c : l.toCharArray()) {
                        if (c == '"') {
                            in = !in;
                        } else if (c == by && !in) {
                            row.add(latex(b.toString().strip()));
                            b.setLength(0);
                        } else {
                            b.append(c);
                        }
                    }
                    row.add(latex(b.toString().strip()));
                }
                g.rows.add(row);
            }
            g.even();
            g.style(1, 1);
            if (!md) {
                g.columns.clear();
                for (int c = 0; c < g.width(); c++) {
                    int numbers = 0;
                    for (int r = 1; r < g.rows.size(); r++) {
                        numbers += g.rows.get(r).get(c).matches("[-+$]*\\d.*") ? 1 : 0;
                    }
                    g.columns.add(numbers * 2 > g.rows.size() - 1 ? "r" : "l");
                }
            }
            return g;
        }

        private static String latex(String s) {
            if (s.contains("\\") || s.contains("$")) {
                return s;
            }
            final String t = s.replaceAll("\\s*(?:±|\\+/-|\\+-)\\s*", " ± ");
            if (t.matches("[-+]?[\\d.,]+ ± [\\d.,]+(?: ± [\\d.,]+)*")) {
                return "$" + t.replace("±", "\\pm") + "$";
            }
            final Matcher e = Pattern.compile("([-+]?\\d+(?:\\.\\d+)?)[eE]([-+]?)0*(\\d+)").matcher(t);
            if (e.matches()) {
                return "$" + e.group(1) + " \\times 10^{" + e.group(2).replace("+", "") + e.group(3) + "}$";
            }
            return t.matches("-[\\d.]+") ? "$" + t + "$" : SeditDoc.plain(t).replace("±", "$\\pm$");
        }

        /** The rules of a table: 1 those of printed books, 2 a line under every row, 0 none. */
        void style(int how, int header) {
            even();
            for (int r = 0; r <= rows.size(); r++) {
                rules.set(r, how == 0 || rows.isEmpty() ? "" : how == 2 ? "\\hline" : r == 0 ? "\\toprule" : r == rows.size() ? "\\bottomrule" : r
                    == header ? "\\midrule" : "");
            }
            for (int c = 0; c < columns.size(); c++) {
                final String s = columns.get(c).replace("|", "");
                columns.set(c, how == 2 ? (c == 0 ? "|" : "") + s + "|" : s);
            }
        }

        int style() {
            final String all = String.join("", rules);
            return all.contains("\\toprule") || all.contains("\\midrule") ? 1 : all.contains("\\hline") ? 2 : 0;
        }

        /** The table in LaTeX, its cells one under the other. */
        String write(String in) {
            even();
            final int w = width();
            final int[] wide = new int[w];
            for (List<String> r : rows) {
                for (int c = 0; c < w; c++) {
                    if (!r.get(c).equals(COVERED) && !r.get(c).startsWith("\\multicolumn")) {
                        wide[c] = Math.max(wide[c], Math.min(40, r.get(c).length()));
                    }
                }
            }
            final StringBuilder b = new StringBuilder();
            b.append(in).append("\\begin{").append(env).append('}').append(options).append('{').append(String.join("", columns)).append("}\n");
            for (int r = 0; r < rows.size(); r++) {
                if (!rules.get(r).isEmpty()) {
                    b.append(in).append("  ").append(rules.get(r)).append('\n');
                }
                b.append(in).append("  ");
                for (int c = 0; c < w; c++) {
                    final String s = rows.get(r).get(c);
                    if (s.equals(COVERED)) {
                        continue;
                    }
                    b.append(c == 0 ? "" : " & ").append(s);
                    for (int k = s.length(); k < wide[c] && !s.startsWith("\\multicolumn"); k++) {
                        b.append(' ');
                    }
                }
                while (b.charAt(b.length() - 1) == ' ') {
                    b.setLength(b.length() - 1);
                }
                b.append(" \\\\").append(rows.get(r) instanceof Line l ? l.gap : "").append('\n');
            }
            if (!rules.get(rows.size()).isEmpty()) {
                b.append(in).append("  ").append(rules.get(rows.size())).append('\n');
            }
            return b.append(in).append("\\end{").append(env).append('}').toString();
        }
    }

    private static final Pattern TABULAR = Pattern.compile("\\\\begin\\{(tabular\\*?|tabularx|tabulary|longtable|array)\\}");

    static final class TableDash extends Dash {
        private static final long serialVersionUID = 1L;

        private transient Grid grid = new Grid();
        private String caption = "", label = "", place = "htb", head = "", tail = "", found;
        private boolean own, bare, given;
        private JTextField captionField, labelField;
        private boolean busyLabel;
        private final Model model = new Model();
        private final JTable table = new JTable(model);
        private final JPanel below = new JPanel(new BorderLayout());

        TableDash(Host host, SeditDoc d, int from, int to, Grid cells) {
            super(host, d, from, to);
            given = cells != null;
            if (given) {
                grid = cells;
            } else if (old.isEmpty()) {
                for (int r = 0; r < 4; r++) {
                    grid.rows.add(new ArrayList<>(List.of("", "", "")));
                }
                grid.columns.addAll(List.of("l", "c", "c"));
                grid.style(1, 1);
            } else {
                read();
            }
            build();
        }

        private void read() {
            final Matcher t = TABULAR.matcher(old);
            if (t.find()) {
                int k = t.end();
                final StringBuilder options = new StringBuilder();
                final String env = t.group(1);
                if (old.startsWith("[", k)) {
                    final int e = old.indexOf(']', k) + 1;
                    options.append(old, k, e);
                    k = e;
                }
                if (!env.equals("tabular") && !env.equals("longtable") && !env.equals("array") && old.startsWith("{", k)) {
                    final int e = SeditDoc.closing(old, k) + 1;
                    options.append(old, k, e);
                    k = e;
                }
                final int shut = SeditDoc.closing(old, k), end = old.indexOf("\\end{" + env + "}", k);
                if (shut > 0 && end > shut) {
                    grid = Grid.read(old.substring(k + 1, shut), old.substring(shut + 1, end));
                    grid.env = env;
                    grid.options = options.toString();
                    head = old.substring(0, t.start());
                    tail = old.substring(end + 6 + env.length());
                }
            }
            bare = !old.startsWith("\\begin{table");
            caption = content(old, old, "caption");
            label = content(old, old, "label");
            own = !label.isEmpty();
        }

        @Override
        String title() {
            return "Table";
        }

        @Override
        Icon icon() {
            return SeditIcons.of(32, "table");
        }

        @Override
        JComponent dock() {
            return below;
        }

        @Override
        JComponent first() {
            return table;
        }

        private void build() {
            final Group c = new Group("Cells");
            c.add(new Button(Size.LARGE, Icons.paste(32), "Paste", "Cells copied from a sheet, from CSV or from a Markdown table", this::paste));
            c.stack(new Button(Size.SMALL, Icons.file(16, "open"), "From a file", "A file of values: CSV, TSV", this::values), new Button(Size.SMALL,
                Icons.convert(16), "Transpose", "Rows become columns", this::transpose), new Button(Size.SMALL, Icons.copy(16), "Copy",
                "The cells for a sheet", this::copy));
            groups.add(c);
            final Group r = new Group("Rows and columns");
            r.stack(new Button(Size.SMALL, line(true, true), "Row", "A row after the one chosen", () -> row(1)), new Button(Size.SMALL, line(true, false),
                "Row", "Take the rows chosen away", () -> row(-1)), new Button(Size.SMALL, SeditIcons.of(16, "up"), "Move up", "The row goes up",
                () -> up(-1)));
            r.stack(new Button(Size.SMALL, line(false, true), "Column", "A column after the one chosen", () -> column(1)), new Button(Size.SMALL, line(false,
                false), "Column", "Take the columns chosen away", () -> column(-1)), new Button(Size.SMALL, SeditIcons.of(16, "down"), "Move down",
                "The row goes down", () -> up(1)));
            groups.add(r);
            final Group a = new Group("Columns");
            a.stack(align("Left", "l"), align("Centered", "c"), align("Right", "r"));
            a.stack(align("Decimal points", "S"), new Button(Size.SMALL, Icons.pane(16), "Join cells", "One cell over the columns chosen", this::join));
            groups.add(a);
            final Group s = new Group("Rules");
            s.stack(style("As books", 1), style("Every row", 2), style("None", 0));
            s.stack(new Button(Size.SMALL, Icons.of(16, g -> {
                g.setColor(SphereCreo.palette().fieldLine());
                g.drawRect(3, 3, 14, 7);
                g.setColor(Icons.BLUE);
                g.setStroke(SphereCreo.stroke(2.2f));
                g.drawLine(2, 14, 18, 14);
            }), "Rule below", "A rule under the row chosen, or not", this::rule));
            groups.add(s);
            final Group n = new Group("Numbers");
            n.stack(new Button(Size.SMALL, SeditIcons.of(16, "quantity"), "Round", "Every value to the digits its error asks for", this::round),
                new Button(Size.SMALL, SeditIcons.of(16, "equation"), "Total", "A row with the sums, the errors added in quadrature", this::total),
                new Button(Size.SMALL, Icons.variables(16), "Ratio", "A column with the first of two columns chosen over the second, its error propagated",
                    this::ratio));
            groups.add(n);
            captionField = field(caption, "What the table lists", v -> {
                caption = v;
                name();
            });
            labelField = field(label, "The name the text refers to it by", v -> {
                if (!busyLabel) {
                    own = true;
                    label = v;
                    write();
                }
            });
            groups.add(words(captionField, labelField));
            sheet();
            name();
        }

        private Icon line(boolean row, boolean more) {
            return Icons.of(16, g -> {
                g.setColor(SphereCreo.palette().fieldLine());
                g.drawRect(2, 2, 15, 15);
                g.setColor(more ? Icons.GREEN : Icons.RED);
                if (row) {
                    g.fillRect(2, 8, 16, 4);
                } else {
                    g.fillRect(8, 2, 4, 16);
                }
            });
        }

        private Button align(String label, String letter) {
            return new Button(Size.SMALL, Icons.of(16, g -> {
                g.setColor(SphereCreo.palette().text());
                g.setStroke(SphereCreo.stroke(1.5f));
                if (letter.equals("S")) {
                    g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 9));
                    g.drawString("1.2", 5, 9);
                    g.drawString("12.3", 0, 18);
                    return;
                }
                for (int k = 0; k < 3; k++) {
                    final int w = k == 1 ? 8 : 14, x = letter.equals("l") ? 3 : letter.equals("r") ? 17 - w : 10 - w / 2;
                    g.drawLine(x, 5 + 5 * k, x + w, 5 + 5 * k);
                }
            }), label, letter.equals("S") ? "The decimal points one under the other (siunitx)" : "Align the columns chosen", () -> align(letter)).on(
                () -> !chosenColumns().isEmpty() && chosenColumns().stream().allMatch(c -> c < grid.columns.size() && letter(grid.columns.get(c)).equals(
                    letter)));
        }

        private static String letter(String column) {
            final Matcher m = Pattern.compile("[lcrXSpmb]").matcher(column.replaceAll("[@!><]\\{[^}]*\\}", "").replace("|", ""));
            return m.find() ? m.group() : "";
        }

        private Button style(String label, int how) {
            return new Button(Size.SMALL, Icons.of(16, g -> {
                g.setColor(SphereCreo.palette().text());
                if (how == 1) {
                    g.setStroke(SphereCreo.stroke(1.8f));
                    g.drawLine(2, 3, 18, 3);
                    g.drawLine(2, 17, 18, 17);
                    g.setStroke(SphereCreo.stroke(1f));
                    g.drawLine(2, 8, 18, 8);
                } else if (how == 2) {
                    for (int k = 0; k < 4; k++) {
                        g.drawLine(2, 3 + 5 * k, 18, 3 + 5 * k);
                    }
                    g.drawLine(2, 3, 2, 18);
                    g.drawLine(18, 3, 18, 18);
                } else {
                    g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 11));
                    g.drawString("a b", 2, 14);
                }
            }), label, how == 1 ? "Three rules, as in printed tables (booktabs)" : how == 2 ? "A frame around every cell" : "No rule", () -> {
                grid.style(how, 1);
                refresh();
            }).on(() -> grid.style() == how);
        }

        private void name() {
            if (!own && !bare) {
                label = TexCheck.freeLabel(host.model(), "tab:", caption);
                busyLabel = true;
                labelField.setText(label);
                busyLabel = false;
            }
            write();
        }

        // ---------------- the sheet

        private void sheet() {
            final SphereCreo.Palette p = SphereCreo.palette();
            table.setRowHeight(24);
            table.setFont(FontLoader.getTerminalFont(Font.PLAIN, 13));
            table.setBackground(EditorTheme.background());
            table.setForeground(EditorTheme.foreground());
            table.setGridColor(EditorTheme.mix(EditorTheme.foreground(), EditorTheme.background(), 0.18f));
            table.setShowGrid(true);
            table.setSelectionMode(ListSelectionModel.MULTIPLE_INTERVAL_SELECTION);
            table.setCellSelectionEnabled(true);
            table.setAutoResizeMode(JTable.AUTO_RESIZE_OFF);
            table.setSurrendersFocusOnKeystroke(true);
            table.putClientProperty("terminateEditOnFocusLost", Boolean.TRUE);
            table.setDefaultRenderer(Object.class, new Drawn());
            table.setDefaultEditor(Object.class, new Typed());
            table.getTableHeader().setReorderingAllowed(false);
            table.getTableHeader().setFont(SphereCreo.SMALL);
            table.getTableHeader().setBackground(p.navHeader());
            table.getTableHeader().setForeground(p.textDim());
            bind("ctrl V", this::paste);
            bind("ctrl C", this::copy);
            bind("DELETE", this::clear);
            // Tab at the last cell makes a row, as writing goes on
            bind("TAB", () -> next(1));
            bind("shift TAB", () -> next(-1));
            final JScrollPane s = new JScrollPane(table);
            s.setBorder(BorderFactory.createEmptyBorder());
            s.getViewport().setBackground(EditorTheme.background());
            below.add(s, BorderLayout.CENTER);
            below.setPreferredSize(new Dimension(400, 190));
            model.fireTableStructureChanged();
            widths();
        }

        private void bind(String key, Runnable r) {
            table.getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT).put(KeyStroke.getKeyStroke(key), key);
            table.getActionMap().put(key, new AbstractAction() {
                @Override
                public void actionPerformed(ActionEvent e) {
                    r.run();
                }
            });
        }

        private void next(int by) {
            if (table.isEditing()) {
                table.getCellEditor().stopCellEditing();
            }
            final int n = grid.width();
            int k = Math.max(0, table.getSelectedRow()) * n + Math.max(0, table.getSelectedColumn()) + by;
            if (k >= n * grid.rows.size()) {
                row(1);
                k = n * (grid.rows.size() - 1);
            }
            if (k >= 0) {
                table.changeSelection(k / n, k % n, false, false);
            }
        }

        private void widths() {
            final FontMetrics m = table.getFontMetrics(table.getFont());
            for (int c = 0; c < table.getColumnCount(); c++) {
                int w = 70;
                for (List<String> r : grid.rows) {
                    w = Math.max(w, Math.min(260, m.stringWidth(c < r.size() ? r.get(c) : "") + 22));
                }
                table.getColumnModel().getColumn(c).setPreferredWidth(w);
            }
        }

        private void refresh() {
            final int r = table.getSelectedRow(), c = table.getSelectedColumn();
            grid.even();
            model.fireTableStructureChanged();
            widths();
            if (r >= 0 && c >= 0 && r < grid.rows.size() && c < grid.width()) {
                table.changeSelection(r, c, false, false);
            }
            write();
        }

        private List<Integer> chosenColumns() {
            final List<Integer> out = new ArrayList<>();
            for (int c : table.getSelectedColumns()) {
                out.add(c);
            }
            return out;
        }

        private final class Model extends AbstractTableModel {
            private static final long serialVersionUID = 1L;

            @Override
            public int getRowCount() {
                return grid.rows.size();
            }

            @Override
            public int getColumnCount() {
                return Math.max(1, grid.width());
            }

            @Override
            public String getColumnName(int c) {
                return (char) ('A' + c % 26) + "  " + (c < grid.columns.size() ? letter(grid.columns.get(c)) : "");
            }

            @Override
            public Object getValueAt(int r, int c) {
                final String s = c < grid.rows.get(r).size() ? grid.rows.get(r).get(c) : "";
                return s.equals(Grid.COVERED) ? "" : s;
            }

            @Override
            public boolean isCellEditable(int r, int c) {
                return !grid.rows.get(r).get(c).equals(Grid.COVERED);
            }

            @Override
            public void setValueAt(Object v, int r, int c) {
                if (!String.valueOf(v).equals(grid.rows.get(r).get(c))) {
                    grid.rows.get(r).set(c, String.valueOf(v));
                    fireTableRowsUpdated(r, r);
                    write();
                }
            }
        }

        /** A cell as it will be printed: its formulas drawn, its column's alignment. */
        private final class Drawn extends DefaultTableCellRenderer {
            private static final long serialVersionUID = 1L;

            private transient TexMath.Formula formula;
            private String side = "l";
            private boolean rule;

            @Override
            public Component getTableCellRendererComponent(JTable t, Object v, boolean on, boolean focus, int r, int c) {
                super.getTableCellRendererComponent(t, v, on, focus, r, c);
                final String s = String.valueOf(v);
                side = c < grid.columns.size() ? letter(grid.columns.get(c)) : "l";
                setHorizontalAlignment(side.equals("r") ? RIGHT : side.equals("c") || side.equals("S") ? CENTER : LEFT);
                setBackground(on ? EditorTheme.selection() : EditorTheme.background());
                setForeground(EditorTheme.foreground());
                rule = r + 1 < grid.rules.size() && !grid.rules.get(r + 1).isEmpty() && grid.style() == 1;
                final String body = s.replaceFirst("^\\\\multicolumn\\{\\d+\\}\\{[^}]*\\}\\{(.*)\\}$", "$1");
                formula = body.contains("\\") || body.contains("$") || body.contains("~") ? TexMath.set("\\text{" + body + "}", 14, false, host.model().macros)
                    : null;
                if (formula != null) {
                    setText("");
                }
                return this;
            }

            @Override
            protected void paintComponent(Graphics g0) {
                super.paintComponent(g0);
                final Graphics2D g = SphereCreo.smooth(g0);
                if (formula != null) {
                    final double k = Math.min(1, Math.min((getWidth() - 6) / Math.max(1, formula.width), (getHeight() - 2) / Math.max(1, formula.height
                        + formula.depth)));
                    final double w = formula.width * k;
                    g.translate(side.equals("r") ? getWidth() - w - 3 : side.equals("c") || side.equals("S") ? (getWidth() - w) / 2 : 3, getHeight() / 2.0
                        + (formula.height - formula.depth) * k / 2);
                    g.scale(k, k);
                    formula.paint(g, 0, 0, getForeground());
                    g.scale(1 / k, 1 / k);
                    g.setTransform(((Graphics2D) g0).getTransform());
                }
                if (rule) {
                    g.setColor(EditorTheme.link());
                    g.setStroke(SphereCreo.stroke(1.6f));
                    g.drawLine(0, getHeight() - 1, getWidth(), getHeight() - 1);
                }
                g.dispose();
            }
        }

        private static final class Typed extends AbstractCellEditor implements TableCellEditor {
            private static final long serialVersionUID = 1L;

            private final JTextField f = new JTextField();

            Typed() {
                f.setFont(FontLoader.getTerminalFont(Font.PLAIN, 13));
                f.setBackground(EditorTheme.background());
                f.setForeground(EditorTheme.foreground());
                f.setCaretColor(EditorTheme.foreground());
                f.setBorder(BorderFactory.createLineBorder(EditorTheme.link()));
                f.addActionListener(e -> stopCellEditing());
                f.addFocusListener(new FocusAdapter() {
                    @Override
                    public void focusGained(FocusEvent e) {
                        f.setCaretPosition(f.getText().length());
                    }
                });
            }

            @Override
            public Object getCellEditorValue() {
                return f.getText();
            }

            @Override
            public Component getTableCellEditorComponent(JTable t, Object v, boolean on, int r, int c) {
                f.setText(String.valueOf(v));
                return f;
            }

            @Override
            public boolean isCellEditable(java.util.EventObject e) {
                return !(e instanceof java.awt.event.MouseEvent m) || m.getClickCount() > 1;
            }
        }

        // ---------------- what is done to the cells

        private void stop() {
            if (table.isEditing()) {
                table.getCellEditor().stopCellEditing();
            }
        }

        private void paste() {
            stop();
            try {
                final Object o = Toolkit.getDefaultToolkit().getSystemClipboard().getData(DataFlavor.stringFlavor);
                put(Grid.cells(String.valueOf(o)));
            } catch (java.awt.datatransfer.UnsupportedFlavorException | IOException | IllegalStateException e) {
                host.say("There are no cells in the clipboard.");
            }
        }

        /** Puts cells at the one chosen; in place of the whole table when it is empty. */
        void put(Grid g) {
            if (g.rows.isEmpty()) {
                return;
            }
            boolean empty = true;
            for (List<String> r : grid.rows) {
                for (String s : r) {
                    empty &= s.isBlank();
                }
            }
            if (empty) {
                final String env = grid.env, options = grid.options;
                grid = g;
                grid.env = env;
                grid.options = options;
            } else {
                final int r0 = Math.max(0, table.getSelectedRow()), c0 = Math.max(0, table.getSelectedColumn());
                for (int r = 0; r < g.rows.size(); r++) {
                    while (grid.rows.size() <= r0 + r) {
                        insert(grid.rows.size());
                    }
                    final List<String> row = grid.rows.get(r0 + r);
                    for (int c = 0; c < g.rows.get(r).size(); c++) {
                        while (row.size() <= c0 + c) {
                            row.add("");
                        }
                        row.set(c0 + c, g.rows.get(r).get(c));
                    }
                }
            }
            refresh();
        }

        private void values() {
            final JFileChooser c = new JFileChooser(host.model().folder().toFile());
            c.setFileFilter(new FileNameExtensionFilter("Files of values (CSV, TSV, TXT, MD)", "csv", "tsv", "txt", "dat", "md"));
            if (c.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
                try {
                    if (Files.size(c.getSelectedFile().toPath()) > 400_000) {
                        host.say("This file is too long for a table.");
                        return;
                    }
                    put(Grid.cells(Files.readString(c.getSelectedFile().toPath())));
                } catch (IOException e) {
                    host.say("The file could not be read: " + e.getMessage());
                }
            }
        }

        private void copy() {
            stop();
            final int[] rs = table.getSelectedRows().length < 2 && table.getSelectedColumns().length < 2 ? range(grid.rows.size()) : table.getSelectedRows(),
                cs = table.getSelectedRows().length < 2 && table.getSelectedColumns().length < 2 ? range(grid.width()) : table.getSelectedColumns();
            final StringBuilder b = new StringBuilder();
            for (int r : rs) {
                for (int k = 0; k < cs.length; k++) {
                    b.append(k == 0 ? "" : "\t").append(TexModel.clean(String.valueOf(model.getValueAt(r, cs[k]))));
                }
                b.append('\n');
            }
            Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(b.toString()), null);
            host.say("The cells are in the clipboard.");
        }

        private static int[] range(int n) {
            final int[] out = new int[n];
            Arrays.setAll(out, k -> k);
            return out;
        }

        private void clear() {
            for (int r : table.getSelectedRows()) {
                for (int c : table.getSelectedColumns()) {
                    grid.rows.get(r).set(c, "");
                }
            }
            refresh();
        }

        private void transpose() {
            stop();
            final Grid g = new Grid();
            for (int c = 0; c < grid.width(); c++) {
                final List<String> row = new ArrayList<>();
                for (List<String> r : grid.rows) {
                    row.add(r.get(c).equals(Grid.COVERED) || r.get(c).startsWith("\\multicolumn") ? r.get(c).replaceFirst(
                        "^\\\\multicolumn\\{\\d+\\}\\{[^}]*\\}\\{(.*)\\}$", "$1").replace(Grid.COVERED, "") : r.get(c));
                }
                g.rows.add(row);
            }
            g.env = grid.env;
            g.options = grid.options;
            final int how = grid.style();
            grid = g;
            grid.style(how, 1);
            refresh();
        }

        /** A row before the one of that number: what comes after keeps its rules. */
        private void insert(int at) {
            final List<String> row = new ArrayList<>();
            for (int c = 0; c < grid.width(); c++) {
                row.add("");
            }
            grid.even();
            if (at == grid.rows.size()) {
                grid.rules.add(at, "");
            } else {
                // the rule stays above the row that had it
                grid.rules.add(at, grid.rules.get(at));
                grid.rules.set(at + 1, "");
            }
            grid.rows.add(at, row);
        }

        private void row(int by) {
            stop();
            final int[] rs = table.getSelectedRows();
            if (by > 0) {
                final int at = rs.length == 0 ? grid.rows.size() : rs[rs.length - 1] + 1;
                final String below = at < grid.rules.size() ? grid.rules.get(at) : "";
                insert(at);
                if (at < grid.rows.size() - 1 && below.startsWith("\\midrule")) {
                    // a row added under the header goes below its rule
                    grid.rules.set(at, below);
                    grid.rules.set(at + 1, "");
                }
                refresh();
                table.changeSelection(at, Math.max(0, table.getSelectedColumn()), false, false);
            } else if (grid.rows.size() > rs.length) {
                for (int k = rs.length - 1; k >= 0; k--) {
                    grid.rows.remove(rs[k]);
                    final String gone = grid.rules.remove(rs[k]);
                    if (!gone.isEmpty() && rs[k] < grid.rules.size() && grid.rules.get(rs[k]).isEmpty()) {
                        grid.rules.set(rs[k], gone);
                    }
                }
                refresh();
            }
        }

        private void column(int by) {
            stop();
            final int[] cs = table.getSelectedColumns();
            if (by > 0) {
                final int at = cs.length == 0 ? grid.width() : cs[cs.length - 1] + 1;
                for (List<String> r : grid.rows) {
                    r.add(Math.min(at, r.size()), "");
                }
                grid.columns.add(Math.min(at, grid.columns.size()), grid.style() == 2 ? "c|" : "c");
                refresh();
                table.changeSelection(Math.max(0, table.getSelectedRow()), at, false, false);
            } else if (grid.width() > cs.length) {
                for (int k = cs.length - 1; k >= 0; k--) {
                    for (List<String> r : grid.rows) {
                        r.remove(cs[k]);
                    }
                    grid.columns.remove(cs[k]);
                }
                refresh();
            }
        }

        private void up(int by) {
            stop();
            final int r = table.getSelectedRow(), to = r + by;
            if (r >= 0 && to >= 0 && to < grid.rows.size()) {
                grid.rows.add(to, grid.rows.remove(r));
                refresh();
                table.changeSelection(to, Math.max(0, table.getSelectedColumn()), false, false);
            }
        }

        private void align(String letter) {
            for (int c : chosenColumns()) {
                final String was = grid.columns.get(c), old = letter(was);
                grid.columns.set(c, old.isEmpty() ? letter : Pattern.compile(old + "(?:\\[[^\\]]*\\])?(?:\\{[^}]*\\})?").matcher(was).replaceFirst(letter));
                if (letter.equals("S") || old.equals("S")) {
                    for (int r = 0; r < grid.rows.size(); r++) {
                        final String s = grid.rows.get(r).get(c);
                        final Matcher m = Pattern.compile("\\$([-+]?[\\d.]+(?:\\s*\\\\pm\\s*[\\d.]+)?)\\$").matcher(s);
                        if (letter.equals("S")) {
                            // such a column sets numbers itself, and what is no number in braces
                            grid.rows.get(r).set(c, m.matches() ? m.group(1) : s.isBlank() || s.matches("[-+]?[\\d.]+(?:\\s*\\\\pm\\s*[\\d.]+)?|\\{.*\\}") ? s
                                : "{" + s + "}");
                        } else {
                            grid.rows.get(r).set(c, s.matches("\\{.*\\}") ? s.substring(1, s.length() - 1) : s.contains("\\pm") && !s.contains("$") ? "$" + s
                                + "$" : s);
                        }
                    }
                }
            }
            refresh();
        }

        private void join() {
            stop();
            final int r = table.getSelectedRow();
            final int[] cs = table.getSelectedColumns();
            if (r < 0) {
                return;
            }
            final List<String> row = grid.rows.get(r);
            final Matcher m = Pattern.compile("^\\\\multicolumn\\{(\\d+)\\}\\{[^}]*\\}\\{(.*)\\}$").matcher(row.get(cs[0]));
            if (m.matches()) {
                row.set(cs[0], m.group(2));
                for (int k = cs[0] + 1; k < row.size() && row.get(k).equals(Grid.COVERED); k++) {
                    row.set(k, "");
                }
            } else if (cs.length > 1) {
                final StringBuilder b = new StringBuilder();
                for (int c : cs) {
                    b.append(b.isEmpty() || row.get(c).isBlank() ? "" : " ").append(row.get(c).replace(Grid.COVERED, ""));
                    row.set(c, Grid.COVERED);
                }
                row.set(cs[0], "\\multicolumn{" + cs.length + "}{c}{" + b + "}");
            }
            refresh();
        }

        private void rule() {
            stop();
            final int r = table.getSelectedRow();
            if (r >= 0) {
                final boolean last = r == grid.rows.size() - 1;
                final String line = grid.style() == 2 ? "\\hline" : last ? "\\bottomrule" : "\\midrule";
                grid.rules.set(r + 1, grid.rules.get(r + 1).isEmpty() ? line : "");
                refresh();
            }
        }

        // ---------------- numbers

        private static final String V = "([-+]?\\d+(?:\\.\\d+)?)";
        private static final Pattern PM = Pattern.compile("(\\$?\\s*)" + V + "((?:\\s*\\\\pm\\s*\\d+(?:\\.\\d+)?)*)(\\s*\\$?)");

        /** A cell's value and error, or null. */
        private static double[] value(String cell) {
            final Matcher m = PM.matcher(cell.strip());
            if (!m.matches()) {
                return null;
            }
            double e = 0;
            final Matcher k = Pattern.compile("\\d+(?:\\.\\d+)?").matcher(m.group(3));
            while (k.find()) {
                e += Math.pow(Double.parseDouble(k.group()), 2);
            }
            final int dot = m.group(2).indexOf('.');
            return new double[] {Double.parseDouble(m.group(2)), Math.sqrt(e), dot < 0 ? 0 : m.group(2).length() - dot - 1};
        }

        private String written(double v, double e, int decimals, int column) {
            final String n = SeditRelations.number(v, e, decimals);
            return n.contains("\\") && !letter(grid.columns.get(column)).equals("S") ? "$" + n + "$" : n;
        }

        private void round() {
            stop();
            int n = 0;
            for (List<String> r : grid.rows) {
                for (int c = 0; c < r.size(); c++) {
                    final Matcher m = PM.matcher(r.get(c).strip());
                    if (!m.matches() || m.group(3).isBlank()) {
                        continue;
                    }
                    double least = Double.MAX_VALUE;
                    final List<Double> errors = new ArrayList<>();
                    final Matcher k = Pattern.compile("\\d+(?:\\.\\d+)?").matcher(m.group(3));
                    while (k.find()) {
                        errors.add(Double.parseDouble(k.group()));
                        least = errors.get(errors.size() - 1) > 0 ? Math.min(least, errors.get(errors.size() - 1)) : least;
                    }
                    final int d = StatCheck.decimals(least == Double.MAX_VALUE ? 0 : least);
                    final StringBuilder b = new StringBuilder(m.group(1)).append(StatCheck.fixed(Double.parseDouble(m.group(2)), d));
                    for (double e : errors) {
                        b.append(" \\pm ").append(StatCheck.fixed(e, d));
                    }
                    final String now = b.append(m.group(4)).toString();
                    n += now.equals(r.get(c)) ? 0 : 1;
                    r.set(c, now);
                }
            }
            refresh();
            host.say(n == 0 ? "Every value has the digits its error asks for." : n + (n == 1 ? " value was" : " values were") + " rounded.");
        }

        private void total() {
            stop();
            final int head = grid.rows.isEmpty() ? 0 : 1;
            final List<String> sum = new ArrayList<>();
            boolean any = false;
            for (int c = 0; c < grid.width(); c++) {
                double v = 0, e = 0;
                int n = 0, d = 0;
                for (int r = head; r < grid.rows.size(); r++) {
                    final double[] x = value(grid.rows.get(r).get(c));
                    if (x != null) {
                        v += x[0];
                        e += x[1] * x[1];
                        d = Math.max(d, (int) x[2]);
                        n++;
                    }
                }
                any |= n > 1;
                sum.add(n > 1 ? written(v, Math.sqrt(e), d, c) : c == 0 ? "Total" : "");
            }
            if (!any) {
                host.say("There are no numbers to add up.");
                return;
            }
            final int at = grid.rows.size();
            insert(at);
            grid.rows.set(at, sum);
            if (grid.style() == 1) {
                grid.rules.set(at, "\\midrule");
            }
            refresh();
            host.say("The errors were added in quadrature, as those of independent rows.");
        }

        private void ratio() {
            stop();
            final int[] cs = table.getSelectedColumns();
            if (cs.length != 2) {
                host.say("Choose two columns: the first is divided by the second.");
                return;
            }
            for (int r = 0; r < grid.rows.size(); r++) {
                final double[] a = value(grid.rows.get(r).get(cs[0])), b = value(grid.rows.get(r).get(cs[1]));
                String s = r == 0 ? "Ratio" : "";
                if (a != null && b != null && b[0] != 0) {
                    final double v = a[0] / b[0];
                    s = SeditRelations.number(v, Math.abs(v) * Math.hypot(a[0] == 0 ? 0 : a[1] / a[0], b[1] / b[0]), 2);
                    s = s.contains("\\") ? "$" + s + "$" : s;
                }
                grid.rows.get(r).add(s);
            }
            grid.columns.add(grid.style() == 2 ? "r|" : "r");
            refresh();
        }

        // ---------------- what it writes

        @Override
        String text() {
            if (old.isEmpty()) {
                return apart(d, at, "\\begin{table}[" + place + "]\n  \\centering\n  \\caption{" + caption + "}\n  \\label{" + label + "}\n" + grid
                    .write("  ") + "\n\\end{table}");
            }
            final int line = head.lastIndexOf('\n') + 1;
            final String in = head.substring(line).isBlank() ? head.substring(line) : "";
            final String whole = head + grid.write(in).substring(in.length()) + tail, t = bare ? whole : filled(filled(whole, "caption", caption,
                "\\end{table"), "label", label, "\\end{table");
            if (found == null) {
                found = t;
            }
            // as long as nothing was set, the table stays as it was written
            return t.equals(found) && !given ? old : t;
        }

        @Override
        String packages() {
            final StringBuilder b = new StringBuilder();
            if (grid.style() == 1) {
                b.append("booktabs ");
            }
            for (String c : grid.columns) {
                if (letter(c).equals("S") && b.indexOf("siunitx") < 0) {
                    b.append("siunitx ");
                }
            }
            return b.toString().strip();
        }
    }

    // ------------------------------------------------------------------
    // A measured quantity
    // ------------------------------------------------------------------

    static final class QuantityDash extends Dash {
        private static final long serialVersionUID = 1L;

        private final JTextField symbol, value, stat, syst, unit, name;
        private final boolean math;
        private boolean kept;
        private final JComponent shown = new JComponent() {
            @Override
            public Dimension getPreferredSize() {
                return new Dimension(300, 66);
            }

            @Override
            protected void paintComponent(Graphics g0) {
                final Graphics2D g = SphereCreo.smooth(g0);
                final SphereCreo.Palette p = SphereCreo.palette();
                final TexMath.Formula f = TexMath.set(inner(), 19, false, Map.of());
                final double k = Math.min(1, (getWidth() - 16) / Math.max(1, f.width));
                g.translate(8, 14 + f.height * k);
                g.scale(k, k);
                f.paint(g, 0, 0, p.text());
                g.setTransform(((Graphics2D) g0).getTransform());
                g.setFont(SphereCreo.SMALL);
                g.setColor(p.textDim());
                g.drawString(notes(), 8, getHeight() - 8);
                g.dispose();
            }
        };

        QuantityDash(Host host, SeditDoc d, int from, int to) {
            super(host, d, from, to);
            math = d.math(from);
            final Runnable now = () -> {
                shown.repaint();
                write();
            };
            final String[] was = read(old);
            symbol = field(was[0], "What is measured, in LaTeX: m_H, \\sigma, ...", v -> now.run());
            value = field(was[1], "The value", v -> now.run());
            stat = field(was[2], "Its error, or the statistical one; +0.3 -0.2 when it has two sides", v -> now.run());
            syst = field(was[3], "The systematic error, when they are given apart", v -> now.run());
            unit = field(was[4], "The unit: GeV, fb^{-1}, pb", v -> now.run());
            name = field("", "A name of letters: the document then prints \\name wherever it stands, and others may follow from it", v -> {
                kept = !v.isBlank();
                now.run();
            });
            final Group g = new Group("Value");
            g.stack(SphereCreo.labeled("Symbol", symbol, 90), SphereCreo.labeled("Value", value, 90), SphereCreo.labeled("Unit", unit, 90));
            g.stack(SphereCreo.labeled("\u00b1 stat", stat, 90), SphereCreo.labeled("\u00b1 syst", syst, 90), new Button(Size.SMALL, SeditIcons.of(16,
                "quantity"), "Round", "To the digits the errors ask for", this::round));
            groups.add(g);
            final Group s = new Group("As it is printed");
            s.add(shown);
            groups.add(s);
            final Group k = new Group("Relations");
            k.stack(SphereCreo.labeled("Name", name, 110));
            groups.add(k);
        }

        /** Reads a quantity written already: symbol, value, stat, syst, unit. */
        private static String[] read(String t) {
            final String[] out = {"", "", "", "", ""};
            final Matcher m = Pattern.compile("^\\$?(?:(.*?)\\s*=\\s*)?([-+]?\\d+(?:\\.\\d+)?)\\s*(?:\\\\pm\\s*([\\d.]+)(?:\\s*\\\\,\\s*\\\\(?:mathrm|text)\\{\\(?stat\\.?\\)?\\})?)?"
                + "\\s*(?:\\\\pm\\s*([\\d.]+)(?:\\s*\\\\,\\s*\\\\(?:mathrm|text)\\{\\(?syst\\.?\\)?\\})?)?\\$?(?:[~\\s]|\\\\,)*\\$?(?:\\\\(?:mathrm|text)\\{)?([^{}$]*(?:\\^\\{-?\\d+\\})?)\\}?\\$?$")
                .matcher(t.strip());
            if (m.matches()) {
                for (int k = 0; k < 5; k++) {
                    out[k] = m.group(k + 1) == null ? "" : m.group(k + 1).strip();
                }
            } else {
                out[0] = t.replaceAll("^\\$|\\$$", "");
            }
            return out;
        }

        @Override
        String title() {
            return "Quantity";
        }

        @Override
        Icon icon() {
            return SeditIcons.of(32, "quantity");
        }

        @Override
        JComponent first() {
            return value.getText().isEmpty() && symbol.getText().isEmpty() ? symbol : value;
        }

        private static double[] error(String s) {
            final Matcher m = Pattern.compile("\\+?\\s*([\\d.]+)\\s*(?:/?\\s*[-−]\\s*([\\d.]+))?").matcher(s.strip());
            try {
                return !m.matches() ? null : new double[] {Double.parseDouble(m.group(1)), Double.parseDouble(m.group(2) == null ? m.group(1) : m.group(2))};
            } catch (NumberFormatException e) {
                return null;
            }
        }

        private static String printed(String s, String what) {
            final Matcher m = Pattern.compile("\\+\\s*([\\d.]+)\\s*/?\\s*[-−]\\s*([\\d.]+)").matcher(s.strip());
            final String e = s.isBlank() ? "" : m.matches() ? "^{+" + m.group(1) + "}_{-" + m.group(2) + "}" : " \\pm " + s.strip();
            return e.isEmpty() || what.isEmpty() ? e : e + "\\,\\mathrm{(" + what + ")}";
        }

        private String core() {
            final boolean both = !stat.getText().isBlank() && !syst.getText().isBlank();
            return value.getText().strip() + printed(stat.getText(), both ? "stat" : "") + printed(syst.getText(), both ? "syst" : "");
        }

        private String inner() {
            final String u = unit.getText().strip();
            return (symbol.getText().isBlank() ? "" : symbol.getText().strip() + " = ") + core() + (u.isEmpty() ? "" : "~\\mathrm{" + u + "}");
        }

        private String notes() {
            final double[] a = error(stat.getText()), b = error(syst.getText());
            double v = 0;
            try {
                v = Double.parseDouble(value.getText().strip());
            } catch (NumberFormatException e) {
                return "";
            }
            if (a == null) {
                return "";
            }
            final double up = Math.hypot(a[0], b == null ? 0 : b[0]), down = Math.hypot(a[1], b == null ? 0 : b[1]), e = (up + down) / 2;
            final String total = b == null ? "" : "total \u00b1" + StatCheck.fixed(e, Math.max(StatCheck.decimals(e), 0));
            final double far = Math.abs(v) / Math.max(e, 1e-300);
            return total + (v == 0 ? "" : (total.isEmpty() ? "" : ", ") + StatCheck.fixed(100 * e / Math.abs(v), far > 100 ? 2 : 1) + "% of the value"
                + (far < 12 ? ", " + StatCheck.fixed(far, 1) + "\u03c3 from 0" : ""));
        }

        private void round() {
            double least = Double.MAX_VALUE;
            for (JTextField f : new JTextField[] {stat, syst}) {
                final double[] e = error(f.getText());
                if (e != null) {
                    least = Math.min(least, Math.min(e[0] > 0 ? e[0] : least, e[1] > 0 ? e[1] : least));
                }
            }
            if (least == Double.MAX_VALUE) {
                host.say("There is no error to round by.");
                return;
            }
            final int dec = StatCheck.decimals(least);
            for (JTextField f : new JTextField[] {value, stat, syst}) {
                final StringBuilder b = new StringBuilder();
                final Matcher m = Pattern.compile("\\d+(?:\\.\\d+)?").matcher(f.getText());
                int k = 0;
                while (m.find()) {
                    b.append(f.getText(), k, m.start()).append(StatCheck.fixed(Double.parseDouble(m.group()), dec));
                    k = m.end();
                }
                f.setText(b.append(f.getText().substring(k)).toString());
            }
        }

        @Override
        String text() {
            if (kept && name.getText().strip().matches("[A-Za-z]+")) {
                final String s = symbol.getText().isBlank() ? "" : symbol.getText().strip() + " = ";
                return s.isEmpty() ? "\\" + name.getText().strip() + (math ? "" : "{}") : math ? s + "\\" + name.getText().strip() : "$" + s + "\\" + name.getText()
                    .strip() + "$";
            }
            return math ? inner() : "$" + inner() + "$";
        }

        @Override
        String packages() {
            if (kept && name.getText().strip().matches("[A-Za-z]+")) {
                // the name is given what it prints when the tool is left
                final String no = host.define(name.getText().strip(), core(), unit.getText().strip(), "");
                if (no != null) {
                    host.say(no);
                }
            }
            return "";
        }
    }

    // ------------------------------------------------------------------
    // Formulas in use
    // ------------------------------------------------------------------

    /** A formula physicists write again and again: its name, its LaTeX, the packages it needs. */
    record Usual(String group, String name, String tex, String pkg) {
    }

    static final List<Usual> USUAL = List.of(
        new Usual("Kinematics", "Invariant mass of two particles", "m_{12}^2 = 2\\,p_{\\mathrm{T},1}\\,p_{\\mathrm{T},2}\\left(\\cosh\\Delta\\eta - \\cos\\Delta\\phi\\right)", ""),
        new Usual("Kinematics", "Invariant mass", "m^2 = \\left(\\sum_i E_i\\right)^2 - \\left|\\sum_i \\vec{p}_i\\right|^2", ""),
        new Usual("Kinematics", "Pseudorapidity", "\\eta = -\\ln\\tan\\frac{\\theta}{2}", ""),
        new Usual("Kinematics", "Rapidity", "y = \\frac{1}{2}\\ln\\frac{E + p_z}{E - p_z}", ""),
        new Usual("Kinematics", "Distance in the (\u03b7, \u03c6) plane", "\\Delta R = \\sqrt{(\\Delta\\eta)^2 + (\\Delta\\phi)^2}", ""),
        new Usual("Kinematics", "Transverse mass", "m_{\\mathrm{T}} = \\sqrt{2\\,p_{\\mathrm{T}}^{\\ell}\\,E_{\\mathrm{T}}^{\\mathrm{miss}}\\left(1 - \\cos\\Delta\\phi\\right)}", ""),
        new Usual("Kinematics", "Missing transverse momentum", "\\vec{p}_{\\mathrm{T}}^{\\,\\mathrm{miss}} = -\\sum_i \\vec{p}_{\\mathrm{T},i}", ""),
        new Usual("Kinematics", "Isolation", "I = \\frac{1}{p_{\\mathrm{T}}}\\left(\\sum_{\\Delta R < 0.3} p_{\\mathrm{T}}^{\\mathrm{ch}} + \\max\\left(0,\\; E_{\\mathrm{T}}^{\\mathrm{neu}} - \\rho A_{\\mathrm{eff}}\\right)\\right)", ""),
        new Usual("Cross sections", "Cross section of a measurement", "\\sigma \\times \\mathcal{B} = \\frac{N_{\\mathrm{obs}} - N_{\\mathrm{bkg}}}{\\mathcal{A}\\,\\varepsilon \\int\\!\\mathcal{L}\\,\\mathrm{d}t}", ""),
        new Usual("Cross sections", "Factorization", "\\sigma = \\sum_{a,b}\\int \\mathrm{d}x_1\\,\\mathrm{d}x_2\\, f_a(x_1,\\mu_F^2)\\, f_b(x_2,\\mu_F^2)\\,\\hat{\\sigma}_{ab}(\\hat{s},\\mu_R^2)", ""),
        new Usual("Cross sections", "Luminosity of a collider", "\\mathcal{L} = \\frac{N_1 N_2\\, n_b\\, f_{\\mathrm{rev}}\\,\\gamma}{4\\pi\\,\\varepsilon_n \\beta^*}\\,F", ""),
        new Usual("Cross sections", "Running coupling", "\\alpha_s(Q^2) = \\frac{12\\pi}{(33 - 2 n_f)\\ln(Q^2/\\Lambda^2)}", ""),
        new Usual("Cross sections", "Decay width and lifetime", "\\Gamma = \\frac{\\hbar}{\\tau} = \\sum_i \\Gamma_i, \\qquad \\mathcal{B}_i = \\frac{\\Gamma_i}{\\Gamma}", ""),
        new Usual("Shapes", "Relativistic Breit\u2013Wigner", "f(m) \\propto \\frac{1}{\\left(m^2 - M^2\\right)^2 + M^2\\Gamma^2}", ""),
        new Usual("Shapes", "Gaussian", "f(x) = \\frac{1}{\\sqrt{2\\pi}\\,\\sigma}\\, \\exp\\left(-\\frac{(x-\\mu)^2}{2\\sigma^2}\\right)", ""),
        new Usual("Shapes", "Crystal Ball", "f(t) \\propto \\begin{cases} e^{-t^2/2} & t > -\\alpha \\\\ \\left(\\frac{n}{\\alpha}\\right)^n e^{-\\alpha^2/2}\\left(\\frac{n}{\\alpha} - \\alpha - t\\right)^{-n} & t \\leq -\\alpha \\end{cases}", "amsmath"),
        new Usual("Shapes", "Falling background of a dijet spectrum", "f(x) = p_0\\,(1-x)^{p_1}\\, x^{-p_2 - p_3 \\ln x}, \\qquad x = m/\\sqrt{s}", ""),
        new Usual("Detector", "Resolution of a calorimeter", "\\frac{\\sigma_E}{E} = \\frac{a}{\\sqrt{E}} \\oplus \\frac{b}{E} \\oplus c", ""),
        new Usual("Detector", "Resolution of a tracker", "\\frac{\\sigma_{p_{\\mathrm{T}}}}{p_{\\mathrm{T}}} = a\\,p_{\\mathrm{T}} \\oplus b", ""),
        new Usual("Detector", "Mean energy loss", "-\\left\\langle\\frac{\\mathrm{d}E}{\\mathrm{d}x}\\right\\rangle = K z^2 \\frac{Z}{A}\\frac{1}{\\beta^2}\\left[\\frac{1}{2}\\ln\\frac{2 m_e c^2\\beta^2\\gamma^2 W_{\\max}}{I^2} - \\beta^2 - \\frac{\\delta(\\beta\\gamma)}{2}\\right]", ""),
        new Usual("Detector", "Multiple scattering", "\\theta_0 = \\frac{13.6~\\mathrm{MeV}}{\\beta c p}\\, z\\sqrt{\\frac{x}{X_0}}\\left[1 + 0.038\\ln\\frac{x}{X_0}\\right]", ""),
        new Usual("Detector", "Cherenkov angle", "\\cos\\theta_{\\mathrm{C}} = \\frac{1}{n\\beta}", ""),
        new Usual("Statistics", "Likelihood of a binned analysis", "L(\\mu,\\boldsymbol{\\theta}) = \\prod_{i} \\frac{\\left(\\mu s_i + b_i\\right)^{n_i}}{n_i!}\\, e^{-(\\mu s_i + b_i)} \\prod_j f(\\tilde{\\theta}_j \\mid \\theta_j)", "amsmath"),
        new Usual("Statistics", "Profile likelihood ratio", "q_\\mu = -2\\ln\\frac{L\\big(\\mu,\\hat{\\hat{\\boldsymbol{\\theta}}}\\big)}{L\\big(\\hat{\\mu},\\hat{\\boldsymbol{\\theta}}\\big)}", "amsmath"),
        new Usual("Statistics", "CLs", "\\mathrm{CL}_{s} = \\frac{\\mathrm{CL}_{s+b}}{\\mathrm{CL}_{b}} < 0.05", ""),
        new Usual("Statistics", "Expected significance", "Z = \\sqrt{2\\left[(s+b)\\ln\\left(1+\\frac{s}{b}\\right) - s\\right]}", ""),
        new Usual("Statistics", "\u03c7\u00b2 with correlations", "\\chi^2 = (\\boldsymbol{d}-\\boldsymbol{p})^{\\mathsf{T}}\\, V^{-1}\\, (\\boldsymbol{d}-\\boldsymbol{p})", "amsmath"),
        new Usual("Statistics", "Propagation of errors", "\\sigma_f^2 = \\sum_{i,j} \\frac{\\partial f}{\\partial x_i}\\, V_{ij}\\, \\frac{\\partial f}{\\partial x_j}", ""),
        new Usual("Statistics", "Weighted average", "\\hat{\\mu} = \\frac{\\sum_i x_i/\\sigma_i^2}{\\sum_i 1/\\sigma_i^2}, \\qquad \\sigma_{\\hat{\\mu}}^2 = \\frac{1}{\\sum_i 1/\\sigma_i^2}", ""),
        new Usual("Statistics", "Correlated combination", "\\hat{\\mu} = \\sum_i w_i x_i, \\qquad w_i = \\frac{\\sum_j V^{-1}_{ij}}{\\sum_{j,k} V^{-1}_{jk}}", ""),
        new Usual("Field theory", "Standard Model Lagrangian", "\\mathcal{L} = -\\frac{1}{4}F_{\\mu\\nu}F^{\\mu\\nu} + i\\bar{\\psi}\\gamma^\\mu D_\\mu\\psi + \\bar{\\psi}_i y_{ij}\\psi_j\\phi + \\mathrm{h.c.} + \\left|D_\\mu\\phi\\right|^2 - V(\\phi)", ""),
        new Usual("Field theory", "Higgs potential", "V(\\phi) = -\\mu^2\\phi^\\dagger\\phi + \\lambda\\left(\\phi^\\dagger\\phi\\right)^2, \\qquad v = \\sqrt{\\mu^2/\\lambda} \\simeq 246~\\mathrm{GeV}", ""),
        new Usual("Field theory", "Quark mixing matrix", "V_{\\mathrm{CKM}} = \\begin{pmatrix} V_{ud} & V_{us} & V_{ub} \\\\ V_{cd} & V_{cs} & V_{cb} \\\\ V_{td} & V_{ts} & V_{tb} \\end{pmatrix}", "amsmath"),
        new Usual("Field theory", "Neutrino oscillation", "P(\\nu_\\alpha \\to \\nu_\\beta) = \\sin^2 2\\theta\\, \\sin^2\\left(\\frac{1.27\\,\\Delta m^2 L}{E}\\right)", ""),
        new Usual("Field theory", "Effective field theory", "\\mathcal{L}_{\\mathrm{eff}} = \\mathcal{L}_{\\mathrm{SM}} + \\sum_i \\frac{c_i}{\\Lambda^2}\\,\\mathcal{O}_i^{(6)} + \\dots", ""),
        new Usual("Field theory", "Mandelstam variables", "s = (p_1 + p_2)^2, \\quad t = (p_1 - p_3)^2, \\quad u = (p_1 - p_4)^2", ""));

    static boolean plainKey(KeyEvent e) {
        return !e.isControlDown() && !e.isAltDown() && !e.isMetaDown();
    }
}
