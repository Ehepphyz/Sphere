package com.sphere.core.commands.components.sedit;

import com.sphere.core.commands.components.editor.EditorTheme;
import com.sphere.core.commands.components.g4editor.Icons;
import com.sphere.core.commands.components.g4editor.SphereCreo;
import com.sphere.core.commands.components.g4editor.SphereCreo.Button;
import com.sphere.core.commands.components.g4editor.SphereCreo.Group;
import com.sphere.core.commands.components.g4editor.SphereCreo.Size;
import com.sphere.core.snn.feynman.FeynDiagram;
import com.sphere.core.snn.feynman.FeynExport;
import com.sphere.core.snn.feynman.FeynGenerator;
import com.sphere.core.snn.feynman.FeynGeometry;
import com.sphere.core.snn.feynman.FeynMarkup;
import com.sphere.core.snn.feynman.FeynPainter;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.event.ActionEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.Icon;
import javax.swing.JComponent;
import javax.swing.JPopupMenu;
import javax.swing.JMenuItem;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;

/**
 * Puts the Feynman diagrams of a process in the document: the process is written as physicists write it, its diagrams are
 * worked out and drawn below the text, those chosen go in the figure as vector drawings LaTeX makes itself.
 */
final class SeditFeynman extends SeditInsert.Dash {
    private static final long serialVersionUID = 1L;

    private record Drawn(FeynDiagram diagram, FeynGeometry shape, String process) {
    }

