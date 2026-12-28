package com.sphere.core.cpp;

import com.sphere.core.geantbackend.G4Json;
import com.sphere.utils.AppLogger;
import com.sphere.utils.JsonObject;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.FileSystemNotFoundException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * The conversation with a running clangd, as the Language Server Protocol has it: a question and its answer, the texts
 * clangd is given to read, and what it says unasked (the errors it finds in a file, how far its index has come).
 *
 * Asking and waiting take the time clangd takes, so neither belongs on the event thread.
 */
public final class ClangdSession {

    /** clangd refused, stopped, or stayed silent; the message is written for the user. */
    public static final class Refused extends IOException {
        private static final long serialVersionUID = 1L;

        Refused(String message) {
            super(message);
        }
    }

    /** Takes one message to clangd, after all those sent before it. */
    @FunctionalInterface
    interface Wire {
        void send(String json) throws IOException;
    }

    /** An error clangd found in a file; the line counts from 1. */
    public record Problem(int line, String message) {
    }

    /** A text clangd was given: what it holds, whether it still is open there, and the last version read. */
    private static final class Given {
        private Path file;
        private String text;
        private boolean open;
        private int version;
        private int read;
        private List<Problem> problems = List.of();
    }

    /** How long clangd may stay silent on a question, or on a file it reads (one that includes Geant4 takes a while). */
    private static final int PATIENCE_S = 90;
    /** How long a rename waits for the index of the project. */
    private static final int INDEX_S = 120;
    /** How soon the index starts once clangd has seen a file of a project that has one. */
    private static final int INDEX_START_S = 10;
    /** The time between two lines that say what is being waited for. */
    private static final int NEWS_S = 5;

    private static final int ERROR = 1;
    private static final int NO_SUCH_METHOD = -32601;

    private final Wire wire;
    private final Executor replies;
    private final boolean wsl;
    private final Path declared;
    private final long started = System.currentTimeMillis();

    // All that follows is read and changed holding this session's lock, which is told of every news.
    private final Set<Integer> awaited = new HashSet<>();
    private final Map<Integer, Map<String, Object>> answers = new HashMap<>();
    private final Map<Path, Given> given = new HashMap<>();
    private final Map<Path, Integer> expected = new HashMap<>();
    private final Set<Path> projects = new HashSet<>();
    private int lastId;
    private boolean introduced;
    private boolean ended;
    private int indexRounds;
    private boolean indexing;
    private String indexProgress = "";

    /**
     * @param replies  where the answers to clangd's own questions are sent from, never the thread that reads it
     * @param wsl      clangd runs inside WSL, where drive D: is /mnt/d
     * @param declared the folder of compile_commands.json clangd was started with, or null when it looks for one itself
     */
    ClangdSession(Wire wire, Executor replies, boolean wsl, Path declared) {
        this.wire = wire;
        this.replies = replies;
        this.wsl = wsl;
        this.declared = declared;
    }

    /** The folder of compile_commands.json clangd was started with, or null. */
    Path declaredDatabase() {
        return declared;
    }

    /** When this clangd started, in the milliseconds of the clock files are dated by. */
    long startedAt() {
        return started;
    }

    // ---- Questions and answers ---------------------------------------------

    /** Introduces Sphere to clangd with the folder of a project; it must come before any question about that project. */
    void introduce(Path folder) throws IOException {
        synchronized (this) {
            projects.add(ClangdProject.key(folder));
            if (introduced) {
                return;
            }
        }
        final JsonObject hello = new JsonObject();
        hello.put("processId", null);
        hello.put("rootUri", uri(folder));
        hello.put("capabilities", Map.of(
            "general", Map.of("positionEncodings", List.of("utf-16")),
            "window", Map.of("workDoneProgress", true),
            "textDocument", Map.of("rename", Map.of("prepareSupport", true),
                                   "publishDiagnostics", Map.of("versionSupport", true))));
        ask("initialize", hello);
        tell("initialized", Map.of());
        synchronized (this) {
            introduced = true;
        }
    }

    /** Asks clangd and waits for the result it gives; an error it answers is thrown with its own words. */
    Object ask(String method, Map<String, ?> params) throws IOException {
        final int id;
        synchronized (this) {
            id = ++lastId;
            awaited.add(id);
        }
        try {
            send(Map.of("jsonrpc", "2.0", "id", id, "method", method, "params", params));
            synchronized (this) {
                final long end = in(PATIENCE_S);
                while (!answers.containsKey(id)) {
                    if (!pause(end)) {
                        throw new Refused("clangd has not answered in " + PATIENCE_S + " s.");
                    }
                }
                final Map<String, Object> answer = answers.remove(id);
                if (answer.get("error") instanceof Map<?, ?> error) {
                    final String why = G4Json.str(error, "message", "refused without a reason");
                    throw new Refused("clangd: " + why + (why.endsWith(".") ? "" : "."));
                }
                return answer.get("result");
            }
        } finally {
            synchronized (this) {
                awaited.remove(id);
            }
        }
    }

