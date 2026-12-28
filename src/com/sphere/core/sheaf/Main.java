package com.sphere.core.sheaf;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Sheaf without Sphere: expressions from a command line, and a server for programs in other languages.
 *
 * <pre>
 * java -cp Sphere.jar com.sphere.core.sheaf.Main x=events.root "sum(x.muon.pt[x.muon.pt > 20], axis=1)" -o ht.parquet
 * java -cp Sphere.jar com.sphere.core.sheaf.Main serve
 * </pre>
 *
 * <p>The server reads a request on each line of its input and answers on its output, both as JSON. Arrays stay here under the
 * names it gives them; what a program wants to see of one goes to it as a file of tensors that it maps, or in the answer when it
 * is small. That is how Python, C++ and Julia have all of the functions, on arrays of their own, and nothing is written twice.
 */
public final class Main {

    /** Fewer bytes than this go with the answer itself. */
    private static final int SMALL = 1 << 16;

    private final Session session = new Session();
    private final Path folder;
    private int made;

    private Main(Path folder) {
        this.folder = folder;
    }

    public static void main(String[] args) throws IOException {
        final PrintStream out = new PrintStream(new FileOutputStream(FileDescriptor.out), false, StandardCharsets.UTF_8);
        if (args.length > 0 && args[0].equals("serve")) {
            // whatever is printed on the way is no answer
            System.setOut(System.err);
            if (args.length > 1) {
                new Main(Path.of(args[1])).serve(System.in, out);
            } else {
                alone(System.in, out);
            }
            return;
        }
        final int code = line(args, out);
        out.flush();
        if (code != 0) {
            System.exit(code);
        }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // A command line
    // ------------------------------------------------------------------------------------------------------------------

    private static final String HELP = String.join("\n",
        "Sheaf: arrays whose elements may be anything, from a command line",
        "  sheaf [name=file ...] \"statements\" [-o file]   the value of the last statement, shown or written to a file",
        "  sheaf file.txt                                 the statements of a file",
        "  sheaf serve [folder]                           answers requests, a line of JSON each, for programs in other languages",
        "options",
        "  -o, --out FILE    where the value goes: .parquet .feather .root .npy .npz .json .csv .avro .safetensors .sheaf",
        "  -j, --json        the value as JSON",
        "  -t, --type        its type alone",
        "  -n, --needs       what would be read of the files, without reading it",
        "  -r, --rows N      how many lines are shown (20)",
        "  -l, --list WORD   the functions, or those with a word in them");

    private static int line(String[] args, PrintStream out) {
        final Session s = new Session();
        final List<String> run = new ArrayList<>();
        String to = null;
        String how = "show";
        int rows = 20;
        try {
            for (int i = 0; i < args.length; i++) {
                final String a = args[i];
                switch (a) {
                    case "-h", "--help" -> {
                        out.println(HELP);
                        return 0;
                    }
                    case "-j", "--json", "-t", "--type", "-n", "--needs" -> how = a.replaceFirst("^-+", "").substring(0, 1);
                    case "-o", "--out", "-r", "--rows", "-l", "--list" -> {
                        if (++i == args.length && !a.startsWith("-l") && !a.equals("--list")) {
                            throw new IllegalArgumentException(a + " needs something after it");
                        }
                        if (a.equals("-o") || a.equals("--out")) {
                            to = args[i];
                        } else if (a.equals("-r") || a.equals("--rows")) {
                            rows = Integer.parseInt(args[i]);
                        } else {
                            final String word = i < args.length ? args[i] : "";
                            Catalog.all().stream().filter(e -> (e.name + " " + e.group + " " + e.help).contains(word)).forEach(e -> out.println(e.written() + "\n    " + e.help));
                            return 0;
                        }
                    }
                    default -> {
                        if (a.matches("[A-Za-z_]\\w*=[^=].*") && Files.exists(Path.of(a.substring(a.indexOf('=') + 1)))) {
                            s.put(a.substring(0, a.indexOf('=')), Sheaf.open(a.substring(a.indexOf('=') + 1)));
                        } else {
                            run.add(a);
                        }
                    }
                }
            }
            if (run.isEmpty()) {
                out.println(HELP);
                return 0;
            }
            final String text = run.size() == 1 && run.get(0).matches("[^\"'()\\[\\]\n]+\\.\\w+") && Files.isRegularFile(Path.of(run.get(0))) ? Files.readString(Path.of(run.get(0))) : String.join("\n", run);
            if (how.equals("n")) {
                s.needs(text).forEach((k, v) -> out.println(k + ": " + String.join(", ", v)));
                return 0;
            }
            final Object v = s.run(text);
            if (to != null) {
                out.println(Catalog.call("write", Sheaf.of(v), to));
            } else {
                switch (how) {
                    case "j" -> {
                        final Sheaf x = Sheaf.of(v);
                        JsonIO.write(x.layout(), x.isSingle(), JsonIO.Style.PLAIN, out);
                        out.println();
                    }
                    case "t" -> out.println(Session.kind(v));
                    default -> out.println(Session.shown(v, rows, 120, 6));
                }
            }
            return 0;
        } catch (RuntimeException | IOException e) {
            out.flush();
            System.err.println("sheaf: " + (e.getMessage() == null ? e : e.getMessage()));
            return 1;
        }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // A server
    // ------------------------------------------------------------------------------------------------------------------

    void serve(InputStream in, PrintStream out) throws IOException {
        final BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8), 1 << 16);
        out.println("{\"sheaf\":" + Json.text(com.sphere.Sphere.SHEAF_VERSION) + ",\"folder\":" + Json.text(folder.toAbsolutePath().toString()) + "}");
        out.flush();
        for (String line = r.readLine(); line != null; line = r.readLine()) {
            if (line.isBlank()) {
                continue;
            }
            Object id = null;
            String answer;
            try {
                if (!(Json.parse(line) instanceof Map<?, ?> m)) {
                    throw new IllegalArgumentException("a request is a record: {\"id\": 1, \"do\": \"run\", \"text\": \"...\"}");
                }
                id = m.get("id");
                if ("quit".equals(m.get("do"))) {
                    break;
                }
                answer = "\"ok\":true," + request(m);
            } catch (OutOfMemoryError e) {
                answer = "\"ok\":false,\"error\":\"there is not enough memory: give Java more with SPHERE_SHEAF_MEMORY, as 4g\"";
            } catch (Exception | StackOverflowError e) {
                answer = "\"ok\":false,\"error\":" + Json.text(e.getMessage() == null ? e.toString() : e.getMessage()) + ",\"kind\":" + Json.text(kind(e));
            }
            out.print("{\"id\":" + Json.text(id) + "," + answer + "}\n");
            out.flush();
        }
        // what was written for the program and is still there: it ended before it took it away
        for (int k = 1; k <= made; k++) {
            try {
                Files.deleteIfExists(given(k));
            } catch (IOException e) {
                // it still looks at it, and takes it away when it ends
            }
        }
    }

