package com.sphere.core.commands.components.sedit;

import com.sphere.core.commands.components.editor.EditorFileIO;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What a LaTeX document is made of, read from its text in one pass and through the files it includes: its sections,
 * figures, tables and equations with the numbers LaTeX will give them, its labels and who refers to them, its citations
 * and their entries, the commands it defines, the formulas and where they stand, and the faults of its structure.
 * The tree, the completion, the checks and the previews all read it. Built off the event thread; never changed after.
 */
final class TexModel {

    /** What each character of a file is. */
    static final byte TEXT = 0, MATH = 1, CODE = 2, COMMENT = 3, VERBATIM = 4, SETUP = 5;

    enum Sort {
        ROOT, PREAMBLE, ABSTRACT, SECTION, FIGURE, TABLE, EQUATION, THEOREM, LISTING, ALGORITHM, SLIDE, INPUT, REFERENCES,
        SUPPRESSED
    }

    /** A file of the document with its text. */
    static final class Source {
        final Path file;
        final String text;
        final byte[] mode;
        private final int[] lines;
        /** Where the text ends for a section: the appendix, the references, the end of the document. */
        private final List<Integer> stops = new ArrayList<>();

        Source(Path file, String text) {
            this.file = file;
            this.text = text;
            this.mode = new byte[text.length()];
            int n = 1;
            for (int i = 0; i < text.length(); i++) {
                if (text.charAt(i) == '\n') {
                    n++;
                }
            }
            lines = new int[n];
            n = 1;
            for (int i = 0; i < text.length(); i++) {
                if (text.charAt(i) == '\n') {
                    lines[n++] = i + 1;
                }
            }
        }

        /** The line of an offset, from 0. */
        int line(int offset) {
            final int k = Arrays.binarySearch(lines, offset);
            return k >= 0 ? k : -k - 2;
        }

        int column(int offset) {
            return offset - lines[line(offset)];
        }

        int lineStart(int line) {
            return lines[Math.max(0, Math.min(lines.length - 1, line))];
        }

        int lineEnd(int line) {
            return line + 1 < lines.length ? lines[line + 1] - 1 : text.length();
        }

        int lineCount() {
            return lines.length;
        }
    }

    /** A thing of the document's tree. */
    static final class Node {
        final Sort sort;
        /** Of a section: -1 part, 0 chapter, 1 section, 2 subsection... */
        final int level;
        final Path file;
        final int start;
        int end, titleFrom, titleTo;
        String title = "", number = "", label = "", env = "";
        /** Numbered by LaTeX, or starred. */
        boolean numbered = true;
        Node parent;
        final List<Node> kids = new ArrayList<>();
        int words;
        /** Pictures of a figure, the file of an input. */
        final List<String> files = new ArrayList<>();
        /** An equation's formula, for the tree to draw. */
        int from, to;

        Node(Sort sort, int level, Path file, int start) {
            this.sort = sort;
            this.level = level;
            this.file = file;
            this.start = start;
            this.end = start;
        }

        int totalWords() {
            int n = words;
            for (Node k : kids) {
                n += k.totalWords();
            }
            return n;
        }
    }

    /** A label: where its name stands, what it names, that thing's number; early when it stands before the caption. */
    record Label(String name, Path file, int from, int to, String kind, String number, Node owner, boolean early) {
    }

    /** A use of a label or of a citation's key: the command begins at start, the name runs from..to. */
    record Ref(String name, String command, Path file, int start, int from, int to) {
    }

    /** A formula: from..to is what stands in it, start..end it all; env "$", "$$", "\[", "\(" or an environment. */
    record Zone(Path file, int start, int from, int to, int end, String env, boolean display) {
    }

    /** A place of the document. */
    record Place(Path file, int offset) {
    }

    record Env(String name, Path file, int start, int bodyFrom, int bodyTo, int end) {
    }

    /** A command used, at its backslash. */
    record Use(String name, Path file, int at, boolean math) {
    }

    record Loaded(String name, String options, Path file, int from, int to) {
    }

    record Defined(String name, String command, TexMath.Macro macro, Path file, int from, int to) {
    }

    /** An entry of the references. */
    record Entry(String key, String type, Map<String, String> fields, Path file, int at) {
        String get(String f) {
            return fields.getOrDefault(f, "");
        }

        /** "ATLAS Collaboration, 2012: Observation of a new particle..." */
        String line() {
            final String who = authors(), title = get("title").replaceAll("[{}]", "");
            return (who.isEmpty() ? "" : who) + (get("year").isEmpty() ? "" : (who.isEmpty() ? "" : ", ") + get("year"))
                + (title.isEmpty() ? "" : (who.isEmpty() && get("year").isEmpty() ? "" : ": ") + title);
        }

        String authors() {
            final String c = get("collaboration").replaceAll("[{}]", ""), a = get("author").replaceAll("[{}]", "");
            if (!c.isEmpty()) {
                return c + (c.toLowerCase(Locale.ROOT).contains("collab") ? "" : " Collaboration");
            }
            if (a.isEmpty()) {
                return "";
            }
            final String[] all = a.split("\\s+and\\s+");
            final String first = all[0].contains(",") ? all[0].substring(0, all[0].indexOf(','))
                : all[0].substring(all[0].lastIndexOf(' ') + 1);
            return all[0].toLowerCase(Locale.ROOT).contains("collaboration") ? all[0] : first
                + (all.length == 1 ? "" : all.length == 2 ? " and " + last(all[1]) : " et al.");
        }

        private static String last(String name) {
            return name.contains(",") ? name.substring(0, name.indexOf(',')) : name.substring(name.lastIndexOf(' ') + 1);
        }
    }

    /** A change of text: from..to of a file becomes text. */
    record Edit(Path file, int from, int to, String text) {
    }

    /** A fault of the structure, with a way to mend it when there is one. */
    record Fault(String code, boolean error, Path file, int from, int to, String message, String fix, List<Edit> edits) {
    }

    /** Something noted to be done: % TODO, \todo{...}. */
    record Todo(Path file, int from, int to, String text) {
    }

    record Float(Node node, List<Label> labels, boolean captioned) {
    }

    final Path main;
    final Map<Path, Source> sources = new LinkedHashMap<>();
    final Node root;
    final List<Label> labels = new ArrayList<>();
    final Map<String, Label> byName = new HashMap<>();
    final List<Ref> refs = new ArrayList<>();
    final List<Ref> cites = new ArrayList<>();
    final Map<String, Entry> entries = new LinkedHashMap<>();
    final List<Zone> zones = new ArrayList<>();
    final List<Env> envs = new ArrayList<>();
    final List<Use> uses = new ArrayList<>();
    final Map<String, Loaded> packages = new LinkedHashMap<>();
    final Map<String, Defined> defined = new LinkedHashMap<>();
    final Map<String, TexMath.Macro> macros = new HashMap<>();
    final Set<String> ownEnvs = new LinkedHashSet<>();
    final List<Ref> graphics = new ArrayList<>();
    final List<Ref> inputs = new ArrayList<>();
    final List<Ref> bibFiles = new ArrayList<>();
    final List<Fault> faults = new ArrayList<>();
    final List<Todo> todos = new ArrayList<>();
    final List<Float> floats = new ArrayList<>();
    final List<String> graphicsPath = new ArrayList<>();
    String docClass = "", classOptions = "", title = "", program = "";
    /** Where the preamble's last line and the document's text begin, in the main file; -1 without them. */
    int documentAt = -1, bodyAt = -1, bodyEnd = -1, classEnd = -1;

    private final Function<Path, String> texts;
    private final Map<String, String> theorems = new HashMap<>();
    private final Map<String, String[]> aliases = new HashMap<>();
    private final Map<String, String> within = new HashMap<>();
    private final Map<String, Integer> counters = new HashMap<>();
    private final int[] numbers = new int[8];
    private boolean appendix;
    private Node section;
    private final Deque<Node> held = new ArrayDeque<>();
    private int sections;

    private TexModel(Path main, Function<Path, String> texts) {
        this.main = main;
        this.texts = texts;
        root = new Node(Sort.ROOT, -2, main, 0);
        section = root;
    }

    /** Reads a document from its main file; texts gives a file's text, or null when there is none. */
    static TexModel read(Path main, Function<Path, String> texts) {
        final TexModel m = new TexModel(main, texts);
        final String t = texts.apply(main);
        m.include(main, t == null ? "" : t);
        m.finish();
        return m;
    }

    // ------------------------------------------------------------------
    // Questions
    // ------------------------------------------------------------------

    Source source(Path file) {
        return sources.get(file);
    }

    boolean isLatex() {
        return !docClass.isEmpty() || bodyAt >= 0;
    }

    /** The innermost thing of the tree that holds a place. */
    Node nodeAt(Path file, int offset) {
        return nodeAt(root, file, offset);
    }

    private static Node nodeAt(Node in, Path file, int offset) {
        Node best = null;
        for (Node k : in.kids) {
            if (k.file.equals(file) && k.start <= offset && offset < Math.max(k.end, k.start + 1)) {
                best = k;
            }
            final Node deeper = nodeAt(k, file, offset);
            if (deeper != null) {
                best = deeper;
            }
        }
        return best;
    }

    /** The formula that holds a place, or null. */
    Zone zoneAt(Path file, int offset) {
        Zone best = null;
        for (Zone z : zones) {
            if (z.start <= offset && offset <= z.end && z.file.equals(file)) {
                if (best == null || z.end - z.start < best.end - best.start) {
                    best = z;
                }
            }
        }
        return best;
    }

    /** The innermost environment that holds a place, or null. */
    Env envAt(Path file, int offset) {
        Env best = null;
        for (Env e : envs) {
            if (e.start <= offset && offset <= e.end && e.file.equals(file)
                && (best == null || e.end - e.start < best.end - best.start)) {
                best = e;
            }
        }
        return best;
    }

    byte modeAt(Path file, int offset) {
        final Source s = sources.get(file);
        return s == null || offset < 0 || offset >= s.mode.length ? TEXT : s.mode[offset];
    }

