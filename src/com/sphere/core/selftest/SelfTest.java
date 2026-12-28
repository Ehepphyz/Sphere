package com.sphere.core.selftest;

import com.sphere.core.commands.components.editor.EditorFileIO;
import com.sphere.core.commands.components.vault.VaultRunner;
import com.sphere.core.commands.components.workspace.MinimalJson;
import com.sphere.core.commandrouterincludes.Tokenizer;
import com.sphere.core.geant4.Expr;
import com.sphere.core.telemetry.RunLog;
import com.sphere.core.telemetry.RunRecord;
import com.sphere.utils.AppLogger;
import com.sphere.utils.OSValidator;
import com.sphere.utils.SettingsManager;

import java.io.File;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.function.Supplier;

/**
 * Sphere held to itself where no C++ is there to hold it: the console's tokenizer, the editor's files, the reading
 * of settings.conf (as bash reads a .bashrc), the telemetry file, the workspace's JSON and the Geant4 expressions. The
 * physics has its validations against the libraries (':clhep validate', ':fjco validate', ':minuit2 validate'...);
 * what these checks guard had none, and each of them once lost or changed what the user wrote: a quoted Windows path
 * lost its backslashes, a UTF-16 file opened as noise, settings.conf was rewritten at a start, a reopened telemetry
 * file turned C:\tools into a tab. Nothing outside a temporary folder is read or written.
 *
 * <pre>
 *   :selftest
 *   java -cp Sphere.jar com.sphere.core.selftest.SelfTest      (exits 0 only when every check holds)
 * </pre>
 */
public final class SelfTest {

    private SelfTest() {
    }

    /** One check: what it holds, whether it held, and the first thing that did not. */
    public record Check(String name, boolean passed, String detail, double millis) {
    }

    /** Thrown inside a check: the first thing that did not hold. */
    private static final class Broken extends RuntimeException {
        private static final long serialVersionUID = 1L;

        Broken(String what) {
            super(what);
        }
    }

    private static void hold(boolean condition, Supplier<String> what) {
        if (!condition) {
            throw new Broken(what.get());
        }
    }

    private static void same(Object got, Object want, String what) {
        hold(java.util.Objects.equals(got, want), () -> what + ": " + show(got) + ", expected " + show(want));
    }

    private static String show(Object o) {
        return o == null ? "null" : o.toString().replace("\t", "\\t").replace("\n", "\\n").replace("\r", "\\r");
    }

    /** Every check, in order; none throws. */
    public static List<Check> run() {
        final Map<String, Runnable> checks = new LinkedHashMap<>();
        checks.put("console tokenizer: quoted Windows paths and escapes", SelfTest::tokenizer);
        checks.put("console tokenizer: reads back what the code vault writes", SelfTest::vaultTokens);
        checks.put("editor files: UTF-8, BOMs, UTF-16 and ISO-8859-1 kept byte for byte", SelfTest::editorFiles);
        checks.put("settings.conf: read as bash reads a .bashrc, on Windows, Linux, macOS and WSL", SelfTest::settingsLikeBashrc);
        checks.put("settings.conf: written with each key in the group of its data, once, reading as before", SelfTest::settingsWritten);
        checks.put("telemetry file: runs come back as they were saved", SelfTest::telemetry);
        checks.put("workspace JSON: written and read back, \\u escapes included", SelfTest::workspaceJson);
        checks.put("Geant4 expressions: CLHEP's grammar and units", SelfTest::expressions);
        checks.put("SNN drawing: every layout and style, the same twice, SVG well-formed", SelfTest::snnDrawing);
        final List<Check> out = new ArrayList<>();
        for (Map.Entry<String, Runnable> c : checks.entrySet()) {
            final long t0 = System.nanoTime();
            String failure = null;
            try {
                c.getValue().run();
            } catch (Broken b) {
                failure = b.getMessage();
            } catch (Exception | Error e) {
                failure = e.getClass().getSimpleName() + ": " + e.getMessage();
            }
            out.add(new Check(c.getKey(), failure == null, failure == null ? "" : failure, (System.nanoTime() - t0) / 1e6));
        }
        return out;
    }

