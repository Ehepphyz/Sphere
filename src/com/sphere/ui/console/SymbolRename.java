package com.sphere.ui.console;

import com.sphere.core.commands.components.editor.CodeTab;
import com.sphere.core.cpp.ClangdProject;
import com.sphere.core.cpp.ClangdRename;
import com.sphere.core.cpp.ClangdRename.Change;
import com.sphere.core.cpp.ClangdRename.Plan;
import com.sphere.core.cpp.ClangdSession;
import com.sphere.core.cpp.CppIntellisenseBackend;
import com.sphere.ui.ConsoleUI.LogLevel;
import com.sphere.ui.SphereCoderFrame;

import javax.swing.JOptionPane;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.SwingWorker;
import java.awt.Component;
import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * Rename Symbol, from the console's menu: clangd says where the name at the editor's caret stands, the user what it
 * becomes, and it changes in every file of the project that uses it.
 *
 * A file open in the editor changes there, as one undo step, and is left for the user to save. The others change on
 * the disk, once the user has seen which they are.
 */
public final class SymbolRename {

    private static final String TITLE = "Rename Symbol";
    private static final String LEFT = "It stays as it is, in a macro, a comment, a text or as another symbol, at these lines";
    private static final String ERRORS = "clangd did not understand all of the code, and may have missed places";
    private static final int MOST_LISTED = 5;

    private final Component owner;
    private final SphereCoderFrame frame;
    private final CppIntellisenseBackend clangd;
    private final BiConsumer<LogLevel, String> log;
    private boolean busy;

    public SymbolRename(Component owner, SphereCoderFrame frame, CppIntellisenseBackend clangd, BiConsumer<LogLevel, String> log) {
        this.owner = owner;
        this.frame = frame;
        this.clangd = clangd;
        this.log = log;
    }

    /** Renames the name at the caret of the editor. Called on the event thread, which it does not hold up. */
    public void start() {
        final ClangdSession session = clangd.session();
        final CodeTab tab = activeTab();
        final File file = tab == null ? null : tab.getFile();
        final String obstacle = busy ? "the last one is not finished."
                              : session == null ? "clangd is not running."
                              : tab == null ? "no source file is open in the editor."
                              : file == null ? "save the file first, clangd needs to know its place."
                              : !ClangdProject.isSource(file.toPath()) ? file.getName() + " is not a C or C++ file."
                              : null;
        if (obstacle != null) {
            log.accept(LogLevel.WARN, TITLE + ": " + obstacle);
            return;
        }
        busy = true;
        final int caret = tab.getEditorArea().getCaretPosition();
        final Map<Path, String> texts = new HashMap<>();
        tabs().forEach((key, open) -> texts.put(key, open.getEditorArea().getText()));
        log.accept(LogLevel.INFO, TITLE + ": clangd is reading " + file.getName() + "...");
        inBackground(null, () -> new ClangdRename(session, file.toPath(), caret, texts, line -> log.accept(LogLevel.INFO, line)),
                     rename -> inBackground(rename, rename::name, name -> askNewName(rename, name)));
    }

    private void askNewName(ClangdRename rename, String name) {
        final Object given = JOptionPane.showInputDialog(owner, "New name for “" + name + "”:", TITLE,
                                                         JOptionPane.QUESTION_MESSAGE, null, null, name);
        final String to = given == null ? "" : given.toString().strip();
        if (to.isEmpty() || to.equals(name)) {
            log.accept(LogLevel.INFO, TITLE + ": “" + name + "” keeps its name.");
            end(rename);
            return;
        }
        log.accept(LogLevel.INFO, TITLE + ": looking for “" + name + "” in the project...");
        inBackground(rename, () -> rename.plan(to), plan -> {
            try {
                carryOut(rename, plan);
            } finally {
                end(rename);
            }
        });
    }

    private void carryOut(ClangdRename rename, Plan plan) {
        final boolean caretFileOnly = plan.changes().size() == 1 && plan.changes().getFirst().open();
        if (!caretFileOnly && !agreed(rename, plan)) {
            log.accept(LogLevel.INFO, TITLE + ": “" + plan.from() + "” keeps its name.");
            return;
        }
        final Map<Path, CodeTab> tabs = tabs();
        for (Change change : plan.changes()) {
            final CodeTab tab = tabs.get(ClangdRename.key(change.file().toFile()));
            if (change.open() ? tab == null || !tab.getEditorArea().getText().equals(change.text()) : tab != null) {
                log.accept(LogLevel.WARN, TITLE + ": " + rename.named(change.file()) + " has changed in the editor meanwhile. Nothing was renamed.");
                return;
            }
        }
        try {
            rename.write(plan);
        } catch (IOException refused) {
            failed(refused);
            return;
        }
        int open = 0;
        for (Change change : plan.changes()) {
            if (change.open()) {
                tabs.get(ClangdRename.key(change.file().toFile())).replaceNames(change.ranges(), plan.to());
                open++;
            }
        }
        final int onDisk = plan.changes().size() - open;
        log.accept(LogLevel.SUCCESS, "“" + plan.from() + "” is now “" + plan.to() + "” at " + count(plan.places(), "place") + " in "
                   + count(plan.changes().size(), "file") + ": " + open + " changed in the editor (to be saved)"
                   + (onDisk == 0 ? "." : ", " + onDisk + " on the disk."));
        if (!plan.left().isEmpty()) {
            log.accept(LogLevel.INFO, LEFT + ": " + String.join("; ", listed(plan.left())));
        }
        if (!plan.errors().isEmpty()) {
            log.accept(LogLevel.WARN, ERRORS + ": " + String.join("; ", listed(plan.errors())));
        }
        frame.openFileInternally(tabs.get(ClangdRename.key(plan.changes().getFirst().file().toFile())).getFile());
    }