    private final JTextField process, labelField;
    private JTextField captionField;
    private String caption = "", label = "", said = "Write a process and press Enter.";
    private boolean momenta, dots, own;
    private final transient List<Drawn> all = new ArrayList<>();
    private final transient List<Drawn> chosen = new ArrayList<>();
    private final Sheet sheet = new Sheet();
    private final JScrollPane below = new JScrollPane(sheet, JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED, JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
    private int asked;

    private static final String[][] USUAL = {{"Higgs to two photons", "g g > h > a a"}, {"Higgs to four leptons", "g g > h > z z"}, {"Vector boson fusion", "u d > u d h"},
        {"Drell\u2013Yan", "u u~ > mu+ mu-"}, {"Pair of top quarks", "g g > t t~"}, {"Single top", "u b > d t"}, {"Z and jet", "u g > u z"}, {"W pair", "e+ e- > w+ w-"},
        {"Muon pair", "e+ e- > mu+ mu-"}, {"Electron scattering", "e+ e- > e+ e-"}, {"Compton scattering", "e- a > e- a"}, {"Two photons", "u u~ > a a"},
        {"Muon decay", "mu- > e- ve~ vm"}, {"Jets from gluons", "g g > g g"}, {"Higgs with a Z", "e+ e- > z h"}};

    SeditFeynman(SeditInsert.Host host, SeditDoc d, int at) {
        super(host, d, at, at);
        final Group g = new Group("Process");
        process = SeditInsert.field("e+ e- > mu+ mu-", "The particles before and after: e+ e- > mu+ mu-, g g > h > a a, u u~ > t t~", null);
        process.getInputMap().put(KeyStroke.getKeyStroke("ENTER"), "draw");
        process.getActionMap().put("draw", new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                ask();
            }
        });
        final Button[] usual = new Button[1];
        usual[0] = new Button(Size.SMALL, Icons.template(16), "Usual processes", "Processes written again and again", () -> {
            final JPopupMenu m = new JPopupMenu();
            for (String[] u : USUAL) {
                final JMenuItem i = new JMenuItem(u[0] + "   " + u[1]);
                i.addActionListener(e -> {
                    process.setText(u[1]);
                    ask();
                });
                m.add(i);
            }
            m.show(usual[0], 0, usual[0].getHeight());
        }).menu();
        g.add(new Button(Size.LARGE, SeditIcons.of(32, "feynman"), "Draw", "Works out the diagrams of the process (Enter)", this::ask));
        g.stack(SphereCreo.labeled("Process", process, 200), usual[0]);
        groups.add(g);
        final Group s = new Group("Drawing");
        s.stack(new Button(Size.SMALL, SeditIcons.formula(16, "\\vec{p}"), "Momenta", "An arrow with its momentum beside each line", () -> {
            momenta = !momenta;
            again();
        }).on(() -> momenta), new Button(Size.SMALL, Icons.dot(16, Icons.GRAY), "Vertices", "A dot at each vertex", () -> {
            dots = !dots;
            again();
        }).on(() -> dots), new Button(Size.SMALL, Icons.selectAll(16), "All of them", "Puts every diagram in the figure, or the first only", () -> {
            if (chosen.size() == all.size() && !all.isEmpty()) {
                chosen.subList(1, chosen.size()).clear();
            } else {
                chosen.clear();
                all.stream().limit(12).forEach(chosen::add);
            }
            renew();
        }).on(() -> !all.isEmpty() && chosen.size() == Math.min(12, all.size())));
        groups.add(s);
        captionField = SeditInsert.field("", "What the figure shows", v -> {
            caption = v;
            write();
        });
        labelField = SeditInsert.field("", "The name the text refers to it by", v -> {
            own |= SeditFeynman.this.labelField != null && SeditFeynman.this.labelField.isFocusOwner();
            label = v.strip();
            write();
        });
        groups.add(words(captionField, labelField));
        below.setBorder(BorderFactory.createEmptyBorder());
        below.setPreferredSize(new Dimension(400, 190));
        below.getVerticalScrollBar().setUnitIncrement(30);
        ask();
    }

    @Override
    String title() {
        return "Feynman diagram";
    }

    @Override
    Icon icon() {
        return SeditIcons.of(32, "feynman");
    }

    @Override
    JComponent dock() {
        return below;
    }

    @Override
    JComponent first() {
        return process;
    }

    @Override
    String packages() {
        return chosen.isEmpty() ? "" : "tikz-feynman";
    }

    private FeynGeometry.Options options() {
        return new FeynGeometry.Options(true, momenta, dots, 1, null);
    }

    private void ask() {
        final String p = process.getText().strip();
        final int n = ++asked;
        said = "Working out " + p + "\u2026";
        sheet.repaint();
        CompletableFuture.supplyAsync(() -> {
            try {
                return FeynGenerator.generate(p);
            } catch (FeynGenerator.ProcessException e) {
                throw new IllegalArgumentException(e.getMessage());
            }
        }).whenComplete((r, x) -> SwingUtilities.invokeLater(() -> {
            if (n != asked) {
                return;
            }
            all.clear();
            chosen.clear();
            if (x != null) {
                final Throwable why = x.getCause() == null ? x : x.getCause();
                said = why.getMessage() == null ? "This process could not be read." : why.getMessage();
            } else {
                for (FeynGenerator.Subprocess s : r.subprocesses()) {
                    for (FeynDiagram q : s.diagrams()) {
                        if (all.size() < 60) {
                            all.add(new Drawn(q, FeynGeometry.of(q, options()), s.name()));
                        }
                    }
                }
                said = all.isEmpty() ? r.messages().isEmpty() ? "No diagram at the lowest order." : r.messages().get(0) : r.summary();
                if (!all.isEmpty()) {
                    chosen.add(all.get(0));
                    if (!own) {
                        name(all.get(0).process);
                    }
                }
            }
            renew();
        }));
    }

    private void name(String of) {
        final TexModel m = host.model();
        final String plain = of.replace("~", "bar").replaceAll("\\s*>\\s*", "-to-").replace("+", "p").replace("-to-", ">").replace("-", "m").replace(">", "-to-").replaceAll(
            "\\s+", "").toLowerCase(java.util.Locale.ROOT);
        label = m == null || !m.byName.containsKey("fig:" + plain) ? "fig:" + plain : TexCheck.freeLabel(m, "fig:", plain);
        final boolean kept = own;
        labelField.setText(label);
        own = kept;
        if (caption.isBlank()) {
            final String tex = chosen.isEmpty() ? "" : words(of);
            captionField.setText(tex.isEmpty() ? "" : "Lowest-order diagram" + (chosen.size() > 1 ? "s" : "") + " of $" + tex + "$.");
        }
    }

    /** A process in LaTeX, read from its particles' names. */
    private static String words(String process) {
        final StringBuilder b = new StringBuilder();
        for (String w : process.strip().split("\\s+")) {
            b.append(b.isEmpty() ? "" : " ").append(w.equals(">") ? "\\to" : particle(w));
        }
        return b.toString();
    }

    private static String particle(String w) {
        final Matcher m = Pattern.compile("^([a-zA-Z]+)([+-]?)(~?)$").matcher(w);
        if (!m.matches()) {
            return FeynMarkup.toTex(w);
        }
        final String n = m.group(1), k = switch (n) {
            case "a" -> "\\gamma";
            case "mu" -> "\\mu";
            case "ta", "tau" -> "\\tau";
            case "z" -> "Z";
            case "w" -> "W";
            case "h" -> "H";
            case "ve" -> "\\nu_{e}";
            case "vm" -> "\\nu_{\\mu}";
            case "vt" -> "\\nu_{\\tau}";
            default -> n;
        };
        return m.group(3).isEmpty() ? k + (m.group(2).isEmpty() ? "" : "^{" + m.group(2) + "}") : k.contains("_") ? "\\bar{\\nu}" + k.substring(3) : "\\bar{" + k + "}";
    }

    private void again() {
        final List<Integer> was = chosen.stream().map(all::indexOf).toList();
        all.replaceAll(q -> new Drawn(q.diagram, FeynGeometry.of(q.diagram, options()), q.process));
        chosen.clear();
        was.forEach(k -> chosen.add(all.get(k)));
        renew();
    }

    private void renew() {
        sheet.revalidate();
        sheet.repaint();
        groups.repaint();
        write();
    }

    @Override
    String text() {
        if (chosen.isEmpty()) {
            return old;
        }
        final StringBuilder b = new StringBuilder("\\begin{figure}[htb]\n  \\centering\n");
        for (int k = 0; k < chosen.size(); k++) {
            if (k > 0) {
                b.append(k % 3 == 0 || chosen.size() == 4 && k == 2 ? "\n  \\medskip\n\n" : "  \\hspace{1em}\n");
            }
            final String t = FeynExport.tikz(chosen.get(k).diagram, options()).strip();
            b.append("  ").append(t.replaceAll("(?m)^%.*\\n", "").replace("\n", "\n  ").replace(",\n    };", "\n    };")).append('\n');
        }
        b.append("  \\caption{").append(caption).append("}\n  \\label{").append(label).append("}\n\\end{figure}");
        return SeditInsert.apart(d, at, b.toString());
    }

    /** The diagrams found, side by side: those in the figure are framed. */
    private final class Sheet extends JComponent {
        private static final long serialVersionUID = 1L;

        private static final int W = 170, H = 150;
        private int hot = -1;

        Sheet() {
            final MouseAdapter m = new MouseAdapter() {
                @Override
                public void mousePressed(MouseEvent e) {
                    final int k = at(e.getX(), e.getY());
                    if (k < 0) {
                        return;
                    }
                    final Drawn q = all.get(k);
                    if (e.isControlDown() || e.isShiftDown()) {
                        if (!chosen.remove(q)) {
                            chosen.add(q);
                        }
                    } else {
                        chosen.clear();
                        chosen.add(q);
                    }
                    renew();
                }

                @Override
                public void mouseMoved(MouseEvent e) {
                    final int k = at(e.getX(), e.getY());
                    if (k != hot) {
                        hot = k;
                        setToolTipText(k < 0 ? null : all.get(k).diagram.title + (all.get(k).diagram.note.isBlank() ? "" : " \u2013 " + all.get(k).diagram.note)
                            + "  (Ctrl+click: several in one figure)");
                        repaint();
                    }
                }

                @Override
                public void mouseExited(MouseEvent e) {
                    hot = -1;
                    repaint();
                }
            };
            addMouseListener(m);
            addMouseMotionListener(m);
        }

        private int across() {
            return Math.max(1, (Math.max(W, getWidth()) - 10) / W);
        }

        private int at(int x, int y) {
            final int c = (x - 6) / W, r = (y - 24) / H, k = r * across() + c;
            return y < 24 || c < 0 || c >= across() || k < 0 || k >= all.size() ? -1 : k;
        }

        @Override
        public Dimension getPreferredSize() {
            final int w = below.getViewport().getWidth(), n = Math.max(1, (Math.max(W, w) - 10) / W);
            return new Dimension(W, 30 + (all.size() + n - 1) / n * H);
        }

        @Override
        protected void paintComponent(Graphics g0) {
            final SphereCreo.Palette p = SphereCreo.palette();
            final Graphics2D g = SphereCreo.smooth(g0);
            g.setColor(p.navBg());
            g.fillRect(0, 0, getWidth(), getHeight());
            g.setFont(SphereCreo.UI);
            g.setColor(p.textDim());
            g.drawString(said, 10, 17);
            for (int k = 0; k < all.size(); k++) {
                final Rectangle r = new Rectangle(6 + k % across() * W, 24 + k / across() * H, W - 8, H - 8);
                if (g0.getClipBounds() != null && !r.intersects(g0.getClipBounds())) {
                    continue;
                }
                final boolean on = chosen.contains(all.get(k));
                g.setColor(Color.WHITE);
                g.fillRoundRect(r.x, r.y, r.width, r.height, 8, 8);
                final Graphics2D s = (Graphics2D) g.create(r.x + 4, r.y + 4, r.width - 8, r.height - 24);
                final FeynGeometry geo = all.get(k).shape;
                FeynPainter.paint(s, geo, FeynPainter.fit(geo.bounds(), r.width - 8, r.height - 24, 4, Color.BLACK, Color.WHITE));
                s.dispose();
                g.setFont(SphereCreo.SMALL);
                g.setColor(new Color(0x5A6472));
                g.drawString(SeditAssist.cut(g, all.get(k).diagram.title, r.width - 16), r.x + 8, r.y + r.height - 7);
                g.setColor(on ? EditorTheme.link() : k == hot ? p.hoverLine() : p.line());
                g.setStroke(SphereCreo.stroke(on ? 2.4f : 1f));
                g.drawRoundRect(r.x, r.y, r.width, r.height, 8, 8);
                g.setStroke(SphereCreo.stroke(1f));
            }
            g.dispose();
        }
    }
}
