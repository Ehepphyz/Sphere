package com.sphere.core.commands.components.sedit;

import com.sphere.core.commands.components.g4editor.Icons;
import com.sphere.core.commands.components.g4editor.SphereCreo;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import javax.swing.JComponent;

/** New documents: what each begins with, and the page shown while none is open. */
final class SeditNew {

    private SeditNew() {
    }

    /** A document to begin with: # marks what Tab leads through. */
    record Template(String name, String what, String icon, String file, String text) {
    }

    private static final String COMMON = """
        \\usepackage[T1]{fontenc}
        \\usepackage[utf8]{inputenc}
        \\usepackage{lmodern}
        \\usepackage{amsmath,amssymb}
        \\usepackage{graphicx,xcolor}
        \\usepackage{booktabs}
        \\usepackage{siunitx}
        """;

    /** The template a name asks for: "slides", "Analysis note", "note"; null when there is none. */
    static Template kind(String name) {
        final String n = name.strip().toLowerCase(Locale.ROOT);
        for (Template t : ALL) {
            if (!n.isEmpty() && (t.name().toLowerCase(Locale.ROOT).startsWith(n) || stem(t).startsWith(n) || t.name().toLowerCase(Locale.ROOT).endsWith(
                " " + n))) {
                return t;
            }
        }
        return null;
    }

    static String kinds() {
        final StringBuilder b = new StringBuilder();
        for (Template t : ALL) {
            b.append(b.isEmpty() ? "" : ", ").append(t.file().startsWith("notes.") ? "markdown" : stem(t));
        }
        return b.toString();
    }

    private static String stem(Template t) {
        return t.file().replaceFirst("\\..*$", "");
    }

    /** The template for a file to be, of the kind its name says: my-slides.tex begins as a talk. Null when it says none. */
    static Template named(String file) {
        final String n = file.toLowerCase(Locale.ROOT), stem = n.replaceFirst("\\.[^.]*$", "");
        for (Template t : ALL) {
            if (!t.text().isEmpty() && n.endsWith(t.file().substring(t.file().lastIndexOf('.'))) && stem.contains(stem(t).replaceFirst("s$", ""))) {
                return t;
            }
        }
        return null;
    }

