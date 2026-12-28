package com.sphere.core.snn.graph;

import com.sphere.core.snn.feynman.FeynCode;

import java.awt.BasicStroke;
import java.awt.BorderLayout;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.GridLayout;
import java.awt.Insets;
import java.awt.event.ActionEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.RoundRectangle2D;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.Icon;
import javax.swing.JCheckBox;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.SwingConstants;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;

/**
 * "A Feynman program in SphereCoder": the language (C++, Python, Julia, or a ROOT macro), the name and the folder of
 * a program drawing every diagram of the studio -- written, opened in SphereCoder (:scode) and kept one with the studio
 * from then on. What ':scode feynman' asks when no language is given, SphereCoder's Feynman › New Feynman Program, and
 * the studio's Live program › New program.
 */
final class FeynProgramDialog extends JDialog {

    private static final long serialVersionUID = 1L;
    /** The language chosen last: the one offered first next time. */
    private static FeynCode.Language last = FeynCode.Language.CPP;

    private final FeynStudio studio;
    private FeynCode.Language chosen;
    private final transient Map<FeynCode.Language, Tile> tiles = new LinkedHashMap<>();
    private final JTextField name = new JTextField();
    private final JTextField folder = new JTextField();
    private final JCheckBox embed = new JCheckBox("The library inside the program (it then needs nothing of Sphere)");
    private final JLabel where = new JLabel(" ");
    private final JLabel whereNote = new JLabel(" ");

