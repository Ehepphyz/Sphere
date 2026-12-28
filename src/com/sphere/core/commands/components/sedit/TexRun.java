package com.sphere.core.commands.components.sedit;

import com.sphere.core.commands.components.editor.EditorState;
import com.sphere.core.ml.MlLink;
import com.sphere.utils.AppLogger;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Typesets documents with the LaTeX of this machine: one installed in Windows, one in a Linux of WSL, or the system's.
 * The text typed is typeset without being saved: LaTeX reads copies, works in a folder of its own and leaves nothing in
 * the document's. In WSL a run is started before it is asked for: it reads the preamble and the numbers of the last run,
 * then waits where the text begins. A pause in the typing lets it go on, and only the pages themselves take time. Passes
 * are added while the numbers move, and the bibliography is made when a citation changes.
 */
final class TexRun {

    /** A LaTeX found: where it runs (a WSL distribution, or null for this system), its folder, its programs. */
    record Engine(String name, String distro, String bin, Set<String> programs) {
        boolean has(String program) {
            return programs.contains(program);
        }
    }

    /**
     * What to typeset: the main file and the texts to read in place of the files', the other files it uses; where the
     * text begins in the main one (-1 when its preamble cannot be kept ready); live for a run while typing, that shows
     * its first pass at once; lines gives, for a text made from another (Markdown), the line each of its lines comes from.
     */
    record Request(Path main, Map<Path, String> texts, Collection<Path> files, int documentAt, String program, boolean live,
                   boolean shell, int[] lines, Path origin, TexModel model, TexModel.Node only) {
    }

    /** What came out: the PDF (null when there is none), what LaTeX said, the numbers and pages it gave the labels. */
    record Result(Request request, Path pdf, Path synctex, int pages, List<TexLog.Message> messages, String log,
                  Map<String, String[]> numbers, long millis, int passes, boolean last, String trouble) {
        boolean ok() {
            return pdf != null && messages.stream().noneMatch(m -> m.level() == TexCheck.Level.ERROR);
        }
    }

    static final String[] PROGRAMS = {"pdflatex", "lualatex", "xelatex"};

    /** What it takes to typeset a document as it stands in its tabs. */
    static Request request(TexModel m, String program, boolean live, boolean shell, TexModel.Node only) {
        final Map<Path, String> texts = new LinkedHashMap<>();
        for (TexModel.Source s : m.sources.values()) {
            texts.put(s.file, s.text);
        }
        final Set<Path> files = new LinkedHashSet<>();
        for (TexModel.Ref g : m.graphics) {
            final Path p = m.picture(g.name());
            if (p != null) {
                files.add(p);
            }
        }
        // classes, styles of the references and packages kept beside the document
        final File[] beside = m.folder().toFile().listFiles((d, n) -> n.matches("(?i).*\\.(?:cls|sty|bst|bbx|cbx|lbx|def|fd|bib|clo)"));
        if (beside != null) {
            for (File f : beside) {
                if (!texts.containsKey(f.toPath())) {
                    files.add(f.toPath());
                }
            }
        }
        return new Request(m.main, texts, files, m.docClass.isEmpty() ? -1 : m.documentAt, program, live, shell, null, null, m, only);
    }

    private static final boolean WINDOWS = File.separatorChar == '\\';

    // ------------------------------------------------------------------
    // The engine
    // ------------------------------------------------------------------

    private static CompletableFuture<Engine> engine;

    /** The LaTeX of this machine, looked for once; null in the end when there is none. */
    static synchronized CompletableFuture<Engine> engine() {
        if (engine == null) {
            engine = CompletableFuture.supplyAsync(TexRun::find);
        }
        return engine;
    }

    /** Looks for LaTeX again, as after an installation. */
    static synchronized void lookAgain() {
        engine = null;
        EditorState.setText("sedit.engine", "");
    }

    private static Engine find() {
        final Engine own = here();
        if (own != null) {
            return own;
        }
        // the one of last time is taken at its word: waking a sleeping Linux to ask takes half a minute
        final String[] k = EditorState.text("sedit.engine", "").split("\\|", -1);
        if (WINDOWS && k.length == 4 && !k[1].isEmpty()) {
            return new Engine(k[0], k[1], k[2], new LinkedHashSet<>(List.of(k[3].split(","))));
        }
        if (WINDOWS) {
            for (String d : MlLink.wslDistros()) {
                if (d.toLowerCase(Locale.ROOT).contains("docker")) {
                    continue;
                }
                final Engine e = inWsl(d);
                if (e != null) {
                    EditorState.setText("sedit.engine", e.name + "|" + d + "|" + e.bin + "|" + String.join(",", e.programs));
                    return e;
                }
            }
        }
        return null;
    }

    private static Engine here() {
        final String exe = WINDOWS ? ".exe" : "";
        final List<Path> dirs = new ArrayList<>();
        for (String p : System.getenv().getOrDefault("PATH", "").split(File.pathSeparator)) {
            try {
                dirs.add(Path.of(p.replace("\"", "")));
            } catch (RuntimeException ignored) {
                // a PATH entry that is not a folder
            }
        }
        final List<String[]> usual = new ArrayList<>();
        if (WINDOWS) {
            usual.add(new String[] {"C:\\texlive", "bin\\windows"});
            usual.add(new String[] {"C:\\texlive", "bin\\win32"});
            usual.add(new String[] {"D:\\texlive", "bin\\windows"});
            for (String v : new String[] {"LOCALAPPDATA", "ProgramFiles", "APPDATA"}) {
                final String base = System.getenv(v);
                if (base != null) {
                    dirs.add(Path.of(base, "Programs", "MiKTeX", "miktex", "bin", "x64"));
                    dirs.add(Path.of(base, "MiKTeX", "miktex", "bin", "x64"));
                    dirs.add(Path.of(base, "TinyTeX", "bin", "windows"));
                }
            }
        } else {
            dirs.add(Path.of("/Library/TeX/texbin"));
            usual.add(new String[] {"/usr/local/texlive", "bin/x86_64-linux"});
            usual.add(new String[] {"/usr/local/texlive", "bin/universal-darwin"});
        }
        for (String[] u : usual) {
            final File[] years = new File(u[0]).listFiles(File::isDirectory);
            if (years != null) {
                Arrays.sort(years, (a, b) -> b.getName().compareTo(a.getName()));
                for (File y : years) {
                    dirs.add(y.toPath().resolve(u[1]));
                }
            }
        }
        for (Path d : dirs) {
            if (Files.isRegularFile(d.resolve("pdflatex" + exe)) || Files.isRegularFile(d.resolve("lualatex" + exe))) {
                final Set<String> has = new LinkedHashSet<>();
                for (String p : new String[] {"pdflatex", "lualatex", "xelatex", "bibtex", "biber"}) {
                    if (Files.isRegularFile(d.resolve(p + exe))) {
                        has.add(p);
                    }
                }
                final String n = d.toString();
                final Matcher y = Pattern.compile("(?i)texlive.(\\d{4})").matcher(n);
                return new Engine(n.toLowerCase(Locale.ROOT).contains("miktex") ? "MiKTeX" : y.find() ? "TeX Live " + y.group(1)
                    : "LaTeX", null, n, has);
            }
        }
        return null;
    }

