package com.sphere.core.bridge;

import com.sphere.core.rootbackend.RootBackend;
import com.sphere.core.rootbackend.RootBridgeCompiler;
import com.sphere.core.rootbackend.RootUserCompiler;
import com.sphere.utils.AppLogger;
import com.sphere.utils.OSValidator;
import com.sphere.utils.SettingsManager;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Sphere's exporters of what ROOT draws (sphere_view.hpp, sphere_view3d.hpp), given to a ROOT session ready to run.
 *
 * ROOT's interpreter takes ten seconds or more to compile one from its header, which the first canvas of a session
 * waited for. So the C++ compiler of this machine makes a library of it, once for the ROOT installed: a session loads it
 * in a twentieth of a second, and sphere_view_api.hpp tells it what is inside. The library is made in the background,
 * at the lowest priority, and nothing waits for it: a session that comes before it, or where there can be none,
 * compiles the header as it always did.
 */
public enum RootExporter {

    /** A canvas, an object, what the session holds: what Sphere asks its engine (SphereView). */
    VIEW("sphere_view", List.of("sphere_view.hpp"), List.of()),

    /** The same with what ROOT draws in space and its geometries: what a demo leaves (SphereView3D). */
    VIEW3D("sphere_view3d", List.of("sphere_view3d.hpp", "sphere_view.hpp"), List.of("-lGeom"));

    /** What a session is told of a library it has loaded. */
    private static final String DECLARATIONS = "sphere_view_api.hpp";

    private static final String SOURCE = "exporter.cpp";
    private static final String MADE = "exporter.so";
    private static final Path NICE = Path.of("/usr/bin/nice");
    private static final long COMPILE_SECONDS = 900L;
    private static final long GIVE_MS = 30_000L;

    /**
     * A library for this machine's ROOT.
     *
     * @param file    where it is once made; its name is a digest of all it is made from, so that a change of any of it
     *                makes another, and a ROOT never takes an old one for the new
     * @param root    the ROOT it is for, as gROOT->GetVersionInt() gives it
     * @param command what makes it, in a folder that holds the sources
     */
    private record Library(Path file, int root, List<String> command) {
    }

    /** Where there can be none: no ROOT, no compiler, or a ROOT this compiler cannot link with. */
    private static final Library NONE = new Library(null, 0, List.of());

    /** The libraries the compiler refused: not tried again before Sphere is started again. */
    private static final Set<Path> REFUSED = ConcurrentHashMap.newKeySet();

    private final String name;
    private final List<String> sources;
    private final List<String> links;
    private volatile Library known;

    RootExporter(String name, List<String> sources, List<String> links) {
        this.name = name;
        this.sources = sources;
        this.links = links;
    }

    /* ------------------------------------------------------------------ */
    /* A session                                                           */
    /* ------------------------------------------------------------------ */

    /**
     * The C++ expression that gives this exporter to the ROOT session running it, true once it has it. The session looks
     * for the library itself, at that moment, and checks that it is the ROOT the library is for; the header is what it
     * falls back on. Said again, it changes nothing; a session started anew is given the exporter by the same line.
     */
    public String line() throws IOException {
        final Path headers = Bridge.libraries();
        final Library library = library();
        final String whole = include(headers.resolve(sources.get(0)));
        if (library == NONE) return "gInterpreter->Declare(" + whole + ")";
        final String file = quoted(slash(library.file()));
        return "gInterpreter->Declare(gROOT->GetVersionInt() == " + library.root() + " && !gSystem->AccessPathName(" + file
            + ") && gSystem->Load(" + file + ") >= 0 ? " + include(headers.resolve(DECLARATIONS)) + " : " + whole + ")";
    }

    /**
     * Gives this exporter to Sphere's engine, which the next line may then call. Said as a statement: the engine answers an
     * expression with its value, and compiling what makes a text of it takes five times as long as the rest.
     */
    public void give(RootBackend engine) throws IOException {
        engine.executeClingAwait("if (" + line() + ") {}", GIVE_MS);
    }

    /**
     * Makes the library if it is not there yet, then gives the exporter to the engine (null: to none), all in the
     * background: the first canvas asked of the engine then comes as fast as the next ones. For an engine that starts,
     * and before other ROOTs are run: the compiler and the ROOT the library is for are looked for again here.
     */
    public void prepare(RootBackend engine) {
        known = null;
        final Thread t = new Thread(() -> {
            try {
                if (made() && engine != null) give(engine);
            } catch (IOException | RuntimeException failed) {
                AppLogger.debug(name + ".hpp was not prepared for ROOT: " + failed.getMessage());
            }
        }, "sphere-root-exporter");
        t.setDaemon(true);
        t.start();
    }

    /* ------------------------------------------------------------------ */
    /* The library                                                         */
    /* ------------------------------------------------------------------ */

    /** The library for the ROOT and the compiler settings.conf names, whether it is made or not. */
    private Library library() throws IOException {
        Library library = known;
        if (library == null) {
            library = find();
            known = library;
        }
        return library;
    }