    FeynProgramDialog(FeynStudio studio, FeynCode.Language preselect, Path dir, boolean embedLib, String givenName) {
        super(studio, "A Feynman program in SphereCoder", true);
        this.studio = studio;
        chosen = preselect != null ? preselect : last;
        setSize(760, 560);
        setMinimumSize(new Dimension(640, 500));
        setLocationRelativeTo(studio);

        final JPanel root = new JPanel(new BorderLayout(0, 10));
        root.setBorder(BorderFactory.createEmptyBorder(14, 18, 14, 18));
        // the top: what the program draws
        final JPanel top = new JPanel(new BorderLayout(0, 2));
        final JLabel title = new JLabel("A program drawing the diagrams, one with the studio", CreoLook.icon("scode", 30),
            SwingConstants.LEFT);
        title.setFont(CreoLook.ui(17f, true));
        title.setIconTextGap(10);
        top.add(title, BorderLayout.NORTH);
        final int n = studio.count();
        final JLabel what = new JLabel(CreoLook.label(n + " diagram" + (n == 1 ? "" : "s") + " · " + studio.current().title.trim()
            .replaceAll("\\s*·.*$", "") + "  —  change them in the studio or in the program's block: each follows the other",
            CreoLook.ui(12f, false)));
        what.setFont(CreoLook.ui(12f, false));
        what.putClientProperty("tone", "dim");
        what.setBorder(BorderFactory.createEmptyBorder(0, 40, 0, 0));
        top.add(what, BorderLayout.CENTER);
        root.add(top, BorderLayout.NORTH);

        // the middle: the languages, then the name, the folder, the library
        final JPanel middle = new JPanel(new BorderLayout(0, 12));
        final JPanel grid = new JPanel(new GridLayout(2, 2, 8, 8));
        for (FeynCode.Language l : new FeynCode.Language[]{FeynCode.Language.CPP, FeynCode.Language.PYTHON, FeynCode.Language.JULIA,
            FeynCode.Language.ROOT}) {
            final Tile t = new Tile(l);
            tiles.put(l, t);
            grid.add(t);
        }
        middle.add(grid, BorderLayout.NORTH);
        final JPanel form = new JPanel(new GridBagLayout());
        final GridBagConstraints c = new GridBagConstraints();
        c.insets = new Insets(3, 0, 3, 8);
        c.anchor = GridBagConstraints.WEST;
        c.gridy = 0;
        form.add(label("Name"), c);
        c.gridx = 1;
        c.weightx = 1;
        c.fill = GridBagConstraints.HORIZONTAL;
        c.gridwidth = 2;
        name.setText(givenName != null && !givenName.isBlank() ? FeynCode.identifier(givenName) : studio.baseName());
        name.setToolTipText("The program's name: its file, the files it writes (NAME.pdf), a ROOT macro's function");
        form.add(name, c);
        c.gridy = 1;
        c.gridx = 0;
        c.weightx = 0;
        c.gridwidth = 1;
        c.fill = GridBagConstraints.NONE;
        form.add(label("Folder"), c);
        c.gridx = 1;
        c.weightx = 1;
        c.fill = GridBagConstraints.HORIZONTAL;
        folder.setText((dir != null ? dir : studio.lastFolder()).toAbsolutePath().toString());
        form.add(folder, c);
        c.gridx = 2;
        c.weightx = 0;
        c.fill = GridBagConstraints.NONE;
        form.add(CreoRibbon.small("Browse...", FeynIcons.of("open", 16), "Another folder", this::browse), c);
        c.gridy = 2;
        c.gridx = 1;
        c.gridwidth = 2;
        embed.setSelected(embedLib);
        embed.setOpaque(false);
        embed.setFont(CreoLook.ui(12f, false));
        embed.setToolTipText("Else the library (sphere_feynman.hpp, sphere_feynman.py, SphereFeynman.jl) is written beside it"
            + " when it is not there, and Sphere's bridge has it too");
        embed.addActionListener(e -> update());
        form.add(embed, c);
        c.gridy = 3;
        c.gridx = 0;
        c.gridwidth = 3;
        c.insets = new Insets(10, 0, 0, 0);
        c.fill = GridBagConstraints.HORIZONTAL;
        final JPanel shown = new JPanel(new BorderLayout(0, 2));
        where.setFont(CreoLook.ui(12.5f, true));
        whereNote.setFont(CreoLook.ui(11.5f, false));
        whereNote.putClientProperty("tone", "dim");
        shown.add(where, BorderLayout.NORTH);
        shown.add(whereNote, BorderLayout.CENTER);
        form.add(shown, c);
        middle.add(form, BorderLayout.CENTER);
        root.add(middle, BorderLayout.CENTER);
        final DocumentListener changed = new DocumentListener() {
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
        };
        name.getDocument().addDocumentListener(changed);
        folder.getDocument().addDocumentListener(changed);

        // the bottom: the commands
        final JPanel foot = new JPanel(new BorderLayout());
        final JPanel left = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        left.add(CreoRibbon.small("Cancel", FeynIcons.of("close", 18), "Back (Esc)", this::dispose));
        foot.add(left, BorderLayout.WEST);
        final JPanel right = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
        final GraphWindow.Flat go = CreoRibbon.small("Write and open in SphereCoder", CreoLook.icon("scode", 18),
            "The program written, opened in SphereCoder, one with the studio (Enter)", this::go);
        go.setFont(CreoLook.ui(12.5f, true));
        go.on = true;
        go.setBorder(BorderFactory.createEmptyBorder(6, 12, 6, 14));
        right.add(go);
        foot.add(right, BorderLayout.EAST);
        root.add(foot, BorderLayout.SOUTH);
        setContentPane(root);
        getRootPane().getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW).put(KeyStroke.getKeyStroke("ESCAPE"), "close");
        getRootPane().getActionMap().put("close", new AbstractAction() {
            private static final long serialVersionUID = 1L;

            @Override
            public void actionPerformed(ActionEvent e) {
                dispose();
            }
        });
        getRootPane().getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW).put(KeyStroke.getKeyStroke("ENTER"), "go");
        getRootPane().getActionMap().put("go", new AbstractAction() {
            private static final long serialVersionUID = 1L;

            @Override
            public void actionPerformed(ActionEvent e) {
                go();
            }
        });
        CreoRibbon.restyle(root, null);
        update();
    }

    private static JLabel label(String text) {
        final JLabel l = new JLabel(text);
        l.setFont(CreoLook.ui(12f, false));
        l.setBorder(BorderFactory.createEmptyBorder(0, 0, 0, 4));
        return l;
    }

    private void browse() {
        final JFileChooser ch = new JFileChooser(folder.getText());
        ch.setDialogTitle("The program's folder");
        ch.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
        if (ch.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
            folder.setText(ch.getSelectedFile().getAbsolutePath());
        }
    }

    private String programName() {
        return FeynCode.identifier(name.getText().isBlank() ? studio.baseName() : name.getText().trim());
    }

    /** The file the program goes to, or null when the folder is no path. */
    private Path target() {
        try {
            final String f = folder.getText().trim();
            final Path dir = f.isEmpty() ? studio.lastFolder() : Path.of(f);
            return dir.toAbsolutePath().normalize().resolve(programName() + "." + chosen.extension);
        } catch (InvalidPathException e) {
            return null;
        }
    }

    /** Where the program goes, said, and what is done there when a file is there already. */
    private void update() {
        for (Tile t : tiles.values()) {
            t.repaint();
        }
        final Path t = target();
        if (t == null) {
            where.setText("The folder is no path");
            where.setForeground(CreoLook.error());
            whereNote.setText(" ");
            return;
        }
        where.setForeground(CreoLook.text());
        where.setText(CreoLook.label("→ " + t, where.getFont()));
        String note;
        if (Files.isRegularFile(t)) {
            boolean block;
            try {
                block = !FeynCode.blocks(Files.readString(t, StandardCharsets.UTF_8).replace("\r\n", "\n")).isEmpty();
            } catch (java.io.IOException | RuntimeException e) {
                block = false;
            }
            note = block ? "There already: its own code is kept, its block of diagrams written again from the studio"
                : "There already, with no block of diagrams: kept; the program is written beside it under another name";
        } else {
            note = "A new file" + (embed.isSelected() || chosen == FeynCode.Language.ROOT ? ""
                : ", " + FeynStudio.libraryFile(chosen) + " beside it when it is not there");
        }
        note += chosen == FeynCode.Language.ROOT ? ". ROOT goes one way: the macro follows the studio"
            : ". F5 in SphereCoder runs it";
        whereNote.setText(CreoLook.label(note, whereNote.getFont()));
    }

    private void choose(FeynCode.Language l) {
        chosen = l;
        update();
    }

    private void go() {
        final Path t = target();
        if (t == null) {
            folder.requestFocusInWindow();
            return;
        }
        last = chosen;
        dispose();
        studio.liveProgram(chosen, t, embed.isSelected());
    }

    /** A language to write the program in: its icon, its name, its words; framed when chosen. */
    private final class Tile extends JComponent {
        private static final long serialVersionUID = 1L;
        private final FeynCode.Language lang;
        private final transient Icon icon;
        private final String title;
        private final String note;
        private boolean hover;

        Tile(FeynCode.Language lang) {
            this.lang = lang;
            icon = lang == FeynCode.Language.ROOT ? FeynIcons.of("root", 30) : CreoLook.icon(lang.graph, 30);
            title = lang == FeynCode.Language.ROOT ? "ROOT macro" : lang.title;
            note = lang == FeynCode.Language.ROOT ? "One way: the macro follows the studio. " + lang.note
                : "Both ways: the studio and the program follow each other. " + lang.note;
            setPreferredSize(new Dimension(300, 74));
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            setToolTipText(lang.note);
            addMouseListener(new MouseAdapter() {
                @Override
                public void mousePressed(MouseEvent e) {
                    choose(Tile.this.lang);
                }

                @Override
                public void mouseClicked(MouseEvent e) {
                    if (e.getClickCount() == 2) {
                        go();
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
            final boolean on = lang == chosen;
            final RoundRectangle2D r = new RoundRectangle2D.Double(1, 1, getWidth() - 3, getHeight() - 3, 10, 10);
            g.setColor(on ? CreoLook.tint(CreoLook.selected(), 0.16f) : hover ? CreoLook.tint(CreoLook.preselected(), 0.12f)
                : CreoLook.panel());
            g.fill(r);
            g.setColor(on ? CreoLook.selected() : hover ? CreoLook.preselected() : CreoLook.line());
            g.setStroke(new BasicStroke(on ? 2f : 1f));
            g.draw(r);
            icon.paintIcon(this, g, 12, (getHeight() - 30) / 2);
            g.setColor(CreoLook.text());
            g.setFont(CreoLook.ui(13.5f, true));
            CreoLook.drawString(g, title, 54, 24);
            g.setFont(CreoLook.ui(11f, false));
            g.setColor(CreoLook.dim());
            final int w = getWidth() - 64;
            final String[] words = note.split(" ");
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
            CreoLook.drawString(g, first.toString(), 54, 42);
            CreoLook.drawString(g, second, 54, 58);
            g.dispose();
        }
    }
}