    static final List<Template> ALL = List.of(
        new Template("Paper", "An article: title, abstract, sections", "paper", "paper.tex", """
            \\documentclass[11pt,a4paper]{article}
            """ + COMMON + """
            \\usepackage[margin=25mm]{geometry}
            \\usepackage[colorlinks,allcolors=blue!60!black]{hyperref}

            \\title{#}
            \\author{#}
            \\date{\\today}

            \\begin{document}
            \\maketitle

            \\begin{abstract}
              #
            \\end{abstract}

            \\section{Introduction}\\label{sec:introduction}
            #

            \\section{Method}\\label{sec:method}


            \\section{Results}\\label{sec:results}


            \\section{Conclusions}\\label{sec:conclusions}


            \\end{document}
            """),
        new Template("Analysis note", "Contents, selection, background, errors, results", "book", "note.tex", """
            \\documentclass[11pt,a4paper]{article}
            """ + COMMON + """
            \\usepackage[margin=25mm]{geometry}
            \\usepackage{subcaption}
            \\usepackage[colorlinks,allcolors=blue!60!black]{hyperref}

            % Quantities: the document prints each wherever its name stands
            \\newcommand{\\lumi}{\\ensuremath{139~\\mathrm{fb}^{-1}}}

            \\title{#}
            \\author{#}
            \\date{\\today}

            \\begin{document}
            \\maketitle
            \\tableofcontents

            \\section{Introduction}\\label{sec:introduction}
            #

            \\section{Data and simulation}\\label{sec:data}


            \\section{Event selection}\\label{sec:selection}


            \\section{Background estimate}\\label{sec:background}


            \\section{Systematic uncertainties}\\label{sec:systematics}


            \\section{Results}\\label{sec:results}


            \\section{Conclusions}\\label{sec:conclusions}


            \\appendix
            \\section{Additional material}\\label{sec:additional}


            \\end{document}
            """),
        new Template("Thesis", "A book of chapters", "references", "thesis.tex", """
            \\documentclass[12pt,a4paper,twoside,openright]{book}
            """ + COMMON + """
            \\usepackage[inner=30mm,outer=25mm,top=25mm,bottom=30mm]{geometry}
            \\usepackage{subcaption}
            \\usepackage[colorlinks,allcolors=blue!60!black]{hyperref}

            \\title{#}
            \\author{#}
            \\date{\\today}

            \\begin{document}
            \\frontmatter
            \\maketitle
            \\tableofcontents

            \\mainmatter
            \\chapter{Introduction}\\label{ch:introduction}
            #

            \\chapter{Theory}\\label{ch:theory}


            \\chapter{Experiment}\\label{ch:experiment}


            \\chapter{Analysis}\\label{ch:analysis}


            \\chapter{Results}\\label{ch:results}


            \\chapter{Conclusions}\\label{ch:conclusions}


            \\backmatter

            \\end{document}
            """),
        new Template("Slides", "A talk, page after page", "slide", "slides.tex", """
            \\documentclass[aspectratio=169,11pt]{beamer}
            \\usepackage[T1]{fontenc}
            \\usepackage[utf8]{inputenc}
            \\usepackage{amsmath,amssymb}
            \\usepackage{graphicx,booktabs}
            \\usetheme{default}
            \\usecolortheme{seahorse}
            \\setbeamertemplate{navigation symbols}{}
            \\setbeamertemplate{footline}[frame number]

            \\title{#}
            \\author{#}
            \\date{\\today}

            \\begin{document}

            \\begin{frame}
              \\titlepage
            \\end{frame}

            \\begin{frame}{#}
              \\begin{itemize}
                \\item #
              \\end{itemize}
            \\end{frame}

            \\begin{frame}{Conclusions}
              \\begin{itemize}
                \\item
              \\end{itemize}
            \\end{frame}

            \\end{document}
            """),
        new Template("Letter", "", "letter", "letter.tex", """
            \\documentclass[11pt,a4paper]{letter}
            \\usepackage[T1]{fontenc}
            \\usepackage[utf8]{inputenc}
            \\usepackage{lmodern}
            \\usepackage[margin=25mm]{geometry}

            \\signature{#}
            \\address{#}

            \\begin{document}
            \\begin{letter}{#}

            \\opening{Dear #,}

            #

            \\closing{Yours sincerely,}

            \\end{letter}
            \\end{document}
            """),
        new Template("Diagram", "A Feynman diagram on a page of its size", "feynman", "diagram.tex", """
            % !TeX program = lualatex
            \\documentclass[border=4pt]{standalone}
            \\usepackage[compat=1.1.0]{tikz-feynman}

            \\begin{document}
            \\feynmandiagram [horizontal=a to b] {
              i1 [particle=\\(e^{-}\\)] -- [fermion] a -- [fermion] i2 [particle=\\(e^{+}\\)],
              a -- [photon, edge label=\\(\\gamma\\)] b,
              f1 [particle=\\(\\mu^{+}\\)] -- [fermion] b -- [fermion] f2 [particle=\\(\\mu^{-}\\)],
            };
            \\end{document}
            """),
        new Template("Formula or drawing", "A page of the size of what it holds", "figure", "drawing.tex", """
            \\documentclass[border=4pt]{standalone}
            \\usepackage{amsmath,amssymb}
            \\usepackage{tikz}

            \\begin{document}
            $\\displaystyle #$
            \\end{document}
            """),
        new Template("Markdown", "Notes, typeset as a paper is", "markdown", "notes.md", """
            \uE001 #

            #

            \uE001\uE001 Results

            | Process | Events | Error |
            |:--------|-------:|------:|
            | Signal  |        |       |

            $$
            m^2 = E^2 - p^2
            $$
            """),
        new Template("Text", "", "paper", "text.txt", ""));

    /** The page shown while no document is open: what to begin, what was open before. */
    static final class Start extends JComponent {
        private static final long serialVersionUID = 1L;

        private final transient List<Path> recent = new ArrayList<>();
        private final transient List<Rectangle> tiles = new ArrayList<>(), lines = new ArrayList<>();
        private int hotTile = -1, hotLine = -1;

        Start(Consumer<Template> fresh, Consumer<Path> open) {
            setOpaque(true);
            final MouseAdapter m = new MouseAdapter() {
                @Override
                public void mouseMoved(MouseEvent e) {
                    final int t = in(tiles, e), l = in(lines, e);
                    if (t != hotTile || l != hotLine) {
                        hotTile = t;
                        hotLine = l;
                        setCursor(Cursor.getPredefinedCursor(t >= 0 || l >= 0 ? Cursor.HAND_CURSOR : Cursor.DEFAULT_CURSOR));
                        setToolTipText(l >= 0 && l < recent.size() ? recent.get(l).toString() : null);
                        repaint();
                    }
                }

                @Override
                public void mousePressed(MouseEvent e) {
                    final int t = in(tiles, e), l = in(lines, e);
                    if (t >= 0) {
                        fresh.accept(ALL.get(t));
                    } else if (l >= 0) {
                        open.accept(recent.get(l));
                    }
                }

                @Override
                public void mouseExited(MouseEvent e) {
                    hotTile = hotLine = -1;
                    repaint();
                }
            };
            addMouseListener(m);
            addMouseMotionListener(m);
        }

        private static int in(List<Rectangle> l, MouseEvent e) {
            for (int k = 0; k < l.size(); k++) {
                if (l.get(k).contains(e.getPoint())) {
                    return k;
                }
            }
            return -1;
        }

