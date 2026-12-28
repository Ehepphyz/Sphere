package com.sphere.core.commands.components.sedit;

import com.sphere.core.commands.components.editor.EditorTheme;
import com.sphere.core.commands.components.editor.FuzzyMatcher;
import com.sphere.core.commands.components.sedit.TexModel.Entry;
import com.sphere.core.commands.components.sedit.TexModel.Label;
import com.sphere.core.commands.components.sedit.TexModel.Zone;
import com.sphere.core.commands.components.spdf.SpdfReader;
import com.sphere.fonts.FontLoader;
import java.awt.BasicStroke;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.Window;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.KeyAdapter;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.imageio.ImageIO;
import javax.swing.JComponent;
import javax.swing.JWindow;
import javax.swing.SwingUtilities;
import javax.swing.Timer;

/**
 * Helps at the place where one writes. Commands, environments, references, citations, files, packages and units are
 * completed from what the document holds, each shown as it will look: the symbol, the equation behind a label, the
 * picture of a figure. The formula under the caret is drawn as it is typed. A mouse at rest is told what it stands on,
 * with the corrections there.
 */
final class SeditAssist {

    /** What the helper asks of the window. */
    interface Host {
        TexModel model();

        /** The problems of a place, with what can be done. */
        List<TexCheck.Problem> problems(SeditDoc d, int offset);

        void fix(TexCheck.Fix f);

        void need(SeditDoc d, String packages);
    }

    /** One thing offered: what it is called, what it is, what it writes; from where the text is replaced. */
    private record Item(String name, String right, String what, String code, String pkg, Object look, boolean after) {
    }

    private static final int ROW = 24, ROWS = 11, WIDE = 520;

    private final SeditDoc d;
    private final Host host;
    private final Popup popup = new Popup();
    private JWindow window;
    private List<Item> items = List.of();
    private int chosen, top, from;
    private String typed = "";
    private int versionSeen;
    private boolean accepting;

    private final Card preview = new Card(), hover = new Card();
    private final Timer rest;
    private Point mouse = new Point();
    static boolean live = com.sphere.core.commands.components.editor.EditorState.flag("sedit.preview", true);

    SeditAssist(SeditDoc d, Host host) {
        this.d = d;
        this.host = host;
        versionSeen = d.version();
        d.pane.addKeyListener(new KeyAdapter() {
            @Override
            public void keyPressed(KeyEvent e) {
                key(e);
            }

            @Override
            public void keyReleased(KeyEvent e) {
                if (e.getKeyCode() == KeyEvent.VK_CONTROL) {
                    d.pane.setLink(-1, -1);
                }
            }
        });
        d.pane.addFocusListener(new FocusAdapter() {
            @Override
            public void focusLost(FocusEvent e) {
                close();
                hover.setVisible(false);
            }
        });
        d.tab(() -> {
            if (open() && !items.isEmpty()) {
                accept();
                return true;
            }
            return false;
        });
        d.bind("control SPACE", () -> offer(true));
        for (Card c : new Card[] {preview, hover}) {
            c.setVisible(false);
            d.layers.add(c, Integer.valueOf(c == hover ? 170 : 160));
        }
        rest = new Timer(380, e -> hovering());
        rest.setRepeats(false);
        final MouseAdapter m = new MouseAdapter() {
            @Override
            public void mouseMoved(MouseEvent e) {
                if (hover.isVisible()) {
                    final Rectangle r = new Rectangle(hover.getBounds());
                    r.grow(14, 22);
                    final Point p = SwingUtilities.convertPoint(d.pane, e.getPoint(), d.layers);
                    if (r.contains(p) && !hover.acts.isEmpty()) {
                        return;
                    }
                    if (mouse.distance(e.getPoint()) > 12) {
                        hover.setVisible(false);
                    }
                }
                if (mouse.distance(e.getPoint()) > 2) {
                    mouse = e.getPoint();
                    rest.restart();
                }
            }

            @Override
            public void mouseExited(MouseEvent e) {
                rest.stop();
            }

            @Override
            public void mousePressed(MouseEvent e) {
                rest.stop();
                hover.setVisible(false);
                close();
            }
        };
        d.pane.addMouseListener(m);
        d.pane.addMouseMotionListener(m);
        d.scroll.getViewport().addChangeListener(e -> {
            hover.setVisible(false);
            show(false);
        });
    }

    // ------------------------------------------------------------------
    // When
    // ------------------------------------------------------------------

    /** The text changed: what is being written is completed. */
    void edited() {
        if (accepting || d.version() == versionSeen) {
            return;
        }
        versionSeen = d.version();
        hover.setVisible(false);
        rest.stop();
        SwingUtilities.invokeLater(() -> offer(false));
    }

    /** The caret moved, or the document was read again: the formula under it is drawn. */
    void moved() {
        if (open() && (d.pane.getCaretPosition() < from || d.pane.getCaretPosition() > from + typed.length() + 1)) {
            close();
        }
        show(true);
    }

    boolean open() {
        return window != null && window.isVisible();
    }

    void close() {
        if (window != null) {
            window.setVisible(false);
        }
        items = List.of();
    }

    void dispose() {
        rest.stop();
        if (window != null) {
            window.dispose();
        }
    }

    private void key(KeyEvent e) {
        if (!open()) {
            return;
        }
        switch (e.getKeyCode()) {
            case KeyEvent.VK_DOWN -> choose(chosen + 1);
            case KeyEvent.VK_UP -> choose(chosen - 1);
            case KeyEvent.VK_PAGE_DOWN -> choose(Math.min(items.size() - 1, chosen + ROWS));
            case KeyEvent.VK_PAGE_UP -> choose(Math.max(0, chosen - ROWS));
            case KeyEvent.VK_ENTER -> accept();
            case KeyEvent.VK_ESCAPE, KeyEvent.VK_LEFT, KeyEvent.VK_RIGHT -> {
                close();
                if (e.getKeyCode() != KeyEvent.VK_ESCAPE) {
                    return;
                }
            }
            default -> {
                return;
            }
        }
        e.consume();
    }

    private void choose(int k) {
        chosen = Math.floorMod(k, Math.max(1, items.size()));
        top = Math.max(Math.min(top, chosen), chosen - ROWS + 1);
        popup.fit();
    }

    // ------------------------------------------------------------------
    // What
    // ------------------------------------------------------------------

    private static final Pattern ARGUMENT = Pattern.compile("\\\\([A-Za-z]+)\\*?((?:\\[[^\\]]*\\]|\\{[^{}]*\\})*)\\{([^{}]*)$");
    private static final Pattern COMMAND = Pattern.compile("(?<!\\\\)\\\\([A-Za-z]*)$");
    private static final Pattern OPTION = Pattern.compile("\\\\(includegraphics|begin\\{(?:figure|table)\\*?\\})\\[([^\\]]*)$");
    private static final Map<String, String> STYLES = new LinkedHashMap<>();

