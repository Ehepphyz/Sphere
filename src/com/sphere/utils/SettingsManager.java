package com.sphere.utils;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.function.Function;

/**
 * settings.conf, read the way bash reads a .bashrc and written by Sphere in the same shape, on Windows, Linux and
 * macOS alike.
 *
 * <p>[SYSTEM_PATH] (this machine's tools) and [GENERAL] (the other installations) are the starting point; the groups
 * after them build on them with $KEY. Sphere writes what it finds and what it is told to keep, the way the file is
 * laid out ({@link #layout}): each key in the group of its data ({@link #GROUPS}), set on one line only, a value that
 * repeats one of the starting point written as that key ({@code CPP_COMPILER_PATH=$GPP_DIR}), no comment but the
 * header, and no value that means nothing on the system reading the file. A file Sphere lays out reads exactly as it
 * did. Deleted, settings.conf is written again at the next start with what Sphere finds on this machine.
 *
 * <p>The lines are read from the first to the last, as bash runs a .bashrc:
 * <ul>
 * <li>{@code KEY=value}, or {@code export KEY=value}, sets a variable; a later line setting the same key wins;</li>
 * <li>{@code $KEY} and {@code ${KEY}} are the value set so far, by a line above, else by the environment Sphere was
 * started in, else nothing: {@code PATH=$HOME/bin:$PATH} puts $HOME/bin in front of the PATH so far; {@code ~} at
 * the start of a value, or after a ':', is the home folder;</li>
 * <li>{@code "..."} is kept with its $KEY expanded, {@code '...'} is kept as it is; a {@code #} that starts a word
 * starts a comment; a backslash stays a backslash, since Windows paths are written with it;</li>
 * <li>a [SECTION] line groups the keys under it and does nothing else: a key is one variable wherever it is set;</li>
 * <li>a key left empty in [SYSTEM_PATH] or [GENERAL] switches its backend off; a key absent, or written as a comment,
 * is looked for.</li>
 * </ul>
 * A list of paths (a key ending in PATH: PATH, PYTHONPATH, LD_LIBRARY_PATH...) may be written with ':' as bash does or
 * with ';' as Windows does, and reads as this system writes one: a drive's colon (C:\, C:/) separates nothing, and a
 * path written for another system (C:\x, /mnt/c/x, /c/x) is put in this one's notation where it means something here;
 * a path met twice in a list is kept once, where it first stands.
 */
public final class SettingsManager {

    public static final String CONFIG_FILENAME = "settings.conf";

    /** Where Sphere's own keys start: the tools of this machine, and the other installations (above them, top-level lines). */
    private static final Set<String> STARTING_POINT = Set.of("GLOBAL", "SYSTEM_PATH", "GENERAL");

    /** One writer of settings.conf at a time, whichever SettingsManager writes. */
    private static final Object FILE_LOCK = new Object();

    /** settings.conf's assignments under their [SECTION] (GLOBAL above the first one), each value as written, in order. */
    private final Map<String, List<Map.Entry<String, String>>> sections = new LinkedHashMap<>();

    /** Every variable settings.conf sets, as bash leaves it once the last line is read. */
    private final Map<String, String> variables = new LinkedHashMap<>();

    /** The section of the line that set each variable last. */
    private final Map<String, String> setIn = new HashMap<>();

    /** The variables set with export, as a .bashrc hands them to the shells it starts. */
    private final Set<String> exported = new LinkedHashSet<>();

    public SettingsManager() {
        loadSettings();
    }

    // -------------------------------------------------------------------------
    // READING settings.conf, as bash reads a .bashrc
    // -------------------------------------------------------------------------

    public synchronized void loadSettings() {
        sections.clear();
        variables.clear();
        setIn.clear();
        exported.clear();
        final Path file = Path.of(CONFIG_FILENAME);
        if (Files.isRegularFile(file)) {
            try {
                final Parsed p = parse(readText(file).lines());
                sections.putAll(p.sections());
                setIn.putAll(p.setIn());
                exported.addAll(p.exported());
                variables.putAll(evaluate(p.assignments(), System.getenv(), OSValidator.current()));
            } catch (IOException | UncheckedIOException e) {
                AppLogger.error("Critical Error: Unable to read " + CONFIG_FILENAME + " (" + e.getMessage() + ")");
            }
        }
    }

    /** What lines set, as bash reads them: each assignment in order, under its [SECTION], and what is exported. */
    private record Parsed(Map<String, List<Map.Entry<String, String>>> sections, List<String[]> assignments,
                          Map<String, String> setIn, Set<String> exported) {
    }

