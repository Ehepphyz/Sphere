package com.sphere.core.rootbackend;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * What a user pipeline declares about itself.
 *
 * A shared library dropped in includes/ used to be loaded and then forgotten:
 * its symbols reached the interpreter, but nothing in Sphere knew what was in
 * it. This is the missing declaration. One line describes the pipeline, and
 * that line lives in exactly two places that are written together -- a marker
 * comment at the top of the source, and the string the compiled library hands
 * back through sphere_pipeline_manifest(). The window reads the first, the
 * engine reads the second, and neither can drift from the source.
 */
public final class RootPipelineManifest {

    /** The shape of a pipeline, which decides its signature and where it plugs in. */
    public enum Kind {
        TRANSFORM("transform", "double", "a value computed per entry, for :root rdf define"),
        FILTER("filter", "bool", "a yes or no per entry, for :root rdf filter"),
        HISTOGRAM("histogram", "TH1D *", "a histogram built from a tree"),
        LIBRARY("library", "void", "plain functions, with no contract");

        public final String token;
        public final String returnType;
        public final String explanation;

        Kind(String token, String returnType, String explanation) {
            this.token = token;
            this.returnType = returnType;
            this.explanation = explanation;
        }

        public static Kind of(String token) {
            for (Kind kind : values()) {
                if (kind.token.equalsIgnoreCase(token)) {
                    return kind;
                }
            }
            return LIBRARY;
        }
    }

    /** One typed input of the entry point. */
    public record Input(String name, String type) {
        @Override
        public String toString() {
            return name + ":" + type;
        }
    }

    /** The C++ types the window offers, in the order a physicist reaches for them. */
    public static final String[] TYPES = {
        "double", "float", "int", "long", "unsigned int", "bool",
        "const char *", "ROOT::RVec<double>", "ROOT::RVec<float>", "ROOT::RVec<int>"
    };

    /**
     * The marker, and the version of the line that follows it.
     *
     * Version 1 carried six fields and one boolean for headers. Version 2 adds
     * the modules the pipeline needs, which the boolean could not express. A
     * source written by an earlier Sphere is still read, so raising the version
     * costs nothing to whoever already has pipelines on disk.
     */
    private static final String PREFIX = "// sphere-pipeline ";
    private static final int VERSION = com.sphere.Sphere.ROOT_PIPELINE_MANIFEST_VERSION;
    private static final String MARKER = PREFIX + VERSION + " :: ";
    private static final String SEPARATOR = " :: ";

    // ---- what the form collects ---------------------------------------------
    public String name = "";
    public String description = "";
    public Kind kind = Kind.TRANSFORM;
    public final List<Input> inputs = new ArrayList<>();

    /** True for the folder beside Sphere, false for the active project's own. */
    public boolean global = true;

    /** The parts of ROOT this pipeline needs, for the includes and the -l flags. */
    public final List<RootPipelineModules> modules = new ArrayList<>();

    public boolean threadSafe = true;
    public boolean openMp = false;
    public boolean optimize = true;
    public boolean nativeArch = false;
    public boolean generateTest = false;
    public boolean showInHelp = true;
    public String extraFlags = "";

    /** How hard the compiler optimizes when {@link #optimize} is on: O1, O2, O3 or Ofast. */
    public String level = "O3";
    /**
     * The least C++ standard the pipeline's own code needs (17, 20, 23, 26), or 0 when it needs nothing beyond ROOT's
     * own, which a build then uses exactly: ROOT's headers insist on the standard ROOT was built in. A newer one raises
     * the build to it (ROOT then warns that the two differ); an older one changes nothing, a compiler never being taken
     * back. A source written by an earlier Sphere, which says none, was written for C++20.
     */
    public int standard = 0;
    /** -Wall -Wextra: the compiler's own review, in the build log. */
    public boolean warnings = false;
    /** -g: symbols a debugger can stop on. */
    public boolean debug = false;
    /** -ffast-math: faster, and allowed to assume no NaN or infinity ever appears. */
    public boolean fastMath = false;