    static {
        for (String s : ("unsrt|In the order of the citations\nplain|By author\nJHEP|The style of JHEP, with links\nunsrtnat|natbib, in the"
            + " order of the citations\nplainnat|natbib, by author\nabbrvnat|natbib, names shortened\napsrev4-2|The style of Physical"
            + " Review\nelsarticle-num|The style of Elsevier\nalpha|Labels of letters and years\nabbrv|Names shortened\nieeetr|The style of"
            + " IEEE").split("\n")) {
            STYLES.put(s.substring(0, s.indexOf('|')), s.substring(s.indexOf('|') + 1));
        }
    }

    /** Offers what can stand at the caret; asked says the keys asked for it. */
    private void offer(boolean asked) {
        final int at = d.pane.getCaretPosition();
        final String t = d.text();
        if (d.mode == SeditDoc.Mode.TEXT || d.mode == SeditDoc.Mode.BIB || at != d.pane.getSelectionEnd() || at > t.length()) {
            close();
            return;
        }
        final int line = t.lastIndexOf('\n', at - 1) + 1;
        final String s = t.substring(Math.max(line, at - 400), at);
        final int cut = s.replaceAll("\\\\.", "xx").indexOf('%');
        final TexModel m = host.model();
        List<Item> all = List.of();
        final Matcher arg = ARGUMENT.matcher(s), command = COMMAND.matcher(s), option = OPTION.matcher(s);
        if (cut >= 0 && !asked) {
            close();
            return;
        }
        boolean now = asked;
        if (option.find()) {
            typed = option.group(2).substring(option.group(2).lastIndexOf(',') + 1).strip();
            all = options(option.group(1).startsWith("includegraphics"));
        } else if (command.find()) {
            typed = command.group(1);
            all = commands(m, d.math(at), t);
            now |= !typed.isEmpty();
        } else if (arg.find()) {
            String in = arg.group(3);
            final String c = arg.group(1);
            final boolean several = c.matches("[A-Za-z]*cite[a-z]*|[cC]ref|usepackage|RequirePackage|bibliography");
            in = several ? in.substring(in.lastIndexOf(',') + 1).stripLeading() : in;
            typed = in;
            all = arguments(m, c, arg.group(2), at, t);
            now |= !all.isEmpty();
        }
        if (all.isEmpty() || !now) {
            close();
            return;
        }
        from = at - typed.length();
        items = rank(all, typed);
        // a word written to its end needs no more help
        if (items.isEmpty() || !asked && items.size() == 1 && items.get(0).name.equals(typed) && items.get(0).code.equals("\\" + typed)) {
            close();
            return;
        }
        chosen = 0;
        top = 0;
        popup.fit();
        popup();
    }

    private static List<Item> rank(List<Item> all, String q) {
        if (q.isEmpty()) {
            return all.size() > 400 ? all.subList(0, 400) : all;
        }
        final Map<Item, Integer> score = new HashMap<>();
        final String low = q.toLowerCase(Locale.ROOT);
        int order = 0;
        for (Item i : all) {
            int s = FuzzyMatcher.score(q, i.name, null);
            if (s != FuzzyMatcher.NO_MATCH) {
                s += i.name.equals(q) ? 10_000 : i.name.startsWith(q) ? 4000 - i.name.length() : i.name.toLowerCase(Locale.ROOT).startsWith(
                    low) ? 2000 : 0;
            } else if (q.length() > 2 && i.what.toLowerCase(Locale.ROOT).contains(low)) {
                // a citation is looked for by its author or its title, a command by what it does
                s = -200;
            } else {
                continue;
            }
            score.put(i, s - order++ / 40);
        }
        final List<Item> out = new ArrayList<>(score.keySet());
        out.sort((a, b) -> score.get(b) - score.get(a) != 0 ? score.get(b) - score.get(a) : a.name.compareTo(b.name));
        return out;
    }

    private List<Item> commands(TexModel m, boolean math, String t) {
        final List<Item> symbols = new ArrayList<>(), commands = new ArrayList<>(), own = new ArrayList<>(), out = new ArrayList<>();
        final Set<String> used = new HashSet<>();
        if (m != null) {
            for (TexModel.Use u : m.uses) {
                used.add(u.name());
            }
            for (TexModel.Defined f : m.defined.values()) {
                if (f.name().matches("[A-Za-z]+")) {
                    final StringBuilder a = new StringBuilder();
                    for (int k = 0; f.macro() != null && k < f.macro().args(); k++) {
                        a.append("{#}");
                    }
                    final String body = f.macro() == null ? "" : f.macro().body();
                    own.add(new Item(f.name(), "yours", body.isBlank() ? "Defined in this document" : TexModel.shorten(body.strip(), 70), "\\"
                        + f.name() + a, "", body.isBlank() || body.contains("#") ? null : TexMath.set(body, 15, false, m.macros), false));
                }
            }
        }
        for (TexWords.Symbol s : TexWords.symbols().values()) {
            if (s.name().matches("[A-Za-z]+")) {
                symbols.add(new Item(s.name(), s.group(), "", math ? "\\" + s.name() : "$\\" + s.name() + "$", s.pkg(), s, false));
            }
        }
        for (TexWords.Command c : TexWords.commands().values()) {
            commands.add(new Item(c.name(), c.args().replace("#", ""), c.what(), "\\" + c.name() + c.args(), c.pkg(), null, false));
        }
        // the environments have their names too: \eq finds \begin{equation}
        for (TexWords.Environment e : TexWords.environments().values()) {
            if (!math && !e.name().endsWith("*") && !e.name().equals("document")) {
                commands.add(new Item(e.name(), "environment", e.what(), environment(e), e.pkg(), null, false));
            }
        }
        out.addAll(own);
        // what the document uses already comes first
        for (List<Item> l : math ? List.of(symbols, commands) : List.of(commands, symbols)) {
            for (int pass = 0; pass < 2; pass++) {
                for (Item i : l) {
                    if (used.contains(i.name) == (pass == 0)) {
                        out.add(i);
                    }
                }
            }
        }
        return out;
    }

    static String environment(TexWords.Environment e) {
        String body = e.body();
        if (e.name().startsWith("figure")) {
            body = body.replaceFirst("#", "\\\\includegraphics[width=0.8\\\\textwidth]{#}");
        } else if (e.name().startsWith("table") && !e.name().startsWith("tablu")) {
            body = body.substring(0, body.lastIndexOf('#')) + "\\begin{tabular}{#}\n  # & # \\\\\n\\end{tabular}";
        }
        return "\\begin{" + e.name() + "}" + e.args() + "\n  " + body.replace("\n", "\n  ") + "\n\\end{" + e.name() + "}";
    }