    /** A formula's text, ready for the formula engine. */
    String formula(Zone z) {
        final Source s = sources.get(z.file);
        if (s == null) {
            return "";
        }
        final String in = s.text.substring(z.from, Math.min(z.to, s.text.length()));
        return switch (z.env) {
            case "$", "$$", "\\[", "\\(", "equation", "equation*", "displaymath", "math" -> in;
            default -> "\\begin{" + z.env + "}" + in + "\\end{" + z.env + "}";
        };
    }

    /** How many times a label is referred to. */
    int usesOf(String label) {
        int n = 0;
        for (Ref r : refs) {
            if (r.name.equals(label)) {
                n++;
            }
        }
        return n;
    }

    /** Everything loaded: packages and the class, with what they load. */
    Set<String> loaded() {
        final Set<String> s = new LinkedHashSet<>(packages.keySet());
        if (!docClass.isEmpty()) {
            s.add("class:" + docClass);
        }
        return TexWords.closure(s);
    }

    int words() {
        return root.totalWords();
    }

    /** A file named in the document, tried with the endings given; null when there is none. */
    static Path find(Path folder, String name, String... endings) {
        for (String e : endings) {
            try {
                final Path p = folder.resolve(name + e).normalize();
                if (there(p)) {
                    return p;
                }
            } catch (RuntimeException ignored) {
                return null;
            }
        }
        return null;
    }

    /** Whether files are there, remembered for a moment: a document asks for the same ones at each reading. */
    private static final Map<Path, Long> THERE = new ConcurrentHashMap<>();

    private static boolean there(Path p) {
        final long now = System.nanoTime() / 1_000_000;
        final Long k = THERE.get(p);
        if (k != null && now - (k >> 1) < 2500) {
            return (k & 1) == 1;
        }
        final boolean is = Files.isRegularFile(p);
        if (THERE.size() > 4000) {
            THERE.clear();
        }
        THERE.put(p, now << 1 | (is ? 1 : 0));
        return is;
    }

    Path folder() {
        final Path p = main.toAbsolutePath().getParent();
        return p == null ? Path.of("").toAbsolutePath() : p;
    }

    /** The file of a picture, or null when it is not there. */
    Path picture(String name) {
        final List<String> dirs = new ArrayList<>(graphicsPath);
        dirs.add(0, "");
        for (String d : dirs) {
            final Path p = find(folder(), d + name, "", ".pdf", ".png", ".jpg", ".jpeg", ".eps", ".mps", ".PDF", ".PNG", ".JPG");
            if (p != null) {
                return p;
            }
        }
        return null;
    }

    private static final Pattern ROOT_LINE = Pattern.compile("(?im)^\\s*%\\s*!\\s*TeX\\s+root\\s*=\\s*(.+?)\\s*$");
    private static final Pattern INCLUDES = Pattern.compile("\\\\(?:input|include|subfile)\\s*\\{([^}]+)\\}");

    /** The main file of the document a file belongs to: itself, the one it names, or one of the folder that includes it. */
    static Path mainOf(Path file, Function<Path, String> texts) {
        final String t = texts.apply(file);
        if (t == null || t.contains("\\documentclass")) {
            return file;
        }
        final Matcher m = ROOT_LINE.matcher(t);
        final Path dir = file.toAbsolutePath().getParent();
        if (dir == null) {
            return file;
        }
        if (m.find()) {
            final Path p = find(dir, m.group(1), "", ".tex");
            if (p != null) {
                return p;
            }
        }
        Path up = dir;
        for (int k = 0; k < 2 && up != null; k++, up = up.getParent()) {
            try (var s = Files.newDirectoryStream(up, "*.tex")) {
                int seen = 0;
                for (Path p : s) {
                    if (++seen > 60) {
                        break;
                    }
                    final String o = p.equals(file) ? null : texts.apply(p);
                    if (o == null || !o.contains("\\documentclass")) {
                        continue;
                    }
                    final Matcher i = INCLUDES.matcher(o);
                    while (i.find()) {
                        final Path q = find(up, i.group(1).strip(), ".tex", "");
                        if (q != null && q.equals(file.toAbsolutePath().normalize())) {
                            return p;
                        }
                    }
                }
            } catch (IOException | RuntimeException ignored) {
                return file;
            }
        }
        return file;
    }

    /** The texts of files as they are on disk, read again only when they change. */
    static final class Disk implements Function<Path, String> {
        private record Kept(long time, long size, String text) {
        }

        private final Map<Path, Kept> kept = new ConcurrentHashMap<>();

        @Override
        public String apply(Path p) {
            try {
                final long time = Files.getLastModifiedTime(p).toMillis(), size = Files.size(p);
                final Kept k = kept.get(p);
                if (k != null && k.time == time && k.size == size) {
                    return k.text;
                }
                if (size > 8L << 20) {
                    return null;
                }
                final String t = EditorFileIO.read(p.toFile()).text.replace("\r\n", "\n").replace('\r', '\n');
                kept.put(p, new Kept(time, size, t));
                return t;
            } catch (IOException | RuntimeException e) {
                return null;
            }
        }
    }

    // ------------------------------------------------------------------
    // Reading
    // ------------------------------------------------------------------

    private static final Set<String> MATHS = Set.of("equation", "align", "gather", "multline", "flalign", "alignat", "eqnarray",
        "displaymath", "math", "dmath", "subeqnarray");
    private static final Set<String> NUMBERED = Set.of("equation", "align", "gather", "multline", "flalign", "alignat", "eqnarray",
        "dmath");
    private static final Set<String> VERBATIMS = Set.of("verbatim", "Verbatim", "lstlisting", "minted", "comment", "BVerbatim",
        "filecontents", "luacode", "sagesilent");
    private static final Map<String, Integer> LEVELS = Map.of("part", -1, "chapter", 0, "section", 1, "subsection", 2,
        "subsubsection", 3, "paragraph", 4, "subparagraph", 5);
    private static final Set<String> REFS = Set.of("ref", "eqref", "pageref", "autoref", "nameref", "cref", "Cref", "vref", "Vref",
        "crefrange", "Crefrange", "labelcref", "cpageref", "fref", "Fref", "sref", "subref");
    private static final Set<String> CITES = Set.of("cite", "citep", "citet", "citealp", "citealt", "citeauthor", "citeyear",
        "citeyearpar", "Citet", "Citep", "citenum", "textcite", "parencite", "autocite", "footcite", "fullcite", "nocite",
        "Textcite", "Parencite", "Autocite", "supercite", "onlinecite", "citetext");
    private static final Set<String> FIGURES = Set.of("figure", "wrapfigure", "sidewaysfigure", "SCfigure", "marginfigure");
    private static final Set<String> TABLES = Set.of("table", "longtable", "sidewaystable", "wraptable", "margintable");
    /** Commands whose arguments are names, sizes, files...: not text. */
    private static final Map<String, Integer> NAMES = new HashMap<>();

    static {
        for (String s : ("bibliographystyle:1 pagestyle:1 thispagestyle:1 pagenumbering:1 vspace:1 hspace:1 setlength:2 addtolength:2"
            + " geometry:1 hypersetup:1 captionsetup:1 sisetup:1 lstset:1 usetikzlibrary:1 pgfplotsset:1 tikzset:1 definecolor:3"
            + " colorlet:2 color:1 textcolor:1 usetheme:1 usecolortheme:1 usefonttheme:1 useinnertheme:1 useoutertheme:1"
            + " setbeamertemplate:2 setbeamercolor:2 setbeamerfont:2 graphicspath:1 includeonly:1 url:1 href:1 theoremstyle:1"
            + " setcounter:2 addtocounter:2 stepcounter:1 refstepcounter:1 cmidrule:1 cline:1 multicolumn:2 multirow:2"
            + " selectlanguage:1 foreignlanguage:1 fontsize:2 rule:2 resizebox:2 scalebox:1 rotatebox:1 raisebox:1 hypertarget:1"
            + " hyperlink:1 addcontentsline:2 markboth:0 inputminted:2 lstinputlisting:1 bibitem:0 SI:2 si:1 qty:2 unit:1 num:1"
            + " ang:1 SIrange:3 qtyrange:3 numrange:2 DeclareSIUnit:2 setkeys:2 PassOptionsToPackage:2 hyphenation:1 cite:0"
            + " orcid:1 email:1 numberwithin:2 newcounter:1 newlength:1 newsavebox:1 column:1 parbox:1 DeclareGraphicsExtensions:1"
            + " setstretch:1 linespread:1 crefname:3 Crefname:3 allowdisplaybreaks:0 todo:1 verbatiminput:1 includepdf:1")
            .split(" ")) {
            final int c = s.indexOf(':');
            NAMES.put(s.substring(0, c), Integer.parseInt(s.substring(c + 1)));
        }
    }

    private static final class Open {
        final char kind;
        final String name;
        final int at, body;
        final boolean math;
        Node node;
        boolean held;
        // an environment of numbered formulas: the row being read
        boolean rows;
        String rowNumber = "";
        boolean counted;
        int rowFrom;
        final List<Label> labels = new ArrayList<>();
        boolean captioned;

        Open(char kind, String name, int at, int body, boolean math) {
            this.kind = kind;
            this.name = name;
            this.at = at;
            this.body = body;
            this.math = math;
        }
    }

    private void include(Path file, String text) {
        final Source s = new Source(file, text);
        sources.put(file, s);
        new Reader(s, false).run();
    }

    private static String bare(String env) {
        return env.endsWith("*") ? env.substring(0, env.length() - 1) : env;
    }

    /** What nodes are put in now: the innermost thing that holds others, else the section. */
    private Node holder() {
        return held.isEmpty() ? section : held.peek();
    }

    private Node add(Node n) {
        final Node h = holder();
        n.parent = h;
        h.kids.add(n);
        return n;
    }

    private void fault(String code, boolean error, Path file, int from, int to, String message) {
        fault(code, error, file, from, to, message, null, List.of());
    }