    /** Also callable on collections, one answer per object (RootPipelineExtras). */
    public boolean each = false;
    /** Also gives its uncertainty, as name_sigma(inputs..., errors...). */
    public boolean sigma = false;
    /** Keeps score of its calls, for :root pipeline report. */
    public boolean monitor = false;

    /**
     * Every build option of another manifest, in one place: copying them field
     * by field where a copy or a start needs them forgets the newest ones.
     */
    public void takeBuildOptions(RootPipelineManifest from) {
        threadSafe = from.threadSafe;
        openMp = from.openMp;
        optimize = from.optimize;
        level = from.level;
        standard = from.standard;
        warnings = from.warnings;
        debug = from.debug;
        fastMath = from.fastMath;
        nativeArch = from.nativeArch;
        showInHelp = from.showInHelp;
        extraFlags = from.extraFlags == null ? "" : from.extraFlags;
        each = from.each;
        sigma = from.sigma;
        monitor = from.monitor;
    }

    /** The optimization level the flags carry: O0 when optimize is off, else the level. */
    public String effectiveLevel() {
        if (!optimize) {
            return "O0";
        }
        return level == null || level.isBlank() || level.equals("O0") ? "O3" : level;
    }

    // -------------------------------------------------------------------------

    /** The entry point as it is written in C++. */
    public String signature() {
        return signatureNamed(name.isBlank() ? "pipeline" : name);
    }

    /**
     * The first line of the user's function, as the source writes it. A
     * monitored pipeline's own code is compiled under an inner name, and the
     * entry point the engine calls -- written by Sphere after it -- keeps the
     * score around it.
     */
    public String writtenSignature() {
        if (!RootPipelineExtras.monitored(this)) {
            return signature();
        }
        return "static " + signatureNamed(RootPipelineExtras.innerName(this));
    }

    private String signatureNamed(String function) {
        StringBuilder out = new StringBuilder();
        out.append(kind.returnType);
        if (!kind.returnType.endsWith("*")) {
            out.append(' ');
        }
        out.append(function).append('(');
        if (kind == Kind.HISTOGRAM) {
            out.append("TTree *tree");
            for (Input input : inputs) {
                out.append(", ").append(input.type()).append(' ').append(input.name());
            }
        } else {
            for (int i = 0; i < inputs.size(); i++) {
                if (i > 0) {
                    out.append(", ");
                }
                out.append(inputs.get(i).type()).append(' ').append(inputs.get(i).name());
            }
        }
        return out.append(')').toString();
    }

    /** The least standard the code needs, as a __cplusplus (202302 for C++23); 0 for ROOT's own. */
    public long need() {
        return standard <= 0 ? 0 : com.sphere.core.bridge.Toolchain.valueOfStd("c++" + standard);
    }

    /** What the standard option says, for the form and the console: "ROOT's own" or "C++23 at least". */
    public String standardText() {
        return standard <= 0 ? "ROOT's own" : "C++" + standard + " at least";
    }

    /**
     * The compiler flags the options ask for, on top of what the compiler already uses. The standard is not among
     * them: {@link RootUserCompiler} gives it, ROOT's own or the least {@link #need()} asks, for the compiler at hand.
     */
    public List<String> flags() {
        List<String> out = new ArrayList<>();
        out.add("-" + effectiveLevel());
        if (nativeArch) {
            out.add("-march=native");
        }
        if (openMp) {
            out.add("-fopenmp");
        }
        if (fastMath) {
            out.add("-ffast-math");
        }
        if (warnings) {
            out.add("-Wall");
            out.add("-Wextra");
        }
        if (debug) {
            out.add("-g");
        }
        // A module that is included must also be linked, or the library loads
        // and then fails on a symbol, which reads as a mystery from the engine.
        out.addAll(RootPipelineModules.linkFlagsOf(modules));
        if (extraFlags != null && !extraFlags.isBlank()) {
            for (String flag : extraFlags.trim().split("\\s+")) {
                out.add(flag);
            }
        }
        return out;
    }