    private static List<Item> options(boolean picture) {
        final List<Item> out = new ArrayList<>();
        final String[] all = picture ? new String[] {"width=0.8\\textwidth|The width, of the text's", "width=\\linewidth|As wide as the line",
            "width=0.48\\textwidth|For two side by side", "height=5cm|The height", "scale=0.5|A scale", "angle=90|Turned",
            "trim=0 0 0 0, clip|What is cut: left, bottom, right, top", "page=2|A page of a PDF"}
            : new String[] {"htb|Here, or at the top, or at the foot", "t|At the top of a page", "b|At the foot of a page",
                "p|On a page of floats", "h!|Here, if LaTeX can", "H|Here and nowhere else (package float)"};
        for (String s : all) {
            final String code = s.substring(0, s.indexOf('|'));
            out.add(new Item(code, "", s.substring(s.indexOf('|') + 1), code, code.equals("H") ? "float" : "", null, false));
        }
        return out;
    }

    private List<Item> arguments(TexModel m, String command, String before, int at, String t) {
        final List<Item> out = new ArrayList<>();
        switch (command) {
            case "begin" -> {
                if (m != null) {
                    for (String e : m.ownEnvs) {
                        out.add(new Item(e, "yours", "Defined in this document", "\\begin{" + e + "}\n  #\n\\end{" + e + "}", "", null, true));
                    }
                }
                for (TexWords.Environment e : TexWords.environments().values()) {
                    out.add(new Item(e.name(), e.pkg().split(",")[0], e.what(), environment(e), e.pkg(), null, true));
                }
            }
            case "end" -> {
                final String open = begun(t, at);
                if (open != null) {
                    out.add(new Item(open, "open", "The environment begun above", open, "", null, true));
                }
            }
            case "usepackage", "RequirePackage" -> {
                for (TexWords.Package p : TexWords.packages().values()) {
                    out.add(new Item(p.name(), m != null && m.packages.containsKey(p.name()) ? "loaded" : "", p.what(), p.name(), "", null,
                        true));
                }
            }
            case "documentclass" -> {
                for (String c : "article|A paper or a note\nreport|A report, with chapters\nbook|A book\nletter|A letter\nbeamer|Slides\nrevtex4-2"
                    .concat("|Physical Review\nelsarticle|Elsevier\nstandalone|A figure alone\nscrartcl|A paper, KOMA-Script\nscrreprt|"
                        + "A report, KOMA-Script\nmemoir|Books and theses").split("\n")) {
                    out.add(new Item(c.substring(0, c.indexOf('|')), "", c.substring(c.indexOf('|') + 1), c.substring(0, c.indexOf('|')), "",
                        null, true));
                }
            }
            case "includegraphics" -> files(m, out, "png|jpe?g|pdf|eps", true);
            case "input", "include", "subfile" -> files(m, out, "tex", false);
            case "addbibresource", "bibliography" -> files(m, out, "bib", false);
            case "bibliographystyle" -> STYLES.forEach((k, v) -> out.add(new Item(k, "", v, k, "", null, true)));
            case "label" -> {
                final String l = proposal(m, at);
                if (l != null) {
                    out.add(new Item(l, "new", "From what it names", l, "", null, true));
                }
            }
            case "si", "unit", "SI", "qty", "SIrange" -> {
                if (command.matches("si|unit") || before.contains("{")) {
                    for (String u : "GeV|TeV|MeV|keV|eV|fb^{-1}|pb^{-1}|fb|pb|mb|GeV^{2}|mm|cm|m|ns|ps|s|kHz|MHz|Hz|T|K|kg|mrad|rad|\\percent|\\degree"
                        .split("\\|")) {
                        out.add(new Item(u, "", TexMath.unit(u), u, "", null, true));
                    }
                }
            }
            case "color", "textcolor", "colorbox" -> {
                if (before.isEmpty()) {
                    for (String c : "red blue green!50!black orange purple teal gray black white cyan magenta brown violet olive".split(" ")) {
                        out.add(new Item(c, "", "", c, "", TexMath.color(c), true));
                    }
                }
            }
            default -> {
                if (command.matches("[A-Za-z]*ref") && !command.equals("href") && m != null) {
                    final Set<String> done = new HashSet<>();
                    final boolean equation = command.equals("eqref");
                    for (int pass = 0; pass < 2; pass++) {
                        for (Label l : m.labels) {
                            if (equation == (l.kind().equals("equation")) == (pass == 0) && done.add(l.name())) {
                                out.add(new Item(l.name(), kind(l), about(l), l.name(), "", l, true));
                            }
                        }
                    }
                } else if (command.matches("[A-Za-z]*cite[a-z]*") && m != null) {
                    for (Entry e : m.entries.values()) {
                        out.add(new Item(e.key(), e.get("year"), e.line(), e.key(), "", e, true));
                    }
                }
            }
        }
        return out;
    }

    /** The label that the place of the caret calls for: after the title of its section, its caption, its equation. */
    private String proposal(TexModel m, int at) {
        if (m == null) {
            return null;
        }
        final TexModel.Node n = m.nodeAt(d.path(), at);
        if (n == null) {
            return null;
        }
        final String prefix = switch (n.sort) {
            case FIGURE -> "fig:";
            case TABLE -> "tab:";
            case EQUATION -> "eq:";
            case SECTION, ABSTRACT -> "sec:";
            case ALGORITHM -> "alg:";
            case LISTING -> "lst:";
            default -> "";
        };
        return prefix.isEmpty() ? null : TexCheck.freeLabel(m, prefix, n.sort == TexModel.Sort.EQUATION && n.parent != null ? n.parent.title
            : n.title);
    }

    private static String begun(String t, int at) {
        final Matcher m = Pattern.compile("\\\\(begin|end)\\{([A-Za-z]+\\*?)\\}").matcher(t).region(0, at);
        final List<String> open = new ArrayList<>();
        while (m.find()) {
            if (m.group(1).equals("begin")) {
                open.add(m.group(2));
            } else {
                final int k = open.lastIndexOf(m.group(2));
                if (k >= 0) {
                    open.subList(k, open.size()).clear();
                }
            }
        }
        return open.isEmpty() ? null : open.get(open.size() - 1);
    }

