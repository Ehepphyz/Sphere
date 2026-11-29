package com.sphere.utils;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * settings.conf put in order at every start, before anything reads it: each key in its group and declared once, no
 * line that only repeats another, every value the user wrote kept as it is. In order:
 * <ul>
 * <li>the header of an earlier Sphere replaced by one that says how the file is laid out;</li>
 * <li>the run limits (PYTHON_RUN_TIMEOUT, CPP_RUN_TIMEOUT, ML_LINK_IDLE) taken out of [LAYOUT_SIZE] into
 * [RUN_LIMITS];</li>
 * <li>[SYSTEM_PATH] grouped by language (Java, Python, Julia, C/C++/Fortran, JavaScript, the others), each group under
 * its title;</li>
 * <li>a key repeated in [SYSTEM_PATH] or [GENERAL] kept once, with the value Sphere reads (the last one not empty),
 * and a commented placeholder dropped where the key is declared;</li>
 * <li>JAVA_ALTER dropped when it is JAVA_EXEC again: an alternative that is the same Java is none;</li>
 * <li>PATH=$X_BASE:$PATH dropped where X_BASE is declared beside it: Sphere puts every *_BASE folder in front of PATH
 * itself ({@link SettingsManager#toolFolders()}), the way the line did.</li>
 * </ul>
 * [SNN] is the network's: sphere_snn.py keeps it true, with the same rule (one line a choice, each said once). The
 * file is replaced in one move with its line endings kept, and a file already in order is not touched.
 */
public final class SettingsTidy {

    private SettingsTidy() {
    }

    /** The run limits: they are no layout. */
    static final Set<String> RUN_LIMITS = Set.of("PYTHON_RUN_TIMEOUT", "CPP_RUN_TIMEOUT", "ML_LINK_IDLE");

    /** [SYSTEM_PATH]'s groups, in order: a title and the keys it holds first (the others of the group after). */
    private static final String[][] GROUPS = {
        {"Java", "JAVA_EXEC"},
        {"Python", "PYTHON_EXEC"},
        {"Julia", "JULIA_DIR"},
        {"C, C++ and Fortran", "GCC_DIR", "GPP_DIR", "CLANG_DIR", "CLANGPP_DIR", "FORTRAN_DIR", "GDB_DIR", "CMAKE_DIR"},
        {"JavaScript", "NODE_DIR"},
        {"Other tools"}};

    private static final String TITLE = "# ---- ";
    private static final Pattern KEY = Pattern.compile("^\\s*(#\\s*)?([A-Za-z_][A-Za-z0-9_]*)\\s*(=(.*))?$");
    private static final Pattern STACKED = Pattern.compile("^\\$\\{?([A-Za-z_][A-Za-z0-9_]*_BASE)\\}?\\s*[:;]\\s*\\$\\{?PATH\\}?$");

    static final List<String> HEADER = List.of(
        "# =====================================================================================================================",
        "#  Sphere's settings: KEY=VALUE, one key per line, each key declared once, in its group.",
        "#    [LAYOUT_SIZE]      the window's layout",
        "#    [RUN_LIMITS]       how long a Python or C++ run may last, how long the ML gateway stays idle (seconds, 0: none)",
        "#    [SYSTEM_PATH]      this machine's tools, by language: Java, Python, Julia, C/C++/Fortran, JavaScript",
        "#    [GENERAL]          other installations Sphere can use here (JAVA_ALTER, ROOT_DIR, GEANT4_DIR...)",
        "#    [TERMINAL_CONFIG]  the terminal's shells (WIN_ keys on Windows, UNIX_ keys elsewhere)",
        "#    [CPP_TOOLCHAIN]    which C++ compiler, and how",
        "#    [ENGINEERING]      engineering tools: Sphere puts every *_BASE folder in front of PATH",
        "#    [SNN]              the Sphere Neural Network's choices, kept true by the network",
        "#  A key left empty switches its backend off; written as a comment (#KEY=) it is looked for. $KEY names another",
        "#  key. Sphere puts this file in order at every start: every value you write is kept as you wrote it.",
        "# =====================================================================================================================");

    /** What a start changed, said in the log; empty when the file was in order. */
    public static List<String> apply() {
        return apply(Path.of(SettingsManager.CONFIG_FILENAME).toAbsolutePath());
    }

    public static List<String> apply(Path file) {
        if (!Files.isRegularFile(file)) {
            return List.of();
        }
        try {
            final String text = Files.readString(file, StandardCharsets.UTF_8);
            final String nl = text.contains("\r\n") ? "\r\n" : "\n";
            final List<String> said = new ArrayList<>();
            final List<String> out = tidy(text.lines().toList(), said);
            final String tidied = String.join(nl, out) + nl;
            if (tidied.equals(text)) {
                return List.of();
            }
            final Path scratch = Files.createTempFile(file.toAbsolutePath().getParent(), ".settings-", ".tmp");
            try {
                Files.writeString(scratch, tidied, StandardCharsets.UTF_8);
                try {
                    Files.move(scratch, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                } catch (AtomicMoveNotSupportedException notAtomic) {
                    Files.move(scratch, file, StandardCopyOption.REPLACE_EXISTING);
                }
            } finally {
                Files.deleteIfExists(scratch);
            }
            return said;
        } catch (IOException | RuntimeException e) {
            AppLogger.warn("settings.conf was left as it was: it could not be put in order (" + e.getMessage() + ").");
            return List.of();
        }
    }

    /** A section of the file: its header line as written, and the lines under it. */
    private record Section(String name, String header, List<String> body) {
    }

    /** The key a line declares, commented (#KEY=, #KEY) or not, upper-cased; null for any other line. */
    static String keyOf(String line) {
        final Matcher m = KEY.matcher(line);
        if (!m.matches() || line.trim().startsWith(TITLE.trim()) || line.trim().startsWith("#|")) {
            return null;
        }
        if (m.group(1) != null && m.group(3) == null && !line.trim().matches("#\\s*[A-Z][A-Z0-9_]*_[A-Z0-9_]+")) {
            return null;            // a comment of one word is no placeholder, unless it reads like a key (#ML_LINK_IDLE)
        }
        return m.group(2).toUpperCase(Locale.ROOT);
    }

    private static boolean commented(String line) {
        return line.trim().startsWith("#");
    }

    private static String valueOf(String line) {
        final Matcher m = KEY.matcher(line);
        return m.matches() && m.group(4) != null ? m.group(4).trim() : "";
    }

    static List<String> tidy(List<String> lines, List<String> said) {
        final List<String> preamble = new ArrayList<>();
        final List<Section> sections = new ArrayList<>();
        for (String line : lines) {
            final String t = line.trim();
            if (t.startsWith("[") && t.endsWith("]") && t.length() > 2) {
                sections.add(new Section(t.substring(1, t.length() - 1).trim().toUpperCase(Locale.ROOT), line, new ArrayList<>()));
            } else if (sections.isEmpty()) {
                preamble.add(line);
            } else {
                sections.get(sections.size() - 1).body().add(line);
            }
        }
        // the header of an earlier Sphere: replaced by one that says how the file is laid out
        List<String> head = preamble;
        if (preamble.stream().anyMatch(l -> l.contains("SPHERE PLATFORM CONFIGURATION INTERFACE"))) {
            head = HEADER;
            said.add("the header now says how the file is laid out");
        }
        // the run limits, out of the layout
        final List<String> limits = new ArrayList<>();
        for (Section s : sections) {
            if (s.name().equals("LAYOUT_SIZE")) {
                s.body().removeIf(l -> {
                    final String k = keyOf(l);
                    if (k != null && RUN_LIMITS.contains(k)) {
                        limits.add(l.trim());
                        return true;
                    }
                    return false;
                });
            }
        }
        if (!limits.isEmpty()) {
            Section run = sections.stream().filter(s -> s.name().equals("RUN_LIMITS")).findFirst().orElse(null);
            if (run == null) {
                run = new Section("RUN_LIMITS", "[RUN_LIMITS]", new ArrayList<>());
                int at = 0;
                for (int i = 0; i < sections.size(); i++) {
                    if (sections.get(i).name().equals("LAYOUT_SIZE")) {
                        at = i + 1;
                    }
                }
                sections.add(at, run);
            }
            final Set<String> there = new LinkedHashSet<>();
            run.body().forEach(l -> {
                final String k = keyOf(l);
                if (k != null) {
                    there.add(k);
                }
            });
            for (String l : limits) {
                if (there.add(keyOf(l))) {
                    run.body().add(l);
                }
            }
            said.add("the run limits moved from [LAYOUT_SIZE] to [RUN_LIMITS]");
        }
        for (Section s : sections) {
            if (s.name().equals("SNN")) {
                continue;           // the network's: sphere_snn.py keeps it
            }
            if (s.name().equals("SYSTEM_PATH") || s.name().equals("GENERAL")) {
                once(s, said);
            }
            stackedPath(s, said);
        }
        javaAlter(sections, said);
        for (Section s : sections) {
            if (s.name().equals("SYSTEM_PATH")) {
                group(s, said);
            }
        }
        // written back: the head, then each section with one blank line before the next
        final List<String> out = new ArrayList<>(head);
        while (!out.isEmpty() && out.get(out.size() - 1).isBlank()) {
            out.remove(out.size() - 1);
        }
        for (Section s : sections) {
            if (!out.isEmpty()) {
                out.add("");
            }
            out.add(s.header());
            final List<String> body = new ArrayList<>(s.body());
            while (!body.isEmpty() && body.get(0).isBlank()) {
                body.remove(0);
            }
            while (!body.isEmpty() && body.get(body.size() - 1).isBlank()) {
                body.remove(body.size() - 1);
            }
            out.addAll(body);
        }
        return out;
    }

    /** A key kept once: the line Sphere reads (the last one not empty, else the last); a placeholder where it is declared. */
    private static void once(Section s, List<String> said) {
        final Map<String, Integer> keep = new LinkedHashMap<>();
        final Set<String> declared = new LinkedHashSet<>();
        for (int i = 0; i < s.body().size(); i++) {
            final String l = s.body().get(i);
            final String k = keyOf(l);
            if (k == null || commented(l)) {
                continue;
            }
            declared.add(k);
            final Integer before = keep.get(k);
            if (before == null || !valueOf(l).isEmpty() || valueOf(s.body().get(before)).isEmpty()) {
                keep.put(k, i);
            }
        }
        final List<String> body = new ArrayList<>();
        final Set<String> placeholders = new LinkedHashSet<>();
        for (int i = 0; i < s.body().size(); i++) {
            final String l = s.body().get(i);
            final String k = keyOf(l);
            if (k != null && commented(l)) {
                if (declared.contains(k) || !placeholders.add(k)) {
                    said.add(k + "'s placeholder dropped in [" + s.name() + "]: the key is declared");
                    continue;
                }
            } else if (k != null && keep.get(k) != i) {
                said.add(k + " declared twice in [" + s.name() + "]: kept once, with the value Sphere reads");
                continue;
            }
            body.add(l);
        }
        s.body().clear();
        s.body().addAll(body);
    }

    /** PATH=$X_BASE:$PATH where X_BASE is declared in the same section: Sphere does it itself now. */
    private static void stackedPath(Section s, List<String> said) {
        final Set<String> keys = new LinkedHashSet<>();
        s.body().forEach(l -> {
            final String k = keyOf(l);
            if (k != null && !commented(l)) {
                keys.add(k);
            }
        });
        s.body().removeIf(l -> {
            if (!"PATH".equals(keyOf(l)) || commented(l)) {
                return false;
            }
            final Matcher m = STACKED.matcher(valueOf(l));
            if (m.matches() && keys.contains(m.group(1).toUpperCase(Locale.ROOT))) {
                said.add("PATH=$" + m.group(1) + ":$PATH dropped in [" + s.name() + "]: Sphere puts every *_BASE folder in front of PATH");
                return true;
            }
            return false;
        });
    }

    /** JAVA_ALTER that is JAVA_EXEC again (the same file, or $JAVA_EXEC): no alternative. */
    private static void javaAlter(List<Section> sections, List<String> said) {
        String exec = null;
        for (Section s : sections) {
            for (String l : s.body()) {
                if ("JAVA_EXEC".equals(keyOf(l)) && !commented(l)) {
                    exec = valueOf(l);
                }
            }
        }
        if (exec == null || exec.isEmpty()) {
            return;
        }
        final String same = norm(exec);
        for (Section s : sections) {
            s.body().removeIf(l -> {
                if (!"JAVA_ALTER".equals(keyOf(l)) || commented(l)) {
                    return false;
                }
                final String v = valueOf(l);
                if (!v.isEmpty() && (norm(v).equals(same) || v.matches("\\$\\{?JAVA_EXEC\\}?"))) {
                    said.add("JAVA_ALTER dropped: it was JAVA_EXEC again");
                    return true;
                }
                return false;
            });
        }
    }

    private static String norm(String path) {
        String p = path.trim().replace("\"", "").replace('\\', '/');
        while (p.endsWith("/") && p.length() > 1) {
            p = p.substring(0, p.length() - 1);
        }
        return OSValidator.isWindows() ? p.toLowerCase(Locale.ROOT) : p;
    }

    /** [SYSTEM_PATH] by language: each key under its group's title, a comment above a key going with it. */
    private static void group(Section s, List<String> said) {
        final List<List<String>> items = new ArrayList<>();       // a key's line, the comments above it first
        final List<String> pending = new ArrayList<>();
        final List<String> loose = new ArrayList<>();
        for (String l : s.body()) {
            final String t = l.trim();
            if (t.isEmpty() || t.startsWith(TITLE.trim())) {
                continue;                                         // blank lines and titles are made again
            }
            if (keyOf(l) == null) {
                pending.add(l);
                continue;
            }
            final List<String> item = new ArrayList<>(pending);
            item.add(l);
            pending.clear();
            items.add(item);
        }
        loose.addAll(pending);
        final List<String> body = new ArrayList<>();
        final Set<List<String>> placed = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        for (String[] g : GROUPS) {
            final List<List<String>> mine = new ArrayList<>();
            for (int i = 1; i < g.length; i++) {
                for (List<String> it : items) {
                    if (!placed.contains(it) && g[i].equals(keyOf(it.get(it.size() - 1)))) {
                        mine.add(it);
                        placed.add(it);
                    }
                }
            }
            for (List<String> it : items) {
                if (!placed.contains(it) && belongs(g[0], keyOf(it.get(it.size() - 1)))) {
                    mine.add(it);
                    placed.add(it);
                }
            }
            if (mine.isEmpty()) {
                continue;
            }
            body.add(TITLE + g[0]);
            mine.forEach(body::addAll);
        }
        body.addAll(loose);
        if (!body.equals(s.body())) {
            final List<String> before = new ArrayList<>(s.body());
            before.removeIf(String::isBlank);
            if (!before.equals(body)) {
                said.add("[SYSTEM_PATH] grouped by language");
            }
            s.body().clear();
            s.body().addAll(body);
        }
    }

    /** The group a [SYSTEM_PATH] key belongs to, by its name. */
    private static boolean belongs(String group, String key) {
        return switch (group) {
            case "Java" -> key.startsWith("JAVA");
            case "Python" -> key.startsWith("PYTHON") || key.startsWith("PIP") || key.startsWith("CONDA");
            case "Julia" -> key.startsWith("JULIA");
            case "C, C++ and Fortran" -> key.startsWith("GCC") || key.startsWith("GPP") || key.startsWith("CLANG")
                || key.startsWith("FORTRAN") || key.startsWith("GFORTRAN") || key.startsWith("GDB") || key.startsWith("LLDB")
                || key.startsWith("CMAKE") || key.startsWith("MAKE") || key.startsWith("NINJA") || key.startsWith("CPP");
            case "JavaScript" -> key.startsWith("NODE") || key.startsWith("NPM") || key.startsWith("DENO");
            default -> true;
        };
    }
}