    /** The short options word that travels in the marker line. */
    private String options() {
        StringBuilder out = new StringBuilder();
        if (threadSafe) { out.append("threadsafe,"); }
        if (openMp)     { out.append("openmp,"); }
        // O3 as before; another level is its own word, which an older Sphere
        // reads as no optimization rather than as something it does not know.
        if (optimize)   { out.append(effectiveLevel()).append(','); }
        if (nativeArch) { out.append("native,"); }
        if (showInHelp) { out.append("help,"); }
        // ROOT's own is a word of its own: a source that says no standard was written by an earlier Sphere, for C++20.
        // An earlier Sphere reads either word as its default, C++20.
        out.append(standard <= 0 ? "stdroot" : "std" + standard).append(',');
        if (warnings)   { out.append("warn,"); }
        if (debug)      { out.append("debug,"); }
        if (fastMath)   { out.append("fastmath,"); }
        if (each)       { out.append("each,"); }
        if (sigma)      { out.append("sigma,"); }
        if (monitor)    { out.append("monitor,"); }
        return out.length() == 0 ? "-" : out.substring(0, out.length() - 1);
    }

    /**
     * The one line that describes this pipeline.
     *
     * Written twice into the source -- as a comment the window reads back, and
     * inside the function the engine calls -- so a build cannot produce a
     * library that describes something other than its own source.
     */
    public String encode() {
        StringBuilder args = new StringBuilder();
        for (int i = 0; i < inputs.size(); i++) {
            if (i > 0) {
                args.append(',');
            }
            args.append(inputs.get(i));
        }
        return name + SEPARATOR
             + kind.token + SEPARATOR
             + kind.returnType + SEPARATOR
             + (args.length() == 0 ? "-" : args) + SEPARATOR
             + options() + SEPARATOR
             + RootPipelineModules.encode(modules) + SEPARATOR
             + (description == null ? "" : description.replace(SEPARATOR, " "));
    }

    /** The marker comment, as it is written at the top of the source. */
    public String markerLine() {
        return MARKER + encode();
    }

    /**
     * The C symbol the library exports its manifest under.
     *
     * The pipeline's own name is part of it. A single shared name would be
     * resolved by the loader to whichever library came first, so every pipeline
     * after the first would describe itself with its neighbor's line.
     */
    public String exportName() {
        return exportName(name);
    }

    /** The same symbol, from a name alone, for a library read without its source. */
    public static String exportName(String pipelineName) {
        return "sphere_pipeline_" + (pipelineName == null ? "" : pipelineName) + "_manifest";
    }

