package com.sphere.core.commands.components.sedit;

import com.sphere.core.commands.components.TextLineNumber;
import com.sphere.core.commands.components.editor.AutoIndenter;
import com.sphere.core.commands.components.editor.BracketMatcher;
import com.sphere.core.commands.components.editor.CodeTextPane;
import com.sphere.core.commands.components.editor.EditorActions;
import com.sphere.core.commands.components.editor.EditorDiagnostic;
import com.sphere.core.commands.components.editor.EditorFileIO;
import com.sphere.core.commands.components.editor.EditorState;
import com.sphere.core.commands.components.editor.EditorTheme;
import com.sphere.core.commands.components.editor.EditorWidgets.Anchor;
import com.sphere.core.commands.components.editor.EditorWidgets.OverlayPane;
import com.sphere.core.commands.components.editor.FindWidget;
import com.sphere.core.commands.components.editor.LanguageSpec;
import com.sphere.core.commands.components.editor.SmartUndoManager;
import com.sphere.core.commands.components.editor.SyntaxHighlighter;
import com.sphere.fonts.FontLoader;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Image;
import java.awt.KeyboardFocusManager;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.StringSelection;
import java.awt.datatransfer.Transferable;
import java.awt.datatransfer.UnsupportedFlavorException;
import java.awt.event.ActionEvent;
import java.awt.event.InputEvent;
import java.awt.event.KeyAdapter;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.Path2D;
import java.awt.geom.Rectangle2D;
import java.io.File;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.swing.AbstractAction;
import javax.swing.Action;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JViewport;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.TransferHandler;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.text.AbstractDocument;
import javax.swing.text.AttributeSet;
import javax.swing.text.BadLocationException;
import javax.swing.text.DocumentFilter;
import javax.swing.text.Position;

/**
 * One text being written: its file, its lines with their numbers, and what is done for the writer while the keys go
 * down. Two slashes in a formula make a fraction of what stands before them, a second digit after ^ opens the braces it
 * needs, the two ends of an environment keep the same name, what is pasted becomes what it should be in LaTeX. One
 * Ctrl+Z takes any of these back and leaves what was typed.
 */
final class SeditDoc extends JPanel {
    private static final long serialVersionUID = 1L;

    enum Mode {
        LATEX("LaTeX", LanguageSpec.LATEX), MARKDOWN("Markdown", LanguageSpec.MARKDOWN), BIB("References", LanguageSpec.LATEX),
        TEXT("Text", LanguageSpec.NONE);

        final String title;
        final LanguageSpec spec;

        Mode(String title, LanguageSpec spec) {
            this.title = title;
            this.spec = spec;
        }

        static Mode of(String name) {
            final String n = name.toLowerCase(Locale.ROOT);
            return n.matches(".*\\.(?:tex|ltx|sty|cls|tikz|bbl|def)") ? LATEX : n.matches(".*\\.(?:md|markdown|mdown)") ? MARKDOWN
                : n.endsWith(".bib") ? BIB : TEXT;
        }
    }

    /** What a document asks of the window it stands in. */
    interface Host {
        void edited(SeditDoc d);

        void moved(SeditDoc d);

        /** The state shown on its tab changed: saved, renamed, modified. */
        void named(SeditDoc d);

        /** A mark of the margin was clicked, or the fixes of a place asked for. */
        void marks(SeditDoc d, int line, Point at);

        /** Files were dropped at a place of the text. */
        void dropped(SeditDoc d, int offset, List<File> files);

        void picture(SeditDoc d, Image image);

        /** A reference was pasted: true when it was taken. */
        boolean reference(SeditDoc d, String bib);

        /** A block of cells was pasted: the LaTeX of a table of them, "" when it has been taken, null when it is text. */
        String table(SeditDoc d, String cells);

        /** Ctrl was held and the text clicked. */
        void follow(SeditDoc d, int offset);

        /** A package the text inserted needs. */
        void need(SeditDoc d, String packages);
    }

    final CodeTextPane pane = new CodeTextPane();
    final SmartUndoManager undo;
    final LineMargin margin;
    final FindWidget find;
    final OverlayPane layers;
    final JScrollPane scroll;
    private final transient AutoIndenter indenter;
    private final transient SyntaxHighlighter highlighter;
    private final transient Host host;
    private final JPanel notices = new JPanel();

    Mode mode = Mode.LATEX;
    /** Its file, or null for a text not saved yet, that has a name all the same. */
    transient Path file;
    String name;
    /** What a tool at work does before the text goes back in time: it ends. */
    transient Runnable settle;
    private transient Charset charset = StandardCharsets.UTF_8;
    private boolean bom, went;
    private String ending = System.lineSeparator();
    private long stamp;
    private String saved = "";
    private boolean dirty;
    private int version, textVersion = -1;
    private String text = "";
    private boolean quiet;
    /** Writing helps: quick formulas, twin names, smart pasting. */
    static boolean helps = EditorState.flag("sedit.helps", true);

    SeditDoc(Host host, String name) {
        super(new BorderLayout());
        this.host = host;
        this.name = name;
        pane.setFont(FontLoader.getTerminalFont(Font.PLAIN, points()));
        pane.setWordWrap(EditorState.flag("sedit.wrap", true));
        pane.setIndentGuidesVisible(false);
        pane.setOccurrencesVisible(false);
        pane.setFocusTraversalKeys(KeyboardFocusManager.FORWARD_TRAVERSAL_KEYS, Set.of());
        pane.setFocusTraversalKeys(KeyboardFocusManager.BACKWARD_TRAVERSAL_KEYS, Set.of());
        undo = new SmartUndoManager(pane.getDocument());
        pane.getDocument().addUndoableEditListener(undo);
        pane.setAtomicRunner(undo::group);
        highlighter = new SyntaxHighlighter(pane, mode.spec);
        pane.setSyntax(highlighter);
        pane.setLanguage(mode.spec);
        indenter = new AutoIndenter(pane, mode.spec, 2);
        indenter.setAutoClose(true);
        new BracketMatcher(pane);
        scroll = new JScrollPane(pane);
        scroll.setBorder(BorderFactory.createEmptyBorder());
        scroll.getVerticalScrollBar().setUnitIncrement(20);
        scroll.getHorizontalScrollBar().setUnitIncrement(20);
        scroll.getViewport().setScrollMode(JViewport.SIMPLE_SCROLL_MODE);
        margin = new LineMargin();
        scroll.setRowHeaderView(margin);
        scroll.getRowHeader().setScrollMode(JViewport.SIMPLE_SCROLL_MODE);
        find = new FindWidget(pane, highlighter);
        layers = new OverlayPane(scroll);
        layers.addOverlay(find, Anchor.TOP_RIGHT, 20, -4);
        notices.setLayout(new javax.swing.BoxLayout(notices, javax.swing.BoxLayout.Y_AXIS));
        notices.setVisible(false);
        add(notices, BorderLayout.NORTH);
        add(layers, BorderLayout.CENTER);
        scroll.getViewport().addChangeListener(e -> {
            if (veil != null) {
                veil.repaint();
            }
        });
        pane.getDocument().addDocumentListener(new DocumentListener() {
            @Override
            public void insertUpdate(DocumentEvent e) {
                changed(e.getOffset(), e.getLength(), true);
            }

            @Override
            public void removeUpdate(DocumentEvent e) {
                changed(e.getOffset(), e.getLength(), false);
            }

            @Override
            public void changedUpdate(DocumentEvent e) {
                // attributes only
            }
        });
        ((AbstractDocument) pane.getDocument()).setDocumentFilter(new Twins());
        pane.addCaretListener(e -> {
            if (!quiet) {
                leaveFields(e.getDot());
                if (veil != null) {
                    veil.repaint();
                }
                host.moved(this);
            }
        });
        keys();
        mouse();
        pane.setTransferHandler(new Carrier());
        mode(mode);
        theme();
    }

    static int points() {
        return Math.max(9, Math.min(40, EditorState.number("sedit.font", 14)));
    }

