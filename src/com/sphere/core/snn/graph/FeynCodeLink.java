package com.sphere.core.snn.graph;

import com.sphere.core.snn.feynman.FeynCode;
import com.sphere.core.snn.feynman.FeynCodeReader;
import com.sphere.core.snn.feynman.FeynDiagram;
import com.sphere.core.snn.feynman.FeynDiagram.Line;
import com.sphere.core.snn.feynman.FeynDiagram.Vertex;
import com.sphere.core.snn.feynman.FeynMarkup;

import java.awt.Color;
import java.awt.Rectangle;
import java.awt.geom.Rectangle2D;
import java.beans.PropertyChangeListener;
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
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.event.CaretListener;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.text.AbstractDocument;
import javax.swing.text.BadLocationException;
import javax.swing.text.DefaultHighlighter;
import javax.swing.text.Document;
import javax.swing.text.Element;
import javax.swing.text.Highlighter;
import javax.swing.text.JTextComponent;

/**
 * The studio's diagrams in a program of SphereCoder (:scode), one with the studio both ways.
 *
 * <p>The program holds them in a block between two marked comment lines ({@link FeynCode#blockStart}): a function in
 * C++, a list in Python and in Julia, the drawing of a ROOT macro. Only that block is the studio's: the program around
 * it is the hand's, never written over. A diagram changed in the studio is written into the block -- only the
 * characters that differ, so the caret, the scroll and SphereCoder's own undo keep their sense -- and saved when the
 * program had nothing else unsaved. The other way, what the hand types in the block is read after each pause (and what
 * is saved from any editor, when SphereCoder does not hold the file): a vertex moved, a label, a line added, a diagram
 * more; the studio follows, lights what changed, and Ctrl+Z there takes it back. A block that cannot be read is shown
 * where it is wrong (its line lit in SphereCoder, the words in the studio's status bar) and is not written over until it
 * reads again. The caret in the block selects in the studio what it is on; what is selected in the studio is lit in the
 * program. ROOT goes one way: its macro follows the studio, and once changed by hand it is left as the hand made it.
 */
final class FeynCodeLink {

    private static final Highlighter.HighlightPainter SELECTED =
        new DefaultHighlighter.DefaultHighlightPainter(new Color(255, 166, 0, 62));
    private static final Highlighter.HighlightPainter WRONG =
        new DefaultHighlighter.DefaultHighlightPainter(new Color(217, 54, 54, 72));

    private final FeynStudio studio;
    private FeynCode.Language lang;
    private Path file;
    private String name;                   // the block's name: its function or its variable
    private boolean hint;                  // the block says how to draw it (a block put into a program of one's own)
    private String written;                // the block as the studio last wrote it
    private String absorbed;               // the block as the studio last read it
    private boolean diverged;              // ROOT changed by hand: no longer written over
    private boolean lost;                  // the block is no longer in the program
    private FeynCodeReader.ReadException problem;    // the block cannot be read: not written over
    private int problemLine;               // the line of the program it is on, from 1
    private String problemSaid;
    private boolean fromCode;              // a change of the studio that came from the code: not written back
    private boolean writing;               // the studio writing into the editor: its events are not the hand's
    private boolean fromCaret;             // a selection made from the caret: not lit back
    private FeynCodeReader.Located located;
    private String locatedText;            // the block text 'located' was read from
    private com.sphere.ui.SphereCoderFrame frame;
    private JTextComponent area;
    private Document watched;
    private WatchService watch;
    private final List<Object> lit = new ArrayList<>();
    private Object errorLit;
    private final Timer typing = new Timer(380, e -> fromEditor());
    private final Timer push = new Timer(220, e -> toCode(false));
    private final Timer caretPause = new Timer(150, e -> caretMoved());
    private final CaretListener caret = e -> {
        if (!writing) {
            caretPause.restart();
        }
    };
    private final PropertyChangeListener swapped = e -> follow(area == null ? null : area.getDocument());
    private final DocumentListener edits = new DocumentListener() {
        @Override
        public void insertUpdate(DocumentEvent e) {
            typed();
        }

        @Override
        public void removeUpdate(DocumentEvent e) {
            typed();
        }

        @Override
        public void changedUpdate(DocumentEvent e) {
        }
    };

    FeynCodeLink(FeynStudio studio) {
        this.studio = studio;
        typing.setRepeats(false);
        push.setRepeats(false);
        caretPause.setRepeats(false);
    }

    boolean linked() {
        return file != null;
    }

    Path file() {
        return file;
    }