    /** Reads back what encode() wrote. Null when the line is not one of ours. */
    public static RootPipelineManifest decode(String line) {
        if (line == null) {
            return null;
        }
        String body = line.trim();
        // The version decides where the description sits, so it is read first.
        int version = VERSION;
        if (body.startsWith(PREFIX)) {
            final int at = body.indexOf(SEPARATOR, PREFIX.length());
            if (at < 0) {
                return null;
            }
            try {
                version = Integer.parseInt(body.substring(PREFIX.length(), at).trim());
            } catch (NumberFormatException notAVersion) {
                return null;
            }
            body = body.substring(at + SEPARATOR.length());
        }
        String[] part = body.split(SEPARATOR, -1);
        if (part.length < 5) {
            return null;
        }
        RootPipelineManifest manifest = new RootPipelineManifest();
        manifest.name = part[0].trim();
        manifest.kind = Kind.of(part[1].trim());
        // part[2] is the return type, which the kind already fixes
        if (!"-".equals(part[3].trim()) && !part[3].isBlank()) {
            for (String one : part[3].split(",")) {
                // The first colon, not the last: an input name is an identifier
                // and holds none, while a type such as ROOT::RVec<double> does.
                final int at = one.indexOf(':');
                if (at > 0) {
                    manifest.inputs.add(
                        new Input(one.substring(0, at).trim(), one.substring(at + 1).trim()));
                }
            }
        }
        final String options = part[4].trim().toLowerCase(Locale.ROOT);
        manifest.threadSafe = options.contains("threadsafe");
        manifest.openMp = options.contains("openmp");
        manifest.optimize = options.contains("o3");
        manifest.nativeArch = options.contains("native");
        manifest.showInHelp = options.contains("help");
        // The words added later are read one by one, not as substrings.
        final java.util.Set<String> words = new java.util.HashSet<>(List.of(options.split(",")));
        for (String level : new String[]{"o1", "o2", "o3", "ofast"}) {
            if (words.contains(level)) {
                manifest.optimize = true;
                manifest.level = level.equals("ofast") ? "Ofast" : level.toUpperCase(Locale.ROOT);
            }
        }
        // No word: a source of an earlier Sphere, which built every pipeline as C++20.
        manifest.standard = 20;
        if (words.contains("stdroot")) {
            manifest.standard = 0;
        }
        for (int year : new int[]{11, 14, 17, 20, 23, 26, 29}) {
            if (words.contains("std" + year)) {
                manifest.standard = year;
            }
        }
        manifest.warnings = words.contains("warn");
        manifest.debug = words.contains("debug");
        manifest.fastMath = words.contains("fastmath");
        manifest.each = words.contains("each");
        manifest.sigma = words.contains("sigma");
        manifest.monitor = words.contains("monitor");

        if (version >= 2) {
            manifest.modules.addAll(
                RootPipelineModules.decode(part.length > 5 ? part[5] : ""));
            manifest.description = part.length > 6 ? part[6].trim() : "";
        } else {
            // Version 1 said "ROOT headers" and "rvec". Those become the two
            // modules that stood behind them, so an old source keeps building.
            manifest.modules.add(RootPipelineModules.MATH);
            if (options.contains("rvec")) {
                manifest.modules.add(RootPipelineModules.VECTORS);
            }
            if (manifest.kind == Kind.HISTOGRAM) {
                manifest.modules.add(RootPipelineModules.TREE);
                manifest.modules.add(RootPipelineModules.HIST);
            }
            manifest.description = part.length > 5 ? part[5].trim() : "";
        }
        return manifest;
    }

    /**
     * The manifest a source carries, or null when it carries none.
     *
     * Only the first few lines are read: a source that is not a Sphere pipeline
     * should cost nothing to reject.
     */
    public static RootPipelineManifest fromSource(Path source) {
        if (source == null || !Files.isRegularFile(source)) {
            return null;
        }
        try {
            return fromText(Files.readString(source, StandardCharsets.UTF_8));
        } catch (IOException | RuntimeException unreadable) {
            return null;
        }
    }

    /** The same, from the text of a source rather than its file. */
    public static RootPipelineManifest fromText(String source) {
        if (source == null) {
            return null;
        }
        for (String line : source.lines().limit(20).toList()) {
            // The prefix, not the whole marker: a source written by an
            // earlier Sphere carries an earlier version number, and decode
            // reads it, so it must still be recognized here.
            if (line.startsWith(PREFIX)) {
                return decode(line);
            }
        }
        return null;
    }

    /** C++ keywords and alternative tokens: never a name. */
    private static final java.util.Set<String> KEYWORDS = java.util.Set.of(
        "alignas", "alignof", "and", "and_eq", "asm", "auto", "bitand", "bitor", "bool", "break",
        "case", "catch", "char", "char8_t", "char16_t", "char32_t", "class", "compl", "concept",
        "const", "consteval", "constexpr", "constinit", "const_cast", "continue", "co_await",
        "co_return", "co_yield", "decltype", "default", "delete", "do", "double", "dynamic_cast",
        "else", "enum", "explicit", "export", "extern", "false", "float", "for", "friend", "goto",
        "if", "inline", "int", "long", "mutable", "namespace", "new", "noexcept", "not", "not_eq",
        "nullptr", "operator", "or", "or_eq", "private", "protected", "public", "register",
        "reinterpret_cast", "requires", "return", "short", "signed", "sizeof", "static",
        "static_assert", "static_cast", "struct", "switch", "template", "this", "thread_local",
        "throw", "true", "try", "typedef", "typeid", "typename", "union", "unsigned", "using",
        "virtual", "void", "volatile", "wchar_t", "while", "xor", "xor_eq");