    private void files(TexModel m, List<Item> out, String endings, boolean pictures) {
        final Path dir = m != null ? m.folder() : d.path().toAbsolutePath().getParent();
        final Map<String, Path> all = new TreeMap<>();
        walk(dir, dir, endings, 0, all);
        all.forEach((n, p) -> {
            final String name = endings.equals("tex") || endings.equals("bib") && !n.contains("/") ? n.replaceFirst("\\.[A-Za-z]+$", "") : n;
            out.add(new Item(name, size(p), pictures ? "Picture" : "File", name, pictures ? "graphicx" : "", pictures ? p : null, true));
        });
    }

    private void walk(Path root, Path dir, String endings, int depth, Map<String, Path> out) {
        try (var s = Files.newDirectoryStream(dir)) {
            for (Path p : s) {
                final String n = String.valueOf(p.getFileName());
                if (out.size() > 400 || n.startsWith(".")) {
                    continue;
                }
                if (Files.isDirectory(p)) {
                    if (depth < 3) {
                        walk(root, p, endings, depth + 1, out);
                    }
                } else if (n.toLowerCase(Locale.ROOT).matches(".*\\.(?:" + endings + ")") && !p.equals(d.file) && !(endings.contains("pdf")
                    && Files.exists(p.resolveSibling(n.replaceFirst("\\.[a-z]+$", ".tex"))))) {
                    out.put(root.relativize(p).toString().replace('\\', '/'), p);
                }
            }
        } catch (IOException | RuntimeException e) {
            // a folder that cannot be read offers nothing
        }
    }

    private static String size(Path p) {
        try {
            final long n = Files.size(p);
            return n < 1024 ? n + " B" : n < 1 << 20 ? n / 1024 + " kB" : String.format(Locale.ROOT, "%.1f MB", n / 1048576.0);
        } catch (IOException e) {
            return "";
        }
    }

    static String kind(Label l) {
        final String k = switch (l.kind()) {
            case "equation" -> "Eq.";
            case "figure", "subfigure" -> "Fig.";
            case "table", "subtable" -> "Table";
            case "section" -> "Sec.";
            default -> l.kind().isEmpty() ? "" : l.kind().substring(0, 1).toUpperCase(Locale.ROOT) + l.kind().substring(1);
        };
        return (k + " " + l.number()).strip();
    }

    /** What a label names, in words: the caption, the title, or for an equation the section it stands in. */
    private static String about(Label l) {
        TexModel.Node n = l.owner();
        while (l.kind().equals("equation") && n != null && n.sort == TexModel.Sort.EQUATION) {
            n = n.parent;
        }
        return n == null ? "" : l.kind().equals("equation") ? n.title.isEmpty() ? "" : "in " + n.title : n.title;
    }

    private void accept() {
        if (items.isEmpty()) {
            return;
        }
        final Item i = items.get(chosen);
        final String t = d.text();
        final int at = d.pane.getCaretPosition(), start = from;
        accepting = true;
        close();
        try {
            if (i.after && !i.code.startsWith("\\begin")) {
                // the name goes into its braces, and the caret after them
                final boolean closed = at < t.length() && t.charAt(at) == '}';
                d.pane.atomic(() -> d.replace(start, at, i.code + (closed ? "" : "}")));
                d.pane.setCaretPosition(start + i.code.length() + 1);
            } else if (i.after) {
                final int back = t.lastIndexOf("\\begin", start), end = at < t.length() && t.charAt(at) == '}' ? at + 1 : at;
                d.insert(i.code, false, back, end, "");
            } else {
                final boolean name = start > 0 && t.charAt(start - 1) == '\\' && i.code.startsWith("\\") || i.code.startsWith("$\\");
                final int a = name ? start - 1 : start;
                final boolean letter = i.code.matches("\\\\[A-Za-z]+") && at < t.length() && Character.isLetter(t.charAt(at));
                d.insert(letter ? i.code + " " : i.code, false, a, at, "");
            }
            if (!i.pkg.isEmpty()) {
                host.need(d, i.pkg);
            }
        } finally {
            accepting = false;
            versionSeen = d.version();
        }
        if (i.code.endsWith("{#}") || i.code.contains("{#")) {
            // a command whose argument is known goes on being helped
            SwingUtilities.invokeLater(() -> offer(false));
        }
        show(true);
    }

    // ------------------------------------------------------------------
    // The list
    // ------------------------------------------------------------------

    private void popup() {
        final Window owner = SwingUtilities.getWindowAncestor(d);
        final Rectangle r = d.where(Math.max(0, from));
        if (owner == null || r == null || !d.pane.isShowing()) {
            return;
        }
        if (window == null) {
            window = new JWindow(owner);
            window.setFocusableWindowState(false);
            window.setType(Window.Type.POPUP);
            window.getContentPane().setLayout(new BorderLayout());
            window.getContentPane().add(popup);
        }
        window.pack();
        final Dimension p = popup.getPreferredSize();
        final Point at = new Point(r.x - 34, r.y + r.height + 3);
        SwingUtilities.convertPointToScreen(at, d.pane);
        final Rectangle screen = d.getGraphicsConfiguration().getBounds();
        if (at.y + p.height > screen.y + screen.height - 40) {
            at.y -= p.height + r.height + 6;
        }
        at.x = Math.max(screen.x, Math.min(at.x, screen.x + screen.width - p.width));
        window.setLocation(at);
        window.setVisible(true);
        show(false);
    }

    /** The list and, under it, what is chosen as it will look. */
    final class Popup extends JComponent {
        private static final long serialVersionUID = 1L;

        private final transient Map<Item, Object> looks = new HashMap<>();

        Popup() {
            final MouseAdapter m = new MouseAdapter() {
                @Override
                public void mousePressed(MouseEvent e) {
                    final int k = top + e.getY() / ROW;
                    if (e.getY() < Math.min(ROWS, items.size()) * ROW && k < items.size()) {
                        chosen = k;
                        accept();
                    }
                }

                @Override
                public void mouseMoved(MouseEvent e) {
                    final int k = top + e.getY() / ROW;
                    if (e.getY() < Math.min(ROWS, items.size()) * ROW && k < items.size() && k != chosen) {
                        chosen = k;
                        fit();
                    }
                }
            };
            addMouseListener(m);
            addMouseMotionListener(m);
            addMouseWheelListener(e -> {
                top = Math.max(0, Math.min(Math.max(0, items.size() - ROWS), top + e.getWheelRotation() * 3));
                repaint();
            });
        }

        void fit() {
            if (looks.size() > 400) {
                looks.clear();
            }
            setPreferredSize(new Dimension(WIDE, Math.min(ROWS, items.size()) * ROW + foot() + 2));
            if (window != null) {
                window.pack();
            }
            repaint();
        }

