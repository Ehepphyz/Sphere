package com.sphere.core.hepstats.ui;

import com.sphere.core.hepstats.Catalog;
import com.sphere.core.hepstats.Catalog.Entry;
import com.sphere.core.hepstats.HepstatsCode;
import com.sphere.core.hepstats.HepstatsCode.Lang;
import com.sphere.core.hepstats.HepstatsSettings;
import com.sphere.core.hepstats.HepstatsSettings.Context;
import com.sphere.core.hepstats.Pointed;
import com.sphere.core.hepstats.Sample;
import com.sphere.utils.AppLogger;

import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Function;
import java.util.function.Supplier;
import javax.swing.JCheckBoxMenuItem;
import javax.swing.JComponent;
import javax.swing.JMenu;
import javax.swing.JMenuItem;
import javax.swing.JPopupMenu;
import javax.swing.SwingUtilities;
import javax.swing.text.BadLocationException;
import javax.swing.text.Document;
import javax.swing.text.JTextComponent;

/**
 * The Hepstats menu every graphical tool of Sphere carries (a plot, a canvas, a tree, an SNN arrow, a chart) and the
 * one of SphereCoder: the statistics of what the mouse is on, the code of them in C++, ROOT, Python or Julia, and the
 * choice of what each place shows.
 */
public final class HepstatsMenu {

    private HepstatsMenu() {
        throw new UnsupportedOperationException("Utility class cannot be instantiated.");
    }

    /**
     * The Hepstats submenu of a place, for the sample the supplier gives when the menu is used (null or empty: the
     * items that need data are greyed).
     */
    public static JMenu menu(Context c, Supplier<Sample> sample) {
        return menu(() -> c, sample);
    }

    /** The same, the place itself known only when the menu opens (a plot of a branch is a tree's). */
    public static JMenu menu(Supplier<Context> place, Supplier<Sample> sample) {
        final JMenu m = new JMenu("Hepstats");
        final Context c = place.get();
        m.addMenuListener(new javax.swing.event.MenuListener() {
            @Override
            public void menuSelected(javax.swing.event.MenuEvent e) {
                fill(m, place.get(), sample.get());
            }

            @Override
            public void menuDeselected(javax.swing.event.MenuEvent e) {
            }

            @Override
            public void menuCanceled(javax.swing.event.MenuEvent e) {
            }
        });
        fill(m, c, null);
        return m;
    }

    private static void fill(JMenu m, Context c, Sample s) {
        m.removeAll();
        final boolean data = s != null && !s.isEmpty();
        final JMenuItem stats = new JMenuItem(data ? "Statistics and errors of " + HepstatsLens.shorten(s.name, 40) + "…"
            : "Statistics and errors…");
        stats.setEnabled(data);
        stats.addActionListener(e -> HepstatsWindow.open(c, s, null));
        m.add(stats);
        final JMenuItem copy = new JMenuItem("Copy them as text");
        copy.setEnabled(data);
        copy.addActionListener(e -> copy(c, s));
        m.add(copy);
        m.addSeparator();
        final JMenu code = new JMenu("Code of them");
        for (Lang l : Lang.values()) {
            final JMenuItem it = new JMenuItem("New " + l.title + " program in SphereCoder");
            it.addActionListener(e -> newProgram(HepstatsSettings.selected(c), data ? s : null, l,
                com.sphere.core.fs.WorkingDirectory.get(), "hepstats_" + HepstatsCode.identifier(data ? s.name : c.key)));
            code.add(it);
        }
        code.addSeparator();
        final JMenuItem into = new JMenuItem("Into the program open in SphereCoder, at the caret");
        into.addActionListener(e -> insertIntoCoder(HepstatsSettings.selected(c), data ? s : null, null, c.key));
        code.add(into);
        m.add(code);
        m.addSeparator();
        final JMenuItem choose = new JMenuItem("Choose what " + c.title.toLowerCase(java.util.Locale.ROOT) + " show…");
        choose.addActionListener(e -> HepstatsWindow.open(c, data ? s : Pointed.sample(), null));
        m.add(choose);
        final JCheckBoxMenuItem lens = new JCheckBoxMenuItem("Statistics under the mouse", HepstatsSettings.lens());
        lens.addActionListener(e -> HepstatsSettings.setLens(lens.isSelected()));
        m.add(lens);
    }