    private void fault(String code, boolean error, Path file, int from, int to, String message, String fix, List<Edit> edits) {
        if (faults.size() < 400) {
            faults.add(new Fault(code, error, file, from, to, message, fix, edits));
        }
    }

    private final class Reader {
        private final Source src;
        private final Path file;
        private final String t;
        private final byte[] mode;
        private final int n;
        /** Only what a local package defines is read of it. */
        private final boolean setup;
        private final List<Open> stack = new ArrayList<>();
        private int i;
        private boolean math, inWord, at;

        Reader(Source src, boolean setup) {
            this.src = src;
            this.file = src.file;
            this.t = src.text;
            this.mode = src.mode;
            this.n = t.length();
            this.setup = setup;
            this.at = setup;
        }

        private void fill(int from, int to, byte m) {
            Arrays.fill(mode, Math.max(0, from), Math.min(n, Math.max(from, to)), m);
        }

        private boolean body() {
            return bodyAt >= 0 || !file.equals(main) || docClass.isEmpty();
        }

        private byte plain() {
            return math ? MATH : setup || !body() ? SETUP : TEXT;
        }

        private Open top() {
            return stack.isEmpty() ? null : stack.get(stack.size() - 1);
        }

        void run() {
            while (i < n) {
                final char c = t.charAt(i);
                switch (c) {
                    case '%' -> comment();
                    case '\\' -> command();
                    case '{' -> {
                        mode[i] = math ? MATH : CODE;
                        stack.add(new Open('{', "", i, i + 1, math));
                        i++;
                    }
                    case '}' -> brace();
                    case '$' -> dollar();
                    case '\n' -> newline();
                    default -> {
                        final boolean letter = Character.isLetter(c);
                        mode[i] = plain();
                        if (letter && !inWord && !math && mode[i] == TEXT) {
                            holder().words++;
                        }
                        inWord = letter || inWord && (c == '\'' || c == '-' || c == '’');
                        i++;
                        continue;
                    }
                }
                inWord = false;
            }
            while (!stack.isEmpty()) {
                unclosed(stack.remove(stack.size() - 1));
            }
        }

        // --- Structure ------------------------------------------------

        private void comment() {
            final int e = eol(i);
            fill(i, e, COMMENT);
            final String line = t.substring(i, e);
            final Matcher m = MAGIC.matcher(line);
            if (m.find()) {
                program = m.group(1).strip().toLowerCase(Locale.ROOT);
            }
            final Matcher d = TODO.matcher(line);
            if (d.find()) {
                todos.add(new Todo(file, i, e, line.replaceFirst("^%+\\s*", "").strip()));
            }
            if (i > 0 && Character.isDigit(t.charAt(i - 1)) && !math && body() && line.length() > 1
                && !line.substring(1).isBlank() && Character.isLetter(line.substring(1).strip().charAt(0))) {
                fault("percent", false, file, i, e, "% starts a comment: the rest of this line is not printed. A percent sign is \\%.",
                    "Write \\%", List.of(new Edit(file, i, i + 1, "\\%")));
            }
            i = e;
        }

        private int eol(int from) {
            final int e = t.indexOf('\n', from);
            return e < 0 ? n : e;
        }

        private void newline() {
            mode[i] = plain();
            i++;
            if (!math) {
                return;
            }
            int k = i;
            while (k < n && (t.charAt(k) == ' ' || t.charAt(k) == '\t')) {
                k++;
            }
            if (k >= n || t.charAt(k) != '\n') {
                return;
            }
            // an empty line ends a paragraph, and LaTeX stops on a formula that holds one
            int z = stack.size() - 1;
            while (z >= 0 && !(stack.get(z).kind == '$' || stack.get(z).kind == 'm' || stack.get(z).kind == 'e'
                && MATHS.contains(bare(stack.get(z).name)))) {
                z--;
            }
            if (z < 0) {
                return;
            }
            final Open o = stack.get(z);
            if (o.kind == '$') {
                fault("dollar", true, file, o.at, o.body, "This " + (o.name.equals("$$") ? "$$" : "$")
                    + " is not closed before the end of the paragraph.");
                while (stack.size() > z) {
                    stack.remove(stack.size() - 1);
                }
                math = false;
                // what was taken for a formula is most likely text
                fill(o.body, i, TEXT);
            } else {
                int e = k + 1;
                while (e < n && (t.charAt(e) == ' ' || t.charAt(e) == '\t')) {
                    e++;
                }
                fault("blank", true, file, i, Math.max(i + 1, k), "An empty line in a formula: LaTeX stops here.", "Take the line out",
                    List.of(new Edit(file, i, k + 1, "")));
                fill(i, e, MATH);
                i = e;
            }
        }

        private void unclosed(Open o) {
            switch (o.kind) {
                case '{' -> fault("brace", true, file, o.at, o.at + 1, "This { is not closed.");
                case '$' -> {
                    fault("dollar", true, file, o.at, o.body, "This " + (o.name.equals("$$") ? "$$" : "$") + " is not closed.");
                    math = o.math;
                }
                case 'm' -> {
                    fault("math", true, file, o.at, o.body, "This " + o.name + " is not closed by "
                        + (o.name.equals("\\[") ? "\\]" : "\\)") + ".");
                    math = o.math;
                }
                case 'l' -> fault("left", true, file, o.at, o.body, "A \\left without its \\right: write \\right. for none.");
                default -> {
                    if (!(o.name.equals("document") && !file.equals(main))) {
                        fault("env", true, file, o.at, o.body, "\\begin{" + o.name + "} is not closed by \\end{" + o.name + "}.");
                    }
                    close(o, n, n);
                }
            }
        }

        private void brace() {
            mode[i] = math ? MATH : CODE;
            Open o = top();
            // a group may not close over a \left or a $ left open
            while (o != null && (o.kind == 'l' || o.kind == '$' && hasBrace())) {
                stack.remove(stack.size() - 1);
                unclosed(o);
                o = top();
            }
            if (o != null && o.kind == '{') {
                stack.remove(stack.size() - 1);
                math = o.math;
            } else {
                fault("brace", true, file, i, i + 1, "A } too many: no { is open here.", "Take it out",
                    List.of(new Edit(file, i, i + 1, "")));
            }
            i++;
        }

        /** True when a group opened before the innermost formula is still open, inside the same environment. */
        private boolean hasBrace() {
            for (int k = stack.size() - 1; k >= 0; k--) {
                if (stack.get(k).kind == '{') {
                    return true;
                }
                if (stack.get(k).kind == 'e') {
                    return false;
                }
            }
            return false;
        }

        private void dollar() {
            final boolean two = i + 1 < n && t.charAt(i + 1) == '$';
            Open o = top();
            if (math) {
                while (o != null && o.kind == 'l') {
                    stack.remove(stack.size() - 1);
                    unclosed(o);
                    o = top();
                }
                if (o != null && o.kind == '$') {
                    final boolean both = o.name.equals("$$");
                    final int len = both && two ? 2 : 1;
                    if (both && !two) {
                        fault("dollar", true, file, i, i + 1, "A formula opened by $$ is closed by $$.", "Write $$",
                            List.of(new Edit(file, i, i + 1, "$$")));
                    }
                    stack.remove(stack.size() - 1);
                    fill(i, i + len, MATH);
                    zones.add(new Zone(file, o.at, o.body, i, i + len, o.name, both));
                    math = o.math;
                    i += len;
                    return;
                }
                if (o != null && o.kind == '{') {
                    // $ in a group of a formula: the group is not closed
                    for (int k = stack.size() - 1; k >= 0; k--) {
                        if (stack.get(k).kind == '$') {
                            while (stack.size() > k + 1) {
                                unclosed(stack.remove(stack.size() - 1));
                            }
                            dollar();
                            return;
                        }
                    }
                }
                fault("dollar", true, file, i, i + 1, "A $ inside a formula: it is in math already.", "Take it out",
                    List.of(new Edit(file, i, i + 1, "")));
                mode[i] = MATH;
                i++;
                return;
            }
            final int len = two ? 2 : 1;
            stack.add(new Open('$', two ? "$$" : "$", i, i + len, false));
            fill(i, i + len, MATH);
            math = true;
            i += len;
        }

        private void sign(int from, char s) {
            switch (s) {
                case '[', '(' -> {
                    if (math) {
                        fault("math", true, file, from, from + 2, "\\" + s + " inside a formula: it is in math already.");
                    } else {
                        stack.add(new Open('m', "\\" + s, from, from + 2, false));
                        math = true;
                        fill(from, from + 2, MATH);
                    }
                }
                case ']', ')' -> {
                    final String want = s == ']' ? "\\[" : "\\(";
                    Open o = top();
                    while (o != null && (o.kind == 'l' || o.kind == '{' && opened('m', want))) {
                        stack.remove(stack.size() - 1);
                        unclosed(o);
                        o = top();
                    }
                    if (o != null && o.kind == 'm' && o.name.equals(want)) {
                        stack.remove(stack.size() - 1);
                        zones.add(new Zone(file, o.at, o.body, from, from + 2, o.name, s == ']'));
                        fill(from, from + 2, MATH);
                        math = o.math;
                    } else {
                        fault("math", true, file, from, from + 2, "\\" + s + " without its " + want + ".");
                    }
                }
                case '\\' -> {
                    final Open o = top();
                    if (o != null && o.kind == 'l' && inRows()) {
                        fault("left", true, file, o.at, o.body, "\\left and \\right must stand on the same line of an alignment.");
                        stack.remove(stack.size() - 1);
                    }
                    final Open e = top();
                    if (e != null && e.kind == 'e' && e.rows) {
                        endRow(e, from);
                        startRow(e, from + 2);
                    }
                }
                default -> {
                }
            }
        }

        private boolean opened(char kind, String name) {
            for (int k = stack.size() - 1; k >= 0; k--) {
                if (stack.get(k).kind == kind && stack.get(k).name.equals(name)) {
                    return true;
                }
            }
            return false;
        }