        private Object look(Item i) {
            if (i.look instanceof Label l && l.kind().equals("equation")) {
                return looks.computeIfAbsent(i, k -> drawn(l, 17));
            }
            if (i.look instanceof Path p) {
                return thumbnail(p, 240, this::fit);
            }
            return i.look;
        }

        private int foot() {
            if (items.isEmpty()) {
                return 0;
            }
            final Item i = items.get(Math.min(chosen, items.size() - 1));
            final Object o = look(i);
            final int words = i.what.isEmpty() ? 0 : 22;
            if (i.look instanceof Label && o instanceof TexMath.Formula f) {
                return 14 + (int) (f.height + f.depth);
            }
            if (o instanceof BufferedImage b) {
                return 14 + b.getHeight();
            }
            if (i.look instanceof Entry) {
                return 60;
            }
            return i.look instanceof TexMath.Formula f ? Math.max(words, 12 + (int) (f.height + f.depth)) : words;
        }

        @Override
        protected void paintComponent(Graphics g0) {
            final Graphics2D g = (Graphics2D) g0.create();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_LCD_HRGB);
            g.setColor(EditorTheme.popupBackground());
            g.fillRect(0, 0, getWidth(), getHeight());
            final Font bold = FontLoader.getGlobalFont(Font.PLAIN, 13), small = FontLoader.getGlobalFont(Font.PLAIN, 11);
            final Color ink = EditorTheme.foreground(), dim = EditorTheme.textMuted();
            for (int k = 0; k < Math.min(ROWS, items.size() - top); k++) {
                final Item i = items.get(top + k);
                final int y = k * ROW + 1;
                if (top + k == chosen) {
                    g.setColor(EditorTheme.popupSelection());
                    g.fillRect(1, y, getWidth() - 2, ROW);
                }
                glyph(g, i, 6, y, ink, dim);
                g.setFont(small);
                final FontMetrics f = g.getFontMetrics();
                final int right = getWidth() - 10 - f.stringWidth(i.right);
                g.setColor(dim);
                g.drawString(i.right, right, y + 16);
                g.setFont(bold);
                name(g, i.name, 34, y + 17, right - 10, ink);
            }
            if (items.size() > ROWS) {
                final int h = ROWS * ROW, bar = Math.max(18, h * ROWS / items.size());
                g.setColor(EditorTheme.alpha(ink, 60));
                g.fillRoundRect(getWidth() - 5, 1 + (h - bar) * top / Math.max(1, items.size() - ROWS), 3, bar, 3, 3);
            }
            final int foot = foot(), y = Math.min(ROWS, items.size()) * ROW + 1;
            if (foot > 0) {
                g.setColor(EditorTheme.mix(ink, EditorTheme.popupBackground(), 0.05f));
                g.fillRect(1, y, getWidth() - 2, foot);
                foot(g, items.get(Math.min(chosen, items.size() - 1)), y, foot, ink, dim);
            }
            g.setColor(EditorTheme.popupBorder());
            g.drawRect(0, 0, getWidth() - 1, getHeight() - 1);
            g.dispose();
        }

        private void foot(Graphics2D g, Item i, int y, int h, Color ink, Color dim) {
            final Object o = look(i);
            g.setFont(FontLoader.getGlobalFont(Font.PLAIN, 12));
            if (o instanceof TexMath.Formula f) {
                final double x = i.look instanceof Label ? Math.max(12, (getWidth() - f.width) / 2) : getWidth() - f.width - 14;
                f.paint(g, x, y + 7 + f.height, ink);
                if (i.look instanceof Label) {
                    return;
                }
            } else if (o instanceof BufferedImage b) {
                g.drawImage(b, (getWidth() - b.getWidth()) / 2, y + 7, null);
                return;
            }
            if (i.look instanceof Entry e) {
                int line = y + 17;
                g.setColor(ink);
                g.drawString(cut(g, TexModel.clean(e.get("title")), getWidth() - 20), 10, line);
                g.setColor(dim);
                g.drawString(cut(g, e.authors(), getWidth() - 20), 10, line + 17);
                g.drawString(cut(g, journal(e), getWidth() - 20), 10, line + 34);
                return;
            }
            g.setColor(dim);
            g.drawString(cut(g, i.what + (i.pkg.isEmpty() || loaded(i.pkg) ? "" : "   (adds the package " + i.pkg.split(",")[0] + ")"),
                getWidth() - 20), 10, y + 15);
        }

        private void glyph(Graphics2D g, Item i, int x, int y, Color ink, Color dim) {
            if (i.look instanceof TexWords.Symbol s) {
                final TexMath.Formula f = (TexMath.Formula) looks.computeIfAbsent(i, k -> TexMath.set("\\" + s.name(), 15, false, Map.of()));
                f.paint(g, x + (22 - f.width) / 2, y + 16, EditorTheme.link());
                return;
            }
            if (i.look instanceof Color c) {
                g.setColor(c);
                g.fillRoundRect(x + 4, y + 5, 14, 14, 4, 4);
                return;
            }
            g.setStroke(new BasicStroke(1.3f));
            g.setColor(EditorTheme.alpha(i.look instanceof Label || i.look instanceof Entry ? EditorTheme.link() : dim, 220));
            g.setFont(FontLoader.getGlobalFont(Font.BOLD, 11));
            final String s = i.look instanceof Entry ? "[ ]" : i.look instanceof Label l ? switch (l.kind()) {
                case "equation" -> "ƒ";
                case "figure", "subfigure" -> "▣";
                case "table", "subtable" -> "▦";
                default -> "§";
            } : i.look instanceof Path ? "▣" : i.code.startsWith("\\begin") ? "{ }" : i.code.startsWith("\\") ? "\\" : "•";
            g.drawString(s, x + (22 - g.getFontMetrics().stringWidth(s)) / 2, y + 16);
        }

