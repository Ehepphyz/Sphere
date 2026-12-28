package com.sphere.core.snn.graph;

import com.sphere.core.commands.components.rootview.Json;
import com.sphere.core.ml.MlLink;
import com.sphere.core.snn.graph.GraphModel.Cell;
import com.sphere.utils.JsonObject;

import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.text.Document;
import javax.swing.text.JTextComponent;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.ClosedWatchServiceException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardWatchEventKinds;
import java.nio.file.WatchEvent;
import java.nio.file.WatchKey;
import java.nio.file.WatchService;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The graph's program in SphereCoder (:scode), one with the graph both ways.
 *
 * <p>Sent there, the program is a file beside the graph (its .sphere folder, code/). What the hand changes in it --
 * typed (read after each pause) or saved, from SphereCoder or any editor -- is read back into the graph by the cortex
 * ('graph absorb'): a parameter, a choice, a condition, an expression, a code cell's code, the events, the seed. Each
 * change is proved before it is kept (the graph changed so is written again and gives the very lines the hand wrote);
 * the cells it changed light up on the graphics area, and Ctrl+Z takes it back. What the graph cannot hold (a library
 * cell's own code, the head of the program) is said with its lines, and the program is then no longer written over
 * until 'Rewrite' asks for it. The other way, a graph changed in the window rewrites the program, reloaded in
 * SphereCoder where the caret stays -- unless the hand has edits not saved there, which are never written over.
 */
final class GraphCodeLink {

    private final GraphWindow window;
    private final ExecutorService exec = Executors.newSingleThreadExecutor(r -> {
        final Thread t = new Thread(r, "sphere-snn-code");
        t.setDaemon(true);
        return t;
    });
    private String lang;
    private Path file;
    private volatile String written;       // the program as last written from the graph
    private volatile String absorbed;      // the text last read into the graph
    private boolean diverged;              // hand edits the graph cannot hold: the program is not written over
    private List<String> untakenSaid = List.of();
    private boolean fromCode;              // a change of the graph that came from the code: not written back
    private boolean busy;
    private String pending;                // a text that came while one was being read: read next
    private JTextComponent area;
    private Document watched;
    private boolean owed;                  // a rewrite put off while the hand had edits not saved: done at the save
    // ---- the cells and the lines, one to the other
    private List<String> lineOwners = List.of();   // the cell each line of ownersText comes from
    private String ownersText;             // the text whose lines lineOwners names
    private boolean fromCaret;             // a selection made from the caret: not sent back to the editor
    private final List<Object> lit = new ArrayList<>();     // the highlights of the lines of the cell selected
    private static final javax.swing.text.Highlighter.HighlightPainter CELL_LINES =
        new javax.swing.text.DefaultHighlighter.DefaultHighlightPainter(new java.awt.Color(122, 75, 166, 70));
    private final Timer caretPause = new Timer(160, e -> caretMoved());
    private final javax.swing.event.CaretListener caret = e -> caretPause.restart();
    private final java.beans.PropertyChangeListener swapped = e -> follow(area == null ? null : area.getDocument());
    private com.sphere.ui.SphereCoderFrame frame;
    private WatchService watch;
    private final Timer typing = new Timer(400, e -> fromEditor());
    private final Timer push = new Timer(450, e -> rewriteFromGraph(false));
    private final DocumentListener edits = new DocumentListener() {
        @Override
        public void insertUpdate(DocumentEvent e) {
            typing.restart();
        }

        @Override
        public void removeUpdate(DocumentEvent e) {
            typing.restart();
        }

        @Override
        public void changedUpdate(DocumentEvent e) {
        }
    };

    GraphCodeLink(GraphWindow window) {
        this.window = window;
        typing.setRepeats(false);
        push.setRepeats(false);
        caretPause.setRepeats(false);
    }

    boolean linked() {
        return file != null;
    }

    boolean diverged() {
        return diverged;
    }

    String language() {
        return lang;
    }

    /** "⇄ :scode, Python" for the status bar, or "" when the program is in no editor. */
    String state() {
        if (file == null) {
            return "";
        }
        return diverged ? "⇄ :scode, " + GraphWindow.languageTitle(lang) + " (" + untakenSaid.size() + " not in the graph)"
            : "⇄ :scode, " + GraphWindow.languageTitle(lang);
    }

    static String extension(String lang) {
        return switch (lang) {
            case "cpp" -> ".cpp";
            case "python" -> ".py";
            default -> ".jl";
        };
    }

    /** The program's file: in the graph's .sphere folder, code/<graph><.cpp|.py|.jl>. */
    private Path fileFor(String language) {
        final Path g = window.canvas().model.file;
        final String base = g.getFileName().toString().replaceFirst("\\.snng$", "");
        return g.resolveSibling(base + ".sphere").resolve("code").resolve(base.replaceAll("\\W", "_") + extension(language));
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Sent to :scode
    // ------------------------------------------------------------------------------------------------------------------

    /** The program in the window's language written, opened in SphereCoder, and followed from now on. */
    void open() {
        if (window.canvas().model.cells.isEmpty()) {
            window.say("An empty graph is no program: add cells first", true);
            return;
        }
        if (!window.saveQuietly()) {
            return;
        }
        final String language = window.language();
        final Path target = fileFor(language);
        final GraphWindow.ProgramAsk ask = window.programAsk(language);
        window.say("Writing " + window.canvas().model.name + " in " + GraphWindow.languageTitle(language) + " for :scode...", false);
        exec.submit(() -> {
            try {
                final String text = generate(ask);
                if (text == null) {
                    return;
                }
                Files.createDirectories(target.getParent());
                Files.writeString(target, text, StandardCharsets.UTF_8);
                SwingUtilities.invokeLater(() -> {
                    detach();
                    lang = language;
                    file = target;
                    written = text;
                    absorbed = null;
                    diverged = false;
                    untakenSaid = List.of();
                    lineOwners = generatedOwners;
                    ownersText = text;
                    show();
                    watchFile();
                    window.statusChanged();
                    window.say("✓ In :scode: " + target.getFileName() + ". Change a value, a condition or a code cell's code there: "
                        + "the graph follows; change the graph: the program follows", false);
                });
            } catch (IOException | RuntimeException e) {
                window.say(":scode: " + e.getMessage(), true);
            }
        });
    }

    private volatile List<String> generatedOwners = List.of();

    /** The program as the graph writes it, in a language (null, said, when it cannot be written). */
    private String generate(GraphWindow.ProgramAsk ask) throws IOException {
        final String language = ask.lang();
        final String json = window.programJson(ask);
        if (json == null) {
            window.say(":scode: the cortex wrote nothing in " + GraphWindow.languageTitle(language), true);
            return null;
        }
        final Object m = Json.parse(json);
        final String text = Json.text(m, "text", "");
        if (text.isEmpty()) {
            window.say(":scode: this graph cannot be written in " + GraphWindow.languageTitle(language) + ": " + Json.text(m, "error", "?"), true);
            return null;
        }
        generatedOwners = owners(Json.list(m, "owners"));
        return text;
    }

    private static List<String> owners(List<?> raw) {
        final List<String> out = new ArrayList<>();
        for (Object o : raw) {
            out.add(o == null ? null : String.valueOf(o));
        }
        return out;
    }

    /** SphereCoder brought forward on the file: Sphere's own editor window, or one of its own when Sphere has none. */
    private void show() {
        final java.io.File f = file.toFile();
        com.sphere.ui.SphereCoderFrame fr = null;
        try {
            fr = com.sphere.Sphere.editorWindow();
        } catch (RuntimeException | LinkageError e) {
            // the window runs without Sphere's main window
        }
        if (fr != null) {
            fr.openFileInternally(f);
            fr.setVisible(true);
        } else {
            fr = com.sphere.ui.WindowManager.showFileInEditor(f);
        }
        frame = fr;
        attach();
    }

    /** The editor's text of the file, followed as it is typed. */
    private void attach() {
        if (frame == null || file == null) {
            return;
        }
        final com.sphere.core.commands.components.editor.CodeTab tab = frame.getEditor().findTabForFile(file.toFile());
        if (tab == null) {
            return;
        }
        final JTextComponent a = tab.getEditorArea();
        if (a != area) {
            if (area != null) {
                area.removePropertyChangeListener("document", swapped);
                area.removeCaretListener(caret);
            }
            area = a;
            area.addPropertyChangeListener("document", swapped);
            area.addCaretListener(caret);
        }
        follow(area.getDocument());
    }

    private void follow(Document d) {
        if (d == watched) {
            return;
        }
        if (watched != null) {
            watched.removeDocumentListener(edits);
        }
        watched = d;
        if (d != null) {
            d.addDocumentListener(edits);
        }
    }

    private void detach() {
        typing.stop();
        push.stop();
        if (watched != null) {
            watched.removeDocumentListener(edits);
            watched = null;
        }
        if (area != null) {
            area.removePropertyChangeListener("document", swapped);
            area.removeCaretListener(caret);
            unlight();
            area = null;
        }
        caretPause.stop();
        if (watch != null) {
            try {
                watch.close();
            } catch (IOException ignored) {
                // closed
            }
            watch = null;
        }
    }

    void close() {
        detach();
        file = null;
        exec.shutdownNow();
    }

    // ------------------------------------------------------------------------------------------------------------------
    // The cells and their lines, one to the other
    // ------------------------------------------------------------------------------------------------------------------

    /** The runs of lines a cell writes in the editor's text, when the text is one whose lines are known: [first, last] each. */
    private List<int[]> linesOf(String cid) {
        final List<int[]> runs = new ArrayList<>();
        if (area == null || ownersText == null || !ownersText.equals(area.getText())) {
            return runs;
        }
        int start = -1;
        for (int i = 0; i <= lineOwners.size(); i++) {
            final boolean mine = i < lineOwners.size() && cid.equals(lineOwners.get(i));
            if (mine && start < 0) {
                start = i;
            } else if (!mine && start >= 0) {
                runs.add(new int[]{start, i - 1});
                start = -1;
            }
        }
        return runs;
    }

    /**
     * A cell selected in the graph: its lines lit in SphereCoder -- only its own, run by run -- and its longest run (its
     * code at each event, more than its declarations) brought into view; the caret is left where it is.
     */
    void cellSelected(Cell c) {
        unlight();
        if (c == null || fromCaret || area == null) {
            return;
        }
        final List<int[]> runs = linesOf(c.id);
        if (runs.isEmpty()) {
            return;
        }
        try {
            final javax.swing.text.Element root = area.getDocument().getDefaultRootElement();
            int[] main = runs.get(0);
            for (int[] r : runs) {
                final int start = root.getElement(r[0]).getStartOffset();
                final int end = root.getElement(Math.min(r[1], root.getElementCount() - 1)).getEndOffset() - 1;
                lit.add(area.getHighlighter().addHighlight(start, Math.max(start, end), CELL_LINES));
                if (r[1] - r[0] >= main[1] - main[0]) {
                    main = r;
                }
            }
            final java.awt.geom.Rectangle2D top = area.modelToView2D(root.getElement(main[0]).getStartOffset());
            final java.awt.geom.Rectangle2D bottom = area.modelToView2D(root.getElement(Math.min(main[1], root.getElementCount() - 1)).getStartOffset());
            if (top != null && bottom != null) {
                area.scrollRectToVisible(new java.awt.Rectangle(0, (int) top.getY() - 60, 1, (int) (bottom.getMaxY() - top.getY()) + 120));
            }
        } catch (javax.swing.text.BadLocationException e) {
            // the text changed meanwhile
        }
    }

    private void unlight() {
        if (area != null) {
            for (Object h : lit) {
                area.getHighlighter().removeHighlight(h);
            }
        }
        lit.clear();
    }

    /** The caret put on a line by the hand: the cell that line comes from selected in the graph, and shown. */
    private void caretMoved() {
        if (area == null || fromCaret || ownersText == null || !ownersText.equals(area.getText())) {
            return;
        }
        final int line = area.getDocument().getDefaultRootElement().getElementIndex(area.getCaretPosition());
        final String cid = line < lineOwners.size() ? lineOwners.get(line) : null;
        final GraphCanvas canvas = window.canvas();
        final Cell c = cid == null ? null : canvas.model.cell(cid);
        if (c == null || canvas.selection.size() == 1 && canvas.selection.contains(c)) {
            return;
        }
        fromCaret = true;
        try {
            canvas.select(c);
            canvas.center(c);
        } finally {
            fromCaret = false;
        }
        unlight();
    }

    // ------------------------------------------------------------------------------------------------------------------
    // The code into the graph
    // ------------------------------------------------------------------------------------------------------------------

    /** After a pause in typing: the editor's text, saved or not, read into the graph. */
    private void fromEditor() {
        if (area == null || file == null) {
            return;
        }
        final String text = area.getText();
        if (text.equals(written) || text.equals(absorbed)) {
            return;
        }
        read(text);
    }

    /** The file saved, from SphereCoder or any editor: read into the graph too. */
    private void watchFile() {
        try {
            watch = FileSystems.getDefault().newWatchService();
            file.getParent().register(watch, StandardWatchEventKinds.ENTRY_MODIFY, StandardWatchEventKinds.ENTRY_CREATE);
        } catch (IOException e) {
            watch = null;
            return;
        }
        final WatchService w = watch;
        final Path name = file.getFileName();
        final Thread t = new Thread(() -> {
            while (true) {
                final WatchKey key;
                try {
                    key = w.take();
                } catch (InterruptedException | ClosedWatchServiceException e) {
                    return;
                }
                boolean ours = false;
                for (WatchEvent<?> ev : key.pollEvents()) {
                    ours |= name.equals(ev.context());
                }
                key.reset();
                if (ours) {
                    SwingUtilities.invokeLater(this::fromDisk);
                }
            }
        }, "sphere-snn-code-watch");
        t.setDaemon(true);
        t.start();
    }

    private void fromDisk() {
        if (file == null) {
            return;
        }
        try {
            final String text = Files.readString(file, StandardCharsets.UTF_8);
            if (!text.equals(written) && !text.equals(absorbed)) {
                read(text);
            } else if (owed && text.equals(absorbed)) {
                rewriteFromGraph(false);      // saved: what was put off while it was typed in is written now
            }
        } catch (IOException e) {
            // being written: the next event reads it
        }
    }

    /** A text read into the graph by the cortex, one at a time: the last that came while one was read is read next. */
    private void read(String text) {
        if (busy) {
            pending = text;
            return;
        }
        busy = true;
        final String language = lang;
        final Path target = file;
        final GraphWindow.ProgramAsk ask = window.programAsk(language);       // the graph as held: nothing written to disk
        exec.submit(() -> {
            String json = null;
            String failure = null;
            try {
                json = window.served("absorb", ask, text);
                if (json == null) {
                    // no cortex kept running there: one started for this read, from the graph saved on disk
                    final boolean[] saved = new boolean[1];
                    SwingUtilities.invokeAndWait(() -> saved[0] = window.saveQuietly());
                    if (saved[0]) {
                        final Path edit = target.resolveSibling("." + target.getFileName() + ".edit");
                        Files.writeString(edit, text, StandardCharsets.UTF_8);
                        final String distro = ask.distro();
                        json = window.cortexJson(List.of("graph", "absorb", ask.path(),
                            distro == null ? edit.toString() : MlLink.wslPath(edit), "--lang", language), distro, 120, line -> { });
                    }
                }
            } catch (IOException | RuntimeException | InterruptedException | java.lang.reflect.InvocationTargetException e) {
                failure = e.getMessage();
            }
            final String got = json;
            final String why = failure;
            SwingUtilities.invokeLater(() -> {
                busy = false;
                if (why != null) {
                    window.say(":scode: the code could not be read: " + why, true);
                } else if (got != null) {
                    taken(text, got);
                }
                if (pending != null) {
                    final String next = pending;
                    pending = null;
                    if (!next.equals(absorbed)) {
                        read(next);
                    }
                }
            });
        });
    }

    /** What the cortex read: the graph changed (one step of the history), its cells lit, what was not taken said. */
    private void taken(String text, String json) {
        final Object root = Json.parse(json);
        if (!(root instanceof Map<?, ?> m)) {
            return;
        }
        if (m.get("error") != null && m.get("graph_text") == null) {
            window.say(":scode: " + m.get("error"), true);
            return;
        }
        absorbed = text;
        final List<Object> changes = Json.list(m, "changes");
        final List<Object> untaken = Json.list(m, "untaken");
        final boolean exact = Boolean.TRUE.equals(m.get("exact")) || Boolean.TRUE.equals(m.get("same"));
        final boolean rewrite = Boolean.TRUE.equals(m.get("rewrite"));
        if (!changes.isEmpty()) {
            final GraphCanvas canvas = window.canvas();
            final GraphModel g = canvas.model;
            g.remember();
            // what the last run left on the cells, and the selection, kept across the graph read again
            final Map<String, Cell> before = new java.util.HashMap<>();
            for (Cell c : g.cells) {
                before.put(c.id, c);
            }
            final Set<String> selected = new LinkedHashSet<>();
            for (Cell c : canvas.selection) {
                selected.add(c.id);
            }
            g.load(Json.text(m, "graph_text", "{}"));
            g.modified = true;
            for (Cell c : g.cells) {
                final Cell was = before.get(c.id);
                if (was != null) {
                    c.result = was.result;
                    c.summary = was.summary;
                    c.error = was.error;
                }
            }
            canvas.selection.clear();
            for (String id : selected) {
                if (g.cell(id) != null) {
                    canvas.selection.add(g.cell(id));
                }
            }
            final Set<String> lit = new LinkedHashSet<>();
            final List<String> said = new ArrayList<>();
            for (Object o : changes) {
                if (o instanceof JsonObject c) {
                    said.add(describe(c));
                    if (c.get("cell") != null) {
                        lit.add(String.valueOf(c.get("cell")));
                    } else if (c.get("wire") != null) {
                        lit.add(GraphModel.cellOf(String.valueOf(c.get("wire")).split(">")[0]));
                    }
                }
            }
            fromCode = true;
            try {
                window.modelChanged();
            } finally {
                fromCode = false;
            }
            canvas.flash(lit);
            window.say("✓ From :scode: " + String.join("; ", said), false);
        }
        diverged = !untaken.isEmpty();
        final List<String> lines = new ArrayList<>();
        for (Object o : untaken) {
            if (o instanceof Map<?, ?> u) {
                final List<Object> at = Json.list(u, "lines");
                lines.add("line" + (at.size() > 1 ? "s " : " ") + joinLines(at) + (u.get("cell") == null ? "" : " (" + u.get("cell") + ")")
                    + ": " + u.get("why"));
            }
        }
        untakenSaid = lines;
        if (diverged) {
            window.say("⚠ :scode: not in the graph -- " + String.join("; ", lines) + ". The program is no longer written over: "
                + "'Rewrite' (Program) writes it again from the graph", true);
        } else if (exact) {
            written = text;             // the editor shows the program the graph writes
            if (m.get("owners") instanceof List<?> o) {
                lineOwners = owners(o);
                ownersText = text;
            }
        } else if (rewrite) {
            // the hand changed a value in one place: the graph writes it everywhere; written so as soon as it is safe
            rewriteFromGraph(false);
        }
        window.statusChanged();
    }

    private static String joinLines(List<Object> at) {
        if (at.isEmpty()) {
            return "?";
        }
        final int a = ((Number) at.get(0)).intValue();
        final int b = ((Number) at.get(at.size() - 1)).intValue();
        return a == b ? String.valueOf(a) : a + "-" + b;
    }

    /** "jets.R 0.4 → 0.6", "hard → hi condition a > 250 → a >= 300", "mine: its event code". */
    private static String describe(Map<String, Object> c) {
        final String what = String.valueOf(c.get("what"));
        if (c.get("wire") != null) {
            return String.valueOf(c.get("wire")).replace(">", " → ") + " " + what + " " + c.get("from") + " → " + c.get("to");
        }
        if (what.endsWith(" code")) {
            return c.get("cell") + ": its " + what;
        }
        return (c.get("cell") != null ? c.get("cell") + "." : "") + what + " " + number(c.get("from")) + " → " + number(c.get("to"));
    }

    private static String number(Object o) {
        if (o instanceof Number n && n.doubleValue() == Math.rint(n.doubleValue()) && Math.abs(n.doubleValue()) < 1e15) {
            return String.valueOf(n.longValue());
        }
        return String.valueOf(o).replace("\n", "⏎");
    }

    // ------------------------------------------------------------------------------------------------------------------
    // The graph into the code
    // ------------------------------------------------------------------------------------------------------------------

    /** The graph changed in the window: the program follows (shortly after, once for a burst of changes). */
    void graphChanged() {
        if (file != null && !fromCode && !diverged) {
            push.restart();
        }
    }

    /**
     * The program written again from the graph and reloaded in SphereCoder, the caret where it was. Edits not saved in
     * SphereCoder are never written over (the graph has them all when they were read exactly: it is written once they
     * are saved); 'force' (the Rewrite button) writes even over what the graph cannot hold.
     */
    void rewriteFromGraph(boolean force) {
        if (file == null) {
            window.say("The program is in no editor yet: ':scode' (Program) sends it there", true);
            return;
        }
        if (diverged && !force) {
            return;
        }
        attach();
        final com.sphere.core.commands.components.editor.CodeTab tab = frame == null ? null : frame.getEditor().findTabForFile(file.toFile());
        if (tab != null && tab.isModified() && !force) {
            owed = true;          // being typed in: written once it is saved (the watcher reads the save, and calls back)
            return;
        }
        owed = false;
        if (!window.saveQuietly()) {
            return;
        }
        final Path target = file;
        final GraphWindow.ProgramAsk ask = window.programAsk(lang);
        exec.submit(() -> {
            try {
                final String text = generate(ask);
                if (text == null || text.equals(written) && !force) {
                    return;
                }
                written = text;
                SwingUtilities.invokeLater(() -> {
                    final com.sphere.core.commands.components.editor.CodeTab t = frame == null ? null : frame.getEditor().findTabForFile(target.toFile());
                    if (t != null && t.isModified() && !force) {
                        owed = true;          // typed in meanwhile: written at the save
                        return;
                    }
                    try {
                        if (t != null) {
                            // put in the editor, the caret where it was, and saved by the editor itself: nothing to ask
                            final JTextComponent a = t.getEditorArea();
                            final int at = a.getCaretPosition();
                            lineOwners = generatedOwners;
                            ownersText = text;
                            fromCaret = true;          // the caret put back is not a hand's move
                            try {
                                a.setText(text);
                                a.setCaretPosition(Math.min(at, a.getDocument().getLength()));
                            } finally {
                                fromCaret = false;
                            }
                            t.saveFile();
                        } else {
                            Files.writeString(target, text, StandardCharsets.UTF_8);
                        }
                    } catch (IOException | RuntimeException e) {
                        window.say(":scode: " + e.getMessage(), true);
                        return;
                    }
                    diverged = false;
                    untakenSaid = List.of();
                    window.statusChanged();
                    if (force) {
                        window.say("✓ The program in :scode written again from the graph", false);
                    }
                });
            } catch (IOException | RuntimeException e) {
                window.say(":scode: " + e.getMessage(), true);
            }
        });
    }
}
