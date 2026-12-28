package com.sphere.core.cpp;

import com.sphere.core.commands.components.editor.EditorFileIO;
import com.sphere.core.geantbackend.G4Json;
import com.sphere.utils.JsonObject;

import java.io.File;
import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * Renames a C or C++ symbol wherever clangd finds it, in every file of its project: its declaration, its definition
 * and its uses, and nothing else that bears the same name.
 *
 * What to change comes from clangd alone. This class makes sure that clangd has read what it must have read, the
 * texts of the editor included, and that its answer fits those texts and the project. When the answer would leave the
 * code half renamed (a declaration in a library, an index not finished), it is refused with the reason, and nothing
 * is changed: only {@link #write} changes files.
 *
 * It waits for clangd, so it is not used on the event thread.
 */
public final class ClangdRename {

    /**
     * A file to change.
     *
     * @param open   whether the editor holds it: then it is changed there, else on the disk
     * @param text   its text, in which clangd found the name
     * @param ranges where the name stands, [start, end), in the order of the text
     */
    public record Change(Path file, boolean open, String text, List<int[]> ranges) {

        private String renamed(String to) {
            final StringBuilder out = new StringBuilder(text);
            for (int i = ranges.size() - 1; i >= 0; i--) {
                out.replace(ranges.get(i)[0], ranges.get(i)[1], to);
            }
            return out.toString();
        }
    }

    /**
     * What the rename comes to.
     *
     * @param changes the files to change, that of the caret first
     * @param left    where the old name still stands afterwards: a macro, a comment, another symbol
     * @param errors  what kept clangd from understanding a file that holds the name
     */
    public record Plan(String from, String to, List<Change> changes, List<String> left, List<String> errors) {

        public int places() {
            return changes.stream().mapToInt(change -> change.ranges().size()).sum();
        }
    }

    /** The most files given to clangd one by one, which is also the most that clangd renames in unless told otherwise. */
    private static final int MOST_FILES = 50;

    /** The USR of what a function declares inside its body: no other file can name it. */
    private static final Pattern INSIDE_FUNCTION = Pattern.compile("c:[^@]+@\\d+@(.*@)?FT?@.*", Pattern.DOTALL);

    private final ClangdSession session;
    private final Path file;
    private final int caret;
    private final Map<Path, String> editor;
    private final Consumer<String> say;
    private final ClangdProject project;
    private final Map<Path, EditorFileIO.Loaded> disk = new HashMap<>();
    private final Set<String> errors = new LinkedHashSet<>();
    private String name;

    /**
     * @param file   the file that holds the caret; it is open in the editor
     * @param editor the texts the editor holds, under the {@link #key} of their files
     * @param say    told what is being waited for, when it is long
     */
    public ClangdRename(ClangdSession session, Path file, int caret, Map<Path, String> editor, Consumer<String> say) {
        this.session = session;
        this.file = file;
        this.caret = caret;
        this.editor = Map.copyOf(editor);
        this.say = say;
        this.project = ClangdProject.of(file, session.declaredDatabase());
    }

    /** One name for a file however it is reached, to look for it among the texts of the editor. */
    public static Path key(File file) {
        return ClangdProject.key(file.toPath());
    }

    /** How a file is named to the user. */
    public String named(Path changed) {
        return project.named(changed);
    }

    // ---- What to change ----------------------------------------------------

    /** The name at the caret, when clangd can rename it. */
    public String name() throws IOException {
        session.introduce(project.folder());
        if (project.database() != null) {
            session.expectIndex(project.database());
        }
        give(file);
        session.awaitRead(say);
        try {
            final Object found = session.ask("textDocument/prepareRename", atCaret());
            final Map<String, Object> range = G4Json.obj(found, "range");
            final int[] at = range.isEmpty() ? offsets(found, text(file)) : offsets(range, text(file));
            if (at == null || at[0] == at[1]) {
                throw new ClangdSession.Refused("clangd finds no name to rename at the caret.");
            }
            name = text(file).substring(at[0], at[1]);
            return name;
        } catch (ClangdSession.Refused refused) {
            final String error = firstError(file);
            throw error == null ? refused : new ClangdSession.Refused(refused.getMessage() + " It did not understand all of the file: " + error);
        }
    }

    /** Where the new name goes, in the whole project. */
    public Plan plan(String to) throws IOException {
        final Object symbols = session.ask("textDocument/symbolInfo", atCaret());
        final List<Path> holding = new ArrayList<>();
        final Map<Path, Change> found;
        if (insideFunction(symbols)) {
            found = askWhere(to);
        } else {
            found = askProject(to, holding);
            for (Path declared : declarations(symbols)) {
                if (!found.containsKey(ClangdProject.key(declared))) {
                    throw new ClangdSession.Refused("“" + name + "” is declared in " + named(declared)
                        + ", where clangd does not rename it. Nothing was renamed." + (project.deep() ? "" : " Only the files of "
                        + project.folder() + " were looked at: a CMakeLists.txt or a compile_commands.json above it says how far the project goes."));
                }
            }
        }
        for (Change change : found.values()) {
            if (!project.contains(ClangdProject.key(change.file()))) {
                throw new ClangdSession.Refused("“" + name + "” also stands in " + change.file() + ", outside the project ("
                                                + project.folder() + "). Nothing was renamed.");
            }
        }
        if (found.isEmpty()) {
            throw new ClangdSession.Refused("clangd finds “" + name + "” nowhere.");
        }
        final List<Change> changes = new ArrayList<>(found.values());
        final Path first = ClangdProject.key(file);
        changes.sort((a, b) -> Boolean.compare(ClangdProject.key(b.file()).equals(first), ClangdProject.key(a.file()).equals(first)));
        holding.add(file);
        for (Path source : holding) {
            final String error = firstError(source);
            if (error != null) {
                errors.add(error);
            }
        }
        holding.remove(file);
        return new Plan(name, to, changes, left(holding, found), List.copyOf(errors));
    }

    /** Asks for the whole project, once clangd has read each file it needs to; those that hold the name are listed. */
    private Map<Path, Change> askProject(String to, List<Path> holding) throws IOException {
        final List<Path> changed = new ArrayList<>();
        final boolean allSeen = project.forEachSource((source, attributes) -> {
            final String now = text(source);
            if (now != null && !words(now).isEmpty()) {
                holding.add(source);
            }
            if (attributes.lastModifiedTime().toMillis() >= session.startedAt() || unsaved(source)) {
                changed.add(source);
            }
        });
        for (Path source : session.outdated(this::textOrNone)) {
            session.give(source, textOrNone(source));
        }
        final boolean index = project.database() != null && session.awaitIndex(project.database(), say);
        if (!index && (!allSeen || holding.size() > MOST_FILES)) {
            throw new ClangdSession.Refused((allSeen
                ? holding.size() + " files under " + project.folder() + " hold “" + name + "”, too many to give clangd one by one."
                : "There are too many files under " + project.folder() + " to look for “" + name + "” in all of them.")
                + " With a compile_commands.json clangd would have an index of the project. Nothing was renamed.");
        }
        if (!allSeen) {
            errors.add(project.folder() + " holds too many files to look for those the index misses");
        }
        // A file the index has read is not given: a header that is only whole inside another file is best left to it.
        for (Path source : index ? changed : holding) {
            give(source);
        }
        session.awaitRead(say);
        Map<Path, Change> found = askWhere(to);
        if (index) {
            List<Path> missed = new ArrayList<>();
            for (Path source : holding) {
                final Path key = ClangdProject.key(source);
                if (!found.containsKey(key) && !session.holds(key)) {
                    missed.add(source);
                }
            }
            missed = missed.isEmpty() ? missed : project.unlisted(missed);
            if (!missed.isEmpty() && missed.size() <= MOST_FILES) {
                for (Path source : missed) {
                    give(source);
                }
                session.awaitRead(say);
                found = askWhere(to);
            }
        }
        return found;
    }

    /** What clangd answers with the texts it has: the files to change, under their keys. */
    private Map<Path, Change> askWhere(String to) throws IOException {
        final JsonObject question = atCaret();
        question.put("newName", to);
        for (int round = 0;; round++) {
            final Object answer = answerTo(question);
            final Map<Path, Path> files = new LinkedHashMap<>();
            final Map<Path, TreeMap<Integer, int[]>> ranges = new HashMap<>();
            final Set<Path> misfits = new LinkedHashSet<>();
            for (Map.Entry<String, Object> edits : G4Json.obj(answer, "changes").entrySet()) {
                final Path changed = session.path(edits.getKey());
                final Path key = ClangdProject.key(changed);
                if (session.ofAnotherProject(key, ClangdProject.key(project.folder()))) {
                    continue;
                }
                final String now = text(changed);
                files.putIfAbsent(key, changed);
                for (Object edit : edits.getValue() instanceof List<?> list ? list : List.of()) {
                    final int[] at = now == null ? null : offsets(G4Json.obj(edit, "range"), now);
                    if (at == null || !now.substring(at[0], at[1]).equals(name) || !to.equals(G4Json.str(edit, "newText", null))) {
                        misfits.add(key);
                    } else {
                        ranges.computeIfAbsent(key, k -> new TreeMap<>()).put(at[0], at);
                    }
                }
            }
            if (misfits.isEmpty()) {
                final Map<Path, Change> out = new TreeMap<>();
                ranges.forEach((key, at) -> out.put(key, new Change(files.get(key), editor.containsKey(key),
                                                                    text(files.get(key)), List.copyOf(at.values()))));
                return out;
            }
            // clangd counted in another text than ours: in bytes that are not UTF-8, or in the file as it was
            for (Path key : misfits) {
                if (round > 0 || session.holds(key) || text(files.get(key)) == null) {
                    throw new ClangdSession.Refused("clangd does not find “" + name + "” where it stands in "
                                                    + named(files.get(key)) + ". Nothing was renamed.");
                }
                give(files.get(key));
            }
            session.awaitRead(say);
        }
    }

    private Object answerTo(JsonObject question) throws IOException {
        try {
            return session.ask("textDocument/rename", question);
        } catch (ClangdSession.Refused refused) {
            throw !refused.getMessage().contains("stale") ? refused : new ClangdSession.Refused(refused.getMessage()
                + " Files have changed since clangd read the project: restart it, and it reads them again.");
        }
    }

    private static boolean insideFunction(Object symbols) {
        if (!(symbols instanceof List<?> list) || list.isEmpty()) {
            return false;
        }
        for (Object symbol : list) {
            if (!INSIDE_FUNCTION.matcher(G4Json.str(symbol, "usr", "")).matches()) {
                return false;
            }
        }
        return true;
    }

    /** The files that declare or define the symbol, as far as clangd sees from the caret. */
    private List<Path> declarations(Object symbols) throws IOException {
        final List<Path> out = new ArrayList<>();
        for (Object symbol : symbols instanceof List<?> list ? list : List.of()) {
            for (String where : List.of("declarationRange", "definitionRange")) {
                final String uri = G4Json.str(G4Json.obj(symbol, where), "uri", null);
                if (uri != null) {
                    out.add(session.path(uri));
                }
            }
        }
        return out;
    }

    /** Where the name is left, file by file: "shape.h: 4, 8". */
    private List<String> left(List<Path> holding, Map<Path, Change> found) {
        final List<String> out = new ArrayList<>();
        for (Path source : holding) {
            final Set<Integer> renamed = new LinkedHashSet<>();
            final Change change = found.get(ClangdProject.key(source));
            if (change != null) {
                change.ranges().forEach(range -> renamed.add(range[0]));
            }
            final String now = text(source);
            final Set<Integer> lines = new LinkedHashSet<>();
            for (int at : words(now)) {
                if (!renamed.contains(at)) {
                    lines.add(1 + (int) now.substring(0, at).chars().filter(c -> c == '\n').count());
                }
            }
            if (!lines.isEmpty()) {
                out.add(named(source) + ": " + String.join(", ", lines.stream().map(String::valueOf).toList()));
            }
        }
        return out;
    }

    private String firstError(Path source) {
        final List<ClangdSession.Problem> problems = session.problems(ClangdProject.key(source));
        return problems.isEmpty() ? null
             : problems.getFirst().message().lines().findFirst().orElse("") + " (" + named(source) + ":" + problems.getFirst().line() + ")";
    }

    // ---- Texts -------------------------------------------------------------

    /** The text of a file, that of the editor when it is open there; null when it cannot be read. */
    private String text(Path source) {
        final Path key = ClangdProject.key(source);
        final String open = editor.get(key);
        if (open != null) {
            return open;
        }
        final EditorFileIO.Loaded saved = saved(key);
        return saved == null ? null : saved.text;
    }

    private String textOrNone(Path source) {
        final String now = text(source);
        return now == null ? "" : now;
    }

    private EditorFileIO.Loaded saved(Path key) {
        return disk.computeIfAbsent(key, file -> {
            try {
                return EditorFileIO.read(file.toFile());
            } catch (IOException unreadable) {
                if (Files.exists(file)) {
                    errors.add(named(file) + " cannot be read: " + unreadable.getMessage());
                }
                return null;
            }
        });
    }

    /** Whether the editor holds another text of the file than the disk. */
    private boolean unsaved(Path source) {
        final Path key = ClangdProject.key(source);
        final String open = editor.get(key);
        final EditorFileIO.Loaded saved = open == null ? null : saved(key);
        return saved != null && !open.equals(saved.text.replace("\r\n", "\n").replace('\r', '\n'));
    }

    private void give(Path source) throws IOException {
        final String now = text(source);
        if (now != null) {
            session.give(project.spelled(source), now);
        }
    }

    /** Where the name stands as a whole word. */
    private List<Integer> words(String text) {
        final List<Integer> out = new ArrayList<>();
        for (int at = text.indexOf(name); at >= 0; at = text.indexOf(name, at + name.length())) {
            final int end = at + name.length();
            if ((at == 0 || !inWord(text.charAt(at - 1))) && (end == text.length() || !inWord(text.charAt(end)))) {
                out.add(at);
            }
        }
        return out;
    }

    private static boolean inWord(char c) {
        return Character.isLetterOrDigit(c) || c == '_';
    }

    // ---- Places: clangd counts lines, and the characters of a line as Java does ----

    private JsonObject atCaret() throws IOException {
        final String now = text(file);
        final int start = now.lastIndexOf('\n', caret - 1) + 1;
        final int line = (int) now.substring(0, start).chars().filter(c -> c == '\n').count();
        final JsonObject out = new JsonObject();
        out.put("textDocument", Map.of("uri", session.uri(project.spelled(file))));
        out.put("position", Map.of("line", line, "character", caret - start));
        return out;
    }

    /** Where a range of clangd's starts and ends in a text, or null when the text has no such place. */
    private static int[] offsets(Object range, String text) {
        final int start = offset(G4Json.obj(range, "start"), text);
        final int end = offset(G4Json.obj(range, "end"), text);
        return start < 0 || end < start ? null : new int[] {start, end};
    }

    private static int offset(Map<String, Object> place, String text) {
        final int line = (int) G4Json.num(place, "line", -1);
        final int character = (int) G4Json.num(place, "character", -1);
        if (line < 0 || character < 0) {
            return -1;
        }
        int start = 0;
        for (int i = 0; i < line; i++) {
            start = text.indexOf('\n', start) + 1;
            if (start == 0) {
                return -1;
            }
        }
        final int end = text.indexOf('\n', start);
        return start + character <= (end < 0 ? text.length() : end) ? start + character : -1;
    }

    // ---- Changing the files ------------------------------------------------

    /**
     * Changes the files the editor does not hold, in their encoding and with their line endings: all of them, or none
     * when one cannot be written.
     */
    public void write(Plan plan) throws IOException {
        final List<Change> closed = plan.changes().stream().filter(change -> !change.open()).toList();
        final Map<Path, byte[]> before = new HashMap<>();
        final List<Path> written = new ArrayList<>();
        for (Change change : closed) {
            try {
                before.put(change.file(), Files.readAllBytes(change.file()));
                if (!EditorFileIO.read(change.file().toFile()).text.equals(change.text())) {
                    throw new IOException("it has changed meanwhile");
                }
            } catch (IOException refused) {
                throw notWritten(change.file(), refused, written, before);
            }
        }
        for (Change change : closed) {
            final EditorFileIO.Loaded was = saved(ClangdProject.key(change.file()));
            try {
                EditorFileIO.write(change.file().toFile(), change.renamed(plan.to()), was.charset, was.bom);
            } catch (IOException refused) {
                throw notWritten(change.file(), refused, written, before);
            }
            written.add(change.file());
        }
        for (Change change : plan.changes()) {
            session.noteChanged(project.spelled(change.file()), change.text());
        }
    }

    /** Puts back the files already written, and says which one stopped the rename and why. */
    private IOException notWritten(Path stopped, IOException refused, List<Path> written, Map<Path, byte[]> before) {
        final List<String> stay = new ArrayList<>();
        for (Path done : written) {
            try {
                Files.write(done, before.get(done));
            } catch (IOException lost) {
                stay.add(named(done));
            }
        }
        final String why = refused instanceof AccessDeniedException ? "access is denied" : refused.getMessage();
        return new IOException(named(stopped) + " cannot be changed: " + why + ". "
            + (stay.isEmpty() ? "Nothing was renamed." : "It was renamed all the same in " + String.join(", ", stay) + "."), refused);
    }

    /** Ends the rename: clangd is no longer asked to keep the texts it was given. */
    public void close() throws IOException {
        session.takeBack();
    }
}