    /** Shows which files change, what is left and what clangd did not understand: true to go on. */
    private boolean agreed(ClangdRename rename, Plan plan) {
        final StringBuilder text = new StringBuilder("“" + plan.from() + "” becomes “" + plan.to() + "” at "
                                                     + count(plan.places(), "place") + ":\n");
        for (Change change : plan.changes()) {
            text.append("\n   ").append(rename.named(change.file())).append(": ").append(change.ranges().size())
                .append(change.open() ? ", in the editor (to be saved)" : ", on the disk");
        }
        section(text, LEFT, plan.left());
        section(text, ERRORS, plan.errors());
        final JTextArea shown = new JTextArea(text.toString(), Math.min(24, 2 + (int) text.chars().filter(c -> c == '\n').count()), 72);
        shown.setEditable(false);
        shown.setLineWrap(true);
        shown.setWrapStyleWord(true);
        shown.setCaretPosition(0);
        final Object[] answers = {"Rename", "Cancel"};
        return JOptionPane.showOptionDialog(owner, new JScrollPane(shown), TITLE, JOptionPane.DEFAULT_OPTION,
                                            JOptionPane.PLAIN_MESSAGE, null, answers, answers[0]) == 0;
    }

    private static void section(StringBuilder text, String title, List<String> lines) {
        if (!lines.isEmpty()) {
            text.append("\n\n").append(title).append(":\n");
            lines.forEach(line -> text.append("\n   ").append(line));
        }
    }

    private static List<String> listed(List<String> all) {
        return all.size() <= MOST_LISTED ? all
             : List.of(String.join("; ", all.subList(0, MOST_LISTED)), "and " + (all.size() - MOST_LISTED) + " more files");
    }

    private static String count(int n, String what) {
        return n + " " + what + (n == 1 ? "" : "s");
    }

    // ---- The editor --------------------------------------------------------

    /** The tab worked in last, or null. */
    private CodeTab activeTab() {
        if (frame == null || frame.getEditor() == null) {
            return null;
        }
        for (CodeTab tab : frame.getEditor().openTabs()) {
            if (tab.getEditorArea() == frame.getEditor().getEditorArea()) {
                return tab;
            }
        }
        return null;
    }

    /** A tab for each C or C++ file open in the editor, under the key clangd's files are looked for by. */
    private Map<Path, CodeTab> tabs() {
        final Map<Path, CodeTab> out = new HashMap<>();
        for (CodeTab tab : frame.getEditor().openTabs()) {
            if (tab.getFile() != null && ClangdProject.isSource(tab.getFile().toPath())) {
                out.putIfAbsent(ClangdRename.key(tab.getFile()), tab);
            }
        }
        return out;
    }

    // ---- Waiting for clangd ------------------------------------------------

    /** Does what waits for clangd on another thread, then goes on with its result on the event thread. */
    private <T> void inBackground(ClangdRename rename, Callable<T> work, Consumer<T> then) {
        new SwingWorker<T, Void>() {
            @Override
            protected T doInBackground() throws Exception {
                return work.call();
            }

            @Override
            protected void done() {
                final T result;
                try {
                    result = get();
                } catch (ExecutionException stopped) {
                    failed(stopped.getCause());
                    end(rename);
                    return;
                } catch (InterruptedException stopped) {
                    Thread.currentThread().interrupt();
                    end(rename);
                    return;
                }
                then.accept(result);
            }
        }.execute();
    }

    private void failed(Throwable cause) {
        final StringBuilder why = new StringBuilder(TITLE + ": " + (cause.getMessage() == null ? cause.toString() : cause.getMessage()));
        for (Throwable more : cause.getSuppressed()) {
            why.append(' ').append(more.getMessage());
        }
        log.accept(cause instanceof ClangdSession.Refused ? LogLevel.WARN : LogLevel.ERROR, why.toString());
    }

    private void end(ClangdRename rename) {
        busy = false;
        if (rename == null) {
            return;
        }
        new SwingWorker<Void, Void>() {
            @Override
            protected Void doInBackground() {
                try {
                    rename.close();
                } catch (IOException gone) {
                    // clangd stopped, and what it was given went with it
                }
                return null;
            }
        }.execute();
    }
}
