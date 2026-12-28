package com.sphere.core.sheaf;

import com.sphere.core.rootlab.DataFormats;
import com.sphere.utils.JsonObject;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import java.util.zip.ZipFile;

/**
 * Every kind of file behind one door. A source is a file, a folder, a pattern of names, an address, a member of an archive,
 * bytes, or several of these: whatever it is and whatever it is made of, it gives one array whose columns are read when they
 * are used. What each file knows of its blocks of rows is put together as well, so that a condition on the rows passes over
 * those that cannot meet it. Files are written beside their place and moved to it once they are complete.
 */
final class Formats {

    private Formats() {
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Kinds of files
    // ------------------------------------------------------------------------------------------------------------------

    private enum Kind {
        SHEAF("Sphere's own container", "from_sheaf", "to_sheaf", "sheaf"),
        PARQUET("Parquet", "from_parquet", "to_parquet", "parquet", "pq", "parq"),
        FEATHER("Arrow", "from_feather", "to_feather", "feather", "arrow", "ipc", "arrows"),
        NUMPY("NumPy", "from_npy", "to_npy", "npy", "npz"),
        TENSORS("tensors", "from_safetensors", "to_safetensors", "safetensors"),
        AVRO("Avro", "from_avro_file", "to_avro_file", "avro"),
        ROOT("ROOT", "from_root", "to_root", "root"),
        HEPMC("events of a generator", "from_hepmc", null, "hepmc", "hepmc2", "hepmc3", "hepevt"),
        LHE("parton-level events", "from_lhe", null, "lhe", "lhef"),
        JSON("JSON", "from_json", "to_json", "json", "jsonl", "ndjson"),
        CSV("a table of text", "from_csv", "to_csv", "csv", "tsv", "tab", "txt", "dat");

        final String label;
        final String reader;
        final String writer;
        final List<String> endings;

        Kind(String label, String reader, String writer, String... endings) {
            this.label = label;
            this.reader = reader;
            this.writer = writer;
            this.endings = List.of(endings);
        }

        boolean isText() {
            return this == JSON || this == CSV;
        }

        /** The one that is said: by its name, that of its functions or an ending; null when there is none. */
        static Kind named(String s) {
            final String n = s.toLowerCase(Locale.ROOT).replace("from_", "").replace("to_", "").replaceFirst("^\\.", "");
            for (Kind k : values()) {
                if (k.endings.contains(n) || k.name().equalsIgnoreCase(n) || k.reader.equals("from_" + n)) {
                    return k;
                }
            }
            return null;
        }

        static IllegalArgumentException unknown(String s) {
            return new IllegalArgumentException("no kind of file is called '" + s + "': there are "
                + String.join(", ", Arrays.stream(values()).map(k -> k.endings.get(0)).toList()));
        }
    }

    private static final Set<String> PACKED = Set.of("gz", "zst", "zstd", "xz", "bz2");

    /** How a name ends, whatever it is compressed with after. */
    private static String ending(String name) {
        String s = name.toLowerCase(Locale.ROOT);
        s = s.substring(Math.max(s.lastIndexOf('/'), s.lastIndexOf('\\')) + 1);
        final int dot = s.lastIndexOf('.');
        final String last = dot < 0 ? "" : s.substring(dot + 1);
        return PACKED.contains(last) && s.lastIndexOf('.', dot - 1) > 0 ? ending(s.substring(0, dot)) : last;
    }

    private static Kind byName(String name) {
        final String e = ending(name);
        for (Kind k : Kind.values()) {
            if (k.endings.contains(e)) {
                return k;
            }
        }
        return null;
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Where they are
    // ------------------------------------------------------------------------------------------------------------------

    /**
     * One file.
     */
    private static final class Place {
        /** Its path or its address; what the bytes are called when they are given. */
        final String where;
        /** What is in it, when it is not to be read from somewhere. */
        final byte[] bytes;
        /** Which of the things in it is meant, such as a tree. */
        final String inside;
        /** What the folders it is in say of it: {@code year=2024}. */
        final Map<String, String> keys;
        /** What came from a server is not asked for again. */
        private Bytes.Source remote;
        private byte[] whole;

        Place(String where, byte[] bytes, String inside, Map<String, String> keys) {
            this.where = where;
            this.bytes = bytes;
            this.inside = inside;
            this.keys = keys;
        }

        static Place of(Path p) {
            return new Place(p.toString(), null, null, Map.of());
        }

        boolean isRemote() {
            return bytes == null && isAddress(where);
        }

        Bytes.Source source() throws IOException {
            if (isRemote()) {
                remote = remote == null ? Bytes.Source.at(where) : remote;
                return remote;
            }
            return bytes != null ? Bytes.Source.of(bytes, where) : Bytes.Source.of(Path.of(where));
        }

        /** All of it, at once. */
        byte[] all() throws IOException {
            if (bytes != null || whole != null) {
                return bytes != null ? bytes : whole;
            }
            final byte[] b = ask(Bytes.Source::all);
            whole = isRemote() ? b : null;
            return b;
        }

        /** Something that is found in it at once. */
        <T> T ask(java.util.function.Function<Bytes.Source, T> question) throws IOException {
            final Bytes.Source s = source();
            try {
                return question.apply(s);
            } finally {
                if (!isRemote()) {
                    s.close();
                }
            }
        }

        /** A path on this machine: what is not in a file is put in one that is deleted at the end. */
        Path file() throws IOException {
            if (bytes == null && !isRemote()) {
                return Path.of(where);
            }
            final String name = where.replaceAll("[^A-Za-z0-9._-]+", "_");
            final Path p = Files.createTempFile("sheaf-", "-" + name.substring(Math.max(0, name.length() - 60)));
            p.toFile().deleteOnExit();
            Files.write(p, all());
            return p;
        }

        /** What is in it, as it was before it was compressed. */
        byte[] plain() throws IOException {
            final byte[] b = all();
            final String codec = Codec.found(b, b.length);
            return codec == null ? b : Codec.decode(codec, b, 0, b.length, -1);
        }

        InputStream stream() throws IOException {
            final String codec = codec();
            if (codec != null && !codec.equals("gzip")) {
                return new ByteArrayInputStream(plain());
            }
            final InputStream in = bytes != null || isRemote() ? new ByteArrayInputStream(all()) : new BufferedInputStream(Files.newInputStream(Path.of(where)), 1 << 16);
            return codec == null ? in : new GZIPInputStream(in, 1 << 16);
        }

        /** What it is compressed with; null when it is not. */
        String codec() throws IOException {
            return ask(s -> {
                final byte[] head = s.read(0, Math.min(16, s.size));
                return Codec.found(head, head.length);
            });
        }

        /** The first bytes, as they were before they were compressed. */
        byte[] head(int n) throws IOException {
            try (InputStream in = stream()) {
                return in.readNBytes(n);
            }
        }
    }

    private static boolean isAddress(String s) {
        return s.regionMatches(true, 0, "http://", 0, 7) || s.regionMatches(true, 0, "https://", 0, 8);
    }

    /** The files a source stands for, in order. */
    private static List<Place> places(Object source, Kind kind) throws IOException {
        final List<Place> out = new ArrayList<>();
        gather(source, kind, out);
        if (out.isEmpty()) {
            throw new IOException("no file is there: " + Lang.text(source));
        }
        return out;
    }

    private static void gather(Object source, Kind kind, List<Place> out) throws IOException {
        switch (source) {
            case null -> throw new IllegalArgumentException("a file is needed, not None");
            case Place p -> out.add(p);
            case byte[] b -> out.add(new Place("the bytes given", b, null, Map.of()));
            case Path p -> gather(p.toString(), kind, out);
            case String s -> named(s, kind, out);
            case Sheaf s when s.isSingle() && !(s.value() instanceof Sheaf) -> gather(s.value(), kind, out);
            case Iterable<?> l -> {
                for (Object o : l) {
                    gather(o, kind, out);
                }
            }
            default -> throw new IllegalArgumentException("a file is said by its name, an address, a pattern such as \"run*.parquet\", its bytes, or a list of these: not by "
                + Lang.text(source));
        }
    }

    /** The folder from which names of files are taken that do not say one; null for that of the program. */
    static volatile java.util.function.Supplier<Path> folder = () -> null;

    static Path of(String name) {
        final Path p = Path.of(name);
        final Path from = p.isAbsolute() ? null : folder.get();
        return from == null ? p : from.resolve(p);
    }

    private static Path path(String s) {
        try {
            final String t = s.startsWith("~/") || s.startsWith("~\\") ? System.getProperty("user.home") + s.substring(1) : s;
            return t.regionMatches(true, 0, "file:", 0, 5) ? Path.of(URI.create(t.replace(" ", "%20"))) : of(t);
        } catch (IllegalArgumentException e) {
            // what no path may have: a pattern, or a name that is followed by what is meant inside
            return null;
        }
    }

    private static void named(String s, Kind kind, List<Place> out) throws IOException {
        if (kind != null && kind.isText() && isContent(s, kind)) {
            out.add(new Place("the text given", s.getBytes(StandardCharsets.UTF_8), null, Map.of()));
            return;
        }
        if (s.isBlank()) {
            throw new IllegalArgumentException("a file is needed, not a name without letters");
        }
        if (isAddress(s)) {
            final int mark = s.indexOf('#');
            out.add(new Place(mark < 0 ? s : s.substring(0, mark), null, mark < 0 ? null : s.substring(mark + 1), Map.of()));
            return;
        }
        final Path p = path(s);
        if (p != null && Files.isDirectory(p)) {
            folder(p, kind, out);
            return;
        }
        if (p != null && Files.exists(p)) {
            if (p.getFileName().toString().equals("_metadata")) {
                folder(p.toAbsolutePath().getParent(), Kind.PARQUET, out);
            } else {
                out.add(Place.of(p));
            }
            return;
        }
        final int mark = s.lastIndexOf('#');
        final Path holder = mark > 0 ? path(s.substring(0, mark)) : null;
        if (holder != null && Files.isRegularFile(holder)) {
            if (Trees.is(holder)) {
                final Place f = Place.of(holder);
                out.add(new Place(f.where, f.bytes, s.substring(mark + 1), f.keys));
            } else {
                out.add(member(holder, s.substring(mark + 1)));
            }
            return;
        }
        if (s.contains("*") || s.contains("?") || s.contains("[") || s.contains("{")) {
            final List<Place> found = pattern(s);
            if (!found.isEmpty()) {
                out.addAll(found);
                return;
            }
        }
        final int colon = s.lastIndexOf(':');
        if (colon > 1 && !s.regionMatches(true, 0, "file:", 0, 5)) {
            final List<Place> found = new ArrayList<>();
            try {
                named(s.substring(0, colon), null, found);
            } catch (IOException e) {
                throw new NoSuchFileException(s);
            }
            found.forEach(f -> out.add(new Place(f.where, f.bytes, s.substring(colon + 1), f.keys)));
            return;
        }
        throw new NoSuchFileException(s);
    }

    /** Whether a text is what a file would hold rather than the name of one. */
    private static boolean isContent(String s, Kind kind) {
        final String t = s.strip();
        if (t.isEmpty()) {
            return true;
        }
        if (kind == Kind.CSV) {
            // no name of a file has a line's end, and a table without rows ends its only line
            return s.indexOf('\n') >= 0;
        }
        if (t.startsWith("{") || t.startsWith("[") || t.startsWith("\"")) {
            return true;
        }
        final Path p = path(s);
        if (p != null && Files.exists(p)) {
            return false;
        }
        try {
            Json.parse(t);
            return true;
        } catch (IllegalArgumentException e) {
            return t.indexOf('\n') >= 0;
        }
    }

    /** A file in an archive. */
    private static Place member(Path archive, String name) throws IOException {
        try (ZipFile z = new ZipFile(archive.toFile())) {
            final var e = z.getEntry(name);
            if (e == null) {
                throw new IOException(archive + " has no '" + name + "': it has " + String.join(", ", z.stream().filter(x -> !x.isDirectory()).limit(40)
                    .map(Object::toString).toList()));
            }
            try (InputStream in = z.getInputStream(e)) {
                return new Place(name, in.readAllBytes(), null, Map.of());
            }
        } catch (java.util.zip.ZipException e) {
            throw new IOException(archive + " is not an archive with files in it");
        }
    }

    /**
     * The files of a kind in a folder and in those in it: by how they end, names that begin with . or _ being of others. When no
     * kind is said they all have to be of one.
     */
    private static void folder(Path base, Kind kind, List<Place> out) throws IOException {
        final List<Path> all = new ArrayList<>();
        final Set<Kind> kinds = new LinkedHashSet<>();
        try (Stream<Path> s = Files.walk(base, 32)) {
            s.filter(Files::isRegularFile).forEach(p -> {
                final Kind k = byName(p.getFileName().toString());
                boolean seen = k != null && (kind == null || kind == k);
                for (Path part : base.relativize(p)) {
                    seen &= !part.toString().startsWith(".") && !part.toString().startsWith("_");
                }
                if (seen) {
                    all.add(p);
                    kinds.add(k);
                }
            });
        } catch (UncheckedIOException e) {
            throw e.getCause();
        }
        if (all.isEmpty()) {
            throw new IOException("the folder " + base + " has no file " + (kind == null ? "of a kind that is known here" : "that ends in ." + String.join(", .", kind.endings)));
        }
        if (kinds.size() > 1) {
            throw new IOException("the folder " + base + " has files of several kinds (" + String.join(", ", kinds.stream().map(k -> k.endings.get(0)).toList())
                + "): say which with format=\"" + kinds.iterator().next().endings.get(0) + "\" or \"" + base.getFileName() + "/*." + kinds.iterator().next().endings.get(0) + "\"");
        }
        all.sort((a, b) -> natural(a.toString(), b.toString()));
        for (Path p : all) {
            out.add(new Place(p.toString(), null, null, keys(base.relativize(p))));
        }
    }

    /** What the names of folders such as {@code year=2024} say. */
    private static Map<String, String> keys(Path relative) {
        final Map<String, String> m = new LinkedHashMap<>();
        for (int i = 0; i < relative.getNameCount() - 1; i++) {
            final String s = relative.getName(i).toString();
            final int e = s.indexOf('=');
            if (e > 0) {
                m.put(URLDecoder.decode(s.substring(0, e).replace("+", "%2B"), StandardCharsets.UTF_8),
                    s.substring(e + 1).equals(NOTHING) ? null : URLDecoder.decode(s.substring(e + 1).replace("+", "%2B"), StandardCharsets.UTF_8));
            }
        }
        return m;
    }

    private static final String NOTHING = "__HIVE_DEFAULT_PARTITION__";

    /** By their letters, and by their value where both have a number: part 2 comes before part 10. */
    private static int natural(String a, String b) {
        int i = 0;
        int j = 0;
        while (i < a.length() && j < b.length()) {
            if (Character.isDigit(a.charAt(i)) && Character.isDigit(b.charAt(j))) {
                int p = i;
                int q = j;
                while (p < a.length() && Character.isDigit(a.charAt(p))) {
                    p++;
                }
                while (q < b.length() && Character.isDigit(b.charAt(q))) {
                    q++;
                }
                final String x = a.substring(i, p).replaceFirst("^0+", "");
                final String y = b.substring(j, q).replaceFirst("^0+", "");
                final int c = x.length() != y.length() ? Integer.compare(x.length(), y.length()) : x.compareTo(y);
                if (c != 0) {
                    return c;
                }
                i = p;
                j = q;
            } else {
                final int c = Character.compare(a.charAt(i++), b.charAt(j++));
                if (c != 0) {
                    return c;
                }
            }
        }
        return Integer.compare(a.length() - i, b.length() - j);
    }

    /** The files whose names are like a pattern: * and ? within one name, ** for any folders between, [ab] and {a,b} for one of several. */
    private static List<Place> pattern(String s) throws IOException {
        final String p = s.startsWith("~/") || s.startsWith("~\\") ? System.getProperty("user.home") + s.substring(1) : s;
        final String[] steps = p.replace('\\', '/').split("/", -1);
        int first = 0;
        while (first < steps.length - 1 && steps[first].chars().noneMatch(c -> "*?[{".indexOf(c) >= 0)) {
            first++;
        }
        final String start = String.join("/", Arrays.copyOfRange(steps, 0, first)) + (first > 0 ? "/" : "");
        final Path base = of(start);
        final Set<Path> found = new LinkedHashSet<>();
        if (first == 0 || Files.isDirectory(base)) {
            final Pattern[] tests = new Pattern[steps.length - first];
            for (int i = 0; i < tests.length; i++) {
                tests[i] = steps[first + i].equals("**") ? null
                    : Pattern.compile(Stored.glob(steps[first + i]).pattern(), Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE | Pattern.DOTALL);
            }
            walk(base, tests, 0, found, 0);
        }
        final List<Path> all = new ArrayList<>(found);
        all.sort((a, b) -> natural(a.toString(), b.toString()));
        final List<Place> out = new ArrayList<>();
        for (Path f : all) {
            if (Files.isDirectory(f)) {
                continue;
            }
            out.add(new Place(f.toString(), null, null, keys(start.isEmpty() ? f : base.relativize(f))));
        }
        return out;
    }

    private static void walk(Path in, Pattern[] steps, int k, Set<Path> out, int deep) throws IOException {
        if (deep > 32) {
            return;
        }
        final List<Path> inside;
        try (Stream<Path> s = Files.list(in.toString().isEmpty() ? Path.of(".") : in)) {
            inside = s.map(p -> in.resolve(p.getFileName())).toList();
        }
        final boolean last = k == steps.length - 1;
        for (Path p : inside) {
            final boolean isFolder = Files.isDirectory(p);
            if (steps[k] == null) {
                if (isFolder) {
                    walk(p, steps, k, out, deep + 1);
                } else if (last) {
                    out.add(p);
                }
            } else if (steps[k].matcher(p.getFileName().toString()).matches()) {
                if (last) {
                    out.add(p);
                } else if (isFolder) {
                    walk(p, steps, k + 1, out, deep + 1);
                }
            }
        }
        if (steps[k] == null && !last) {
            walk(in, steps, k + 1, out, deep);
        }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // What they are
    // ------------------------------------------------------------------------------------------------------------------

    /** What kind of file one is: by how it begins, and when that says nothing by its name. */
    private static Kind kind(Place p) throws IOException {
        final long[] size = {0};
        final byte[] b = p.ask(s -> {
            size[0] = s.size;
            return s.read(0, Math.min(64, s.size));
        });
        if (Codec.found(b, b.length) == null || b.length >= 4 && Bytes.int4(b, 0) == 0x184D2204) {
            final String text = new String(b, StandardCharsets.ISO_8859_1);
            if (text.startsWith("SHEAF\1\r\n")) {
                return Kind.SHEAF;
            }
            if (text.startsWith("PAR1") || text.startsWith("PARE")) {
                return Kind.PARQUET;
            }
            if (text.startsWith("ARROW1") || b.length >= 8 && Bytes.int4(b, 0) == -1 && Bytes.int4(b, 4) > 0 && Bytes.int4(b, 4) % 8 == 0) {
                return Kind.FEATHER;
            }
            if (text.startsWith("\u0093NUMPY") || text.startsWith("PK\3\4") && !ending(p.where).equals("zip")) {
                return Kind.NUMPY;
            }
            if (text.startsWith("Obj\1")) {
                return Kind.AVRO;
            }
            if (text.startsWith("root")) {
                final Kind k = byName(p.where);
                return k == Kind.HEPMC ? k : Kind.ROOT;
            }
            if (b.length > 9 && b[8] == '{' && Bytes.long8(b, 0) > 1 && Bytes.long8(b, 0) <= size[0] - 8) {
                return Kind.TENSORS;
            }
        }
        final Kind said = byName(p.where);
        if (size[0] == 0 && (said == null || !said.isText())) {
            throw new IOException(p.where + " is empty");
        }
        final byte[] head = p.head(1 << 16);
        final DataFormats.Sniff sniff = DataFormats.sniff(head, p.where);
        switch (sniff.kind()) {
            case HEPMC2, HEPMC3 -> {
                return Kind.HEPMC;
            }
            case LHEF -> {
                return Kind.LHE;
            }
            case YODA, SLHA, LHAPDF_INFO, LHAPDF_GRID, HEPDATA, HDF5, BINARY -> {
                if (said == null || !said.isText() && said != Kind.HEPMC && said != Kind.LHE || sniff.kind() == DataFormats.Kind.BINARY) {
                    throw new IOException(p.where + " is not a file of arrays known here: " + sniff.describe());
                }
            }
            default -> {
                // its name says it, or what comes first
            }
        }
        if (said != null && (said.isText() || said == Kind.HEPMC || said == Kind.LHE)) {
            return said;
        }
        final String first = new String(head, StandardCharsets.UTF_8).stripLeading();
        if (first.startsWith("{") || first.startsWith("[")) {
            return Kind.JSON;
        }
        if (sniff.kind() == DataFormats.Kind.CSV || first.isEmpty()) {
            return Kind.CSV;
        }
        throw new IOException("what " + p.where + " holds is not known (" + sniff.describe() + "): say it with format=\"csv\", \"json\"...");
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Reading
    // ------------------------------------------------------------------------------------------------------------------

    /** The array of a file; what is known of its blocks of rows, null when that is nothing; and what lets the file go. */
    private record Opened(Sheaf array, Bounds.Blocks blocks, Runnable release) {
        Opened(Sheaf array) {
            this(array, null, () -> { });
        }
    }

    private static Opened open(Kind k, Place p, Call c) throws IOException {
        final boolean where = c.given("where");
        return switch (k) {
            case SHEAF -> {
                final Bytes.Source s = p.source();
                yield new Opened(Pack.read(s), where ? Pack.blocks(s) : null, s::close);
            }
            case PARQUET -> {
                final Bytes.Source s = p.source();
                final List<Integer> groups = c.given("row_groups") ? Arrays.stream(c.shape("row_groups")).boxed().toList() : null;
                final Parquet.File f = new Parquet.File(s, groups);
                yield new Opened(f.array(), where ? f.blocks() : null, s::close);
            }
            case FEATHER -> {
                final Bytes.Source s = p.source();
                yield new Opened(Arrow.read(s), null, s::close);
            }
            case NUMPY -> {
                final byte[] b = p.all();
                yield new Opened(b.length > 1 && b[0] == 'P' && b[1] == 'K' ? Npy.readZip(b) : Npy.read(b));
            }
            case TENSORS -> {
                final Bytes.Source s = p.source();
                yield new Opened(Pack.readTensors(s), null, s::close);
            }
            case AVRO -> {
                final Bytes.Source s = p.source();
                final Sheaf x = Avro.read(s);
                yield new Opened(c.given("limit_entries") && c.integer("limit_entries") < x.length() ? x.slice(Sheaf.range(null, c.whole("limit_entries"), null)) : x,
                    null, s::close);
            }
            case ROOT -> new Opened(Trees.read(p.isRemote() ? p.where : p.file().toString(), c.given("tree") ? c.text("tree") : p.inside));
            case HEPMC -> new Opened(Events.hepmc(p.file().toString(), c.given("limit") ? c.integer("limit") : Integer.MAX_VALUE, c.integer("skip")));
            case LHE -> new Opened(Events.lhe(p.file().toString(), c.given("limit") ? c.integer("limit") : Integer.MAX_VALUE, c.integer("skip")));
            case JSON -> new Opened(json(p, c));
            case CSV -> new Opened(csv(p, c));
        };
    }

    private static Sheaf json(Place p, Call c) throws IOException {
        final boolean lines = c.given("line_delimited") ? c.flag("line_delimited") : areLines(p);
        Type t = null;
        if (c.given("schema")) {
            t = c.value("schema") instanceof Map<?, ?> m ? JsonIO.schema(m, !lines) : c.type("schema");
        }
        final List<String> z = c.names("complex_record_fields");
        if (z != null && z.size() != 2) {
            throw new IllegalArgumentException("complex_record_fields are two names, those of the real and the imaginary part");
        }
        final JsonIO.Style style = new JsonIO.Style(lines, c.text("nan_string"), c.text("posinf_string"), c.text("neginf_string"), z == null ? null : z.get(0),
            z == null ? null : z.get(1), t, 0);
        if (lines) {
            final Bytes.Source s = p.codec() == null ? p.source() : Bytes.Source.of(p.plain(), p.where);
            try {
                return Sheaf.of(JsonIO.readLines(s, style));
            } finally {
                s.close();
            }
        }
        try (InputStream in = p.stream()) {
            return Sheaf.of(JsonIO.read(in, style));
        }
    }

    /** Whether there is one document to a line: the first ends, and another follows on a line after it. */
    private static boolean areLines(Place p) throws IOException {
        final String e = ending(p.where);
        if (p.bytes == null && (e.equals("jsonl") || e.equals("ndjson"))) {
            return true;
        }
        final byte[] b = p.head(1 << 20);
        int i = 0;
        while (i < b.length && b[i] >= 0 && b[i] <= ' ') {
            i++;
        }
        if (i == b.length) {
            // no document at all
            return true;
        }
        int deep = 0;
        boolean quoted = false;
        boolean over = false;
        boolean line = false;
        for (; i < b.length; i++) {
            final byte ch = b[i];
            if (over) {
                if (ch == '\n') {
                    line = true;
                } else if (ch > ' ' || ch < 0) {
                    return line;
                }
            } else if (quoted) {
                if (ch == '\\') {
                    i++;
                } else if (ch == '"') {
                    quoted = false;
                    over = deep == 0;
                }
            } else if (ch == '"') {
                quoted = true;
            } else if (ch == '{' || ch == '[') {
                deep++;
            } else if (ch == '}' || ch == ']') {
                over = --deep <= 0;
            } else if (deep == 0 && ch >= 0 && ch <= ' ') {
                over = true;
                line = ch == '\n';
            }
        }
        return false;
    }

    private static int separator(Call c) {
        final String s = c.text("sep");
        if (s == null) {
            return 0;
        }
        return switch (s) {
            case "\\t", "tab" -> '\t';
            case "blank", "space", "\\s+" -> ' ';
            default -> {
                if (s.length() != 1 || s.charAt(0) > 127 || s.charAt(0) == '"' || s.charAt(0) == '\n') {
                    throw new IllegalArgumentException("what is between cells is one character, not '" + s + "'");
                }
                yield s.charAt(0);
            }
        };
    }

    private static Sheaf csv(Place p, Call c) throws IOException {
        final Map<String, Type> types = new LinkedHashMap<>();
        if (c.value("types") instanceof Type.Shaped || c.value("types") instanceof String) {
            if (!(c.type("types") instanceof Type.Rec r) || r.names() == null) {
                throw new IllegalArgumentException("the types of a table are those of its columns: {\"pt\": \"float32\"}, or a type such as \"{pt: float32}\"");
            }
            for (int i = 0; i < r.types().size(); i++) {
                types.put(r.names().get(i), r.types().get(i));
            }
        } else {
            c.map("types").forEach((k, v) -> types.put(k, v instanceof Type t ? t : v instanceof Type.Shaped s ? s.of() : Type.of(v.toString())));
        }
        final String quote = c.text("quote");
        final byte[] b = p.plain();
        return Csv.read(b, b.length, new Csv.Style(separator(c), c.given("header") ? c.flag("header") : null, c.names("names"), Csv.missing(c.names("missing")),
            quote == null || quote.isEmpty() ? 0 : quote.charAt(0), c.text("comment"), c.integer("skip"), c.given("limit") ? c.integer("limit") : -1, types,
            c.given("where") ? null : c.names("columns"), c.flag("nested") ? "." : ""));
    }

    /** The array of a source: every file opened, those of several one after another, then the rows and the columns that are wanted. */
    private static Sheaf array(Kind k, Call c) throws IOException {
        final List<Place> places = places(c.value("source"), k);
        final Opened[] all = new Opened[places.size()];
        try {
            Par.loop(all.length, 1, (lo, hi) -> {
                for (int i = lo; i < hi; i++) {
                    final Place p = places.get(i);
                    try {
                        all[i] = open(k, p, c);
                        if (all.length > 4) {
                            // opened again when something is read from it
                            all[i].release.run();
                        }
                    } catch (IOException e) {
                        throw new UncheckedIOException(e);
                    } catch (IllegalArgumentException e) {
                        throw all.length == 1 || e.getMessage() != null && e.getMessage().contains(p.where) ? e : new IllegalArgumentException(p.where + ": " + e.getMessage(), e);
                    }
                }
            });
        } catch (UncheckedIOException e) {
            throw e.getCause();
        }
        return chosen(joined(List.of(all), places), c.value("where"), c.names("columns"));
    }

    /** Several files as one: of the type that has what each of them has, and a column for what the folders say. */
    private static Opened joined(List<Opened> parts, List<Place> places) {
        final Set<String> keys = new LinkedHashSet<>();
        places.forEach(p -> keys.addAll(p.keys.keySet()));
        if (parts.size() == 1 && keys.isEmpty()) {
            return parts.get(0);
        }
        Type t = new Type.Unknown(Meta.NONE);
        for (Opened o : parts) {
            t = Stored.common(t, o.array.type());
        }
        final int[] starts = Stored.starts(parts.stream().mapToInt(o -> o.array.layout().length).toArray());
        final int n = starts[starts.length - 1];
        final List<Layout> columns = new ArrayList<>();
        final List<String> names = new ArrayList<>();
        Meta meta = Meta.NONE;
        boolean tuple = false;
        if (t instanceof Type.Rec r) {
            tuple = r.names() == null;
            meta = r.meta();
            for (int f = 0; f < r.types().size(); f++) {
                final String name = r.names() == null ? Integer.toString(f) : r.names().get(f);
                final Type to = r.types().get(f);
                names.add(name);
                columns.add(Stored.pieces(to, starts, name, (k, wanted) -> {
                    final Layout.Fields x = (Layout.Fields) parts.get(k).array.layout().now();
                    final int i = x.find(name);
                    return i < 0 ? Layout.options(Index.constant(Index.NOWHERE, x.length), Shapes.empty(to instanceof Type.Opt o ? o.of() : to))
                        : Stored.widened(got(x.contents.get(i), wanted), to);
                }));
            }
        } else {
            final Type to = t;
            final Layout x = Stored.pieces(to, starts, "", (k, wanted) -> Stored.widened(got(parts.get(k).array.layout(), wanted), to));
            if (keys.isEmpty()) {
                return new Opened(Sheaf.of(x).noting(parts.get(0).array.notes()));
            }
            names.add("values");
            columns.add(x);
        }
        final List<Map<String, Object>> said = new ArrayList<>();
        places.forEach(p -> said.add(new LinkedHashMap<>()));
        for (String key : keys) {
            if (names.contains(key)) {
                continue;
            }
            tuple = false;
            names.add(key);
            columns.add(constant(key, places, starts, said));
        }
        final Sheaf x = Sheaf.of(new Layout.Fields(tuple ? null : names, columns, n, meta)).noting(parts.get(0).array.notes());
        if (parts.stream().noneMatch(o -> o.blocks != null) && keys.isEmpty()) {
            return new Opened(x);
        }
        final List<Bounds.Blocks> blocks = new ArrayList<>();
        for (int i = 0; i < parts.size(); i++) {
            final Bounds.Blocks b = parts.get(i).blocks != null ? parts.get(i).blocks : new Bounds.Blocks(new int[] {0, starts[i + 1] - starts[i]}, (k, path) -> null);
            blocks.add(b.with(said.get(i)));
        }
        return new Opened(x, Bounds.Blocks.joined(blocks), () -> { });
    }

    private static Layout got(Layout x, String wanted) {
        return x instanceof Layout.Later l ? l.get(wanted) : x;
    }

    /** What folders say, the same for all rows of a file: integers if they all are, real numbers, or words. */
    private static Layout constant(String key, List<Place> places, int[] starts, List<Map<String, Object>> said) {
        final List<String> words = places.stream().map(p -> p.keys.get(key)).toList();
        final List<String> some = words.stream().filter(w -> w != null).toList();
        final boolean whole = some.stream().allMatch(w -> w.matches("-?(0|[1-9]\\d{0,17})"));
        final boolean real = some.stream().allMatch(w -> w.matches("[-+]?(\\d+\\.?\\d*|\\.\\d+)([eE][-+]?\\d+)?"));
        final Object[] values = words.stream().map(w -> w == null ? null : whole ? (Object) Long.valueOf(w) : real ? (Object) Double.valueOf(w) : w).toArray();
        for (int i = 0; i < values.length; i++) {
            said.get(i).put(key, values[i]);
        }
        final Layout each = Sheaf.of(Arrays.asList(values)).layout();
        return Stored.pieces(each.type(), starts, key, (k, wanted) -> each.take(Index.constant(k, starts[k + 1] - starts[k])));
    }

    /** The answer to a condition for each of so many rows; none where it is missing. */
    static Column truth(Sheaf s, int rows) {
        final Layout y = s.layout().now();
        final Layout x = y instanceof Layout.Options o ? o.content.now() : y;
        if (s.isSingle() || !(x instanceof Layout.Numbers n) || !n.column.type.isBool() || y.length != rows) {
            throw new IllegalArgumentException("a condition on rows is true or false once for each of them, not " + s.typeText()
                + (y.type().most() > 1 ? ": any(..., axis=1) or max(..., axis=1) makes one answer of each list" : ""));
        }
        if (!(y instanceof Layout.Options o)) {
            return n.column;
        }
        final byte[] all = new byte[rows];
        for (int i = 0; i < rows; i++) {
            all[i] = (byte) (o.index.at(i) >= 0 && n.column.truth(o.index.at(i)) ? 1 : 0);
        }
        return Column.of(DType.BOOL, all);
    }

    private static Sheaf chosen(Opened o, Object where, List<String> columns) {
        Sheaf x = o.array;
        if (where != null) {
            if (x.isSingle()) {
                throw new IllegalArgumentException("one element has no rows to choose from");
            }
            final Index some = where instanceof String s && o.blocks != null ? Bounds.rows(Lang.parse(s), x.type(), o.blocks) : null;
            final Sheaf y = some == null ? x : x.part(x.layout().take(some));
            final Object said = switch (where) {
                case String s -> Lang.inside(y).run(s);
                case Lang.Function f -> f.call(List.of(y), Map.of());
                default -> throw new IllegalArgumentException("where is a condition such as \"MET > 100\", or a function that answers one, not " + Lang.text(where));
            };
            final Column t = truth(Sheaf.of(said), y.length());
            final Grow.Ints hits = new Grow.Ints();
            for (int i = 0; i < t.length; i++) {
                if (t.truth(i)) {
                    hits.add(some == null ? i : some.at(i));
                }
            }
            x = x.part(x.layout().take(Index.of(hits.array())));
        }
        return columns == null ? x : x.part(Stored.only(x.layout(), columns));
    }

    /** A file whose kind is found from what is in it, the options being those of the function that reads it. */
    private static Object read(Object source, String format, Map<String, Object> options) throws IOException {
        Kind k = format == null ? null : Kind.named(format);
        if (format != null && k == null) {
            throw Kind.unknown(format);
        }
        final List<Place> places = places(source, k);
        return Catalog.call((k == null ? kind(places.get(0)) : k).reader, List.of(places), options);
    }

    static Sheaf open(String source, Map<String, Object> options) throws IOException {
        return Sheaf.of(read(source, null, options));
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Describing
    // ------------------------------------------------------------------------------------------------------------------

    /** What a source is and holds, as far as that is known without its values. */
    private static Map<String, Object> describe(Object source, String format) throws IOException {
        final Kind said = format == null ? null : Kind.named(format);
        if (format != null && said == null) {
            throw Kind.unknown(format);
        }
        final List<Place> places = places(source, said);
        final Place p = places.get(0);
        final Kind k = said != null ? said : kind(p);
        final Map<String, Object> m = new LinkedHashMap<>();
        if (places.size() > 1) {
            final Sheaf x = Sheaf.of(Catalog.call(k.reader, places));
            long size = 0;
            for (Place q : places) {
                size += q.bytes != null ? q.bytes.length : q.isRemote() ? 0 : Files.size(Path.of(q.where));
            }
            m.put("files", (long) places.size());
            m.put("first", p.where);
            m.put("last", places.get(places.size() - 1).where);
            m.put("format", k.label);
            m.put("size", size);
            m.put("rows", (long) x.length());
            m.put("type", x.type().text());
            return m;
        }
        m.put("file", p.where);
        m.put("format", k.label);
        m.put("size", p.ask(s -> s.size));
        final String codec = p.codec();
        if (codec != null) {
            m.put("compression", codec);
        }
        switch (k) {
            case PARQUET -> ends(p).forEach(m::putIfAbsent);
            case SHEAF -> p.ask(Pack::describe).forEach(m::putIfAbsent);
            case ROOT -> m.put("trees", Trees.describe(p.isRemote() ? p.where : p.file().toString()));
            default -> {
                final Sheaf x = Sheaf.of(Catalog.call(k.reader, places));
                if (!x.isSingle()) {
                    m.put("rows", (long) x.length());
                }
                m.put("type", x.type().text());
                x.notes().forEach((a, b) -> m.putIfAbsent(a, b));
            }
        }
        return m;
    }

    private static Map<String, Object> ends(Place p) throws IOException {
        final Bytes.Source s = p.source();
        try {
            return new Parquet.File(s, null).describe();
        } finally {
            s.close();
        }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Writing
    // ------------------------------------------------------------------------------------------------------------------

    private interface Save {
        void to(OutputStream out) throws IOException;
    }

    private interface Put {
        void to(Path p) throws IOException;
    }

    /** Written beside its place and moved there when it is complete: what was there is never half of one and half of the other. */
    private static String atomically(String place, Put put) throws IOException {
        final Path given = path(place);
        if (given == null || isAddress(place)) {
            throw new IOException("files are written to this machine, not to '" + place + "'");
        }
        final Path p = given.toAbsolutePath();
        if (Files.isDirectory(p)) {
            throw new IOException(p + " is a folder: say what the file is called");
        }
        if (p.getParent() != null && !Files.isDirectory(p.getParent())) {
            throw new IOException("there is no folder " + p.getParent());
        }
        final Path beside = p.resolveSibling("." + p.getFileName() + "." + Long.toHexString(System.nanoTime()) + ".part");
        try {
            put.to(beside);
            Bytes.Source.keep(p);
            replace(beside, p);
        } finally {
            Files.deleteIfExists(beside);
        }
        return given.toString();
    }

    /**
     * Moves a file to its place in one step. Where a file that is open cannot be replaced, it is moved aside first: arrays that
     * still read from it go on doing so, and it is gone when they are.
     */
    private static void replace(Path from, Path to) throws IOException {
        for (int k = 0; ; k++) {
            try {
                Files.move(from, to, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                return;
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(from, to, StandardCopyOption.REPLACE_EXISTING);
                return;
            } catch (FileSystemException e) {
                final Path aside = to.resolveSibling("." + to.getFileName() + "." + Long.toHexString(System.nanoTime()) + ".old");
                try {
                    Files.move(to, aside, StandardCopyOption.ATOMIC_MOVE);
                    try {
                        Files.move(from, to, StandardCopyOption.ATOMIC_MOVE);
                    } catch (IOException f) {
                        Files.move(aside, to, StandardCopyOption.ATOMIC_MOVE);
                        throw f;
                    }
                    try {
                        Files.delete(aside);
                    } catch (IOException f) {
                        aside.toFile().deleteOnExit();
                    }
                    return;
                } catch (IOException f) {
                    // what looks through new files has one open for a moment only
                    if (k == 5) {
                        throw new IOException(to + " could not be replaced: another program has it open", e);
                    }
                    try {
                        Thread.sleep(20L << k);
                    } catch (InterruptedException g) {
                        Thread.currentThread().interrupt();
                        throw new IOException("interrupted", g);
                    }
                }
            }
        }
    }

    /** Written after what a file has, for formats that leave that where it is. */
    private static String after(String place, Put put) throws IOException {
        final Path p = path(place);
        put.to(p);
        Bytes.Source.grown(p);
        return p.toString();
    }

    private static String save(String place, boolean text, Save save) throws IOException {
        return atomically(place, p -> {
            final String e = place.toLowerCase(Locale.ROOT);
            final String last = e.substring(e.lastIndexOf('.') + 1);
            try (OutputStream out = new BufferedOutputStream(Files.newOutputStream(p), 1 << 16)) {
                if (!text || !PACKED.contains(last)) {
                    save.to(out);
                } else if (last.equals("gz")) {
                    try (GZIPOutputStream z = new GZIPOutputStream(out, 1 << 16)) {
                        save.to(z);
                    }
                } else if (last.startsWith("zst")) {
                    final ByteArrayOutputStream all = new ByteArrayOutputStream(1 << 16);
                    save.to(all);
                    out.write(Codec.encode("zstd", all.toByteArray(), 0, all.size()));
                } else {
                    throw new IllegalArgumentException("text is written compressed as .gz or .zst, not as ." + last);
                }
            }
        });
    }

    private static byte[] bytes(Save save) throws IOException {
        final ByteArrayOutputStream out = new ByteArrayOutputStream(1 << 16);
        save.to(out);
        return out.toByteArray();
    }

    /** To the file that is said, and its name is the answer; the bytes when none is. */
    private static Object saved(Call c, Save save) throws IOException {
        return c.given("path") ? save(c.text("path"), false, save) : bytes(save);
    }

    /** The same for bytes that are there. */
    static Object saved(Call c, byte[] all) throws IOException {
        return c.given("path") ? save(c.text("path"), false, out -> out.write(all)) : all;
    }

    private static Object written(Call c, Save save) throws IOException {
        return c.given("path") ? save(c.text("path"), true, save) : new String(bytes(save), StandardCharsets.UTF_8);
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Parquet
    // ------------------------------------------------------------------------------------------------------------------

    private static ParquetWriter.Style parquet(Call c, boolean rows) {
        final Map<String, String> ways = new LinkedHashMap<>();
        if (c.given("encodings")) {
            if (c.value("encodings") instanceof String s) {
                ways.put("*", s);
            } else {
                c.map("encodings").forEach((k, v) -> ways.put(k, v.toString()));
            }
        }
        final String codec = c.text("compression");
        return new ParquetWriter.Style(codec == null || codec.equals("uncompressed") ? "none" : codec, rows ? c.integer("rows") : Integer.MAX_VALUE,
            c.integer("page_bytes"), c.integer("page_version"), ways, c.flag("notes"));
    }

    private static Object toParquet(Call c) throws IOException {
        final ParquetWriter.Style style = parquet(c, true);
        final Sheaf x = c.array("array");
        if (!c.given("partition_by")) {
            return saved(c, out -> {
                final ParquetWriter w = new ParquetWriter(out, style);
                w.write(x);
                w.finish();
            });
        }
        if (!c.given("path")) {
            throw new IllegalArgumentException("to_parquet: rows are parted into the files of a folder, which path says");
        }
        final List<String> by = c.names("partition_by");
        final List<Layout> parts = by.stream().map(b -> Slicer.field(x.layout(), b)).toList();
        final Layout.Coded which = Groups.encode(Groups.key(parts));
        Layout rest = x.layout();
        for (String b : by) {
            rest = ((Sheaf) Catalog.call("without_field", Sheaf.of(rest), b)).layout();
        }
        // the rows of each group, in the order they are in
        final int groups = which.dictionary.length;
        final int[] at = new int[groups + 1];
        for (int i = 0; i < which.length; i++) {
            at[which.codes.at(i) + 1]++;
        }
        for (int g = 0; g < groups; g++) {
            at[g + 1] += at[g];
        }
        final int[] next = at.clone();
        final int[] rows = new int[which.length];
        for (int i = 0; i < rows.length; i++) {
            rows[next[which.codes.at(i)]++] = i;
        }
        final Path base = path(c.text("path"));
        final List<Object> files = new ArrayList<>();
        for (int g = 0; g < groups; g++) {
            Path in = base;
            for (int b = 0; b < by.size(); b++) {
                final Object v = parts.get(b).get(rows[at[g]]);
                if (v instanceof Sheaf || v instanceof Map<?, ?> || v instanceof List<?>) {
                    throw new IllegalArgumentException("folders are named by numbers and words, not by " + parts.get(b).type().text());
                }
                in = in.resolve(coded(by.get(b)) + "=" + (v == null ? NOTHING : coded(v.toString())));
            }
            Files.createDirectories(in);
            final Sheaf part = x.part(rest.take(Index.of(Arrays.copyOfRange(rows, at[g], at[g + 1]))));
            files.add(save(in.resolve("part-0.parquet").toString(), false, out -> {
                final ParquetWriter w = new ParquetWriter(out, style);
                w.write(part);
                w.finish();
            }));
        }
        return files;
    }

    private static String coded(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8).replace("+", " ").replace("*", "%2A");
    }

    /** The ends of all files of a folder in one, and what they have in common in another. */
    private static Object dataset(Call c) throws IOException {
        final Path base = path(c.text("folder"));
        if (base == null || !Files.isDirectory(base)) {
            throw new IOException("there is no folder " + c.text("folder"));
        }
        final List<Place> places = new ArrayList<>();
        if (c.given("filenames")) {
            for (String f : c.names("filenames")) {
                gather(base.resolve(f).toString(), Kind.PARQUET, places);
            }
        } else {
            folder(base, Kind.PARQUET, places);
        }
        Thrift.Struct all = null;
        byte[] schema = null;
        long rows = 0;
        final List<Object> groups = new ArrayList<>();
        for (Place p : places) {
            final Bytes.Source from = p.source();
            final Parquet.File f;
            try {
                f = new Parquet.File(from, null);
            } finally {
                from.close();
            }
            final byte[] s = Thrift.write(Thrift.struct().set(2, f.meta.list(2)));
            if (all == null) {
                all = f.meta.copy();
                schema = s;
            } else if (!Arrays.equals(schema, s)) {
                throw new IllegalArgumentException(p.where + " has other columns than " + places.get(0).where + ": they are not one table");
            }
            rows += f.meta.whole(3, 0);
            final String name = base.relativize(Path.of(p.where)).toString().replace('\\', '/');
            for (Thrift.Struct g : f.groups) {
                final List<Object> chunks = new ArrayList<>();
                for (Thrift.Struct k : g.structs(1)) {
                    chunks.add(k.copy().set(1, Thrift.text(name)));
                }
                groups.add(g.copy().set(1, chunks));
            }
        }
        final Thrift.Struct whole = all.copy().set(3, rows).set(4, groups);
        final Thrift.Struct common = all.copy().set(3, 0L).set(4, new ArrayList<>());
        final List<Object> out = new ArrayList<>();
        for (Map.Entry<String, Thrift.Struct> e : new TreeMap<>(Map.of("_metadata", whole, "_common_metadata", common)).entrySet()) {
            out.add(save(base.resolve(e.getKey()).toString(), false, o -> {
                o.write("PAR1".getBytes(StandardCharsets.ISO_8859_1));
                ParquetWriter.end(e.getValue(), o::write);
            }));
        }
        return out;
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Buffers
    // ------------------------------------------------------------------------------------------------------------------

    private static ByteOrder order(Call c) {
        return switch (c.text("byteorder")) {
            case "<", "little" -> ByteOrder.LITTLE_ENDIAN;
            case ">", "big" -> ByteOrder.BIG_ENDIAN;
            default -> throw new IllegalArgumentException("the order of bytes is \"<\" or \">\", not \"" + c.text("byteorder") + "\"");
        };
    }

    /**
     * The map given to to_buffers, filled as {@code container[key] = buffer} fills it in Python. What its owner declared it to hold is
     * not known here: its own put is called, and a map that takes no names or no arrays says so itself.
     */
    private record Container(Map<?, ?> map) {
        private static final MethodHandle PUT = found();

        private static MethodHandle found() {
            try {
                return MethodHandles.publicLookup().findVirtual(Map.class, "put", MethodType.methodType(Object.class, Object.class, Object.class));
            } catch (ReflectiveOperationException e) {
                throw new ExceptionInInitializerError(e);
            }
        }

        void put(String key, Object buffer) {
            try {
                PUT.invoke(map, key, buffer);
            } catch (RuntimeException | Error e) {
                throw e;
            } catch (Throwable e) {
                throw new IllegalStateException(e);
            }
        }
    }

    private static Object toBuffers(Call c) {
        final Layout x = c.layout("array");
        final Buffers.Parts p = Buffers.apart(x, c.text("buffer_key"), c.text("form_key"), c.integer("id_start"));
        final ByteOrder order = order(c);
        final Container to = new Container(c.given("container") ? c.entries("container") : new JsonObject());
        p.buffers().forEach((k, v) -> to.put(k, order == ByteOrder.BIG_ENDIAN ? Bytes.of(v, order) : Sheaf.of(new Layout.Numbers(v))));
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put("form", p.form());
        out.put("length", (long) p.length());
        out.put("container", to.map());
        return out;
    }

    // ------------------------------------------------------------------------------------------------------------------
    // ROOT
    // ------------------------------------------------------------------------------------------------------------------

    private static Object toRoot(Call c, String kind, boolean flat) throws IOException {
        final Sheaf x = c.array("array");
        final String tree = c.text("tree");
        final String codec = c.has("compression") && c.given("compression") ? c.text("compression") : null;
        final String title = c.has("title") && c.given("title") ? c.text("title") : "";
        final Put put = switch (kind) {
            case "ttree", "tree" -> {
                final int setting = codec == null || codec.equals("zlib") ? 101 : codec.equals("none") ? 0 : codec.matches("zlib-[1-9]") ? 100 + codec.charAt(5) - '0' : -1;
                if (setting < 0) {
                    throw new IllegalArgumentException("a tree is packed with zlib (zlib-1 to zlib-9) or none, not with '" + codec + "': kind=\"rntuple\" has zstd and lz4");
                }
                yield p -> TreeOut.write(x, p, tree, title, c.has("append") && c.flag("append"), setting);
            }
            case "rntuple", "ntuple" -> p -> NtupleOut.write(x, p, tree, c.has("append") && c.flag("append"),
                new NtupleOut.Style(codec == null ? "zstd" : codec, NtupleOut.Style.USUAL.cluster(), NtupleOut.Style.USUAL.page(), flat, title));
            default -> throw new IllegalArgumentException("a file of ROOT holds a \"ttree\" or an \"rntuple\", not a \"" + kind + "\"");
        };
        final String place = c.text("path");
        return c.has("append") && c.flag("append") && path(place) != null && Files.exists(path(place)) ? after(place, put) : atomically(place, put);
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Their functions
    // ------------------------------------------------------------------------------------------------------------------

    private static void reads(Kind k, String signature, String help) {
        Catalog.file(k.reader, signature, help, c -> array(k, c));
    }

    private static final String SOURCE = " A source is a file, a folder, a pattern such as \"run*/part?.parquet\", an address, \"archive.zip#member\", bytes, or a list of these.";
    private static final String CHOICE = " columns are names or patterns (\"Muon.*\"); where is a condition on the rows: blocks that cannot meet it are not read.";

    static void define() {
        Catalog.file("read", "source, columns=None, where=None, format=None, **options", "An array from files of any kind, found from what is in them; the options "
            + "are those of the function that reads the kind." + SOURCE + CHOICE, c -> {
                final Map<String, Object> m = new LinkedHashMap<>(c.map("options"));
                for (String s : List.of("columns", "where")) {
                    if (c.given(s)) {
                        m.put(s, c.value(s));
                    }
                }
                return read(c.value("source"), c.text("format"), m);
            });
        Catalog.also("read", "open");
        Catalog.file("write", "array, path, format=None, **options", "An array to a file of the kind its name says (.sheaf, .parquet, .feather, .root, .npy, .avro, .json, "
            + ".csv...); the options are those of the function that writes the kind.", c -> {
                final String place = c.text("path");
                final Kind k = c.given("format") ? Kind.named(c.text("format")) : byName(place);
                if (k == null || k.writer == null) {
                    throw c.given("format") ? Kind.unknown(c.text("format")) : new IllegalArgumentException("what kind of file '" + place
                        + "' is to be is not known: it ends in .sheaf, .parquet, .feather, .root, .npy, .npz, .safetensors, .avro, .json, .jsonl or .csv, or format says it");
                }
                final Map<String, Object> m = new LinkedHashMap<>(c.map("options"));
                m.put("path", place);
                return Catalog.call(k.writer, List.of(c.value("array")), m);
            });
        Catalog.file("describe", "source, format=None", "What is in files as far as that is known without reading them: their type, rows, columns, blocks, compression.",
            c -> describe(c.value("source"), c.text("format")));

        reads(Kind.SHEAF, "source, columns=None, where=None", "An array from Sphere's own files, exactly as it was written." + CHOICE);
        Catalog.file("to_sheaf", "array, path, append=False, compression=\"zstd\", rows=1048576", "An array of any type to Sphere's own file, in parts of so many rows, "
            + "each buffer in the form that comes out smallest; or more rows to a file there is.", c -> {
                final Put put = p -> Pack.write(c.array("array"), p, c.flag("append"), c.given("compression") ? c.text("compression") : "none", c.integer("rows"));
                final Path p = path(c.text("path"));
                return c.flag("append") && p != null && Files.exists(p) ? after(c.text("path"), put) : atomically(c.text("path"), put);
            });

        reads(Kind.PARQUET, "source, columns=None, where=None, row_groups=None", "An array from Parquet files, nested or not, of any writer." + SOURCE + CHOICE);
        Catalog.file("to_parquet", "array, path=None, compression=\"zstd\", rows=1048576, page_bytes=1048576, page_version=1, encodings=None, partition_by=None, notes=True",
            "An array to a Parquet file, the way each column is packed being the one that comes out smallest, or as encodings say (plain, dictionary, differences, split, "
            + "lengths, shared); partition_by makes a folder of files for each value of some columns. The bytes when there is no path.", Formats::toParquet);
        Catalog.file("to_parquet_row_groups", "arrays, path=None, compression=\"zstd\", page_bytes=1048576, page_version=1, encodings=None, notes=True",
            "Arrays of one type to a Parquet file, a group of rows for each.", c -> saved(c, out -> {
                final ParquetWriter w = new ParquetWriter(out, parquet(c, false));
                for (Sheaf s : c.arrays("arrays")) {
                    w.write(s);
                }
                w.finish();
            }));
        Catalog.file("to_parquet_dataset", "folder, filenames=None", "Makes one table of the Parquet files of a folder: a _metadata file with what the end of each says, and a "
            + "_common_metadata.", Formats::dataset);
        Catalog.file("metadata_from_parquet", "source", "What the end of a Parquet file says: rows, groups, columns, how each is packed and how small it became.", c -> {
            return ends(places(c.value("source"), Kind.PARQUET).get(0));
        });

        reads(Kind.FEATHER, "source, columns=None, where=None", "An array from Arrow files or streams." + SOURCE);
        Catalog.file("to_feather", "array, path=None, compression=\"lz4\", rows=65536", "An array to an Arrow file, in batches of so many rows.",
            c -> saved(c, out -> Arrow.write(c.array("array"), out, true, c.text("compression"), c.integer("rows"))));
        Catalog.file("from_arrow", "source, columns=None, where=None", "An array from what Arrow's libraries give each other: the bytes of a stream or a file.", c -> array(Kind.FEATHER, c));
        for (String name : List.of("to_arrow", "to_arrow_table")) {
            Catalog.file(name, "array, path=None, compression=None, rows=1048576", "An array as a stream Arrow's libraries read" + (name.endsWith("table") ? " as a table: a column for each field."
                : "."), c -> saved(c, out -> Arrow.write(c.array("array"), out, false, c.text("compression"), c.integer("rows"))));
        }
        Catalog.file("from_arrow_schema", "schema", "The type of arrays of an Arrow schema, given by the bytes of one or of a stream or a file.",
            c -> {
                final Bytes.Source s = places(c.value("schema"), Kind.FEATHER).get(0).source();
                try {
                    return Arrow.schema(s).text();
                } finally {
                    s.close();
                }
            });
        Catalog.file("to_arrow_schema", "array", "The Arrow schema of an array, as bytes.", c -> Arrow.schema(Stored.table(c.array("array"), true)));

        Catalog.file("form", "array", "How the buffers of an array make it: nested classes of layouts, the form of its other exchanges.", c -> Buffers.apart(c.layout("array"),
            "{form_key}-{attribute}", "node{id}", 0).form());
        Catalog.file("to_buffers", "array, container=None, buffer_key=\"{form_key}-{attribute}\", form_key=\"node{id}\", id_start=0, byteorder=\"<\"",
            "An array taken apart: its form, its length, and a container of one-dimensional buffers by name.", Formats::toBuffers);
        Catalog.file("from_buffers", "form, length, container, buffer_key=\"{form_key}-{attribute}\", byteorder=\"<\"", "An array from its buffers, arrays or bytes, and the form "
            + "that says how they make it. Nothing is copied that need not be, and it is checked that all of it holds together.", c -> {
                final Object form = c.value("form") instanceof String s ? Json.parse(s) : c.value("form");
                final Sheaf x = Sheaf.of(Buffers.together(form, c.whole("length"), Buffers.of(c.entries("container")), c.text("buffer_key"), order(c)));
                final String wrong = x.invalid();
                if (wrong != null) {
                    throw new IllegalArgumentException("the buffers do not make an array: " + wrong);
                }
                return x;
            });

        Catalog.file("from_npy", "source, columns=None, where=None", "An array from .npy files, or the arrays of an .npz file as the fields of one record. An array is given back as it is.",
            c -> c.value("source") instanceof Sheaf s && !(s.type().least() == 1 && s.layout().now() instanceof Layout.Text) ? s : array(Kind.NUMPY, c));
        Catalog.also("from_npy", "from_numpy");
        Catalog.file("to_npy", "array, path=None, compressed=False", "An array of fixed dimensions to an .npy file; the fields of records, or of one, each to an array of an "
            + ".npz file. The bytes when there is no path.", c -> {
                final Sheaf x = c.array("array");
                final boolean zip = c.given("path") ? ending(c.text("path")).equals("npz") : x.isSingle() && x.layout().now() instanceof Layout.Fields;
                if (!zip) {
                    return saved(c, out -> out.write(Npy.write(x)));
                }
                final Map<String, Sheaf> all = new LinkedHashMap<>();
                if (x.layout().now() instanceof Layout.Fields f) {
                    for (int i = 0; i < f.contents.size(); i++) {
                        all.put(f.name(i), x.field(f.name(i)));
                    }
                } else {
                    all.put("arr_0", x);
                }
                return saved(c, out -> Npy.writeZip(all, out, c.flag("compressed")));
            });
        reads(Kind.TENSORS, "source, columns=None, where=None", "An array from a .safetensors file, or the tensors of another's as the fields of one record.");
        Catalog.file("to_safetensors", "array, path=None, plain=False", "The buffers of an array of any type as tensors, with what makes it again; or plainly each field as a tensor.",
            c -> saved(c, out -> Pack.writeTensors(c.array("array"), out, c.flag("plain"))));
        reads(Kind.AVRO, "source, limit_entries=None, columns=None, where=None", "An array from Avro files.");
        Catalog.file("to_avro_file", "array, path=None, compression=\"deflate\"", "An array to an Avro file.",
            c -> saved(c, out -> Avro.write(c.array("array"), out, c.given("compression") ? c.text("compression") : "none")));

        reads(Kind.JSON, "source, line_delimited=None, schema=None, nan_string=None, posinf_string=None, neginf_string=None, complex_record_fields=None, columns=None, where=None",
            "An array from JSON, a text or files, whole or a document to a line; a schema (or a type) says what is read of it.");
        Catalog.file("to_json", "array, path=None, line_delimited=None, indent=0, nan_string=None, posinf_string=None, neginf_string=None, complex_record_fields=None",
            "An array as JSON: the text, or a file (.json, .jsonl, .json.gz...).", c -> {
                final List<String> z = c.names("complex_record_fields");
                final boolean lines = c.given("line_delimited") ? c.flag("line_delimited") : c.given("path") && Set.of("jsonl", "ndjson").contains(ending(c.text("path")));
                final JsonIO.Style style = new JsonIO.Style(lines, c.text("nan_string"), c.text("posinf_string"), c.text("neginf_string"), z == null ? null : z.get(0),
                    z == null ? null : z.get(1), null, c.integer("indent"));
                final Sheaf x = c.array("array");
                return written(c, out -> JsonIO.write(x.layout(), x.isSingle(), style, out));
            });
        reads(Kind.CSV, "source, sep=None, header=None, names=None, types=None, missing=None, quote='\"', comment=None, skip=0, limit=None, columns=None, where=None, nested=True",
            "A table from text, given or in files: what is between the cells, whether the first line has the names and the types are found when they are not said. Cells such as "
            + "[1,2] are lists, columns named a.b fields of records.");
        Catalog.file("to_csv", "array, path=None, sep=\",\", header=True, missing=None, digits=0", "An array as a table of text: records in records as columns a.b, lists as JSON. The text, "
            + "or a file (.csv, .csv.gz...).", c -> written(c, out -> Csv.write(c.array("array"), out, separator(c), c.flag("header"), c.text("missing"), c.integer("digits"))));

        Catalog.file("to_dataframe", "array, how=\"inner\", levelname=None, anonymous=\"values\", sep=\".\"", "A flat table of an array: a row for each innermost element, with the places "
            + "of the lists it is in (entry, subentry...). Columns of different lists are joined as how says: \"inner\", \"outer\" (nothing is lost), \"left\", \"right\", or None for a list "
            + "of tables.", c -> {
                List<String> levels = null;
                if (c.value("levelname") instanceof Lang.Function f) {
                    levels = new ArrayList<>();
                    for (long i = 0; i < 16; i++) {
                        levels.add(String.valueOf(Lang.plain(f.call(List.of(i), Map.of()))));
                    }
                } else if (c.given("levelname")) {
                    levels = c.names("levelname");
                }
                final List<Sheaf> all = Tables.flat(c.array("array"), c.text("how"), levels, c.text("anonymous"), c.text("sep"));
                return c.given("how") ? all.get(0) : new ArrayList<Object>(all);
            });
        Catalog.file("from_dataframe", "table, index=None, levels=None, length=None, sep=\".\"", "The nested array of a table: rows of the same places are in the same list. A table made here, "
            + "whole or cut, knows its places; index names their columns for another, whose rows are the records of lists, or levels says how deep each of its columns is.",
            c -> Tables.nested(c.array("table"), c.names("index"), c.given("levels") ? c.map("levels") : null, c.given("length") ? c.integer("length") : null, c.text("sep")));
        Catalog.file("tabulate", "array, style=\"text\", rows=None, digits=6", "An array as a table to read or to print: text, markdown, latex or html.",
            c -> Tables.written(c.array("array"), c.text("style"), c.given("rows") ? c.integer("rows") : null, c.integer("digits")));
        Catalog.file("to_raggedtensor", "array", "The numbers of nested lists and where each list ends, as {values, row_splits}, the outermost splits first.",
            c -> Tables.splits(c.layout("array")));
        Catalog.file("from_raggedtensor", "values, row_splits=None", "Nested lists from their numbers and where each list ends.", c -> {
            final Object v = c.value("values");
            final Object splits = v instanceof Map<?, ?> m && !c.given("row_splits") ? m.get("row_splits") : c.value("row_splits");
            final Sheaf values = Sheaf.of(v instanceof Map<?, ?> m && m.containsKey("values") ? m.get("values") : v);
            final List<Sheaf> all = new ArrayList<>();
            if (splits instanceof Sheaf s && s.type().most() <= 1 || splits instanceof List<?> l && !l.isEmpty() && l.get(0) instanceof Number) {
                all.add(Sheaf.of(splits));
            } else if (splits instanceof Sheaf s) {
                for (int i = 0; i < s.length(); i++) {
                    all.add(s.row(i));
                }
            } else if (splits instanceof Iterable<?> l) {
                l.forEach(x -> all.add(Sheaf.of(x)));
            }
            return Sheaf.of(Tables.unsplit(values.layout(), all));
        });

        reads(Kind.ROOT, "source, tree=None, columns=None, where=None", "The entries of a tree, an old TTree or a new RNTuple, of ROOT files; \"file.root#Events\" (or \"file.root:Events\") says which tree too, \"file.root#Tuple/DecayTree\" one in a folder." + SOURCE
            + " columns are names or patterns.");
        Catalog.file("to_root", "array, path, tree=\"Events\", kind=\"ttree\", append=False, compression=None, flat=False, title=\"\"", "An array to a file of ROOT, as a TTree (lists of "
            + "records become nMuon, Muon_pt[nMuon]...) or as an RNTuple of any type (flat adds such columns without taking room); append adds it to a file there is.",
            c -> toRoot(c, c.text("kind").toLowerCase(Locale.ROOT), c.flag("flat")));
        Catalog.file("to_rdataframe", "array, path, tree=\"Events\"", "Writes an array for ROOT's data frames, and gives the lines that open it in C++ and in Python.", c -> {
            toRoot(c, "ttree", false);
            final String file = path(c.text("path")).toAbsolutePath().toString().replace('\\', '/');
            final Map<String, Object> m = new LinkedHashMap<>();
            m.put("path", file);
            m.put("tree", c.text("tree"));
            m.put("cpp", "ROOT::RDataFrame df(" + Json.text(c.text("tree")) + ", " + Json.text(file) + ");");
            m.put("python", "df = ROOT.RDataFrame(" + Json.text(c.text("tree")) + ", " + Json.text(file) + ")");
            return m;
        });
        Catalog.file("from_rdataframe", "source, tree=None, columns=None, where=None", "The columns a data frame of ROOT saved with Snapshot: flat ones are put together as lists of records.",
            c -> {
                final Sheaf x = array(Kind.ROOT, c);
                return Sheaf.of(Events.nest(x.layout(), "_"));
            });

        reads(Kind.HEPMC, "source, limit=None, skip=0, columns=None, where=None", "Events of a generator from HepMC files of any kind (text of version 2 or 3, ROOT, compressed or not), "
            + "in GeV and mm: particles that know their parents and children, vertices, weights, cross section.");
        reads(Kind.LHE, "source, limit=None, skip=0, columns=None, where=None", "Parton-level events from Les Houches files.");
        Events.define();
    }
}