    // ------------------------------------------------------------------------------------------------------------------
    // The checks
    // ------------------------------------------------------------------------------------------------------------------

    private static void tokenizer() {
        final Tokenizer t = Tokenizer.DEFAULT;
        same(t.tokenize(":cpp \"C:\\Program Files\\My Dir\\new.cpp\" -O2"),
            List.of(":cpp", "C:\\Program Files\\My Dir\\new.cpp", "-O2"), "a quoted Windows path");
        same(t.tokenize(":echo \"say \\\"hi\\\"\""), List.of(":echo", "say \"hi\""), "escaped quotes");
        same(t.tokenize("\"C:\\dir\\\\\" next"), List.of("C:\\dir\\", "next"), "a path ending with a backslash");
        same(t.tokenize("C:\\a\\b  \"\""), List.of("C:\\a\\b", ""), "a bare path and an empty token");
    }

    private static void vaultTokens() {
        for (String v : new String[] {"C:\\Users\\me\\My Dir\\run.py", "a \"b\" c", "\\\\server\\share\\x", "ends\\",
                "x\\\"y", "[@ x ]", "C:\\new\\temp", "tab\there", "plain"}) {
            same(Tokenizer.DEFAULT.tokenize(VaultRunner.quote(v)), List.of(v), "the token written for " + show(v));
        }
    }

    private static void editorFiles() {
        final String text = "x = \u03b1 + \u03b2\r\nline 2 \u2192 ok\r\n";
        final Path dir;
        try {
            dir = Files.createTempDirectory("sphere-selftest");
        } catch (IOException e) {
            throw new Broken("no temporary folder: " + e.getMessage());
        }
        try {
            roundTrip(dir, "utf8.txt", text.getBytes(StandardCharsets.UTF_8), text, StandardCharsets.UTF_8, false);
            roundTrip(dir, "utf8-bom.txt", join(new byte[] {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF},
                text.getBytes(StandardCharsets.UTF_8)), text, StandardCharsets.UTF_8, true);
            roundTrip(dir, "utf16le.txt", join(new byte[] {(byte) 0xFF, (byte) 0xFE}, text.getBytes(StandardCharsets.UTF_16LE)),
                text, StandardCharsets.UTF_16LE, true);
            roundTrip(dir, "utf16be.txt", join(new byte[] {(byte) 0xFE, (byte) 0xFF}, text.getBytes(StandardCharsets.UTF_16BE)),
                text, StandardCharsets.UTF_16BE, true);
            final String latin = "caf\u00e9 \u00b5m\n";
            roundTrip(dir, "latin1.txt", latin.getBytes(StandardCharsets.ISO_8859_1), latin, StandardCharsets.ISO_8859_1, false);
            // a character ISO-8859-1 has no byte for: refused by name, the file left as it was
            final File f = dir.resolve("latin1.txt").toFile();
            final byte[] was = Files.readAllBytes(f.toPath());
            boolean refused = false;
            try {
                EditorFileIO.write(f, latin + "\u03b1", StandardCharsets.ISO_8859_1, false);
            } catch (EditorFileIO.UnencodableException expected) {
                refused = expected.getMessage().contains("U+03B1");
            }
            hold(refused, () -> "an \u03b1 written in ISO-8859-1 was not refused by name");
            hold(Arrays.equals(was, Files.readAllBytes(f.toPath())), () -> "a refused save changed the file");
        } catch (IOException e) {
            throw new Broken(e.getMessage());
        } finally {
            try (var walk = Files.walk(dir)) {
                walk.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
            } catch (IOException ignored) {
                // a temporary folder: the system empties it
            }
        }
    }