        private boolean inRows() {
            for (int k = stack.size() - 1; k >= 0; k--) {
                if (stack.get(k).kind == 'e') {
                    final String b = bare(stack.get(k).name);
                    return stack.get(k).rows || b.equals("aligned") || b.equals("split") || b.equals("align") || b.equals("gather");
                }
            }
            return false;
        }

        // --- Numbered formulas ----------------------------------------

        private void startRow(Open e, int from) {
            e.rowFrom = from;
            e.counted = false;
            e.rowNumber = "";
            if (!e.name.endsWith("*")) {
                e.rowNumber = count("equation");
                e.counted = true;
            }
        }

        private void endRow(Open e, int to) {
            if (!e.name.endsWith("*") && e.node != null && !e.rowNumber.isEmpty()) {
                e.node.number = e.node.number.isEmpty() ? e.rowNumber : e.node.number.replaceFirst("–.*", "") + "–" + e.rowNumber;
            }
        }

        // --- Commands -------------------------------------------------

        private int skip(int from) {
            int k = from;
            boolean line = false;
            while (k < n) {
                final char c = t.charAt(k);
                if (c == '%') {
                    k = eol(k);
                } else if (c == '\n') {
                    if (line) {
                        return k;
                    }
                    line = true;
                    k++;
                } else if (c == ' ' || c == '\t') {
                    k++;
                } else {
                    return k;
                }
            }
            return k;
        }

        /** The group that comes: {after its {, its }, after its }}, or null. */
        private int[] group(int from) {
            final int k = skip(from);
            if (k >= n || t.charAt(k) != '{') {
                return null;
            }
            int depth = 0;
            for (int e = k; e < n; e++) {
                final char c = t.charAt(e);
                if (c == '\\') {
                    e++;
                } else if (c == '%') {
                    e = eol(e);
                } else if (c == '{') {
                    depth++;
                } else if (c == '}' && --depth == 0) {
                    return new int[] {k + 1, e, e + 1};
                }
            }
            return null;
        }

        private int[] option(int from) {
            final int k = skip(from);
            if (k >= n || t.charAt(k) != '[') {
                return null;
            }
            int depth = 0;
            for (int e = k + 1; e < n && e < k + 4000; e++) {
                final char c = t.charAt(e);
                if (c == '\\') {
                    e++;
                } else if (c == '{') {
                    depth++;
                } else if (c == '}') {
                    if (--depth < 0) {
                        return null;
                    }
                } else if (c == ']' && depth == 0) {
                    return new int[] {k + 1, e, e + 1};
                }
            }
            return null;
        }

        private void command() {
            final int from = i;
            int k = i + 1;
            while (k < n && (Character.isLetter(t.charAt(k)) || at && t.charAt(k) == '@')) {
                k++;
            }
            if (k == i + 1) {
                i = Math.min(n, k + 1);
                fill(from, i, math ? MATH : CODE);
                if (k < n) {
                    sign(from, t.charAt(k));
                }
                return;
            }
            final String name = t.substring(i + 1, k);
            i = k;
            fill(from, k, math ? MATH : CODE);
            if (!setup) {
                uses.add(new Use(name, file, from, math));
            }
            final String[] alias = aliases.get(name);
            if (alias != null) {
                if (alias[0].equals("begin")) {
                    begin(from, alias[1], k);
                } else {
                    end(from, alias[1], k, true);
                }
                return;
            }
            final Integer level = LEVELS.get(name);
            if (level != null && !setup) {
                section(from, name, level);
                return;
            }
            if (REFS.contains(name) || name.equals("hyperref")) {
                names(from, name, refs);
                return;
            }
            if (CITES.contains(name)) {
                names(from, name, cites);
                return;
            }
            switch (name) {
                case "begin", "end" -> {
                    final int[] g = group(k);
                    if (g == null) {
                        fault("env", true, file, from, k, "\\" + name + " without its name: \\" + name + "{...}.");
                        return;
                    }
                    fill(from, g[2], math ? MATH : CODE);
                    final String env = t.substring(g[0], g[1]).strip();
                    i = g[2];
                    if (name.equals("begin")) {
                        begin(from, env, g[2]);
                    } else {
                        end(from, env, g[2], false);
                    }
                }
                case "label" -> {
                    final int[] g = group(k);
                    if (g != null) {
                        label(t.substring(g[0], g[1]).strip(), g[0], g[1]);
                        fill(from, g[2], CODE);
                        i = g[2];
                    }
                }
                case "caption", "captionof" -> caption(from, name, k);
                case "left" -> {
                    int e = skip(k);
                    e = e < n && t.charAt(e) == '\\' ? word(e) : e + 1;
                    fill(k, e, MATH);
                    stack.add(new Open('l', "left", from, Math.min(n, e), math));
                    i = Math.min(n, e);
                }
                case "right" -> {
                    int e = skip(k);
                    e = e < n && t.charAt(e) == '\\' ? word(e) : e + 1;
                    Open o = top();
                    while (o != null && o.kind == '{' && opened('l', "left") && !crosses()) {
                        stack.remove(stack.size() - 1);
                        unclosed(o);
                        o = top();
                    }
                    if (o != null && o.kind == 'l') {
                        stack.remove(stack.size() - 1);
                    } else {
                        fault("left", true, file, from, k, "A \\right without its \\left.");
                    }
                    fill(k, e, MATH);
                    i = Math.min(n, e);
                }
                case "text", "mbox", "intertext", "textrm", "textnormal", "hbox", "textit", "textbf", "parbox", "footnote", "fbox" -> {
                    if (math) {
                        final int g = skip(k);
                        if (g < n && t.charAt(g) == '{') {
                            fill(g, g + 1, CODE);
                            stack.add(new Open('{', "", g, g + 1, true));
                            math = false;
                            i = g + 1;
                        }
                    }
                }
                case "nonumber", "notag" -> {
                    for (int s = stack.size() - 1; s >= 0; s--) {
                        final Open o = stack.get(s);
                        if (o.kind == 'e' && o.rows) {
                            if (o.counted) {
                                counters.merge("equation", -1, Integer::sum);
                            }
                            o.counted = false;
                            o.rowNumber = "";
                            break;
                        }
                    }
                }
                case "tag" -> {
                    final int[] g = group(k);
                    if (g != null) {
                        for (int s = stack.size() - 1; s >= 0; s--) {
                            final Open o = stack.get(s);
                            if (o.kind == 'e' && o.rows) {
                                if (o.counted) {
                                    counters.merge("equation", -1, Integer::sum);
                                }
                                o.counted = false;
                                o.rowNumber = t.substring(g[0], g[1]);
                                break;
                            }
                        }
                        i = g[2];
                        fill(from, i, MATH);
                    }
                }
                case "documentclass", "LoadClass" -> {
                    final int[] o = option(k), g = group(o == null ? k : o[2]);
                    if (g != null && !setup) {
                        docClass = t.substring(g[0], g[1]).strip();
                        classOptions = o == null ? "" : t.substring(o[0], o[1]);
                        classEnd = eol(g[2]);
                        i = g[2];
                        fill(from, i, CODE);
                        if (chapters()) {
                            within.putIfAbsent("equation", "chapter");
                            within.putIfAbsent("figure", "chapter");
                            within.putIfAbsent("table", "chapter");
                        }
                    }
                }
                case "usepackage", "RequirePackage" -> uses(from, k);
                case "input", "include", "subfile", "import", "subimport" -> input(from, name, k);
                case "includegraphics" -> {
                    int a = k;
                    if (a < n && t.charAt(a) == '*') {
                        a++;
                    }
                    final int[] o = option(a), g = group(o == null ? a : o[2]);
                    if (g != null) {
                        final String p = t.substring(g[0], g[1]).strip();
                        graphics.add(new Ref(p, name, file, from, g[0], g[1]));
                        for (Node h : held) {
                            if (h.sort == Sort.FIGURE || h.sort == Sort.SLIDE) {
                                h.files.add(p);
                                break;
                            }
                        }
                        i = g[2];
                        fill(from, i, CODE);
                    }
                }
                case "graphicspath" -> {
                    final int[] g = group(k);
                    if (g != null) {
                        final Matcher m = Pattern.compile("\\{([^}]*)\\}").matcher(t.substring(g[0], g[1]));
                        while (m.find()) {
                            graphicsPath.add(m.group(1));
                        }
                        i = g[2];
                        fill(from, i, CODE);
                    }
                }
                case "bibliography", "addbibresource", "nobibliography" -> {
                    final int[] o = option(k), g = group(o == null ? k : o[2]);
                    if (g != null) {
                        int a = g[0];
                        for (String f : t.substring(g[0], g[1]).split(",", -1)) {
                            if (!f.isBlank()) {
                                final int lead = f.length() - f.stripLeading().length();
                                bibFiles.add(new Ref(f.strip(), name, file, from, a + lead, a + lead + f.strip().length()));
                            }
                            a += f.length() + 1;
                        }
                        i = g[2];
                        fill(from, i, CODE);
                    }
                    if (!name.equals("addbibresource") && !setup) {
                        references(from, i);
                    }
                }
                case "printbibliography" -> {
                    final int[] o = option(k);
                    i = o == null ? k : o[2];
                    fill(from, i, CODE);
                    references(from, i);
                }
                case "bibitem" -> {
                    final int[] o = option(k), g = group(o == null ? k : o[2]);
                    if (g != null) {
                        final String key = t.substring(g[0], g[1]).strip();
                        final int e = Math.min(n, firstOf(g[2], "\\bibitem", "\\end{thebibliography}"));
                        final String what = t.substring(g[2], e).replaceAll("\\\\[A-Za-z]+\\s*|[{}~]", " ").replaceAll("\\s+", " ")
                            .strip();
                        entries.putIfAbsent(key, new Entry(key, "bibitem", Map.of("title", what), file, g[0]));
                        i = g[2];
                        fill(from, i, CODE);
                    }
                }
                case "title" -> {
                    final int[] o = option(k), g = group(o == null ? k : o[2]);
                    if (g != null && !setup) {
                        title = clean(t.substring(g[0], g[1]));
                        root.titleFrom = g[0];
                        root.titleTo = g[1];
                    }
                }
                case "frametitle" -> {
                    final int[] g = group(k);
                    if (g != null && !held.isEmpty() && held.peek().sort == Sort.SLIDE) {
                        held.peek().title = clean(t.substring(g[0], g[1]));
                    }
                }
                case "newcommand", "renewcommand", "providecommand", "DeclareRobustCommand", "def", "gdef", "edef", "let",
                    "DeclareMathOperator", "DeclarePairedDelimiter", "NewDocumentCommand", "RenewDocumentCommand",
                    "ProvideDocumentCommand", "DeclareDocumentCommand", "newenvironment", "renewenvironment", "newtheorem",
                    "NewDocumentEnvironment", "newcolumntype", "newif" -> define(from, name, k);
                case "appendix" -> {
                    appendix = true;
                    numbers[chapters() ? 1 : 2] = 0;
                    section = root;
                    src.stops.add(from);
                }
                case "numberwithin", "counterwithin" -> {
                    final int[] a = group(k), b = a == null ? null : group(a[2]);
                    if (b != null) {
                        within.put(t.substring(a[0], a[1]).strip(), t.substring(b[0], b[1]).strip());
                        i = b[2];
                        fill(from, i, CODE);
                    }
                }
                case "setcounter" -> {
                    final int[] a = group(k), b = a == null ? null : group(a[2]);
                    if (b != null) {
                        final String c = t.substring(a[0], a[1]).strip();
                        try {
                            final int v = Integer.parseInt(t.substring(b[0], b[1]).strip());
                            final Integer l = LEVELS.get(c);
                            if (l != null) {
                                numbers[l + 1] = v;
                            } else {
                                counters.put(c, v);
                            }
                        } catch (NumberFormatException ignored) {
                            // a counter set from another: its number is not followed
                        }
                        i = b[2];
                        fill(from, i, CODE);
                    }
                }
                case "todo", "missingfigure" -> {
                    final int[] o = option(k), g = group(o == null ? k : o[2]);
                    if (g != null && !setup && body()) {
                        todos.add(new Todo(file, from, g[2], clean(t.substring(g[0], g[1]))));
                        i = g[2];
                        fill(from, i, CODE);
                    }
                }
                case "iffalse" -> suppressed(from, k);
                case "makeatletter" -> at = true;
                case "makeatother" -> at = setup;
                case "verb", "lstinline", "mintinline", "path" -> {
                    int a = k;
                    if (a < n && t.charAt(a) == '*') {
                        a++;
                    }
                    final int[] o = option(a);
                    a = o == null ? a : o[2];
                    if (name.equals("mintinline")) {
                        final int[] g = group(a);
                        a = g == null ? a : g[2];
                    }
                    if (a < n) {
                        final char d = t.charAt(a);
                        final int e = d == '{' ? t.indexOf('}', a + 1) : t.indexOf(d, a + 1);
                        i = e < 0 || e > eol(a) ? eol(a) : e + 1;
                        fill(from, i, VERBATIM);
                    }
                }
                case "endinput" -> {
                    fill(k, n, COMMENT);
                    i = n;
                }
                default -> {
                    final Integer args = NAMES.get(name);
                    if (args != null) {
                        int e = k;
                        if (e < n && t.charAt(e) == '*') {
                            e++;
                        }
                        for (int a = 0; a < args; a++) {
                            int[] o = option(e);
                            while (o != null) {
                                e = o[2];
                                o = option(e);
                            }
                            final int[] g = group(e);
                            if (g == null) {
                                break;
                            }
                            e = g[2];
                        }
                        fill(from, e, math ? MATH : CODE);
                        i = e;
                    } else if (!math && body()) {
                        // the options of any command are not text
                        final int[] o = k < n && t.charAt(k) == '[' ? option(k) : null;
                        if (o != null && !name.equals("item")) {
                            fill(k, o[2], CODE);
                            i = o[2];
                        }
                    }
                }
            }
        }

