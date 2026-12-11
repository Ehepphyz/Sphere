package com.sphere.core.snn.graph;

import com.sphere.core.snn.feynman.FeynCode;
import com.sphere.core.snn.feynman.FeynDiagram;
import com.sphere.core.snn.feynman.FeynSM;

import java.io.File;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;

/**
 * Sphere Feynman Studio as SphereCoder (:scode) and the console see it. A program and the studio are made one: the
 * diagrams live in a marked block of the program (a function in C++, a list in Python and Julia, the drawing of a ROOT
 * macro); a diagram changed in the studio is written into the block, what is typed in the block is read back into the
 * studio, the caret in the block selects in the studio, and what is selected in the studio is lit in the program.
 *
 * <p>SphereCoder's Feynman menu calls {@link #insertHere}, {@link #editHere}, {@link #newProgram}, {@link #rewrite},
 * {@link #unlink}; the console's ':scode feynman' calls {@link #program}. Everything runs on the event thread, later.
 */
public final class FeynScode {

    private FeynScode() {
    }

    /**
     * What ':scode feynman' asks. The diagrams: those of a process generated (in a model, of every order when asked), else
     * those of a .feyn file, else those given, else the studio's as they are. The program: in a language (null: a dialog
     * asks it, with the name and the folder), named (null: the studio's name), in a folder (null: the studio's), its
     * library inside it or beside it (null: as the studio has it), the momenta drawn or not (null: as the studio draws them).
     */
    public record Request(String process, FeynSM.Options model, boolean everyOrder, Path feyn, List<FeynDiagram> diagrams,
                          String what, FeynCode.Language language, Path folder, String name, Boolean embed, Boolean momenta) {
    }

    /** The studio, opened as it was left, or brought forward. */
    public static void studio() {
        FeynStudio.open();
    }

    /** An icon of the studio's: "logo", "studio", "vertex", "root", "cpp", "python", "julia", "scode", "open", "redo"... */
    public static javax.swing.Icon icon(String name, int size) {
        return FeynIcons.of(name, size);
    }

    /**
     * The studio's diagrams put into this program at the caret: a block where a definition can stand there (the line
     * drawing them at the caret when it is inside a function), what the block needs included at its head, its library
     * beside it. One with the studio from then on. A caret in a block of diagrams takes that block instead.
     */
    public static void insertHere(File program, int caret) {
        later(s -> s.code.adopt(program.toPath(), caret, FeynCodeLink.PUT));
    }

    /** The block of diagrams at the caret (else the program's) taken into the studio, one with it from then on. */
    public static void editHere(File program, int caret) {
        later(s -> {
            s.code.adopt(program.toPath(), caret, FeynCodeLink.TAKE);
            if (s.code.linked()) {
                s.toFront();
            }
        });
    }

    /** This program one with the studio: its block taken when it has one, else the studio's put in before its main. */
    public static void link(File program) {
        later(s -> s.code.adopt(program.toPath(), -1, FeynCodeLink.ANY));
    }

    /** The dialog writing a new program that draws every diagram of the studio: its language, its name, its folder. */
    public static void newProgram(Path folder) {
        later(s -> new FeynProgramDialog(s, null, folder, s.embed, null).setVisible(true));
    }

    /** The linked program's block written again from the studio, over what the hand changed in it. */
    public static void rewrite() {
        later(s -> {
            if (s.code.linked()) {
                s.code.toCode(true);
                s.say("The block of " + s.code.file().getFileName() + " written again from the studio", false);
            } else {
                s.say("No program is linked: Feynman › Insert the Studio's Diagrams Here, or Insert › Live program", true);
            }
        });
    }

    /** The link undone: the program stays as it is (the studio is not opened for that). */
    public static void unlink() {
        SwingUtilities.invokeLater(() -> {
            final FeynStudio s = FeynStudio.ifOpen();
            if (s != null) {
                s.code.unlink();
            }
        });
    }

    /** SphereCoder on the linked program, the caret on its block. */
    public static void showProgram() {
        later(s -> s.code.showProgram());
    }

    /** The program the open studio is one with; null when there is none or the studio is not open. On the event thread. */
    public static Path linked() {
        final FeynStudio s = FeynStudio.ifOpen();
        return s != null && s.code.linked() ? s.code.file() : null;
    }

    /** "⇄ :scode · Python · ee.py", and what is wrong with the link; "" when no program is linked. On the event thread. */
    public static String state() {
        final FeynStudio s = FeynStudio.ifOpen();
        return s == null ? "" : s.code.state();
    }

    /** What ':scode feynman' does: the diagrams taken or generated, then the program written, opened, made one. */
    public static void program(Request r) {
        SwingUtilities.invokeLater(() -> {
            final FeynStudio s = FeynStudio.instance();
            final Runnable write = () -> {
                if (r.momenta() != null) {
                    s.setMomenta(r.momenta());
                }
                final Path dir = r.folder() != null ? r.folder() : s.lastFolder();
                final boolean embed = r.embed() != null ? r.embed() : s.embed;
                if (r.language() == null) {
                    new FeynProgramDialog(s, null, dir, embed, r.name()).setVisible(true);
                    return;
                }
                final String name = r.name() != null && !r.name().isBlank() ? FeynCode.identifier(r.name()) : s.baseName();
                s.liveProgram(r.language(), dir.resolve(name + "." + r.language().extension), embed);
            };
            if (r.process() != null && !r.process().isBlank()) {
                s.generateThen(r.process(), r.model(), r.everyOrder(), write);
                return;
            }
            if (r.feyn() != null) {
                if (!s.load(r.feyn())) {
                    return;
                }
            } else if (r.diagrams() != null && !r.diagrams().isEmpty()) {
                s.takeDiagrams(r.diagrams(), r.what() == null ? r.diagrams().size() + " diagram(s)" : r.what());
            }
            write.run();
        });
    }

    private static void later(Consumer<FeynStudio> act) {
        SwingUtilities.invokeLater(() -> act.accept(FeynStudio.instance()));
    }
}