    private static void copy(Context c, Sample s) {
        final StringBuilder sb = new StringBuilder(s.summary()).append('\n');
        for (Entry e : HepstatsSettings.selected(c)) {
            if (HepstatsLens.speaks(e, s)) {
                final Catalog.Line l = e.line(s, HepstatsSettings.params(e));
                sb.append(l.label()).append(": ").append(l.text()).append('\n');
            }
        }
        Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(sb.toString()), null);
    }

    /**
     * A right-click popup holding the Hepstats menu, for a component that has no popup of its own; the sample is that
     * of the point clicked.
     */
    public static void popupOn(JComponent component, Context c, Function<java.awt.Point, Sample> sampleAt) {
        component.addMouseListener(new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) {
                show(e);
            }

            @Override
            public void mouseReleased(MouseEvent e) {
                show(e);
            }

            private void show(MouseEvent e) {
                if (!e.isPopupTrigger()) {
                    return;
                }
                final Sample s = sampleAt.apply(e.getPoint());
                final JPopupMenu p = new JPopupMenu();
                p.add(menu(c, () -> s));
                p.show(component, e.getX(), e.getY());
            }
        });
    }

    // ==================================================================================================================
    // SphereCoder
    // ==================================================================================================================

    /** SphereCoder brought forward on a file. */
    public static void openInCoder(Path file) {
        SwingUtilities.invokeLater(() -> {
            final com.sphere.ui.SphereCoderFrame frame = com.sphere.Sphere.editorWindow();
            if (frame == null) {
                AppLogger.warn("The editor window is not open yet: " + file + " is written.");
                return;
            }
            frame.openFileInternally(file.toFile());
            frame.setVisible(true);
            frame.toFront();
        });
    }

    /** A new program of the entries in a folder, opened in SphereCoder; its name made unique. */
    public static Path newProgram(List<Entry> entries, Sample sample, Lang lang, Path dir, String name) {
        final String base = HepstatsCode.identifier(name);
        Path file = dir.resolve(base + "." + lang.extension);
        for (int i = 2; Files.exists(file); i++) {
            file = dir.resolve(base + "_" + i + "." + lang.extension);
        }
        final String stem = file.getFileName().toString().replaceFirst("\\.[^.]+$", "");
        final Sample data = sample == null || sample.isEmpty() ? Sample.example() : sample;
        try {
            Files.createDirectories(dir);
            Files.writeString(file, HepstatsCode.program(lang, stem, "Hepstats: " + entries.size() + " entr"
                + (entries.size() == 1 ? "y" : "ies") + (data == Sample.example() ? "" : " on " + data.name), entries, data,
                HepstatsSettings.given(), false), StandardCharsets.UTF_8);
        } catch (IOException e) {
            AppLogger.error("Hepstats: " + file + " could not be written: " + e.getMessage());
            return null;
        }
        AppLogger.result("Hepstats: " + entries.size() + " entr" + (entries.size() == 1 ? "y" : "ies") + " in " + file);
        openInCoder(file);
        return file;
    }

    /**
     * The entries put into the program open in SphereCoder, at the caret, with what it must include at its head. A
     * language asked that is not the file's, or no file Hepstats writes, makes a new program instead.
     */
    public static void insertIntoCoder(List<Entry> entries, Sample sample, Lang lang, String what) {
        SwingUtilities.invokeLater(() -> {
            final com.sphere.ui.SphereCoderFrame frame = com.sphere.Sphere.editorWindow();
            final com.sphere.core.commands.components.SphereCoder coder = frame == null ? null : frame.getEditor();
            insert(coder, entries, sample, lang, what);
            if (frame != null) {
                frame.setVisible(true);
                frame.toFront();
            }
        });
    }

    static void insert(com.sphere.core.commands.components.SphereCoder coder, List<Entry> entries, Sample sample, Lang lang, String what) {
        final JTextComponent area = coder == null ? null : coder.getEditorArea();
        final File file = coder == null ? null : coder.getCurrentFile();
        final Lang own = file == null ? null : Lang.ofFile(file.getName());
        if (area == null || own == null || lang != null && lang != own && !(lang.cxx() && own.cxx())) {
            newProgram(entries, sample, lang != null ? lang : own != null ? own : Lang.PYTHON,
                file != null && file.getParentFile() != null ? file.getParentFile().toPath() : com.sphere.core.fs.WorkingDirectory.get(),
                "hepstats_" + what);
            return;
        }
        final Sample data = sample == null || sample.isEmpty() ? Sample.example() : sample;
        final String before = area.getText();
        final HepstatsCode.Insertion ins = HepstatsCode.insert(own, before, area.getCaretPosition(), what, entries, data,
            HepstatsSettings.given());
        final String after = ins.text();
        // one change from the first difference to the last, so that one undo takes it back
        int a = 0;
        while (a < before.length() && a < after.length() && before.charAt(a) == after.charAt(a)) {
            a++;
        }
        int b = 0;
        while (b < before.length() - a && b < after.length() - a
            && before.charAt(before.length() - 1 - b) == after.charAt(after.length() - 1 - b)) {
            b++;
        }
        final Document doc = area.getDocument();
        try {
            if (doc instanceof javax.swing.text.AbstractDocument ad) {
                ad.replace(a, before.length() - a - b, after.substring(a, after.length() - b), null);
            } else {
                doc.remove(a, before.length() - a - b);
                doc.insertString(a, after.substring(a, after.length() - b), null);
            }
            area.setCaretPosition(Math.min(ins.caret(), doc.getLength()));
        } catch (BadLocationException e) {
            area.setText(after);
        }
        coder.toast("Hepstats: " + entries.size() + " entr" + (entries.size() == 1 ? "y" : "ies") + " put in " + file.getName());
    }

    /** SphereCoder's Hepstats menu: a branch or all of Hepstats into the program at the caret, or a new program. */
    public static JMenu coderMenu(com.sphere.core.commands.components.SphereCoder coder) {
        final JMenu m = new JMenu("Hepstats");
        final JMenuItem list = new JMenuItem("Insert the code list (" + HepstatsSettings.ids(Context.CODE).size() + " entries)");
        list.addActionListener(e -> insert(coder, HepstatsSettings.selected(Context.CODE), here(), null, "code"));
        m.add(list);
        final JMenu branch = new JMenu("Insert a branch");
        for (Catalog.Branch b : Catalog.Branch.values()) {
            final JMenuItem it = new JMenuItem(b.title + " (" + Catalog.of(b).size() + ")");
            it.setToolTipText(b.help);
            it.addActionListener(e -> insert(coder, Catalog.of(b), here(), null, b.key));
            branch.add(it);
        }
        m.add(branch);
        final JMenuItem all = new JMenuItem("Insert all of Hepstats (" + Catalog.all().size() + " entries)");
        all.addActionListener(e -> insert(coder, Catalog.all(), here(), null, "all"));
        m.add(all);
        final JMenuItem one = new JMenuItem("Insert entries chosen in the Hepstats window…");
        one.addActionListener(e -> HepstatsWindow.open(Context.CODE, Pointed.sample(), null));
        m.add(one);
        m.addSeparator();
        final JMenu fresh = new JMenu("New program of the code list");
        for (Lang l : Lang.values()) {
            final JMenuItem it = new JMenuItem(l.title);
            it.addActionListener(e -> {
                final File f = coder.getCurrentFile();
                newProgram(HepstatsSettings.selected(Context.CODE), here(), l, f != null && f.getParentFile() != null
                    ? f.getParentFile().toPath() : com.sphere.core.fs.WorkingDirectory.get(), "hepstats_code");
            });
            fresh.add(it);
        }
        m.add(fresh);
        m.addSeparator();
        final JCheckBoxMenuItem pointed = new JCheckBoxMenuItem("On the data last pointed at (else an example)", usePointed);
        pointed.addActionListener(e -> usePointed = pointed.isSelected());
        m.add(pointed);
        final JMenuItem window = new JMenuItem("Hepstats window…");
        window.addActionListener(e -> HepstatsWindow.open(Context.CODE, Pointed.sample(), null));
        m.add(window);
        m.addMenuListener(new javax.swing.event.MenuListener() {
            @Override
            public void menuSelected(javax.swing.event.MenuEvent e) {
                list.setText("Insert the code list (" + HepstatsSettings.ids(Context.CODE).size() + " entries)");
                final Sample s = Pointed.sample();
                pointed.setEnabled(s != null);
                pointed.setText(s == null ? "On the data last pointed at (none yet: an example)"
                    : "On the data last pointed at: " + HepstatsLens.shorten(s.name, 30));
            }

            @Override
            public void menuDeselected(javax.swing.event.MenuEvent e) {
            }

            @Override
            public void menuCanceled(javax.swing.event.MenuEvent e) {
            }
        });
        return m;
    }

    private static boolean usePointed;

    private static Sample here() {
        return usePointed ? Pointed.sample() : null;
    }
}