        private int word(int at0) {
            int e = at0 + 1;
            while (e < n && Character.isLetter(t.charAt(e))) {
                e++;
            }
            return Math.min(n, e == at0 + 1 ? e + 1 : e);
        }

        private boolean crosses() {
            for (int k = stack.size() - 1; k >= 0; k--) {
                if (stack.get(k).kind == 'l') {
                    return false;
                }
                if (stack.get(k).kind != '{') {
                    return true;
                }
            }
            return true;
        }

        private int firstOf(int from, String... what) {
            int best = Integer.MAX_VALUE;
            for (String w : what) {
                final int k = t.indexOf(w, from);
                if (k >= 0) {
                    best = Math.min(best, k);
                }
            }
            return best;
        }

        private void names(int from, String name, List<Ref> into) {
            int k = i;
            if (k < n && t.charAt(k) == '*') {
                k++;
            }
            if (name.equals("hyperref")) {
                final int[] o = option(k);
                if (o != null) {
                    into.add(new Ref(t.substring(o[0], o[1]).strip(), name, file, from, o[0], o[1]));
                    fill(from, o[2], CODE);
                    i = o[2];
                }
                return;
            }
            int[] o = option(k);
            while (o != null) {
                k = o[2];
                o = option(k);
            }
            int groups = name.endsWith("range") ? 2 : 1;
            while (groups-- > 0) {
                final int[] g = group(k);
                if (g == null) {
                    break;
                }
                int a = g[0];
                for (String r : t.substring(g[0], g[1]).split(",", -1)) {
                    final String s = r.strip();
                    if (!s.isEmpty() && !s.equals("*") && !s.contains("#")) {
                        final int lead = r.indexOf(s);
                        into.add(new Ref(s, name, file, from, a + lead, a + lead + s.length()));
                    }
                    a += r.length() + 1;
                }
                k = g[2];
            }
            fill(from, k, math ? MATH : CODE);
            i = k;
        }

        private void uses(int from, int k) {
            final int[] o = option(k), g = group(o == null ? k : o[2]);
            if (g == null) {
                return;
            }
            int a = g[0];
            for (String p : t.substring(g[0], g[1]).split(",", -1)) {
                final String s = p.strip();
                if (!s.isEmpty()) {
                    final int lead = p.indexOf(s);
                    packages.putIfAbsent(s, new Loaded(s, o == null ? "" : t.substring(o[0], o[1]), file, a + lead,
                        a + lead + s.length()));
                    // a package of the document's own folder: what it defines counts too
                    final Path own = find(folder(), s, ".sty");
                    if (own != null && !sources.containsKey(own)) {
                        final String text = texts.apply(own);
                        if (text != null) {
                            final Source src2 = new Source(own, text);
                            sources.put(own, src2);
                            new Reader(src2, true).run();
                        }
                    }
                }
                a += p.length() + 1;
            }
            i = g[2];
            fill(from, i, CODE);
        }

        private void input(int from, String name, int k) {
            int[] g = group(k);
            String dir = "";
            if (g == null) {
                // \input file: plain TeX's way
                final int a = skip(k);
                int e = a;
                while (e < n && !Character.isWhitespace(t.charAt(e)) && t.charAt(e) != '%' && t.charAt(e) != '\\') {
                    e++;
                }
                if (e == a || !name.equals("input")) {
                    return;
                }
                g = new int[] {a, e, e};
            } else if (name.endsWith("import")) {
                dir = t.substring(g[0], g[1]).strip();
                g = group(g[2]);
                if (g == null) {
                    return;
                }
            }
            final String f = t.substring(g[0], g[1]).strip();
            i = g[2];
            fill(from, i, CODE);
            if (setup || f.contains("#") || f.contains("\\")) {
                return;
            }
            inputs.add(new Ref(dir + f, name, file, from, g[0], g[1]));
            final Path p = find(folder(), dir + f, ".tex", "");
            if (p == null || sources.containsKey(p)) {
                return;
            }
            final String text = texts.apply(p);
            if (text == null) {
                return;
            }
            final Node h = holder();
            final int kids = h.kids.size(), before = sections;
            include(p, text);
            if (sections != before) {
                // the section before it ends here: what is in the file has sections of its own
                src.stops.add(from);
            } else if (bodyAt >= 0) {
                // nothing but text and floats in it: it is a thing of the tree, and holds them
                final Node in = new Node(Sort.INPUT, 0, file, from);
                in.end = i;
                in.title = dir + f;
                in.files.add(p.toString());
                final List<Node> inside = new ArrayList<>(h.kids.subList(kids, h.kids.size()));
                h.kids.subList(kids, h.kids.size()).clear();
                for (Node c : inside) {
                    c.parent = in;
                    in.kids.add(c);
                }
                in.parent = h;
                h.kids.add(in);
            }
        }

        private void references(int from, int to) {
            src.stops.add(from);
            final Node r = new Node(Sort.REFERENCES, 0, file, from);
            r.end = to;
            r.title = "References";
            r.parent = root;
            root.kids.add(r);
        }

        /** \iffalse ... \fi: text put aside. */
        private void suppressed(int from, int k) {
            int depth = 1, e = k;
            final Matcher m = IFS.matcher(t);
            while (depth > 0 && m.find(e)) {
                e = m.end();
                depth += m.group().startsWith("\\fi") ? -1 : 1;
            }
            final int inner = depth == 0 ? m.start() : n, end = depth == 0 ? m.end() : n;
            fill(from, end, COMMENT);
            i = end;
            if (setup || !body()) {
                return;
            }
            final Node s = new Node(Sort.SUPPRESSED, 0, file, from);
            s.end = end;
            s.from = eol(from) < inner ? eol(from) + 1 : k;
            s.to = inner;
            final String text = t.substring(k, inner);
            final Matcher h = Pattern.compile("\\\\(?:sub)*(?:section|chapter|paragraph|caption)\\*?\\s*(?:\\[[^\\]]*\\])?\\{((?:[^{}]"
                + "|\\{[^{}]*\\})*)\\}").matcher(text);
            s.title = h.find() ? clean(h.group(1)) : shorten(clean(text.replaceFirst("^[^\\n]*\\n", "")), 60);
            add(s);
        }