    /** A file for the program, by its number: no other process makes one of that name. */
    private Path given(int number) {
        return folder.resolve("array-" + ProcessHandle.current().pid() + "-" + number + ".safetensors");
    }

    /** What languages with kinds of errors make of one. */
    private static String kind(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof IOException || t instanceof java.io.UncheckedIOException) {
                return "file";
            }
            if (t instanceof IndexOutOfBoundsException) {
                return "index";
            }
            if (t instanceof ArithmeticException) {
                return "arithmetic";
            }
        }
        return "value";
    }

    private String request(Map<?, ?> m) throws IOException {
        return "first".equals(m.get("align")) ? ScopedValue.where(Broadcast.FIRST, true).call(() -> answer(m)) : answer(m);
    }

    private String answer(Map<?, ?> m) throws IOException {
        final String what = String.valueOf(m.get("do"));
        if (m.get("drop") instanceof List<?> l) {
            session.forget(l.stream().map(String::valueOf).toList());
        }
        if (m.get("folder") instanceof String f) {
            // where the names of files begin for the program now
            final Path p = Path.of(f);
            Formats.folder = () -> p;
        }
        return switch (what) {
            case "run" -> {
                yield answer(session.run(text(m, "text"), lent(m)), m.get("name") instanceof String s ? s : null);
            }
            case "drop" -> "\"left\":" + session.names().size();
            case "get" -> {
                final Sheaf x = Sheaf.of(session.get(text(m, "name")));
                yield tensors(m.get("only") instanceof List<?> l && !l.isEmpty() ? x.like(Slicer.only(x.layout(), l.stream().map(String::valueOf).toList())) : x);
            }
            case "json" -> "\"value\":" + json(session.get(text(m, "name")));
            case "put" -> {
                final Bytes.Source from = m.get("data") instanceof String s ? Bytes.Source.of(Base64.getDecoder().decode(s)) : Bytes.Source.of(Path.of(text(m, "path")));
                final Sheaf x = from.size > 5 && from.read(0, 1)[0] == (byte) 0x93 ? (Sheaf) Catalog.call("from_npy", (Object) from.all()) : Pack.readTensors(from);
                // the program takes its file away
                x.force();
                from.close();
                yield answer(x, text(m, "name"));
            }
            case "show" -> "\"text\":" + Json.text(Session.shown(session.get(text(m, "name")), whole(m, "rows", 20), whole(m, "cols", 100), whole(m, "digits", 6)));
            case "explain" -> "\"text\":" + Json.text(Sheaf.of(session.get(text(m, "name"))).explain());
            case "needs" -> "\"value\":" + Json.text(session.needs(text(m, "text"), lent(m)));
            case "about" -> "\"text\":" + Json.text(Session.about(text(m, "name")));
            case "names" -> {
                final Map<String, Object> all = new LinkedHashMap<>();
                session.names().forEach((k, v) -> all.put(k, Session.kind(v)));
                yield "\"value\":" + Json.text(all);
            }
            case "complete" -> {
                final List<Object> all = new ArrayList<>();
                final String t = text(m, "text");
                for (Session.Suggestion s : session.complete(t, whole(m, "at", t.length()))) {
                    all.add(List.of(s.text(), (long) s.instead(), s.about()));
                }
                yield "\"value\":" + Json.text(all);
            }
            case "catalog" -> {
                final List<Object> all = new ArrayList<>();
                Catalog.all().forEach(e -> all.add(new LinkedHashMap<>(Map.of("name", e.name, "group", e.group, "signature", e.signature, "help", e.help))));
                final List<Object> ops = new ArrayList<>();
                Op.all().stream().filter(o -> o.name.matches("[A-Za-z_]\\w*") && !Catalog.has(o.name)).forEach(o -> ops.add(List.of(o.name, (long) o.arity)));
                yield "\"functions\":" + Json.text(all) + ",\"operations\":" + Json.text(ops);
            }
            default -> throw new IllegalArgumentException("no request '" + what + "': there are run, get, put, drop, json, show, explain, needs, about, names, complete, catalog and quit");
        };
    }

    /** What the names of a request stand for that the program has names of its own for. */
    private Map<String, Object> lent(Map<?, ?> m) {
        final Map<String, Object> lent = new LinkedHashMap<>();
        if (m.get("with") instanceof Map<?, ?> w) {
            w.forEach((k, v) -> lent.put(String.valueOf(k), session.get(String.valueOf(v))));
        }
        return lent;
    }

    private static String text(Map<?, ?> m, String key) {
        if (m.get(key) instanceof String s) {
            return s;
        }
        throw new IllegalArgumentException("'" + m.get("do") + "' needs \"" + key + "\"");
    }

    private static int whole(Map<?, ?> m, String key, int usual) {
        return m.get(key) instanceof Number n ? n.intValue() : usual;
    }

    /** What is said of a value: small ones are given, arrays named. */
    private String answer(Object v, String name) {
        return switch (v) {
            case null -> "\"is\":\"value\",\"value\":null";
            case Sheaf s when s.isSingle() && small(s.layout().now()) -> "\"is\":\"value\",\"value\":" + json(s) + ",\"type\":" + Json.text(s.typeText()) + named(v, name, false);
            case Sheaf s -> {
                final Type t = s.type();
                yield "\"is\":\"array\",\"type\":" + Json.text(s.typeText()) + ",\"single\":" + s.isSingle() + ",\"length\":" + (s.isSingle() ? 1 : s.length()) + ",\"fields\":" + Json.text(new ArrayList<Object>(t.fields()))
                    + named(v, name, true);
            }
            case Lang.Function _ -> "\"is\":\"function\"" + named(v, name, true);
            case byte[] b -> "\"is\":\"bytes\",\"value\":\"" + Base64.getEncoder().encodeToString(b) + "\"" + named(v, name, false);
            case List<?> l when l.stream().anyMatch(e -> e instanceof Sheaf || e instanceof Lang.Function || e instanceof byte[]) -> {
                final List<String> all = new ArrayList<>();
                l.forEach(e -> all.add("{" + answer(e, null) + "}"));
                yield "\"is\":\"" + (l instanceof Layout.Tuple ? "tuple" : "list") + "\",\"items\":[" + String.join(",", all) + "]" + named(v, name, false);
            }
            case Map<?, ?> m when m.values().stream().anyMatch(e -> e instanceof Sheaf || e instanceof Lang.Function || e instanceof byte[]) -> {
                final List<String> all = new ArrayList<>();
                m.forEach((k, e) -> all.add(Json.text(String.valueOf(k)) + ":{" + answer(e, null) + "}"));
                yield "\"is\":\"record\",\"items\":{" + String.join(",", all) + "}" + named(v, name, false);
            }
            case List<?> l -> "\"is\":\"" + (l instanceof Layout.Tuple ? "tuple" : "value") + "\",\"value\":" + json(v) + named(v, name, false);
            case Complex c -> answer(Sheaf.of(c), name);
            case Moment t -> answer(Sheaf.of(t), name);
            default -> "\"is\":\"value\",\"value\":" + json(v) + named(v, name, false);
        };
    }

    /** Keeps a value under the name asked for, or under a new one when it has to be found again. */
    private String named(Object v, String name, boolean always) {
        if (name == null && !always) {
            return "";
        }
        final String n = name == null ? "_" + ++made : name;
        session.put(n, v);
        return ",\"name\":" + Json.text(n);
    }

    private static boolean small(Layout x) {
        return switch (x) {
            case Layout.Numbers _ -> true;
            case Layout.Text _ -> true;
            case Layout.Options o -> o.index.at(0) < 0 || small(o.content.now());
            case Layout.Coded c -> small(c.dictionary.now());
            default -> false;
        };
    }

    private static String json(Object v) {
        return switch (v) {
            case Sheaf s -> JsonIO.text(s.layout(), s.isSingle(), JsonIO.Style.PLAIN);
            case Number n when n instanceof Double || n instanceof Float || n instanceof Long || n instanceof Integer || n instanceof Short || n instanceof Byte -> json(Sheaf.of(n));
            case String s -> Json.text(s);
            case Boolean b -> b.toString();
            case null -> "null";
            case List<?> l when !l.isEmpty() -> {
                final List<String> all = new ArrayList<>();
                l.forEach(e -> all.add(json(e)));
                yield "[" + String.join(",", all) + "]";
            }
            case List<?> _ -> "[]";
            case Map<?, ?> m -> {
                final List<String> all = new ArrayList<>();
                m.forEach((k, e) -> all.add(Json.text(String.valueOf(k)) + ":" + json(e)));
                yield "{" + String.join(",", all) + "}";
            }
            case Complex c -> json(Sheaf.of(c));
            case Moment t -> Json.text(t.toString());
            default -> Json.text(v.toString());
        };
    }

    /** The buffers of an array, with the answer or in a file that the program takes away. */
    private String tensors(Sheaf x) throws IOException {
        x.force();
        final String about = ",\"type\":" + Json.text(x.typeText()) + ",\"notes\":" + notes(x);
        final Capped small = new Capped();
        try {
            Pack.writeTensors(x, small, false);
            return "\"data\":\"" + Base64.getEncoder().encodeToString(small.toByteArray()) + "\"" + about;
        } catch (Capped.Full e) {
            Files.createDirectories(folder);
            final Path p = given(++made);
            try (OutputStream o = new java.io.BufferedOutputStream(Files.newOutputStream(p), 1 << 20)) {
                Pack.writeTensors(x, o, false);
            }
            return "\"path\":" + Json.text(p.toAbsolutePath().toString()) + about;
        }
    }

    private static String notes(Sheaf x) {
        final Map<String, Object> all = new LinkedHashMap<>();
        x.notes().forEach((k, v) -> all.put(k, v));
        return json(all);
    }

    /** Takes a few bytes, and no more. */
    private static final class Capped extends ByteArrayOutputStream {
        private static final class Full extends RuntimeException {
            private static final long serialVersionUID = 1L;

            Full() {
                super(null, null, false, false);
            }
        }

        @Override
        public synchronized void write(byte[] b, int off, int len) {
            if (count + len > SMALL) {
                throw new Full();
            }
            super.write(b, off, len);
        }

        @Override
        public void write(byte[] b) {
            write(b, 0, b.length);
        }
    }

    /** The answers to requests, for tests. */
    static String of(String... requests) throws IOException {
        final ByteArrayOutputStream b = new ByteArrayOutputStream();
        try (PrintStream p = new PrintStream(b, false, StandardCharsets.UTF_8)) {
            alone(new java.io.ByteArrayInputStream(String.join("\n", Arrays.asList(requests)).getBytes(StandardCharsets.UTF_8)), p);
        }
        return b.toString(StandardCharsets.UTF_8);
    }

    /** Serves with a folder of its own, which goes away in the end. */
    private static void alone(java.io.InputStream in, PrintStream out) throws IOException {
        final Path own = Files.createTempDirectory("sheaf-");
        try {
            new Main(own).serve(in, out);
        } finally {
            try (java.util.stream.Stream<Path> all = Files.walk(own)) {
                for (Path p : all.sorted(java.util.Comparator.reverseOrder()).toList()) {
                    Files.deleteIfExists(p);
                }
            } catch (IOException e) {
                // a file that somebody still reads goes with the temporary folder
            }
        }
    }
}