    FeynCode.Language language() {
        return lang;
    }

    /** Something to say: the block is lost, cannot be read, or was changed by hand (ROOT). */
    boolean troubled() {
        return file != null && (lost || problem != null || diverged);
    }

    /** "⇄ :scode · Python · ee_mumu.py", and what is wrong; "" when no program is linked. */
    String state() {
        if (file == null) {
            return "";
        }
        final String base = "⇄ :scode · " + lang.title + " · " + file.getFileName();
        if (lost) {
            return base + " · ⚠ the block \"" + name + "\" is no longer in it";
        }
        if (problem != null) {
            return base + " · ⚠ line " + problemLine + ": " + problem.getMessage();
        }
        if (diverged) {
            return base + " · changed by hand: no longer written over (Write again)";
        }
        return lang == FeynCode.Language.ROOT ? base + " · one way, the macro follows" : base;
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Linked
    // ------------------------------------------------------------------------------------------------------------------

    /**
     * A program's block followed from now on. 'wrote' is the block as the studio has just written it there (a program
     * written, a block put in); null when the program's block is the one to take: the studio reads it now. 'reveal' puts
     * the caret on the block.
     */
    void link(FeynCode.Language language, Path target, String block, String wrote, boolean reveal) {
        detach();
        lang = language;
        file = target.toAbsolutePath().normalize();
        name = block;
        written = wrote;
        absorbed = null;
        diverged = false;
        lost = false;
        problem = null;
        problemSaid = null;
        located = null;
        locatedText = null;
        show();
        watchFile();
        final String text = text();
        final FeynCode.Block b = text == null ? null : find(text);
        if (b == null) {
            lose();
            return;
        }
        hint = hasHint(b.text(text));
        if (reveal && area != null) {
            reveal(b);
        }
        if (wrote == null) {
            fromText(text);
        } else {
            locate(b.text(text));
        }
        studio.codeChanged();
        selectionChanged();
    }

    /** The link undone: the program stays as it is, the studio and it go their own ways. */
    void unlink() {
        if (file == null) {
            return;
        }
        final Path was = file;
        detach();
        file = null;
        studio.codeChanged();
        studio.say("Unlinked from :scode: " + was.getFileName() + " stays as it is", false);
    }

    void close() {
        detach();
        file = null;
    }

    /** SphereCoder brought forward on the program, the caret on the block when it is not already in it. */
    void showProgram() {
        if (file == null) {
            studio.say("No program is linked: Insert › Live program writes one (C++, Python, Julia, ROOT)", true);
            return;
        }
        show();
        final String text = text();
        final FeynCode.Block b = text == null ? null : find(text);
        if (b != null && area != null && (area.getCaretPosition() < b.start() || area.getCaretPosition() > b.end())) {
            reveal(b);
        }
    }

    /** The program saved where SphereCoder holds it, so that the file is what is shown; false when it could not be. */
    boolean saveFile() {
        if (file == null) {
            return false;
        }
        final com.sphere.core.commands.components.editor.CodeTab tab = tab();
        if (tab != null && tab.isModified()) {
            try {
                tab.saveFile();
            } catch (RuntimeException e) {
                studio.say(":scode: " + file.getFileName() + " could not be saved: " + e.getMessage(), true);
                return false;
            }
        }
        return true;
    }

    /** What adopting a program does: take its block, put the studio's in, or take one when it has one (else put one in). */
    static final int TAKE = 0;
    static final int PUT = 1;
    static final int ANY = 2;

    /**
     * A program of one's own made one with the studio. TAKE: the block at the caret (else its only block, else the one
     * chosen) taken into the studio. PUT: the studio's diagrams put in as a block at the caret (where a definition can
     * stand there; the line drawing them at the caret when it is inside a function), with what the block needs included
     * at its head and its library beside it -- unless the caret is in a block, which is then taken. ANY: TAKE when the
     * program has a block, else PUT before its main ('caret' < 0) or at the caret.
     */
    void adopt(Path target, int caret, int mode) {
        final Path p = target.toAbsolutePath().normalize();
        final FeynCode.Language language = com.sphere.core.snn.feynman.FeynCodeInsert.languageOf(p.getFileName().toString());
        if (language == null) {
            studio.say(p.getFileName() + ": not a program the studio writes (C++ .cpp .h, ROOT .C, Python .py, Julia .jl)", true);
            return;
        }
        if (!Files.isRegularFile(p)) {
            studio.say(p + ": no such file. Save the program first (its library goes beside it)", true);
            return;
        }
        detach();
        file = p;                       // provisional: SphereCoder opened on it, its text read from there
        lang = language;
        show();
        final String text = text();
        if (text == null) {
            file = null;
            studio.say(p + " cannot be read", true);
            return;
        }
        final List<FeynCode.Block> all = FeynCode.blocks(text);
        FeynCode.Block b = null;
        if (caret >= 0) {
            for (FeynCode.Block x : all) {
                if (caret >= x.start() && caret <= x.end()) {
                    b = x;
                }
            }
        }
        if (b == null && mode != PUT && !all.isEmpty()) {
            if (all.size() == 1) {
                b = all.get(0);
            } else {
                final String[] names = all.stream().map(FeynCode.Block::name).toArray(String[]::new);
                final Object chosen = javax.swing.JOptionPane.showInputDialog(studio, p.getFileName() + " holds " + names.length
                    + " blocks of diagrams: which one is the studio's?", "Feynman Studio", javax.swing.JOptionPane.QUESTION_MESSAGE,
                    null, names, names[0]);
                if (chosen == null) {
                    file = null;
                    studio.codeChanged();
                    return;
                }
                b = FeynCode.block(text, chosen.toString());
            }
        }
        if (b != null) {
            link(language, p, b.name(), null, caret < 0);
            studio.say("⇄ One with :scode: the block \"" + b.name() + "\" of " + p.getFileName() + " taken into the studio", false);
            return;
        }
        if (mode == TAKE) {
            file = null;
            studio.codeChanged();
            studio.say(p.getFileName() + " holds no block of diagrams: Feynman › Insert the Studio's Diagrams Here puts one in", true);
            return;
        }
        final int at = caret >= 0 ? caret : com.sphere.core.snn.feynman.FeynCodeInsert.defaultPlace(language, text);
        final com.sphere.core.snn.feynman.FeynCodeInsert.Plan plan;
        try {
            plan = com.sphere.core.snn.feynman.FeynCodeInsert.plan(language, text, at, studio.codeDiagrams(), studio.blockName(language),
                studio.drawing().momenta());
        } catch (RuntimeException e) {
            file = null;
            studio.say("The diagrams could not be written in " + language.title + ": " + e.getMessage(), true);
            return;
        }
        if (!apply(text, plan)) {
            file = null;
            studio.codeChanged();
            return;
        }
        final String lib = FeynStudio.libraryFile(language);
        if (lib != null && !Files.exists(p.resolveSibling(lib))) {
            try {
                Files.writeString(p.resolveSibling(lib), FeynCode.library(lib), StandardCharsets.UTF_8);
                studio.say(lib + " written beside " + p.getFileName() + " (the block's library)", false);
            } catch (IOException | RuntimeException e) {
                studio.say(lib + " could not be written beside the program: " + e.getMessage(), true);
            }
        }
        link(language, p, plan.name(), plan.block(), false);
        studio.say("⇄ One with :scode, " + p.getFileName() + ": " + String.join("; ", plan.said())
            + (plan.call() == null ? ". The line drawing them, where they are to be drawn: "
            + com.sphere.core.snn.feynman.FeynCodeInsert.call(language, plan.name()) : ""), false);
    }

    /** The edits of a block put in, made in the editor (saved when nothing else was unsaved), else on disk. */
    private boolean apply(String text, com.sphere.core.snn.feynman.FeynCodeInsert.Plan plan) {
        final com.sphere.core.commands.components.editor.CodeTab tab = tab();
        if (tab != null && area != null && tab.getEditorArea() == area) {
            final boolean wasSaved = !tab.isModified();
            final Document d = area.getDocument();
            writing = true;
            try {
                for (com.sphere.core.snn.feynman.FeynCodeInsert.Edit e : plan.edits()) {
                    if (d instanceof AbstractDocument ad) {
                        ad.replace(e.offset(), e.length(), e.text(), null);
                    } else {
                        if (e.length() > 0) {
                            d.remove(e.offset(), e.length());
                        }
                        d.insertString(e.offset(), e.text(), null);
                    }
                }
            } catch (BadLocationException e) {
                studio.say("The block could not be put into the editor: " + e.getMessage(), true);
                return false;
            } finally {
                writing = false;
            }
            if (wasSaved) {
                try {
                    tab.saveFile();
                } catch (RuntimeException e) {
                    studio.say(file.getFileName() + " could not be saved: " + e.getMessage(), true);
                }
            }
            return true;
        }
        try {
            final String raw = Files.readString(file, StandardCharsets.UTF_8);
            final String eol = raw.contains("\r\n") ? "\r\n" : "\n";
            Files.writeString(file, plan.apply(text).replace("\n", eol), StandardCharsets.UTF_8);
            return true;
        } catch (IOException | RuntimeException e) {
            studio.say(file + " could not be written: " + e.getMessage(), true);
            return false;
        }
    }

    static boolean hasHint(String block) {
        final List<String> lines = block.lines().limit(3).toList();
        return lines.size() > 1 && (lines.get(1).stripLeading().startsWith("//") || lines.get(1).stripLeading().startsWith("#"))
            && lines.get(1).contains("save_all(");
    }

    /** SphereCoder on the file: Sphere's own editor window, or one of its own when Sphere has none. */
    private void show() {
        final java.io.File f = file.toFile();
        com.sphere.ui.SphereCoderFrame fr = null;
        try {
            fr = com.sphere.Sphere.editorWindow();
        } catch (RuntimeException | LinkageError e) {
            // the studio runs without Sphere's main window
        }
        try {
            if (fr != null) {
                fr.openFileInternally(f);
                if ((fr.getExtendedState() & java.awt.Frame.ICONIFIED) != 0) {
                    fr.setExtendedState(fr.getExtendedState() & ~java.awt.Frame.ICONIFIED);
                }
                fr.setVisible(true);
                fr.toFront();
            } else {
                fr = com.sphere.ui.WindowManager.showFileInEditor(f);
            }
        } catch (RuntimeException | LinkageError e) {
            studio.say("SphereCoder could not open " + f + ": " + e.getMessage(), true);
        }
        frame = fr;
        attach();
    }

    private void reveal(FeynCode.Block b) {
        try {
            final Element root = area.getDocument().getDefaultRootElement();
            final int line = Math.min(root.getElementCount() - 1, root.getElementIndex(b.start()) + 1);
            area.setCaretPosition(Math.min(area.getDocument().getLength(), root.getElement(line).getStartOffset()));
            final Rectangle2D top = area.modelToView2D(b.start());
            if (top != null) {
                area.scrollRectToVisible(new Rectangle(0, (int) top.getY() - 40, 1, Math.max(200, area.getVisibleRect().height - 80)));
            }
        } catch (BadLocationException | RuntimeException ignored) {
            // shown where it is
        }
    }

    private com.sphere.core.commands.components.editor.CodeTab tab() {
        if (frame == null || file == null) {
            return null;
        }
        try {
            return frame.getEditor().findTabForFile(file.toFile());
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** The editor's text of the file, followed as it is typed (the tab found again: it may have been closed, opened again). */
    private void attach() {
        final com.sphere.core.commands.components.editor.CodeTab tab = tab();
        final JTextComponent a = tab == null ? null : tab.getEditorArea();
        if (a != area) {
            if (area != null) {
                area.removePropertyChangeListener("document", swapped);
                area.removeCaretListener(caret);
                unlight();
                unlightError();
            }
            area = a;
            if (area != null) {
                area.addPropertyChangeListener("document", swapped);
                area.addCaretListener(caret);
            }
        }
        follow(area == null ? null : area.getDocument());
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
        caretPause.stop();
        if (watched != null) {
            watched.removeDocumentListener(edits);
            watched = null;
        }
        if (area != null) {
            area.removePropertyChangeListener("document", swapped);
            area.removeCaretListener(caret);
            unlight();
            unlightError();
            area = null;
        }
        if (watch != null) {
            try {
                watch.close();
            } catch (IOException ignored) {
                // closed
            }
            watch = null;
        }
    }

    /** The program's text, its line breaks '\n': the editor's when SphereCoder holds the file, else the file's. */
    private String text() {
        attach();
        if (area != null) {
            return area.getText();
        }
        try {
            return Files.readString(file, StandardCharsets.UTF_8).replace("\r\n", "\n");
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /** The block in a text: by its name, else the program's only block (renamed by hand: followed under its new name). */
    private FeynCode.Block find(String text) {
        FeynCode.Block b = FeynCode.block(text, name);
        if (b == null) {
            final List<FeynCode.Block> all = FeynCode.blocks(text);
            if (all.size() == 1) {
                b = all.get(0);
                if (!b.name().equals(name)) {
                    studio.say(":scode: the block is now named \"" + b.name() + "\": followed under that name", false);
                    name = b.name();
                }
            }
        }
        return b;
    }

    private void lose() {
        if (!lost) {
            lost = true;
            studio.say("⚠ :scode: the block \"" + name + "\" is no longer in " + file.getFileName() + ". Put it back (SphereCoder:"
                + " Feynman › Insert the diagrams here), or Unlink", true);
        }
        studio.codeChanged();
    }

    private void diverge() {
        if (!diverged) {
            diverged = true;
            studio.say("The ROOT macro's diagrams were changed by hand: they are left as they are. Change them in the studio and"
                + " 'Write again' (Insert) to have the macro follow again", false);
        }
        studio.codeChanged();
    }

    // ------------------------------------------------------------------------------------------------------------------
    // The studio into the code
    // ------------------------------------------------------------------------------------------------------------------

    /** The studio changed: the block follows, once for a burst of changes. */
    void studioChanged() {
        if (file != null && !fromCode) {
            push.restart();
        }
    }

    /**
     * The block written again from the studio, only what differs replaced. Not over a block the hand changed and the
     * studio could not read, nor over ROOT changed by hand -- unless 'force' (Write again).
     */
    void toCode(boolean force) {
        if (file == null) {
            return;
        }
        if ((diverged || problem != null) && !force) {
            return;
        }
        final String text = text();
        if (text == null) {
            studio.say(":scode: " + file + " cannot be read", true);
            return;
        }
        final FeynCode.Block b = find(text);
        if (b == null) {
            lose();
            return;
        }
        lost = false;
        final String now = b.text(text);
        if (!force && !now.equals(written) && !now.equals(absorbed)) {
            // the hand changed the block and the pause after it has not come yet: its change is read first
            if (lang == FeynCode.Language.ROOT) {
                diverge();
            } else {
                fromText(text);
            }
            return;
        }
        final String block;
        try {
            block = FeynCode.block(lang, studio.codeDiagrams(), name, studio.drawing().momenta(), hint);
        } catch (RuntimeException e) {
            studio.say(":scode: the diagrams could not be written in " + lang.title + ": " + e.getMessage(), true);
            return;
        }
        written = block;
        if (!block.equals(now)) {
            if (!put(text, b, block)) {
                return;
            }
        }
        diverged = false;
        if (problem != null) {
            problem = null;
            problemSaid = null;
            unlightError();
        }
        locate(block);
        studio.codeChanged();
        selectionChanged();
        if (force) {
            studio.say("✓ The block \"" + name + "\" of " + file.getFileName() + " written again from the studio", false);
        }
    }

    /** The block put in the place of the old one: in the editor (saved when nothing else was unsaved), else on disk. */
    private boolean put(String text, FeynCode.Block b, String block) {
        final com.sphere.core.commands.components.editor.CodeTab tab = tab();
        if (tab != null && tab.getEditorArea() == area && area != null) {
            final String old = b.text(text);
            int pre = 0;
            final int max = Math.min(old.length(), block.length());
            while (pre < max && old.charAt(pre) == block.charAt(pre)) {
                pre++;
            }
            int suf = 0;
            while (suf < max - pre && old.charAt(old.length() - 1 - suf) == block.charAt(block.length() - 1 - suf)) {
                suf++;
            }
            final boolean wasSaved = !tab.isModified();
            final Document d = area.getDocument();
            final int at = b.start() + pre;
            final int len = old.length() - pre - suf;
            final String with = block.substring(pre, block.length() - suf);
            writing = true;
            try {
                if (d instanceof AbstractDocument ad) {
                    ad.replace(at, len, with, null);
                } else {
                    d.remove(at, len);
                    d.insertString(at, with, null);
                }
            } catch (BadLocationException e) {
                studio.say(":scode: the block could not be written into the editor: " + e.getMessage(), true);
                return false;
            } finally {
                writing = false;
            }
            if (wasSaved) {
                try {
                    tab.saveFile();
                } catch (RuntimeException e) {
                    studio.say(":scode: " + file.getFileName() + " could not be saved: " + e.getMessage(), true);
                }
            }
            return true;
        }
        try {
            final String raw = Files.readString(file, StandardCharsets.UTF_8);
            final String eol = raw.contains("\r\n") ? "\r\n" : "\n";
            final String norm = raw.replace("\r\n", "\n");
            final FeynCode.Block here = find(norm);
            if (here == null) {
                lose();
                return false;
            }
            Files.writeString(file, FeynCode.replace(norm, here, block).replace("\n", eol), StandardCharsets.UTF_8);
            return true;
        } catch (IOException | RuntimeException e) {
            studio.say(":scode: " + file + " could not be written: " + e.getMessage(), true);
            return false;
        }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // The code into the studio
    // ------------------------------------------------------------------------------------------------------------------

    private void typed() {
        if (!writing) {
            typing.restart();
        }
    }

    /** After a pause in typing: the editor's text, saved or not, read into the studio. */
    private void fromEditor() {
        if (area == null || file == null) {
            return;
        }
        fromText(area.getText());
    }

    /** The file saved by another editor (SphereCoder's own are read as they are typed): read into the studio too. */
    private void watchFile() {
        try {
            watch = FileSystems.getDefault().newWatchService();
            file.getParent().register(watch, StandardWatchEventKinds.ENTRY_MODIFY, StandardWatchEventKinds.ENTRY_CREATE);
        } catch (IOException | RuntimeException e) {
            watch = null;
            return;
        }
        final WatchService w = watch;
        final Path fileName = file.getFileName();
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
                    ours |= fileName.equals(ev.context());
                }
                key.reset();
                if (ours) {
                    SwingUtilities.invokeLater(this::fromDisk);
                }
            }
        }, "sphere-feynman-code-watch");
        t.setDaemon(true);
        t.start();
    }

    private void fromDisk() {
        if (file == null) {
            return;
        }
        attach();
        if (area != null) {
            return;                   // SphereCoder holds the file: its text is the one read, as it is typed
        }
        try {
            fromText(Files.readString(file, StandardCharsets.UTF_8).replace("\r\n", "\n"));
        } catch (IOException e) {
            // being written: the next event reads it
        }
    }

    /** A program's text: its block, when the hand changed it, read into the studio (or what is wrong in it said). */
    private void fromText(String text) {
        final FeynCode.Block b = find(text);
        if (b == null) {
            lose();
            return;
        }
        if (lost) {
            lost = false;
            studio.codeChanged();
        }
        final String now = b.text(text);
        if (now.equals(written) || now.equals(absorbed)) {
            if (problem != null) {                 // back to a text read: nothing is wrong any more
                problem = null;
                problemSaid = null;
                unlightError();
                studio.codeChanged();
            }
            return;
        }
        if (lang == FeynCode.Language.ROOT) {
            diverge();
            return;
        }
        final List<FeynDiagram> before = studio.codeDiagrams();
        final FeynCodeReader.Located r;
        try {
            r = FeynCodeReader.locate(lang, now, name, before);
        } catch (FeynCodeReader.ReadException e) {
            problem = e;
            problemLine = lineOf(text, b.start()) + e.line;
            lightError(b, e.line);
            final String said = "line " + problemLine + ": " + e.getMessage();
            if (!said.equals(problemSaid)) {
                problemSaid = said;
                studio.say("⚠ :scode, " + file.getFileName() + " " + said + " (the studio waits for it to read again)", false);
            }
            studio.codeChanged();
            return;
        } catch (RuntimeException e) {
            problem = new FeynCodeReader.ReadException(String.valueOf(e.getMessage()), 1);
            problemLine = lineOf(text, b.start()) + 1;
            studio.codeChanged();
            return;
        }
        problem = null;
        problemSaid = null;
        unlightError();
        absorbed = now;
        located = r;
        locatedText = now;
        final Changes c = changes(before, r.diagrams());
        fromCode = true;
        try {
            studio.takeFromCode(r.diagrams(), c.show() >= 0 ? c.show() : studio.shownIndex(), c.lit(),
                c.said().isEmpty() ? "the block read again (nothing the studio draws changed)" : c.text());
        } finally {
            fromCode = false;
        }
        studio.codeChanged();
    }

    /** The line of a text an offset is on, from 0. */
    private static int lineOf(String text, int offset) {
        int n = 0;
        for (int i = 0; i < Math.min(offset, text.length()); i++) {
            if (text.charAt(i) == '\n') {
                n++;
            }
        }
        return n;
    }

    private void lightError(FeynCode.Block b, int line) {
        unlightError();
        if (area == null) {
            return;
        }
        try {
            final Element root = area.getDocument().getDefaultRootElement();
            final int first = root.getElementIndex(b.start());
            final Element e = root.getElement(Math.max(0, Math.min(root.getElementCount() - 1, first + line - 1)));
            errorLit = area.getHighlighter().addHighlight(e.getStartOffset(), Math.max(e.getStartOffset(), e.getEndOffset() - 1), WRONG);
        } catch (BadLocationException | RuntimeException ignored) {
            // the text changed meanwhile
        }
    }

    private void unlightError() {
        if (errorLit != null && area != null) {
            area.getHighlighter().removeHighlight(errorLit);
        }
        errorLit = null;
    }

    // ------------------------------------------------------------------------------------------------------------------
    // What changed, in words
    // ------------------------------------------------------------------------------------------------------------------

    /** What the code changed, said; the first diagram it changed (-1: none), and what to light in it. */
    record Changes(List<String> said, int show, Set<String> lit) {
        String text() {
            final int keep = 4;
            final List<String> head = said.size() <= keep ? said : said.subList(0, keep);
            return String.join("; ", head) + (said.size() > keep ? "; and " + (said.size() - keep) + " more" : "");
        }
    }

    static Changes changes(List<FeynDiagram> a, List<FeynDiagram> b) {
        final List<String> said = new ArrayList<>();
        int show = -1;
        final Set<String> lit = new LinkedHashSet<>();
        if (b.size() > a.size()) {
            said.add((b.size() - a.size() == 1 ? "a diagram" : (b.size() - a.size()) + " diagrams") + " added");
            show = a.size();
        } else if (b.size() < a.size()) {
            said.add((a.size() - b.size() == 1 ? "a diagram" : (a.size() - b.size()) + " diagrams") + " taken out");
        }
        for (int k = 0; k < Math.min(a.size(), b.size()); k++) {
            final FeynDiagram x = a.get(k);
            final FeynDiagram y = b.get(k);
            final List<String> here = new ArrayList<>();
            final Set<String> ids = new LinkedHashSet<>();
            if (!Objects.equals(x.title, y.title)) {
                here.add("its title \"" + FeynMarkup.toPlain(y.title) + "\"");
            }
            for (Vertex v : y.vertices) {
                final Vertex w = x.vertex(v.id);
                if (w == null) {
                    here.add("vertex " + v.id + " added");
                    ids.add(v.id);
                    continue;
                }
                if (Math.abs(w.x - v.x) > 1e-9 || Math.abs(w.y - v.y) > 1e-9) {
                    here.add(v.id + " moved to (" + num(v.x) + ", " + num(v.y) + ")");
                    ids.add(v.id);
                }
                if (!Objects.equals(w.marker, v.marker)) {
                    here.add(v.id + ": " + v.marker);
                    ids.add(v.id);
                }
                if (!sameTex(w.label, v.label)) {
                    here.add(v.id + " labelled " + plain(v.label));
                    ids.add(v.id);
                }
            }
            for (Vertex w : x.vertices) {
                if (y.vertex(w.id) == null) {
                    here.add("vertex " + w.id + " taken out");
                }
            }
            for (Line l : y.lines) {
                final Line m = x.line(l.id);
                if (m == null) {
                    here.add("a " + l.style.key + " line " + l.from + "–" + l.to + " added" + (plain(l.label).isEmpty() ? "" : " (" + plain(l.label) + ")"));
                    ids.add(l.id);
                    continue;
                }
                final List<String> what = new ArrayList<>();
                if (m.style != l.style) {
                    what.add(m.style.key + " → " + l.style.key);
                }
                if (!m.from.equals(l.from) || !m.to.equals(l.to)) {
                    what.add(l.from + " → " + l.to);
                }
                if (!sameTex(m.label, l.label)) {
                    what.add(plain(m.label).isEmpty() ? "labelled " + plain(l.label) : plain(l.label).isEmpty() ? "no label"
                        : plain(m.label) + " → " + plain(l.label));
                }
                if (Integer.signum(m.arrow) != Integer.signum(l.arrow)) {
                    what.add(l.arrow == 0 ? "no arrow" : "arrow " + (l.arrow > 0 ? "along" : "against"));
                }
                if (Math.abs(m.bend - l.bend) > 1e-9) {
                    what.add("bend " + num(l.bend));
                }
                if (!sameTex(m.momentum, l.momentum) || m.momentumDir != l.momentumDir) {
                    what.add(plain(l.momentum).isEmpty() ? "no momentum" : "momentum " + plain(l.momentum));
                }
                if (m.labelSide != l.labelSide) {
                    what.add("label on the other side");
                }
                if (Math.abs(m.loopAngle - l.loopAngle) > 1e-9) {
                    what.add("loop at " + num(l.loopAngle) + "°");
                }
                if ((m.color & 0xFFFFFF) != (l.color & 0xFFFFFF)) {
                    what.add(String.format(Locale.ROOT, "colour #%06X", l.color & 0xFFFFFF));
                }
                if (!what.isEmpty()) {
                    here.add(l.id + " " + String.join(", ", what));
                    ids.add(l.id);
                }
            }
            for (Line m : x.lines) {
                if (y.line(m.id) == null) {
                    here.add("line " + m.id + " taken out");
                }
            }
            if (!here.isEmpty()) {
                if (show < 0) {
                    show = k;
                }
                said.add((a.size() > 1 || b.size() > 1 ? "diagram " + (k + 1) + ": " : "") + String.join(", ", here));
                if (k == show) {
                    lit.addAll(ids);
                }
            }
        }
        return new Changes(said, show, lit);
    }

    private static boolean sameTex(String a, String b) {
        return FeynMarkup.toTex(a == null ? "" : a).equals(FeynMarkup.toTex(b == null ? "" : b));
    }

    private static String plain(String markup) {
        return markup == null || FeynMarkup.blank(markup) ? "" : FeynMarkup.toPlain(markup).trim();
    }

    private static String num(double v) {
        if (v == Math.rint(v) && Math.abs(v) < 1e9) {
            return Long.toString((long) v);
        }
        return String.format(Locale.ROOT, "%.4g", v).replaceAll("(\\.\\d*?)0+$", "$1").replaceAll("\\.$", "");
    }

    // ------------------------------------------------------------------------------------------------------------------
    // The selection, one with the caret
    // ------------------------------------------------------------------------------------------------------------------

    /** The places of what the block holds, read from the block as the editor shows it (when it is one written or read). */
    private boolean located(String now) {
        if (located != null && now.equals(locatedText)) {
            return true;
        }
        if (!now.equals(written) && !now.equals(absorbed)) {
            return false;
        }
        locate(now);
        return located != null;
    }

    private void locate(String block) {
        try {
            located = FeynCodeReader.locate(lang, block, name, studio.codeDiagrams());
            locatedText = block;
        } catch (FeynCodeReader.ReadException | RuntimeException e) {
            located = null;
            locatedText = null;
        }
    }

    /** What is selected in the studio lit in the program, and brought into view there (the caret is left where it is). */
    void selectionChanged() {
        if (file == null || fromCaret || area == null) {
            return;
        }
        unlight();
        final String text = area.getText();
        final FeynCode.Block b = FeynCode.block(text, name);
        if (b == null || !located(b.text(text))) {
            return;
        }
        final int k = studio.shownIndex();
        Rectangle2D first = null;
        Rectangle2D last = null;
        for (String id : studio.selectedIds()) {
            final FeynCodeReader.Place q = located.of(k, id);
            if (q == null) {
                continue;
            }
            try {
                lit.add(area.getHighlighter().addHighlight(b.start() + q.start(), b.start() + q.end(), SELECTED));
                final Rectangle2D r = area.modelToView2D(b.start() + q.start());
                final Rectangle2D s = area.modelToView2D(b.start() + q.end());
                if (r != null && (first == null || r.getY() < first.getY())) {
                    first = r;
                }
                if (s != null && (last == null || s.getMaxY() > last.getMaxY())) {
                    last = s;
                }
            } catch (BadLocationException ignored) {
                // the text changed meanwhile
            }
        }
        if (first != null) {
            final double bottom = last == null ? first.getMaxY() : last.getMaxY();
            final Rectangle view = area.getVisibleRect();
            if (first.getY() < view.y || bottom > view.y + view.height) {
                area.scrollRectToVisible(new Rectangle(0, (int) first.getY() - 50, 1, (int) (bottom - first.getY()) + 100));
            }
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

    /** The caret put in the block by the hand: the diagram it is in shown in the studio, the vertex or line it is on selected. */
    private void caretMoved() {
        if (area == null || file == null || writing) {
            return;
        }
        final String text = area.getText();
        final FeynCode.Block b = FeynCode.block(text, name);
        if (b == null) {
            return;
        }
        final int at = area.getCaretPosition() - b.start();
        if (at < 0 || at > b.end() - b.start() || !located(b.text(text))) {
            return;
        }
        final FeynCodeReader.Place q = located.at(at);
        if (q == null) {
            return;
        }
        fromCaret = true;
        try {
            studio.showFromCode(q.diagram(), q.id());
        } finally {
            fromCaret = false;
        }
        unlight();
        if (q.id() != null) {
            try {
                lit.add(area.getHighlighter().addHighlight(b.start() + q.start(), b.start() + q.end(), SELECTED));
            } catch (BadLocationException ignored) {
                // the text changed meanwhile
            }
        }
    }
}