    private static byte[] join(byte[] a, byte[] b) {
        final byte[] out = Arrays.copyOf(a, a.length + b.length);
        System.arraycopy(b, 0, out, a.length, b.length);
        return out;
    }

    private static void roundTrip(Path dir, String name, byte[] bytes, String text, Charset charset, boolean bom) throws IOException {
        final File f = dir.resolve(name).toFile();
        Files.write(f.toPath(), bytes);
        final EditorFileIO.Loaded l = EditorFileIO.read(f);
        same(l.text, text, name + " read");
        same(l.charset, charset, name + "'s encoding");
        same(l.bom, bom, name + "'s byte order mark");
        EditorFileIO.write(f, l.text, l.charset, l.bom);
        hold(Arrays.equals(Files.readAllBytes(f.toPath()), bytes), () -> name + " saved unchanged is no longer the same bytes");
    }

    /**
     * settings.conf read as bash reads a .bashrc, on each system: the lines from the first to the last, the last one
     * setting a key winning, $KEY being what the lines above set (else the environment), quotes and comments as bash
     * takes them, and PATH=$X:$PATH putting X in front of the PATH so far, with this system's separator.
     */
    private static void settingsLikeBashrc() {
        final Map<String, String> env = Map.of("PATH", "C:\\Windows;C:\\bin", "HOME", "C:\\Users\\me");
        final Map<String, String> w = bashrc(List.of(
            "GPP_DIR=C:\\msys64\\ucrt64\\bin\\g++.exe",
            "CPP_COMPILER_PATH=$GPP_DIR",
            "BEFORE=$LATER",
            "LATER=x",
            "TOOLS_BASE=C:/tools",
            "PATH=$TOOLS_BASE:$PATH",
            "export WIN_PWSH=\"C:\\Program Files\\PowerShell\\7\\pwsh.exe\"",
            "QUOTED='$HOME'",
            "BRACED=${TOOLS_BASE}/bin   # a comment",
            "ROOT_DIR=/opt/root",
            "ROOT_DIR=",
            "UNSET=$NOT_SET_ANYWHERE",
            "alias ll='ls -l'"), env, OSValidator.Platform.WINDOWS);
        same(w.get("CPP_COMPILER_PATH"), "C:\\msys64\\ucrt64\\bin\\g++.exe", "$GPP_DIR");
        same(w.get("BEFORE"), "", "a key set by a line below");
        same(w.get("PATH"), "C:/tools;C:\\Windows;C:\\bin", "PATH=$TOOLS_BASE:$PATH on Windows");
        same(w.get("WIN_PWSH"), "C:\\Program Files\\PowerShell\\7\\pwsh.exe", "export and double quotes");
        same(w.get("QUOTED"), "$HOME", "single quotes");
        same(w.get("BRACED"), "C:/tools/bin", "${KEY} and a comment");
        same(w.get("ROOT_DIR"), "", "the last line setting a key");
        same(w.get("UNSET"), "", "an unset variable");
        same(w.containsKey("ALIAS") || w.containsKey("LL"), false, "a line that sets nothing");
        final Map<String, String> unix = Map.of("PATH", "/usr/bin:/bin");
        same(bashrc(List.of("TOOLS_BASE=/opt/tools", "PATH=$TOOLS_BASE:$PATH"), unix, OSValidator.Platform.LINUX).get("PATH"),
            "/opt/tools:/usr/bin:/bin", "PATH=$TOOLS_BASE:$PATH on Linux");
        same(bashrc(List.of("TOOLS_BASE=/Applications/Tools.app/Contents/bin", "PATH=$TOOLS_BASE:$PATH"), unix,
            OSValidator.Platform.MACOS).get("PATH"), "/Applications/Tools.app/Contents/bin:/usr/bin:/bin",
            "PATH=$TOOLS_BASE:$PATH on macOS");
        same(bashrc(List.of("TOOLS_BASE=C:/tools", "PATH=$TOOLS_BASE:$PATH"), unix, OSValidator.Platform.WSL)
            .get("PATH"), OSValidator.wslMountRoot() + "/c/tools:/usr/bin:/bin", "a Windows folder in WSL's PATH");
        same(bashrc(List.of("PATH=/c/msys64/usr/bin:$PATH"), env, OSValidator.Platform.WINDOWS).get("PATH"),
            "C:\\msys64\\usr\\bin;C:\\Windows;C:\\bin", "an MSYS2 folder in Windows' PATH");
        same(bashrc(List.of("PATH=C:\\bin;$PATH"), env, OSValidator.Platform.WINDOWS).get("PATH"),
            "C:\\bin;C:\\Windows", "a folder already in PATH, kept once where it first stands");
    }

