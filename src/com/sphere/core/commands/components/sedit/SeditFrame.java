package com.sphere.core.commands.components.sedit;

import com.sphere.core.commands.components.editor.EditorActions;
import com.sphere.core.commands.components.editor.EditorFileIO;
import com.sphere.core.commands.components.editor.EditorState;
import com.sphere.core.commands.components.editor.EditorTheme;
import com.sphere.core.commands.components.editor.EditorWidgets.FlatSplitPane;
import com.sphere.core.commands.components.editor.LanguageSpec;
import com.sphere.core.commands.components.g4editor.ActionPalette;
import com.sphere.core.commands.components.g4editor.Icons;
import com.sphere.core.commands.components.g4editor.SphereCreo;
import com.sphere.core.commands.components.g4editor.SphereCreo.Button;
import com.sphere.core.commands.components.g4editor.SphereCreo.Group;
import com.sphere.core.commands.components.g4editor.SphereCreo.Size;
import com.sphere.core.commands.components.sedit.SeditDoc.Mode;
import com.sphere.core.commands.components.sedit.SeditInsert.Dash;
import com.sphere.core.commands.components.sedit.SeditParts.Cell;
import com.sphere.core.commands.components.sedit.SeditParts.Row;
import com.sphere.core.commands.components.sedit.SeditRelations.Quantity;
import com.sphere.core.commands.components.sedit.TexCheck.Fix;
import com.sphere.core.commands.components.sedit.TexCheck.Level;
import com.sphere.core.commands.components.sedit.TexCheck.Problem;
import com.sphere.core.commands.components.sedit.TexModel.Edit;
import com.sphere.core.commands.components.sedit.TexModel.Node;
import com.sphere.core.commands.components.sedit.TexModel.Sort;
import com.sphere.core.commands.components.spdf.SpdfDoc;
import com.sphere.core.commands.components.spdf.SpdfReader;
import com.sphere.core.commands.components.spdf.SpdfReader.Mark;
import com.sphere.utils.AppLogger;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Desktop;
import java.awt.Dimension;
import java.awt.Image;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.StringSelection;
import java.awt.event.ActionEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.File;
import java.io.IOException;
import java.net.URI;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BooleanSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.swing.AbstractAction;
import javax.swing.Icon;
import javax.swing.JCheckBoxMenuItem;
import javax.swing.JComponent;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JMenu;
import javax.swing.JMenuBar;
import javax.swing.JMenuItem;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JRadioButtonMenuItem;
import javax.swing.JSplitPane;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.TransferHandler;
import javax.swing.WindowConstants;
import javax.swing.filechooser.FileNameExtensionFilter;

/**
 * The editor of :sedit: texts, LaTeX and Markdown, with the ribbon of a CAD program, the document's tree, and its pages
 * beside the text as one writes. The text is read again after each pause: what is wrong is marked with its remedy, the
 * numbers that follow from others are worked out again, and LaTeX sets the pages without a word being saved.
 */
public final class SeditFrame extends JFrame {
    private static final long serialVersionUID = 1L;

    /** The largest text it takes, in bytes. */
    private static final long LARGEST = 12L << 20;

    private static SeditFrame shared;

    /** Opens the editor, on a file when one is given; its window is one for all. */
    public static SeditFrame show(Path target) {
        if (shared == null || !shared.isDisplayable()) {
            shared = new SeditFrame();
            shared.setVisible(true);
        } else {
            if ((shared.getExtendedState() & ICONIFIED) != 0) {
                shared.setExtendedState(shared.getExtendedState() & ~ICONIFIED);
            }
            shared.setVisible(true);
            shared.toFront();
        }
        if (target != null) {
            shared.open(target);
        }
        return shared;
    }

    /**
     * Opens a text clicked in an explorer. False, and nothing opened, when SphereCoder is the place for it: another
     * kind of file, a .txt that a tool reads (CMakeLists.txt, requirements.txt), or one too large to be written in here.
     */
    public static boolean showText(File file) {
        if (!file.getName().toLowerCase(Locale.ROOT).endsWith(".txt") || !LanguageSpec.forFile(file).isPlain()
            || file.length() > LARGEST) {
            return false;
        }
        show(file.toPath());
        return true;
    }

    /** Opens the editor on a new document of a kind: paper, slides... False when there is none of that name. */
    public static boolean showNew(String kind) {
        final SeditNew.Template t = SeditNew.kind(kind);
        if (t == null) {
            return false;
        }
        show(null).fresh(t);
        return true;
    }

    /** The kinds of documents it can begin. */
    public static String kinds() {
        return SeditNew.kinds();
    }

    /** Asks about the texts that were not saved: false when the person would rather stay. */
    public static boolean prepareToQuit() {
        return shared == null || !shared.isDisplayable() || shared.confirm(shared.docs);
    }

    // ------------------------------------------------------------------
    // What the window holds
    // ------------------------------------------------------------------

    private final transient List<SeditDoc> docs = new ArrayList<>();
    private final transient Map<SeditDoc, SeditAssist> assists = new IdentityHashMap<>();
    /** Texts as a template gave them: nothing is lost with those. */
    private final transient Map<SeditDoc, String> untouched = new IdentityHashMap<>();
    private SeditDoc now;