    private void tell(String method, Map<String, ?> params) throws IOException {
        send(Map.of("jsonrpc", "2.0", "method", method, "params", params));
    }

    private void send(Map<String, ?> message) throws Refused {
        try {
            wire.send(G4Json.write(message));
        } catch (IOException gone) {
            throw new Refused("clangd has stopped.");
        }
    }

    /** One message from clangd, on the thread that reads it. */
    void hear(String json) {
        final Map<String, Object> message;
        try {
            message = G4Json.object(json);
        } catch (RuntimeException unreadable) {
            AppLogger.warn("clangd sent a message that is not JSON: " + unreadable.getMessage());
            return;
        }
        final String method = G4Json.str(message, "method", null);
        final Object id = message.get("id");
        if (method == null) {
            synchronized (this) {
                // an answer nobody waits for any more is dropped
                if (id instanceof Number n && awaited.contains(n.intValue())) {
                    answers.put(n.intValue(), message);
                    notifyAll();
                }
            }
        } else if (id != null) {
            replies.execute(() -> answer(id, method));
        } else if (method.equals("textDocument/publishDiagnostics")) {
            fileRead(message.get("params"));
        } else if (method.equals("$/progress")) {
            indexMoved(message.get("params"));
        }
    }

    /** Answers a question of clangd's: it only asks leave to report the progress of its index. */
    private void answer(Object id, String method) {
        final JsonObject answer = new JsonObject();
        answer.put("jsonrpc", "2.0");
        answer.put("id", id);
        if (method.equals("window/workDoneProgress/create")) {
            answer.put("result", null);
        } else {
            answer.put("error", Map.of("code", NO_SUCH_METHOD, "message", "Sphere has no " + method));
        }
        try {
            send(answer);
        } catch (Refused gone) {
            // it no longer waits for the answer either
        }
    }

    /** clangd is gone: whoever waits for it is told. */
    synchronized void hangUp() {
        ended = true;
        notifyAll();
    }

    // ---- Texts given to clangd ---------------------------------------------

    /** Gives clangd the text of a file, in place of what the disk holds and of what it was given before. */
    void give(Path file, String text) throws IOException {
        final boolean first;
        final int version;
        synchronized (this) {
            final Given g = given.computeIfAbsent(ClangdProject.key(file), key -> new Given());
            if (g.open && text.equals(g.text)) {
                return;
            }
            first = !g.open;
            g.file = file;
            g.text = text;
            g.open = true;
            g.problems = List.of();
            version = ++g.version;
        }
        if (first) {
            tell("textDocument/didOpen", Map.of("textDocument",
                Map.of("uri", uri(file), "languageId", file.toString().endsWith(".c") ? "c" : "cpp",
                       "version", version, "text", text)));
        } else {
            tell("textDocument/didChange", Map.of("textDocument", Map.of("uri", uri(file), "version", version),
                                                  "contentChanges", List.of(Map.of("text", text))));
        }
    }

    /** Whether clangd holds a text of that file, given and not taken back. */
    synchronized boolean holds(Path key) {
        final Given g = given.get(key);
        return g != null && g.open;
    }

    /**
     * The files clangd was given once whose text is another by now. It keeps what it learned of a text taken back, and
     * a name it would look for where that name no longer is makes it refuse.
     */
    synchronized List<Path> outdated(Function<Path, String> now) {
        final List<Path> out = new ArrayList<>();
        given.forEach((key, g) -> {
            if (!g.text.equals(now.apply(key))) {
                out.add(g.file);
            }
        });
        return out;
    }

    /** Notes that a file no longer has the text clangd found in it, for {@link #outdated} to name it. */
    synchronized void noteChanged(Path file, String before) {
        final Given g = given.computeIfAbsent(ClangdProject.key(file), key -> new Given());
        if (g.file == null) {
            g.file = file;
            g.text = before;
        }
    }

    /** Takes back every text: clangd frees what it kept to answer about them. */
    void takeBack() throws IOException {
        final List<Path> open = new ArrayList<>();
        synchronized (this) {
            for (Given g : given.values()) {
                if (g.open) {
                    g.open = false;
                    open.add(g.file);
                }
            }
        }
        for (Path file : open) {
            tell("textDocument/didClose", Map.of("textDocument", Map.of("uri", uri(file))));
        }
    }

    /** Waits until clangd has read every text it was given; what it waits for is said when that takes long. */
    void awaitRead(Consumer<String> say) throws IOException {
        synchronized (this) {
            int left = unread();
            final int all = left;
            long end = in(PATIENCE_S);
            long news = in(NEWS_S);
            while (left > 0) {
                if (!pause(Math.min(end, news))) {
                    if (System.nanoTime() - end >= 0) {
                        throw new Refused("clangd has not finished reading: " + left + " of " + all + " files are left.");
                    }
                    say.accept("clangd is reading: " + (all - left) + " of " + all + " files read...");
                    news = in(NEWS_S);
                }
                final int now = unread();
                if (now < left) {
                    left = now;
                    end = in(PATIENCE_S);
                }
            }
        }
    }

    private int unread() {
        int n = 0;
        for (Given g : given.values()) {
            if (g.open && g.read < g.version) {
                n++;
            }
        }
        return n;
    }