    private static Parsed parse(List<String> lines) {
        final Map<String, List<Map.Entry<String, String>>> sections = new LinkedHashMap<>();
        final List<String[]> assignments = new ArrayList<>();
        final Map<String, String> setIn = new HashMap<>();
        final Set<String> exported = new LinkedHashSet<>();
        String section = "GLOBAL";
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i).trim();
            if (i == 0 && line.startsWith("\uFEFF")) {
                line = line.substring(1).trim();            // the byte order mark a Windows editor may put first
            }
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            if (isSectionLine(line)) {
                section = sectionName(line);
                sections.computeIfAbsent(section, k -> new ArrayList<>());
                continue;
            }
            final java.util.regex.Matcher bare = EXPORT_ONLY.matcher(line);
            if (bare.matches()) {
                exported.add(bare.group(1).toUpperCase(Locale.ROOT));   // export KEY: set above, handed on from here
                continue;
            }
            final String[] a = assignment(line);
            if (a == null) {
                continue;                                   // a line bash would run as a command: nothing to read
            }
            sections.computeIfAbsent(section, k -> new ArrayList<>()).add(new AbstractMap.SimpleEntry<>(a[0], a[1]));
            assignments.add(a);
            setIn.put(a[0], section);
            if (isExported(line)) {
                exported.add(a[0]);
            }
        }
        return new Parsed(sections, assignments, setIn, exported);
    }

    private static boolean isSectionLine(String trimmed) {
        return trimmed.length() > 2 && trimmed.startsWith("[") && trimmed.endsWith("]");
    }

    private static String sectionName(String trimmed) {
        return trimmed.substring(1, trimmed.length() - 1).trim().toUpperCase(Locale.ROOT);
    }

    private static boolean isExported(String trimmed) {
        return trimmed.startsWith("export") && trimmed.length() > 6 && Character.isWhitespace(trimmed.charAt(6));
    }

    private static final java.util.regex.Pattern EXPORT_ONLY =
        java.util.regex.Pattern.compile("^export\\s+([A-Za-z_][A-Za-z0-9_]*)$");

    private static final java.util.regex.Pattern ASSIGNMENT =
        java.util.regex.Pattern.compile("^(?:export\\s+)?([A-Za-z_][A-Za-z0-9_]*)\\s*=(.*)$");

    /** {KEY, value as written} of a line that sets a variable (KEY=value, export KEY=value), or null. */
    public static String[] assignment(String line) {
        final java.util.regex.Matcher m = ASSIGNMENT.matcher(line.trim());
        return m.matches() ? new String[] {m.group(1).toUpperCase(Locale.ROOT), m.group(2).trim()} : null;
    }

    /**
     * The variables a list of assignments ({KEY, value as written}) leaves, read as bash reads them: from the first to
     * the last, each value expanded against what the lines above set, else the environment; the last line setting a
     * key gives its value.
     */
    public static Map<String, String> evaluate(List<String[]> assignments, Map<String, String> env, OSValidator.Platform os) {
        final Map<String, String> set = new LinkedHashMap<>();
        for (String[] a : assignments) {
            String value = shellValue(a[1], name -> lookup(name, set, env, os));
            if (isPathList(a[0])) {
                value = pathList(value, os);
            }
            set.put(a[0], value);
        }
        return set;
    }

    /** A variable's value as bash finds it: set above in the file, else in the environment; null when it is unset. */
    private static String lookup(String name, Map<String, String> set, Map<String, String> env, OSValidator.Platform os) {
        final String key = name.toUpperCase(Locale.ROOT);
        if (set.containsKey(key)) {
            return set.get(key);
        }
        String v = env.get(name);
        if (v == null) {
            v = env.get(key);
        }
        if (v == null && os == OSValidator.Platform.WINDOWS) {
            for (Map.Entry<String, String> e : env.entrySet()) {      // Windows writes a name in any case (Path)
                if (e.getKey().equalsIgnoreCase(name)) {
                    v = e.getValue();
                    break;
                }
            }
        }
        if (v == null && key.equals("HOME")) {
            v = System.getProperty("user.home");                     // Windows has no HOME of its own
        }
        return v;
    }

    /**
     * An assignment's value as bash gives it: "..." kept with its $KEY expanded, '...' kept as it is, a word starting
     * with # dropped with what follows it, $KEY and ${KEY} expanded elsewhere (to nothing when unset), ~ at the start or
     * after a ':' the home folder. A backslash stays as it is: on Windows it separates folders, it escapes nothing.
     */
    public static String shellValue(String raw, Function<String, String> lookup) {
        final StringBuilder out = new StringBuilder();
        final int n = raw.length();
        int kept = 0;                       // out up to here came from quotes: blanks there are part of the value
        char quote = 0;
        for (int i = 0; i < n; i++) {
            final char c = raw.charAt(i);
            if (quote == '\'') {
                if (c == '\'') {
                    quote = 0;
                } else {
                    out.append(c);
                }
                kept = out.length();
                continue;
            }
            if (c == '"') {
                quote = quote == '"' ? 0 : '"';
                kept = out.length();
                continue;
            }
            if (quote == 0 && c == '\'') {
                quote = '\'';
                continue;
            }
            if (quote == 0 && c == '#' && (i == 0 || Character.isWhitespace(raw.charAt(i - 1)))) {
                break;                      // a comment
            }
            if (quote == 0 && c == '~' && (out.length() == 0 || out.charAt(out.length() - 1) == ':')
                    && (i + 1 == n || "/\\:".indexOf(raw.charAt(i + 1)) >= 0)) {
                final String home = lookup.apply("HOME");
                out.append(home != null ? home : "~");
                continue;
            }
            if (c == '$' && i + 1 < n) {
                String name = null;
                int last = i;
                if (raw.charAt(i + 1) == '{') {
                    final int close = raw.indexOf('}', i + 2);
                    if (close > 0 && isName(raw.substring(i + 2, close))) {
                        name = raw.substring(i + 2, close);
                        last = close;
                    }
                } else if (isNameStart(raw.charAt(i + 1))) {
                    int end = i + 2;
                    while (end < n && isNamePart(raw.charAt(end))) {
                        end++;
                    }
                    name = raw.substring(i + 1, end);
                    last = end - 1;
                }
                if (name != null) {
                    final String v = lookup.apply(name);
                    if (v != null) {
                        out.append(v);
                    }
                    if (quote == '"') {
                        kept = out.length();
                    }
                    i = last;
                    continue;
                }
            }
            out.append(c);
            if (quote == '"') {
                kept = out.length();
            }
        }
        int end = out.length();
        while (end > kept && Character.isWhitespace(out.charAt(end - 1))) {
            end--;
        }
        return out.substring(0, end);
    }

    private static boolean isNameStart(char c) {
        return c == '_' || (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z');
    }

    private static boolean isNamePart(char c) {
        return isNameStart(c) || (c >= '0' && c <= '9');
    }

    private static boolean isName(String s) {
        if (s.isEmpty() || !isNameStart(s.charAt(0))) {
            return false;
        }
        for (int i = 1; i < s.length(); i++) {
            if (!isNamePart(s.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    /** A key holding a list of paths, as PATH does: PATH, PYTHONPATH, LD_LIBRARY_PATH, CPP_COMPILER_PATH... */
    static boolean isPathList(String key) {
        return key.endsWith("PATH");
    }

    /**
     * A list of paths as this system writes one: split at each ';' and at each ':' but a drive's (C:\, C:/), each path
     * written for another system put in this one's notation where it means something here (C:\x is /mnt/c/x in WSL,
     * /c/x and /mnt/c/x are C:\x on Windows), joined with this system's separator. Empty entries are dropped, and a
     * path met again is kept where it first stands (the one a search finds first; on Windows, in any case).
     */
    public static String pathList(String value, OSValidator.Platform os) {
        if (value.isEmpty()) {
            return value;
        }
        final List<String> parts = new ArrayList<>();
        final StringBuilder cur = new StringBuilder();
        for (int i = 0; i < value.length(); i++) {
            final char c = value.charAt(i);
            final String sofar = cur.toString().trim();
            final boolean drive = c == ':' && sofar.length() == 1 && isLetter(sofar.charAt(0))
                && (i + 1 == value.length() || value.charAt(i + 1) == '/' || value.charAt(i + 1) == '\\');
            if (c == ';' || (c == ':' && !drive)) {
                parts.add(cur.toString());
                cur.setLength(0);
            } else {
                cur.append(c);
            }
        }
        parts.add(cur.toString());
        final boolean windows = os == OSValidator.Platform.WINDOWS;
        final StringJoiner out = new StringJoiner(windows ? ";" : ":");
        final Set<String> seen = new HashSet<>();
        for (String p : parts) {
            final String entry = p.trim();
            if (entry.isEmpty()) {
                continue;
            }
            final boolean foreign = windows ? entry.startsWith("/") : entry.matches("^[A-Za-z]:([\\\\/].*)?$");
            final String here = foreign ? toNativePath(entry, os) : null;
            final String path = here != null ? here : entry;
            String same = path.replace('\\', '/');
            while (same.length() > 1 && same.endsWith("/") && !same.endsWith(":/")) {
                same = same.substring(0, same.length() - 1);
            }
            if (seen.add(windows ? same.toLowerCase(Locale.ROOT) : same)) {
                out.add(path);
            }
        }
        return out.toString();
    }

    private static boolean isLetter(char c) {
        return (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z');
    }

    // -------------------------------------------------------------------------
    // ACCESSORS
    // -------------------------------------------------------------------------

    /**
     * A key's value. The section changes nothing: as in a .bashrc, a key is one variable wherever it is set. The
     * signature stays for the readers that name the group they expect the key in.
     */
    public String getProperty(String section, String key) {
        return getProperty(key);
    }

    /** A key's value as settings.conf leaves it, or null when the file does not set it. */
    public String getProperty(String key) {
        if (key == null) {
            return null;
        }
        return variables.get(key.toUpperCase(Locale.ROOT).trim());
    }

    /** Every variable settings.conf sets, as bash leaves it once it has read the file. */
    public Map<String, String> variables() {
        return Collections.unmodifiableMap(variables);
    }

    /** The variables settings.conf sets with export: what a .bashrc hands to the shells it starts. */
    public Set<String> exported() {
        return Collections.unmodifiableSet(exported);
    }

    /** True when settings.conf sets the key, even to nothing. */
    public boolean setsKey(String key) {
        return key != null && variables.containsKey(key.toUpperCase(Locale.ROOT).trim());
    }

    /** The section of the line that set a key last, or null when settings.conf does not set it. */
    public String sectionOf(String key) {
        return key == null ? null : setIn.get(key.toUpperCase(Locale.ROOT).trim());
    }

    /** settings.conf's assignments under their [SECTION], each value as written, in the file's order. */
    public Map<String, List<Map.Entry<String, String>>> getSequentialStructure() {
        return Collections.unmodifiableMap(sections);
    }

    /**
     * Rewrites a path into the notation the running platform understands.
     * Returns null when the path cannot mean anything here, for example a C: drive
     * on a native Linux host.
     */
    public static String toNativePath(String raw) {
        return toNativePath(raw, OSValidator.current());
    }

    /**
     * True when settings.conf leaves the key empty in [SYSTEM_PATH] or [GENERAL], the starting point: the backend is
     * switched off, and nothing is looked for in its place. A key absent, or written as a comment, is looked for.
     */
    public boolean isDeclaredEmpty(String key) {
        if (key == null) {
            return false;
        }
        final String k = key.toUpperCase(Locale.ROOT).trim();
        final String v = variables.get(k);
        return v != null && v.isBlank() && STARTING_POINT.contains(setIn.get(k));
    }

    /**
     * The declared path when it works here, otherwise the same tool found where
     * this platform keeps it. A declaration always wins when it is usable, so the
     * user keeps the hand; the search only runs when the declared path cannot work
     * on the running system, which is what makes one settings.conf serve Windows,
     * WSL, Linux and macOS without per-platform sections.
     */
    public String resolveTool(String key, String fallbackName) {
        return resolveTool(key, fallbackName, new String[0]);
    }

    /**
     * Same, with keys whose folder is worth looking into when the tool is not on
     * the PATH. A toolchain installs its pieces together, so a gdb missing from the
     * PATH is usually sitting next to the g++ that settings.conf already declares.
     *
     * @param siblingKeys other settings.conf keys naming tools of the same family
     */
    public String resolveTool(String key, String fallbackName, String... siblingKeys) {
        // settings.conf states that a key left blank disables that backend. Looking
        // for the tool anyway would override a decision the user wrote down.
        if (isDeclaredEmpty(key)) {
            return null;
        }
        StringBuilder reason = new StringBuilder();
        String declared = resolvePath(key, fallbackName, reason);
        if (declared != null) {
            return declared;
        }
        String name = toolName(key, fallbackName);
        if (name == null) {
            return null;
        }
        // Finding the same tool elsewhere is the normal case for a settings.conf
        // carried between systems, so it stays silent. Only an outright failure
        // is worth the user's attention, and then it says what was tried.
        String found = findOnSystemPath(name);
        if (found == null) {
            found = findBesideSibling(name, siblingKeys);
        }
        if (found == null && reason.length() > 0) {
            // A warning, not an error: this method's answer is "not available", and
            // whether that matters is the caller's business. The startup diagnostic
            // knows which tools are optional and says CRITICAL only for the others,
            // so raising an alarm here printed the same absence twice, once too loud.
            AppLogger.warn(key + ": " + reason + ", and " + name
                           + " is not on this system's PATH.");
        }
        return found;
    }

    /** Looks for the tool in the folder of an already resolved companion tool. */
    private String findBesideSibling(String executableName, String[] siblingKeys) {
        if (executableName == null || siblingKeys == null) {
            return null;
        }
        for (String sibling : siblingKeys) {
            String declared = getProperty(sibling);
            if (declared == null || declared.isBlank()) {
                continue;
            }
            String here = toNativePath(declared);
            if (here == null) {
                continue;
            }
            File file = new File(here);
            File folder = file.isDirectory() ? file : file.getParentFile();
            if (folder == null) {
                continue;
            }
            File candidate = new File(folder, executableName);
            if (candidate.isFile() && candidate.canExecute()) {
                return candidate.getAbsolutePath();
            }
        }
        return null;
    }

    /**
     * Tool name to look for, taken from the declared value so the search follows
     * what the user asked for. The extension moves with the platform: a declared
     * g++.exe is g++ on Unix, and g++ is g++.exe on Windows.
     */
    private String toolName(String key, String fallbackName) {
        String raw = getProperty(key);
        String name = null;
        if (raw != null && !raw.isBlank()) {
            String v = raw.trim().replace('\\', '/');
            int slash = v.lastIndexOf('/');
            name = slash >= 0 ? v.substring(slash + 1) : v;
            if (name.isEmpty() || name.endsWith(":")) {
                name = null;
            }
            // A key may name the directory holding the tool rather than the tool.
            // Its last segment is then a folder name, not something to look for.
            String here = toNativePath(v);
            if (here != null && new File(here).isDirectory()) {
                name = null;
            }
        }
        if (name == null) {
            name = fallbackName;
        }
        if (name == null) {
            return null;
        }
        boolean windows = OSValidator.current() == OSValidator.Platform.WINDOWS;
        if (windows && !name.toLowerCase().endsWith(".exe")) {
            return name + ".exe";
        }
        if (!windows && name.toLowerCase().endsWith(".exe")) {
            return name.substring(0, name.length() - 4);
        }
        return name;
    }

    private static String findOnSystemPath(String executableName) {
        String env = System.getenv("PATH");
        if (env == null || executableName == null) {
            return null;
        }
        for (String dir : env.split(File.pathSeparator)) {
            if (dir.isBlank()) {
                continue;
            }
            File candidate = new File(dir, executableName);
            if (candidate.isFile() && candidate.canExecute()) {
                return candidate.getAbsolutePath();
            }
        }
        return null;
    }

    /**
     * Explains why a Windows path is out of reach from WSL, or null when it is
     * fine. Neither case can be repaired from here -- both are system settings --
     * so the point is to name the setting instead of reporting "not found".
     */
    private static String wslReachability(String nativePath) {
        if (OSValidator.current() != OSValidator.Platform.WSL) {
            return null;
        }
        String root = OSValidator.wslMountRoot();
        if (!nativePath.startsWith(root + "/")) {
            return null;
        }
        String drive = nativePath.substring(root.length() + 1, root.length() + 2);
        if (!OSValidator.isDriveMounted(drive)) {
            return "drive " + drive.toUpperCase() + ": is not mounted under " + root
                 + ". Enable [automount] in /etc/wsl.conf, or point this key at a "
                 + "Linux path.";
        }
        if (nativePath.toLowerCase().endsWith(".exe") && !OSValidator.isWindowsInteropEnabled()) {
            return "WSL cannot launch Windows executables: [interop] is disabled in "
                 + "/etc/wsl.conf. Point this key at a Linux build instead.";
        }
        return null;
    }

    /** Matches a path under a non-default WSL automount root such as /windows/c. */
    private static String mountedDrivePrefix(String v) {
        String root = OSValidator.wslMountRoot();
        if ("/mnt".equals(root)) {
            return null;
        }
        return v.matches("^" + java.util.regex.Pattern.quote(root) + "/[A-Za-z](/.*)?$")
             ? root : null;
    }

    /** Same conversion against an explicit target, which is what the tests drive. */
    public static String toNativePath(String raw, OSValidator.Platform target) {
        if (raw == null) {
            return null;
        }
        String v = raw.trim();
        if (v.isEmpty()) {
            return null;
        }

        // --- Read the source notation into (drive, remainder) or a pure POSIX path
        String drive = null;
        String rest = null;

        if (v.matches("^[A-Za-z]:[\\\\/].*") || v.matches("^[A-Za-z]:$")) {
            drive = v.substring(0, 1);                      // C:\x  or C:/x
            rest = v.length() > 2 ? v.substring(2) : "";
        } else if (v.matches("^/[A-Za-z]:/.*")) {
            drive = v.substring(1, 2);                      // /C:/x
            rest = v.substring(3);
        } else if (v.matches("^/mnt/[A-Za-z](/.*)?$")) {
            drive = v.substring(5, 6);                      // /mnt/c/x
            rest = v.length() > 6 ? v.substring(6) : "";
        } else if (mountedDrivePrefix(v) != null) {
            String prefix = mountedDrivePrefix(v);          // custom automount root
            drive = v.substring(prefix.length() + 1, prefix.length() + 2);
            rest = v.length() > prefix.length() + 2 ? v.substring(prefix.length() + 2) : "";
        } else if (v.matches("^/[A-Za-z](/.*)?$") && !v.startsWith("/mnt")) {
            drive = v.substring(1, 2);                      // /c/x, MSYS2 and Git Bash
            rest = v.length() > 2 ? v.substring(2) : "";
        }

        boolean windowsPath = drive != null;
        rest = rest == null ? null : rest.replace('\\', '/');

        switch (target) {
            case WINDOWS:
                if (windowsPath) {
                    return (drive.toUpperCase() + ":" + rest).replace('/', '\\');
                }
                // A pure POSIX path has no meaning on a native Windows host.
                return null;

            case WSL:
                if (windowsPath) {
                    // The mount root is configurable, so /mnt is only a default.
                    return OSValidator.wslMountRoot() + "/" + drive.toLowerCase() + rest;
                }
                return v.replace('\\', '/');

            case LINUX:
            case MACOS:
            default:
                if (windowsPath) {
                    return null;
                }
                return v.replace('\\', '/');
        }
    }

    public String getArgs(String toolKey) {
        String v = getProperty(toolKey);
        return (v != null) ? v : "";
    }

    // -------------------------------------------------------------------------
    // WRITING settings.conf: each key in the group of its data, set once
    // -------------------------------------------------------------------------

    /**
     * The groups of settings.conf, in the file's order: the starting point first ([SYSTEM_PATH], this machine's tools;
     * [GENERAL], the other installations), then what builds on it.
     */
    public static final List<String> GROUPS = List.of("SYSTEM_PATH", "GENERAL", "TERMINAL_CONFIG", "CPP_TOOLCHAIN",
        "LAYOUT_SIZE", "RUN_LIMITS", "ROOT_BACKEND", "SNN");

    /** Sphere's keys under the group of their data, each group in its order (a language's tools side by side). */
    private static final Map<String, List<String>> GROUP_KEYS = new LinkedHashMap<>();

    static {
        GROUP_KEYS.put("SYSTEM_PATH", List.of("JAVA_EXEC", "PYTHON_EXEC", "PYTHON_VENV", "NODE_DIR", "GCC_DIR",
            "GPP_DIR", "GDB_DIR", "FORTRAN_DIR", "CLANG_DIR", "CLANGPP_DIR", "CLANGD_DIR", "CLANG_FORMAT_EXEC",
            "CMAKE_DIR", "JULIA_DIR"));
        GROUP_KEYS.put("GENERAL", List.of("JAVA_ALTER", "ROOT_DIR", "GEANT4_DIR", "MG5_DIR", "HERWIG_DIR"));
        GROUP_KEYS.put("TERMINAL_CONFIG", List.of("WIN_CMD", "WIN_POWERSHELL", "WIN_PWSH", "WIN_GIT_BASH", "WIN_WSL",
            "UNIX_BASH", "UNIX_ZSH", "UNIX_SH"));
        GROUP_KEYS.put("CPP_TOOLCHAIN", List.of("CPP_DEFAULT_TOOLCHAIN", "CPP_TOOLCHAIN_TYPE", "CPP_TOOLCHAINS",
            "CPP_COMPILER_PATH", "CPP_MSVC_CL", "CPP_MSVC_INCLUDE", "CPP_MSVC_LIB", "CPP_WSL_GCC", "CPP_BUILD_JOBS",
            "LSP_COMPILE_COMMANDS"));
        GROUP_KEYS.put("LAYOUT_SIZE", List.of("WINDOW_SHARE", "SIDE_PANEL_WIDTH"));
        GROUP_KEYS.put("RUN_LIMITS", List.of("PYTHON_RUN_TIMEOUT", "CPP_RUN_TIMEOUT", "ML_LINK_IDLE", "EDT_PATIENCE_MS"));
        GROUP_KEYS.put("ROOT_BACKEND", List.of("ROOT_TUTORIALS", "SHM_PATH", "SHM_EXEC", "ROOT_CANVAS_FORMATS"));
        GROUP_KEYS.put("SNN", List.of("SNN_WSL", "SNN_LEARN", "SNN_HEAL"));
    }

    /** The group of a key's data, or null for a key Sphere does not know: that one stays where it is written. */
    public static String groupOf(String key) {
        final String k = key.trim().toUpperCase(Locale.ROOT);
        for (Map.Entry<String, List<String>> g : GROUP_KEYS.entrySet()) {
            if (g.getValue().contains(k)) {
                return g.getKey();
            }
        }
        if (k.startsWith("WIN_") || k.startsWith("UNIX_")) {
            return "TERMINAL_CONFIG";
        }
        if (k.endsWith("_RUN_TIMEOUT")) {
            return "RUN_LIMITS";
        }
        if (k.startsWith("CPP_")) {
            return "CPP_TOOLCHAIN";
        }
        if (k.startsWith("SNN_")) {
            return "SNN";
        }
        if (k.endsWith("_EXEC")) {
            return "SYSTEM_PATH";
        }
        return null;
    }

    private static int rankIn(String group, String key) {
        final List<String> keys = GROUP_KEYS.get(group);
        final int i = keys == null || key == null ? -1 : keys.indexOf(key);
        return i < 0 ? Integer.MAX_VALUE : i;
    }

    /** The head of settings.conf: its only comment. */
    public static final List<String> HEADER = List.of(
        "# =========================================================================",
        "#                       SPHERE PLATFORM CONFIGURATION INTERFACE            ",
        "# =========================================================================",
        "# This file governs the centralized runtime telemetry for cross-compilers,  ",
        "# language servers (LSP), and scientific frameworks managed by Sphere.     ",
        "#",
        "# RULES & SYNTAX SPECIFICATIONS:",
        "# 1. SECTIONS: Parameters are grouped under bracketed headers (e.g., [SYSTEM_PATH]).",
        "# 2. FORMAT:   Assign variables using standard 'KEY=VALUE' syntax expressions.",
        "# 3. ALIASES:  Values left completely blank (e.g., ROOT_DIR=) disable that specific ",
        "#              backend. Disabled targets will render in muted italics within menus.",
        "# 4. PATHS:    Cross-platform path mappings support native layouts, virtualized",
        "#              WSL mount nodes (/mnt/c/...), or MSYS2/Git Bash chains (/c/...).",
        "#",
        "# NOTE: Modified configurations will synchronize live upon platform initialization.",
        "# =========================================================================");

    /** A line under its [SECTION]: one that sets a key, or one bash would run (key null). */
    private record Line(String section, String key, String text) {
    }

    /** The file in two parts: its header (the comments at the top) and the lines under it, other comments left out. */
    private record Cut(List<String> header, List<Line> body) {
    }

    private static Cut cut(List<String> lines) {
        final List<String> header = new ArrayList<>();
        int i = 0;
        for (; i < lines.size(); i++) {
            String raw = lines.get(i);
            if (i == 0 && raw.startsWith("\uFEFF")) {
                raw = raw.substring(1);
            }
            final String t = raw.strip();
            if (!t.isEmpty() && !t.startsWith("#")) {
                break;
            }
            header.add(raw);
        }
        while (!header.isEmpty() && header.get(0).isBlank()) {
            header.remove(0);
        }
        while (!header.isEmpty() && header.get(header.size() - 1).isBlank()) {
            header.remove(header.size() - 1);
        }
        final List<Line> body = new ArrayList<>();
        String section = "GLOBAL";
        for (; i < lines.size(); i++) {
            final String t = lines.get(i).strip();
            if (t.isEmpty() || t.startsWith("#")) {
                continue;                                   // no comment but the header
            }
            if (isSectionLine(t)) {
                section = sectionName(t);
                continue;
            }
            final String[] a = assignment(t);
            body.add(new Line(section, a == null ? null : a[0], t));
        }
        return new Cut(header, body);
    }

    /**
     * The lines written out. Mode 0: as they stand, each run of lines under its [SECTION]. Mode 1: each key Sphere
     * knows in the group of its data, the groups in their order, the user's own sections after them. Mode 2: as mode
     * 1, each group's keys in the group's order.
     */
    private static List<String> render(List<String> header, List<Line> body, int mode) {
        final List<Map.Entry<String, List<Line>>> blocks = new ArrayList<>();
        if (mode == 0) {
            for (Line l : body) {
                if (blocks.isEmpty() || !blocks.get(blocks.size() - 1).getKey().equals(l.section())) {
                    blocks.add(new AbstractMap.SimpleEntry<>(l.section(), new ArrayList<>()));
                }
                blocks.get(blocks.size() - 1).getValue().add(l);
            }
        } else {
            final Map<String, List<Line>> grouped = new LinkedHashMap<>();
            grouped.put("GLOBAL", new ArrayList<>());
            for (String g : GROUPS) {
                grouped.put(g, new ArrayList<>());
            }
            for (Line l : body) {
                final String g = l.key() == null ? null : groupOf(l.key());
                grouped.computeIfAbsent(g != null ? g : l.section(), k -> new ArrayList<>()).add(l);
            }
            grouped.forEach((section, lines) -> {
                final List<Line> ordered = new ArrayList<>(lines);
                if (mode == 2) {
                    ordered.sort(Comparator.comparingInt(l -> rankIn(section, l.key())));   // stable: the rest keeps its order
                }
                blocks.add(new AbstractMap.SimpleEntry<>(section, ordered));
            });
        }
        final List<String> out = new ArrayList<>(header);
        boolean first = true;
        for (Map.Entry<String, List<Line>> b : blocks) {
            if (b.getValue().isEmpty()) {
                continue;
            }
            if (!out.isEmpty()) {
                out.add("");
            }
            if (!(first && b.getKey().equals("GLOBAL"))) {
                out.add("[" + b.getKey() + "]");
            }
            first = false;
            b.getValue().forEach(l -> out.add(l.text()));
        }
        return out;
    }

    /** How lines read: every variable (with this environment, and with none), what is exported, what is switched off. */
    private record Reads(Map<String, String> withEnv, Map<String, String> bare, Set<String> exported, Set<String> off) {
    }

    private static Reads reads(List<String> lines, Map<String, String> env, OSValidator.Platform os) {
        final Parsed p = parse(lines);
        final Map<String, String> withEnv = evaluate(p.assignments(), env, os);
        final Set<String> off = new TreeSet<>();
        withEnv.forEach((k, v) -> {
            if (v.isBlank() && STARTING_POINT.contains(p.setIn().get(k))) {
                off.add(k);
            }
        });
        return new Reads(withEnv, evaluate(p.assignments(), Map.of(), os), new TreeSet<>(p.exported()), off);
    }

    /**
     * The lines as Sphere writes settings.conf: the header kept (the July one where there is none) and no other comment;
     * a line that changes nothing to how the file reads left out (a key set again before anything reads it, a line
     * repeated); JAVA_ALTER left out where it is JAVA_EXEC again; every key Sphere knows in the group of its data, the
     * groups in their order ([SYSTEM_PATH] and [GENERAL] first), each group's keys in its order; a path that repeats the
     * value of a key of the starting point written as that key ($GPP_DIR). The result reads exactly as the lines
     * given, with this environment and with none: where putting the keys in their groups would change that, they stay
     * in their sections, and where even that would, the lines come back as they were.
     */
    public static List<String> layout(List<String> lines, Map<String, String> env, OSValidator.Platform os) {
        final Cut given = cut(javaAlterOnce(lines, env, os));
        final List<String> header = given.header().isEmpty() ? HEADER : given.header();
        final Reads reads = reads(render(header, given.body(), 0), env, os);
        final List<Line> body = once(header, given.body(), reads, env, os);
        for (int mode = 2; mode >= 0; mode--) {
            final List<String> out = refer(render(header, body, mode), reads, env, os);
            if (reads(out, env, os).equals(reads)) {
                return out;
            }
        }
        return lines;
    }

    /** Without the lines setting JAVA_ALTER when it reads as JAVA_EXEC: an alternative that is the same Java is none. */
    private static List<String> javaAlterOnce(List<String> lines, Map<String, String> env, OSValidator.Platform os) {
        final Map<String, String> v = reads(lines, env, os).withEnv();
        final String exec = v.get("JAVA_EXEC");
        if (exec == null || exec.isBlank() || !exec.equals(v.get("JAVA_ALTER"))) {
            return lines;
        }
        final List<String> out = new ArrayList<>(lines);
        out.removeIf(l -> {
            final String[] a = assignment(l.strip());
            return a != null && a[0].equals("JAVA_ALTER");
        });
        return out;
    }

    /** The lines without those that change nothing to how the file reads; an export moves to the line that stays. */
    private static List<Line> once(List<String> header, List<Line> body, Reads reads, Map<String, String> env,
                                   OSValidator.Platform os) {
        List<Line> out = new ArrayList<>(body);
        int i = 0;
        while (i < out.size()) {
            final Line l = out.get(i);
            if (l.key() == null) {
                i++;
                continue;
            }
            final List<Line> without = new ArrayList<>(out);
            without.remove(i);
            if (reads(render(header, without, 0), env, os).equals(reads)) {
                out = without;
                continue;
            }
            if (isExported(l.text())) {
                for (int j = i; j < without.size(); j++) {
                    final Line next = without.get(j);
                    if (l.key().equals(next.key())) {
                        if (!isExported(next.text())) {
                            without.set(j, new Line(next.section(), next.key(), "export " + next.text()));
                            if (reads(render(header, without, 0), env, os).equals(reads)) {
                                out = without;
                                i--;
                            }
                        }
                        break;
                    }
                }
            }
            i++;
        }
        return out;
    }

    /**
     * A path written again where a key of the starting point ([SYSTEM_PATH], [GENERAL]) above already holds it, written
     * as that key: {@code CPP_COMPILER_PATH=$GPP_DIR}; a path inside a folder such a key names, as the key and the rest
     * ({@code $ROOT_DIR/tutorials}). Each change is kept only if the file reads the same with it.
     */
    private static List<String> refer(List<String> lines, Reads reads, Map<String, String> env, OSValidator.Platform os) {
        final List<String> out = new ArrayList<>(lines);
        final Map<String, String> sofar = new LinkedHashMap<>();
        final Map<String, String> starting = new LinkedHashMap<>();     // the starting point's paths, as read so far
        String section = "GLOBAL";
        for (int i = 0; i < out.size(); i++) {
            final String t = out.get(i).strip();
            if (t.isEmpty() || t.startsWith("#")) {
                continue;
            }
            if (isSectionLine(t)) {
                section = sectionName(t);
                continue;
            }
            final String[] a = assignment(t);
            if (a == null) {
                continue;
            }
            String value = shellValue(a[1], name -> lookup(name, sofar, env, os));
            if (isPathList(a[0])) {
                value = pathList(value, os);
            }
            if (isLiteralPath(a[1])) {
                final String as = asKey(a[0], value, starting);
                if (as != null) {
                    final List<String> trial = new ArrayList<>(out);
                    trial.set(i, (isExported(t) ? "export " : "") + a[0] + "=" + as);
                    if (reads(trial, env, os).equals(reads)) {
                        out.set(i, trial.get(i));
                    }
                }
            }
            sofar.put(a[0], value);
            if (STARTING_POINT.contains(section) && !value.isBlank()) {
                starting.put(a[0], value);
            } else {
                starting.remove(a[0]);
            }
        }
        return out;
    }

    /** A value written as it stands, and an absolute path: C:\x, C:/x, /x, \\server\x. */
    private static boolean isLiteralPath(String raw) {
        final String v = raw.strip();
        if (v.isEmpty() || v.indexOf('$') >= 0 || v.indexOf('"') >= 0 || v.indexOf('\'') >= 0 || v.indexOf('#') >= 0) {
            return false;
        }
        return v.matches("^[A-Za-z]:[\\\\/].*") || v.startsWith("/") || v.startsWith("\\\\");
    }

    /** $KEY for the key of the starting point holding this path, or $KEY and the rest for a folder holding it; else null. */
    private static String asKey(String key, String value, Map<String, String> starting) {
        for (Map.Entry<String, String> s : starting.entrySet()) {
            if (!s.getKey().equals(key) && s.getValue().equals(value)) {
                return "$" + s.getKey();
            }
        }
        for (Map.Entry<String, String> s : starting.entrySet()) {
            final String folder = s.getValue();
            if (s.getKey().equals(key) || !s.getKey().endsWith("_DIR") || value.length() <= folder.length() + 1
                    || !value.startsWith(folder) || "/\\".indexOf(value.charAt(folder.length())) < 0) {
                continue;
            }
            final String here = toNativePath(folder);
            if (here != null && new File(here).isDirectory()) {
                return "${" + s.getKey() + "}" + value.substring(folder.length());
            }
        }
        return null;
    }

    /**
     * A value as it goes into the file: an absolute path in a notation every system reading the file understands, or
     * null when it means nothing there -- a Linux path (/home/x, /usr/bin/x) in a file Windows reads, which a file on a
     * Windows drive is even when Sphere runs in WSL; a Windows path on Linux or macOS. Any other value is kept.
     */
    public static String writable(String value, OSValidator.Platform os, boolean windowsFile) {
        final String v = value.strip();
        final boolean drive = v.matches("^[A-Za-z]:([\\\\/].*)?$");
        if (!drive && !v.startsWith("/")) {
            return value;
        }
        return switch (os) {
            case WINDOWS -> drive ? value : toNativePath(v, OSValidator.Platform.WINDOWS);
            case WSL -> !windowsFile || drive ? value : toNativePath(v, OSValidator.Platform.WINDOWS);
            default -> drive ? null : value;
        };
    }

    /** A value as bash reads it back unchanged: quoted only where $, a quote, a comment or blanks at its ends would act. */
    static String quoted(String value) {
        final boolean plain = value.equals(value.strip()) && value.indexOf('$') < 0 && value.indexOf('"') < 0
            && value.indexOf('\'') < 0 && !value.startsWith("~") && !value.startsWith("#") && !value.matches(".*\\s#.*");
        if (plain) {
            return value;
        }
        if (value.indexOf('\'') < 0) {
            return "'" + value + "'";
        }
        return value.indexOf('"') < 0 && value.indexOf('$') < 0 ? "\"" + value + "\"" : value;
    }

    /**
     * The lines with a key set (a value of null takes out every line setting it), laid out as Sphere writes the file:
     * the last line setting the key takes the value, or a line is added in the group of its data. Null when the file
     * already reads so, or when the value means nothing on the system reading the file ({@link #writable}).
     */
    public static List<String> withValue(List<String> lines, String section, String key, String value,
                                         Map<String, String> env, OSValidator.Platform os, boolean windowsFile) {
        final String k = key.strip().toUpperCase(Locale.ROOT);
        final List<String> out = new ArrayList<>(lines.isEmpty() ? HEADER : lines);
        if (value == null) {
            if (!out.removeIf(l -> {
                final String[] a = assignment(l.strip());
                return a != null && a[0].equals(k);
            })) {
                return null;
            }
            final List<String> laid = layout(out, env, os);
            return laid.equals(lines) ? null : laid;
        }
        final String v = writable(value, os, windowsFile);
        if (v == null) {
            AppLogger.warn("settings.conf: " + k + "=" + value + " is not written, as it means nothing on "
                + (os == OSValidator.Platform.LINUX || os == OSValidator.Platform.MACOS ? "this system" : "Windows") + ".");
            return null;
        }
        if (v.equals(reads(out, env, os).withEnv().get(k))) {
            return null;
        }
        final String text = k + "=" + quoted(v);
        int last = -1;
        for (int i = 0; i < out.size(); i++) {
            final String[] a = assignment(out.get(i).strip());
            if (a != null && a[0].equals(k)) {
                last = i;
            }
        }
        if (last >= 0) {
            out.set(last, (isExported(out.get(last).strip()) ? "export " : "") + text);
        } else {
            String group = groupOf(k);
            if (group == null) {
                group = section != null && !section.isBlank() ? section.strip().toUpperCase(Locale.ROOT)
                    : k.endsWith("_DIR") ? "SYSTEM_PATH" : "GENERAL";
            }
            out.add("");
            out.add("[" + group + "]");
            out.add(text);
        }
        final List<String> laid = layout(out, env, os);
        return laid.equals(lines) ? null : laid;
    }

    /** settings.conf's text: its lines, its line ending, whether it starts with a byte order mark. */
    private record Text(List<String> lines, String newline, boolean bom) {
    }

    private static Text readText(Path file) throws IOException {
        // Bytes that are no UTF-8 (a file saved as ANSI on Windows) read as U+FFFD instead of stopping the reading
        String s = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
        final boolean bom = s.startsWith("\uFEFF");
        if (bom) {
            s = s.substring(1);
        }
        return new Text(new ArrayList<>(s.lines().toList()), s.contains("\r\n") ? "\r\n" : "\n", bom);
    }

    /** The file replaced in one move: a reader never finds it half written. */
    private static void writeText(Path file, List<String> lines, String newline, boolean bom, boolean create)
            throws IOException {
        final Path folder = file.toAbsolutePath().getParent();
        final Path scratch = Files.createTempFile(folder, ".settings-", ".tmp");
        try {
            Files.writeString(scratch, (bom ? "\uFEFF" : "") + String.join(newline, lines) + newline, StandardCharsets.UTF_8);
            if (create) {
                Files.move(scratch, file);                  // FileAlreadyExistsException: another start wrote it first
            } else {
                try {
                    Files.move(scratch, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                } catch (AtomicMoveNotSupportedException notAtomic) {
                    Files.move(scratch, file, StandardCopyOption.REPLACE_EXISTING);
                }
            }
        } finally {
            Files.deleteIfExists(scratch);
        }
    }

    /** True for settings.conf on a Windows drive (or on Windows): Windows reads it, whatever system writes it. */
    private static boolean windowsFile(Path file) {
        final OSValidator.Platform os = OSValidator.current();
        if (os != OSValidator.Platform.WSL) {
            return os == OSValidator.Platform.WINDOWS;
        }
        final String at = file.toAbsolutePath().normalize().toString();
        return at.matches("^" + java.util.regex.Pattern.quote(OSValidator.wslMountRoot()) + "/[A-Za-z](/.*)?$");
    }

    /** One change written into settings.conf as it is on disk now (the user may have edited it since it was read). */
    private void change(String section, String key, String value) {
        if (key == null || !isName(key.strip())) {
            return;
        }
        final Path file = Path.of(CONFIG_FILENAME);
        synchronized (FILE_LOCK) {
            try {
                final boolean exists = Files.isRegularFile(file);
                final Text now = exists ? readText(file) : new Text(List.of(), "\n", false);
                final List<String> changed = withValue(now.lines(), section, key, value, System.getenv(),
                    OSValidator.current(), windowsFile(file));
                if (changed != null) {
                    writeText(file, changed, now.newline(), now.bom(), !exists);
                }
            } catch (IOException | UncheckedIOException e) {
                AppLogger.warn("settings.conf: " + key.strip().toUpperCase(Locale.ROOT) + " could not be written ("
                    + e.getMessage() + ").");
            }
        }
        loadSettings();
    }

    /** Sets a key in settings.conf, in the group of its data (the section given, for a key Sphere does not know). */
    public synchronized void setProperty(String section, String key, String value) {
        change(section, key, value);
    }

    public synchronized void setProperty(String key, String value) {
        change(null, key, value);
    }

    /** As setProperty: where a key goes is the group of its data, in the group's order. */
    public synchronized void setPropertyAfter(String section, String afterKey, String key, String value) {
        change(section, key, value);
    }

    /** Nothing: settings.conf holds no comment but its header, and a key absent is looked for. */
    public synchronized void declarePlaceholder(String section, String afterKey, String key) {
    }

    /** Takes out every line setting the key. */
    public synchronized void removeProperty(String section, String key) {
        change(section, key, null);
    }

    /** settings.conf laid out ({@link #layout}), when it is not already, and read again. */
    public synchronized void saveSettings() {
        tidy();
        loadSettings();
    }

    public void save() {
        saveSettings();
    }

    /**
     * settings.conf laid out at the start, before anything reads it: each key in the group of its data, set once, no
     * comment but the header. Nothing is written when it already is, or when it is not there.
     *
     * @return whether the file was rewritten
     */
    public static boolean tidy() {
        final Path file = Path.of(CONFIG_FILENAME);
        synchronized (FILE_LOCK) {
            if (!Files.isRegularFile(file)) {
                return false;
            }
            try {
                final Text now = readText(file);
                final List<String> laid = layout(now.lines(), System.getenv(), OSValidator.current());
                if (laid.equals(now.lines())) {
                    return false;
                }
                writeText(file, laid, now.newline(), now.bom(), false);
                return true;
            } catch (IOException | UncheckedIOException e) {
                AppLogger.warn("settings.conf could not be laid out (" + e.getMessage() + ").");
                return false;
            }
        }
    }

    /**
     * Writes settings.conf where there is none, with what Sphere found on this machine: the header, then each key in
     * the group of its data ([SYSTEM_PATH] and [GENERAL] first), laid out as Sphere writes the file. A value meaning
     * nothing on the system reading the file is left out; an empty value is written empty (the backend switched off).
     *
     * @return whether the file was written (false when one is already there)
     */
    public static boolean createFile(Map<String, String> found) {
        final Path file = Path.of(CONFIG_FILENAME);
        final boolean windows = windowsFile(file);
        final List<String> lines = new ArrayList<>(HEADER);
        found.forEach((key, value) -> {
            final String k = key.strip().toUpperCase(Locale.ROOT);
            final String v = value == null ? null : writable(value, OSValidator.current(), windows);
            if (v != null && isName(k)) {
                final String group = groupOf(k);
                lines.add("[" + (group != null ? group : k.endsWith("_DIR") ? "SYSTEM_PATH" : "GENERAL") + "]");
                lines.add(k + "=" + quoted(v));
            }
        });
        synchronized (FILE_LOCK) {
            if (Files.exists(file)) {
                return false;
            }
            try {
                writeText(file, layout(lines, System.getenv(), OSValidator.current()), "\n", false, true);
                return true;
            } catch (FileAlreadyExistsException exists) {
                return false;
            } catch (IOException | UncheckedIOException e) {
                AppLogger.error("Could not write " + CONFIG_FILENAME + " (" + e.getMessage() + ").");
                return false;
            }
        }
    }

    // -------------------------------------------------------------------------
    // PATH RESOLUTION
    // -------------------------------------------------------------------------

    /**
     * Resolves and normalizes explicit executable paths, validating file or directory presence.
     * Stays completely isolated from the global system environment PATH to maintain strict 
     * user configuration priority. Accommodates virtualized runtime mount points and specialized 
     * Windows/Unix directory structures.
     */
    public String resolvePath(String key, String executableName) {
        return resolvePath(key, executableName, null);
    }

    /** Probe form: silent, and records why it failed for the caller to report. */
    public String resolvePath(String key, String executableName, StringBuilder reason) {
        String raw = getProperty(key);
        if (raw == null || raw.isBlank()) return null;
        // A path with spaces is often written in quotes, as a shell wants it.
        // The quotes are not part of it, and on Windows a quote is not even a
        // character a path may hold: Paths.get threw, and the backend that
        // asked (Python, C++, Julia...) failed to start over a quoting habit.
        raw = raw.trim();
        if (raw.length() > 1 && ((raw.startsWith("\"") && raw.endsWith("\""))
                                 || (raw.startsWith("'") && raw.endsWith("'")))) {
            raw = raw.substring(1, raw.length() - 1).trim();
        }
        // A null name used to reach toLowerCase() below and throw, which the outer
        // catch reported as an invalid path: the caller never learned why.
        if (executableName == null) {
            java.io.File direct = new java.io.File(raw.trim());
            return direct.isFile() ? direct.getAbsolutePath() : null;
        }

        // 1. Translate into this platform's notation. normalizeCrossPlatformPath
        // rewrote everything toward Windows whatever the host, so a valid
        // /mnt/c path under WSL came out as C:/ and was then discarded.
        String native_ = toNativePath(raw);
        if (native_ == null) {
            note(reason, "the declared path has no meaning on this system");
            return null;
        }
        String unreachable = wslReachability(native_);
        if (unreachable != null) {
            note(reason, unreachable);
            return null;
        }
        raw = native_;

        // 2. Uniformly resolve system-specific file separator boundaries
        String localized = raw.replace("/", File.separator).replace("\\", File.separator);
        // Outside the try below, a character no path may hold (< > | * ?) threw
        // out of here and took down the backend being built, instead of being
        // reported as the unusable setting it is.
        final Path p;
        try {
            p = Paths.get(localized).normalize();
        } catch (java.nio.file.InvalidPathException notAPath) {
            note(reason, "the declared path is not a valid path here (" + notAPath.getReason() + ")");
            if (reason == null) {
                // The probe form stays silent; its caller reports the reason.
                AppLogger.warn("settings.conf: " + key + " is not a usable path: " + raw);
            }
            return null;
        }
        File f = p.toFile();

        try {
            // Safely check if the target path is a known directory
            boolean isDir = f.exists() && f.isDirectory();

            if (!isDir) {
                // Tier 1: Match against standard filesystem tracking if accessible
                if (f.exists() && matchesExecutable(p, executableName)) {
                    checkIfSymlink(p);
                    return p.toAbsolutePath().toString();
                }

                // Tier 2: Resilient suffix match fallback
                // Bypasses Java NIO/IO false-negatives on virtual reparse mounts
                if (p.getFileName() != null) {
                    String disk = p.getFileName().toString().toLowerCase();
                    String base = executableName.toLowerCase().replace(".exe", "");
                    
                    // Windows adaptation: Strip trailing execution extensions
                    if (System.getProperty("os.name").toLowerCase().contains("win") && disk.endsWith(".exe")) {
                        disk = disk.substring(0, disk.length() - 4);
                    }
                    
                    // Validates base combinations flawlessly
                    if (disk.matches("^" + java.util.regex.Pattern.quote(base) + "([0-9]|\\.|\\-)*$")) {
                        return p.toAbsolutePath().toString();
                    }
                }

                note(reason, "the declared path does not lead to " + executableName);
                return null;
            }

            // Case 2: The path explicitly tracks a container directory holding the binary
            Path match = findExecutableInDirectory(p, executableName);
            if (match != null) {
                checkIfSymlink(match);
                return match.toAbsolutePath().toString();
            }
            note(reason, "the declared directory contains no " + executableName);

        } catch (Exception e) {
            note(reason, "the declared path could not be read");
        }

        return null;
    }

    private static void note(StringBuilder sink, String text) {
        if (sink != null && sink.length() == 0) {
            sink.append(text);
        }
    }


    private boolean matchesExecutable(Path file, String exeName) {
        if (file.getFileName() == null) return false;

        String disk = file.getFileName().toString().toLowerCase();
        String target = exeName.toLowerCase();

        boolean isWin = System.getProperty("os.name").toLowerCase().contains("win");

        if (isWin) {
            String[] ext = {".exe", ".cmd", ".bat", ".com"};
            for (String e : ext) {
                if (disk.endsWith(e)) disk = disk.substring(0, disk.length() - e.length());
                if (target.endsWith(e)) target = target.substring(0, target.length() - e.length());
            }
            return disk.equals(target);
        }

        if (disk.equals(target)) return true;

        String safe = java.util.regex.Pattern.quote(target);
        return disk.matches("^" + safe + "([0-9]|\\.|\\-)*$");
    }

    private Path findExecutableInDirectory(Path dir, String exeName) throws IOException {
        try (var stream = Files.list(dir)) {
            return stream
                    .filter(f -> (Files.isRegularFile(f) || Files.isSymbolicLink(f)) && matchesExecutable(f, exeName))
                    .findFirst()
                    .orElse(null);
        }
    }

    private void checkIfSymlink(Path p) {
        if (Files.isSymbolicLink(p)) {
            try {
                Files.readSymbolicLink(p);
            } catch (IOException ignored) {}
        }
    }

    public String getConfigFilePath() {
        return CONFIG_FILENAME;
    }
}
