package com.sphere.core.cpp;

import com.sphere.core.commands.components.editor.LanguageSpec;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * How far the project of a C or C++ file goes: the folder whose files may use the same symbols, and what tells clangd
 * how they are compiled.
 *
 * With a compile_commands.json, found as clangd finds it (above the file, or in a build/ there), it is the folder that
 * holds it. Without one it is the folder of the build files or of the repository above the file, else the file's own
 * folder and no other: nothing says there that the folders around it belong together.
 *
 * @param folder     the top of the project
 * @param deep       whether the folders under it belong to it
 * @param database   its compile_commands.json, or null
 * @param smallDrive the database writes "d:" for drive D:, and clangd takes two spellings of a file for two files
 */
public record ClangdProject(Path folder, boolean deep, Path database, boolean smallDrive) {

    private static final String DATABASE = "compile_commands.json";
    private static final List<String> BUILD_FILES = List.of("CMakeLists.txt", "Makefile");
    private static final List<String> TOPS = List.of(".clangd", "compile_flags.txt", ".git");
    /** Parts of headers that the editor does not take for C++ by their names. */
    private static final Set<String> PARTS = Set.of("icc", "inl", "tcc", "txx", "inc", "cuh");
    private static final Pattern DRIVE = Pattern.compile("\"(?:directory|file)\"\\s*:\\s*\"([A-Za-z]):");

    /** The most entries looked at under a folder, so that a rename at the top of a disk does not read all of it. */
    private static final int MOST_ENTRIES = 50_000;

    /**
     * @param declared the folder of compile_commands.json clangd was started with, or null when it looks for one itself
     */
    static ClangdProject of(Path file, Path declared) {
        final Path home = file.toAbsolutePath().normalize().getParent();
        if (declared == null) {
            for (Path up = home; up != null; up = up.getParent()) {
                for (String place : List.of(DATABASE, "build/" + DATABASE)) {
                    if (Files.isRegularFile(up.resolve(place))) {
                        return new ClangdProject(up, true, up.resolve(place), smallDrive(up.resolve(place)));
                    }
                }
            }
        }
        final Path given = declared == null ? null : declared.toAbsolutePath().normalize();
        final Path database = given != null && Files.isRegularFile(given.resolve(DATABASE)) ? given.resolve(DATABASE) : null;
        Path top = marked(home);
        if (top == null && database != null) {
            top = shared(home, given);
        }
        return new ClangdProject(top == null ? home : top, top != null, database, database != null && smallDrive(database));
    }

    /** The folder of the build files or of the repository above a file: the highest of a chain of build files. */
    private static Path marked(Path home) {
        for (Path up = home; up != null; up = up.getParent()) {
            if (holdsOne(up, BUILD_FILES)) {
                Path top = up;
                while (top.getParent() != null && holdsOne(top.getParent(), BUILD_FILES)) {
                    top = top.getParent();
                }
                return top;
            }
            if (holdsOne(up, TOPS)) {
                return up;
            }
        }
        return null;
    }

    private static boolean holdsOne(Path folder, List<String> names) {
        for (String name : names) {
            if (Files.exists(folder.resolve(name))) {
                return true;
            }
        }
        return false;
    }

    /** The deepest folder above both, or null when only a whole disk is. */
    private static Path shared(Path a, Path b) {
        for (Path up = a; up != null && up.getNameCount() > 0; up = up.getParent()) {
            if (b.startsWith(up)) {
                return up;
            }
        }
        return null;
    }

    private static boolean smallDrive(Path database) {
        try (var in = Files.newInputStream(database)) {
            final Matcher first = DRIVE.matcher(new String(in.readNBytes(1 << 16), StandardCharsets.UTF_8));
            return first.find() && Character.isLowerCase(first.group(1).charAt(0));
        } catch (IOException unreadable) {
            return false;                                       // clangd will not read it either
        }
    }

    /** Whether a file is C or C++ by its name. */
    public static boolean isSource(Path file) {
        final String name = file.getFileName().toString();
        return LanguageSpec.forFile(file.toFile()) == LanguageSpec.CPP || PARTS.contains(name.substring(name.lastIndexOf('.') + 1));
    }

    /** Those of the files the database does not name: clangd's index knows them only if another file includes them. */
    List<Path> unlisted(List<Path> files) throws IOException {
        final String listed = Files.readString(database, StandardCharsets.ISO_8859_1);
        final List<Path> out = new ArrayList<>();
        for (Path file : files) {
            final String name = new String(file.getFileName().toString().getBytes(StandardCharsets.UTF_8), StandardCharsets.ISO_8859_1);
            if (!listed.contains(name)) {
                out.add(file);
            }
        }
        return out;
    }

    /** One name for a file however it is reached (case, links, short names), to know it again. */
    static Path key(Path file) {
        try {
            return file.toRealPath();
        } catch (IOException missing) {
            return file.toAbsolutePath().normalize();
        }
    }

    boolean contains(Path key) {
        return deep ? key.startsWith(key(folder)) : key(folder).equals(key.getParent());
    }

    /** The file by the drive letter the database writes. */
    Path spelled(Path file) {
        final String name = file.toAbsolutePath().toString();
        if (!smallDrive || name.length() < 2 || name.charAt(1) != ':') {
            return file.toAbsolutePath();
        }
        return Path.of(Character.toLowerCase(name.charAt(0)) + name.substring(1));
    }

    /** How a file is named to the user: from the top of the project when it is in it. */
    String named(Path file) {
        final Path key = key(file);
        final Path top = key(folder);
        return key.startsWith(top) ? top.relativize(key).toString() : file.toString();
    }

    /**
     * Shows every C and C++ file of the project, but for hidden folders.
     *
     * @return false when it holds too many files for all of them to be looked at
     */
    boolean forEachSource(BiConsumer<Path, BasicFileAttributes> look) throws IOException {
        final int[] seen = {0};
        Files.walkFileTree(folder, Set.of(), deep ? Integer.MAX_VALUE : 1, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attributes) {
                final boolean hidden = !dir.equals(folder) && dir.getFileName().toString().startsWith(".");
                return hidden ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
                if (++seen[0] > MOST_ENTRIES) {
                    return FileVisitResult.TERMINATE;
                }
                if (attributes.isRegularFile() && isSource(file)) {
                    look.accept(file, attributes);
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException closedToUs) {
                return FileVisitResult.CONTINUE;
            }
        });
        return seen[0] <= MOST_ENTRIES;
    }
}