    /** The height of the letters, kept for the next texts. */
    void points(int points) {
        EditorState.setNumber("sedit.font", Math.max(9, Math.min(40, points)));
        pane.setFont(FontLoader.getTerminalFont(Font.PLAIN, points()));
        margin.repaint();
    }

    void theme() {
        pane.applyTheme();
        highlighter.refreshTheme();
        find.refreshTheme();
        margin.theme();
        scroll.getViewport().setBackground(EditorTheme.background());
        scroll.getRowHeader().setBackground(EditorTheme.gutterBackground());
        for (String c : new String[] {JScrollPane.LOWER_LEFT_CORNER, JScrollPane.LOWER_RIGHT_CORNER}) {
            final JPanel p = new JPanel();
            p.setBackground(EditorTheme.background());
            scroll.setCorner(c, p);
        }
        setBackground(EditorTheme.background());
        repaint();
    }

    void mode(Mode m) {
        mode = m;
        highlighter.setLanguage(m.spec);
        pane.setLanguage(m.spec);
        indenter.setLanguage(m.spec);
        indenter.setIndentation(false, m == Mode.LATEX || m == Mode.BIB ? 2 : 4);
        indenter.setAutoClose(m != Mode.TEXT);
        pane.setWatermark(m == Mode.LATEX ? List.of(new String[] {"Complete a command", "\\"}, new String[] {"Find a command of the ribbon",
            "Ctrl+Q"}, new String[] {"Typeset", "Ctrl+Enter"}) : List.of());
    }

    // ------------------------------------------------------------------
    // Its text
    // ------------------------------------------------------------------

    String text() {
        if (textVersion != version) {
            text = pane.getText();
            textVersion = version;
        }
        return text;
    }

    /** Counts the changes of the text: the same number, the same text. */
    int version() {
        return version;
    }

    boolean dirty() {
        return dirty;
    }

    /** The lines, from 0, that are not in the text last saved: those the margin marks in blue. */
    BitSet edited() {
        margin.compare();
        return (BitSet) margin.touched.clone();
    }

    Path path() {
        return file != null ? file : Path.of(System.getProperty("java.io.tmpdir"), "sphere-sedit", "new", name).toAbsolutePath();
    }

    private void changed(int at, int length, boolean in) {
        version++;
        went &= backing;
        shift(at, length, in);
        final boolean was = dirty;
        dirty = pane.getDocument().getLength() != saved.length() || !text().equals(saved);
        if (quiet) {
            return;
        }
        if (was != dirty) {
            host.named(this);
        }
        host.edited(this);
    }

    /** Reads its file. */
    void load(Path p) throws IOException {
        final EditorFileIO.Loaded l = EditorFileIO.read(p.toFile());
        file = p.toAbsolutePath().normalize();
        name = String.valueOf(file.getFileName());
        charset = l.charset;
        bom = l.bom;
        ending = l.text.contains("\r\n") ? "\r\n" : "\n";
        stamp = modified();
        put(l.text.replace("\r\n", "\n").replace('\r', '\n'));
        mode(Mode.of(name));
        if (l.fellBack) {
            notice("This file is not in UTF-8: it was read as " + charset.displayName() + ".", null, "Save in UTF-8", () -> {
                charset = StandardCharsets.UTF_8;
                dirty = true;
                host.named(this);
            });
        }
    }

    /** Puts a text in place of the whole, as a file read does. */
    void put(String t) {
        quiet = true;
        try {
            fields.clear();
            pane.setText(t);
            pane.setCaretPosition(0);
            saved = t;
            undo.discardAllEdits();
        } finally {
            quiet = false;
        }
        dirty = false;
        margin.clean();
        host.named(this);
        host.edited(this);
    }

    /** The text of a document that was never written: it is asked for when the window closes. */
    void unsaved() {
        saved = "";
        dirty = !text().isEmpty();
        host.named(this);
    }

    void save(Path p) throws IOException {
        final String t = text();
        EditorFileIO.write(p.toFile(), ending.equals("\n") ? t : t.replace("\n", ending), charset, bom);
        final boolean other = !p.equals(file);
        file = p.toAbsolutePath().normalize();
        name = String.valueOf(file.getFileName());
        saved = t;
        dirty = false;
        stamp = modified();
        margin.clean();
        if (other) {
            mode(Mode.of(name));
        }
        host.named(this);
    }

    /** Writes in UTF-8 from now on: its characters are not all in the encoding the file had. */
    void toUtf8() {
        charset = StandardCharsets.UTF_8;
        bom = false;
    }

    private long modified() {
        try {
            return Files.getLastModifiedTime(file).toMillis();
        } catch (IOException e) {
            return 0;
        }
    }

    /** Sees whether another program wrote the file: its text is taken when nothing was typed here since, else asked. */
    void look() {
        if (file == null || stamp == 0 || !Files.isRegularFile(file) || modified() == stamp) {
            return;
        }
        stamp = modified();
        final Runnable take = () -> {
            final int at = pane.getCaretPosition();
            final Point seen = scroll.getViewport().getViewPosition();
            try {
                load(file);
                pane.setCaretPosition(Math.min(at, pane.getDocument().getLength()));
                SwingUtilities.invokeLater(() -> scroll.getViewport().setViewPosition(seen));
            } catch (IOException e) {
                notice(name + " could not be read again: " + e.getMessage(), EditorTheme.errorSquiggle());
            }
        };
        if (dirty) {
            notice(name + " was changed by another program.", EditorTheme.warningSquiggle(), "Take its text", take, "Keep mine", () -> {
            });
        } else {
            take.run();
        }
    }

    Runnable notice(String words, Color color) {
        return notice(words, color, null, null, null, null);
    }

    Runnable notice(String words, Color color, String label, Runnable run) {
        return notice(words, color, label, run, null, null);
    }