        /** The documents open before, the last first. */
        void recent(List<Path> files) {
            recent.clear();
            files.stream().limit(12).forEach(recent::add);
            repaint();
        }

        @Override
        public Dimension getPreferredSize() {
            return new Dimension(700, 520);
        }

        @Override
        protected void paintComponent(Graphics g0) {
            final SphereCreo.Palette p = SphereCreo.palette();
            final Graphics2D g = SphereCreo.smooth(g0);
            g.setColor(p.window());
            g.fillRect(0, 0, getWidth(), getHeight());
            tiles.clear();
            lines.clear();
            final Font head = SphereCreo.BIG.deriveFont(17f);
            final int x0 = 36, y0 = 40;
            final boolean two = getWidth() > 720;
            final int left = two ? (int) (getWidth() * 0.58) : getWidth() - 40, across = Math.max(1, (left - x0) / 190), w = (left - x0) / across - 10;
            g.setFont(head);
            g.setColor(p.text());
            g.drawString("New document", x0, y0);
            for (int k = 0; k < ALL.size(); k++) {
                final Rectangle r = new Rectangle(x0 + k % across * (w + 10), y0 + 20 + k / across * 78, w, 68);
                tiles.add(r);
                g.setColor(k == hotTile ? p.hover() : p.ribbonTop());
                g.fillRoundRect(r.x, r.y, r.width, r.height, 8, 8);
                g.setColor(k == hotTile ? p.hoverLine() : p.line());
                g.drawRoundRect(r.x, r.y, r.width, r.height, 8, 8);
                SeditIcons.of(32, ALL.get(k).icon).paintIcon(this, g, r.x + 12, r.y + 18);
                g.setFont(SphereCreo.UI_BOLD);
                g.setColor(p.text());
                g.drawString(ALL.get(k).name, r.x + 54, r.y + (ALL.get(k).what.isEmpty() ? 38 : 28));
                g.setFont(SphereCreo.SMALL);
                g.setColor(p.textDim());
                final String what = ALL.get(k).what;
                int cut = what.length();
                if (g.getFontMetrics().stringWidth(what) > w - 62) {
                    cut = what.lastIndexOf(' ');
                    while (cut > 0 && g.getFontMetrics().stringWidth(what.substring(0, cut)) > w - 62) {
                        cut = what.lastIndexOf(' ', cut - 1);
                    }
                    cut = cut <= 0 ? what.length() : cut;
                }
                g.drawString(what.substring(0, cut), r.x + 54, r.y + 43);
                if (cut < what.length()) {
                    g.drawString(SeditAssist.cut(g, what.substring(cut).strip(), w - 62), r.x + 54, r.y + 57);
                }
            }
            final int x = two ? left + 20 : x0, y = two ? y0 : y0 + 60 + (ALL.size() + across - 1) / across * 78;
            g.setFont(head);
            g.setColor(p.text());
            g.drawString("Open again", x, y);
            for (int k = 0; k < recent.size(); k++) {
                final Rectangle r = new Rectangle(x - 8, y + 14 + k * 40, Math.max(200, getWidth() - x - 20), 38);
                lines.add(r);
                if (k == hotLine) {
                    g.setColor(p.hover());
                    g.fillRoundRect(r.x, r.y, r.width, r.height, 6, 6);
                }
                final Path f = recent.get(k);
                final String name = f.getFileName().toString().toLowerCase(Locale.ROOT);
                SeditIcons.of(16, name.endsWith(".md") ? "markdown" : name.endsWith(".bib") ? "references" : "paper").paintIcon(this, g, r.x + 8, r.y + 11);
                g.setFont(SphereCreo.UI_BOLD);
                g.setColor(p.text());
                g.drawString(SeditAssist.cut(g, f.getFileName().toString(), r.width - 40), r.x + 32, r.y + 16);
                g.setFont(SphereCreo.SMALL);
                g.setColor(p.textDim());
                g.drawString(SeditAssist.cut(g, when(f) + f.getParent(), r.width - 40), r.x + 32, r.y + 31);
            }
            if (recent.isEmpty()) {
                g.setFont(SphereCreo.UI);
                g.setColor(p.textDim());
                g.drawString("What you write will be listed here.", x, y + 30);
                g.drawString("Files can be dropped on this window too.", x, y + 50);
            }
            g.dispose();
        }

        private static String when(Path f) {
            try {
                final LocalDate d = Files.getLastModifiedTime(f).toInstant().atZone(ZoneId.systemDefault()).toLocalDate();
                return (d.equals(LocalDate.now()) ? "today" : d.format(DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH))) + "   ";
            } catch (IOException e) {
                return "";
            }
        }
    }

    static javax.swing.Icon icon(Template t) {
        return t.icon.equals("paper") ? Icons.file(16, "new") : SeditIcons.of(16, t.icon);
    }
}