    /** settings.conf as Sphere writes it: each key in the group of its data, set once, reading exactly as before. */
    private static void settingsWritten() {
        final OSValidator.Platform win = OSValidator.Platform.WINDOWS;
        final Map<String, String> env = Map.of("PATH", "C:\\Windows;C:\\bin", "HOME", "C:\\Users\\me");
        final List<String> file = SettingsManager.layout(List.of(
            "# the header",
            "[CPP_TOOLCHAIN]",
            "CPP_COMPILER_PATH=C:\\msys64\\ucrt64\\bin\\g++.exe",
            "# a comment",
            "[SYSTEM_PATH]",
            "GPP_DIR=C:\\msys64\\ucrt64\\bin\\g++.exe",
            "JAVA_EXEC=C:\\Java\\jdk\\bin\\java.exe",
            "GPP_DIR=C:\\msys64\\ucrt64\\bin\\g++.exe",
            "[GENERAL]",
            "JAVA_ALTER=C:\\Java\\jdk\\bin\\java.exe",
            "ROOT_DIR=",
            "WIN_CMD=C:\\Windows\\system32\\cmd.exe"), env, win);
        same(file, List.of(
            "# the header",
            "",
            "[SYSTEM_PATH]",
            "JAVA_EXEC=C:\\Java\\jdk\\bin\\java.exe",
            "GPP_DIR=C:\\msys64\\ucrt64\\bin\\g++.exe",
            "",
            "[GENERAL]",
            "ROOT_DIR=",
            "",
            "[TERMINAL_CONFIG]",
            "WIN_CMD=C:\\Windows\\system32\\cmd.exe",
            "",
            "[CPP_TOOLCHAIN]",
            "CPP_COMPILER_PATH=$GPP_DIR"),
            "groups in order, a key set twice once, JAVA_ALTER that is JAVA_EXEC gone, a repeated path as its key, no comment");
        same(SettingsManager.layout(file, env, win), file, "a file laid out, laid out again");
        same(SettingsManager.layout(List.of("# h", "[GENERAL]", "BASE=C:\\tools", "[SYSTEM_PATH]", "JAVA_EXEC=$BASE\\java.exe"),
            env, win), List.of("# h", "", "[GENERAL]", "BASE=C:\\tools", "", "[SYSTEM_PATH]", "JAVA_EXEC=$BASE\\java.exe"),
            "groups left in their order where putting them in order would change how the file reads");
        same(SettingsManager.layout(List.of("# h", "export X=a", "X=b"), env, win), List.of("# h", "", "export X=b"),
            "a key set again, its export kept");
        final List<String> bare = SettingsManager.layout(List.of("JAVA_EXEC=C:\\x\\java.exe"), env, win);
        same(bare.subList(0, SettingsManager.HEADER.size()), SettingsManager.HEADER, "the header, where a file has none");
        same(bare.subList(SettingsManager.HEADER.size(), bare.size()), List.of("", "[SYSTEM_PATH]", "JAVA_EXEC=C:\\x\\java.exe"),
            "a key above every section, in its group");

        final List<String> gdb = SettingsManager.withValue(file, null, "GDB_DIR", "C:\\msys64\\ucrt64\\bin\\gdb.exe",
            env, win, true);
        same(gdb.get(gdb.indexOf("GPP_DIR=C:\\msys64\\ucrt64\\bin\\g++.exe") + 1), "GDB_DIR=C:\\msys64\\ucrt64\\bin\\gdb.exe",
            "a tool found, beside the tools of its language");
        final List<String> share = SettingsManager.withValue(file, "LAYOUT_SIZE", "WINDOW_SHARE", "0.750", env, win, true);
        same(share.subList(share.size() - 3, share.size()), List.of("", "[LAYOUT_SIZE]", "WINDOW_SHARE=0.750"),
            "a key Sphere keeps, in the group of its data");
        final List<String> again = SettingsManager.withValue(share, "LAYOUT_SIZE", "WINDOW_SHARE", "0.500", env, win, true);
        same(again.stream().filter(l -> l.startsWith("WINDOW_SHARE")).toList(), List.of("WINDOW_SHARE=0.500"),
            "a key set again: still one line");
        same(SettingsManager.withValue(again, null, "WINDOW_SHARE", "0.500", env, win, true), null,
            "a value the file already reads: nothing written");
        final List<String> gone = SettingsManager.withValue(again, null, "WINDOW_SHARE", null, env, win, true);
        same(gone, file, "a key taken out, and its group with it");

        same(SettingsManager.writable("/home/me/bin/python3", win, true), null, "a Linux path, in a file Windows reads");
        same(SettingsManager.writable("/usr/bin/bash", OSValidator.Platform.WSL, true), null,
            "WSL's own path, in a file on a Windows drive");
        same(SettingsManager.writable("/mnt/c/tools/x.exe", OSValidator.Platform.WSL, true), "C:\\tools\\x.exe",
            "a Windows file seen from WSL, written as Windows writes it");
        same(SettingsManager.writable("/usr/bin/bash", OSValidator.Platform.WSL, false), "/usr/bin/bash",
            "WSL's own path, in WSL's own file");
        same(SettingsManager.writable("C:\\tools\\x.exe", OSValidator.Platform.LINUX, false), null, "a Windows path, on Linux");
        same(SettingsManager.writable("0.750", win, true), "0.750", "a value that is no path");
    }