    /**
     * Names the C library already gives a function at global scope. A pipeline
     * called sqrt taking one double does not even fail to compile: it becomes a
     * definition of the C function itself, and once loaded it would stand in
     * for libm's sqrt in the whole engine. ROOT's own namespaces and main too.
     */
    private static final java.util.Set<String> TAKEN = java.util.Set.of(
        "abs", "fabs", "labs", "sqrt", "cbrt", "exp", "exp2", "expm1", "log", "log2", "log10",
        "log1p", "logb", "pow", "sin", "cos", "tan", "asin", "acos", "atan", "atan2", "sinh",
        "cosh", "tanh", "asinh", "acosh", "atanh", "erf", "erfc", "tgamma", "lgamma", "ceil",
        "floor", "round", "lround", "trunc", "rint", "nearbyint", "fmod", "remainder", "hypot",
        "fmin", "fmax", "fdim", "fma", "copysign", "nan", "ldexp", "frexp", "modf", "scalbn",
        "ilogb", "isnan", "isinf", "isfinite", "signbit", "main", "exit", "abort", "printf",
        "rand", "srand", "time", "clock", "malloc", "free", "atof", "atoi", "strtod", "strlen",
        "memcpy", "memset", "TMath", "ROOT", "std");

    /** Why a name cannot be a pipeline's, or null when it can. */
    static String unusable(String candidate) {
        if (KEYWORDS.contains(candidate)) {
            return "'" + candidate + "' is a C++ keyword.";
        }
        if (TAKEN.contains(candidate)) {
            return "'" + candidate + "' is already taken by the C library or ROOT: a pipeline of that"
                + " name would collide with it, or silently replace it in the whole engine.";
        }
        for (String own : new String[]{"sphere_pipeline_", "sphere_inner_", "sphere_monitor_", "sphere_forge"}) {
            if (candidate.startsWith(own)) {
                return "Names starting with " + own + " are Sphere's own.";
            }
        }
        return null;
    }

    /** Why this manifest cannot be built yet, or null when it can. */
    public String validate(List<String> takenNames) {
        if (name == null || name.isBlank()) {
            return "The pipeline needs a name.";
        }
        if (!name.matches("[A-Za-z_][A-Za-z0-9_]*")) {
            return "'" + name + "' is not a C++ identifier.";
        }
        final String unusable = unusable(name);
        if (unusable != null) {
            return unusable;
        }
        if (takenNames != null) {
            for (String taken : takenNames) {
                if (taken.equalsIgnoreCase(name)) {
                    return "A pipeline called '" + name + "' already exists.";
                }
                // What the extras add would be declared over that pipeline.
                for (String added : RootPipelineExtras.namesAdded(this)) {
                    if (taken.equals(added)) {
                        return "A pipeline called '" + added + "' already exists, and the extras of '" + name
                            + "' would declare a function of that name: rename one of them.";
                    }
                }
            }
        }
        final List<String> seen = new ArrayList<>();
        for (Input input : inputs) {
            if (input.name() == null || !input.name().matches("[A-Za-z_][A-Za-z0-9_]*")) {
                return "'" + input.name() + "' is not a valid input name.";
            }
            if (KEYWORDS.contains(input.name())) {
                return "The input '" + input.name() + "' is a C++ keyword; call it something else.";
            }
            if (seen.contains(input.name())) {
                return "Two inputs are both called '" + input.name() + "'.";
            }
            seen.add(input.name());
        }
        if (kind != Kind.HISTOGRAM && kind != Kind.LIBRARY && inputs.isEmpty()) {
            return "A " + kind.token + " needs at least one input.";
        }
        return null;
    }

    /** The file this pipeline is written to, inside a layer's includes/. */
    public Path sourceIn(Path layerRoot) {
        return layerRoot.resolve(RootUserPipeline.INCLUDES_DIR).resolve(name + ".cpp");
    }

    /** A copy, so the window can edit without touching what is on disk. */
    public RootPipelineManifest copy() {
        RootPipelineManifest other = decode(encode());
        if (other == null) {
            other = new RootPipelineManifest();
        }
        other.global = global;
        other.generateTest = generateTest;
        other.extraFlags = extraFlags;
        return other;
    }
}