        private void section(int from, String name, int level) {
            int k = i;
            boolean star = false;
            if (k < n && t.charAt(k) == '*') {
                star = true;
                k++;
            }
            final int[] o = option(k), g = group(o == null ? k : o[2]);
            if (g == null) {
                return;
            }
            sections++;
            final Node s = new Node(Sort.SECTION, level, file, from);
            s.env = name;
            s.title = clean(t.substring(g[0], g[1]));
            s.titleFrom = g[0];
            s.titleTo = g[1];
            s.numbered = !star;
            Node p = section;
            while (p != root && p.level >= level) {
                p = p.parent;
            }
            // a float left open does not hold sections
            held.clear();
            s.parent = p;
            p.kids.add(s);
            section = s;
            if (!star) {
                numbers[level + 1]++;
                for (int l = level + 2; l < numbers.length; l++) {
                    numbers[l] = 0;
                }
                for (Map.Entry<String, String> w : within.entrySet()) {
                    final Integer of = LEVELS.get(w.getValue());
                    if (of != null && of >= level) {
                        counters.put(w.getKey(), 0);
                    }
                }
                s.number = level <= (chapters() ? 2 : 3) ? number(level) : "";
            }
            fill(i, g[0], CODE);
            i = g[0] - 1;
        }

        private void label(String name, int from, int to) {
            if (name.isEmpty() || setup || name.contains("#")) {
                return;
            }
            String kind = "section", number = section == root ? "" : section.number;
            Node owner = section;
            boolean early = false;
            for (int k = stack.size() - 1; k >= 0; k--) {
                final Open o = stack.get(k);
                if (o.kind != 'e') {
                    continue;
                }
                final String b = bare(o.name);
                if (o.rows || MATHS.contains(b)) {
                    kind = "equation";
                    number = o.rows ? o.rowNumber : "";
                    owner = o.node == null ? section : o.node;
                } else if (o.node != null && (o.node.sort == Sort.FIGURE || o.node.sort == Sort.TABLE
                    || o.node.sort == Sort.ALGORITHM)) {
                    kind = o.node.sort == Sort.FIGURE ? "figure" : o.node.sort == Sort.TABLE ? "table" : "algorithm";
                    owner = o.node;
                    number = o.node.number;
                    early = !o.captioned;
                } else if (o.node != null && o.node.sort == Sort.THEOREM) {
                    kind = o.node.env;
                    number = o.node.number;
                    owner = o.node;
                } else if (b.equals("enumerate")) {
                    kind = "item";
                    number = "";
                } else if (b.startsWith("sub") && (b.endsWith("figure") || b.endsWith("table"))) {
                    kind = b;
                    number = "";
                    for (Node h : held) {
                        owner = h;
                        break;
                    }
                } else {
                    continue;
                }
                final Label l = new Label(name, file, from, to, kind, number, owner, early);
                o.labels.add(l);
                put(l);
                return;
            }
            put(new Label(name, file, from, to, kind, number, owner, false));
        }

        private void put(Label l) {
            labels.add(l);
            final Label first = byName.putIfAbsent(l.name, l);
            if (first != null) {
                fault("twice", false, file, l.from, l.to, "The label " + l.name + " is given twice: the first is at line "
                    + (sources.get(first.file).line(first.from) + 1) + (first.file.equals(file) ? "" : " of "
                    + first.file.getFileName()) + ".");
            }
            if (l.owner != null && l.owner.label.isEmpty() && l.owner != root) {
                l.owner.label = l.name;
            }
        }

        private void caption(int from, String name, int k) {
            int a = k;
            if (a < n && t.charAt(a) == '*') {
                a++;
            }
            String of = null;
            if (name.equals("captionof")) {
                final int[] f = group(a);
                if (f == null) {
                    return;
                }
                of = t.substring(f[0], f[1]).strip();
                a = f[2];
            }
            final int[] o = option(a), g = group(o == null ? a : o[2]);
            if (g == null) {
                return;
            }
            for (int s = stack.size() - 1; s >= 0; s--) {
                final Open e = stack.get(s);
                if (e.kind != 'e') {
                    continue;
                }
                final String b = bare(e.name);
                if (b.equals("subfigure") || b.equals("subtable") || b.equals("minipage") && of == null && e.node == null
                    && inSub(s)) {
                    break;
                }
                if (e.node != null && (e.node.sort == Sort.FIGURE || e.node.sort == Sort.TABLE || e.node.sort == Sort.ALGORITHM)) {
                    if (!e.captioned) {
                        e.captioned = true;
                        e.node.title = clean(t.substring(g[0], g[1]));
                        e.node.titleFrom = g[0];
                        e.node.titleTo = g[1];
                        e.node.number = count(of != null ? of : e.node.sort == Sort.FIGURE ? "figure" : e.node.sort == Sort.TABLE
                            ? "table" : "algorithm");
                    }
                    break;
                }
            }
            fill(k, g[0], CODE);
            i = g[0] - 1;
        }

        private boolean inSub(int s) {
            for (int k = s - 1; k >= 0; k--) {
                final String b = bare(stack.get(k).name);
                if (b.equals("subfigure") || b.equals("subtable")) {
                    return true;
                }
            }
            return false;
        }

        // --- Environments ---------------------------------------------

        private void begin(int from, String env, int body) {
            final String b = bare(env);
            final Open o = new Open('e', env, from, body, math);
            i = body;
            if (setup) {
                stack.add(o);
                return;
            }
            if (VERBATIMS.contains(b)) {
                final String close = "\\end{" + env + "}";
                final int e = t.indexOf(close, body), stop = e < 0 ? n : e + close.length();
                fill(from, stop, VERBATIM);
                i = stop;
                if (e < 0) {
                    fault("env", true, file, from, body, "\\begin{" + env + "} is not closed by \\end{" + env + "}.");
                }
                envs.add(new Env(env, file, from, body, e < 0 ? n : e, stop));
                if (b.equals("lstlisting") || b.equals("minted")) {
                    final Node l = new Node(Sort.LISTING, 0, file, from);
                    l.end = stop;
                    l.env = env;
                    final int[] op = option(body);
                    final String opts = op == null ? "" : t.substring(op[0], op[1]);
                    final Matcher c = Pattern.compile("caption\\s*=\\s*(\\{[^}]*\\}|[^,]*)").matcher(opts);
                    l.title = c.find() ? clean(c.group(1)) : "Listing";
                    final Matcher lb = Pattern.compile("label\\s*=\\s*\\{?([^,}\\]]+)").matcher(opts);
                    if (!l.title.equals("Listing")) {
                        l.number = count("lstlisting");
                    }
                    add(l);
                    if (lb.find()) {
                        put(new Label(lb.group(1).strip(), file, op[0] + lb.start(1), op[0] + lb.end(1), "listing", l.number, l, false));
                    }
                }
                return;
            }
            if (env.equals("document")) {
                if (file.equals(main)) {
                    documentAt = from;
                    bodyAt = body;
                    final Node p = new Node(Sort.PREAMBLE, 0, file, 0);
                    p.end = from;
                    p.title = "Preamble";
                    p.parent = root;
                    root.kids.add(0, p);
                }
                stack.add(o);
                return;
            }
            if (MATHS.contains(b)) {
                if (math) {
                    fault("math", true, file, from, body, "\\begin{" + env + "} inside a formula: it makes a formula of its own.");
                }
                final Node e = new Node(Sort.EQUATION, 0, file, from);
                e.env = env;
                e.numbered = NUMBERED.contains(b) && !env.endsWith("*");
                o.node = add(e);
                math = true;
                o.rows = NUMBERED.contains(b) && !b.equals("multline");
                if (b.startsWith("alignat")) {
                    final int[] g = group(body);
                    if (g != null) {
                        fill(body, g[2], MATH);
                        i = g[2];
                    }
                }
                fill(from, body, MATH);
                if (b.equals("multline")) {
                    e.number = e.numbered ? count("equation") : "";
                    o.rowNumber = e.number;
                }
                if (o.rows) {
                    startRow(o, body);
                }
                stack.add(o);
                return;
            }
            Sort s = null;
            if (FIGURES.contains(b)) {
                s = Sort.FIGURE;
            } else if (TABLES.contains(b)) {
                s = Sort.TABLE;
            } else if (b.equals("algorithm")) {
                s = Sort.ALGORITHM;
            } else if (theorems.containsKey(env)) {
                s = Sort.THEOREM;
            } else if (b.equals("abstract")) {
                s = Sort.ABSTRACT;
            } else if (b.equals("frame")) {
                s = Sort.SLIDE;
            } else if (b.equals("thebibliography")) {
                references(from, body);
                o.node = root.kids.get(root.kids.size() - 1);
            }
            if (s != null) {
                final Node f = new Node(s, 0, file, from);
                f.env = env;
                f.title = switch (s) {
                    case ABSTRACT -> "Abstract";
                    case THEOREM -> theorems.get(env);
                    default -> "";
                };
                o.node = add(f);
                o.held = true;
                held.push(f);
                if (s == Sort.THEOREM) {
                    f.number = count(env);
                    final int[] op = option(body);
                    if (op != null) {
                        f.title += " (" + clean(t.substring(op[0], op[1])) + ")";
                    }
                } else if (s == Sort.SLIDE) {
                    f.number = count("frame");
                    final int[] op = option(body), g = group(op == null ? body : op[2]);
                    if (g != null) {
                        f.title = clean(t.substring(g[0], g[1]));
                    }
                }
            }
            stack.add(o);
            // what follows the name is not text: places, columns, widths
            int k = body;
            int[] op = option(k);
            while (op != null) {
                fill(k, op[2], math ? MATH : CODE);
                k = op[2];
                op = option(k);
            }
            final int groups = switch (b) {
                case "tabular", "array", "longtable", "minipage", "subfigure", "subtable", "multicols", "thebibliography",
                    "alignedat", "adjustbox", "spacing", "adjustwidth" -> 1;
                case "tabularx", "wrapfigure", "wraptable", "tabulary" -> 2;
                default -> b.equals("tabular") && env.endsWith("*") ? 2 : 0;
            };
            for (int a = 0; a < (env.equals("tabular*") ? 2 : groups); a++) {
                final int[] g = group(k);
                if (g == null) {
                    break;
                }
                fill(k, g[2], math ? MATH : CODE);
                k = g[2];
                op = option(k);
                if (op != null) {
                    fill(k, op[2], CODE);
                    k = op[2];
                }
            }
            i = k;
        }