    /** The variables settings.conf's lines leave, read on a system, in an environment. */
    private static Map<String, String> bashrc(List<String> lines, Map<String, String> env, OSValidator.Platform os) {
        final List<String[]> assignments = new ArrayList<>();
        for (String l : lines) {
            final String[] a = SettingsManager.assignment(l);
            if (a != null) {
                assignments.add(a);
            }
        }
        return SettingsManager.evaluate(assignments, env, os);
    }

    private static void telemetry() {
        for (String source : new String[] {"C:\\tools\\new_analysis\\test.cpp", "D:\\temp\\notebooks\\x.py",
                "a\tb\nc\\d", "\\\\server\\t\\n"}) {
            final RunRecord r = new RunRecord(1L, "cpp", RunRecord.Kind.COMPILE, source, "C:\\msys64\\ucrt64\\bin\\g++.exe",
                List.of("-O2", "-IC:\\temp\\include"), 5L, 6L, 0, 1, 2, 7L, false, true);
            same(RunLog.throughFile(r), r, "the run of " + show(source));
        }
    }

    private static void workspaceJson() {
        same(MinimalJson.parseStrict("{\"n\": \"caf\\u00e9 \\ud83d\\ude00\"}").get("n"), "caf\u00e9 \uD83D\uDE00", "\\u escapes");
        final Random r = new Random(5L);
        for (int k = 0; k < 500; k++) {
            final StringBuilder s = new StringBuilder();
            for (int i = r.nextInt(24); i > 0; i--) {
                s.append(switch (r.nextInt(4)) {
                    case 0 -> (char) r.nextInt(0x20);
                    case 1 -> "\\\"/".charAt(r.nextInt(3));
                    case 2 -> (char) (0x80 + r.nextInt(0x2000));
                    default -> (char) (0x20 + r.nextInt(95));
                });
            }
            final Map<String, Object> m = new LinkedHashMap<>();
            m.put("k" + s, s.toString());
            m.put("list", List.of(s.toString(), 3L, true));
            final String json = MinimalJson.toJson(m);
            same(MinimalJson.parseStrict(json), m, "the JSON of " + show(s));
            hold(json.chars().noneMatch(c -> c < 0x20 && c != '\n'), () -> "a raw control character in " + show(json));
        }
    }