    private final transient TexModel.Disk disk = new TexModel.Disk();
    private final transient ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        final Thread t = new Thread(r, "sedit-read");
        t.setDaemon(true);
        return t;
    });
    private final transient Map<SeditDoc, Integer> readOf = new IdentityHashMap<>();
    private transient TexModel model;
    private transient MdTex.Made made;
    private transient List<Problem> problems = List.of();
    private transient List<Quantity> relations = List.of();
    private transient List<Edit> regenerated = List.of();
    private transient Runnable lateNotice;
    private String problemSaid = "";
    private final transient Set<String> off = new LinkedHashSet<>();
    private int asked;
    private final transient Map<Path, Path> mains = new HashMap<>();

    private record Reading(int asked, TexModel model, MdTex.Made made, List<Problem> problems, List<Quantity> relations,
                           Map<SeditDoc, Map<Integer, String>> notes, Map<SeditDoc, Integer> versions) {
    }

    private record Shown(TexRun.Result result, SyncTex sync) {
    }

    private final transient TexRun run = new TexRun(this::typeset, w -> SwingUtilities.invokeLater(() -> progress(w)));
    private final transient Map<Path, Shown> shown = new HashMap<>();
    private transient Path inReader;
    private String doing = "";
    private transient TexRun.Engine engine;
    private boolean engineKnown;
    private boolean live = EditorState.flag("sedit.live", true), follow = EditorState.flag("sedit.follow", true), regenerate = EditorState.flag("sedit.regenerate",
        true), alone, pencil = EditorState.flag("sedit.pencil", true);

    private final Timer soon = once(120, e -> read()), rest = once(650, e -> typesetLive()), caret = once(90, e -> where());

    private final SpdfReader reader;
    private final SeditTree tree;
    private final transient List<SeditPages.Page> pages = new ArrayList<>();
    private final SphereCreo.Navigator navigator = new SphereCreo.Navigator();
    private final SphereCreo.Ribbon ribbon;
    private final SeditParts.Tabs<SeditDoc> tabs;
    private final SeditParts.Dock dock;
    private final SeditParts.Cells cells = new SeditParts.Cells();
    private final JLabel status = new JLabel(" ");
    private final CardLayout cards = new CardLayout();
    private final JPanel middle = new JPanel(cards), area = new JPanel(new BorderLayout());
    private final SeditNew.Start start;
    private final JSplitPane below, inner, outer;
    private final JPanel view = new JPanel(new BorderLayout());
    private Dash dash;

    private record Pdf(Path file, SpdfReader reader) {
    }

    /** The PDFs opened beside that of the document, which is null in this list. */
    private final transient List<Pdf> pdfs = new ArrayList<>();
    private transient Pdf pdf;
    private final SeditParts.Tabs<Pdf> pdfTabs;

    private static Timer once(int ms, java.awt.event.ActionListener a) {
        final Timer t = new Timer(ms, a);
        t.setRepeats(false);
        return t;
    }

    SeditFrame() {
        super("Sedit");
        setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
        final String closed = EditorState.text("sedit.check.off", "");
        for (String c : closed.split(",")) {
            if (!c.isBlank()) {
                off.add(c.strip());
            }
        }
        reader = new SpdfReader(new Reader());
        reader.message("The pages appear here", "Open a LaTeX or a Markdown document, or begin one.");
        tree = new SeditTree(new Tree());
        final SeditPages.Host ph = new Pages();
        pages.add(new SeditPages.SymbolsPage(ph));
        pages.add(new SeditPages.ReferencesPage(ph));
        pages.add(new SeditPages.RelationsPage(ph));
        pages.add(new SeditPages.FilesPage(ph));
        pages.add(new SeditPages.NotationPage(ph));
        navigator.page("Document", Icons.tree(16), tree).page("Notation", SeditIcons.formula(16, "x_i"), pages.get(4)).page("Symbols", SeditIcons.text(16,
            "\u03a9", java.awt.Font.PLAIN, null), pages.get(0)).page("References",
            SeditIcons.of(16, "references"), pages.get(1)).page("Quantities and relations", Icons.relations(16), pages.get(2)).page("Files", Icons.file(16, "open"),
            pages.get(3));
        tabs = new SeditParts.Tabs<>(new DocTabs(), true);
        pdfTabs = new SeditParts.Tabs<>(new PdfTabs(), false);
        dock = new SeditParts.Dock(f -> apply(f.edits(), f.label()), this::rowMenu);
        dock.onClose(() -> below(null));
        start = new SeditNew.Start(this::fresh, this::open);
        start.recent(recent());
        middle.add(start, "start");
        area.add(tabs, BorderLayout.NORTH);
        below = new FlatSplitPane(JSplitPane.VERTICAL_SPLIT, new JPanel(), null);
        below.setResizeWeight(1);
        below.setDividerSize(0);
        area.add(below, BorderLayout.CENTER);
        middle.add(area, "texts");
        pdfs.add(null);
        view.add(reader, BorderLayout.CENTER);
        inner = new FlatSplitPane(JSplitPane.HORIZONTAL_SPLIT, middle, view);
        inner.setResizeWeight(0.55);
        outer = new FlatSplitPane(JSplitPane.HORIZONTAL_SPLIT, navigator, inner);
        outer.setResizeWeight(0);
        for (JComponent c : new JComponent[] {middle, area, view, navigator, inner, reader, below}) {
            c.setMinimumSize(new Dimension(60, 40));
        }
        for (JSplitPane s : new JSplitPane[] {inner, outer, below}) {
            s.setContinuousLayout(true);
        }
        inner.setDividerSize(6);
        outer.setDividerSize(6);

        ribbon = ribbon();
        final JPanel foot = new JPanel(new BorderLayout());
        foot.add(new SphereCreo.StatusBar(status, new JLabel()), BorderLayout.CENTER);
        foot.add(cells, BorderLayout.EAST);
        final JPanel content = new JPanel(new BorderLayout()) {
            @Override
            public void updateUI() {
                super.updateUI();
                SwingUtilities.invokeLater(SeditFrame.this::theme);
            }
        };
        content.add(ribbon, BorderLayout.NORTH);
        content.add(outer, BorderLayout.CENTER);
        content.add(foot, BorderLayout.SOUTH);
        setContentPane(content);
        content.setTransferHandler(new Drop());
        keys();
        place();
        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                shut();
            }
        });
        addWindowFocusListener(new WindowAdapter() {
            @Override
            public void windowGainedFocus(WindowEvent e) {
                for (SeditDoc d : new ArrayList<>(docs)) {
                    d.look();
                }
                pages.get(3).renew();
            }
        });
        try {
            com.sphere.utils.IconManager.applyAppIcon(this);
        } catch (RuntimeException | LinkageError e) {
            AppLogger.info("[sedit] no icon: " + e);
        }
        // the fonts of formulas are read once, and LaTeX is looked for, while the window opens
        final CompletableFuture<Void> warm = CompletableFuture.runAsync(() -> TexMath.set("\\int \\alpha x^{2}", 14, true, Map.of()));
        warm.thenRun(() -> SwingUtilities.invokeLater(this::repaint));
        lookForLatex();
        cells();
        choose(null);
    }

    private void place() {
        final Rectangle screen = java.awt.GraphicsEnvironment.isHeadless() ? new Rectangle(0, 0, 1600, 900) : getGraphicsConfiguration().getBounds();
        final String[] k = EditorState.text("sedit.window", "").split(",");
        Rectangle r = null;
        if (k.length == 5) {
            try {
                r = new Rectangle(Integer.parseInt(k[0]), Integer.parseInt(k[1]), Integer.parseInt(k[2]), Integer.parseInt(k[3]));
            } catch (NumberFormatException e) {
                r = null;
            }
        }
        if (r == null || r.width < 500 || r.height < 300 || !r.intersects(screen)) {
            final int w = Math.min(1640, screen.width - 60), h = Math.min(980, screen.height - 80);
            r = new Rectangle(screen.x + (screen.width - w) / 2, screen.y + (screen.height - h) / 2, w, h);
        }
        setBounds(r);
        outer.setDividerLocation(Math.max(160, EditorState.number("sedit.navigator", 300)));
        inner.setDividerLocation((int) ((r.width - 310) * Math.max(20, Math.min(85, EditorState.number("sedit.text", 54))) / 100.0));
        if (k.length == 5 && k[4].equals("1")) {
            setExtendedState(MAXIMIZED_BOTH);
        }
    }

    private void theme() {
        if (reader == null || ribbon == null) {
            return;
        }
        for (SeditDoc d : docs) {
            d.theme();
        }
        for (Pdf p : pdfs) {
            (p == null ? reader : p.reader).applyTheme();
        }
        dock.theme();
        repaint();
    }

    private void shut() {
        if (!confirm(docs)) {
            return;
        }
        final Rectangle b = getBounds();
        final boolean full = (getExtendedState() & MAXIMIZED_BOTH) == MAXIMIZED_BOTH;
        if (!full) {
            EditorState.setText("sedit.window", b.x + "," + b.y + "," + b.width + "," + b.height + ",0");
        } else {
            EditorState.setText("sedit.window", EditorState.text("sedit.window", "60,40,1400,860,0").replaceAll(",[01]$", ",1"));
        }
        if (outer.getLeftComponent() != null) {
            EditorState.setNumber("sedit.navigator", outer.getDividerLocation());
        }
        if (inner.getRightComponent() != null && inner.getWidth() > 0) {
            EditorState.setNumber("sedit.text", 100 * inner.getDividerLocation() / inner.getWidth());
        }
        EditorState.saveNow();
        soon.stop();
        rest.stop();
        caret.stop();
        for (SeditAssist a : assists.values()) {
            a.dispose();
        }
        run.close();
        for (Pdf p : pdfs) {
            (p == null ? reader : p.reader).close();
        }
        worker.shutdownNow();
        dispose();
        if (shared == this) {
            shared = null;
        }
    }

    // ------------------------------------------------------------------
    // Words said
    // ------------------------------------------------------------------

    private void say(String words) {
        final boolean nothing = words == null || words.isBlank();
        status.setText(nothing ? " " : words);
        // an empty tip is drawn all the same: an empty frame under the mouse
        status.setToolTipText(nothing ? null : words);
    }

    private void progress(String w) {
        doing = w;
        if (w.isEmpty()) {
            reader.note(pagesNote, SeditParts.color(Level.ERROR));
        } else if (inReader != null || reader.document() == null) {
            reader.note(w + "\u2026", null);
        }
        cells();
    }

    /** What is to say of the pages shown when nothing is being done: null when they are those of the text. */
    private String pagesNote;

    private void pagesNote(String words) {
        pagesNote = words;
        if (doing.isEmpty() || words != null) {
            reader.note(words, SeditParts.color(Level.ERROR));
        }
    }

    private static String count(int n, String one) {
        return n + " " + one + (n == 1 ? "" : "s");
    }

    private void cells() {
        final List<Cell> c = new ArrayList<>();
        if (now != null) {
            int errors = 0, warnings = 0, advice = 0;
            for (Problem p : problems) {
                errors += p.level() == Level.ERROR ? 1 : 0;
                warnings += p.level() == Level.WARNING ? 1 : 0;
                advice += p.level() == Level.ADVICE ? 1 : 0;
            }
            for (TexLog.Message m : said()) {
                errors += m.level() == Level.ERROR ? 1 : 0;
                warnings += m.level() == Level.WARNING ? 1 : 0;
            }
            if (now.mode == Mode.LATEX || now.mode == Mode.MARKDOWN) {
                c.add(new Cell(errors > 0 ? SeditParts.color(Level.ERROR) : warnings > 0 ? SeditParts.color(Level.WARNING) : Icons.GREEN, errors > 0 ? count(errors, "error")
                    + (warnings > 0 ? ", " + count(warnings, "warning") : "") : warnings > 0 ? count(warnings, "warning") : advice > 0 ? count(advice, "advice").replace(
                    "advices", "pieces of advice") : "No problem", "The problems of the document, each with its remedy (F8 goes to the next)", () -> dockAt(0)));
                final Shown s = model == null ? null : shown.get(model.main);
                final String made = !doing.isEmpty() ? doing + "\u2026" : engineKnown && engine == null ? "No LaTeX" : s == null || s.result.pdf() == null ? "Not typeset"
                    : count(s.result.pages(), "page") + ", " + StatCheck.fixed(s.result.millis() / 1000.0, 1) + " s";
                c.add(new Cell(!doing.isEmpty() ? EditorTheme.link() : s != null && s.result.ok() ? Icons.GREEN : engineKnown && engine == null || s != null ? SeditParts.color(
                    Level.ERROR) : Icons.GRAY, made, engine == null ? "What sets the pages" : engine.name(), () -> dockAt(2)));
            }
            final int a = now.pane.getSelectionStart(), b = now.pane.getSelectionEnd();
            final int words = b > a ? words(now.text().substring(a, b)) : model != null && now.mode != Mode.TEXT ? model.words() : words(now.text());
            c.add(new Cell(null, (b > a ? "Selected: " : "") + String.format(Locale.ROOT, "%,d", words).replace(',', '\u202f') + (words == 1 ? " word" : " words"),
                "What the document holds", this::counted));
            final int line = now.pane.lineAt(now.pane.getCaretPosition());
            c.add(new Cell(null, "Ln " + (line + 1) + ", Col " + (now.pane.getCaretPosition() - now.pane.lineStartOffset(line) + 1), "Go to a line (Ctrl+G)", this::goToLine));
            c.add(new Cell(null, now.mode.title, "How the text is read: by the ending of its name", null));
        }
        cells.set(c);
    }

    private static int words(String t) {
        int n = 0;
        final Matcher m = Pattern.compile("[\\p{L}\\p{N}][\\p{L}\\p{N}'\u2019-]*").matcher(t);
        while (m.find()) {
            n++;
        }
        return n;
    }

    private void counted() {
        if (model == null) {
            return;
        }
        int eq = 0, fig = 0, tab = 0;
        final List<Node> all = new ArrayList<>(List.of(model.root));
        for (int k = 0; k < all.size(); k++) {
            final Node n = all.get(k);
            eq += n.sort == Sort.EQUATION ? 1 : 0;
            fig += n.sort == Sort.FIGURE ? 1 : 0;
            tab += n.sort == Sort.TABLE ? 1 : 0;
            all.addAll(n.kids);
        }
        Node n = made != null ? null : model.nodeAt(now.path(), now.pane.getCaretPosition());
        while (n != null && n.sort != Sort.SECTION) {
            n = n.parent;
        }
        final Set<String> cited = new LinkedHashSet<>();
        model.cites.forEach(r -> cited.add(r.name()));
        say(count(model.words(), "word") + (n == null ? "" : ", " + n.totalWords() + " of them in \u201c" + TexModel.shorten(TexModel.clean(n.title), 40) + "\u201d") + "; " + count(eq,
            "equation") + ", " + count(fig, "figure") + ", " + count(tab, "table") + ", " + count(cited.size(), "reference") + ".");
    }

    private void goToLine() {
        if (now == null) {
            return;
        }
        final String s = JOptionPane.showInputDialog(this, "Line (1 to " + now.pane.lineCountTotal() + ")", "Go to a line", JOptionPane.PLAIN_MESSAGE);
        if (s != null && s.strip().matches("\\d{1,8}")) {
            now.go(now.pane.lineStartOffset(Math.max(0, Math.min(now.pane.lineCountTotal() - 1, Integer.parseInt(s.strip()) - 1))));
        }
    }

    // ------------------------------------------------------------------
    // Documents
    // ------------------------------------------------------------------

    private List<Path> recent() {
        final List<Path> out = new ArrayList<>();
        for (String s : EditorState.text("sedit.recent", "").split("\\|")) {
            try {
                if (!s.isBlank() && Files.isRegularFile(Path.of(s))) {
                    out.add(Path.of(s));
                }
            } catch (RuntimeException e) {
                // a name of another system
            }
        }
        return out;
    }

    private void remember(Path p) {
        final List<Path> r = recent();
        r.remove(p);
        r.add(0, p);
        EditorState.setText("sedit.recent", String.join("|", r.stream().limit(20).map(Path::toString).toList()));
        start.recent(r);
    }

    private SeditDoc docOf(Path p) {
        for (SeditDoc d : docs) {
            if (d.path().equals(p)) {
                return d;
            }
        }
        return null;
    }

    /** Opens a file: a text in a tab, a PDF beside the text, anything else in the program made for it. */
    void open(Path given) {
        final Path p = given.toAbsolutePath().normalize();
        final String n = p.getFileName() == null ? "" : p.getFileName().toString().toLowerCase(Locale.ROOT);
        if (Files.isDirectory(p)) {
            final Path main = mainIn(p);
            if (main == null) {
                say("There is no LaTeX document in " + p + ".");
                return;
            }
            open(main);
        } else if (!Files.exists(p) && docOf(p) == null && !n.endsWith(".pdf")) {
            final Path dir = p.getParent(), up = dir == null ? null : dir.getParent();
            final SeditNew.Template t = SeditNew.named(n);
            // beside a document, a file of no kind is a part of it: it begins empty
            begin(t == null && n.endsWith(".tex") && (dir == null || mainIn(dir) == null) && (up == null || mainIn(up) == null) ? SeditNew.ALL.get(0) : t, p.getFileName()
                .toString(), p);
            say(p.getFileName() + " is new: it is written when you save it.");
        } else if (n.endsWith(".pdf")) {
            openPdf(p);
        } else if (n.matches(".*\\.(?:png|jpe?g|gif|bmp|eps|ps|zip|docx?|xlsx?|root)")) {
            outside(p);
        } else {
            final SeditDoc d = load(p);
            if (d != null) {
                choose(d);
                remember(p);
            }
        }
    }

    private Path mainIn(Path folder) {
        Path best = null;
        try (var s = Files.newDirectoryStream(folder, "*.tex")) {
            for (Path q : s) {
                final String t = disk.apply(q);
                if (t != null && t.contains("\\documentclass") && (best == null || q.getFileName().toString().matches("(?i)(?:main|paper|thesis|note|article).*"))) {
                    best = q;
                }
            }
        } catch (IOException e) {
            return null;
        }
        return best;
    }

    /** The document of a file, its text read when it is not open yet; null when it cannot be. */
    private SeditDoc load(Path p) {
        final SeditDoc there = docOf(p);
        if (there != null) {
            return there;
        }
        try {
            if (Files.isRegularFile(p) && Files.size(p) > LARGEST) {
                say(p.getFileName() + " is too large to be written in: " + (Files.size(p) >> 20) + " MB.");
                return null;
            }
            final SeditDoc d = new SeditDoc(new Text(), p.getFileName().toString());
            if (Files.isRegularFile(p)) {
                d.load(p);
            } else {
                // a name given for a document to be
                d.file = p;
                d.name = p.getFileName().toString();
                d.mode(Mode.of(d.name));
            }
            add(d);
            return d;
        } catch (IOException e) {
            say(p.getFileName() + " could not be read: " + e.getMessage());
            return null;
        }
    }

    private void add(SeditDoc d) {
        docs.add(d);
        final SeditAssist a = new SeditAssist(d, new Assist());
        assists.put(d, a);
        d.pane.addMouseListener(new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) {
                if (e.isPopupTrigger()) {
                    textMenu(d, e);
                }
            }

            @Override
            public void mouseReleased(MouseEvent e) {
                if (e.isPopupTrigger()) {
                    textMenu(d, e);
                }
            }
        });
        if (alone) {
            d.alone(true);
        }
    }

    /** Begins a document from a template. */
    void fresh(SeditNew.Template t) {
        String name = t.file();
        final int dot = name.lastIndexOf('.');
        for (int k = 2; named(name); k++) {
            name = t.file().substring(0, dot) + "-" + k + t.file().substring(dot);
        }
        final SeditDoc d = begin(t, name, null);
        say(t.text().contains("#") && d.mode == Mode.LATEX ? t.name() + ": Tab goes from one place to fill to the next." : "");
    }

    /** A document with the text of a template, or none, under a name; its file is written when it is saved. */
    private SeditDoc begin(SeditNew.Template t, String name, Path file) {
        final SeditDoc d = new SeditDoc(new Text(), name);
        d.file = file;
        d.mode(Mode.of(name));
        add(d);
        choose(d);
        if (t != null && !t.text().isEmpty()) {
            d.insert(t.text().replaceAll("\\n$", ""), false, 0, 0, "");
            d.undo.discardAllEdits();
            d.unsaved();
        }
        untouched.put(d, d.text());
        read();
        return d;
    }

    private boolean named(String name) {
        return docs.stream().anyMatch(d -> d.name.equals(name));
    }

    /** Shows a document; null when there is none. */
    private void choose(SeditDoc d) {
        if (dash != null && dash.d != d) {
            dash.accept();
        }
        if (now != null && now != d && assists.get(now) != null) {
            assists.get(now).close();
        }
        now = d;
        if (d == null) {
            cards.show(middle, "start");
            model = null;
            made = null;
            problems = List.of();
            relations = List.of();
            tree.renew();
            pages.forEach(SeditPages.Page::renew);
            rows();
            if (inReader != null) {
                inReader = null;
                reader.show(null, false);
                reader.note(null, null);
            }
        } else {
            final int at = below.getDividerLocation();
            below.setTopComponent(d);
            below.setDividerLocation(at);
            cards.show(middle, "texts");
            d.pane.requestFocusInWindow();
            read();
        }
        title();
        cells();
        tabs.repaint();
    }

    private void title() {
        setTitle((now == null ? "" : now.name + (now.dirty() ? " *" : "") + "  -  ") + "Sedit");
        ribbon.repaint();
    }

    private void close(SeditDoc d) {
        if (d == null || !confirm(List.of(d))) {
            return;
        }
        if (dash != null && dash.d == d) {
            dash.accept();
        }
        final int k = docs.indexOf(d);
        docs.remove(d);
        untouched.remove(d);
        readOf.remove(d);
        final SeditAssist a = assists.remove(d);
        if (a != null) {
            a.dispose();
        }
        if (now == d) {
            now = null;
            choose(docs.isEmpty() ? null : docs.get(Math.min(k, docs.size() - 1)));
        }
        tabs.repaint();
    }

    /** Asks what to do of the texts that would be lost: true when one may go on. */
    private boolean confirm(Collection<SeditDoc> which) {
        if (dash != null && which.contains(dash.d)) {
            dash.accept();
        }
        final List<SeditDoc> left = new ArrayList<>();
        for (SeditDoc d : which) {
            if (d.dirty() && !d.text().equals(untouched.get(d))) {
                left.add(d);
            }
        }
        if (left.isEmpty()) {
            return true;
        }
        final StringBuilder b = new StringBuilder(left.size() == 1 ? left.get(0).name + " was changed since it was saved." : "These documents were changed since they were saved:");
        if (left.size() > 1) {
            left.forEach(d -> b.append("\n    ").append(d.name));
        }
        toFront();
        final String[] o = {left.size() == 1 ? "Save" : "Save all", "Do not save", "Cancel"};
        final int c = JOptionPane.showOptionDialog(this, b.toString(), "Sedit", JOptionPane.DEFAULT_OPTION, JOptionPane.QUESTION_MESSAGE, null, o, o[0]);
        if (c == 0) {
            for (SeditDoc d : left) {
                if (!save(d)) {
                    return false;
                }
            }
        }
        return c == 0 || c == 1;
    }

    private boolean save(SeditDoc d) {
        if (d == null) {
            return false;
        }
        return d.file == null ? saveAs(d) : write(d, d.file);
    }

    private static final Pattern INPUTENC = Pattern.compile("\\\\usepackage\\[(latin\\w*|ansinew|cp125\\d|applemac|ascii)\\]\\{inputenc\\}");

    boolean write(SeditDoc d, Path p) {
        if (dash != null && dash.d == d) {
            dash.accept();
        }
        try {
            if (p.getParent() != null) {
                Files.createDirectories(p.getParent());
            }
            try {
                d.save(p);
            } catch (EditorFileIO.UnencodableException e) {
                d.toUtf8();
                d.save(p);
                final Matcher m = INPUTENC.matcher(d.text());
                if (d.mode == Mode.LATEX && m.find()) {
                    d.notice("Saved in UTF-8, for a character its encoding lacks: LaTeX is still told " + m.group(1) + ".", SeditParts.color(Level.WARNING),
                        "Tell it utf8", () -> {
                            final Matcher k = INPUTENC.matcher(d.text());
                            if (k.find()) {
                                d.replace(k.start(1), k.end(1), "utf8");
                                write(d, d.file);
                            }
                        });
                } else {
                    d.notice("Saved in UTF-8: some of its characters are not in the encoding the file had.", null);
                }
            }
            untouched.remove(d);
            mains.clear();
            remember(d.file);
            say(d.name + " is saved.");
            title();
            tabs.repaint();
            soon.restart();
            // what was written is saved: the pages keep no mark of it
            pencil();
            return true;
        } catch (IOException e) {
            JOptionPane.showMessageDialog(this, d.name + " could not be saved:\n" + e.getMessage(), "Sedit", JOptionPane.ERROR_MESSAGE);
            return false;
        }
    }

    private boolean saveAs(SeditDoc d) {
        final JFileChooser c = new JFileChooser(folder(d).toFile());
        c.setDialogTitle("Save " + d.name);
        c.setSelectedFile(new File(c.getCurrentDirectory(), d.name));
        if (c.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) {
            return false;
        }
        File f = c.getSelectedFile();
        if (!f.getName().contains(".")) {
            f = new File(f.getPath() + (d.mode == Mode.MARKDOWN ? ".md" : d.mode == Mode.BIB ? ".bib" : d.mode == Mode.TEXT ? ".txt" : ".tex"));
        }
        if (f.exists() && !f.toPath().equals(d.file) && JOptionPane.showConfirmDialog(this, f.getName() + " exists already. Replace it?", "Sedit", JOptionPane.YES_NO_OPTION,
            JOptionPane.WARNING_MESSAGE) != JOptionPane.YES_OPTION) {
            return false;
        }
        return write(d, f.toPath().toAbsolutePath().normalize());
    }

    /** Where files are looked for: beside the document, else where the last one was. */
    private Path folder(SeditDoc d) {
        if (d != null && d.file != null && d.file.getParent() != null) {
            return d.file.getParent();
        }
        final List<Path> r = recent();
        return !r.isEmpty() && r.get(0).getParent() != null ? r.get(0).getParent() : Path.of(System.getProperty("user.home"));
    }

    private void openDialog() {
        final JFileChooser c = new JFileChooser(folder(now).toFile());
        c.setMultiSelectionEnabled(true);
        c.addChoosableFileFilter(new FileNameExtensionFilter("LaTeX, Markdown, text, references, PDF", "tex", "ltx", "sty", "cls", "md", "markdown", "txt", "bib", "pdf", "tikz"));
        c.setFileFilter(c.getChoosableFileFilters()[c.getChoosableFileFilters().length - 1]);
        if (c.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
            for (File f : c.getSelectedFiles()) {
                open(f.toPath());
            }
        }
    }

    private void outside(Path p) {
        try {
            Desktop.getDesktop().open(p.toFile());
        } catch (IOException | RuntimeException e) {
            say(p.getFileName() + " could not be opened: " + e.getMessage());
        }
    }

    private void browse(String address) {
        try {
            Desktop.getDesktop().browse(URI.create(address));
        } catch (IOException | RuntimeException e) {
            say("The browser could not be opened: " + e.getMessage());
        }
    }

    // ------------------------------------------------------------------
    // Reading
    // ------------------------------------------------------------------

    /** The main file of the document the text belongs to. */
    private Path main(SeditDoc d) {
        if (d.mode == Mode.MARKDOWN) {
            // what is made of it stands under a name of its own, beside it
            return d.path().resolveSibling(d.path().getFileName().toString().replaceAll("\\.[A-Za-z]+$", "") + "-md.tex");
        }
        return mains.computeIfAbsent(d.path(), p -> TexModel.mainOf(p, live()));
    }

    /** The texts as they are in the tabs, the others from the disk. */
    private java.util.function.Function<Path, String> live() {
        final Map<Path, String> t = new HashMap<>();
        for (SeditDoc d : docs) {
            t.put(d.path(), d.text());
        }
        return p -> {
            final String s = t.get(p);
            return s != null ? s : disk.apply(p);
        };
    }

    /** What is needed for a reading, taken on the event thread; the rest is done anywhere. */
    private java.util.function.Supplier<Reading> reading() {
        final int n = ++asked;
        final Map<SeditDoc, Integer> versions = new IdentityHashMap<>();
        final Map<SeditDoc, Path> paths = new LinkedHashMap<>();
        for (SeditDoc d : docs) {
            versions.put(d, d.version());
            paths.put(d, d.path());
        }
        final SeditDoc d = now;
        // a file of references or a text beside the document shows nothing of its own: the document stays
        final boolean other = d != null && (d.mode == Mode.BIB || d.mode == Mode.TEXT);
        final Path main = d == null || other && model == null ? null : other ? model.main : main(d);
        final boolean md = made != null && other || d != null && d.mode == Mode.MARKDOWN;
        if (main == null || md && other) {
            final TexModel m = model;
            final MdTex.Made k = made;
            return () -> new Reading(n, m, k, List.of(), List.of(), Map.of(), versions);
        }
        final java.util.function.Function<Path, String> texts = live();
        final String text = md ? d.text() : "";
        final Path folder = d.path().getParent();
        final String name = d.name;
        final Set<String> without = new LinkedHashSet<>(off);
        return () -> {
            final MdTex.Made k = md ? MdTex.make(text, folder) : null;
            final TexModel m = TexModel.read(main, k == null ? texts : p -> p.equals(main) ? k.tex() : texts.apply(p));
            if (k != null) {
                m.root.title = k.title().isEmpty() ? name : k.title();
                m.root.kids.removeIf(x -> x.sort == Sort.PREAMBLE);
                unnumbered(m.root);
            }
            final List<Problem> bad = md ? List.of() : TexCheck.check(m, without);
            final List<Quantity> q = md ? List.of() : SeditRelations.read(m);
            final Map<SeditDoc, Map<Integer, String>> notes = new IdentityHashMap<>();
            if (!md) {
                paths.forEach((x, p) -> {
                    if (m.sources.containsKey(p)) {
                        final Map<Integer, String> lines = new HashMap<>();
                        for (StatCheck.Insight i : StatCheck.insights(m, p)) {
                            lines.merge(i.line() + 1, i.text(), (a, b) -> a + "   " + b);
                        }
                        if (!without.contains("algebra")) {
                            // the calculations whose steps all hold
                            for (StatCheck.Insight i : TexAlgebra.insights(m, p)) {
                                lines.merge(i.line() + 1, i.text(), (a, b) -> a + "   " + b);
                            }
                        }
                        notes.put(x, lines);
                    }
                });
            }
            return new Reading(n, m, k, bad, q, notes, versions);
        };
    }

    /** The headings of a Markdown text bear no number. */
    private static void unnumbered(Node n) {
        n.number = "";
        n.kids.forEach(SeditFrame::unnumbered);
    }

    /** Reads the document again, off the event thread. */
    private void read() {
        if (now == null || worker.isShutdown()) {
            return;
        }
        final java.util.function.Supplier<Reading> r = reading();
        worker.execute(() -> {
            try {
                final Reading made2 = r.get();
                SwingUtilities.invokeLater(() -> take(made2));
            } catch (RuntimeException | StackOverflowError e) {
                AppLogger.warn("[sedit] reading: " + e);
            }
        });
    }

    /** Reads it at once: for what must know where things are now. */
    private void readNow() {
        soon.stop();
        if (now != null) {
            take(reading().get());
        }
    }

    private boolean stale() {
        for (SeditDoc d : docs) {
            if (readOf.getOrDefault(d, -1) != d.version()) {
                return true;
            }
        }
        return false;
    }

    private void take(Reading r) {
        if (r.asked != asked || now == null) {
            return;
        }
        final boolean other = r.model == null || model == null || !r.model.main.equals(model.main);
        model = r.model;
        made = r.made;
        readOf.clear();
        readOf.putAll(r.versions);
        if (!(now.mode == Mode.TEXT || now.mode == Mode.BIB) || r.made == null && r.model != null) {
            problems = r.problems;
            relations = r.relations;
        }
        for (SeditDoc d : docs) {
            final Map<Integer, String> n = r.notes.get(d);
            d.pane.setInlays(n == null ? Map.of() : n);
        }
        marks();
        tree.renew();
        pages.forEach(SeditPages.Page::renew);
        final SeditAssist a = assists.get(now);
        if (a != null) {
            a.moved();
        }
        where();
        if (other) {
            pages();
        }
        regenerateLate();
    }

    /** Works out again the numbers that follow from what was typed; not what Ctrl+Z brought back, nor what is being typed. */
    private void regenerateLate() {
        if (!regenerate || now.wentBack() || dash != null) {
            return;
        }
        final List<Quantity> late = new ArrayList<>();
        for (Quantity q : relations) {
            if (q.late() && q.trouble.isEmpty() && !(now.path().equals(q.file) && now.pane.getCaretPosition() >= q.defFrom && now.pane.getCaretPosition() <= q.noteTo)) {
                late.add(q);
            }
        }
        final List<Edit> e = SeditRelations.regenerate(late);
        if (e.isEmpty() && lateNotice != null) {
            lateNotice.run();
            lateNotice = null;
        }
        if (e.isEmpty() || e.equals(regenerated)) {
            return;
        }
        regenerated = e;
        final StringBuilder b = new StringBuilder();
        for (Quantity q : late) {
            b.append(b.isEmpty() ? "" : ", ").append(q.name);
        }
        if (docs.stream().noneMatch(SeditDoc::dirty)) {
            // nothing was written yet: a document only read is not changed without a word
            lateNotice = now.notice((late.size() == 1 ? "\\" + b + " is" : count(late.size(), "number") + " (" + b + ") are") + " no longer what " + (late.size() == 1 ? "its relation gives." : "their relations give."),
                SeditParts.color(Level.WARNING), "Regenerate", this::regenerateAll);
            return;
        }
        apply(e, "Worked out again: " + b + ".");
    }

    /** What LaTeX said of the document, its lines those of the text written. */
    private List<TexLog.Message> said() {
        final Shown s = model == null ? null : shown.get(model.main);
        if (s == null) {
            return List.of();
        }
        final List<TexLog.Message> out = new ArrayList<>();
        for (TexLog.Message m : s.result.messages()) {
            if (m.level() == Level.ADVICE) {
                continue;
            }
            final int line = line(s.result.request(), m.line());
            out.add(line == m.line() ? m : new TexLog.Message(m.level(), m.file(), line, m.code(), m.raw(), m.plain(), m.word()));
        }
        return out;
    }

    /** The line of the text written a line of LaTeX comes from, both from 1. */
    private static int line(TexRun.Request r, int line) {
        return r.lines() == null || line < 1 ? line : r.lines()[Math.min(line, r.lines().length) - 1] + 1;
    }

    private void marks() {
        final List<TexLog.Message> said = said();
        for (SeditDoc d : docs) {
            final Path p = d.path();
            d.problems(problems.stream().filter(x -> x.file().equals(p)).toList(), said.stream().filter(x -> p.equals(x.file())).toList());
        }
        rows();
        cells();
    }

    private void rows() {
        final List<Row> bad = new ArrayList<>(), todo = new ArrayList<>();
        if (model != null) {
            final Set<String> lines = new LinkedHashSet<>();
            for (Problem p : problems) {
                final TexModel.Source s = model.source(p.file());
                final int line = s == null ? 0 : s.line(p.from()) + 1;
                if (p.level() == Level.ERROR) {
                    lines.add(p.file() + ":" + line);
                }
                bad.add(new Row(p.level(), p.message(), p.file().getFileName() + ":" + line, () -> go(p.file(), p.from(), p.to()), p.fixes(), p.code()));
            }
            for (TexLog.Message m : said()) {
                if (m.level() == Level.ERROR && lines.contains(m.file() + ":" + m.line())) {
                    continue;
                }
                bad.add(new Row(m.level(), m.plain(), m.file() == null ? "LaTeX" : m.file().getFileName() + (m.line() > 0 ? ":" + m.line() : ""), () -> {
                    if (m.file() != null) {
                        open(m.file());
                        final SeditDoc d = docOf(m.file());
                        if (d != null && m.line() > 0) {
                            d.go(d.pane.lineStartOffset(Math.min(d.pane.lineCountTotal(), m.line()) - 1));
                        }
                    } else {
                        dockAt(2);
                    }
                }, List.of(), ""));
            }
            bad.sort(java.util.Comparator.comparing(Row::level));
            if (made == null) {
                for (TexModel.Todo t : model.todos) {
                    final TexModel.Source s = model.source(t.file());
                    todo.add(new Row(null, t.text(), t.file().getFileName() + ":" + (s == null ? 0 : s.line(t.from()) + 1), () -> go(t.file(), t.from(), t.from()), List.of(), ""));
                }
            }
        }
        dock.rows(bad, todo);
        final Shown s = model == null ? null : shown.get(model.main);
        dock.log(s == null ? "" : s.result.log());
    }

    private void dockAt(int page) {
        if (dash != null) {
            dash.accept();
        }
        if (below.getBottomComponent() == dock && dock.page() == page) {
            below(null);
        } else {
            dock.page(page);
            below(dock);
        }
    }

    private void below(JComponent c) {
        final int h = below.getHeight();
        if (below.getBottomComponent() == dock && h > 0) {
            EditorState.setNumber("sedit.dock", Math.max(70, h - below.getDividerLocation()));
        }
        below.setBottomComponent(c);
        below.setDividerSize(c == null ? 0 : 6);
        if (c != null) {
            final int tall = c == dock ? EditorState.number("sedit.dock", 180) : c.getPreferredSize().height;
            below.setDividerLocation(Math.max(60, (h > 0 ? h : 600) - tall));
        }
        below.revalidate();
        below.repaint();
    }

    // ------------------------------------------------------------------
    // Edits
    // ------------------------------------------------------------------

    /** Makes edits in the texts they belong to: those that are not open are opened, so that all can be undone. */
    private void apply(List<Edit> edits, String what) {
        if (made != null && edits.stream().anyMatch(e -> e.file().equals(model.main))) {
            say("The tree shows a Markdown text as it is printed: it is changed in the text itself.");
            return;
        }
        if (stale()) {
            readNow();
            say("The text was being read: try again.");
            return;
        }
        for (Map.Entry<Path, List<Edit>> f : TexCheck.ordered(edits).entrySet()) {
            final SeditDoc d = load(f.getKey());
            if (d != null) {
                d.apply(f.getValue());
            }
        }
        tabs.repaint();
        say(what);
    }

    /** Loads the packages a text needs: names apart by spaces are all needed, by commas any one of them does. */
    private void need(SeditDoc d, String names) {
        if (d.mode != Mode.LATEX || names == null || names.isBlank()) {
            return;
        }
        if (stale()) {
            readNow();
        }
        if (model == null || model.docClass.isEmpty()) {
            return;
        }
        final List<Edit> e = new ArrayList<>();
        final List<String> added = new ArrayList<>();
        for (String one : names.strip().split("\\s+")) {
            if (TexCheck.none(model.loaded(), one)) {
                final Edit x = TexCheck.addPackage(model, one.split(",")[0]);
                if (x != null) {
                    e.add(x);
                    added.add(one.split(",")[0]);
                }
            }
        }
        if (!e.isEmpty()) {
            apply(e, String.join(", ", added) + (added.size() == 1 ? " was" : " were") + " added to the preamble.");
        }
    }

    private void go(Path file, int from, int to) {
        remember(now);
        if (made != null && file.equals(model.main)) {
            final TexModel.Source s = model.source(file);
            final int line = made.lines()[Math.min(made.lines().length - 1, s.line(from))];
            now.go(now.pane.lineStartOffset(Math.min(now.pane.lineCountTotal() - 1, line)));
            return;
        }
        open(file);
        final SeditDoc d = docOf(file);
        if (d != null) {
            if (to > from) {
                d.select(from, to);
            } else {
                d.go(from);
            }
        }
    }

    private record Was(SeditDoc doc, int at) {
    }

    private final transient List<Was> before = new ArrayList<>(), after = new ArrayList<>();

    private void remember(SeditDoc d) {
        if (d != null) {
            before.add(new Was(d, d.pane.getCaretPosition()));
            after.clear();
            if (before.size() > 60) {
                before.remove(0);
            }
        }
    }

    /** Back where one was reading before following a link, and forth. */
    private void travel(List<Was> from, List<Was> to) {
        while (!from.isEmpty()) {
            final Was w = from.remove(from.size() - 1);
            if (docs.contains(w.doc)) {
                if (now != null) {
                    to.add(new Was(now, now.pane.getCaretPosition()));
                }
                if (now != w.doc) {
                    choose(w.doc);
                }
                w.doc.go(w.at);
                return;
            }
        }
    }

    // ------------------------------------------------------------------
    // Pages
    // ------------------------------------------------------------------

    private void lookForLatex() {
        TexRun.engine().whenComplete((e, x) -> SwingUtilities.invokeLater(() -> {
            engine = e;
            engineKnown = true;
            if (e == null) {
                reader.message("No LaTeX on this machine yet", "Install MiKTeX or TeX Live, or in a Linux of WSL: sudo apt install texlive-latex-extra texlive-science. "
                    + "Then: Typeset, Engine, Look for LaTeX again.");
            }
            cells();
            if (e != null) {
                run.wake();
                if (now != null && inReader == null) {
                    pages();
                }
            }
        }));
    }

    private static final Set<String> LUA = Set.of("fontspec", "unicode-math", "luacode", "polyglossia", "luamplib");

    private String program() {
        final String c = EditorState.text("sedit.program", "auto");
        if (!c.equals("auto")) {
            return c;
        }
        if (model != null && !model.program.isEmpty()) {
            return model.program;
        }
        return model != null && model.packages.keySet().stream().anyMatch(LUA::contains) ? "lualatex" : "pdflatex";
    }

    /** Shows the pages of the document: those made before, those beside its file, then those it has now. */
    private void pages() {
        if (model == null || now == null || now.mode == Mode.TEXT && made == null && model.docClass.isEmpty()) {
            return;
        }
        final Shown s = shown.get(model.main);
        if (s != null && s.result.pdf() != null) {
            show(s.result.pdf(), model.main, false);
        } else if (!model.main.equals(inReader)) {
            final Path beside = beside(), before = TexRun.before(model.main);
            if (beside != null && Files.isRegularFile(beside) && (before == null || time(beside) > time(before))) {
                show(beside, model.main, false);
            } else if (before != null) {
                show(before, model.main, false);
            } else {
                inReader = null;
                reader.show(null, false);
                if (engine != null || !engineKnown) {
                    reader.message(model.isLatex() ? "Not typeset yet" : "A part of no document", model.isLatex() ? "The pages come in a moment; Ctrl+Enter asks for them."
                        : "This file is included nowhere that could be found: LaTeX needs a \\documentclass.");
                }
            }
        }
        if (live) {
            typeset(true, null);
        }
    }

    private static long time(Path p) {
        return p.toFile().lastModified();
    }

    /** The PDF that goes with the document, beside its file; null for one that has no file. */
    private Path beside() {
        final SeditDoc d = made != null ? now : model == null ? null : docOf(model.main);
        final Path of = d != null ? d.file : model == null || !Files.isRegularFile(model.main) ? null : model.main;
        return of == null ? null : of.resolveSibling(of.getFileName().toString().replaceAll("\\.[A-Za-z]+$", "") + ".pdf");
    }

    private void show(Path file, Path main, boolean newer) {
        worker.execute(() -> {
            try {
                final SpdfDoc doc = SpdfDoc.open(file, null);
                SwingUtilities.invokeLater(() -> {
                    if (model != null && model.main.equals(main)) {
                        reader.show(doc, newer && main.equals(inReader));
                        inReader = main;
                    }
                });
            } catch (IOException | RuntimeException e) {
                AppLogger.info("[sedit] " + file.getFileName() + ": " + e.getMessage());
            }
        });
    }

    private static final Set<String> OPEN = Set.of("brace", "env", "dollar", "math", "left");

    private void typesetLive() {
        if (dash != null && model != null && made == null) {
            for (String one : dash.packages().strip().split("\\s+")) {
                if (!one.isEmpty() && TexCheck.none(model.loaded(), one)) {
                    // what the tool needs is loaded when it is accepted: until then LaTeX would only complain
                    return;
                }
            }
        }
        if (live && now != null && (now.mode == Mode.LATEX || now.mode == Mode.MARKDOWN || now.mode == Mode.BIB)) {
            typeset(true, null);
        }
    }

    /** Sets the pages: quick while one writes, else in full and kept beside the document. */
    private void typeset(boolean quick, Node only) {
        if (now == null || engineKnown && engine == null) {
            if (!quick) {
                say(now == null ? "Open a document first." : "There is no LaTeX on this machine: the PDF pane says how to have one.");
            }
            return;
        }
        if (dash != null && !quick) {
            dash.accept();
        }
        if (stale()) {
            readNow();
        }
        if (model == null || model.docClass.isEmpty()) {
            if (!quick) {
                say(now.mode == Mode.TEXT ? "A plain text has no pages: save it as .tex or .md." : "This text has no \\documentclass: LaTeX cannot begin with it.");
            }
            return;
        }
        if (quick) {
            // a formula half typed would only stop LaTeX: the pages wait for its end
            for (Problem p : problems) {
                if (p.level() == Level.ERROR && OPEN.contains(p.code())) {
                    reader.note("The pages wait: " + p.message(), SeditParts.color(Level.WARNING));
                    return;
                }
            }
        }
        final TexRun.Request b = TexRun.request(model, program(), quick, EditorState.flag("sedit.shell", false), only);
        TexRun.Request r = b;
        if (made != null) {
            final Set<Path> files = new LinkedHashSet<>(b.files());
            files.addAll(made.pictures());
            r = new TexRun.Request(b.main(), b.texts(), files, made.documentAt(), b.program(), quick, false, made.lines(), now.path(), b.model(), null);
        }
        run.ask(r);
    }

    /** A run ended: told off the event thread. */
    private void typeset(TexRun.Result r) {
        SpdfDoc doc = null;
        SyncTex sync = null;
        try {
            if (r.pdf() != null) {
                doc = SpdfDoc.open(r.pdf(), null);
            }
            if (r.synctex() != null) {
                sync = SyncTex.read(r.synctex(), n -> run.file(n, r.request()));
            }
        } catch (IOException | RuntimeException e) {
            AppLogger.info("[sedit] pages: " + e);
        }
        final SpdfDoc d = doc;
        final SyncTex s = sync;
        SwingUtilities.invokeLater(() -> typeset(r, d, s));
    }

    private void typeset(TexRun.Result r, SpdfDoc doc, SyncTex sync) {
        final Path main = r.request().main();
        final Shown old = shown.get(main);
        final boolean whole = !r.request().live() && r.request().only() == null;
        if (r.trouble() == null || old == null) {
            // a run that gave no page leaves the older pages, with what LaTeX said of the newer text
            shown.put(main, new Shown(r.pdf() != null || old == null || old.result.pdf() == null ? r : new TexRun.Result(r.request(), old.result.pdf(), old.result.synctex(), old.result
                .pages(), r.messages(), r.log(), old.result.numbers(), r.millis(), r.passes(), r.last(), r.trouble()), sync != null ? sync : old == null ? null : old.sync));
        }
        if (model == null || !model.main.equals(main)) {
            return;
        }
        marks();
        final TexLog.Message first = r.messages().stream().filter(m -> m.level() == Level.ERROR).findFirst().orElse(null);
        if (doc != null) {
            reader.show(doc, main.equals(inReader));
            inReader = main;
            SwingUtilities.invokeLater(() -> placed(r.request().live() && follow));
        }
        pencil();
        if (r.trouble() != null) {
            pagesNote(r.trouble());
            if (!r.request().live()) {
                say(r.trouble());
            }
        } else {
            pagesNote(first != null ? first.plain() : doc == null ? "LaTeX made no page." : null);
        }
        if (whole && r.last() && r.pdf() != null) {
            final Path to = beside();
            final String no = to == null ? null : TexRun.keep(r.pdf(), to);
            say(to == null ? "Typeset in " + StatCheck.fixed(r.millis() / 1000.0, 1) + " s. Save the document to have its PDF beside it." : no != null ? no : to.getFileName()
                + " is written: " + count(r.pages(), "page") + ", in " + StatCheck.fixed(r.millis() / 1000.0, 1) + " s.");
        } else if (whole && r.last() && first != null) {
            say(first.plain());
            dock.page(0);
            below(dock);
        }
        cells();
    }

    /** Where a place of the text is printed. */
    private List<Mark> marks(SeditDoc d, int offset) {
        final Shown s = model == null ? null : shown.get(model.main);
        if (s == null || s.sync == null || d == null) {
            return List.of();
        }
        final int line = d.pane.lineAt(offset);
        final List<Mark> out = new ArrayList<>();
        final int[] lines = s.result.request().lines();
        if (lines != null) {
            for (int k = 0; k < lines.length; k++) {
                if (lines[k] == line) {
                    for (SyncTex.Spot p : s.sync.find(now.path(), k + 1)) {
                        out.add(new Mark(p.page(), p.box()));
                    }
                }
            }
            return out;
        }
        for (SyncTex.Spot p : s.sync.find(d.path(), line + 1)) {
            out.add(new Mark(p.page(), p.box()));
        }
        return out;
    }

    /**
     * Marks in the pages what was written since the texts were last saved, as a reviewer's pencil marks a proof: the
     * lines the margin of each text shows in blue, found in the pages by SyncTeX.
     */
    private void pencil() {
        final Shown s = model == null ? null : shown.get(model.main);
        if (!pencil || s == null || s.sync == null) {
            reader.edited(List.of());
            return;
        }
        final List<Mark> out = new ArrayList<>();
        final int[] lines = s.result.request().lines();
        for (SeditDoc d : docs) {
            final java.util.BitSet t = d.edited();
            if (t.isEmpty() || lines != null && d != now) {
                continue;
            }
            if (lines != null) {
                // a Markdown text: the lines of the LaTeX made of it lead back to its own
                for (int k = 0; k < lines.length && out.size() < 3000; k++) {
                    if (lines[k] >= 0 && t.get(lines[k])) {
                        for (SyncTex.Spot p : s.sync.find(now.path(), k + 1)) {
                            out.add(new Mark(p.page(), p.box()));
                        }
                    }
                }
                continue;
            }
            int n = 0;
            for (int l = t.nextSetBit(0); l >= 0 && n++ < 500; l = t.nextSetBit(l + 1)) {
                final String line = d.pane.lineText(l).strip();
                if (line.isEmpty() || line.startsWith("%")) {
                    // nothing of it is printed: SyncTeX would give the lines near it
                    continue;
                }
                for (SyncTex.Spot p : s.sync.find(d.path(), l + 1)) {
                    out.add(new Mark(p.page(), p.box()));
                }
            }
        }
        reader.edited(out);
    }

    private void placed(boolean bring) {
        final List<Mark> m = now == null ? List.of() : marks(now, now.pane.getCaretPosition());
        if (bring && !m.isEmpty()) {
            reader.follow(m.get(0));
        } else {
            reader.place(m.isEmpty() ? null : m.get(0));
        }
    }

    private void toPdf(SeditDoc d, int offset) {
        final List<Mark> m = marks(d, offset);
        if (m.isEmpty()) {
            say(model != null && shown.get(model.main) != null ? "Nothing of this line is printed." : "The document is not typeset yet: Ctrl+Enter.");
        } else {
            showPdf(null);
            reader.point(m);
        }
    }

    /** From a word of the pages to the same word of the text. */
    private void fromPdf(int page, double x, double y, String word, String wordsBefore, String wordsAfter) {
        final Shown s = model == null ? null : shown.get(model.main);
        final SyncTex.Line l = s == null || s.sync == null ? null : s.sync.at(page, x, y);
        if (l == null || l.file() == null) {
            say("Where this comes from is not known: typeset the document once more.");
            return;
        }
        remember(now);
        open(l.file());
        final SeditDoc d = docOf(l.file());
        if (d == null) {
            return;
        }
        final int line = Math.max(0, Math.min(d.pane.lineCountTotal() - 1, line(s.result.request(), l.line()) - 1));
        final int[] at = word(d.text(), d.pane.lineStartOffset(line), word, wordsBefore, wordsAfter);
        if (at == null) {
            d.go(d.pane.lineStartOffset(line));
        } else {
            d.select(at[0], at[1]);
        }
    }

    private static final Pattern WORDS = Pattern.compile("\\p{L}+|\\p{N}+");

    private static List<String> words2(String s) {
        final List<String> out = new ArrayList<>();
        final Matcher m = WORDS.matcher(s == null ? "" : s.replace("\ufb01", "fi").replace("\ufb02", "fl").replace("\ufb00", "ff").replace("\ufb03", "ffi").replace("\ufb04", "ffl"));
        while (m.find()) {
            out.add(m.group());
        }
        return out;
    }

    /** The place of a word near a place of the text: the one whose neighbors are those of the page. */
    static int[] word(String text, int near, String word, String before, String after) {
        final List<String> w = words2(word), b = words2(before), a = words2(after);
        if (w.isEmpty()) {
            return null;
        }
        final int from = Math.max(0, near - 900), to = Math.min(text.length(), near + 2400);
        final List<int[]> at = new ArrayList<>();
        final List<String> all = new ArrayList<>();
        final Matcher m = WORDS.matcher(text).region(from, to);
        while (m.find()) {
            at.add(new int[] {m.start(), m.end()});
            all.add(m.group());
        }
        double best = -1e9;
        int[] out = null;
        for (int k = 0; k < all.size(); k++) {
            if (!all.get(k).equals(w.get(0))) {
                continue;
            }
            double v = -Math.abs(at.get(k)[0] - near) / 600.0;
            for (int j = 1; j <= 4; j++) {
                if (b.size() >= j) {
                    final String x = b.get(b.size() - j);
                    v += k - j >= 0 && all.get(k - j).equals(x) ? 1 : all.subList(Math.max(0, k - j - 3), k).contains(x) ? 0.4 : 0;
                }
                if (a.size() >= j) {
                    final String x = a.get(j - 1);
                    v += k + j < all.size() && all.get(k + j).equals(x) ? 1 : all.subList(k + 1, Math.min(all.size(), k + j + 4)).contains(x) ? 0.4 : 0;
                }
            }
            if (v > best) {
                best = v;
                out = at.get(k);
            }
        }
        return out;
    }

    // ------------------------------------------------------------------
    // Other PDFs
    // ------------------------------------------------------------------

    private void openPdf(Path p) {
        for (Pdf q : pdfs) {
            if (q != null && q.file.equals(p)) {
                showPdf(q);
                return;
            }
        }
        final SpdfReader[] r = new SpdfReader[1];
        r[0] = new SpdfReader(new SpdfReader.Host() {
            @Override
            public void menu(JPopupMenu menu, int page, double x, double y) {
                final String words = r[0].selected();
                if (words != null && !words.isBlank()) {
                    put(menu, "Quote it in the text", SeditIcons.of(16, "quote"), () -> doc(d -> d.insert(d.mode == Mode.MARKDOWN ? "> " + words.strip().replaceAll("\\s*\\n\\s*", " ")
                        : "\\begin{quote}\n  " + SeditDoc.plain(words.strip().replaceAll("\\s*\\n\\s*", " ")) + "\n\\end{quote}", true)));
                }
                put(menu, "Put this page in the document", SeditIcons.of(16, "figure"), () -> doc(d -> {
                    figure(List.of(p));
                    say("Give the page with [page=" + (page + 1) + "] in \\includegraphics.");
                }));
            }

            @Override
            public void open(String address) {
                browse(address);
            }
        });
        final Pdf made2 = new Pdf(p, r[0]);
        pdfs.add(made2);
        showPdf(made2);
        r[0].message("Opening " + p.getFileName(), "");
        worker.execute(() -> {
            try {
                final SpdfDoc doc = SpdfDoc.open(p, null);
                SwingUtilities.invokeLater(() -> r[0].show(doc, false));
            } catch (IOException | RuntimeException e) {
                SwingUtilities.invokeLater(() -> r[0].message(p.getFileName() + " cannot be shown", String.valueOf(e.getMessage())));
            }
        });
    }

    /** Shows a PDF at the right: null is that of the document. */
    private void showPdf(Pdf p) {
        pdf = p;
        view.removeAll();
        if (pdfs.size() > 1) {
            view.add(pdfTabs, BorderLayout.NORTH);
        }
        view.add(p == null ? reader : p.reader, BorderLayout.CENTER);
        if (inner.getRightComponent() == null) {
            paneRight(true);
        }
        view.revalidate();
        view.repaint();
    }

    private void closePdf(Pdf p) {
        if (p != null) {
            pdfs.remove(p);
            p.reader.close();
            showPdf(pdf == p ? null : pdf);
        }
    }

    /** What is being read stays in sight when the text gets another width. */
    private void sight() {
        if (now != null) {
            final SeditDoc d = now;
            SwingUtilities.invokeLater(() -> {
                final Rectangle r = d.where(d.pane.getCaretPosition());
                if (r != null && !d.pane.getVisibleRect().intersects(r)) {
                    d.pane.scrollRectToVisible(new Rectangle(0, Math.max(0, r.y - 80), 10, r.height + 160));
                }
            });
        }
    }

    private int leftWide = 300, rightWide;

    private void paneLeft(boolean on) {
        if (on == (outer.getLeftComponent() != null)) {
            return;
        }
        if (!on) {
            leftWide = outer.getDividerLocation();
        }
        outer.setLeftComponent(on ? navigator : null);
        outer.setDividerSize(on ? 6 : 0);
        if (on) {
            outer.setDividerLocation(leftWide);
        }
        // the other pane is placed on what this one leaves
        outer.validate();
        outer.repaint();
        sight();
    }

    private void paneRight(boolean on) {
        if (on == (inner.getRightComponent() != null)) {
            return;
        }
        if (!on) {
            rightWide = view.getWidth() + inner.getDividerSize();
        }
        inner.setRightComponent(on ? view : null);
        inner.setDividerSize(on ? 6 : 0);
        if (on) {
            inner.setDividerLocation(Math.max(200, inner.getWidth() - Math.max(260, rightWide)));
        }
        inner.validate();
        inner.repaint();
        sight();
    }

    // ------------------------------------------------------------------
    // Where the caret is
    // ------------------------------------------------------------------

    private void where() {
        if (now == null) {
            return;
        }
        cells();
        final int at = now.pane.getCaretPosition();
        if (model != null) {
            if (made == null) {
                tree.at(now.path(), at);
            } else if (now.mode == Mode.MARKDOWN) {
                final int line = now.pane.lineAt(at);
                for (int k = 0; k < made.lines().length; k++) {
                    if (made.lines()[k] >= line && k > 0) {
                        final TexModel.Source s = model.source(model.main);
                        if (s != null && k < s.lineCount()) {
                            tree.at(model.main, s.lineStart(k));
                        }
                        break;
                    }
                }
            }
            placed(false);
        }
        for (Problem p : problems) {
            if (p.file().equals(now.path()) && p.from() <= at && at <= p.to()) {
                say(p);
                return;
            }
        }
        if (!problemSaid.isEmpty() && problemSaid.equals(status.getText())) {
            say("");
        }
        problemSaid = "";
    }

    private void say(Problem p) {
        problemSaid = p.message() + (p.fixes().isEmpty() ? "" : "   (Alt+Enter: " + p.fixes().get(0).label() + ")");
        say(problemSaid);
    }

    private void nextProblem(int by) {
        if (now == null) {
            return;
        }
        final int at = now.pane.getSelectionStart();
        Problem best = null, end = null;
        for (Problem p : problems) {
            if (!p.file().equals(now.path())) {
                continue;
            }
            final boolean past = by > 0 ? p.from() > at : p.from() < at;
            if (past && (best == null || (by > 0 ? p.from() < best.from() : p.from() > best.from()))) {
                best = p;
            }
            if (end == null || (by > 0 ? p.from() < end.from() : p.from() > end.from())) {
                end = p;
            }
        }
        final Problem p = best == null ? end : best;
        if (p == null) {
            say(problems.isEmpty() ? "Nothing to say against this document." : "The problems are in other files: the list below has them.");
            return;
        }
        now.select(p.from(), Math.max(p.from(), p.to()));
        say(p);
    }

    /** Mends all the problems of one kind that have a remedy. */
    private void fixAll(String code) {
        if (stale()) {
            readNow();
        }
        final Set<Edit> all = new LinkedHashSet<>();
        int n = 0;
        for (Problem p : problems) {
            if (p.code().equals(code) && !p.fixes().isEmpty()) {
                final List<Edit> e = p.fixes().get(0).edits();
                boolean free = true;
                for (Edit a : e) {
                    for (Edit b : all) {
                        free &= a.equals(b) || !a.file().equals(b.file()) || a.to() < b.from() || a.from() > b.to();
                    }
                }
                if (free) {
                    all.addAll(e);
                    n++;
                }
            }
        }
        apply(new ArrayList<>(all), n == 0 ? "Nothing of this kind has a remedy." : count(n, "place") + " mended.");
    }

    private void rule(String code, boolean on) {
        if (on) {
            off.remove(code);
        } else {
            off.add(code);
        }
        EditorState.setText("sedit.check.off", String.join(",", off));
        read();
    }

    // ------------------------------------------------------------------
    // Menus
    // ------------------------------------------------------------------

    private static JMenuItem put(JComponent m, String label, Icon icon, Runnable r) {
        final JMenuItem i = new JMenuItem(label, icon);
        i.addActionListener(e -> r.run());
        m.add(i);
        return i;
    }

    private static void under(JComponent c, JPopupMenu m) {
        if (c.isShowing()) {
            m.show(c, 0, c.getHeight());
        }
    }

    private void fixes(JComponent m, Problem p) {
        final JMenuItem head = new JMenuItem("<html><b>" + TexModel.shorten(p.message(), 110).replace("&", "&amp;").replace("<", "&lt;") + "</b>");
        head.setEnabled(false);
        m.add(head);
        for (Fix f : p.fixes()) {
            put(m, f.label(), SeditIcons.of(16, "wand"), () -> apply(f.edits(), f.label()));
        }
        final long alike = problems.stream().filter(q -> q.code().equals(p.code()) && !q.fixes().isEmpty()).count();
        if (alike > 1) {
            put(m, "Mend all " + alike + " of this kind", SeditIcons.of(16, "wand"), () -> fixAll(p.code()));
        }
        put(m, "Do not look for this any more", Icons.eye(16, false), () -> rule(p.code(), false));
    }

    private void rowMenu(Row r, Point at) {
        final JPopupMenu m = new JPopupMenu();
        for (Fix f : r.fixes()) {
            put(m, f.label(), SeditIcons.of(16, "wand"), () -> apply(f.edits(), f.label()));
        }
        if (!r.code().isEmpty()) {
            put(m, "Mend all of this kind", SeditIcons.of(16, "wand"), () -> fixAll(r.code()));
            put(m, "Do not look for this any more", Icons.eye(16, false), () -> rule(r.code(), false));
        }
        put(m, "Copy the words", Icons.copy(16), () -> getToolkit().getSystemClipboard().setContents(new StringSelection(r.words()), null));
        m.show(SwingUtilities.getRoot(dock), at.x, at.y);
    }

    private void textMenu(SeditDoc d, MouseEvent e) {
        final int at = d.pane.viewToModel2D(e.getPoint());
        if (at < d.pane.getSelectionStart() || at > d.pane.getSelectionEnd()) {
            d.pane.setCaretPosition(at);
        }
        if (stale()) {
            readNow();
        }
        final JPopupMenu m = new JPopupMenu();
        for (Problem p : problems) {
            if (p.file().equals(d.path()) && p.from() <= at && at <= p.to()) {
                fixes(m, p);
                m.addSeparator();
            }
        }
        final int[] l = d.link(at);
        if (l != null) {
            put(m, "Go to " + TexModel.shorten(d.text().substring(l[0], l[1]), 40), SeditIcons.of(16, "link"), () -> follow(d, at)).setAccelerator(KeyStroke.getKeyStroke("F12"));
        }
        final Node n = model == null || made != null ? null : model.nodeAt(d.path(), at);
        if (n != null && (n.sort == Sort.FIGURE || n.sort == Sort.TABLE || n.sort == Sort.EQUATION)) {
            put(m, "Edit the definition", SeditIcons.of(16, n.sort.name().toLowerCase(Locale.ROOT)), () -> define(n));
        }
        final int[] number = number(d, at);
        if (number != null && d.mode == Mode.LATEX) {
            final String v = d.text().substring(number[0], number[1]);
            put(m, "Make " + TexModel.shorten(v, 24) + " a quantity\u2026", SeditIcons.of(16, "quantity"), () -> quantity(d, number[0], number[1]));
        }
        final String chosen = d.pane.getSelectedText();
        if (chosen != null && !chosen.isBlank() && d.mode != Mode.TEXT) {
            final JMenu t = new JMenu("Turn into");
            t.setIcon(SeditIcons.of(16, "wand"));
            turn(t, d, chosen);
            m.add(t);
        }
        if (m.getComponentCount() > 0) {
            m.addSeparator();
        }
        put(m, "Cut", SeditIcons.of(16, "cut"), () -> d.pane.cut()).setAccelerator(KeyStroke.getKeyStroke("control X"));
        put(m, "Copy", Icons.copy(16), () -> d.pane.copy()).setAccelerator(KeyStroke.getKeyStroke("control C"));
        put(m, "Paste", Icons.paste(16), () -> d.pane.paste()).setAccelerator(KeyStroke.getKeyStroke("control V"));
        put(m, "Paste as it is", Icons.paste(16), () -> pasteRaw(d)).setAccelerator(KeyStroke.getKeyStroke("control shift V"));
        m.addSeparator();
        put(m, "Show in the pages", SeditIcons.of(16, "topdf"), () -> toPdf(d, at)).setAccelerator(KeyStroke.getKeyStroke("F7"));
        m.show(d.pane, e.getX(), e.getY());
    }

    private static final Pattern NUMBER = Pattern.compile("(?<![\\w.\\\\])-?\\d+(?:[.,]\\d+)?(?:\\s*(?:\\\\pm|\u00b1)\\s*\\d+(?:\\.\\d+)?)?");

    /** The number at a place, with its error. */
    private static int[] number(SeditDoc d, int at) {
        if (d.pane.getSelectionEnd() > d.pane.getSelectionStart()) {
            final String s = d.pane.getSelectedText();
            return s != null && s.strip().matches("\\$?-?\\d.*") && s.length() < 120 && !s.contains("\n") ? new int[] {d.pane.getSelectionStart(), d.pane.getSelectionEnd()} : null;
        }
        final int line = d.pane.lineAt(at);
        final Matcher m = NUMBER.matcher(d.text()).region(d.pane.lineStartOffset(line), d.pane.lineEndOffset(line));
        while (m.find()) {
            if (m.start() <= at && at <= m.end()) {
                return new int[] {m.start(), m.end()};
            }
        }
        return null;
    }

    private void pasteRaw(SeditDoc d) {
        try {
            final Object o = getToolkit().getSystemClipboard().getData(DataFlavor.stringFlavor);
            d.pane.replaceSelection(String.valueOf(o).replace("\r\n", "\n"));
        } catch (java.awt.datatransfer.UnsupportedFlavorException | IOException | IllegalStateException e) {
            say("The clipboard holds no text.");
        }
    }

    /** What lines chosen can become. */
    private void turn(JComponent m, SeditDoc d, String chosen) {
        final boolean md = d.mode == Mode.MARKDOWN;
        final int a = d.pane.getSelectionStart(), b = d.pane.getSelectionEnd();
        final List<String> lines = chosen.lines().map(s -> s.strip().replaceFirst("^(?:[-*\u2022]|\\d+[.)])\\s+", "")).filter(s -> !s.isEmpty()).toList();
        put(m, "A list", SeditIcons.of(16, "bullets"), () -> replace(d, a, b, md ? "- " + String.join("\n- ", lines) : "\\begin{itemize}\n  \\item " + String.join("\n  \\item ", lines)
            + "\n\\end{itemize}"));
        put(m, "A numbered list", SeditIcons.of(16, "numbers"), () -> {
            final StringBuilder s = new StringBuilder();
            for (int k = 0; k < lines.size(); k++) {
                s.append(k == 0 ? "" : "\n").append(k + 1).append(". ").append(lines.get(k));
            }
            replace(d, a, b, md ? s.toString() : "\\begin{enumerate}\n  \\item " + String.join("\n  \\item ", lines) + "\n\\end{enumerate}");
        });
        if (!md && chosen.strip().contains("\n")) {
            put(m, "A table\u2026", SeditIcons.of(16, "table"), () -> {
                d.pane.select(a, b);
                final SeditInsert.Grid g = SeditInsert.Grid.cells(chosen);
                d.replace(a, b, "");
                new SeditInsert.TableDash(new Insert(), d, a, a, g).start();
            });
        }
        put(m, "A quotation", SeditIcons.of(16, "quote"), () -> replace(d, a, b, md ? "> " + String.join("\n> ", lines) : "\\begin{quote}\n  " + chosen.strip().replace("\n", "\n  ")
            + "\n\\end{quote}"));
        put(m, "A footnote", SeditIcons.of(16, "footnote"), () -> replace(d, a, b, md ? "^[" + chosen.strip() + "]" : "\\footnote{" + chosen.strip() + "}"));
        if (!md) {
            put(m, "A section", SeditIcons.of(16, "section"), () -> replace(d, a, b, "\\section{" + chosen.strip() + "}\\label{" + (model == null ? "sec:new" : TexCheck.freeLabel(model,
                "sec:", chosen)) + "}"));
            put(m, "A formula", SeditIcons.of(16, "equation"), () -> replace(d, a, b, "$" + SeditDoc.symbols(chosen.strip()) + "$"));
        }
        put(m, "UPPER CASE", null, () -> EditorActions.transformCase(d.pane, true));
        put(m, "lower case", null, () -> EditorActions.transformCase(d.pane, false));
    }

    private static void replace(SeditDoc d, int a, int b, String s) {
        d.pane.atomic(() -> d.replace(a, b, s));
        d.pane.requestFocusInWindow();
    }

    // ------------------------------------------------------------------
    // Following what a word leads to
    // ------------------------------------------------------------------

    private void follow(SeditDoc d, int offset) {
        final int[] l = d.link(offset);
        if (l == null) {
            toPdf(d, offset);
            return;
        }
        if (stale()) {
            readNow();
        }
        final String word = d.text().substring(l[0], l[1]).strip();
        final String head = d.text().substring(Math.max(0, d.text().lastIndexOf('\\', l[0])), l[0]);
        if (word.matches("(?i)(?:https?|ftp)://.*") || head.startsWith("\\url") || head.startsWith("\\href")) {
            browse(word);
            return;
        }
        if (model == null) {
            return;
        }
        final String command = head.replaceAll("^\\\\([A-Za-z]*).*(?s:.*)$", "$1");
        if (command.contains("cite")) {
            final TexModel.Entry e = model.entries.get(word);
            if (e == null) {
                say("No reference is called " + word + ".");
            } else {
                go(e.file(), e.at(), e.at());
            }
        } else if (command.endsWith("ref")) {
            final TexModel.Label t = model.byName.get(word);
            if (t == null) {
                say("No label is called " + word + ".");
            } else {
                go(t.file(), t.from(), t.to());
            }
        } else if (command.equals("label")) {
            final List<TexModel.Ref> uses = model.refs.stream().filter(r -> r.name().equals(word)).toList();
            if (uses.isEmpty()) {
                say("Nothing refers to " + word + ".");
            } else if (uses.size() == 1) {
                go(uses.get(0).file(), uses.get(0).from(), uses.get(0).to());
            } else {
                final JPopupMenu m = new JPopupMenu();
                for (TexModel.Ref r : uses.subList(0, Math.min(30, uses.size()))) {
                    final TexModel.Source s = model.source(r.file());
                    final int line = s.line(r.from());
                    put(m, r.file().getFileName() + ":" + (line + 1) + "   " + TexModel.shorten(s.text.substring(s.lineStart(line), s.lineEnd(line)).strip(), 70), SeditIcons.of(16,
                        "reference"), () -> go(r.file(), r.from(), r.to()));
                }
                final Rectangle r = d.where(offset);
                m.show(d.pane, r == null ? 0 : r.x, r == null ? 0 : r.y + r.height);
            }
        } else if (command.equals("includegraphics")) {
            final Path p = model.picture(word);
            if (p == null) {
                say(word + " was not found beside the document.");
            } else {
                open(p);
            }
        } else {
            final Path p = TexModel.find(model.folder(), word, "", ".tex", ".bib");
            if (p == null) {
                say(word + " was not found beside the document.");
            } else {
                remember(d);
                open(p);
            }
        }
    }

    // ------------------------------------------------------------------
    // Tools
    // ------------------------------------------------------------------

    private interface With {
        void run(SeditDoc d);
    }

    /** Does something with the text being written; without one, says so. */
    private void doc(With w) {
        if (now == null) {
            say("Open a document first, or begin one.");
            return;
        }
        if (dash != null) {
            dash.accept();
        }
        w.run(now);
    }

    private void figure(List<Path> files) {
        doc(d -> {
            if (d.mode == Mode.MARKDOWN) {
                for (Path p : files) {
                    d.insert("![#](" + SeditInsert.relative(null, d, p) + ")", true);
                }
                if (files.isEmpty()) {
                    d.insert("![#](#)", true);
                }
                return;
            }
            readNow();
            final int at = SeditInsert.place(d);
            new SeditInsert.FigureDash(new Insert(), d, at, at, files).start();
        });
    }

    private void table() {
        doc(d -> {
            if (d.mode == Mode.MARKDOWN) {
                d.insert("| # | # |\n|:--|--:|\n| # | # |", true);
                return;
            }
            readNow();
            final int at = SeditInsert.place(d);
            new SeditInsert.TableDash(new Insert(), d, at, at, null).start();
        });
    }

    private void quantity(SeditDoc d, int from, int to) {
        if (dash != null) {
            dash.accept();
        }
        readNow();
        new SeditInsert.QuantityDash(new Insert(), d, from, to).start();
    }

    private void equation() {
        doc(d -> {
            readNow();
            final TexModel.Zone z = model == null || made != null ? null : model.zoneAt(d.path(), d.pane.getCaretPosition());
            if (z != null) {
                new SeditEquation(new Insert(), d, z.start(), z.end()).start();
            } else if (d.mode == Mode.MARKDOWN) {
                d.insert("$$\n#\n$$", true);
            } else {
                d.insert("\\begin{equation}\\label{" + (model == null ? "eq:new" : TexCheck.freeLabel(model, "eq:", "")) + "}\n  #\n\\end{equation}", true);
            }
        });
    }

    private void feynman() {
        doc(d -> {
            if (d.mode == Mode.MARKDOWN) {
                say("A diagram is drawn by LaTeX: begin a LaTeX document for it.");
                return;
            }
            readNow();
            new SeditFeynman(new Insert(), d, SeditInsert.place(d)).start();
        });
    }

    /** Opens the tool that made a thing on that thing. */
    void define(Node n) {
        if (made != null) {
            go(n.file, n.start, n.start);
            return;
        }
        if (dash != null) {
            dash.accept();
        }
        go(n.file, n.start, n.start);
        final SeditDoc d = docOf(n.file);
        if (d == null) {
            return;
        }
        if (stale()) {
            readNow();
        }
        // the thing as it is now: the text may have been read again
        Node k = model.nodeAt(n.file, n.start);
        while (k != null && k.sort != n.sort) {
            k = k.parent;
        }
        if (k == null) {
            return;
        }
        final int end = trimmed(d.text(), k.start, k.end);
        switch (k.sort) {
            case FIGURE -> new SeditInsert.FigureDash(new Insert(), d, k.start, end, List.of()).start();
            case TABLE -> new SeditInsert.TableDash(new Insert(), d, k.start, end, null).start();
            case EQUATION -> {
                final TexModel.Zone z = model.zoneAt(n.file, k.start + 1);
                new SeditEquation(new Insert(), d, z == null ? k.start : z.start(), z == null ? end : z.end()).start();
            }
            default -> d.go(k.start);
        }
    }

    private static int trimmed(String t, int from, int to) {
        int e = Math.min(to, t.length());
        while (e > from && Character.isWhitespace(t.charAt(e - 1))) {
            e--;
        }
        return e;
    }

    /** Puts references among those of the document: in its file of references, made when there is none. */
    private void references(String bib, boolean cite) {
        if (now == null) {
            say("Open a document first.");
            return;
        }
        if (stale()) {
            readNow();
        }
        if (model == null) {
            return;
        }
        final List<TexModel.Entry> in = TexModel.parseBib(Path.of("found.bib"), bib);
        if (in.isEmpty()) {
            say("No reference was found in this text.");
            return;
        }
        final StringBuilder fresh = new StringBuilder();
        final List<String> keys = new ArrayList<>();
        int twice = 0;
        for (String e : SeditPages.ReferencesPage.split(bib)) {
            final List<TexModel.Entry> one = TexModel.parseBib(Path.of("found.bib"), e);
            if (one.isEmpty()) {
                continue;
            }
            final TexModel.Entry x = one.get(0);
            // the same work under another key is cited by the key it has
            String key = x.key();
            for (TexModel.Entry k : model.entries.values()) {
                final boolean same = !x.get("doi").isEmpty() && x.get("doi").equalsIgnoreCase(k.get("doi")) || !x.get("eprint").isEmpty() && x.get("eprint").equals(k.get("eprint"));
                if (same || k.key().equals(x.key())) {
                    key = k.key();
                }
            }
            if (model.entries.containsKey(key)) {
                twice++;
            } else {
                fresh.append(fresh.isEmpty() ? "" : "\n\n").append(e.strip());
            }
            keys.add(key);
        }
        if (!fresh.isEmpty()) {
            Path file = null;
            for (TexModel.Ref b : model.bibFiles) {
                file = TexModel.find(model.folder(), b.name(), ".bib", "");
                if (file == null) {
                    for (SeditDoc d : docs) {
                        if (d.name.equals(b.name().replaceAll("^.*/", "") + (b.name().endsWith(".bib") ? "" : ".bib"))) {
                            file = d.path();
                        }
                    }
                }
                if (file != null) {
                    break;
                }
            }
            final boolean none = model.bibFiles.isEmpty();
            if (file == null) {
                file = model.folder().resolve(none ? "references.bib" : model.bibFiles.get(0).name().replaceAll("\\.bib$", "") + ".bib").normalize();
            }
            final SeditDoc d = load(file);
            if (d == null) {
                return;
            }
            final String t = d.text();
            final String before = t.isBlank() || t.endsWith("\n\n") ? "" : t.endsWith("\n") ? "\n" : "\n\n";
            d.replace(t.length(), t.length(), before + fresh + "\n");
            d.pane.setCaretPosition(0);
            if (none && made == null && model.bodyEnd >= 0) {
                final TexModel.Source s = model.source(model.main);
                final int at = model.bodyEnd;
                final boolean line = at == 0 || s.text.charAt(at - 1) == '\n';
                readNow();
                apply(List.of(new Edit(model.main, at, at, (line ? "" : "\n") + "\\bibliographystyle{unsrt}\n\\bibliography{" + file.getFileName().toString().replaceAll("\\.bib$", "")
                    + "}\n\n")), "");
            }
        }
        if (cite && !keys.isEmpty()) {
            cite(String.join(",", keys));
        }
        final int added = keys.size() - twice;
        say(added == 0 ? "This reference was there already." : count(added, "reference") + (added == 1 ? " was" : " were") + " added" + (twice > 0 ? ", " + twice + " there already" : "")
            + ".");
        tabs.repaint();
        soon.restart();
    }

    private static final Pattern CITES = Pattern.compile("\\\\[A-Za-z]*cite[a-z]*\\*?(?:\\[[^\\]]*\\])*\\{([^{}]*)\\}");

    /** Cites a key at the caret: in the \cite{...} the caret is in or just after, else in a new one. */
    private void cite(String key) {
        doc(d -> {
            if (d.mode == Mode.BIB || d.mode == Mode.TEXT) {
                say("Go to the document to cite " + key + ".");
                return;
            }
            final int at = d.pane.getSelectionEnd();
            if (d.mode == Mode.MARKDOWN) {
                d.insert("[@" + key.replace(",", "; @") + "]", false);
                return;
            }
            final int line = d.pane.lineAt(at);
            final Matcher m = CITES.matcher(d.text()).region(d.pane.lineStartOffset(line), d.pane.lineEndOffset(line));
            while (m.find()) {
                if (m.start() < at && at <= m.end()) {
                    final String in = m.group(1);
                    if (List.of(in.split("\\s*,\\s*")).contains(key)) {
                        say(key + " is cited here already.");
                        return;
                    }
                    replace(d, m.start(1), m.end(1), in.isBlank() ? key : in.strip() + "," + key);
                    return;
                }
            }
            final boolean tie = at > 0 && Character.isLetterOrDigit(d.text().charAt(at - 1));
            final boolean space = at > 1 && d.text().charAt(at - 1) == ' ' && Character.isLetterOrDigit(d.text().charAt(at - 2));
            if (space) {
                // a tie keeps the number on the line of the word before it
                d.pane.select(at - 1, at);
            }
            d.insert((tie || space ? "~" : "") + "\\cite{" + key + "}", false);
            d.pane.requestFocusInWindow();
        });
    }

    private void refer() {
        doc(d -> {
            if (stale()) {
                readNow();
            }
            if (model == null || model.labels.isEmpty()) {
                say("Nothing has a label yet: the tree gives one to a section, a figure, an equation.");
                return;
            }
            final boolean clever = !TexCheck.none(model.loaded(), "cleveref");
            d.insert(clever ? "\\cref{#}" : "\\ref{#}", false);
            SwingUtilities.invokeLater(() -> assists.get(d).open());
        });
    }

    // ------------------------------------------------------------------
    // What the parts ask of the window
    // ------------------------------------------------------------------

    private final class Text implements SeditDoc.Host {
        @Override
        public void edited(SeditDoc d) {
            if (dash != null && dash.d == d) {
                dash.touched();
            }
            final SeditAssist a = assists.get(d);
            if (a != null) {
                a.edited();
            }
            if (docs.contains(d)) {
                soon.restart();
                if (live) {
                    rest.restart();
                }
            }
        }

        @Override
        public void moved(SeditDoc d) {
            final SeditAssist a = assists.get(d);
            if (a != null) {
                a.moved();
            }
            caret.restart();
        }

        @Override
        public void named(SeditDoc d) {
            if (docs.contains(d)) {
                title();
                tabs.repaint();
            }
        }

        @Override
        public void marks(SeditDoc d, int line, Point at) {
            if (stale()) {
                readNow();
            }
            final JPopupMenu m = new JPopupMenu();
            for (Problem p : problems) {
                if (p.file().equals(d.path()) && d.pane.lineAt(Math.min(p.from(), d.text().length())) == line) {
                    if (m.getComponentCount() > 0) {
                        m.addSeparator();
                    }
                    fixes(m, p);
                }
            }
            for (TexLog.Message s : said()) {
                if (d.path().equals(s.file()) && s.line() == line + 1) {
                    if (m.getComponentCount() > 0) {
                        m.addSeparator();
                    }
                    final JMenuItem i = put(m, "<html><b>LaTeX:</b> " + TexModel.shorten(s.plain(), 120).replace("<", "&lt;"), null, () -> dockAt(2));
                    i.setToolTipText(s.raw());
                }
            }
            if (m.getComponentCount() > 0) {
                m.show(d.pane, at.x, at.y);
            }
        }

        @Override
        public void dropped(SeditDoc d, int offset, List<File> files) {
            final List<Path> pictures = new ArrayList<>();
            for (File f : files) {
                if (f.getName().matches("(?i).*\\.(?:pdf|png|jpe?g|eps)")) {
                    pictures.add(f.toPath());
                } else {
                    open(f.toPath());
                }
            }
            if (!pictures.isEmpty()) {
                d.pane.setCaretPosition(Math.min(offset, d.text().length()));
                figure(pictures);
            }
        }

        @Override
        public void picture(SeditDoc d, Image image) {
            if (d.file == null) {
                d.notice("Save the document first: the picture is kept beside it.", null, "Save", () -> {
                    if (save(d)) {
                        picture(d, image);
                    }
                });
                return;
            }
            try {
                figure(List.of(SeditInsert.save(image, d.file.getParent(), "picture")));
            } catch (IOException e) {
                say("The picture could not be kept: " + e.getMessage());
            }
        }

        @Override
        public boolean reference(SeditDoc d, String bib) {
            if (d.mode != Mode.LATEX || model == null || model.docClass.isEmpty()) {
                return false;
            }
            SwingUtilities.invokeLater(() -> references(bib, true));
            return true;
        }

        @Override
        public String table(SeditDoc d, String cells) {
            if (d.mode != Mode.LATEX) {
                return null;
            }
            final SeditInsert.Grid g = SeditInsert.Grid.cells(cells);
            SwingUtilities.invokeLater(() -> {
                readNow();
                final int at = SeditInsert.place(d);
                new SeditInsert.TableDash(new Insert(), d, at, at, g).start();
            });
            return "";
        }

        @Override
        public void follow(SeditDoc d, int offset) {
            SeditFrame.this.follow(d, offset);
        }

        @Override
        public void need(SeditDoc d, String packages) {
            SeditFrame.this.need(d, packages);
        }
    }

    private final class Assist implements SeditAssist.Host {
        @Override
        public TexModel model() {
            return made == null ? model : null;
        }

        @Override
        public List<Problem> problems(SeditDoc d, int offset) {
            return problems.stream().filter(p -> p.file().equals(d.path()) && p.from() <= offset && offset <= p.to()).toList();
        }

        @Override
        public void fix(Fix f) {
            apply(f.edits(), f.label());
        }

        @Override
        public void need(SeditDoc d, String packages) {
            SeditFrame.this.need(d, packages);
        }
    }

    private final class Tree implements SeditTree.Host {
        @Override
        public TexModel model() {
            return model;
        }

        @Override
        public List<Problem> problems() {
            return problems;
        }

        @Override
        public void go(Path file, int offset) {
            SeditFrame.this.go(file, offset, offset);
        }

        @Override
        public void apply(List<Edit> edits, String what) {
            SeditFrame.this.apply(edits, what);
        }

        @Override
        public void toPdf(Node n) {
            if (made != null) {
                go(n.file, n.start);
                SeditFrame.this.toPdf(now, now.pane.getCaretPosition());
                return;
            }
            final SeditDoc d = load(n.file);
            if (d != null) {
                SeditFrame.this.toPdf(d, n.titleFrom > n.start ? n.titleFrom : n.start);
            }
        }

        @Override
        public void only(Node n) {
            typeset(false, n);
        }

        @Override
        public void define(Node n) {
            SeditFrame.this.define(n);
        }
    }

    private final class Pages implements SeditPages.Host {
        @Override
        public SeditDoc doc() {
            return now;
        }

        @Override
        public TexModel model() {
            return model;
        }

        @Override
        public List<Quantity> relations() {
            return relations;
        }

        @Override
        public void apply(List<Edit> edits, String what) {
            SeditFrame.this.apply(edits, what);
        }

        @Override
        public void go(Path file, int offset) {
            SeditFrame.this.go(file, offset, offset);
        }

        @Override
        public void open(Path file) {
            SeditFrame.this.open(file);
        }

        @Override
        public void references(String bib, boolean cite) {
            SeditFrame.this.references(bib, cite);
        }

        @Override
        public void cite(String key) {
            SeditFrame.this.cite(key);
        }

        @Override
        public void figure(List<Path> pictures) {
            SeditFrame.this.figure(pictures);
        }

        @Override
        public void say(String words) {
            SeditFrame.this.say(words);
        }

        @Override
        public void browse(String address) {
            SeditFrame.this.browse(address);
        }

        @Override
        public void doctor() {
            bibCheck();
        }
    }

    private final class Insert implements SeditInsert.Host {
        @Override
        public TexModel model() {
            return model;
        }

        @Override
        public void dashboard(Dash d) {
            dash = d;
            ribbon.showContext(d.title(), d);
            if (d.dock() != null) {
                below(d.dock());
            }
        }

        @Override
        public void over(Dash d) {
            if (dash != d) {
                return;
            }
            dash = null;
            ribbon.hideContext();
            if (d.dock() != null && below.getBottomComponent() == d.dock()) {
                below(null);
            }
            soon.restart();
        }

        @Override
        public void need(SeditDoc d, String packages) {
            SeditFrame.this.need(d, packages);
        }

        @Override
        public String define(String name, String value, String unit, String relation) {
            if (stale()) {
                readNow();
            }
            if (model == null || model.documentAt < 0) {
                return "A quantity is defined in the preamble of a LaTeX document.";
            }
            if (model.defined.containsKey(name) || TexWords.known(name)) {
                return "\\" + name + " means something else already: choose another name.";
            }
            final Edit e = SeditRelations.define(model, relations, SeditRelations.definition(name, value, unit, relation));
            if (e == null) {
                return "A quantity is defined in the preamble of a LaTeX document.";
            }
            SeditFrame.this.apply(List.of(e), "\\" + name + " is defined: the document prints it wherever \\" + name + " stands.");
            return null;
        }

        @Override
        public void say(String words) {
            SeditFrame.this.say(words);
        }
    }

    private final class Reader implements SpdfReader.Host {
        @Override
        public void picked(int page, double x, double y, String word, String before, String after) {
            fromPdf(page, x, y, word, before, after);
        }

        @Override
        public void menu(JPopupMenu menu, int page, double x, double y) {
            put(menu, "Go to its text", Icons.code(16), () -> fromPdf(page, x, y, "", "", ""));
        }

        @Override
        public void open(String address) {
            browse(address);
        }
    }

    private final class DocTabs implements SeditParts.Tabs.Host<SeditDoc> {
        @Override
        public List<SeditDoc> all() {
            return docs;
        }

        @Override
        public SeditDoc chosen() {
            return now;
        }

        @Override
        public String name(SeditDoc d) {
            return d.name;
        }

        @Override
        public Icon icon(SeditDoc d) {
            return SeditIcons.of(16, d.mode == Mode.BIB ? "references" : d.mode == Mode.MARKDOWN ? "markdown" : "paper");
        }

        @Override
        public boolean dirty(SeditDoc d) {
            return d.dirty();
        }

        @Override
        public String tip(SeditDoc d) {
            return d.file == null ? d.name + ", not saved yet" : d.file.toString();
        }

        @Override
        public void choose(SeditDoc d) {
            if (d != now) {
                SeditFrame.this.choose(d);
            }
        }

        @Override
        public void close(SeditDoc d) {
            SeditFrame.this.close(d);
        }

        @Override
        public void menu(SeditDoc d, int x, int y) {
            final JPopupMenu m = new JPopupMenu();
            put(m, "Save", Icons.file(16, "save"), () -> save(d));
            put(m, "Save as\u2026", Icons.file(16, "save"), () -> saveAs(d));
            put(m, "Close", Icons.cancel(16), () -> SeditFrame.this.close(d));
            put(m, "Close the others", null, () -> {
                final List<SeditDoc> others = docs.stream().filter(o -> o != d).toList();
                if (confirm(others)) {
                    others.forEach(o -> {
                        untouched.put(o, o.text());
                        SeditFrame.this.close(o);
                    });
                }
            });
            if (d.file != null) {
                m.addSeparator();
                put(m, "Copy its path", Icons.copy(16), () -> getToolkit().getSystemClipboard().setContents(new StringSelection(d.file.toString()), null));
                put(m, "Open its folder", Icons.file(16, "open"), () -> outside(d.file.getParent()));
            }
            m.show(tabs, x, y);
        }

        @Override
        public void more(int x, int y) {
            templates().show(tabs, x, y);
        }

        @Override
        public void move(SeditDoc d, int to) {
            docs.remove(d);
            docs.add(to, d);
        }
    }

    private final class PdfTabs implements SeditParts.Tabs.Host<Pdf> {
        @Override
        public List<Pdf> all() {
            return pdfs;
        }

        @Override
        public Pdf chosen() {
            return pdf;
        }

        @Override
        public String name(Pdf p) {
            return p == null ? "Pages" : p.file.getFileName().toString();
        }

        @Override
        public Icon icon(Pdf p) {
            return SeditIcons.of(16, p == null ? "typeset" : "pdf");
        }

        @Override
        public boolean dirty(Pdf p) {
            return false;
        }

        @Override
        public String tip(Pdf p) {
            return p == null ? "The pages of the document" : p.file.toString();
        }

        @Override
        public void choose(Pdf p) {
            showPdf(p);
        }

        @Override
        public void close(Pdf p) {
            closePdf(p);
        }

        @Override
        public void menu(Pdf p, int x, int y) {
            if (p != null) {
                final JPopupMenu m = new JPopupMenu();
                put(m, "Close", Icons.cancel(16), () -> closePdf(p));
                put(m, "Open its folder", Icons.file(16, "open"), () -> outside(p.file.getParent()));
                m.show(pdfTabs, x, y);
            }
        }

        @Override
        public void more(int x, int y) {
            // there is no + on this row
        }

        @Override
        public void move(Pdf p, int to) {
            if (p != null && to > 0) {
                pdfs.remove(p);
                pdfs.add(to, p);
            }
        }
    }

    private final class Drop extends TransferHandler {
        private static final long serialVersionUID = 1L;

        @Override
        public boolean canImport(TransferSupport s) {
            return s.isDataFlavorSupported(DataFlavor.javaFileListFlavor);
        }

        @Override
        public boolean importData(TransferSupport s) {
            try {
                for (Object f : (List<?>) s.getTransferable().getTransferData(DataFlavor.javaFileListFlavor)) {
                    open(((File) f).toPath());
                }
                return true;
            } catch (java.awt.datatransfer.UnsupportedFlavorException | IOException e) {
                return false;
            }
        }
    }

    // ------------------------------------------------------------------
    // Keys
    // ------------------------------------------------------------------

    private void key(String key, Runnable r) {
        getRootPane().getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW).put(KeyStroke.getKeyStroke(key), key);
        getRootPane().getActionMap().put(key, new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                r.run();
            }
        });
    }

    private void keys() {
        key("control N", () -> templates().show(tabs.isShowing() ? tabs : middle, 30, 24));
        key("control O", this::openDialog);
        key("control S", () -> save(now));
        key("control shift S", () -> {
            if (now != null) {
                saveAs(now);
            }
        });
        key("control W", () -> close(now));
        key("control TAB", () -> turnTabs(1));
        key("control shift TAB", () -> turnTabs(-1));
        key("control ENTER", () -> typeset(false, null));
        key("control Q", this::findCommand);
        key("control shift P", this::findCommand);
        key("control G", this::goToLine);
        key("F7", () -> doc(d -> toPdf(d, d.pane.getCaretPosition())));
        key("F8", () -> nextProblem(1));
        key("shift F8", () -> nextProblem(-1));
        key("F12", () -> doc(d -> follow(d, d.pane.getCaretPosition())));
        key("alt LEFT", () -> travel(before, after));
        key("alt RIGHT", () -> travel(after, before));
        key("control M", () -> doc(d -> d.insert("$#$", false)));
        key("control shift M", this::equation);
        key("control shift V", () -> doc(this::pasteRaw));
        key("F9", () -> paneLeft(outer.getLeftComponent() == null));
        key("F10", () -> paneRight(inner.getRightComponent() == null));
    }

    private void turnTabs(int by) {
        if (docs.size() > 1) {
            choose(docs.get(Math.floorMod(docs.indexOf(now) + by, docs.size())));
        }
    }

    // ------------------------------------------------------------------
    // The ribbon
    // ------------------------------------------------------------------

    private record Command(String tab, Button button) {
    }

    private final transient List<Command> commands = new ArrayList<>();
    private String tabNow = "";

    private Button known(Button b) {
        commands.add(new Command(tabNow, b));
        return b;
    }

    private Button big(Icon icon, String label, String tip, Runnable r) {
        return known(new Button(Size.LARGE, icon, label, tip, r));
    }

    private Button small(Icon icon, String label, String tip, Runnable r) {
        return known(new Button(Size.SMALL, icon, label, tip, r));
    }

    private Button tiny(Icon icon, String label, String tip, Runnable r) {
        return known(new Button(Size.ICON, icon, label, tip, r));
    }

    private Button small(String icon, String label, String tip, Runnable r) {
        return small(SeditIcons.of(16, icon), label, tip, r);
    }

    private Button big(String icon, String label, String tip, Runnable r) {
        return big(SeditIcons.of(32, icon), label, tip, r);
    }

    /** A button that opens a menu made when it is pressed. */
    private Button opens(Size size, Icon icon, String label, String tip, java.util.function.Supplier<JPopupMenu> m) {
        final Button[] b = new Button[1];
        b[0] = known(new Button(size, icon, label, tip, () -> under(b[0], m.get())).menu());
        return b[0];
    }

    private static JPanel row(JComponent... cs) {
        final JPanel p = new JPanel(new java.awt.FlowLayout(java.awt.FlowLayout.LEFT, 0, 0));
        p.setOpaque(false);
        for (JComponent c : cs) {
            p.add(c);
        }
        return p;
    }

    /** Writes something in the way of the document: LaTeX, or Markdown when it has a way of its own. */
    private void write(String latex, String markdown, boolean block, String packages) {
        doc(d -> {
            if (d.mode == Mode.MARKDOWN && markdown == null) {
                say("Markdown has no way to write this.");
                return;
            }
            d.insert(d.mode == Mode.MARKDOWN ? markdown : latex, block);
            if (d.mode == Mode.LATEX && !packages.isEmpty()) {
                need(d, packages);
            }
            d.pane.requestFocusInWindow();
        });
    }

    private void wrap(String latex, String shut, String markdown, String mdShut, String packages) {
        doc(d -> {
            if (d.mode == Mode.MARKDOWN && markdown == null) {
                say("Markdown has no way to write this.");
                return;
            }
            d.wrap(d.mode == Mode.MARKDOWN ? markdown : latex, d.mode == Mode.MARKDOWN ? mdShut : shut);
            if (d.mode == Mode.LATEX && !packages.isEmpty()) {
                need(d, packages);
            }
        });
    }

    private void math(String code, String packages) {
        doc(d -> {
            d.insertMath(code, packages);
            d.pane.requestFocusInWindow();
        });
    }

    private JPopupMenu templates() {
        final JPopupMenu m = new JPopupMenu();
        for (SeditNew.Template t : SeditNew.ALL) {
            final JMenuItem i = put(m, t.name(), SeditNew.icon(t), () -> fresh(t));
            i.setToolTipText(t.what().isEmpty() ? null : t.what());
        }
        return m;
    }

    private JPopupMenu fileMenu() {
        final JPopupMenu m = new JPopupMenu();
        final JMenu n = new JMenu("New");
        n.setIcon(Icons.file(16, "new"));
        for (SeditNew.Template t : SeditNew.ALL) {
            put(n, t.name(), SeditNew.icon(t), () -> fresh(t));
        }
        m.add(n);
        put(m, "Open\u2026", Icons.file(16, "open"), this::openDialog).setAccelerator(KeyStroke.getKeyStroke("control O"));
        final JMenu r = new JMenu("Open again");
        for (Path p : recent()) {
            put(r, p.getFileName() + "     " + p.getParent(), null, () -> open(p));
        }
        r.setEnabled(r.getItemCount() > 0);
        m.add(r);
        m.addSeparator();
        put(m, "Save", Icons.file(16, "save"), () -> save(now)).setAccelerator(KeyStroke.getKeyStroke("control S"));
        put(m, "Save as\u2026", Icons.file(16, "save"), () -> {
            if (now != null) {
                saveAs(now);
            }
        }).setAccelerator(KeyStroke.getKeyStroke("control shift S"));
        put(m, "Save all", Icons.file(16, "save"), this::saveAll);
        put(m, "Export the PDF\u2026", SeditIcons.of(16, "pdf"), this::exportPdf);
        m.addSeparator();
        put(m, "Close", Icons.cancel(16), () -> close(now)).setAccelerator(KeyStroke.getKeyStroke("control W"));
        put(m, "Quit Sedit", null, this::shut);
        return m;
    }

    private void saveAll() {
        for (SeditDoc d : new ArrayList<>(docs)) {
            if (d.dirty() && !save(d)) {
                return;
            }
        }
    }

    private void exportPdf() {
        final Shown s = model == null ? null : shown.get(model.main);
        if (s == null || s.result.pdf() == null) {
            say("The document is not typeset yet: Ctrl+Enter.");
            return;
        }
        final JFileChooser c = new JFileChooser(folder(now).toFile());
        final Path b = beside();
        c.setSelectedFile(new File(c.getCurrentDirectory(), b == null ? now.name.replaceAll("\\.[A-Za-z]+$", "") + ".pdf" : b.getFileName().toString()));
        if (c.showSaveDialog(this) == JFileChooser.APPROVE_OPTION) {
            final Path to = c.getSelectedFile().toPath();
            if (Files.exists(to) && JOptionPane.showConfirmDialog(this, to.getFileName() + " exists already. Replace it?", "Sedit", JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE)
                != JOptionPane.YES_OPTION) {
                return;
            }
            final String no = TexRun.keep(s.result.pdf(), to);
            say(no == null ? to.getFileName() + " is written." : no);
        }
    }

    private SphereCreo.Ribbon ribbon() {
        final SphereCreo.Ribbon r = new SphereCreo.Ribbon(() -> (now == null ? "" : now.name + (now.dirty() ? " *" : "") + "  (Active)  -  ") + "Sedit");
        r.onFile((c, box) -> fileMenu().show(c, box.x, box.y + box.height));
        r.quick(new Button(Size.ICON, Icons.file(16, "new"), "New", "A new document (Ctrl+N)", () -> templates().show(r, 4, 28)));
        r.quick(new Button(Size.ICON, Icons.file(16, "open"), "Open", "Open a text or a PDF (Ctrl+O)", this::openDialog));
        r.quick(new Button(Size.ICON, Icons.file(16, "save"), "Save", "Save the text (Ctrl+S)", () -> save(now)));
        r.quick(new Button(Size.ICON, Icons.undo(16, false), "Undo", "Undo (Ctrl+Z)", () -> back(true)));
        r.quick(new Button(Size.ICON, Icons.undo(16, true), "Redo", "Redo (Ctrl+Y)", () -> back(false)));
        r.quick(new Button(Size.ICON, Icons.zoom(16, 0), "Find", "Find a command, a symbol, a formula, a section (Ctrl+Q)", this::findCommand));
        r.quick(new Button(Size.ICON, SeditIcons.of(16, "typeset"), "Typeset", "Set the pages and write the PDF beside the document (Ctrl+Enter)", () -> typeset(false, null)));

        home(r.tab(tabNow = "Home"));
        insertTab(r.tab(tabNow = "Insert"));
        mathTab(r.tab(tabNow = "Math"));
        review(r.tab(tabNow = "Review"));
        typesetTab(r.tab(tabNow = "Typeset"));
        viewTab(r.tab(tabNow = "View"));
        r.select("Home");
        return r;
    }

    private void back(boolean undoing) {
        if (now != null) {
            now.back(undoing);
            now.pane.requestFocusInWindow();
        }
    }

    private void home(JPanel p) {
        p.add(new Group("Clipboard").add(big(Icons.paste(32), "Paste", "Paste: cells become a table, BibTeX a reference, a picture a figure (Ctrl+V)", () -> doc(d -> d.pane.paste()))).stack(
            small("cut", "Cut", "Cut (Ctrl+X)", () -> doc(d -> d.pane.cut())), small(Icons.copy(16), "Copy", "Copy (Ctrl+C)", () -> doc(d -> d.pane.copy())), small(Icons.paste(16),
                "As it is", "Paste the text of the clipboard without changing anything (Ctrl+Shift+V)", () -> doc(this::pasteRaw))));
        final Group t = new Group("Text");
        t.stack(row(tiny(SeditIcons.of(16, "bold"), "Bold", "Bold (Ctrl+B)", () -> doc(SeditDoc::bold)), tiny(SeditIcons.of(16, "italic"), "Italic", "Italic (Ctrl+I)", () -> doc(
            SeditDoc::italic)), tiny(SeditIcons.of(16, "emph"), "Emphasis", "Emphasis: italic in an upright text, upright in an italic one", () -> wrap("\\emph{", "}", "*", "*", "")),
            tiny(SeditIcons.of(16, "mono"), "Typewriter", "The letters of a typewriter", () -> wrap("\\texttt{", "}", "`", "`", "")), tiny(SeditIcons.of(16, "small"), "Small capitals",
                "Small capitals", () -> wrap("\\textsc{", "}", null, null, ""))), row(tiny(SeditIcons.formula(16, "x^{n}"), "Superscript", "Superscript", () -> raise("^", "sup",
                    "\\textsuperscript{")), tiny(SeditIcons.formula(16, "x_{n}"), "Subscript", "Subscript", () -> raise("_", "sub", "\\textsubscript{")), opens(Size.ICON, Icons.palette(16),
                        "Color", "A color for the text", this::colors), tiny(SeditIcons.of(16, "comment"), "Comment", "Comment the lines out, or back in (Ctrl+/)", () -> doc(
                            d -> EditorActions.toggleLineComment(d.pane)))), row(tiny(SeditIcons.of(16, "quote"), "Quotation", "A quotation on lines of its own", () -> write(
                                "\\begin{quote}\n  #\n\\end{quote}", "> #", true, "")), tiny(SeditIcons.of(16, "center"), "Centered", "Centered lines", () -> write(
                                    "\\begin{center}\n  #\n\\end{center}", null, true, "")), tiny(SeditIcons.of(16, "footnote"), "Footnote", "A footnote", () -> write("\\footnote{#}", "[^1]",
                                        false, ""))));
        p.add(t);
        final Group s = new Group("Structure");
        s.add(opens(Size.LARGE, SeditIcons.of(32, "section"), "Section", "A section, at the level chosen", this::sections));
        s.stack(small("bullets", "Bullets", "A list with bullets", () -> write("\\begin{itemize}\n  \\item #\n\\end{itemize}", "- #", true, "")), small("numbers", "Numbers",
            "A numbered list", () -> write("\\begin{enumerate}\n  \\item #\n\\end{enumerate}", "1. #", true, "")), small("terms", "Terms", "A list of terms, each explained", () -> write(
                "\\begin{description}\n  \\item[#] #\n\\end{description}", "**#**: #", true, "")));
        p.add(s);
        p.add(new Group("Edit").add(big("find", "Find", "Find in the text (Ctrl+F)", () -> doc(d -> d.find.open(false)))).stack(small("find", "Replace", "Find and replace (Ctrl+H)", () -> doc(
            d -> d.find.open(true))), small(Icons.zoom(16, 0), "Commands", "Find a command, a symbol, a formula, a section by a few letters (Ctrl+Q)", this::findCommand), small(Icons.list(16),
                "Line\u2026", "Go to a line (Ctrl+G)", this::goToLine)));
        p.add(new Group("Pages").add(big("typeset", "Typeset", "Set the pages in full and write the PDF beside the document (Ctrl+Enter)", () -> typeset(false, null))).add(liveButton(
            Size.LARGE)));
        p.add(new Group("Quality").add(big("wand", "Next problem", "Go to the next problem of the text (F8); Alt+Enter mends it", () -> nextProblem(1))).stack(small(Icons.check(16),
            "Problems", "All that is wrong, with its remedy", () -> dockAt(0)).on(() -> below != null && below.getBottomComponent() == dock && dock.page() == 0), small("todo", "To do",
                "The lines with % TODO", () -> dockAt(1)).on(() -> below != null && below.getBottomComponent() == dock && dock.page() == 1)));
    }

    private Button liveButton(Size size) {
        return known(new Button(size, SeditIcons.of(size == Size.LARGE ? 32 : 16, "live"), "Live", "The pages follow the writing: LaTeX sets them at each pause, nothing is saved", () -> {
            live = !live;
            EditorState.setFlag("sedit.live", live);
            say(live ? "The pages follow the writing." : "The pages are set on Ctrl+Enter only.");
            typesetLive();
        })).on(() -> live);
    }

    private void raise(String sign, String tag, String command) {
        doc(d -> {
            if (d.mode == Mode.MARKDOWN) {
                d.wrap("<" + tag + ">", "</" + tag + ">");
            } else if (d.math(d.pane.getSelectionStart())) {
                d.insert(sign + "{#}", false);
            } else {
                d.wrap(command, "}");
            }
        });
    }

    private JPopupMenu colors() {
        final JPopupMenu m = new JPopupMenu();
        final Object[][] c = {{"Red", "red", new Color(0xC0392B)}, {"Blue", "blue", new Color(0x2A62C8)}, {"Green", "green!60!black", new Color(0x2E8B57)}, {"Orange", "orange", new Color(
            0xE08A1E)}, {"Purple", "violet", new Color(0x7B4FA3)}, {"Gray", "gray", new Color(0x808080)}};
        for (Object[] k : c) {
            put(m, (String) k[0], Icons.dot(16, (Color) k[2]), () -> wrap("\\textcolor{" + k[1] + "}{", "}", null, null, "xcolor,color"));
        }
        return m;
    }

    private JPopupMenu sections() {
        final JPopupMenu m = new JPopupMenu();
        final boolean md = now != null && now.mode == Mode.MARKDOWN, book = model != null && Set.of("book", "report", "memoir", "scrreprt", "scrbook").contains(model.docClass);
        if (md) {
            for (int k = 1; k <= 4; k++) {
                final String h = "\ue001".repeat(k);
                put(m, "Heading " + k, SeditIcons.of(16, "section"), () -> write("", h + " #", true, ""));
            }
            return m;
        }
        final String[][] s = {{"Chapter", "chapter", "ch:"}, {"Section", "section", "sec:"}, {"Subsection", "subsection", "sec:"}, {"Subsubsection", "subsubsection", "sec:"},
            {"Paragraph", "paragraph", ""}};
        for (String[] k : s) {
            if (!k[1].equals("chapter") || book) {
                put(m, k[0], SeditIcons.of(16, "section"), () -> write("\\" + k[1] + "{#}" + (k[2].isEmpty() ? "" : "\\label{" + k[2] + "#}"), null, true, ""));
            }
        }
        m.addSeparator();
        put(m, "Section without a number", null, () -> write("\\section*{#}", null, true, ""));
        put(m, "Abstract", SeditIcons.of(16, "paper"), () -> write("\\begin{abstract}\n  #\n\\end{abstract}", null, true, ""));
        put(m, "Contents", Icons.list(16), () -> write("\\tableofcontents", null, true, ""));
        put(m, "Appendix", SeditIcons.of(16, "book"), () -> write("\\appendix\n\\section{#}", null, true, ""));
        return m;
    }

    private void insertTab(JPanel p) {
        p.add(new Group("Floats").add(big("figure", "Figure", "Pictures with a caption: chosen, dropped, pasted, or taken from a window of Sphere", () -> figure(List.of()))).add(big("table",
            "Table", "A table, filled as a sheet: cells are pasted from a spreadsheet, a CSV file, an analysis", this::table)).add(big("feynman", "Feynman diagram",
                "The diagrams of a process, worked out and drawn by LaTeX", this::feynman)));
        p.add(new Group("Numbers").add(big("quantity", "Quantity", "A measured value, its errors and its unit, rounded as they should be; with a name it is written once for the whole document",
            () -> doc(d -> quantity(d, d.pane.getSelectionStart(), d.pane.getSelectionEnd())))).stack(small(Icons.relations(16), "Relations", "Numbers that follow from others, their errors propagated",
                () -> {
                    paneLeft(true);
                    navigator.show("Quantities and relations");
                }), small(Icons.regenerate(16), "Regenerate", "Work out again every number that follows from others", this::regenerateAll)));
        p.add(new Group("References").add(big("reference", "Reference", "Refer to an equation, a figure, a section: chosen from those of the document", this::refer)).add(big("cite", "Citation",
            "Cite: from the references of the document, or found on INSPIRE", () -> {
                paneLeft(true);
                navigator.show("References");
            })).stack(small("label", "Label", "Give a name to what the caret is in", this::label), small("link", "Link", "A link to an address", () -> write("\\href{#}{#}", "[#](#)", false,
                "hyperref")), small("footnote", "Footnote", "A footnote", () -> write("\\footnote{#}", "[^1]", false, ""))));
        p.add(new Group("Blocks").stack(opens(Size.SMALL, SeditIcons.of(16, "listing"), "Listing", "Code, colored and numbered", this::listings), small("algorithm", "Algorithm",
            "An algorithm, step by step", () -> write("\\begin{algorithm}[htb]\n  \\caption{#}\n  \\label{alg:#}\n  \\begin{algorithmic}[1]\n    \\Require #\n    \\For{#}\n      \\State #\n    \\EndFor\n"
                + "    \\State \\Return #\n  \\end{algorithmic}\n\\end{algorithm}", null, true, "algorithm algpseudocode")), opens(Size.SMALL, SeditIcons.of(16, "theorem"), "Theorem",
                    "Theorems, definitions, proofs", this::theorems)).stack(small("columns", "Columns", "Two columns side by side", () -> write(
                        "\\begin{minipage}[t]{0.48\\textwidth}\n  #\n\\end{minipage}\\hfill\n\\begin{minipage}[t]{0.48\\textwidth}\n  #\n\\end{minipage}", null, true, "")), small("input", "File\u2026",
                            "A part of the document kept in a file of its own", this::inputFile), small("package", "Package\u2026", "Load a package: each says what it is for", this::packages)));
        p.add(new Group("Slides").add(big("slide", "Slide", "A slide after this one", this::slide)).stack(small("bullets", "One by one", "Points that come one after the other", () -> write(
            "\\begin{itemize}[<+->]\n  \\item #\n  \\item #\n\\end{itemize}", null, true, "")), small("columns", "Columns", "Columns of a slide", () -> write(
                "\\begin{columns}[T]\n  \\begin{column}{0.5\\textwidth}\n    #\n  \\end{column}\n  \\begin{column}{0.5\\textwidth}\n    #\n  \\end{column}\n\\end{columns}", null, true, "")), small(
                    "quote", "Block", "A block with its title", () -> write("\\begin{block}{#}\n  #\n\\end{block}", null, true, ""))));
    }

    private void regenerateAll() {
        if (stale()) {
            readNow();
        }
        final List<Edit> e = SeditRelations.regenerate(relations);
        apply(e, e.isEmpty() ? relations.isEmpty() ? "No number of this document has a name yet." : "Every number is what its relation gives." : count(e.size(), "number") + (e.size() == 1
            ? " was" : " were") + " worked out again.");
    }

    private void label() {
        doc(d -> {
            if (stale()) {
                readNow();
            }
            Node n = model == null ? null : model.nodeAt(d.path(), d.pane.getCaretPosition());
            while (n != null && !n.label.isEmpty() && n.parent != null && n.sort != Sort.SECTION) {
                n = n.parent;
            }
            final String kind = n == null ? "sec:" : switch (n.sort) {
                case FIGURE -> "fig:";
                case TABLE -> "tab:";
                case EQUATION -> "eq:";
                case LISTING -> "lst:";
                case ALGORITHM -> "alg:";
                default -> "sec:";
            };
            d.insert("\\label{" + (model == null ? kind + "new" : TexCheck.freeLabel(model, kind, n == null ? "" : TexModel.clean(n.title))) + "}", false);
        });
    }

    private JPopupMenu listings() {
        final JPopupMenu m = new JPopupMenu();
        for (String[] l : new String[][] {{"C++", "C++", "cpp"}, {"Python", "Python", "python"}, {"Julia", "", "julia"}, {"Java", "Java", "java"}, {"Fortran", "Fortran", "fortran"}, {"Shell",
            "bash", "bash"}, {"Any other", "", ""}}) {
            put(m, l[0], SeditIcons.of(16, "listing"), () -> write("\\begin{lstlisting}[" + (l[1].isEmpty() ? "" : "language=" + l[1] + ",") + "basicstyle=\\small\\ttfamily,caption={#}]\n#\n\\end{lstlisting}",
                "```" + l[2] + "\n#\n```", true, "listings"));
        }
        m.addSeparator();
        put(m, "From a file\u2026", Icons.file(16, "open"), () -> doc(d -> {
            final JFileChooser c = new JFileChooser(folder(d).toFile());
            if (c.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
                write("\\lstinputlisting[basicstyle=\\small\\ttfamily,caption={#}]{" + SeditInsert.relative(model, d, c.getSelectedFile().toPath()) + "}", null, true, "listings");
            }
        }));
        return m;
    }

    private JPopupMenu theorems() {
        final JPopupMenu m = new JPopupMenu();
        for (String k : new String[] {"Theorem", "Lemma", "Proposition", "Corollary", "Definition", "Remark", "Example"}) {
            put(m, k, SeditIcons.of(16, "theorem"), () -> doc(d -> {
                if (stale()) {
                    readNow();
                }
                final String env = k.toLowerCase(Locale.ROOT);
                write("\\begin{" + env + "}\n  #\n\\end{" + env + "}", null, true, "amsthm");
                readNow();
                if (model != null && model.documentAt > 0 && !model.source(model.main).text.contains("\\newtheorem{" + env + "}")) {
                    final int at = model.documentAt;
                    apply(List.of(new Edit(model.main, at, at, "\\newtheorem{" + env + "}{" + k + "}\n")), k + "s are numbered from now on.");
                }
            }));
        }
        put(m, "Proof", SeditIcons.of(16, "theorem"), () -> write("\\begin{proof}\n  #\n\\end{proof}", null, true, "amsthm"));
        return m;
    }

    private void inputFile() {
        doc(d -> {
            final JFileChooser c = new JFileChooser(folder(d).toFile());
            c.setFileFilter(new FileNameExtensionFilter("LaTeX", "tex", "tikz"));
            c.setDialogTitle("A part of the document: one that exists, or a new name");
            if (c.showDialog(this, "Include") == JFileChooser.APPROVE_OPTION) {
                File f = c.getSelectedFile();
                if (!f.getName().contains(".")) {
                    f = new File(f.getPath() + ".tex");
                }
                d.insert("\\input{" + SeditInsert.relative(model, d, f.toPath()).replaceAll("\\.tex$", "") + "}", true);
                open(f.toPath());
            }
        });
    }

    private void packages() {
        doc(d -> {
            if (stale()) {
                readNow();
            }
            final JMenuBar bar = new JMenuBar();
            final JMenu m = new JMenu("Package");
            final Set<String> has = model == null ? Set.of() : model.loaded();
            TexWords.packages().values().forEach(p -> put(m, p.name() + "  -  " + p.what() + (has.contains(p.name()) ? "  (loaded)" : ""), null, () -> need(d, p.name())));
            bar.add(m);
            ActionPalette.show(this, bar);
        });
    }

    private void slide() {
        doc(d -> {
            final String t = d.text();
            final int at = d.pane.getCaretPosition(), end = t.indexOf("\\end{frame}", at), open = t.indexOf("\\begin{frame}", at);
            if (end >= 0 && (open < 0 || end < open)) {
                d.pane.setCaretPosition(Math.min(t.length(), end + "\\end{frame}".length()));
                d.insert("\n\n\\begin{frame}{#}\n  #\n\\end{frame}", false);
            } else {
                d.insert("\\begin{frame}{#}\n  #\n\\end{frame}", true);
            }
            d.pane.requestFocusInWindow();
        });
    }

    private JPopupMenu picked(String open, String close, boolean cells) {
        final JPopupMenu m = new JPopupMenu();
        m.add(new SeditParts.Pick((rows, columns) -> {
            m.setVisible(false);
            final StringBuilder b = new StringBuilder(open).append('\n');
            for (int r = 0; r < rows; r++) {
                b.append("  ").append(cells ? String.join(" & ", java.util.Collections.nCopies(columns, "#")) : "#").append(r + 1 < rows ? " \\\\\n" : "\n");
            }
            math(b.append(close).toString(), "amsmath");
        }));
        return m;
    }

    private JPopupMenu gallery() {
        final JPopupMenu m = new JPopupMenu();
        final SeditParts.Gallery g = new SeditParts.Gallery(u -> {
            m.setVisible(false);
            doc(d -> {
                if (d.math(d.pane.getSelectionStart())) {
                    d.insertMath(u.tex(), u.pkg());
                } else if (d.mode == Mode.MARKDOWN) {
                    d.insert("$$\n" + u.tex() + "\n$$", true);
                } else {
                    if (stale()) {
                        readNow();
                    }
                    d.insert("\\begin{equation}\\label{" + (model == null ? "eq:new" : TexCheck.freeLabel(model, "eq:", u.name())) + "}\n  " + u.tex() + "\n\\end{equation}", true);
                    if (!u.pkg().isEmpty()) {
                        need(d, u.pkg());
                    }
                }
                d.pane.requestFocusInWindow();
            });
        });
        m.add(g);
        SwingUtilities.invokeLater(g.first()::requestFocusInWindow);
        return m;
    }

    private Button f(String tex, String label, String tip, String code, String packages) {
        return tiny(SeditIcons.formula(16, tex), label, tip, () -> math(code, packages));
    }

    private void mathTab(JPanel p) {
        p.add(new Group("Equation").add(big("equation", "Equation", "A numbered equation; inside one: how it stands, where it is broken, its label (Ctrl+Shift+M)", this::equation)).stack(small(
            SeditIcons.formula(16, "f(x)"), "In the line", "A formula within the text (Ctrl+M)", () -> doc(d -> d.insert("$#$", false))), small(SeditIcons.formula(16, "\\begin{aligned}a&=b\\\\&=c\\end{aligned}"), "Aligned",
                "Lines aligned at their signs", () -> write("\\begin{align}\n  # &= # \\\\\n  &= #\n\\end{align}", "$$\n\\begin{aligned}\n# &= # \\\\\n&= #\n\\end{aligned}\n$$", true, "amsmath")), opens(
                    Size.SMALL, SeditIcons.formula(16, "\\begin{cases}a\\\\b\\end{cases}"), "Cases", "One of several lines, under their conditions", () -> picked("\\begin{cases}", "\\end{cases}", false))));
        p.add(new Group("Usual formulas").add(opens(Size.LARGE, SeditIcons.formula(32, "\\frac{S}{\\sqrt{B}}"), "Formulas",
            "Formulas of particle physics and of its statistics, drawn as they are printed", this::gallery)));
        final Group s = new Group("Structures");
        s.add(big(SeditIcons.formula(32, "\\frac{a}{b}"), "Fraction", "A fraction; in a formula, typing a/ makes one too", () -> math("\\frac{#}{#}", "")));
        s.stack(row(f("\\sqrt{x}", "Root", "A square root", "\\sqrt{#}", ""), f("x^{n}", "Exponent", "An exponent", "^{#}", ""), f("x_{i}", "Index", "An index", "_{#}", ""), f("x_{i}^{n}",
            "Index and exponent", "An index and an exponent", "_{#}^{#}", "")), row(f("\\sum", "Sum", "A sum with its bounds", "\\sum_{#}^{#} ", ""), f("\\prod", "Product", "A product with its bounds",
                "\\prod_{#}^{#} ", ""), f("\\int", "Integral", "An integral with its bounds", "\\int_{#}^{#} #\\,\\mathrm{d}#", ""), f("\\oint", "Closed integral", "An integral along a closed line",
                    "\\oint_{#} #\\,\\mathrm{d}#", "")), row(f("\\frac{\\partial f}{\\partial x}", "Partial derivative", "A partial derivative", "\\frac{\\partial #}{\\partial #}", ""), f(
                        "\\frac{df}{dx}", "Derivative", "A derivative", "\\frac{\\mathrm{d} #}{\\mathrm{d} #}", ""), f("\\lim", "Limit", "A limit", "\\lim_{# \\to #} ", ""), f("\\binom{n}{k}",
                            "Binomial", "A binomial coefficient", "\\binom{#}{#}", "amsmath")));
        s.add(opens(Size.LARGE, SeditIcons.formula(32, "\\begin{pmatrix}a&b\\\\c&d\\end{pmatrix}"), "Matrix", "A matrix, its size chosen with the mouse", () -> picked("\\begin{pmatrix}",
            "\\end{pmatrix}", true)));
        p.add(s);
        final Group b = new Group("Brackets and accents");
        b.stack(row(f("(x)", "Round brackets", "Brackets that grow with what they hold", "\\left( # \\right)", ""), f("[x]", "Square brackets", "Square brackets that grow", "\\left[ # \\right]", ""),
            f("\\{x\\}", "Braces", "Braces that grow", "\\left\\{ # \\right\\}", ""), f("|x|", "Absolute value", "Bars that grow", "\\left| # \\right|", "")), row(f("\\bar{x}", "Bar", "A bar, as for an antiparticle",
                "\\bar{#}", ""), f("\\hat{x}", "Hat", "A hat, as for an estimate", "\\hat{#}", ""), f("\\vec{x}", "Vector", "An arrow, as for a vector", "\\vec{#}", ""), f("\\tilde{x}", "Tilde", "A tilde",
                    "\\tilde{#}", "")), row(f("\\mathbf{x}", "Bold", "Bold signs, Greek letters too", "\\boldsymbol{#}", "amsmath"), f("\\mathrm{x}", "Upright", "Upright letters, as for a name or a unit",
                        "\\mathrm{#}", ""), f("\\overline{xy}", "Line above", "A line above several signs", "\\overline{#}", ""), f("\\underbrace{x}", "Brace below", "A brace below, with its words",
                            "\\underbrace{#}_{\\text{#}}", "amsmath")));
        p.add(b);
        final Group h = new Group("Particle physics");
        h.stack(row(f("\\langle a|b\\rangle", "Bracket", "A bra and a ket", "\\langle # | # \\rangle", ""), f("\\langle a|O|b\\rangle", "Matrix element", "A matrix element", "\\langle # | # | # \\rangle", ""), f(
            "\\slashed{p}", "Slash", "A slashed momentum", "\\slashed{#}", "slashed"), f("\\mathcal{L}", "Script letter", "A script letter: Lagrangian, branching ratio", "\\mathcal{#}", "")), row(f(
                "a\\to b", "Process", "A process: before and after", "# \\to #", ""), f("p_T", "Transverse momentum", "The transverse momentum", "p_{\\mathrm{T}}", ""), f("\\sqrt{s}", "Energy",
                    "The energy in the center of mass", "\\sqrt{s} = #~\\mathrm{TeV}", ""), f("\\Delta R", "Distance", "The distance in the (\u03b7, \u03c6) plane", "\\Delta R", "")), row(opens(Size.ICON,
                        SeditIcons.text(16, "GeV", java.awt.Font.PLAIN, null), "Units", "A unit, upright and kept with its number", this::units), tiny(SeditIcons.of(16, "feynman"), "Feynman diagram",
                            "The diagrams of a process", this::feynman)));
        p.add(h);
        p.add(new Group("Symbols").add(big(SeditIcons.text(32, "\u03a9", java.awt.Font.PLAIN, null), "Symbols", "All the symbols, found by name or drawn with the mouse", () -> {
            paneLeft(true);
            navigator.show("Symbols");
        })));
    }

    private JPopupMenu units() {
        final JPopupMenu m = new JPopupMenu();
        for (String u : new String[] {"GeV", "TeV", "MeV", "keV", "eV", "GeV/c^{2}", "fb^{-1}", "pb", "fb", "mm", "\\mu m", "ns", "ps", "MHz", "T", "rad"}) {
            final String tex = u.replace("\\mu m", "\\mu\\mathrm{m}");
            put(m, u.replace("\\mu ", "\u03bc").replace("^{-1}", "\u207b\u00b9").replace("^{2}", "\u00b2"), null, () -> math(u.startsWith("\\mu") ? "~" + tex : "~\\mathrm{" + tex.replaceAll("\\^\\{([^}]*)\\}$",
                "}^{$1") + "}", ""));
        }
        return m;
    }

    private void review(JPanel p) {
        p.add(new Group("Problems").add(big(Icons.check(32), "Problems", "All that is wrong, with its remedy", () -> dockAt(0)).on(() -> below != null && below.getBottomComponent() == dock && dock.page()
            == 0)).stack(small("down", "Next", "The next problem (F8)", () -> nextProblem(1)), small("up", "Previous", "The one before (Shift+F8)", () -> nextProblem(-1)), opens(Size.SMALL, SeditIcons.of(16,
                "wand"), "Mend all", "Mends at once all the problems of a kind", this::mendMenu)).add(opens(Size.LARGE, SeditIcons.of(32, "gear"), "Rules", "What is looked for, rule by rule", this::rules)));
        p.add(new Group("Numbers").add(known(new Button(Size.LARGE, Icons.regenerate(32), "Regenerate", "Works out again the numbers that follow from others", this::regenerateAll))).stack(small(
            Icons.relations(16), "As I write", "Numbers are worked out again as soon as those they follow from change", () -> {
                regenerate = !regenerate;
                EditorState.setFlag("sedit.regenerate", regenerate);
            }).on(() -> regenerate), small("quantity", "Round", "Gives every number the figures its error allows", () -> fixAll("round"))));
        p.add(new Group("Document").stack(small("todo", "To do", "The lines with % TODO and \\todo{...}", () -> dockAt(1)), small("words", "Count", "Words, equations, figures, references", this::counted), small(
            "label", "Unused labels", "Goes to a label nothing refers to", this::unusedLabel)));
        p.add(new Group("Bibliography").add(big("references", "Check references", "Asks INSPIRE where the papers cited from arXiv were published since, "
            + "and their DOI; twice-cited papers, missing fields and capitals the style lowers are checked as you write", this::bibCheck)));
        p.add(new Group("Notation").add(big(SeditIcons.formula(32, "x_i"), "Notation", "Every symbol of the formulas, with what the text says it is: drawn, "
            + "counted, never explained", () -> {
                paneLeft(true);
                navigator.show("Notation");
            })).stack(small(Icons.list(16), "List of symbols", "Writes the list of symbols at the caret, each with its meaning; Tab goes to those left to "
                + "explain", this::symbolList), small("wand", "One way", "Writes each symbol the way it is written most: p_T everywhere, or p_{\\mathrm{T}}",
                    () -> fixAll("spelling"))));
        p.add(new Group("Lines").stack(small(Icons.list(16), "Sort", "Puts the lines chosen in order", () -> doc(d -> EditorActions.sortLines(d.pane, false))), small("cut", "Trim",
            "Takes away the spaces at the ends of lines", () -> doc(d -> EditorActions.trimTrailingWhitespace(d.pane))), small("comment", "Comment", "Comments the lines chosen out, or back in (Ctrl+/)",
                () -> doc(d -> EditorActions.toggleLineComment(d.pane)))));
    }

    /** Asks INSPIRE what it knows of the references cited; its answers come back as problems of the references, each with its remedy. */
    private void bibCheck() {
        if (now == null) {
            say("Open a document first.");
            return;
        }
        if (stale()) {
            readNow();
        }
        if (model == null || model.entries.isEmpty()) {
            say("This document has no references yet.");
            return;
        }
        say("Asking inspirehep.net about " + count(model.entries.size(), "reference") + "…");
        BibDoctor.ask(model).whenComplete((words, x) -> SwingUtilities.invokeLater(() -> {
            say(x == null ? words : "INSPIRE did not answer: " + (x.getCause() == null ? x : x.getCause()).getMessage());
            if (x == null) {
                // the answers are read with the document: they come as problems, each with what mends it
                read();
                dock.page(0);
                below(dock);
            }
        }));
    }

    /** The list of the document's symbols, written at the caret. */
    private void symbolList() {
        doc(d -> {
            if (stale()) {
                readNow();
            }
            if (model == null || TexNotation.of(model).isEmpty()) {
                say("The formulas of this document hold no symbol yet.");
                return;
            }
            d.insert(TexNotation.list(model, d.mode == Mode.MARKDOWN), true);
            d.pane.requestFocusInWindow();
            say("The list of symbols is written: Tab goes to each meaning left to write.");
        });
    }

    private void unusedLabel() {
        if (model == null || made != null) {
            return;
        }
        final int at = now.pane.getCaretPosition();
        TexModel.Label first = null;
        for (TexModel.Label l : model.labels) {
            if (model.usesOf(l.name()) == 0) {
                first = first == null ? l : first;
                if (l.file().equals(now.path()) && l.from() > at) {
                    go(l.file(), l.from(), l.to());
                    return;
                }
            }
        }
        if (first == null) {
            say("Every label is used.");
        } else {
            go(first.file(), first.from(), first.to());
        }
    }

    private JPopupMenu mendMenu() {
        final JPopupMenu m = new JPopupMenu();
        final Map<String, Integer> n = new LinkedHashMap<>();
        for (Problem q : problems) {
            if (!q.fixes().isEmpty()) {
                n.merge(q.code(), 1, Integer::sum);
            }
        }
        n.forEach((c, k) -> {
            final String name = TexCheck.RULES.stream().filter(r -> r.code().equals(c)).map(TexCheck.Rule::name).findFirst().orElse(c);
            put(m, name + "   " + k, SeditIcons.of(16, "wand"), () -> fixAll(c));
        });
        if (n.isEmpty()) {
            put(m, "Nothing to mend", null, () -> {
            }).setEnabled(false);
        }
        return m;
    }

    private JPopupMenu rules() {
        final JPopupMenu m = new JPopupMenu();
        final Map<String, JMenu> groups = new LinkedHashMap<>();
        for (TexCheck.Rule r : TexCheck.RULES) {
            final JMenu g = groups.computeIfAbsent(r.group(), k -> {
                final JMenu x = new JMenu(k);
                m.add(x);
                return x;
            });
            final JCheckBoxMenuItem i = new JCheckBoxMenuItem(r.name(), !off.contains(r.code()));
            i.setToolTipText(r.what().isEmpty() ? null : r.what());
            i.addActionListener(e -> rule(r.code(), i.isSelected()));
            g.add(i);
        }
        m.addSeparator();
        put(m, "Look for everything", Icons.check(16), () -> {
            off.clear();
            EditorState.setText("sedit.check.off", "");
            read();
        });
        return m;
    }

    private void typesetTab(JPanel p) {
        p.add(new Group("Pages").add(big("typeset", "Typeset", "Set the pages in full and write the PDF beside the document (Ctrl+Enter)", () -> typeset(false, null))).add(liveButton(Size.LARGE)).stack(
            small("stop", "Stop", "End the run under way", run::stop), small("only", "This section", "Set only the section the caret is in, to see it sooner", this::onlyHere), opens(Size.SMALL, SeditIcons.of(16,
                "gear"), "Engine", "Which LaTeX sets the pages", this::engines)));
        p.add(new Group("Between text and pages").add(big("topdf", "Show in pages", "Shows where the line being written is printed (F7); a double click on a word of the pages comes back", () -> doc(d -> toPdf(d, d.pane
            .getCaretPosition())))).stack(small("live", "Follow", "The pages stay where one is writing", () -> {
                follow = !follow;
                EditorState.setFlag("sedit.follow", follow);
                placed(follow);
            }).on(() -> follow), small("log", "Log", "What LaTeX said", () -> dockAt(2)).on(() -> below != null && below.getBottomComponent() == dock && dock.page() == 2),
            small("topdf", "Changes", "Marks in the pages what was written since the last save, as a pencil on a proof", () -> {
                pencil = !pencil;
                EditorState.setFlag("sedit.pencil", pencil);
                pencil();
                say(pencil ? "The pages mark what was written since the last save." : "The pages mark nothing.");
            }).on(() -> pencil)));
        p.add(new Group("Write").add(big("pdf", "Export PDF", "A copy of the PDF where you want it", this::exportPdf)).stack(small(Icons.file(16, "open"), "Open a PDF\u2026", "Show another PDF beside the text", this::openDialog),
            small("pdf", "Outside", "Open the PDF in the program of this machine", () -> {
                final Path b = beside();
                if (b != null && Files.isRegularFile(b)) {
                    outside(b);
                } else {
                    say("Typeset first (Ctrl+Enter): the PDF is written beside the document.");
                }
            })));
    }

    private void onlyHere() {
        doc(d -> {
            if (stale()) {
                readNow();
            }
            Node n = model == null || made != null ? null : model.nodeAt(d.path(), d.pane.getCaretPosition());
            while (n != null && n.sort != Sort.SECTION) {
                n = n.parent;
            }
            if (n == null) {
                say("The caret is in no section.");
            } else {
                typeset(false, n);
            }
        });
    }

    private JPopupMenu engines() {
        final JPopupMenu m = new JPopupMenu();
        final String c = EditorState.text("sedit.program", "auto");
        for (String[] k : new String[][] {{"auto", "As the document asks"}, {"pdflatex", "pdfLaTeX"}, {"lualatex", "LuaLaTeX"}, {"xelatex", "XeLaTeX"}}) {
            final JRadioButtonMenuItem i = new JRadioButtonMenuItem(k[1] + (k[0].equals("auto") && model != null ? "  (" + program() + ")" : ""), c.equals(k[0]));
            i.setEnabled(k[0].equals("auto") || engine == null || engine.has(k[0]));
            i.addActionListener(e -> {
                EditorState.setText("sedit.program", k[0]);
                typesetLive();
            });
            m.add(i);
        }
        m.addSeparator();
        final JCheckBoxMenuItem s = new JCheckBoxMenuItem("Let documents run programs", EditorState.flag("sedit.shell", false));
        s.setToolTipText("For packages that call others while LaTeX runs (-shell-escape). Only for documents you trust.");
        s.addActionListener(e -> EditorState.setFlag("sedit.shell", s.isSelected()));
        m.add(s);
        put(m, "Look for LaTeX again", Icons.regenerate(16), () -> {
            TexRun.lookAgain();
            engineKnown = false;
            lookForLatex();
        });
        final JMenuItem i = new JMenuItem(engine == null ? engineKnown ? "None was found" : "Looking for it\u2026" : engine.name());
        i.setEnabled(false);
        m.add(i);
        return m;
    }

    private void viewTab(JPanel p) {
        p.add(new Group("Window").add(known(new Button(Size.LARGE, Icons.tree(32), "Navigator", "The tree, the symbols, the references, the relations (F9)", () -> paneLeft(outer.getLeftComponent() == null))).on(
            () -> outer != null && outer.getLeftComponent() != null)).add(known(new Button(Size.LARGE, SeditIcons.of(32, "pdf"), "Pages", "The pages beside the text (F10)", () -> paneRight(inner.getRightComponent()
                == null))).on(() -> inner != null && inner.getRightComponent() != null)).add(known(new Button(Size.LARGE, SeditIcons.of(32, "focus"), "Focus",
                    "Only the paragraph being written is bright, and the text alone is shown", this::focus)).on(() -> alone)));
        p.add(new Group("Text").stack(small(Icons.zoom(16, 1), "Larger", "Larger letters (Ctrl++)", () -> doc(d -> sizes(1))), small(Icons.zoom(16, -1), "Smaller", "Smaller letters (Ctrl+-)", () -> doc(d -> sizes(
            -1))), small("wrap", "Wrap lines", "Long lines go on below", () -> {
                final boolean w = !EditorState.flag("sedit.wrap", true);
                EditorState.setFlag("sedit.wrap", w);
                docs.forEach(d -> d.pane.setWordWrap(w));
            }).on(() -> EditorState.flag("sedit.wrap", true))).stack(small("preview", "Previews", "The formula being written is drawn under its line", () -> {
                SeditAssist.live = !SeditAssist.live;
                EditorState.setFlag("sedit.preview", SeditAssist.live);
                if (now != null) {
                    assists.get(now).moved();
                }
            }).on(() -> SeditAssist.live), small("wand", "Writing helps", "a/ makes a fraction, -> an arrow, \"...\" the quotes of LaTeX; a paste is made ready for the document", () -> {
                SeditDoc.helps = !SeditDoc.helps;
                EditorState.setFlag("sedit.helps", SeditDoc.helps);
            }).on(() -> SeditDoc.helps)));
        p.add(new Group("Pages").stack(small(Icons.fit(16), "Width", "The whole width of the page", () -> shownReader().fit(SpdfReader.Fit.WIDTH)).on(() -> reader != null && shownReader().fit() == SpdfReader.Fit.WIDTH),
            small(SeditIcons.text(16, "T", java.awt.Font.BOLD, null), "Text", "The width of the text, its margins aside", () -> shownReader().fit(SpdfReader.Fit.TEXT)).on(() -> reader != null && shownReader().fit() == SpdfReader.Fit.TEXT), small("paper", "Page",
                "A whole page", () -> shownReader().fit(SpdfReader.Fit.PAGE)).on(() -> reader != null && shownReader().fit() == SpdfReader.Fit.PAGE)).stack(small(Icons.zoom(16, 1), "Zoom in", "Larger pages",
                    () -> shownReader().zoom(shownReader().zoom() * 1.15)), small(Icons.zoom(16, -1), "Zoom out", "Smaller pages", () -> shownReader().zoom(shownReader().zoom() / 1.15)), small(Icons.eye(16, true), "Night",
                        "Light letters on dark paper", () -> shownReader().night(!shownReader().night())).on(() -> reader != null && shownReader().night())));
    }

    private SpdfReader shownReader() {
        return pdf == null ? reader : pdf.reader;
    }

    private void sizes(int by) {
        final int n = SeditDoc.points() + by;
        docs.forEach(d -> d.points(n));
    }

    private void focus() {
        alone = !alone;
        docs.forEach(d -> d.alone(alone));
        if (alone) {
            // the pages go first: they are as wide as they were when they come back
            paneRight(false);
            paneLeft(false);
        } else {
            paneLeft(true);
            paneRight(true);
        }
    }

    // ------------------------------------------------------------------
    // Finding anything by a few letters
    // ------------------------------------------------------------------

    /** All that can be done or gone to in one list: the buttons, the formulas, the symbols, the parts of the document. */
    private void findCommand() {
        if (dash != null) {
            dash.accept();
        }
        if (now != null && stale()) {
            readNow();
        }
        ActionPalette.show(this, index());
    }

    JMenuBar index() {
        final JMenuBar bar = new JMenuBar();
        final Map<String, JMenu> menus = new LinkedHashMap<>();
        final Set<String> seen = new LinkedHashSet<>();
        for (Command c : commands) {
            if (seen.add(c.button.label() + c.button.getToolTipText())) {
                put(menus.computeIfAbsent(c.tab, JMenu::new), c.button.label(), null, () -> {
                    ribbon.select(c.tab);
                    SwingUtilities.invokeLater(c.button::doClick);
                });
            }
        }
        if (model != null) {
            final JMenu g = menus.computeIfAbsent("Go to", JMenu::new);
            final List<Node> all = new ArrayList<>(model.root.kids);
            for (int k = 0; k < all.size() && k < 600; k++) {
                final Node n = all.get(k);
                if (n.sort == Sort.SECTION || n.sort == Sort.FIGURE || n.sort == Sort.TABLE || !n.label.isEmpty()) {
                    final String t = TexModel.clean(n.title);
                    put(g, (n.sort == Sort.SECTION ? n.number + " " : n.sort.name().charAt(0) + n.sort.name().substring(1).toLowerCase(Locale.ROOT) + " " + n.number + " ") + TexModel.shorten(t, 60) + (n.label
                        .isEmpty() ? "" : "  [" + n.label + "]"), null, () -> go(n.file, n.start, n.start));
                }
                all.addAll(n.kids);
            }
        }
        final JMenu u = menus.computeIfAbsent("Formula", JMenu::new);
        for (SeditInsert.Usual f : SeditInsert.USUAL) {
            put(u, f.name(), null, () -> write("\\begin{equation}\n  " + f.tex() + "\n\\end{equation}", "$$\n" + f.tex() + "\n$$", true, f.pkg()));
        }
        final JMenu s = menus.computeIfAbsent("Symbol", JMenu::new);
        TexWords.symbols().values().forEach(k -> put(s, k.name() + "  " + k.text(), null, () -> math("\\" + k.name(), k.pkg())));
        final JMenu n = menus.computeIfAbsent("New", JMenu::new);
        SeditNew.ALL.forEach(t -> put(n, t.name(), null, () -> fresh(t)));
        final JMenu o = menus.computeIfAbsent("Open", JMenu::new);
        recent().forEach(q -> put(o, q.getFileName() + "  " + q.getParent(), null, () -> open(q)));
        menus.values().forEach(bar::add);
        return bar;
    }

    // ------------------------------------------------------------------
    // For the tests
    // ------------------------------------------------------------------

    SeditDoc current() {
        return now;
    }

    TexModel model() {
        return model;
    }

    SpdfReader reader() {
        return reader;
    }

    Dash dash() {
        return dash;
    }

    SphereCreo.Ribbon creo() {
        return ribbon;
    }

    Shown pagesOf() {
        return model == null ? null : shown.get(model.main);
    }

    static boolean made(Object shown) {
        return shown instanceof Shown s && s.result.ok();
    }

    List<Problem> problems() {
        return problems;
    }

    /** Runs a button of the ribbon by its name. */
    void press(String label) {
        for (Command c : commands) {
            if (c.button.label().equals(label)) {
                c.button.doClick(0);
                return;
            }
        }
        throw new IllegalArgumentException(label);
    }

    BooleanSupplier idle() {
        return () -> !run.busy() && doing.isEmpty() && !soon.isRunning() && !rest.isRunning();
    }

    String status() {
        return status.getText();
    }

    String state() {
        return "doing='" + doing + "' busy=" + run.busy() + " soon=" + soon.isRunning() + " rest=" + rest.isRunning() + " asked=" + asked + " shown=" + (pagesOf() == null ? "-" : pagesOf().result.passes() + "p live=" + pagesOf().result.request().live()
            + " last=" + pagesOf().result.last() + " " + pagesOf().result.millis() + "ms " + pagesOf().result.trouble()) + " version=" + (now == null ? -1 : now.version()) + " stale=" + stale();
    }

    List<TexLog.Message> heard() {
        return said();
    }

    void page(int k) {
        navigator.show(k);
    }

    Component below() {
        return below.getBottomComponent();
    }
}
