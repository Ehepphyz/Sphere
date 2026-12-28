package com.sphere.core.commands;

import com.sphere.core.commands.components.sedit.SeditFrame;
import com.sphere.utils.AppLogger;

import java.nio.file.Files;
import java.nio.file.Path;
import javax.swing.SwingUtilities;

/** :sedit, the editor of texts, LaTeX and Markdown, with its ribbon, the document's tree and its pages beside the text. */
public final class SeditCommands {

    private SeditCommands() {
    }

    /** :sedit [file | folder] -- a file that is not there begins with the template its name asks for. */
    public static void open(String input, CommandExecutionContext ctx) {
        final String given = Handlers.args(input, ":sedit");
        final Path target;
        try {
            target = given.isBlank() ? null : local(given);
        } catch (java.nio.file.InvalidPathException e) {
            AppLogger.error(":sedit: " + given.strip() + " is not the name of a file.");
            return;
        }
        if (target != null && !Files.exists(target) && target.getParent() != null && !Files.isDirectory(target.getParent())) {
            AppLogger.error(":sedit: there is no folder " + target.getParent());
            return;
        }
        SwingUtilities.invokeLater(() -> {
            try {
                SeditFrame.show(target);
            } catch (RuntimeException | LinkageError e) {
                AppLogger.error(":sedit did not open: " + e);
            }
        });
    }

    /** :sedit new [paper | note | thesis | slides | letter | diagram | drawing | markdown | text] */
    public static void begin(String input, CommandExecutionContext ctx) {
        final String kind = Handlers.args(input, ":sedit new").strip();
        SwingUtilities.invokeLater(() -> {
            try {
                if (!SeditFrame.showNew(kind.isEmpty() ? "paper" : kind)) {
                    AppLogger.error(":sedit new: there is no " + kind + ". It begins a " + SeditFrame.kinds() + ".");
                }
            } catch (RuntimeException | LinkageError e) {
                AppLogger.error(":sedit did not open: " + e);
            }
        });
    }

    private static Path local(String spec) {
        String s = spec.strip();
        if (s.length() >= 2 && (s.startsWith("\"") && s.endsWith("\"") || s.startsWith("'") && s.endsWith("'"))) {
            s = s.substring(1, s.length() - 1);
        }
        return com.sphere.core.fs.WorkingDirectory.get().resolve(s).toAbsolutePath().normalize();
    }
}