    private static void expressions() {
        final Expr.Scope scope = name -> name.equals("x") ? Double.valueOf(3) : null;
        final Object[][] cases = {
            {"-2^2", -4.0}, {"2^3^2", 512.0}, {"2**3**2", 512.0}, {"2*3^2", 18.0}, {"2^-1", 0.5}, {"6/2*3", 9.0},
            {"1-2-3", -4.0}, {"10*cm", 100.0}, {"1*m", 1000.0}, {"180*deg", Math.PI}, {"1*GeV", 1000.0},
            {"1*keV", 1e-3}, {"min(3,1,2)", 1.0}, {"x*x", 9.0}, {"CLHEP::mm*2", 2.0}, {"(1<2)&&(3>2)", 1.0}, {"2 - -1", 3.0},
        };
        for (Object[] c : cases) {
            final double v;
            try {
                v = Expr.eval((String) c[0], scope);
            } catch (com.sphere.core.geant4.GeometryException e) {
                throw new Broken(c[0] + ": " + e.getMessage());
            }
            final double want = (Double) c[1];
            hold(Math.abs(v - want) <= 1e-12 * Math.max(1, Math.abs(want)), () -> c[0] + " = " + v + ", expected " + want);
        }
    }

    /**
     * The network as the cortex declares it (the same on every machine) drawn every way: each layout with each kind of
     * synapse, each color; every wired neuron drawn once, no number lost (NaN, infinity), the same drawing twice, an SVG
     * that an XML parser reads with a group per neuron; stress majorization no worse than the layers it improves on,
     * and auto never keeping a layout another one beats.
     */
    private static void snnDrawing() {
        final com.sphere.core.snn.SnnBrain.Net net = com.sphere.core.snn.SnnBrain.declared();
        final com.sphere.core.snn.SnnBrain.Anatomy an = com.sphere.core.snn.SnnBrain.anatomy(net);
        final int wired = net.wired().size();
        int k = 0;
        for (com.sphere.core.snn.graph.NetDraw.Layout layout : com.sphere.core.snn.graph.NetDraw.Layout.values()) {
            for (com.sphere.core.snn.graph.NetDraw.Edges edges : com.sphere.core.snn.graph.NetDraw.Edges.values()) {
                final com.sphere.core.snn.graph.NetDraw.Options o = new com.sphere.core.snn.graph.NetDraw.Options();
                o.layout = layout;
                o.edges = edges;
                o.color = com.sphere.core.snn.graph.NetDraw.ColorBy.values()[k % com.sphere.core.snn.graph.NetDraw.ColorBy.values().length];
                o.hulls = k % 2 == 0;
                o.dark = k % 3 == 0;
                k++;
                final String what = layout.id + "/" + edges.id + "/" + o.color.id;
                final com.sphere.core.snn.graph.NetDraw.Drawing d = com.sphere.core.snn.graph.NetDraw.draw(net, an, o);
                same(d.neurons(), wired, what + ": the neurons drawn");
                final String svg = d.svg();
                hold(!svg.contains("NaN") && !svg.contains("Infinity"), () -> what + ": a coordinate was lost (NaN)");
                same(com.sphere.core.snn.graph.NetDraw.draw(net, an, o).svg(), svg, what + ": drawn twice");
                final org.w3c.dom.Document doc;
                try {
                    final javax.xml.parsers.DocumentBuilderFactory f = javax.xml.parsers.DocumentBuilderFactory.newInstance();
                    f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
                    doc = f.newDocumentBuilder().parse(new java.io.ByteArrayInputStream(svg.getBytes(StandardCharsets.UTF_8)));
                } catch (Exception e) {
                    throw new Broken(what + ": the SVG is not well-formed XML: " + e.getMessage());
                }
                int groups = 0;
                final org.w3c.dom.NodeList g = doc.getElementsByTagName("g");
                for (int i = 0; i < g.getLength(); i++) {
                    if ("neuron".equals(((org.w3c.dom.Element) g.item(i)).getAttribute("class"))) {
                        groups++;
                    }
                }
                same(groups, wired, what + ": the SVG's neuron groups");
            }
        }
        final com.sphere.core.snn.graph.NetDraw.Options auto = new com.sphere.core.snn.graph.NetDraw.Options();
        auto.layout = com.sphere.core.snn.graph.NetDraw.Layout.AUTO;
        final List<com.sphere.core.snn.graph.NetDraw.Quality> q = com.sphere.core.snn.graph.NetDraw.draw(net, an, auto).measured();
        hold(q.size() >= 5, () -> "auto measured " + q.size() + " layouts");
        for (int i = 1; i < q.size(); i++) {
            final int at = i;
            hold(q.get(at - 1).score() <= q.get(at).score(), () -> "auto's layouts are not clearest first: " + q);
        }
        double organic = Double.NaN;
        double layers = Double.NaN;
        for (com.sphere.core.snn.graph.NetDraw.Quality x : q) {
            if (x.layout() == com.sphere.core.snn.graph.NetDraw.Layout.ORGANIC) {
                organic = x.stress();
            }
            if (x.layout() == com.sphere.core.snn.graph.NetDraw.Layout.LAYERS) {
                layers = x.stress();
            }
        }
        final double so = organic;
        final double sl = layers;
        hold(so <= sl, () -> "stress majorization left more stress (" + so + ") than the layers (" + sl + ")");
        final java.awt.image.BufferedImage img = com.sphere.core.snn.graph.NetDraw.draw(net, an, auto).png(1);
        hold(img.getWidth() > 200 && img.getHeight() > 100, () -> "the PNG is " + img.getWidth() + "x" + img.getHeight());
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Said
    // ------------------------------------------------------------------------------------------------------------------

    private static String line(Check c) {
        return String.format(Locale.ROOT, "%s %-72s (%.0f ms)%s", c.passed() ? "ok    " : "FAILED", c.name(), c.millis(),
            c.passed() ? "" : "\n         " + c.detail());
    }

    /** :selftest */
    public static void command(String input, com.sphere.core.commands.CommandExecutionContext context) {
        final Thread worker = new Thread(() -> {
            final List<Check> checks = run();
            int failed = 0;
            for (Check c : checks) {
                if (c.passed()) {
                    AppLogger.result(line(c));
                } else {
                    failed++;
                    AppLogger.error(line(c));
                }
            }
            if (failed == 0) {
                AppLogger.success("All " + checks.size() + " self-checks hold.");
            } else {
                AppLogger.error(failed + " of " + checks.size() + " self-checks failed.");
            }
        }, "sphere-selftest");
        worker.setDaemon(true);
        worker.start();
    }

    /** Headless: java -cp Sphere.jar com.sphere.core.selftest.SelfTest; exits 0 only when every check holds. */
    public static void main(String[] args) {
        final List<Check> checks = run();
        long failed = checks.stream().filter(c -> !c.passed()).count();
        checks.forEach(c -> System.out.println(line(c)));
        System.out.println(failed == 0 ? "All " + checks.size() + " self-checks hold." : failed + " of " + checks.size() + " failed.");
        System.exit(failed == 0 ? 0 : 1);
    }
}