    private static Engine inWsl(String distro) {
        try (Shell s = new Shell(distro)) {
            final String out = s.run("""
                B=""
                if ! command -v pdflatex >/dev/null && ! command -v lualatex >/dev/null; then
                  B=$(ls -d /usr/local/texlive/*/bin/*/ /opt/texlive/*/bin/*/ "$HOME"/texlive/*/bin/*/ "$HOME"/.TinyTeX/bin/*/ 2>/dev/null | tail -1)
                  [ -n "$B" ] && PATH="$B:$PATH"
                fi
                for p in pdflatex lualatex xelatex bibtex biber; do command -v $p >/dev/null && echo "has $p"; done
                echo "bin $B"
                (pdflatex --version || lualatex --version) 2>/dev/null | head -1
                """, 40).text;
            final Set<String> has = new LinkedHashSet<>();
            String bin = "", name = "LaTeX";
            for (String l : out.split("\n")) {
                if (l.startsWith("has ")) {
                    has.add(l.substring(4).strip());
                } else if (l.startsWith("bin ")) {
                    bin = l.substring(4).strip();
                }
                final Matcher m = Pattern.compile("TeX Live \\d{4}").matcher(l);
                if (m.find()) {
                    name = m.group();
                }
            }
            return has.contains("pdflatex") || has.contains("lualatex") ? new Engine(name + " in " + distro + " (WSL)", distro, bin, has)
                : null;
        } catch (IOException e) {
            AppLogger.info("[sedit] " + distro + ": " + e.getMessage());
            return null;
        }
    }

    /** A Linux shell kept open in WSL: starting one takes nearly a second, asking one that runs takes none. */
    private static final class Shell implements AutoCloseable {
        private final Process p;
        private final BufferedWriter in;
        private final BufferedReader out;
        private int count;

        record Reply(String text, int exit) {
        }