        private void end(int from, String env, int after, boolean alias) {
            i = after;
            int k = stack.size() - 1;
            while (k >= 0 && !(stack.get(k).kind == 'e' && stack.get(k).name.equals(env))) {
                k--;
            }
            if (k < 0) {
                if (setup) {
                    return;
                }
                final Open o = innermost();
                final int nameAt = after - env.length() - 1;
                if (o != null && !alias && Near.distance(o.name, env) <= 2) {
                    fault("env", true, file, from, after, "\\begin{" + o.name + "} is closed by \\end{" + env + "}.",
                        "Write \\end{" + o.name + "}", List.of(new Edit(file, nameAt, after - 1, o.name)));
                    k = stack.indexOf(o);
                } else {
                    fault("env", true, file, from, after, "\\end{" + env + "} without its \\begin{" + env + "}"
                        + (o == null ? "." : ": \\begin{" + o.name + "} is open here."));
                    return;
                }
            }
            while (stack.size() > k + 1) {
                unclosed(stack.remove(stack.size() - 1));
            }
            close(stack.remove(k), from, after);
        }

        private Open innermost() {
            for (int k = stack.size() - 1; k >= 0; k--) {
                if (stack.get(k).kind == 'e') {
                    return stack.get(k);
                }
            }
            return null;
        }

        private void close(Open o, int from, int after) {
            if (setup) {
                return;
            }
            envs.add(new Env(o.name, file, o.at, o.body, from, after));
            final String b = bare(o.name);
            if (MATHS.contains(b)) {
                zones.add(new Zone(file, o.at, o.body, from, after, o.name, !b.equals("math")));
                fill(from, after, MATH);
                if (o.rows) {
                    final String last = t.substring(Math.min(o.rowFrom, from), from);
                    final boolean empty = last.replaceAll("%[^\\n]*", "").isBlank() && o.rowFrom > o.body;
                    if (empty && o.counted) {
                        fault("row", false, file, o.rowFrom - 2, o.rowFrom, "This last \\\\ adds an empty line"
                            + (o.name.endsWith("*") ? "." : ", and it gets a number."), "Take it out",
                            List.of(new Edit(file, o.rowFrom - 2, o.rowFrom, "")));
                    }
                    endRow(o, from);
                }
                math = o.math;
            }
            if (o.node != null) {
                o.node.end = after;
                o.node.from = o.body;
                o.node.to = from;
                if (o.node.sort == Sort.EQUATION) {
                    o.node.title = t.substring(o.body, from).replaceAll("\\\\label\\{[^}]*\\}", " ").replaceAll("\\s+", " ").strip();
                }
            }
            if (o.held) {
                held.remove(o.node);
                if (o.node.sort == Sort.FIGURE || o.node.sort == Sort.TABLE) {
                    floats.add(new Float(o.node, o.labels, o.captioned));
                    if (o.node.title.isEmpty() && !o.node.files.isEmpty()) {
                        o.node.title = o.node.files.get(0);
                    }
                }
            }
            if (o.name.equals("document")) {
                bodyEnd = from;
                src.stops.add(from);
                fill(after, n, COMMENT);
                i = n;
            }
        }

        // --- Definitions ----------------------------------------------

        private void define(int from, String how, int k0) {
            int k = k0;
            boolean star = false;
            if (k < n && t.charAt(k) == '*') {
                star = true;
                k++;
            }
            k = skip(k);
            String name = null;
            int nameFrom = k, nameTo = k;
            if (how.endsWith("environment") || how.endsWith("Environment") || how.equals("newtheorem") || how.equals("newcolumntype")) {
                final int[] g = group(k);
                if (g == null) {
                    return;
                }
                name = t.substring(g[0], g[1]).strip();
                k = g[2];
                if (how.equals("newtheorem")) {
                    final int[] like = option(k), title0 = group(like == null ? k : like[2]);
                    if (title0 != null) {
                        theorems.put(name, clean(t.substring(title0[0], title0[1])));
                        ownEnvs.add(name);
                        if (like != null) {
                            sharedCounters.put(name, t.substring(like[0], like[1]).strip());
                        }
                        final int[] in = option(title0[2]);
                        if (in != null) {
                            within.put(name, t.substring(in[0], in[1]).strip());
                        }
                        k = in == null ? title0[2] : in[2];
                    }
                } else {
                    ownEnvs.add(name);
                    int[] o = option(k);
                    while (o != null) {
                        k = o[2];
                        o = option(k);
                    }
                    for (int a = 0; a < (how.equals("newcolumntype") ? 1 : how.endsWith("Environment") ? 3 : 2); a++) {
                        final int[] g2 = group(k);
                        if (g2 == null) {
                            break;
                        }
                        k = g2[2];
                    }
                }
                fill(from, k, SETUP);
                i = k;
                return;
            }
            if (k < n && t.charAt(k) == '{') {
                final int[] g = group(k);
                if (g == null) {
                    return;
                }
                name = t.substring(g[0], g[1]).strip();
                nameFrom = g[0];
                nameTo = g[1];
                k = g[2];
            } else if (k < n && t.charAt(k) == '\\') {
                final int e = word(k);
                name = t.substring(k, e);
                nameFrom = k;
                nameTo = e;
                k = e;
            }
            if (name == null || !name.startsWith("\\")) {
                return;
            }
            name = name.substring(1);
            int args = 0;
            String option = null, body = "";
            switch (how) {
                case "def", "gdef", "edef" -> {
                    while (k < n && t.charAt(k) != '{') {
                        if (t.charAt(k) == '#') {
                            args++;
                        }
                        k++;
                    }
                    final int[] g = group(k);
                    if (g != null) {
                        body = t.substring(g[0], g[1]);
                        k = g[2];
                    }
                }
                case "let" -> {
                    k = skip(k);
                    if (k < n && t.charAt(k) == '=') {
                        k = skip(k + 1);
                    }
                    final int e = k < n && t.charAt(k) == '\\' ? word(k) : Math.min(n, k + 1);
                    body = t.substring(k, e);
                    k = e;
                }
                case "newif" -> {
                    final String b = name.startsWith("if") ? name.substring(2) : name;
                    defined.put(b + "true", new Defined(b + "true", how, null, file, nameFrom, nameTo));
                    defined.put(b + "false", new Defined(b + "false", how, null, file, nameFrom, nameTo));
                }
                case "DeclareMathOperator" -> {
                    final int[] g = group(k);
                    if (g != null) {
                        body = "\\operatorname" + (star ? "*" : "") + "{" + t.substring(g[0], g[1]) + "}";
                        k = g[2];
                    }
                }
                case "DeclarePairedDelimiter" -> {
                    final int[] a = group(k), b = a == null ? null : group(a[2]);
                    if (b != null) {
                        args = 1;
                        body = t.substring(a[0], a[1]) + " #1" + t.substring(b[0], b[1]) + " ";
                        k = b[2];
                    }
                }
                case "NewDocumentCommand", "RenewDocumentCommand", "ProvideDocumentCommand", "DeclareDocumentCommand" -> {
                    final int[] a = group(k), b = a == null ? null : group(a[2]);
                    if (b != null) {
                        final String spec = t.substring(a[0], a[1]).replaceAll("\\{[^}]*\\}", "").replaceAll("[^mosOdDr]", "");
                        args = spec.length();
                        option = spec.startsWith("o") || spec.startsWith("O") ? "" : null;
                        body = t.substring(b[0], b[1]);
                        k = b[2];
                    }
                }
                default -> {
                    int[] o = option(k);
                    if (o != null) {
                        try {
                            args = Integer.parseInt(t.substring(o[0], o[1]).strip());
                        } catch (NumberFormatException ignored) {
                            args = 0;
                        }
                        k = o[2];
                        o = option(k);
                        if (o != null) {
                            option = t.substring(o[0], o[1]);
                            k = o[2];
                        }
                    }
                    final int[] g = group(k);
                    if (g != null) {
                        body = t.substring(g[0], g[1]);
                        k = g[2];
                    }
                }
            }
            final TexMath.Macro m = new TexMath.Macro(Math.min(9, args), option, body);
            defined.put(name, new Defined(name, how, m, file, nameFrom, nameTo));
            macros.put(name, m);
            final Matcher a = ALIAS.matcher(body.strip());
            if (args == 0 && a.matches()) {
                aliases.put(name, new String[] {a.group(1), a.group(2)});
            }
            fill(from, k, SETUP);
            i = k;
        }
    }

    private final Map<String, String> sharedCounters = new HashMap<>();

    private static final Pattern MAGIC = Pattern.compile("(?i)^%\\s*!\\s*TeX\\s+(?:TS-)?program\\s*=\\s*(\\S+)");
    private static final Pattern TODO = Pattern.compile("\\b(?:TODO|FIXME|XXX)\\b");
    private static final Pattern IFS = Pattern.compile("\\\\(?:if(?![A-Za-z]*thenelse)[A-Za-z@]*|fi(?![A-Za-z]))");
    private static final Pattern ALIAS = Pattern.compile("\\\\(begin|end)\\{([A-Za-z]+\\*?)\\}");

    // ------------------------------------------------------------------
    // Numbers
    // ------------------------------------------------------------------