    /** The errors clangd found in a text it was given. */
    synchronized List<Problem> problems(Path key) {
        final Given g = given.get(key);
        return g == null ? List.of() : g.problems;
    }

    private void fileRead(Object params) {
        final Path key;
        try {
            key = ClangdProject.key(path(G4Json.str(params, "uri", "")));
        } catch (Refused elsewhere) {
            return;                                             // no file Sphere gave
        }
        final List<Problem> problems = new ArrayList<>();
        for (Object d : G4Json.list(params, "diagnostics")) {
            if (G4Json.num(d, "severity", ERROR) == ERROR) {
                final Object start = G4Json.obj(d, "range").get("start");
                problems.add(new Problem((int) G4Json.num(start, "line", 0) + 1, G4Json.str(d, "message", "error")));
            }
        }
        synchronized (this) {
            final Given g = given.get(key);
            if (g != null) {
                g.read = (int) G4Json.num(params, "version", g.version);
                g.problems = problems;
                notifyAll();
            }
        }
    }

    /**
     * Whether a file is of another project this clangd was asked about before. Its index holds both then, and takes a
     * class of the same name in each for one class.
     */
    synchronized boolean ofAnotherProject(Path key, Path folder) {
        for (Path other : projects) {
            if (key.startsWith(other) && !folder.startsWith(other) && !other.startsWith(folder)) {
                return true;
            }
        }
        return false;
    }

    // ---- The index of a project --------------------------------------------

    /**
     * To be told before clangd is given a first file of the project of a compile_commands.json: that is when it sets
     * about indexing it.
     */
    synchronized void expectIndex(Path database) {
        expected.putIfAbsent(database, indexRounds);
    }

    /** Waits until clangd has indexed an expected project: false when it does not set about it. */
    boolean awaitIndex(Path database, Consumer<String> say) throws IOException {
        synchronized (this) {
            final long start = in(INDEX_START_S);
            while (indexRounds == expected.get(database)) {
                if (!pause(start)) {
                    return false;
                }
            }
            final long end = in(INDEX_S);
            long news = in(NEWS_S);
            while (indexing) {
                if (!pause(Math.min(end, news))) {
                    if (System.nanoTime() - end >= 0) {
                        throw new Refused("clangd is still indexing the project" + indexProgress
                                          + ". Nothing was renamed: try again when it is done.");
                    }
                    say.accept("clangd is indexing the project" + indexProgress + "...");
                    news = in(NEWS_S);
                }
            }
            return true;
        }
    }

    private void indexMoved(Object params) {
        if (!"backgroundIndexProgress".equals(G4Json.str(params, "token", null))) {
            return;
        }
        final Map<String, Object> value = G4Json.obj(params, "value");
        final String kind = G4Json.str(value, "kind", "");
        synchronized (this) {
            if (kind.equals("begin")) {
                indexRounds++;
            }
            indexing = !kind.equals("end");
            final String done = G4Json.str(value, "message", null);
            indexProgress = done == null ? "" : " (" + done + " files)";
            notifyAll();
        }
    }

    // ---- Waiting -----------------------------------------------------------

    private static long in(int seconds) {
        return System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
    }

    /** Waits for some news, holding the lock: false once the time is up. */
    private boolean pause(long end) throws Refused {
        if (ended) {
            throw new Refused("clangd has stopped.");
        }
        final long left = TimeUnit.NANOSECONDS.toMillis(end - System.nanoTime());
        if (left <= 0) {
            return false;
        }
        try {
            wait(left);
        } catch (InterruptedException stop) {
            Thread.currentThread().interrupt();
            throw new Refused("interrupted while waiting for clangd.");
        }
        return true;
    }

    // ---- Addresses ---------------------------------------------------------

    /** The address clangd knows a file by. */
    String uri(Path file) throws Refused {
        final Path whole = file.toAbsolutePath();
        if (!wsl) {
            return whole.toUri().toASCIIString();
        }
        final String name = whole.toString().replace('\\', '/');
        if (!name.matches("[A-Za-z]:/.*")) {
            throw new Refused("clangd runs in WSL, where " + file + " has no name.");
        }
        try {
            return new URI("file", "", "/mnt/" + Character.toLowerCase(name.charAt(0)) + name.substring(2), null).toASCIIString();
        } catch (URISyntaxException unnameable) {
            throw new Refused("clangd cannot be given the name of " + file + ": " + unnameable.getReason());
        }
    }

    /** The file an address of clangd's names. */
    Path path(String uri) throws Refused {
        try {
            final URI address = URI.create(uri);
            if (!wsl) {
                return Path.of(address);
            }
            final String name = String.valueOf(address.getPath());
            if (name.matches("/mnt/[a-z]/.*")) {
                return Path.of(Character.toUpperCase(name.charAt(5)) + ":" + name.substring(6));
            }
        } catch (IllegalArgumentException | FileSystemNotFoundException notAFile) {
            // said below
        }
        throw new Refused("clangd names a file that is out of reach: " + uri);
    }
}