        Shell(String distro) throws IOException {
            final ProcessBuilder b = new ProcessBuilder(MlLink.wslExe(), "-d", distro, "--exec", "bash", "-l");
            b.environment().put("WSL_UTF8", "1");
            b.redirectErrorStream(true);
            p = b.start();
            in = new BufferedWriter(new OutputStreamWriter(p.getOutputStream(), StandardCharsets.UTF_8));
            out = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8));
        }

        boolean alive() {
            return p.isAlive();
        }

        /** Runs lines of shell and waits for them; a shell silent for longer than it should is ended. */
        synchronized Reply run(String script, int seconds) throws IOException {
            final String mark = "@@sedit" + ++count + "@@";
            in.write(script.strip());
            in.write("\n__said=$?; echo; echo \"" + mark + "$__said\"\n");
            in.flush();
            final CompletableFuture<Reply> r = new CompletableFuture<>();
            final Thread t = new Thread(() -> {
                final StringBuilder b = new StringBuilder();
                try {
                    String l;
                    while ((l = out.readLine()) != null) {
                        if (l.startsWith(mark)) {
                            r.complete(new Reply(b.toString(), number(l.substring(mark.length()))));
                            return;
                        }
                        b.append(l.replace("\0", "")).append('\n');
                    }
                    r.completeExceptionally(new IOException("The Linux shell ended" + (b.isEmpty() ? "." : ": " + b.toString()
                        .strip())));
                } catch (IOException e) {
                    r.completeExceptionally(e);
                }
            }, "sedit-shell");
            t.setDaemon(true);
            t.start();
            try {
                return r.get(seconds, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                close();
                throw new IOException("Interrupted");
            } catch (java.util.concurrent.TimeoutException e) {
                close();
                throw new IOException("No answer from Linux in " + seconds + " s");
            } catch (java.util.concurrent.ExecutionException e) {
                close();
                throw e.getCause() instanceof IOException io ? io : new IOException(e.getCause());
            }
        }

        private static int number(String s) {
            try {
                return Integer.parseInt(s.strip());
            } catch (NumberFormatException e) {
                return -1;
            }
        }

        @Override
        public void close() {
            p.destroy();
        }
    }

    // ------------------------------------------------------------------
    // The documents' runs
    // ------------------------------------------------------------------

    /** What is known of a document's last runs, and where it is typeset. */
    private static final class Work {
        final Path main, folder, place;
        final String job;
        /** In Linux: the folder of this document, and that of its sources. */
        String unix = "", src = "";
        final Map<String, Integer> written = new HashMap<>();
        final Set<String> mirrored = new HashSet<>();
        /** The preamble the format holds, the one no format can hold, the one of the last run. */
        String held = "", refused = "", last = "";
        /** The run that waits with its preamble read, and whether it took it from the format. */
        String ready = "";
        boolean readyFormat, dumping;
        String citations = "", sum = "";

        Work(Path main) {
            this.main = main;
            folder = main.getParent();
            place = workFolder(main);
            job = job(main);
        }
    }

    private final Consumer<Result> done;
    private final Consumer<String> progress;
    private final Object lock = new Object();
    private Request waiting;
    private boolean busy, stopped, closed, woken;
    private Thread worker;
    private Shell shell;
    private Process running;
    private final Map<Path, Work> works = new ConcurrentHashMap<>();
    /** The document the shell is set for, and where the documents are typeset in Linux. */
    private Work at;
    private String cache = "";

    /** done is told each result off the event thread; progress what is being done, "" at the end. */
    TexRun(Consumer<Result> done, Consumer<String> progress) {
        this.done = done;
        this.progress = progress;
    }

    /** The pages a document had when it was last typeset, in this session or before; null when there are none. */
    static Path before(Path main) {
        final Path p = workFolder(main).resolve("out").resolve(job(main) + ".pdf");
        return Files.isRegularFile(p) ? p : null;
    }

    /** Asks for a run. One runs at a time; of those that wait, only the last is kept. */
    void ask(Request r) {
        synchronized (lock) {
            if (closed) {
                return;
            }
            waiting = waiting != null && !waiting.live && r.live && waiting.main.equals(r.main) ? new Request(r.main, r.texts, r.files,
                r.documentAt, r.program, false, r.shell, r.lines, r.origin, r.model, null) : r;
            begin();
        }
    }

    /** Wakes a sleeping Linux before anything is asked of it: that alone takes ten seconds on a small machine. */
    void wake() {
        synchronized (lock) {
            if (!closed) {
                woken = true;
                begin();
            }
        }
    }

    private void begin() {
        if (worker == null) {
            worker = new Thread(this::work, "sedit-typeset");
            worker.setDaemon(true);
            worker.start();
        }
        lock.notifyAll();
    }

    boolean busy() {
        synchronized (lock) {
            return busy || waiting != null;
        }
    }

    /** Ends the run under way. */
    void stop() {
        final Process p;
        synchronized (lock) {
            waiting = null;
            stopped = true;
            p = running;
        }
        if (p != null) {
            p.destroyForcibly();
        }
        final Engine e = engine().getNow(null);
        final Work w = at;
        if (e != null && e.distro != null && w != null && busy()) {
            final Thread t = new Thread(() -> {
                try (Shell s = new Shell(e.distro)) {
                    s.run("pkill -KILL -f 'output-directory=" + w.unix + "/'", 20);
                } catch (IOException ex) {
                    AppLogger.info("[sedit] stop: " + ex.getMessage());
                }
            }, "sedit-stop");
            t.setDaemon(true);
            t.start();
        }
    }

    void close() {
        synchronized (lock) {
            closed = true;
            waiting = null;
            lock.notifyAll();
        }
        stop();
    }

    private void work() {
        while (true) {
            final Request r;
            synchronized (lock) {
                final long until = System.currentTimeMillis() + 600_000;
                while (waiting == null && !closed && !woken) {
                    final long left = until - System.currentTimeMillis();
                    if (left <= 0) {
                        break;
                    }
                    try {
                        lock.wait(left);
                    } catch (InterruptedException e) {
                        closed = true;
                    }
                }
                if (waiting == null && (closed || !woken)) {
                    // ten minutes without a word: the shell is let go, and with it the memory Linux holds
                    if (shell != null) {
                        shell.close();
                        shell = null;
                        at = null;
                    }
                    worker = null;
                    return;
                }
                woken = false;
                r = waiting;
                waiting = null;
                busy = r != null;
                stopped = false;
            }
            if (r == null) {
                try {
                    final Engine e = engine().join();
                    if (e != null && e.distro != null) {
                        open(e);
                    }
                } catch (IOException | RuntimeException e) {
                    AppLogger.info("[sedit] waking: " + e.getMessage());
                }
                continue;
            }
            try {
                typeset(r);
            } catch (IOException | RuntimeException e) {
                AppLogger.info("[sedit] typeset: " + e);
                tell(new Result(r, null, null, 0, List.of(), "", Map.of(), 0, 0, true, stopped ? "Stopped." : e.getMessage()));
            } finally {
                synchronized (lock) {
                    busy = false;
                }
                progress.accept("");
            }
        }
    }

    private void tell(Result r) {
        synchronized (lock) {
            if (closed) {
                return;
            }
        }
        done.accept(r);
    }

    private boolean halted() {
        synchronized (lock) {
            return stopped || closed;
        }
    }

    private boolean newer() {
        synchronized (lock) {
            return waiting != null;
        }
    }

    // ------------------------------------------------------------------
    // A run
    // ------------------------------------------------------------------

    private static String digest(String s) {
        try {
            final byte[] d = MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
            final StringBuilder b = new StringBuilder();
            for (int i = 0; i < 8; i++) {
                b.append(String.format("%02x", d[i]));
            }
            return b.toString();
        } catch (NoSuchAlgorithmException e) {
            return Integer.toHexString(s.hashCode());
        }
    }

    /** The folder where a document is typeset. */
    static Path workFolder(Path main) {
        return Path.of(System.getProperty("java.io.tmpdir"), "sphere-sedit", digest(main.toAbsolutePath().toString()));
    }

    private static String job(Path main) {
        String n = String.valueOf(main.getFileName());
        n = n.replaceFirst("\\.(?:tex|ltx|md|markdown|txt)$", "");
        return n.matches("[A-Za-z0-9_.+-]+") ? n : "document";
    }

    private static String quote(String s) {
        return "'" + s.replace("'", "'\\''") + "'";
    }

    private static final String BEGIN = "\\begin{document}";
    /** The name the preamble is read under when it is read apart from the text. */
    private static final String PREAMBLE = "sphere-pre.tex";

    private void typeset(Request r) throws IOException {
        final long t0 = System.nanoTime();
        final Engine e = engine().join();
        if (e == null) {
            tell(new Result(r, null, null, 0, List.of(), "", Map.of(), 0, 0, true, "No LaTeX was found on this machine."));
            return;
        }
        String program = r.program;
        if (!e.has(program)) {
            for (String p : PROGRAMS) {
                if (e.has(p)) {
                    program = p;
                    break;
                }
            }
        }
        final Work w = works.computeIfAbsent(r.main.toAbsolutePath().normalize(), Work::new);
        Files.createDirectories(w.place.resolve("out"));
        Files.createDirectories(w.place.resolve("over"));
        final Site site = e.distro == null ? new Here(e, w) : new Linux(e, w);
        site.enter();
        // what TeX is to read: one section alone when that is asked; the preamble apart, so that it can be read ahead
        final Map<Path, String> texts = new LinkedHashMap<>(r.texts);
        final boolean alone = r.only != null && r.model != null && alone(r, texts);
        final String main = texts.get(r.main);
        final boolean apart = site.apart() && main != null && r.documentAt > 0 && main.startsWith(BEGIN, r.documentAt);
        String key = "";
        if (apart) {
            final StringBuilder k = new StringBuilder(main.substring(0, r.documentAt)).append(e.name).append(program).append(r.shell);
            for (Map.Entry<Path, String> t : texts.entrySet()) {
                if (!t.getKey().equals(r.main) && preamble(r, t.getKey())) {
                    k.append(t.getValue());
                }
            }
            for (Path f : r.files) {
                final String n = f.toString().toLowerCase(Locale.ROOT);
                if (n.endsWith(".sty") || n.endsWith(".cls")) {
                    k.append(f).append(modified(f));
                }
            }
            key = digest(k.toString());
            texts.put(r.main, shadow(main, r.documentAt));
        }
        site.write(texts, r, apart ? PREAMBLE : null, apart ? main.substring(0, r.documentAt) : null);
        site.mirror(r.files);

        int passes = 0;
        String before = w.sum.isEmpty() ? site.sum() : w.sum, log = "";
        Result last = null;
        boolean first = true;
        while (passes < 5) {
            progress.accept(passes == 0 ? "Typesetting" : "Typesetting, pass " + (passes + 1));
            boolean format = apart && key.equals(w.held);
            if (first && apart && !alone && key.equals(w.ready)) {
                format = w.readyFormat;
                if (!site.go() && !halted()) {
                    format = key.equals(w.held);
                    site.tex(program, format ? "format" : "pre", "", r.shell);
                }
            } else {
                site.tex(program, !apart ? "whole" : format ? "format" : "pre", alone ? "\\nofiles" : "", r.shell);
            }
            passes++;
            if (halted()) {
                throw new IOException("Stopped.");
            }
            site.fetch();
            log = read(w.place.resolve("out").resolve(w.job + ".log"));
            if (format && first && bad(log)) {
                // something of the preamble does not live in a format: it is read itself from now on
                site.refuse(key);
                continue;
            }
            final String after = alone ? before : site.sum();
            w.sum = after;
            boolean again = !after.equals(before);
            if (first && !alone) {
                final String bib = bibliography(site, w, e, r);
                if (bib != null) {
                    again = true;
                    if (!bib.isEmpty()) {
                        log += "\n" + bib;
                    }
                }
            }
            first = false;
            before = after;
            final boolean more = again && !alone && passes < 5;
            last = result(r, w, site, log, t0, passes, !more);
            if (!more) {
                break;
            }
            if (r.live) {
                tell(last);
                if (newer()) {
                    last = null;
                    break;
                }
            }
        }
        if (last != null) {
            tell(last.last ? last : new Result(r, last.pdf, last.synctex, last.pages, last.messages, last.log, last.numbers, last.millis,
                last.passes, true, null));
        }
        if (apart && !alone) {
            // the next run gets ready while the person writes: its preamble read, it waits where the text begins
            site.ready(program, key, r.shell);
            if (program.equals("pdflatex") && key.equals(w.last) && !key.equals(w.held) && !key.equals(w.refused)) {
                site.dump(key);
            }
            w.last = key;
        }
    }

    /** True when a run failed for want of something a format does not keep. */
    private static boolean bad(String log) {
        return log.isEmpty() || log.contains("Fatal format file error") || log.contains("can't find the format") || log.contains(
            "Missing \\begin{document}") || log.contains("Can be used only in preamble");
    }

    private static long modified(Path f) {
        try {
            return Files.getLastModifiedTime(f).toMillis();
        } catch (IOException e) {
            return 0;
        }
    }

    private static String read(Path p) {
        try {
            return new String(Files.readAllBytes(p), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "";
        }
    }

    /** True for a file read in the preamble: the format holds what it said. */
    private static boolean preamble(Request r, Path file) {
        if (r.model == null) {
            return false;
        }
        for (TexModel.Ref i : r.model.inputs) {
            if (i.file().equals(r.main) && i.start() < r.documentAt) {
                final Path p = TexModel.find(r.model.folder(), i.name(), ".tex", "");
                if (file.equals(p)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** The main file without its preamble and the start of its text, which are read before it; its lines are kept. */
    private static String shadow(String main, int documentAt) {
        final StringBuilder b = new StringBuilder(main.length() + 200);
        final int line = main.lastIndexOf('\n', documentAt - 1) + 1;
        int i = 0;
        while (i < line) {
            final int e = main.indexOf('\n', i);
            b.append('%').append(main, i, e + 1);
            i = e + 1;
        }
        b.append(" ".repeat(documentAt - line + BEGIN.length())).append(main, documentAt + BEGIN.length(), main.length());
        return b.toString();
    }

    /**
     * Leaves one section of the document: the others are put behind %, its counters start where the whole document has
     * them, and the numbers of all the references stay those of the last whole run (\nofiles keeps them).
     */
    private static boolean alone(Request r, Map<Path, String> texts) {
        final TexModel m = r.model;
        final TexModel.Node n = r.only;
        if (m.documentAt < 0 || n.sort != TexModel.Sort.SECTION) {
            return false;
        }
        // the files to go through to reach it
        final Map<Path, int[]> keep = new HashMap<>();
        keep.put(n.file, new int[] {n.start, n.end});
        Path at = n.file;
        for (int guard = 0; !at.equals(m.main) && guard < 12; guard++) {
            TexModel.Ref by = null;
            for (TexModel.Ref i : m.inputs) {
                if (at.equals(TexModel.find(m.folder(), i.name(), ".tex", ""))) {
                    by = i;
                    break;
                }
            }
            if (by == null) {
                return false;
            }
            keep.put(by.file(), new int[] {by.start(), by.to() + 1});
            at = by.file();
        }
        if (!keep.containsKey(m.main)) {
            return false;
        }
        for (Map.Entry<Path, int[]> k : keep.entrySet()) {
            final TexModel.Source s = m.source(k.getKey());
            final boolean main = k.getKey().equals(m.main);
            final int from = s.lineStart(s.line(k.getValue()[0])), to = Math.max(from, k.getValue()[1]);
            final int bodyLine = main ? s.lineEnd(s.line(m.bodyAt)) : -1, endLine = main && m.bodyEnd > 0 ? s.lineStart(s.line(
                m.bodyEnd)) : s.text.length();
            final StringBuilder b = new StringBuilder(s.text.length() + 400);
            for (int l = 0; l < s.lineCount(); l++) {
                final int a = s.lineStart(l), e = s.lineEnd(l);
                final boolean kept = main && a <= bodyLine || a >= endLine || a >= from && a < to;
                if (a == from && k.getKey().equals(n.file)) {
                    b.append(counters(m, n));
                }
                b.append(kept ? "" : "%").append(s.text, a, e);
                if (l + 1 < s.lineCount()) {
                    b.append('\n');
                }
            }
            final String t = b.toString();
            if (main) {
                if (!t.startsWith(BEGIN, m.documentAt)) {
                    return false;
                }
            }
            texts.put(k.getKey(), t);
        }
        return true;
    }

    /** Sets the counters as they stand before a section. */
    private static String counters(TexModel m, TexModel.Node n) {
        final StringBuilder b = new StringBuilder();
        final String[] names = {"chapter", "section", "subsection", "subsubsection"};
        final String[] parts = n.number.isEmpty() ? new String[0] : n.number.split("[. ]");
        final int top = n.level - parts.length + 1;
        for (int k = 0; k < parts.length; k++) {
            final int level = top + k;
            if (level >= 0 && level < names.length && parts[k].matches("\\d+")) {
                b.append("\\setcounter{").append(names[level]).append("}{").append(Integer.parseInt(parts[k]) - (k == parts.length - 1
                    ? 1 : 0)).append('}');
            }
        }
        for (TexModel.Sort s : new TexModel.Sort[] {TexModel.Sort.EQUATION, TexModel.Sort.FIGURE, TexModel.Sort.TABLE}) {
            final String first = first(n, s);
            final Matcher d = Pattern.compile("(\\d+)(?:–.*)?$").matcher(first);
            if (d.find()) {
                b.append("\\setcounter{").append(s.name().toLowerCase(Locale.ROOT)).append("}{").append(Integer.parseInt(d.group(1))
                    - 1).append('}');
            }
        }
        return b.toString();
    }

    private static String first(TexModel.Node n, TexModel.Sort s) {
        for (TexModel.Node k : n.kids) {
            if (k.sort == s && !k.number.isEmpty()) {
                return k.number;
            }
            final String in = first(k, s);
            if (!in.isEmpty()) {
                return in;
            }
        }
        return "";
    }

    private static final Pattern CITED = Pattern.compile("(?m)^\\\\(?:citation|bibdata|bibstyle|abx@aux@cite).*$");

    /** Makes the references when the citations or their files changed. Null when there was nothing to do; else what was said. */
    private String bibliography(Site site, Work w, Engine e, Request r) throws IOException {
        final String aux = read(w.place.resolve("out").resolve(w.job + ".aux"));
        final boolean biber = aux.contains("\\abx@aux@") || aux.contains("\\bibstyle{biblatex}");
        if (!aux.contains("\\bibdata{") && !biber) {
            return null;
        }
        final StringBuilder k = new StringBuilder();
        final Matcher c = CITED.matcher(aux);
        while (c.find()) {
            k.append(c.group()).append('\n');
        }
        for (Path f : r.files) {
            if (f.toString().endsWith(".bib")) {
                k.append(f).append(modified(f));
            }
        }
        for (Map.Entry<Path, String> t : r.texts.entrySet()) {
            if (t.getKey().toString().endsWith(".bib")) {
                k.append(t.getValue());
            }
        }
        final String now = digest(k.toString());
        if (now.equals(w.citations)) {
            return null;
        }
        w.citations = now;
        final String with = biber ? "biber" : "bibtex";
        if (!e.has(with)) {
            return "SEDIT: " + with + " is not installed" + (biber ? ": load biblatex with the option backend=bibtex, or install biber."
                : ".");
        }
        progress.accept("Making the references");
        final String said = site.references(with, now);
        final StringBuilder b = new StringBuilder();
        for (String l : said.split("\n")) {
            if (l.startsWith("Warning--") || l.contains("error message") || l.startsWith("I couldn't") || l.startsWith("ERROR")
                || l.startsWith("I found no") || l.startsWith("Repeated entry") || l.startsWith("I was expecting")) {
                b.append("BIB: ").append(l).append('\n');
            }
        }
        return b.toString();
    }

    private static final Pattern WRITTEN = Pattern.compile("Output written on .*?\\((\\d+) pages?");
    private static final Pattern LABEL = Pattern.compile("\\\\newlabel\\{([^}]*)\\}\\{\\{((?:[^{}]|\\{[^{}]*\\})*)\\}\\{([^{}]*)\\}");

    private Result result(Request r, Work w, Site site, String log, long t0, int passes, boolean last) {
        final Matcher o = WRITTEN.matcher(log);
        final boolean made = o.find();
        final Path out = w.place.resolve("out"), pdf = out.resolve(w.job + ".pdf"), sync = out.resolve(w.job + ".synctex.gz");
        final Map<String, String[]> numbers = new HashMap<>();
        final Matcher l = LABEL.matcher(read(out.resolve(w.job + ".aux")));
        while (l.find()) {
            numbers.put(l.group(1), new String[] {l.group(2).replaceAll("[{}]", ""), l.group(3)});
        }
        return new Result(r, made && Files.isRegularFile(pdf) ? pdf : null, Files.isRegularFile(sync) ? sync : null, made
            ? Integer.parseInt(o.group(1)) : 0, TexLog.read(log, n -> place(r, site.windows(n)), r.model), log, numbers,
            (System.nanoTime() - t0) / 1_000_000, passes, last, null);
    }

    /** A file LaTeX names, as the document has it. */
    private static Path place(Request r, Path p) {
        return p != null && r.origin != null && p.equals(r.main.toAbsolutePath().normalize()) ? r.origin : p;
    }

    /** The file of the document a name of LaTeX's stands for; null before any run. */
    Path file(String name, Request r) {
        final Engine e = engine().getNow(null);
        final Work w = works.get(r.main.toAbsolutePath().normalize());
        return e == null || w == null ? null : place(r, (e.distro == null ? new Here(e, w) : new Linux(e, w)).windows(name));
    }

    // ------------------------------------------------------------------
    // Where LaTeX runs
    // ------------------------------------------------------------------

    /** The place a run happens in. */
    private interface Site {
        /** Comes to the document's place. */
        default void enter() throws IOException {
        }

        /** True where the preamble is read apart from the text, which lets a run be started ahead. */
        default boolean apart() {
            return false;
        }

        /** Puts the texts where LaTeX will read them, and one more file when asked. */
        void write(Map<Path, String> texts, Request r, String name, String text) throws IOException;

        /** Puts the document's other files there. */
        void mirror(Collection<Path> files) throws IOException;

        /** Runs LaTeX: how says if the main file is whole, or its preamble read apart ("pre") or from a format ("format"). */
        void tex(String program, String how, String first, boolean shell) throws IOException;

        /** Starts a run that stops where the text begins. */
        default void ready(String program, String key, boolean shell) throws IOException {
        }

        /** Lets it go on; false when it could not. */
        default boolean go() throws IOException {
            return false;
        }

        /** Keeps the preamble in a format, or says that none can hold it. */
        default void dump(String key) throws IOException {
        }

        default void refuse(String key) throws IOException {
        }

        String references(String with, String key) throws IOException;

        /** A digest of the numbers: they moved when it changes. */
        String sum() throws IOException;

        /** Brings the results into work/out. */
        void fetch() throws IOException;

        Path windows(String name);
    }

    private static Map<String, String> settings() {
        final Map<String, String> s = new LinkedHashMap<>();
        s.put("max_print_line", "10000");
        s.put("error_line", "254");
        s.put("half_error_line", "238");
        return s;
    }

    /** What every shell begins with: where documents are typeset, and how LaTeX is started there. */
    private static final String SHELL = """
        umask 077
        B="${XDG_CACHE_HOME:-$HOME/.cache}/sphere-sedit"
        mkdir -p "$B"
        ls -1dt "$B"/[0-9a-f]*/ 2>/dev/null | tail -n +13 | while IFS= read -r d; do rm -rf -- "$d"; done
        tex=
        sedit_end() { if [ -n "$tex" ]; then kill "$tex" 2>/dev/null; wait "$tex" 2>/dev/null; tex=; fi; }
        trap sedit_end EXIT
        # program, how the preamble is read, shell, job, folder, seconds, before and after the text begins
        sedit_tex() {
          local f=() b=""
          case "$2" in
            format) f=("-fmt=$D/out/pre"); b="$7\\\\begin{document}$8";;
            pre) b="\\\\input sphere-pre.tex $7\\\\begin{document}$8";;
          esac
          exec timeout -k 3 "$6" "$1" "${f[@]}" -synctex=1 -interaction=nonstopmode -file-line-error "$3" "-jobname=$4" "-output-directory=$D/$5" "$b\\\\input $4.tex "
        }
        # program, how the preamble is read, shell, job: a run that stops where the text begins
        sedit_ready() {
          sedit_end
          rm -rf "$D/next"; mkdir -p "$D/next"
          (cd "$D/out" && find . -type d -print0 | (cd "$D/next" && xargs -0r mkdir -p)
           cd "$D/out" && find . -type f ! -name 'pre.*' ! -name 'new.*' ! -name '*.pdf' ! -name '*.log' ! -name '*.gz' ! -name said.txt -print0 | xargs -0r cp -p --parents -t "$D/next")
          rm -f "$D/go"; mkfifo "$D/go" && exec 3<>"$D/go" || return 1
          (sedit_tex "$1" "$2" "$3" "$4" next 3600 "" '\\errorstopmode\\read-1 to\\sphgo\\nonstopmode') <&3 >"$D/next.txt" 2>&1 &
          tex=$!
        }
        # lets it go on with the text; 99 when none waits
        sedit_go() {
          local w c
          [ -n "$tex" ] && kill -0 "$tex" 2>/dev/null || return 99
          echo >&3
          sleep 240 & w=$!
          wait -n "$tex" "$w" 2>/dev/null
          if kill -0 "$w" 2>/dev/null; then kill "$w"; wait "$w" 2>/dev/null; wait "$tex"; c=$?; else kill "$tex"; c=124; fi
          tex=
          [ $c -lt 124 ] && cp -r "$D/next/." "$D/out/"
          return $c
        }
        # keeps the preamble in a format, made beside the work, and says which one it holds
        sedit_dump() {
          cp sphere-pre.tex "$D/out/new.tex"
          (nice -n 12 timeout -k 3 150 pdflatex -ini -interaction=nonstopmode -jobname=new "-output-directory=$D/out" '&pdflatex' '\\input new.tex \\dump' </dev/null >"$D/out/new.txt" 2>&1
           if [ -s "$D/out/new.fmt" ] && ! grep -aq '^!' "$D/out/new.log"; then
             rm -f "$D/out/pre.key"; mv -f "$D/out/new.fmt" "$D/out/pre.fmt" && echo "$1" >"$D/out/pre.key"
           else echo "$1" >"$D/out/pre.no"; fi) &
        }
        """;

    /** Opens the shell of Linux; nothing when it is open. */
    private void open(Engine e) throws IOException {
        if (shell != null && shell.alive()) {
            return;
        }
        shell = new Shell(e.distro);
        at = null;
        final StringBuilder b = new StringBuilder(SHELL);
        settings().forEach((k, v) -> b.append("export ").append(k).append('=').append(v).append('\n'));
        if (!e.bin.isEmpty()) {
            b.append("export PATH=").append(quote(e.bin)).append(":\"$PATH\"\n");
        }
        final Shell.Reply r = shell.run(b.append("echo \"cache $B\"; test -d \"$B\"").toString(), 90);
        final Matcher m = Pattern.compile("(?m)^cache (.+)$").matcher(r.text);
        if (r.exit != 0 || !m.find()) {
            throw new IOException("Linux: " + r.text.strip());
        }
        cache = m.group(1);
    }

    /** LaTeX in WSL: the files are copied beside it, where it reads them five times faster than through Windows. */
    private final class Linux implements Site {
        private final Engine e;
        private final Work w;

        Linux(Engine e, Work w) {
            this.e = e;
            this.w = w;
        }

        private Shell.Reply run(String script, int seconds) throws IOException {
            if (shell == null || !shell.alive()) {
                throw new IOException("The Linux shell ended.");
            }
            return shell.run(script, seconds);
        }

        private static final String KEYS = "for f in pre.key pre.no cite.key; do echo \"$f $(cat \"$D/out/$f\" 2>/dev/null)\"; done\n";

        private void keys(String said) {
            final Map<String, String> k = new HashMap<>();
            for (String l : said.split("\n")) {
                final int s = l.indexOf(' ');
                if (s > 0) {
                    k.put(l.substring(0, s), l.substring(s + 1).strip());
                }
            }
            w.held = k.getOrDefault("pre.key", "");
            w.refused = k.getOrDefault("pre.no", "");
            w.citations = k.getOrDefault("cite.key", "");
            w.dumping &= w.held.isEmpty() && w.refused.isEmpty();
        }

        @Override
        public void enter() throws IOException {
            final boolean fresh = shell == null || !shell.alive();
            if (fresh) {
                progress.accept("Waking Linux");
                open(e);
            }
            if (at == w) {
                if (w.dumping) {
                    keys(run(KEYS, 20).text);
                }
                return;
            }
            final boolean known = !w.unix.isEmpty() && !fresh;
            w.unix = cache + "/" + w.place.getFileName();
            // three folders down, so that the files a document takes from beside its folder have their place too
            w.src = w.unix + "/a/b/c/src";
            final StringBuilder b = new StringBuilder("sedit_end\nD=").append(quote(w.unix)).append('\n');
            final String from = MlLink.wslPath(w.folder);
            for (String v : new String[] {"TEXINPUTS", "BIBINPUTS", "BSTINPUTS"}) {
                b.append("export ").append(v).append('=').append(quote(".:" + w.src + "::" + from)).append('\n');
            }
            b.append("mkdir -p ").append(quote(w.src)).append(" \"$D/out\" && cd ").append(quote(w.src)).append(
                " && touch \"$D\" || echo trouble\n[ -e \"$D/out/here\" ] || { touch \"$D/out/here\"; echo new; }\n").append(KEYS);
            final Shell.Reply r = run(b.toString(), 60);
            if (r.text.contains("trouble")) {
                throw new IOException("Linux: " + r.text.strip());
            }
            keys(r.text);
            w.ready = "";
            if (!known || r.text.contains("new\n")) {
                // a folder emptied since is filled again
                w.written.clear();
                w.mirrored.clear();
                w.sum = "";
            }
            at = w;
        }

        @Override
        public boolean apart() {
            return true;
        }

        private String relative(Path p) {
            try {
                final String s = w.folder.relativize(p.toAbsolutePath().normalize()).toString().replace('\\', '/');
                return s.startsWith("../../../../") ? null : s;
            } catch (IllegalArgumentException x) {
                // on another drive
                return null;
            }
        }

        @Override
        public void write(Map<Path, String> texts, Request r, String name, String text) throws IOException {
            final List<String> fresh = new ArrayList<>();
            final Map<String, String> all = new LinkedHashMap<>();
            for (Map.Entry<Path, String> t : texts.entrySet()) {
                final String rel = t.getKey().equals(r.main) ? w.job + ".tex" : relative(t.getKey());
                if (rel != null && t.getValue() != null) {
                    all.put(rel, t.getValue());
                }
            }
            if (name != null) {
                all.put(name, text);
            }
            final Path put = w.place.resolve("over");
            final String over = MlLink.wslPath(put);
            for (Map.Entry<String, String> t : all.entrySet()) {
                final int h = t.getValue().hashCode() * 31 + t.getValue().length();
                if (!Integer.valueOf(h).equals(w.written.get(t.getKey()))) {
                    final Path to = put.resolve(t.getKey().replace("../", "up_/"));
                    Files.createDirectories(to.getParent());
                    Files.writeString(to, t.getValue(), StandardCharsets.UTF_8);
                    w.written.put(t.getKey(), h);
                    fresh.add(t.getKey());
                }
            }
            if (!fresh.isEmpty()) {
                final StringBuilder b = new StringBuilder();
                final Set<String> dirs = new LinkedHashSet<>();
                for (String f : fresh) {
                    final int s = f.lastIndexOf('/');
                    if (s > 0) {
                        dirs.add(w.src + "/" + f.substring(0, s));
                        if (!f.startsWith("../")) {
                            // \include writes an .aux of its own there, in the run that waits too
                            dirs.add(w.unix + "/out/" + f.substring(0, s));
                            dirs.add(w.unix + "/next/" + f.substring(0, s));
                        }
                    }
                }
                for (String d : dirs) {
                    b.append("mkdir -p ").append(quote(d)).append(" && ");
                }
                for (String f : fresh) {
                    b.append("cp ").append(quote(over + "/" + f.replace("../", "up_/"))).append(' ').append(quote(w.src + "/" + f))
                        .append(" && ");
                }
                b.append(':');
                final Shell.Reply x = run(b.toString(), 60);
                if (x.exit != 0) {
                    w.written.clear();
                    throw new IOException(x.text.strip());
                }
            }
        }

        @Override
        public void mirror(Collection<Path> files) throws IOException {
            final StringBuilder b = new StringBuilder();
            for (Path f : files) {
                final String rel = relative(f);
                if (rel != null && w.mirrored.add(rel + modified(f))) {
                    final int s = rel.lastIndexOf('/');
                    if (s > 0) {
                        b.append("mkdir -p ").append(quote(w.src + "/" + rel.substring(0, s))).append('\n');
                    }
                    // those that were there since the last time are left
                    b.append("cp -up ").append(quote(MlLink.wslPath(f.toAbsolutePath().normalize()))).append(' ').append(quote(w.src + "/"
                        + rel)).append('\n');
                }
            }
            if (!b.isEmpty()) {
                progress.accept("Copying the pictures");
                run(b.toString(), 180);
            }
        }

        private static String allow(boolean shell) {
            return shell ? " -shell-escape " : " -shell-restricted ";
        }

        @Override
        public void tex(String program, String how, String first, boolean shell) throws IOException {
            final Shell.Reply x = run("(sedit_tex " + program + " " + how + allow(shell) + w.job + " out 240 " + quote(first)
                + " '') </dev/null >\"$D/out/said.txt\" 2>&1", 260);
            if (x.exit == 127) {
                lookAgain();
                throw new IOException(program + " is no longer in " + e.distro + ": typeset again to look for another LaTeX.");
            }
        }

        @Override
        public void ready(String program, String key, boolean shell) throws IOException {
            w.readyFormat = key.equals(w.held);
            w.ready = run("sedit_ready " + program + (w.readyFormat ? " format" : " pre") + allow(shell) + w.job, 30).exit == 0 ? key : "";
        }

        @Override
        public boolean go() throws IOException {
            w.ready = "";
            final int x = run("sedit_go", 260).exit;
            return x >= 0 && x != 99 && x < 124;
        }

        @Override
        public void dump(String key) throws IOException {
            w.dumping = true;
            run("sedit_dump " + key, 20);
        }

        @Override
        public void refuse(String key) throws IOException {
            w.held = "";
            w.refused = key;
            run("rm -f \"$D/out/pre.key\"; echo " + key + " >\"$D/out/pre.no\"", 20);
        }

        @Override
        public String references(String with, String key) throws IOException {
            return run("(cd \"$D/out\" && echo " + key + " >cite.key && timeout 120 " + with + " " + w.job + ") </dev/null 2>&1", 130).text;
        }

        @Override
        public String sum() throws IOException {
            return run("find \"$D/out\" \\( -name '*.aux' -o -name '*.toc' -o -name '*.lof' -o -name '*.lot' -o -name '*.out' \\)"
                + " ! -name 'pre.*' ! -name 'new.*' -print0 | sort -z | xargs -0r cat 2>/dev/null | md5sum", 60).text.strip();
        }

        @Override
        public void fetch() throws IOException {
            final String to = MlLink.wslPath(w.place.resolve("out"));
            run("cp \"$D/out/\"" + w.job + ".{log,aux,synctex.gz,pdf,bbl} " + quote(to + "/") + " 2>/dev/null", 90);
        }

        @Override
        public Path windows(String name) {
            String n = name.strip().replace("\"", "");
            if (n.startsWith(w.src + "/")) {
                n = n.substring(w.src.length() + 1);
            } else if (n.startsWith(w.unix + "/")) {
                return null;
            }
            try {
                if (n.startsWith("./")) {
                    n = n.substring(2);
                }
                if (n.equals(w.job + ".tex") || n.equals(PREAMBLE)) {
                    return w.main;
                }
                final Matcher m = Pattern.compile("/mnt/([a-z])/(.*)").matcher(n);
                if (m.matches()) {
                    return Path.of(m.group(1).toUpperCase(Locale.ROOT) + ":/" + m.group(2)).normalize();
                }
                return n.startsWith("/") ? null : w.folder.resolve(n).normalize();
            } catch (RuntimeException x) {
                return null;
            }
        }
    }

    /** LaTeX of this system: it reads the files where they are, and first those laid in its output folder. */
    private final class Here implements Site {
        private final Engine e;
        private final Work w;
        private final Path folder, out;
        private final String job;

        Here(Engine e, Work w) {
            this.e = e;
            this.w = w;
            folder = w.folder;
            job = w.job;
            out = w.place.resolve("out");
        }

        private String run(Path in, int seconds, String... command) throws IOException {
            final List<String> c = new ArrayList<>(Arrays.asList(command));
            c.set(0, Path.of(e.bin, command[0] + (WINDOWS ? ".exe" : "")).toString());
            final ProcessBuilder b = new ProcessBuilder(c).directory(in.toFile()).redirectErrorStream(true);
            b.environment().putAll(settings());
            final String sep = File.pathSeparator;
            for (String v : new String[] {"BIBINPUTS", "BSTINPUTS"}) {
                b.environment().put(v, "." + sep + folder + sep + sep);
            }
            final Process p = b.start();
            p.getOutputStream().close();
            synchronized (lock) {
                running = p;
            }
            final StringBuilder said = new StringBuilder();
            final Thread t = new Thread(() -> {
                try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                    String l;
                    while ((l = r.readLine()) != null) {
                        if (said.length() < 400_000) {
                            said.append(l).append('\n');
                        }
                    }
                } catch (IOException ignored) {
                    // ended with its process
                }
            }, "sedit-output");
            t.setDaemon(true);
            t.start();
            try {
                if (!p.waitFor(seconds, TimeUnit.SECONDS)) {
                    p.destroyForcibly();
                    throw new IOException(command[0] + " did not end in " + seconds + " s");
                }
                t.join(2000);
            } catch (InterruptedException x) {
                p.destroyForcibly();
                Thread.currentThread().interrupt();
                throw new IOException("Interrupted");
            } finally {
                synchronized (lock) {
                    running = null;
                }
            }
            return said.toString();
        }

        private static String slashes(Path p) {
            return p.toString().replace('\\', '/');
        }

        @Override
        public void write(Map<Path, String> texts, Request r, String name, String text) throws IOException {
            final Path main = r.main.toAbsolutePath().normalize();
            for (Map.Entry<Path, String> t : texts.entrySet()) {
                final Path p = t.getKey().toAbsolutePath().normalize();
                final String rel = p.equals(main) ? job + ".tex" : p.startsWith(folder) ? folder.relativize(p).toString() : null;
                if (rel == null || t.getValue() == null) {
                    continue;
                }
                final Path to = out.resolve(rel);
                Files.createDirectories(to.getParent());
                final int h = t.getValue().hashCode() * 31 + t.getValue().length();
                if (!Integer.valueOf(h).equals(w.written.put(rel, h))) {
                    Files.writeString(to, t.getValue(), StandardCharsets.UTF_8);
                }
            }
        }

        @Override
        public void mirror(Collection<Path> files) {
            // they are read where they are
        }

        @Override
        public void tex(String program, String how, String first, boolean shell) throws IOException {
            final List<String> c = new ArrayList<>(List.of(program, "-synctex=1", "-interaction=nonstopmode", "-file-line-error"));
            if (shell) {
                c.add("-shell-escape");
            }
            c.addAll(List.of("-jobname=" + job, "-output-directory=" + slashes(out), first.isEmpty() ? slashes(out.resolve(job + ".tex"))
                : first + "\\input " + slashes(out.resolve(job + ".tex"))));
            run(folder, 240, c.toArray(new String[0]));
        }

        @Override
        public String references(String with, String key) throws IOException {
            return run(out, 120, with, job);
        }

        @Override
        public String sum() throws IOException {
            final StringBuilder b = new StringBuilder();
            try (var s = Files.walk(out, 4)) {
                for (Path p : s.filter(Files::isRegularFile).sorted().toList()) {
                    final String n = p.getFileName().toString();
                    if (!n.startsWith("pre.") && n.matches(".*\\.(?:aux|toc|lof|lot|out)")) {
                        b.append(read(p));
                    }
                }
            }
            return digest(b.toString());
        }

        @Override
        public void fetch() {
            // they are there
        }

        @Override
        public Path windows(String name) {
            try {
                final Path p = folder.resolve(name.strip().replace("\"", "")).normalize();
                if (p.startsWith(out)) {
                    final Path rel = out.relativize(p);
                    return rel.toString().equals(job + ".tex") ? w.main : folder.resolve(rel);
                }
                return p;
            } catch (RuntimeException x) {
                return null;
            }
        }
    }

    /** Puts a copy of a PDF beside its source; null when it went well, else why not. */
    static String keep(Path pdf, Path beside) {
        try {
            Files.copy(pdf, beside, StandardCopyOption.REPLACE_EXISTING);
            return null;
        } catch (IOException e) {
            return beside.getFileName() + " could not be replaced: is it open in another program?";
        }
    }
}