    /** Says something above the text, with what can be done about it; gives what takes it away. */
    Runnable notice(String words, Color color, String label, Runnable run, String other, Runnable otherRun) {
        final JPanel p = new JPanel(new BorderLayout(8, 0));
        p.setBackground(EditorTheme.mix(color == null ? EditorTheme.link() : color, EditorTheme.background(), 0.14f));
        p.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(0, 3, 1, 0, color == null ? EditorTheme.link()
            : color), BorderFactory.createEmptyBorder(3, 10, 3, 6)));
        final JLabel l = new JLabel(words);
        l.setFont(FontLoader.getGlobalFont(Font.PLAIN, 12));
        l.setForeground(EditorTheme.foreground());
        p.add(l, BorderLayout.CENTER);
        final JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 4, 0));
        buttons.setOpaque(false);
        final Runnable away = () -> {
            notices.remove(p);
            notices.setVisible(notices.getComponentCount() > 0);
            revalidate();
            repaint();
        };
        final String[] labels = {label, other};
        final Runnable[] runs = {run, otherRun};
        for (int k = 0; k < 2; k++) {
            final Runnable r = runs[k];
            if (labels[k] != null) {
                buttons.add(link(labels[k], () -> {
                    away.run();
                    r.run();
                    pane.requestFocusInWindow();
                }));
            }
        }
        buttons.add(link("\u00d7", away));
        p.add(buttons, BorderLayout.EAST);
        while (notices.getComponentCount() > 1) {
            notices.remove(0);
        }
        notices.add(p);
        notices.setVisible(true);
        revalidate();
        if (color == null) {
            // a mere word of what was done goes by itself
            final Timer t = new Timer(12_000, e -> away.run());
            t.setRepeats(false);
            t.start();
        }
        return away;
    }

    private static JButton link(String label, Runnable r) {
        final JButton b = new JButton(label);
        b.setUI(new javax.swing.plaf.basic.BasicButtonUI());
        b.setFont(FontLoader.getGlobalFont(Font.BOLD, 11));
        b.setForeground(EditorTheme.link());
        b.setContentAreaFilled(false);
        b.setBorder(BorderFactory.createEmptyBorder(2, 6, 2, 6));
        b.setFocusable(false);
        b.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        b.addActionListener(e -> r.run());
        return b;
    }

    // ------------------------------------------------------------------
    // Edits
    // ------------------------------------------------------------------

    /** Changes the text in one step of Ctrl+Z; the caret stays at what it stood before. */
    void apply(List<TexModel.Edit> edits) {
        final List<TexModel.Edit> all = new ArrayList<>(edits);
        all.sort((a, b) -> b.from() != a.from() ? Integer.compare(b.from(), a.from()) : Integer.compare(b.to(), a.to()));
        pane.atomic(() -> {
            for (TexModel.Edit e : all) {
                replace(e.from(), e.to(), e.text());
            }
        });
    }

    void replace(int from, int to, String with) {
        try {
            ((AbstractDocument) pane.getDocument()).replace(from, to - from, with, null);
        } catch (BadLocationException e) {
            // the text changed under the edit: nothing is better than a wrong place
            java.awt.Toolkit.getDefaultToolkit().beep();
        }
    }

    /** Goes to a place: its line comes in the upper third of the view when it was out of sight. */
    void go(int offset) {
        final int at = Math.max(0, Math.min(offset, pane.getDocument().getLength()));
        pane.setCaretPosition(at);
        final Rectangle r = where(at);
        if (r != null) {
            final JViewport v = scroll.getViewport();
            final Rectangle seen = v.getViewRect();
            if (r.y < seen.y + 10 || r.y + r.height > seen.y + seen.height - 30) {
                v.setViewPosition(new Point(0, Math.max(0, Math.min(r.y - seen.height / 3, Math.max(0, pane.getHeight() - seen.height)))));
            }
        }
        pane.requestFocusInWindow();
    }

    void select(int from, int to) {
        go(from);
        pane.select(from, to);
    }

    Rectangle where(int offset) {
        try {
            final Rectangle2D r = pane.modelToView2D(Math.max(0, Math.min(offset, pane.getDocument().getLength())));
            return r == null ? null : r.getBounds();
        } catch (BadLocationException e) {
            return null;
        }
    }

    private String indent(int at) {
        final String t = text();
        final int from = t.lastIndexOf('\n', at - 1) + 1;
        int k = from;
        while (k < at && (t.charAt(k) == ' ' || t.charAt(k) == '\t')) {
            k++;
        }
        return t.substring(from, k);
    }

    /**
     * Inserts a text where each # is a place to fill: what was selected goes into the first, Tab leads to the next. A
     * block stands on lines of its own. A # that is meant is written \# for LaTeX, U+E001 for others.
     */
    void insert(String template, boolean block) {
        final String t = text();
        final int a = pane.getSelectionStart(), b = pane.getSelectionEnd();
        insert(template, block, a, b, t.substring(a, b));
    }

    void insert(String template, boolean block, int a, int b, String chosen) {
        final String t = text(), in = indent(a);
        final StringBuilder s = new StringBuilder();
        if (block) {
            final boolean before = !t.substring(t.lastIndexOf('\n', a - 1) + 1, a).isBlank();
            final int lineEnd = t.indexOf('\n', b) < 0 ? t.length() : t.indexOf('\n', b);
            s.append(before ? "\n" + in : "").append(template.replace("\n", "\n" + in));
            if (!t.substring(b, lineEnd).isBlank()) {
                s.append('\n').append(in);
            }
        } else {
            s.append(template.replace("\n", "\n" + in));
        }
        final List<int[]> places = new ArrayList<>();
        final StringBuilder out = new StringBuilder();
        for (int k = 0; k < s.length(); k++) {
            final char c = s.charAt(k);
            if (c == '\\' && k + 1 < s.length() && s.charAt(k + 1) == '#') {
                out.append("\\#");
                k++;
            } else if (c == '\uE001') {
                out.append('#');
            } else if (c == '#') {
                final String fill = places.isEmpty() ? chosen.replace("\n", "\n" + in) : "";
                places.add(new int[] {a + out.length(), a + out.length() + fill.length()});
                out.append(fill);
            } else {
                out.append(c);
            }
        }
        if (places.isEmpty() && !chosen.isEmpty()) {
            out.append(chosen);
        }
        pane.atomic(() -> replace(a, b, out.toString()));
        fields.clear();
        // an empty place first: what was selected needs no filling
        int first = -1;
        for (int k = 0; k < places.size() && first < 0; k++) {
            first = places.get(k)[0] == places.get(k)[1] ? k : -1;
        }
        if (first < 0) {
            pane.setCaretPosition(a + out.length());
            return;
        }
        if (places.size() > 1) {
            fields.addAll(places);
            fieldsEnd = a + out.length();
            field = first;
            pane.setPlaceholders(new ArrayList<>(fields), field);
        }
        pane.setCaretPosition(places.get(first)[0]);
        pane.requestFocusInWindow();
    }

    /** Wraps what is selected between two marks, or takes them away when it has them. */
    void wrap(String open, String close) {
        final int a = pane.getSelectionStart(), b = pane.getSelectionEnd();
        final String t = text();
        if (a >= open.length() && t.startsWith(open, a - open.length()) && t.startsWith(close, b)) {
            pane.atomic(() -> {
                replace(b, b + close.length(), "");
                replace(a - open.length(), a, "");
            });
            pane.select(a - open.length(), b - open.length());
            return;
        }
        final String in = t.substring(a, b);
        if (in.startsWith(open) && in.endsWith(close) && in.length() >= open.length() + close.length()) {
            pane.atomic(() -> replace(a, b, in.substring(open.length(), in.length() - close.length())));
            pane.select(a, b - open.length() - close.length());
            return;
        }
        pane.atomic(() -> replace(a, b, open + in + close));
        pane.select(a + open.length(), a + open.length() + in.length());
        pane.requestFocusInWindow();
    }

    void bold() {
        wrap(mode == Mode.MARKDOWN ? "**" : math(pane.getSelectionStart()) ? "\\mathbf{" : "\\textbf{", mode == Mode.MARKDOWN ? "**" : "}");
    }

    void italic() {
        wrap(mode == Mode.MARKDOWN ? "*" : math(pane.getSelectionStart()) ? "\\mathit{" : "\\textit{", mode == Mode.MARKDOWN ? "*" : "}");
    }

    /** Inserts something of a formula: between $ signs when the caret is not in one. */
    void insertMath(String code, String packages) {
        final int at = pane.getSelectionStart();
        final String t = text();
        if (mode == Mode.TEXT || mode == Mode.BIB && !code.contains("#")) {
            insert(code, false);
            return;
        }
        if (math(at)) {
            final int end = pane.getSelectionEnd();
            final boolean letter = code.matches(".*\\\\[A-Za-z]+") && end < t.length() && Character.isLetter(t.charAt(end));
            insert(letter ? code + " " : code, false);
        } else {
            insert("$" + code + "$", false);
        }
        if (!packages.isEmpty()) {
            host.need(this, packages);
        }
    }

    private static final Set<String> FORMULAS = Set.of("equation", "align", "gather", "multline", "displaymath", "math", "eqnarray",
        "flalign", "alignat", "split", "aligned", "gathered", "cases", "dmath");

    boolean math(int at) {
        return mode != Mode.TEXT && math(text(), at);
    }

    /** True when a place stands in a formula, read from the paragraph it is in. */
    static boolean math(String t, int at) {
        int p = Math.max(0, at - 1);
        while (p > 0 && !(t.charAt(p) == '\n' && t.charAt(p - 1) == '\n')) {
            p--;
        }
        boolean in = false;
        int words = -1;
        for (int k = p; k < at; k++) {
            final char c = t.charAt(k);
            if (c == '\\' && k + 1 < at) {
                final char d = t.charAt(k + 1);
                if (d == '(' || d == '[') {
                    in = true;
                } else if (d == ')' || d == ']') {
                    in = false;
                } else if (t.startsWith("\\begin{", k) || t.startsWith("\\end{", k)) {
                    final boolean begin = d == 'b';
                    final int a = k + (begin ? 7 : 5), e = t.indexOf('}', a);
                    if (e > 0 && e < a + 30 && FORMULAS.contains(t.substring(a, e).replace("*", ""))) {
                        in = begin || in && Set.of("split", "aligned", "gathered", "cases").contains(t.substring(a, e));
                    }
                } else if (in && (t.startsWith("\\text{", k) || t.startsWith("\\mbox{", k) || t.startsWith("\\intertext{", k))) {
                    final int open = t.indexOf('{', k), e = closing(t, open);
                    if (e < 0 || e >= at) {
                        // words inside a formula, where a $ may open another
                        words = open;
                        break;
                    }
                    k = e;
                    continue;
                }
                k++;
            } else if (c == '%') {
                final int e = t.indexOf('\n', k);
                if (e < 0 || e >= at) {
                    return false;
                }
                k = e;
            } else if (c == '$') {
                if (k + 1 < at && t.charAt(k + 1) == '$' && !in) {
                    k++;
                    in = true;
                } else if (k + 1 < t.length() && t.charAt(k + 1) == '$' && in && t.startsWith("$$", k) && k + 1 < at) {
                    k++;
                    in = false;
                } else {
                    in = !in;
                }
            }
        }
        return words < 0 && in;
    }

    /** The place of the brace that closes the one at a place, or -1. */
    static int closing(String t, int open) {
        int depth = 0;
        for (int k = open; k >= 0 && k < t.length(); k++) {
            final char c = t.charAt(k);
            if (c == '\\') {
                k++;
            } else if (c == '{') {
                depth++;
            } else if (c == '}' && --depth == 0) {
                return k;
            }
        }
        return -1;
    }

    // ------------------------------------------------------------------
    // Places to fill
    // ------------------------------------------------------------------

    private final transient List<int[]> fields = new ArrayList<>();
    private int field, fieldsEnd;

    private void shift(int at, int length, boolean in) {
        if (fields.isEmpty()) {
            return;
        }
        for (int k = 0; k < fields.size(); k++) {
            final int[] f = fields.get(k);
            if (in) {
                if (at < f[0] || at == f[0] && k != field) {
                    f[0] += length;
                    f[1] += length;
                } else if (at <= f[1]) {
                    f[1] += length;
                }
            } else {
                f[0] = at + length <= f[0] ? f[0] - length : Math.min(f[0], at);
                f[1] = at + length <= f[1] ? f[1] - length : Math.min(f[1], Math.max(at, f[0]));
            }
        }
        fieldsEnd = in ? at <= fieldsEnd ? fieldsEnd + length : fieldsEnd : Math.max(0, at + length <= fieldsEnd ? fieldsEnd - length
            : Math.min(fieldsEnd, at));
        pane.setPlaceholders(new ArrayList<>(fields), field);
    }

    /** Leaves the places to fill when the caret goes elsewhere. */
    private void leaveFields(int dot) {
        if (!fields.isEmpty() && (dot < fields.get(0)[0] || dot > fieldsEnd)) {
            fields.clear();
            pane.setPlaceholders(List.of(), -1);
        }
    }

    boolean step(int by) {
        if (fields.isEmpty()) {
            return false;
        }
        field += by;
        if (field < 0) {
            field = 0;
        }
        if (field >= fields.size()) {
            final int end = Math.min(fieldsEnd, pane.getDocument().getLength());
            fields.clear();
            pane.setPlaceholders(List.of(), -1);
            pane.setCaretPosition(end);
            return true;
        }
        final int[] f = fields.get(field).clone();
        pane.setPlaceholders(new ArrayList<>(fields), field);
        pane.select(f[0], f[1]);
        return true;
    }

    boolean filling() {
        return !fields.isEmpty();
    }

    /** Asked before Tab and the arrows do what they do: the completion. */
    void tab(java.util.function.BooleanSupplier completion) {
        indenter.setTabInterceptor(() -> completion.getAsBoolean() || step(1), () -> step(-1));
    }

    // ------------------------------------------------------------------
    // Twins: the two ends of an environment
    // ------------------------------------------------------------------

    private static final Pattern END = Pattern.compile("\\\\(begin|end)\\{([^{}\\n]*)\\}");

    /** Writes into the name at the other end of an environment what is written into one. */
    private final class Twins extends DocumentFilter {
        private boolean busy;

        @Override
        public void insertString(FilterBypass fb, int offset, String s, AttributeSet a) throws BadLocationException {
            replace(fb, offset, 0, s, a);
        }

        @Override
        public void remove(FilterBypass fb, int offset, int length) throws BadLocationException {
            replace(fb, offset, length, "", null);
        }

        @Override
        public void replace(FilterBypass fb, int offset, int length, String s, AttributeSet a) throws BadLocationException {
            final String with = s == null ? "" : s;
            final int twin = busy || quiet || !helps || mode != Mode.LATEX || length > 30 || with.length() > 30 || !with.matches("[A-Za-z*]*")
                || length == 0 && with.isEmpty() ? -1 : twin(offset, length);
            if (twin < 0) {
                if (length > 0 && with.isEmpty()) {
                    fb.remove(offset, length);
                } else {
                    fb.replace(offset, length, with, a);
                }
                return;
            }
            busy = true;
            final BadLocationException[] x = {null};
            undo.group(() -> {
                try {
                    // the later one first: the earlier keeps its place
                    for (int at : twin > offset ? new int[] {twin, offset} : new int[] {offset, twin}) {
                        fb.replace(at, length, with, a);
                    }
                } catch (BadLocationException e) {
                    x[0] = e;
                }
            });
            busy = false;
            if (x[0] != null) {
                throw x[0];
            }
        }

        /** The same place in the name at the other end, or -1 when the place is in no such name. */
        private int twin(int offset, int length) {
            final String t = text();
            final int line = t.lastIndexOf('\n', offset - 1) + 1, end = t.indexOf('\n', offset) < 0 ? t.length() : t.indexOf('\n', offset);
            final Matcher m = END.matcher(t).region(line, end);
            while (m.find()) {
                if (offset < m.start(2) || offset + length > m.end(2) || m.group(2).isEmpty()) {
                    continue;
                }
                final String name = m.group(2);
                final Pattern p = Pattern.compile("\\\\(begin|end)\\{" + Pattern.quote(name) + "\\}");
                int depth = 0;
                if (m.group(1).equals("begin")) {
                    final Matcher o = p.matcher(t).region(m.end(), Math.min(t.length(), m.end() + 200_000));
                    while (o.find()) {
                        depth += o.group(1).equals("begin") ? 1 : -1;
                        if (depth < 0) {
                            return o.start() + 5 + offset - m.start(2);
                        }
                    }
                } else {
                    final List<int[]> open = new ArrayList<>();
                    final Matcher o = p.matcher(t).region(Math.max(0, m.start() - 200_000), m.start());
                    while (o.find()) {
                        if (o.group(1).equals("begin")) {
                            open.add(new int[] {o.start() + 7});
                        } else if (!open.isEmpty()) {
                            open.remove(open.size() - 1);
                        }
                    }
                    return open.isEmpty() ? -1 : open.get(open.size() - 1)[0] + offset - m.start(2);
                }
                return -1;
            }
            return -1;
        }
    }

    // ------------------------------------------------------------------
    // Keys
    // ------------------------------------------------------------------

    void bind(String key, Runnable r) {
        pane.getInputMap().put(KeyStroke.getKeyStroke(key), key);
        pane.getActionMap().put(key, new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                r.run();
            }
        });
    }

    private void keys() {
        bind("control Z", () -> back(true));
        bind("control Y", () -> back(false));
        bind("control shift Z", () -> back(false));
        bind("control F", () -> find.open(false));
        bind("control H", () -> find.open(true));
        bind("F3", () -> find.step(1));
        bind("shift F3", () -> find.step(-1));
        bind("control D", () -> EditorActions.duplicate(pane, true));
        bind("control shift K", () -> EditorActions.deleteLines(pane));
        bind("alt UP", () -> EditorActions.moveLines(pane, true));
        bind("alt DOWN", () -> EditorActions.moveLines(pane, false));
        bind("control L", () -> EditorActions.selectLine(pane));
        bind("control J", () -> EditorActions.joinLines(pane));
        bind("control SLASH", () -> EditorActions.toggleLineComment(pane));
        bind("control DIVIDE", () -> EditorActions.toggleLineComment(pane));
        bind("alt shift RIGHT", () -> EditorActions.expandSelection(pane));
        bind("alt shift LEFT", () -> EditorActions.shrinkSelection(pane));
        bind("control B", this::bold);
        bind("control I", this::italic);
        bind("control PLUS", () -> points(points() + 1));
        bind("control EQUALS", () -> points(points() + 1));
        bind("control ADD", () -> points(points() + 1));
        bind("control MINUS", () -> points(points() - 1));
        bind("control SUBTRACT", () -> points(points() - 1));
        bind("control 0", () -> points(14));
        bind("alt ENTER", () -> {
            final Rectangle r = where(pane.getCaretPosition());
            host.marks(this, pane.lineAt(pane.getCaretPosition()), r == null ? new Point() : new Point(r.x, r.y + r.height));
        });
        final Object enter = pane.getInputMap().get(KeyStroke.getKeyStroke("ENTER"));
        final Action usual = pane.getActionMap().get(enter);
        pane.getActionMap().put(enter, new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                if (mode != Mode.LATEX || !helps || !enter()) {
                    usual.actionPerformed(e);
                }
            }
        });
        pane.addKeyListener(new KeyAdapter() {
            @Override
            public void keyTyped(KeyEvent e) {
                if (helps && mode != Mode.TEXT && (e.getModifiersEx() & (InputEvent.CTRL_DOWN_MASK | InputEvent.META_DOWN_MASK
                    | InputEvent.ALT_DOWN_MASK)) == 0 && typed(e.getKeyChar())) {
                    e.consume();
                }
            }

            @Override
            public void keyPressed(KeyEvent e) {
                if (e.getKeyCode() == KeyEvent.VK_ESCAPE && filling()) {
                    fields.clear();
                    pane.setPlaceholders(List.of(), -1);
                }
            }
        });
    }

    /** True when the last change was one of Ctrl+Z or Ctrl+Y. */
    boolean wentBack() {
        return went;
    }

    void back(boolean undoing) {
        if (settle != null) {
            settle.run();
        }
        if (undoing ? undo.canUndo() : undo.canRedo()) {
            went = true;
            backing = true;
            try {
                travel(undoing);
            } finally {
                backing = false;
            }
        }
    }

    private boolean backing;

    private void travel(boolean undoing) {
        if (undoing ? undo.canUndo() : undo.canRedo()) {
            final String a = text();
            if (undoing) {
                undo.undo();
            } else {
                undo.redo();
            }
            // the caret goes to the end of what came back, or of its first part when two places changed
            final String b = text();
            int p = 0, s = 0;
            final int n = Math.min(a.length(), b.length());
            while (p < n && a.charAt(p) == b.charAt(p)) {
                p++;
            }
            while (s < n - p && a.charAt(a.length() - 1 - s) == b.charAt(b.length() - 1 - s)) {
                s++;
            }
            int at = b.length() - s;
            if (at - p > 14 && a.length() - s - p > 14) {
                final String after = a.substring(p, p + 12);
                int k = 0;
                while (k < 40 && !b.startsWith(after, p + k)) {
                    k++;
                }
                at = k < 40 ? p + k : at;
            }
            pane.setCaretPosition(Math.max(0, Math.min(at, b.length())));
        }
    }

    private static final Pattern BEGUN = Pattern.compile("\\\\begin\\{([A-Za-z]+\\*?)\\}(?:\\[[^\\]]*\\]|\\{[^{}]*\\})*\\s*$");
    private static final Pattern ITEM = Pattern.compile("^(\\s*)\\\\item\\b(\\s*\\[[^\\]]*\\])?(.*)$");

    /** Enter in LaTeX: closes the environment just begun, goes on with a list; false when it is an ordinary one. */
    private boolean enter() {
        final int at = pane.getSelectionStart();
        if (at != pane.getSelectionEnd()) {
            return false;
        }
        final String t = text();
        final int line = t.lastIndexOf('\n', at - 1) + 1;
        final int end = t.indexOf('\n', at) < 0 ? t.length() : t.indexOf('\n', at);
        final String before = t.substring(line, at), after = t.substring(at, end);
        if (!after.isBlank()) {
            return false;
        }
        final String in = indent(at);
        final Matcher b = BEGUN.matcher(before);
        if (b.find() && open(t, at, b.group(1))) {
            final String item = b.group(1).matches("itemize|enumerate") ? "\\item " : "";
            final String inner = "\n" + in + (b.group(1).equals("document") ? "" : "  ") + item;
            pane.atomic(() -> replace(at, end, inner + "\n" + in + "\\end{" + b.group(1) + "}"));
            pane.setCaretPosition(at + inner.length());
            return true;
        }
        final Matcher i = ITEM.matcher(before);
        if (i.matches()) {
            if (i.group(3).isBlank()) {
                // an empty item ends the list: the caret goes to a line after it
                final int close = t.indexOf("\\end{", end), gone = Math.min(t.length(), end + 1) - line;
                final int after2 = close < 0 ? -1 : t.indexOf('}', close) + 1;
                final String list = after2 <= 0 ? "" : indent(close);
                pane.atomic(() -> {
                    if (after2 > 0) {
                        replace(after2, after2, "\n" + list);
                    }
                    replace(line, line + gone, "");
                });
                if (after2 > 0) {
                    pane.setCaretPosition(Math.min(pane.getDocument().getLength(), after2 - gone + 1 + list.length()));
                }
                return true;
            }
            pane.atomic(() -> replace(at, end, "\n" + i.group(1) + (i.group(2) == null ? "\\item " : "\\item[] ")));
            pane.setCaretPosition(at + 1 + i.group(1).length() + 6);
            return true;
        }
        return false;
    }

    /** True when an environment begun before a place has no end after it. */
    private static boolean open(String t, int at, String name) {
        final Matcher m = Pattern.compile("\\\\(begin|end)\\{" + Pattern.quote(name) + "\\}").matcher(t);
        int depth = 0;
        while (m.find()) {
            depth += m.group(1).equals("begin") ? 1 : -1;
        }
        return depth > 0 && at >= 0;
    }

    /** What two or three signs say in a formula. */
    private static final String[][] SIGNS = {
        {"<->", "\\leftrightarrow "}, {"-->", "\\longrightarrow "}, {"->", "\\to "}, {"<-", "\\leftarrow "}, {"=>", "\\Rightarrow "},
        {"<=", "\\leq "}, {">=", "\\geq "}, {"!=", "\\neq "}, {"/=", "\\neq "}, {"~=", "\\simeq "}, {"~~", "\\approx "}, {"+-", "\\pm "},
        {"-+", "\\mp "}, {"...", "\\dots "}, {"**", "\\times "}, {"<<", "\\ll "}, {">>", "\\gg "}, {"||", "\\| "},
    };

    private int spaced = -1;

    /** A key typed in LaTeX or Markdown: true when it has been written otherwise than as it is. */
    private boolean typed(char c) {
        final int at = pane.getSelectionStart();
        if (at != pane.getSelectionEnd() || c < ' ' || c == 127) {
            return false;
        }
        final String t = text();
        final char before = at > 0 ? t.charAt(at - 1) : 0;
        if (c == ' ' && at == spaced && before == ' ') {
            // the command written for the signs has its space already
            spaced = -1;
            return true;
        }
        final int wrote = spaced;
        spaced = -1;
        if (c == '>' && helps && wrote == at && at >= 11 && t.startsWith("\\leftarrow ", at - 11) && math(at)) {
            // <-> : the <- became \leftarrow as soon as it was typed, so the arrow both ways is made of it
            put(at, at, ">");
            put(at - 11, at + 1, "\\leftrightarrow ");
            spaced = at - 11 + "\\leftrightarrow ".length();
            return true;
        }
        if (c == '"' && mode == Mode.LATEX) {
            if (before == '\\' || math(at) || comment(t, at) || verbatim(t, at)) {
                return false;
            }
            put(at, at, before == 0 || Character.isWhitespace(before) || "([{~-`".indexOf(before) >= 0 ? "``" : "''");
            return true;
        }
        if (mode == Mode.LATEX && (c == '[' || c == '(') && before == '\\' && (at < 2 || t.charAt(at - 2) != '\\')) {
            // \[ and \( open a formula: their other half comes with them
            put(at, at, c == '[' ? "[  \\]" : "(  \\)");
            pane.setCaretPosition(at + 2);
            return true;
        }
        if ("[(".indexOf(c) >= 0 && t.startsWith("\\left", Math.max(0, at - 5)) && at >= 5) {
            put(at, at, c + "  \\right" + (c == '[' ? "]" : ")"));
            pane.setCaretPosition(at + 2);
            return true;
        }
        if (!math(at)) {
            return false;
        }
        if (before == '/' && c == '/') {
            return fraction(t, at);
        }
        if (Character.isDigit(c) && at > 1 && Character.isLetterOrDigit(before) && (t.charAt(at - 2) == '^' || t.charAt(at - 2) == '_')
            && Character.isDigit(before)) {
            // x^12 is x^{1}2 for LaTeX: the braces come with the second digit
            put(at, at, String.valueOf(c));
            put(at - 1, at + 1, "{" + before + c + "}");
            pane.setCaretPosition(at + 2);
            return true;
        }
        if (c == '-' && (before == '^' || before == '_')) {
            put(at, at, "-");
            put(at, at + 1, "{-}");
            pane.setCaretPosition(at + 2);
            return true;
        }
        for (String[] s : SIGNS) {
            final int n = s[0].length() - 1;
            if (s[0].charAt(n) == c && at >= n && t.startsWith(s[0].substring(0, n), at - n) && (at == n || t.charAt(at - n - 1) != '\\')) {
                // the signs as typed first, so that Ctrl+Z gives them back
                put(at, at, String.valueOf(c));
                put(at - n, at + 1, s[1]);
                spaced = at - n + s[1].length();
                return true;
            }
        }
        return false;
    }

    private void put(int from, int to, String s) {
        undo.closeTyping();
        pane.atomic(() -> replace(from, to, s));
        pane.setCaretPosition(from + s.length());
    }

    private static boolean comment(String t, int at) {
        final int line = t.lastIndexOf('\n', at - 1) + 1;
        for (int k = line; k < at; k++) {
            if (t.charAt(k) == '\\') {
                k++;
            } else if (t.charAt(k) == '%') {
                return true;
            }
        }
        return false;
    }

    private static boolean verbatim(String t, int at) {
        final int a = Math.max(t.lastIndexOf("\\begin{verbatim}", at), t.lastIndexOf("\\begin{lstlisting}", at));
        return a >= 0 && Math.max(t.lastIndexOf("\\end{verbatim}", at), t.lastIndexOf("\\end{lstlisting}", at)) < a;
    }

    /** Two slashes: what stands before them becomes the numerator of a fraction. */
    private boolean fraction(String t, int at) {
        final int end = at - 1;
        int k = end;
        final String open = "([{", close = ")]}";
        while (k > 0) {
            final char c = t.charAt(k - 1);
            if (close.indexOf(c) >= 0) {
                int depth = 0, j = k - 1;
                while (j >= 0) {
                    final char d = t.charAt(j);
                    depth += close.indexOf(d) >= 0 ? 1 : open.indexOf(d) >= 0 ? -1 : 0;
                    if (depth == 0) {
                        break;
                    }
                    j--;
                }
                if (j < 0) {
                    break;
                }
                k = j;
            } else if (Character.isLetterOrDigit(c) || "\\^_'.!".indexOf(c) >= 0) {
                k--;
            } else {
                break;
            }
        }
        String top = t.substring(k, end);
        if (top.startsWith("(") && top.endsWith(")") && closingRound(top) == top.length() - 1) {
            top = top.substring(1, top.length() - 1);
        }
        put(at, at, "/");
        final String code = "\\frac{" + top + "}{}";
        put(k, at + 1, code);
        // the numerator first when there was nothing to put there
        fields.clear();
        fields.add(new int[] {k + 6, k + 6 + top.length()});
        fields.add(new int[] {k + code.length() - 1, k + code.length() - 1});
        fieldsEnd = k + code.length();
        field = top.isEmpty() ? 0 : 1;
        pane.setPlaceholders(new ArrayList<>(fields), field);
        pane.setCaretPosition(fields.get(field)[0]);
        return true;
    }

    private static int closingRound(String s) {
        int depth = 0;
        for (int k = 0; k < s.length(); k++) {
            depth += s.charAt(k) == '(' ? 1 : s.charAt(k) == ')' ? -1 : 0;
            if (depth == 0) {
                return k;
            }
        }
        return -1;
    }

    // ------------------------------------------------------------------
    // Mouse
    // ------------------------------------------------------------------

    private void mouse() {
        final MouseAdapter m = new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) {
                if (SwingUtilities.isLeftMouseButton(e) && e.isControlDown()) {
                    host.follow(SeditDoc.this, pane.viewToModel2D(e.getPoint()));
                }
            }

            @Override
            public void mouseMoved(MouseEvent e) {
                if (e.isControlDown()) {
                    final int[] r = link(pane.viewToModel2D(e.getPoint()));
                    pane.setLink(r == null ? -1 : r[0], r == null ? -1 : r[1]);
                    pane.setCursor(Cursor.getPredefinedCursor(r == null ? Cursor.TEXT_CURSOR : Cursor.HAND_CURSOR));
                } else if (pane.getCursor().getType() == Cursor.HAND_CURSOR) {
                    pane.setLink(-1, -1);
                    pane.setCursor(Cursor.getPredefinedCursor(Cursor.TEXT_CURSOR));
                }
            }
        };
        pane.addMouseListener(m);
        pane.addMouseMotionListener(m);
        pane.addMouseWheelListener(e -> {
            if (e.isControlDown()) {
                points(points() + (e.getWheelRotation() < 0 ? 1 : -1));
            } else {
                pane.getParent().dispatchEvent(SwingUtilities.convertMouseEvent(pane, e, pane.getParent()));
            }
        });
        margin.addMouseListener(new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) {
                final int line = pane.lineAt(pane.viewToModel2D(new Point(0, e.getY())));
                if (margin.marks.containsKey(line) && e.getX() < 20) {
                    host.marks(SeditDoc.this, line, SwingUtilities.convertPoint(margin, e.getPoint(), pane));
                } else {
                    pane.requestFocusInWindow();
                    pane.select(pane.lineStartOffset(line), Math.min(pane.getDocument().getLength(), pane.lineEndOffset(line) + 1));
                }
            }
        });
    }

    private static final Pattern LINKS = Pattern.compile("\\\\(?:[A-Za-z]*ref|[A-Za-z]*cite[a-z]*|input|include|includegraphics|bibliography"
        + "|url|href|label|addbibresource)\\*?(?:\\[[^\\]]*\\])*\\{([^{}]*)\\}|\\b(?:https?|ftp)://[^\\s{}\\\\]+");

    /** The stretch at a place that leads somewhere, or null. */
    int[] link(int at) {
        final String t = text();
        final int line = t.lastIndexOf('\n', Math.max(0, at - 1)) + 1, end = t.indexOf('\n', at) < 0 ? t.length() : t.indexOf('\n', at);
        final Matcher m = LINKS.matcher(t).region(line, end);
        while (m.find()) {
            if (at >= m.start() && at <= m.end()) {
                int a = m.group(1) == null ? m.start() : m.start(1), b = m.group(1) == null ? m.end() : m.end(1);
                // one of several keys
                if (m.group(1) != null && at > a && at <= b) {
                    final int c0 = t.lastIndexOf(',', at - 1), c1 = t.indexOf(',', at);
                    a = c0 >= a ? c0 + 1 : a;
                    b = c1 >= 0 && c1 < b ? c1 : b;
                }
                return new int[] {a, b};
            }
        }
        return null;
    }

    // ------------------------------------------------------------------
    // What is pasted and dropped
    // ------------------------------------------------------------------

    private static final Pattern BIB_ENTRY = Pattern.compile("(?s)^\\s*@[A-Za-z]+\\s*\\{\\s*[^,\\s]+\\s*,.*\\}\\s*$");
    private static final Pattern ADDRESS = Pattern.compile("^(?:https?|ftp)://\\S+$");

    /** Writes a text for LaTeX: the characters that mean something to it, and the quotes. */
    static String plain(String s) {
        final StringBuilder b = new StringBuilder();
        for (int k = 0; k < s.length(); k++) {
            final char c = s.charAt(k);
            switch (c) {
                case '%', '&', '#', '_', '$', '{', '}' -> b.append('\\').append(c);
                case '“' -> b.append("``");
                case '”' -> b.append("''");
                case '‘' -> b.append('`');
                case '’' -> b.append('\'');
                case '–' -> b.append("--");
                case '—' -> b.append("---");
                case '…' -> b.append("\\dots{}");
                case ' ' -> b.append('~');
                case '­', '​' -> {
                }
                case '~' -> b.append("\\textasciitilde{}");
                case '^' -> b.append("\\textasciicircum{}");
                case '\\' -> b.append("\\textbackslash{}");
                case '<', '>' -> b.append('$').append(c).append('$');
                default -> b.append(c);
            }
        }
        return b.toString();
    }

    private void paste(String raw) {
        final String s = raw.replace("\r\n", "\n").replace('\r', '\n');
        final int a = pane.getSelectionStart(), b = pane.getSelectionEnd();
        String now = s, said = null;
        if (helps && mode == Mode.LATEX && !comment(text(), a) && !verbatim(text(), a)) {
            if (BIB_ENTRY.matcher(s).matches() && host.reference(this, s.strip())) {
                return;
            }
            final String[] lines = s.strip().split("\n");
            final boolean cells = lines.length > 1 && lines[0].contains("\t") && lines[1].contains("\t");
            if (cells && !s.contains("\\\\")) {
                final String code = host.table(this, s);
                if (code != null && code.isEmpty()) {
                    return;
                }
                if (code != null) {
                    undo.closeTyping();
                    insert(code, true, a, b, "");
                    notice("The cells were pasted as a table.", null, "Keep the text as it was", () -> {
                        undo.undo();
                        pane.replaceSelection(s);
                    });
                    return;
                }
            }
            if (ADDRESS.matcher(s.strip()).matches() && !math(a) && !text().substring(Math.max(0, a - 5), a).matches("(?s).*\\\\url\\{|.*[{=]")) {
                now = "\\url{" + s.strip().replace("%", "\\%") + "}";
                host.need(this, "hyperref,url");
            } else if (!s.contains("\\") && !s.contains("$") && !s.contains("{") && !math(a) && s.strip().contains(" ")) {
                now = plain(s);
                said = now.equals(s) ? null : "The text was pasted with its %, &, _, # and quotes written for LaTeX.";
            } else if (math(a) && !s.contains("\\")) {
                now = symbols(s);
                said = now.equals(s) ? null : "The symbols were pasted as LaTeX commands.";
            }
        }
        final String with = now;
        undo.closeTyping();
        pane.atomic(() -> replace(a, b, with));
        pane.setCaretPosition(Math.min(pane.getDocument().getLength(), a + with.length()));
        if (said != null) {
            notice(said, null, "Paste as it was", () -> {
                undo.undo();
                pane.select(a, b);
                pane.replaceSelection(s);
            });
        }
    }

    /** Pastes a text, as Ctrl+V does with what the clipboard holds. */
    void paste2(String s) {
        paste(s);
    }

    /** The symbols of a formula copied from a page, as commands: α as \alpha. */
    static String symbols(String s) {
        final StringBuilder b = new StringBuilder();
        boolean name = false;
        for (int c : s.codePoints().toArray()) {
            final String n = c < 128 ? null : BY_CODE.get(c);
            if (n == null) {
                // a letter after a command would be read as its name
                b.append(name && Character.isLetter(c) ? " " : "").appendCodePoint(c == 0x2212 ? '-' : c);
            } else {
                b.append('\\').append(n);
            }
            name = n != null;
        }
        return b.toString();
    }

    private static final Map<Integer, String> BY_CODE = new HashMap<>();

    static {
        for (TexWords.Symbol s : TexWords.symbols().values()) {
            BY_CODE.putIfAbsent(s.code(), s.name());
        }
    }

    /** What goes in and out of the text by the clipboard and by dragging. */
    private final class Carrier extends TransferHandler {
        private static final long serialVersionUID = 1L;

        private transient Position from, to;

        @Override
        public boolean canImport(TransferSupport s) {
            return s.isDataFlavorSupported(DataFlavor.stringFlavor) || s.isDataFlavorSupported(DataFlavor.javaFileListFlavor) || s
                .isDataFlavorSupported(DataFlavor.imageFlavor);
        }

        @Override
        public boolean importData(TransferSupport s) {
            final Transferable t = s.getTransferable();
            try {
                int at = pane.getCaretPosition();
                if (s.isDrop()) {
                    at = ((javax.swing.text.JTextComponent.DropLocation) s.getDropLocation()).getIndex();
                    if (from != null && to != null && at > from.getOffset() && at < to.getOffset()) {
                        // dropped inside what is being moved: the move would have taken the text away with itself
                        return false;
                    }
                }
                if (t.isDataFlavorSupported(DataFlavor.javaFileListFlavor)) {
                    final List<File> files = new ArrayList<>();
                    for (Object f : (List<?>) t.getTransferData(DataFlavor.javaFileListFlavor)) {
                        files.add((File) f);
                    }
                    host.dropped(SeditDoc.this, at, files);
                    return true;
                }
                if (t.isDataFlavorSupported(DataFlavor.stringFlavor)) {
                    final String text = (String) t.getTransferData(DataFlavor.stringFlavor);
                    if (s.isDrop()) {
                        final int p = at;
                        pane.atomic(() -> replace(p, p, text.replace("\r\n", "\n")));
                        pane.select(p, p + text.length());
                    } else {
                        paste(text);
                    }
                    return true;
                }
                if (t.isDataFlavorSupported(DataFlavor.imageFlavor)) {
                    host.picture(SeditDoc.this, (Image) t.getTransferData(DataFlavor.imageFlavor));
                    return true;
                }
            } catch (UnsupportedFlavorException | IOException | RuntimeException e) {
                notice("This could not be pasted: " + e.getMessage(), EditorTheme.warningSquiggle());
            }
            return false;
        }

        @Override
        public int getSourceActions(JComponent c) {
            return COPY_OR_MOVE;
        }

        @Override
        protected Transferable createTransferable(JComponent c) {
            final int a = pane.getSelectionStart(), b = pane.getSelectionEnd();
            if (a == b) {
                return null;
            }
            try {
                from = pane.getDocument().createPosition(a);
                to = pane.getDocument().createPosition(b);
            } catch (BadLocationException e) {
                return null;
            }
            return new StringSelection(text().substring(a, b));
        }

        @Override
        protected void exportDone(JComponent c, Transferable data, int action) {
            if (action == MOVE && from != null && to != null && to.getOffset() > from.getOffset()) {
                replace(from.getOffset(), to.getOffset(), "");
            }
            from = to = null;
        }
    }

    // ------------------------------------------------------------------
    // What is said of the lines
    // ------------------------------------------------------------------

    /** Shows the problems of this file: waved under the words, marked beside the numbers. */
    void problems(List<TexCheck.Problem> all, List<TexLog.Message> said) {
        final List<EditorDiagnostic> d = new ArrayList<>();
        final Map<Integer, TexCheck.Level> marks = new HashMap<>();
        final String t = text();
        final Set<Integer> errors = new HashSet<>();
        for (TexCheck.Problem p : all) {
            final int from = Math.min(p.from(), t.length()), line = pane.lineAt(from);
            marks.merge(line, p.level(), (a, b) -> a.compareTo(b) <= 0 ? a : b);
            if (p.level() == TexCheck.Level.ERROR) {
                errors.add(line);
            }
            d.add(new EditorDiagnostic(line + 1, from - pane.lineStartOffset(line) + 1, Math.max(1, Math.min(p.to(), pane.lineEndOffset(line))
                - from), severity(p.level()), "", p.message(), "sedit"));
        }
        for (TexLog.Message m : said) {
            final int line = m.line() - 1;
            if (line < 0 || line >= pane.lineCountTotal() || m.level() == TexCheck.Level.ERROR && errors.contains(line)) {
                continue;
            }
            marks.merge(line, m.level(), (a, b) -> a.compareTo(b) <= 0 ? a : b);
            final String s = pane.lineText(line);
            int at = m.word().isEmpty() ? -1 : s.indexOf(m.word());
            int length = m.word().length();
            if (at < 0) {
                at = s.length() - s.stripLeading().length();
                length = Math.max(1, s.strip().length());
            }
            if (m.level() != TexCheck.Level.ADVICE) {
                d.add(new EditorDiagnostic(line + 1, at + 1, length, severity(m.level()), "", m.plain(), "LaTeX"));
            }
        }
        pane.setDiagnostics(d);
        margin.marks = marks;
        margin.repaint();
    }

    private static EditorDiagnostic.Severity severity(TexCheck.Level l) {
        return switch (l) {
            case ERROR -> EditorDiagnostic.Severity.ERROR;
            case WARNING -> EditorDiagnostic.Severity.WARNING;
            default -> EditorDiagnostic.Severity.INFO;
        };
    }

    private Veil veil;

    /** Fades all but the paragraph being written. */
    void alone(boolean on) {
        if (on && veil == null) {
            veil = new Veil();
            layers.add(veil, Integer.valueOf(50));
            veil.setBounds(0, 0, 10_000, 10_000);
        } else if (!on && veil != null) {
            layers.remove(veil);
            veil = null;
        }
        revalidate();
        layers.repaint();
    }

    /** Alone, the text is a column in the middle of the window, as wide as one reads with ease. */
    @Override
    public java.awt.Insets getInsets() {
        final java.awt.Insets i = super.getInsets();
        if (veil != null) {
            final int column = pane.getFontMetrics(pane.getFont()).charWidth('m') * 96 + margin.getPreferredSize().width, side = Math.max(0, (getWidth()
                - column) / 2);
            i.left += side;
            i.right += side;
        }
        return i;
    }

    /** A veil over the paragraphs that are not being written: the mouse goes through it. */
    private final class Veil extends JComponent {
        private static final long serialVersionUID = 1L;

        @Override
        public boolean contains(int x, int y) {
            return false;
        }

        @Override
        protected void paintComponent(Graphics g) {
            final String t = text();
            final int at = Math.min(pane.getCaretPosition(), t.length());
            int a = at, b = at;
            while (a > 0 && !(t.charAt(a - 1) == '\n' && (a < 2 || t.charAt(a - 2) == '\n'))) {
                a--;
            }
            while (b < t.length() && !(t.charAt(b) == '\n' && (b + 1 >= t.length() || t.charAt(b + 1) == '\n'))) {
                b++;
            }
            final Rectangle top = where(a), bottom = where(b), seen = SwingUtilities.convertRectangle(scroll.getViewport(), scroll
                .getViewport().getBounds(), layers);
            if (top != null && bottom != null) {
                final Point o = SwingUtilities.convertPoint(pane, 0, 0, layers);
                seen.x = SwingUtilities.convertPoint(scroll.getViewport(), 0, 0, layers).x;
                final Graphics2D v = (Graphics2D) g.create(seen.x, 0, scroll.getViewport().getWidth(), scroll.getViewport().getHeight());
                v.setColor(EditorTheme.alpha(EditorTheme.background(), 165));
                v.fillRect(0, 0, seen.width, Math.max(0, o.y + top.y));
                v.fillRect(0, o.y + bottom.y + bottom.height, seen.width, 10_000);
                v.dispose();
            }
        }
    }

    /**
     * The numbers of the lines, written by TextLineNumber, and beside them what there is to say of each: an error, a
     * warning or an advice on the left, the lines changed since the last save on the right.
     */
    final class LineMargin extends TextLineNumber {
        private static final long serialVersionUID = 1L;

        private transient Map<Integer, TexCheck.Level> marks = Map.of();
        private final BitSet touched = new BitSet();
        private int seen = -1;

        LineMargin() {
            super(pane, 3);
            attach();
            setUpdateFont(true);
            // the room of the marks on the left: the same width in all as the gaps it was given
            setBorderGap(13);
            theme();
        }

        void theme() {
            setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(0, 0, 0, 1, EditorTheme.gutterBorder()), BorderFactory
                .createEmptyBorder(0, 18, 0, 9)));
            setBackground(EditorTheme.gutterBackground());
            setForeground(EditorTheme.gutterForeground());
            setCurrentLineForeground(EditorTheme.gutterCurrentForeground());
        }

        void clean() {
            touched.clear();
            seen = -1;
            repaint();
        }

        /** The lines that are not in the text last saved. */
        private void compare() {
            if (seen == version) {
                return;
            }
            seen = version;
            touched.clear();
            if (!dirty || saved.isEmpty()) {
                return;
            }
            final String[] a = saved.split("\n", -1), b = text().split("\n", -1);
            int s = 0;
            while (s < a.length && s < b.length && a[s].equals(b[s])) {
                s++;
            }
            int x = a.length, y = b.length;
            while (x > s && y > s && a[x - 1].equals(b[y - 1])) {
                x--;
                y--;
            }
            final Set<String> old = new HashSet<>(List.of(a).subList(s, x));
            for (int k = s; k < y; k++) {
                if (!old.contains(b[k])) {
                    touched.set(k);
                }
            }
        }

        @Override
        public void paintComponent(Graphics g0) {
            super.paintComponent(g0);
            compare();
            if (marks.isEmpty() && touched.isEmpty()) {
                return;
            }
            final Graphics2D g = (Graphics2D) g0.create();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            final Rectangle clip = g.getClipBounds();
            final int first = pane.lineAt(pane.viewToModel2D(new Point(0, clip.y))), last = pane.lineAt(pane.viewToModel2D(new Point(0, clip.y
                + clip.height)));
            for (int line = first; line <= last; line++) {
                final TexCheck.Level l = marks.get(line);
                final boolean t = touched.get(line);
                if (l == null && !t) {
                    continue;
                }
                final Rectangle r = where(pane.lineStartOffset(line));
                if (r == null) {
                    continue;
                }
                if (t) {
                    final Rectangle e = where(pane.lineEndOffset(line));
                    g.setColor(EditorTheme.modified());
                    g.fillRect(getWidth() - 5, r.y, 3, (e == null ? r : e).y + r.height - r.y);
                }
                if (l != null) {
                    final double x = 4.5, y = r.y + r.height / 2.0 - 4.5;
                    if (l == TexCheck.Level.ERROR) {
                        g.setColor(EditorTheme.errorSquiggle());
                        g.fill(new java.awt.geom.Ellipse2D.Double(x, y, 9, 9));
                    } else if (l == TexCheck.Level.WARNING) {
                        g.setColor(EditorTheme.warningSquiggle());
                        final Path2D.Double p = new Path2D.Double();
                        p.moveTo(x + 4.5, y - 0.5);
                        p.lineTo(x + 9.5, y + 9);
                        p.lineTo(x - 0.5, y + 9);
                        p.closePath();
                        g.fill(p);
                    } else {
                        g.setColor(EditorTheme.infoSquiggle());
                        g.draw(new java.awt.geom.Ellipse2D.Double(x + 1.5, y + 1.5, 6, 6));
                    }
                }
            }
            g.dispose();
        }
    }
}