        /** The name, the letters typed in color. */
        private void name(Graphics2D g, String s, int x, int y, int limit, Color ink) {
            final int[] at = new int[Math.max(1, typed.length())];
            final boolean found = !typed.isEmpty() && FuzzyMatcher.score(typed, s, at) != FuzzyMatcher.NO_MATCH;
            final FontMetrics f = g.getFontMetrics();
            final String show = cut(g, s, limit - x);
            int left = x;
            for (int k = 0; k < show.length(); k++) {
                final int here = k;
                g.setColor(found && Arrays.stream(at).anyMatch(p -> p == here) ? EditorTheme.link() : ink);
                g.drawString(show.substring(k, k + 1), left, y);
                left = x + f.stringWidth(show.substring(0, k + 1));
            }
        }
    }

    /** The list as it is, for a picture of it. */
    JComponent list() {
        return popup;
    }

    private boolean loaded(String packages) {
        final TexModel m = host.model();
        return m == null || !TexCheck.none(m.loaded(), packages);
    }

    static String cut(Graphics2D g, String s, int width) {
        final FontMetrics f = g.getFontMetrics();
        if (f.stringWidth(s) <= width) {
            return s;
        }
        int n = s.length();
        while (n > 1 && f.stringWidth(s.substring(0, n) + "…") > width) {
            n--;
        }
        return s.substring(0, n) + "…";
    }

    private static String journal(Entry e) {
        final String j = e.get("journal") + (e.get("volume").isEmpty() ? "" : " " + e.get("volume")) + (e.get("year").isEmpty() ? "" : " ("
            + e.get("year") + ")") + (e.get("pages").isEmpty() ? "" : " " + e.get("pages"));
        final String x = e.get("eprint").isEmpty() ? "" : "arXiv:" + e.get("eprint");
        return TexModel.clean(j.strip()) + (j.isBlank() || x.isEmpty() ? "" : "   ") + x;
    }

    /** The equation a label stands in, drawn; null when there is none. */
    TexMath.Formula drawn(Label l, double size) {
        final TexModel m = host.model();
        final Zone z = m == null ? null : m.zoneAt(l.file(), l.from());
        return z == null ? null : TexMath.set(m.formula(z), size, true, m.macros);
    }

    // ------------------------------------------------------------------
    // Pictures
    // ------------------------------------------------------------------

    private static final Map<String, Object> PICTURES = new ConcurrentHashMap<>();

    /** A picture of the document, made small; null while it is read, ready then runs on the event thread. */
    static BufferedImage thumbnail(Path p, int width, Runnable ready) {
        long stamp = 0;
        try {
            stamp = Files.getLastModifiedTime(p).toMillis();
        } catch (IOException e) {
            return null;
        }
        final String key = p + "|" + stamp + "|" + width;
        final Object have = PICTURES.putIfAbsent(key, "reading");
        if (have instanceof BufferedImage b) {
            return b;
        }
        if (have == null) {
            final Thread t = new Thread(() -> {
                BufferedImage b = null;
                try {
                    b = String.valueOf(p).toLowerCase(Locale.ROOT).endsWith(".pdf") ? SpdfReader.picture(p, width) : scaled(ImageIO.read(p
                        .toFile()), width);
                } catch (IOException | RuntimeException e) {
                    // a picture that cannot be read shows nothing
                    b = null;
                }
                if (b != null) {
                    if (PICTURES.size() > 200) {
                        PICTURES.clear();
                    }
                    PICTURES.put(key, b);
                    SwingUtilities.invokeLater(ready);
                }
            }, "sedit-picture");
            t.setDaemon(true);
            t.start();
        }
        return null;
    }

    private static BufferedImage scaled(BufferedImage b, int width) {
        if (b == null) {
            return null;
        }
        final double k = Math.min(1, Math.min(width / (double) b.getWidth(), width * 0.8 / b.getHeight()));
        final BufferedImage out = new BufferedImage(Math.max(1, (int) (b.getWidth() * k)), Math.max(1, (int) (b.getHeight() * k)),
            BufferedImage.TYPE_INT_RGB);
        final Graphics2D g = out.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, out.getWidth(), out.getHeight());
        g.drawImage(b, 0, 0, out.getWidth(), out.getHeight(), null);
        g.dispose();
        return out;
    }

    // ------------------------------------------------------------------
    // The formula being written
    // ------------------------------------------------------------------

    /** The formula under the caret, drawn beside it. */
    private void show(boolean now) {
        final TexModel m = host.model();
        final int at = d.pane.getCaretPosition();
        final Zone z = m == null || !live ? null : m.zoneAt(d.path(), at);
        if (z == null || at <= z.start() || at >= z.end() && z.end() != at || m.source(d.path()) == null || m.source(d.path()).text.length()
            != d.text().length() && !now) {
            preview.setVisible(false);
            return;
        }
        final String tex = m.formula(z);
        if (tex.isBlank()) {
            preview.setVisible(false);
            return;
        }
        final TexMath.Formula f = TexMath.set(tex, 19, z.display(), m.macros);
        preview.clear();
        preview.formula = f;
        preview.warn = f.error;
        final TexModel.Node n = z.display() ? m.nodeAt(d.path(), z.start()) : null;
        preview.number = n != null && n.sort == TexModel.Sort.EQUATION ? n.number : "";
        place(preview, z.start(), z.end(), open());
    }

    /** Puts a card under a stretch of the text, or above it when there is no room or that is asked. */
    private void place(Card c, int from, int to, boolean above) {
        final Rectangle a = d.where(from), b = d.where(to);
        if (a == null || b == null || c.empty()) {
            // a card with nothing in it is an empty frame over the text: an empty formula ($ $, \[ \]), a label alone
            c.setVisible(false);
            return;
        }
        final Dimension s = c.getPreferredSize();
        final Point p = SwingUtilities.convertPoint(d.pane, 0, 0, d.layers);
        final int left = SwingUtilities.convertPoint(d.scroll.getViewport(), 0, 0, d.layers).x;
        int y = p.y + b.y + b.height + 5;
        if (above || y + s.height > d.layers.getHeight() - 4) {
            y = p.y + a.y - s.height - 5;
        }
        if (y < 2 || p.y + b.y + b.height < 0 || p.y + a.y > d.layers.getHeight()) {
            // no room on either side: it stands in the corner
            if (p.y + b.y + b.height < 0 || p.y + a.y > d.layers.getHeight()) {
                c.setVisible(false);
                return;
            }
            y = Math.max(4, d.layers.getHeight() - s.height - 6);
        }
        final int x = Math.max(left + 6, Math.min(p.x + (a.y == b.y ? a.x : 24), d.layers.getWidth() - s.width - 20));
        c.setBounds(x, y, Math.min(s.width, d.layers.getWidth() - 12), s.height);
        c.setVisible(true);
        c.repaint();
    }

    // ------------------------------------------------------------------
    // What the mouse stands on
    // ------------------------------------------------------------------

    private void hovering() {
        if (!d.pane.isShowing() || open()) {
            return;
        }
        final int at = d.pane.viewToModel2D(mouse);
        final Rectangle r = d.where(at);
        if (r == null || Math.abs(r.x - mouse.x) > 30 || mouse.y < r.y || mouse.y > r.y + r.height) {
            return;
        }
        if (describe(at)) {
            if (preview.isVisible() && hover.formula != null) {
                return;
            }
            final int[] w = hover.over;
            place(hover, w[0], w[1], false);
        }
    }

    /** Fills the card with what stands at a place; false when there is nothing to say. */
    boolean describe(int at) {
        final TexModel m = host.model();
        final String t = d.text();
        hover.clear();
        hover.over = new int[] {at, at};
        final List<TexCheck.Problem> bad = host.problems(d, at);
        for (TexCheck.Problem p : bad.subList(0, Math.min(3, bad.size()))) {
            hover.over = new int[] {p.from(), p.to()};
            hover.lines.add(p.message());
            hover.levels.put(hover.lines.size() - 1, p.level());
            for (TexCheck.Fix f : p.fixes()) {
                hover.acts.add(f.label());
                hover.runs.add(() -> {
                    hover.setVisible(false);
                    host.fix(f);
                });
            }
        }
        if (m == null) {
            return !hover.lines.isEmpty();
        }
        final int[] link = d.link(at);
        if (link != null) {
            final String key = t.substring(link[0], link[1]).strip();
            hover.over = link;
            final Label l = m.byName.get(key);
            final Entry e = m.entries.get(key);
            if (l != null) {
                hover.title = kind(l) + (about(l).isEmpty() ? "" : "   " + about(l));
                hover.formula = l.kind().equals("equation") ? drawn(l, 18) : null;
                if (l.owner() != null && !l.owner().files.isEmpty()) {
                    picture(m, l.owner().files.get(0));
                }
                final int n = m.usesOf(key);
                hover.lines.add(n == 0 ? "Not referred to" : "Referred to " + (n == 1 ? "once" : n + " times"));
                return true;
            }
            if (e != null) {
                hover.title = TexModel.clean(e.get("title"));
                hover.lines.add(e.authors());
                hover.lines.add(journal(e));
                return true;
            }
            if (m.picture(key) != null && t.substring(Math.max(0, link[0] - 200), link[0]).matches("(?s).*\\\\includegraphics\\*?(\\[[^\\]]*\\])?\\{")) {
                hover.title = key;
                picture(m, key);
                return true;
            }
        }
        // a symbol the text explains: what it says of σ comes before what LaTeX says of \sigma
        final Zone here = hover.lines.isEmpty() ? m.zoneAt(d.path(), at) : null;
        final TexNotation.Symbol known = here == null ? null : TexNotation.at(m, d.path(), at);
        if (known != null && !known.meaning.isEmpty()) {
            return symbol(m, here, known);
        }
        int a = at, b = at;
        while (a > 0 && Character.isLetter(t.charAt(a - 1))) {
            a--;
        }
        while (b < t.length() && Character.isLetter(t.charAt(b))) {
            b++;
        }
        if (a > 0 && t.charAt(a - 1) == '\\' && b > a) {
            final String name = t.substring(a, b);
            final TexWords.Command c = TexWords.commands().get(name);
            final TexWords.Symbol s = TexWords.symbols().get(name);
            final TexModel.Defined f = m.defined.get(name);
            hover.over = new int[] {a - 1, b};
            if (f != null) {
                hover.title = "\\" + name;
                hover.lines.add("Yours: " + (f.macro() == null ? f.command() : TexModel.shorten(f.macro().body(), 80)));
                return true;
            }
            if (s != null) {
                hover.title = "\\" + name;
                hover.formula = TexMath.set("\\" + name, 30, false, Map.of());
                hover.lines.add(s.group() + (s.pkg().isEmpty() ? "" : ", package " + s.pkg().split(",")[0]));
                return true;
            }
            if (c != null) {
                hover.title = "\\" + name + c.args().replace("#", "…");
                hover.lines.add(c.what() + (c.pkg().isEmpty() ? "" : " (package " + c.pkg().split(",")[0] + ")"));
                return true;
            }
        }
        final Zone z = m.zoneAt(d.path(), at);
        // the symbol under the mouse, above the formula it stands in
        final TexNotation.Symbol y = z == null || !hover.lines.isEmpty() ? null : TexNotation.at(m, d.path(), at);
        if (y != null) {
            return symbol(m, z, y);
        }
        if (z != null && hover.lines.isEmpty()) {
            hover.formula = TexMath.set(m.formula(z), 19, z.display(), m.macros);
            hover.warn = hover.formula.error;
            hover.over = new int[] {z.start(), z.end()};
            return true;
        }
        return !hover.lines.isEmpty();
    }

    /** The card of a symbol: what the text says it is and where, how often it is used, the formula it stands in. */
    private boolean symbol(TexModel m, Zone z, TexNotation.Symbol y) {
        hover.title = y.name + (y.meaning.isEmpty() ? "" : ": " + y.meaning);
        hover.lines.add((y.meaning.isEmpty() ? "The text never says what it is" : "Said on line " + TexNotation.line(m, y.said)) + "; used " + (y.uses
            == 1 ? "once" : y.uses + " times") + (y.spellings.size() > 1 ? ", written in " + y.spellings.size() + " ways" : ""));
        for (String o : y.others.keySet()) {
            hover.lines.add("Also said to be " + o);
        }
        hover.formula = TexMath.set(m.formula(z), 19, z.display(), m.macros);
        hover.warn = hover.formula.error;
        hover.over = new int[] {z.start(), z.end()};
        return true;
    }

    private void picture(TexModel m, String name) {
        final Path p = m.picture(name);
        if (p == null) {
            hover.lines.add(name + " is not there");
            return;
        }
        hover.picture = thumbnail(p, 300, () -> {
            if (hover.isVisible()) {
                hovering();
            }
        });
        hover.lines.add(name + ", " + size(p));
    }

    /** The card of the mouse, for a picture of it. */
    Card card() {
        return hover;
    }

    /** A small page with a title, a formula, a picture, words, and what can be done. */
    static final class Card extends JComponent {
        private static final long serialVersionUID = 1L;

        String title, warn, number = "";
        transient TexMath.Formula formula;
        transient BufferedImage picture;
        final transient List<String> lines = new ArrayList<>(), acts = new ArrayList<>();
        final transient Map<Integer, TexCheck.Level> levels = new HashMap<>();
        final transient List<Runnable> runs = new ArrayList<>();
        int[] over = {0, 0};
        private int hot = -1, actsAt;

        Card() {
            final MouseAdapter m = new MouseAdapter() {
                @Override
                public void mouseMoved(MouseEvent e) {
                    final int k = act(e.getY());
                    if (k != hot) {
                        hot = k;
                        setCursor(Cursor.getPredefinedCursor(k < 0 ? Cursor.DEFAULT_CURSOR : Cursor.HAND_CURSOR));
                        repaint();
                    }
                }

                @Override
                public void mouseExited(MouseEvent e) {
                    hot = -1;
                    repaint();
                }

                @Override
                public void mousePressed(MouseEvent e) {
                    final int k = act(e.getY());
                    if (k >= 0) {
                        runs.get(k).run();
                    }
                }
            };
            addMouseListener(m);
            addMouseMotionListener(m);
        }

        private int act(int y) {
            final int k = (y - actsAt) / 22;
            return acts.isEmpty() || y < actsAt || k >= acts.size() ? -1 : k;
        }

        /** True when there is nothing to draw on the card: no title, no formula that has a width, no picture, no words. */
        boolean empty() {
            return (title == null || title.isBlank()) && (formula == null || formula.width <= 0) && picture == null && lines.isEmpty() && (warn == null
                || warn.isBlank()) && acts.isEmpty();
        }

        void clear() {
            title = null;
            warn = null;
            number = "";
            formula = null;
            picture = null;
            lines.clear();
            levels.clear();
            acts.clear();
            runs.clear();
            hot = -1;
        }

        private static Font font(int style) {
            return FontLoader.getGlobalFont(style, 12);
        }

        private List<String> wrapped(FontMetrics f, String s) {
            final List<String> out = new ArrayList<>();
            StringBuilder b = new StringBuilder();
            for (String w : s.split(" ")) {
                if (b.length() > 0 && f.stringWidth(b + " " + w) > 420) {
                    out.add(b.toString());
                    b = new StringBuilder();
                }
                b.append(b.length() == 0 ? "" : " ").append(w);
            }
            if (b.length() > 0) {
                out.add(b.toString());
            }
            return out;
        }

        @Override
        public Dimension getPreferredSize() {
            return lay(null);
        }

        @Override
        protected void paintComponent(Graphics g0) {
            final Graphics2D g = (Graphics2D) g0.create();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g.setColor(EditorTheme.alpha(Color.BLACK, 40));
            g.fill(new RoundRectangle2D.Double(2, 3, getWidth() - 3, getHeight() - 3, 10, 10));
            final RoundRectangle2D.Double r = new RoundRectangle2D.Double(0.5, 0.5, getWidth() - 4, getHeight() - 4, 9, 9);
            g.setColor(EditorTheme.popupBackground());
            g.fill(r);
            g.setColor(warn == null ? EditorTheme.popupBorder() : EditorTheme.warningSquiggle());
            g.draw(r);
            lay(g);
            g.dispose();
        }

        /** Lays the card out, and draws it when there is something to draw on. */
        private Dimension lay(Graphics2D g) {
            final FontMetrics f = getFontMetrics(font(Font.PLAIN)), b = getFontMetrics(font(Font.BOLD));
            final Color ink = EditorTheme.foreground(), dim = EditorTheme.textMuted();
            int y = 8, w = 60;
            if (title != null && !title.isEmpty()) {
                for (String s : wrapped(b, title)) {
                    if (g != null) {
                        g.setFont(font(Font.BOLD));
                        g.setColor(ink);
                        g.drawString(s, 12, y + b.getAscent());
                    }
                    w = Math.max(w, b.stringWidth(s));
                    y += b.getHeight();
                }
                y += 3;
            }
            if (formula != null && formula.width > 0) {
                final double room = 620, k = Math.min(1, room / formula.width);
                final int tail = number.isEmpty() ? 0 : 24 + f.stringWidth("(" + number + ")");
                if (g != null) {
                    final Graphics2D x = (Graphics2D) g.create();
                    x.translate(12, y + 3 + formula.height * k);
                    x.scale(k, k);
                    formula.paint(x, 0, 0, ink);
                    x.dispose();
                    if (tail > 0) {
                        g.setFont(font(Font.PLAIN));
                        g.setColor(dim);
                        g.drawString("(" + number + ")", (float) (12 + formula.width * k + 24), (float) (y + 3 + formula.height * k));
                    }
                }
                w = (int) Math.max(w, formula.width * k + tail);
                y += (int) Math.ceil((formula.height + formula.depth) * k) + 8;
            }
            if (picture != null) {
                if (g != null) {
                    g.drawImage(picture, 12, y + 2, null);
                }
                w = Math.max(w, picture.getWidth());
                y += picture.getHeight() + 8;
            }
            for (int k = 0; k < lines.size(); k++) {
                final TexCheck.Level l = levels.get(k);
                final int in = l == null ? 12 : 26;
                boolean first = true;
                for (String s : wrapped(f, lines.get(k))) {
                    if (g != null) {
                        g.setFont(font(Font.PLAIN));
                        if (l != null && first) {
                            g.setColor(l == TexCheck.Level.ERROR ? EditorTheme.errorSquiggle() : l == TexCheck.Level.WARNING ? EditorTheme
                                .warningSquiggle() : EditorTheme.infoSquiggle());
                            g.fillOval(12, y + 4, 8, 8);
                        }
                        g.setColor(l == null ? dim : ink);
                        g.drawString(s, in, y + f.getAscent());
                    }
                    first = false;
                    w = Math.max(w, f.stringWidth(s) + in - 12);
                    y += f.getHeight() + 1;
                }
            }
            if (warn != null) {
                for (String s : wrapped(f, warn)) {
                    if (g != null) {
                        g.setFont(font(Font.PLAIN));
                        g.setColor(EditorTheme.warningSquiggle());
                        g.drawString(s, 12, y + f.getAscent());
                    }
                    w = Math.max(w, f.stringWidth(s));
                    y += f.getHeight() + 1;
                }
            }
            actsAt = y + 4;
            for (int k = 0; k < acts.size(); k++) {
                if (g != null) {
                    if (k == hot) {
                        g.setColor(EditorTheme.popupSelection());
                        g.fillRoundRect(6, actsAt + k * 22, getWidth() - 16, 21, 6, 6);
                    }
                    g.setFont(font(Font.PLAIN));
                    g.setColor(EditorTheme.link());
                    g.drawString("➜ " + acts.get(k), 12, actsAt + k * 22 + 15);
                }
                w = Math.max(w, f.stringWidth("➜ " + acts.get(k)));
            }
            y += acts.isEmpty() ? 0 : 4 + 22 * acts.size();
            return new Dimension(w + 28, y + 10);
        }
    }

    /** What can be offered in a place, for a test. */
    List<String> offered(Function<String, Boolean> keep) {
        offer(true);
        final List<String> out = new ArrayList<>();
        for (Item i : items) {
            if (keep.apply(i.name)) {
                out.add(i.name + " | " + i.right + " | " + i.what);
            }
        }
        return out;
    }

    /** Takes the thing of the list chosen, as Enter does. */
    void take(Supplier<Integer> which) {
        chosen = which.get();
        accept();
    }
}