    private Library find() throws IOException {
        // ROOT for Windows is Visual C++'s: a g++ there cannot link with it.
        if (OSValidator.isWindows()) return NONE;
        final SettingsManager settings = new SettingsManager();
        final RootUserCompiler tools = new RootUserCompiler(settings);
        final String compiler = tools.compiler();
        final String root = RootBridgeCompiler.rootExecutable(settings);
        if (compiler == null || root == null) return NONE;
        final int version = versionInt(Toolchain.askRoot(root).version());
        final List<String> flags = tools.rootFlags();
        if (version == 0 || flags.isEmpty()) return NONE;

        final List<String> command = new ArrayList<>(List.of(compiler, "-O1", "-w", "-shared", "-fPIC"));
        command.addAll(tools.standardFlags(compiler, flags, 0));
        command.addAll(List.of("-o", MADE, SOURCE));
        // Of ROOT's libraries only those it uses, and none missing: a session that lacks one ends at the call.
        if (OSValidator.isLinux()) command.add("-Wl,--as-needed,--no-undefined");
        command.addAll(Toolchain.splitStd(flags).rest());
        command.addAll(links);

        final List<String> madeFrom = new ArrayList<>(command);
        madeFrom.add(Toolchain.stamp(compiler));
        madeFrom.addAll(stamps(command));
        for (String source : sources) madeFrom.add(new String(Bridge.carried(source), StandardCharsets.UTF_8));
        final String digest = Bridge.digest(madeFrom.toArray(String[]::new)).substring(0, 12);
        // ROOT knows a library by its file name alone, so the digest is in it and not in a folder's.
        return new Library(Bridge.buildFolder().resolve(name + "-" + digest + ".so"), version, List.copyOf(command));
    }

    /** The size and date of every ROOT library a command names: a ROOT built again in the same place is another ROOT. */
    private static List<String> stamps(List<String> command) {
        final List<String> out = new ArrayList<>();
        for (String folder : command) {
            if (!folder.startsWith("-L")) continue;
            for (String link : command) {
                if (link.startsWith("-l")) out.add(Toolchain.stamp(folder.substring(2) + "/lib" + link.substring(2) + ".so"));
            }
        }
        return out;
    }

    private static final Pattern VERSION = Pattern.compile("(\\d+)\\D(\\d+)\\D(\\d+)");

    /** "6.41.01" and "6.32/02" as gROOT->GetVersionInt() counts them: 64101, 63202; 0 when not known. */
    private static int versionInt(String version) {
        final Matcher m = VERSION.matcher(version);
        return m.lookingAt() ? Integer.parseInt(m.group(1)) * 10_000 + Integer.parseInt(m.group(2)) * 100
            + Integer.parseInt(m.group(3)) : 0;
    }

    /** Whether the library is there, made now if it was not; one at a time, so that a second asking waits for the first. */
    private synchronized boolean made() throws IOException {
        final Library library = library();
        if (library == NONE || REFUSED.contains(library.file())) return false;
        if (Files.isRegularFile(library.file())) return true;
        AppLogger.info("Compiling " + sources.get(0) + " once for this ROOT, in the background: canvases then come at once.");
        final Path folder = Files.createTempDirectory("sphere-root-exporter");
        try {
            for (String source : sources) Files.write(folder.resolve(source), Bridge.carried(source));
            Files.writeString(folder.resolve(SOURCE), "#define SPHERE_VIEW_LIBRARY\n#include \"" + sources.get(0) + "\"\n",
                StandardCharsets.UTF_8);
            final List<String> command = new ArrayList<>();
            if (Files.isExecutable(NICE)) command.addAll(List.of(NICE.toString(), "-n", "19"));
            command.addAll(library.command());
            final Bridge.Outcome said = Bridge.run(command, folder, COMPILE_SECONDS, Bridge.parentOf(library.command().get(0)));
            if (!said.ok()) {
                REFUSED.add(library.file());
                AppLogger.warn(sources.get(0) + " did not compile for this ROOT, whose interpreter will do it, slower, for the"
                    + " first canvas of each session: " + reason(said.output()));
                return false;
            }
            // Put in place whole, under its name only then: a session never finds half a library.
            Files.createDirectories(library.file().getParent());
            final Path arriving = library.file().resolveSibling(library.file().getFileName() + "." + ProcessHandle.current().pid());
            Files.copy(folder.resolve(MADE), arriving, StandardCopyOption.REPLACE_EXISTING);
            Files.move(arriving, library.file(), StandardCopyOption.ATOMIC_MOVE);
            AppLogger.debug(library.file().getFileName() + " made in " + said.millis() / 1000 + " s.");
            return true;
        } finally {
            remove(folder);
        }
    }

    /** The first error a compiler gave, else the last thing it said. */
    private static String reason(String output) {
        final List<String> lines = output.lines().map(String::strip).filter(l -> !l.isEmpty()).toList();
        return lines.stream().filter(l -> l.contains("error")).findFirst()
            .orElse(lines.isEmpty() ? "the compiler said nothing" : lines.get(lines.size() - 1));
    }

    private static void remove(Path folder) {
        try (Stream<Path> files = Files.list(folder)) {
            for (Path file : files.toList()) Files.deleteIfExists(file);
            Files.deleteIfExists(folder);
        } catch (IOException left) {
            // In the system's temporary folder, which is emptied without us.
        }
    }

    /* ------------------------------------------------------------------ */
    /* C++                                                                 */
    /* ------------------------------------------------------------------ */

    private static String slash(Path path) {
        return path.toString().replace('\\', '/');
    }

    /** The literal of the directive that includes a header. */
    private static String include(Path header) {
        return quoted("#include " + quoted(slash(header)));
    }

    private static String quoted(String text) {
        return "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }
}