    private boolean chapters() {
        return Set.of("report", "book", "memoir", "scrreprt", "scrbook", "amsbook").contains(docClass);
    }

    private String count(String counter) {
        final String c = sharedCounters.getOrDefault(counter, counter);
        final int v = counters.merge(c, 1, Integer::sum);
        final String in = within.get(c);
        final Integer level = in == null ? null : LEVELS.get(in);
        if (level == null || numbers[level + 1] == 0) {
            return String.valueOf(v);
        }
        return number(level) + "." + v;
    }

    /** A section's number: 2.1, or A.1 in an appendix, or II A in Physical Review. */
    private String number(int level) {
        final int top = chapters() ? 0 : 1;
        if (level < 0) {
            return roman(numbers[0]);
        }
        final boolean review = docClass.startsWith("revtex");
        final StringBuilder b = new StringBuilder();
        for (int l = top; l <= level; l++) {
            final int v = numbers[l + 1];
            final String s;
            if (l == top && appendix) {
                s = v < 1 ? "0" : String.valueOf((char) ('A' + Math.min(25, v - 1)));
            } else if (review) {
                s = l == top ? roman(v) : l == top + 1 ? String.valueOf((char) ('A' + Math.max(0, Math.min(25, v - 1))))
                    : String.valueOf(v);
            } else {
                s = String.valueOf(v);
            }
            b.append(b.isEmpty() ? "" : review ? " " : ".").append(s);
        }
        return b.toString();
    }

    private static String roman(int v) {
        final int[] n = {1000, 900, 500, 400, 100, 90, 50, 40, 10, 9, 5, 4, 1};
        final String[] s = {"M", "CM", "D", "CD", "C", "XC", "L", "XL", "X", "IX", "V", "IV", "I"};
        final StringBuilder b = new StringBuilder();
        int r = Math.max(0, Math.min(3999, v));
        for (int k = 0; k < n.length; k++) {
            while (r >= n[k]) {
                b.append(s[k]);
                r -= n[k];
            }
        }
        return b.toString();
    }

    // ------------------------------------------------------------------
    // The end of the reading
    // ------------------------------------------------------------------

    private void finish() {
        root.title = title.isEmpty() ? String.valueOf(main.getFileName()) : title;
        ends(root);
        for (Ref b : bibFiles) {
            final Path p = find(folder(), b.name, "", ".bib");
            final String t = p == null ? null : texts.apply(p);
            if (t != null && !sources.containsKey(p)) {
                final Source s = new Source(p, t);
                Arrays.fill(s.mode, CODE);
                sources.put(p, s);
                bib(p, t);
            }
        }
        zones.sort((a, b) -> Integer.compare(a.start, b.start));
        envs.sort((a, b) -> Integer.compare(a.start, b.start));

    }

    /** Gives each section its end: where the next one of its level or above begins, in its file. */
    private void ends(Node at) {
        final List<Node> all = new ArrayList<>();
        collect(at, all);
        for (Node s : all) {
            final Source src = sources.get(s.file);
            int end = src == null ? s.start : src.text.length();
            for (Node o : all) {
                if (o != s && o.level <= s.level && o.start > s.start && o.file.equals(s.file)) {
                    end = Math.min(end, o.start);
                }
            }
            if (src != null) {
                for (int stop : src.stops) {
                    if (stop > s.start) {
                        end = Math.min(end, stop);
                    }
                }
            }
            s.end = end;
        }
    }

    private static void collect(Node n, List<Node> into) {
        if (n.sort == Sort.SECTION) {
            into.add(n);
        }
        for (Node k : n.kids) {
            collect(k, into);
        }
    }

    private static final Pattern ENTRY = Pattern.compile("@\\s*([A-Za-z]+)\\s*[{(]\\s*([^\\s,{}()]+)\\s*,");
    private static final Pattern FIELD = Pattern.compile("\\G[\\s,]*([A-Za-z][\\w-]*)\\s*=\\s*");

    private void bib(Path file, String t) {
        for (Entry e : parseBib(file, t)) {
            entries.putIfAbsent(e.key, e);
        }
    }

    static List<Entry> parseBib(Path file, String t) {
        final List<Entry> out = new ArrayList<>();
        final Matcher m = ENTRY.matcher(t);
        int from = 0;
        while (m.find(from)) {
            final String type = m.group(1).toLowerCase(Locale.ROOT);
            from = m.end();
            if (type.equals("comment") || type.equals("string") || type.equals("preamble")) {
                continue;
            }
            final Map<String, String> fields = new HashMap<>();
            final Matcher f = FIELD.matcher(t);
            int k = m.end();
            while (f.find(k)) {
                int a = f.end();
                final StringBuilder v = new StringBuilder();
                // a value: braces, quotes, a number or a name, joined by #
                while (a < t.length()) {
                    final char c = t.charAt(a);
                    if (c == '{') {
                        int depth = 0, e = a;
                        while (e < t.length()) {
                            final char d = t.charAt(e);
                            if (d == '\\') {
                                e++;
                            } else if (d == '{') {
                                depth++;
                            } else if (d == '}' && --depth == 0) {
                                break;
                            }
                            e++;
                        }
                        v.append(t, Math.min(a + 1, t.length()), Math.min(e, t.length()));
                        a = e + 1;
                    } else if (c == '"') {
                        int depth = 0, e = a + 1;
                        while (e < t.length() && !(t.charAt(e) == '"' && depth == 0)) {
                            depth += t.charAt(e) == '{' ? 1 : t.charAt(e) == '}' ? -1 : 0;
                            e++;
                        }
                        v.append(t, a + 1, Math.min(e, t.length()));
                        a = e + 1;
                    } else {
                        int e = a;
                        while (e < t.length() && (Character.isLetterOrDigit(t.charAt(e)) || "-_.:".indexOf(t.charAt(e)) >= 0)) {
                            e++;
                        }
                        v.append(t, a, e);
                        a = e;
                    }
                    while (a < t.length() && Character.isWhitespace(t.charAt(a))) {
                        a++;
                    }
                    if (a < t.length() && t.charAt(a) == '#') {
                        a++;
                        while (a < t.length() && Character.isWhitespace(t.charAt(a))) {
                            a++;
                        }
                        continue;
                    }
                    break;
                }
                fields.put(f.group(1).toLowerCase(Locale.ROOT), v.toString().replaceAll("\\s+", " ").strip());
                if (a <= k) {
                    break;
                }
                k = a;
                if (k > t.length()) {
                    break;
                }
            }
            from = Math.min(t.length(), Math.max(from, k));
            out.add(new Entry(m.group(2), type, fields, file, m.start()));
        }
        return out;
    }

    // ------------------------------------------------------------------
    // Words
    // ------------------------------------------------------------------

    /** A title as it reads: without its commands. */
    static String clean(String tex) {
        String s = tex.replaceAll("(?<!\\\\)%[^\\n]*\\n?", "").replaceAll("\\\\(?:label|cite|footnote|thanks)\\{[^}]*\\}", "");
        s = s.replaceAll("\\\\texorpdfstring\\s*\\{([^{}]|\\{[^{}]*\\})*\\}\\s*\\{([^{}]*)\\}", "$2");
        final Matcher m = Pattern.compile("\\\\([A-Za-z]+)\\s*|\\\\(.)").matcher(s);
        final StringBuilder b = new StringBuilder();
        while (m.find()) {
            String r = " ";
            if (m.group(1) != null) {
                final TexWords.Symbol y = TexWords.symbols().get(m.group(1));
                r = y != null ? y.text() : TexWords.FUNCTIONS.contains(m.group(1)) ? m.group(1) : m.group(1).equals("LaTeX") ? "LaTeX"
                    : m.group(1).equals("sqrt") ? "√" : m.group(1).equals("GeV") || m.group(1).equals("TeV") ? m.group(1) : "";
            } else if ("%&$#_{}".contains(m.group(2))) {
                r = m.group(2);
            }
            m.appendReplacement(b, Matcher.quoteReplacement(r));
        }
        m.appendTail(b);
        return b.toString().replaceAll("[{}$]", "").replace('~', ' ').replaceAll("\\s+", " ").strip();
    }

    static String shorten(String s, int n) {
        return s.length() <= n ? s : s.substring(0, Math.max(0, n - 1)).stripTrailing() + "…";
    }

    /** How near two words are: the letters to change, add, take out or swap. */
    static final class Near {
        private Near() {
        }

        static int distance(String a, String b) {
            final int n = a.length(), m = b.length();
            if (Math.abs(n - m) > 6) {
                return 99;
            }
            final int[][] d = new int[n + 1][m + 1];
            for (int i = 0; i <= n; i++) {
                d[i][0] = i;
            }
            for (int j = 0; j <= m; j++) {
                d[0][j] = j;
            }
            for (int i = 1; i <= n; i++) {
                for (int j = 1; j <= m; j++) {
                    final int c = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                    d[i][j] = Math.min(Math.min(d[i - 1][j] + 1, d[i][j - 1] + 1), d[i - 1][j - 1] + c);
                    if (i > 1 && j > 1 && a.charAt(i - 1) == b.charAt(j - 2) && a.charAt(i - 2) == b.charAt(j - 1)) {
                        d[i][j] = Math.min(d[i][j], d[i - 2][j - 2] + 1);
                    }
                }
            }
            return d[n][m];
        }

        /** The nearest of some names, when one is near enough to be what was meant; else null. */
        static String of(String name, Iterable<String> names) {
            String best = null;
            int least = Math.max(1, Math.min(3, name.length() / 3)) + 1;
            for (String s : names) {
                if (s.equals(name)) {
                    continue;
                }
                int d = distance(name, s);
                // fig:mass for mass, or mass for fig:mass
                if (d > 1 && (s.endsWith(":" + name) || name.endsWith(":" + s))) {
                    d = 1;
                }
                if (d < least) {
                    least = d;
                    best = s;
                }
            }
            return best;
        }
    }
}
