package com.sphere.core.sheaf;

import com.sphere.core.commands.components.rootview.XxHash64;
import com.sphere.utils.JsonObject;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Two containers of buffers. The first is Sphere's own, {@code .sheaf}: every type an array can have, each buffer in the form
 * that comes out smallest and with a checksum, read only when it is used; a file grows by parts, and one whose last part was
 * cut short still opens as it was before. The second is the tensors file of machine learning, {@code .safetensors}.
 */
final class Pack {

    /** Starts and ends a file; the last bytes show whether it went through something that takes it for text. */
    private static final byte[] MAGIC = {'S', 'H', 'E', 'A', 'F', 1, '\r', '\n'};
    private static final String KEYS = "{form_key}-{attribute}";

    private Pack() {
    }

    // ------------------------------------------------------------------------------------------------------------------
    // The forms of a buffer
    // ------------------------------------------------------------------------------------------------------------------

    /** The bytes of numbers in other words: "delta" for the differences of integers, "split" for bytes sorted by weight. */
    private static byte[] turned(byte[] b, int width, String form) {
        byte[] x = b;
        if (form.contains("delta")) {
            x = differences(x, width, false);
        }
        return form.contains("split") ? Pages.scattered(x, 0, x.length / width, width) : x;
    }

    private static byte[] back(byte[] b, int width, String form) {
        final byte[] x = form.contains("split") ? Pages.gathered(b, 0, b.length / width, width) : b;
        return form.contains("delta") ? differences(x, width, true) : x;
    }

    private static byte[] differences(byte[] b, int width, boolean back) {
        final byte[] out = new byte[b.length];
        long last = 0;
        for (int p = 0; p + width <= b.length; p += width) {
            long v = 0;
            for (int k = 0; k < width; k++) {
                v |= (b[p + k] & 0xFFL) << 8 * k;
            }
            final long w = back ? v + last : v - last;
            last = back ? w : v;
            for (int k = 0; k < width; k++) {
                out[p + k] = (byte) (w >>> 8 * k);
            }
        }
        return out;
    }

    private static String choose(byte[] b, DType t, String codec) {
        if (codec.equals("none") || b.length < 64) {
            return "raw";
        }
        final int width = t.bytes() / t.cells();
        final List<String> forms = new ArrayList<>(List.of(codec));
        if (width > 1) {
            forms.add("split+" + codec);
        }
        if (t.isInteger() || t.isTime()) {
            forms.add(width > 1 ? "delta+split+" + codec : "delta+" + codec);
        }
        // some of it from three places says enough
        final int piece = 1 << 14;
        final byte[] some;
        if (b.length <= 3 * piece) {
            some = b;
        } else {
            some = new byte[3 * piece];
            for (int k = 0; k < 3; k++) {
                System.arraycopy(b, (int) ((long) (b.length - piece) * k / 2) / 16 * 16, some, k * piece, piece);
            }
        }
        String best = "raw";
        double least = 0.97 * some.length;
        for (String f : forms) {
            final byte[] x = turned(some, width, f);
            final int n = Codec.encode(codec, x, 0, x.length).length;
            if (n < least) {
                least = n;
                best = f;
            }
        }
        return best;
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Sphere's own file
    // ------------------------------------------------------------------------------------------------------------------

    static boolean is(Bytes.Source s) {
        return s.size >= 16 && Arrays.equals(s.read(0, 8), MAGIC);
    }

    /** Writes an array to a new file, or after what a file has. */
    static void write(Sheaf x, Path path, boolean append, String codec, int rows) throws IOException {
        Map<String, Object> foot = null;
        if (append && Files.exists(path)) {
            final Bytes.Source s = Bytes.Source.of(path);
            foot = foot(s);
            s.close();
        }
        final Sheaf y = Sheaf.of(x.layout().now());
        final List<Object> parts = new ArrayList<>();
        final Map<String, Object> about = new LinkedHashMap<>();
        if (foot != null) {
            final Type was = Buffers.type(((Map<?, ?>) ((List<?>) foot.get("parts")).get(0)).get("form"));
            if (!was.equals(y.type())) {
                throw new IllegalArgumentException(path.getFileName() + " holds elements of type " + was.text() + ", not " + y.type().text());
            }
            parts.addAll((List<?>) foot.get("parts"));
            ((Map<?, ?>) foot.get("about")).forEach((k, v) -> about.put(k.toString(), v));
        } else {
            if (x.isSingle()) {
                about.put("single", true);
            }
            if (x.axes() != null) {
                about.put("axes", x.axes());
            }
            final Map<String, Object> notes = new LinkedHashMap<>();
            x.notes().forEach((k, v) -> {
                if (!k.startsWith("@")) {
                    notes.put(k, v);
                }
            });
            if (!notes.isEmpty()) {
                about.put("notes", notes);
            }
        }
        try (FileChannel out = FileChannel.open(path, StandardOpenOption.CREATE, StandardOpenOption.WRITE, foot == null ? StandardOpenOption.TRUNCATE_EXISTING
            : StandardOpenOption.APPEND); OutputStream to = new java.io.BufferedOutputStream(java.nio.channels.Channels.newOutputStream(out), 1 << 16)) {
            long at = foot == null ? 0 : Files.size(path);
            if (foot == null) {
                to.write(MAGIC);
                at = 8;
            }
            for (int from = 0; from < y.length() || from == 0; from += rows) {
                final Layout part = y.layout().slice(from, Math.min(y.length(), from + rows));
                final Buffers.Parts p = Buffers.apart(part, KEYS, "node{id}", 0);
                final Map<String, Object> where = new LinkedHashMap<>();
                for (Map.Entry<String, Column> b : p.buffers().entrySet()) {
                    final DType t = b.getValue().type;
                    final byte[] raw = Bytes.of(b.getValue());
                    final String form = choose(raw, t, codec);
                    final byte[] w = turned(raw, t.bytes() / t.cells(), form);
                    final byte[] small = form.equals("raw") ? raw : Codec.encode(codec, w, 0, w.length);
                    final int pad = (int) ((64 - at % 64) % 64);
                    to.write(new byte[pad]);
                    to.write(small);
                    at += pad;
                    where.put(b.getKey(), new ArrayList<Object>(List.of(at, (long) small.length, form, (long) raw.length, (long) (t.bytes() / t.cells()),
                        Long.toHexString(XxHash64.hash(small, 0, small.length, 0)))));
                    at += small.length;
                }
                final Map<String, Object> m = new LinkedHashMap<>();
                m.put("rows", (long) part.length);
                m.put("form", p.form());
                m.put("buffers", where);
                m.put("between", Bounds.of(part));
                parts.add(m);
            }
            final Map<String, Object> f = new LinkedHashMap<>();
            f.put("version", 1L);
            f.put("type", y.type().text());
            f.put("about", about);
            f.put("parts", parts);
            final byte[] j = Json.text(f).getBytes(StandardCharsets.UTF_8);
            to.write(j);
            to.write(new Bytes.Out(24).i8(j.length).i8(XxHash64.hash(j, 0, j.length, 0)).bytes(MAGIC).done());
        }
    }

    private static Map<String, Object> foot(Bytes.Source s) {
        if (!is(s)) {
            throw new IllegalArgumentException(s.name + " is not a .sheaf file");
        }
        // from the end back: an end that was not finished is passed over
        for (long end = before(s, s.size); end >= 32; end = before(s, end - 1)) {
            final byte[] tail = s.read(end - 24, 24);
            final long size = Bytes.long8(tail, 0);
            if (size < 2 || size > end - 32) {
                continue;
            }
            final byte[] j = s.read(end - 24 - size, size);
            if (XxHash64.hash(j, 0, j.length, 0) == Bytes.long8(tail, 8)) {
                final JsonObject m = (JsonObject) Json.parse(new String(j, StandardCharsets.UTF_8));
                if (((Number) m.get("version")).intValue() > 1) {
                    throw new IllegalArgumentException(s.name + " was written by a later version of Sphere");
                }
                return m;
            }
        }
        throw new IllegalArgumentException(s.name + " is not complete: its end is missing");
    }

    /** Where the last of the marks that end a file ends, no later than a place; -1 when there is none. */
    private static long before(Bytes.Source s, long place) {
        final int step = 1 << 16;
        for (long hi = place; hi >= 8; hi -= step - 7) {
            final long lo = Math.max(0, hi - step);
            final byte[] b = s.read(lo, hi - lo);
            for (int i = b.length - 8; i >= 0; i--) {
                if (b[i] == MAGIC[0] && Arrays.equals(b, i, i + 8, MAGIC, 0, 8)) {
                    return lo + i + 8;
                }
            }
            if (lo == 0) {
                break;
            }
        }
        return -1;
    }

    private static Buffers.Store store(Bytes.Source s, Map<?, ?> where, Map<String, String> columns) {
        return name -> {
            if (!(where.get(name) instanceof List<?> l)) {
                return null;
            }
            final int size = ((Number) l.get(1)).intValue();
            final byte[] b = s.read(((Number) l.get(0)).longValue(), size);
            Probe.read(columns.getOrDefault(name.substring(0, name.lastIndexOf('-')), name), size);
            if (!Long.toHexString(XxHash64.hash(b, 0, size, 0)).equals(l.get(5))) {
                throw new IllegalArgumentException("buffer '" + name + "' of " + s.name + " is damaged: its checksum is not that of its bytes");
            }
            final String form = (String) l.get(2);
            final int whole = ((Number) l.get(3)).intValue();
            return form.equals("raw") ? b : back(Codec.decode(form.substring(form.lastIndexOf('+') + 1), b, 0, size, whole), ((Number) l.get(4)).intValue(), form);
        };
    }

    /** What is known of the columns in each part of a file. */
    static Bounds.Blocks blocks(Bytes.Source s) {
        final Map<String, Object> foot = foot(s);
        final List<?> parts = (List<?>) foot.get("parts");
        final Map<String, Type> types = new LinkedHashMap<>();
        columns(Buffers.type(((Map<?, ?>) parts.get(0)).get("form")), "", types);
        return new Bounds.Blocks(Stored.starts(parts.stream().mapToInt(p -> ((Number) ((Map<?, ?>) p).get("rows")).intValue()).toArray()),
            (k, path) -> ((Map<?, ?>) parts.get(k)).get("between") instanceof Map<?, ?> m && types.containsKey(path) ? Bounds.said(m.get(path), types.get(path)) : null);
    }

    private static void columns(Type t, String path, Map<String, Type> out) {
        switch (t) {
            case Type.Rec r -> {
                for (int i = 0; i < r.types().size(); i++) {
                    final String name = r.names() == null ? Integer.toString(i) : r.names().get(i);
                    columns(r.types().get(i), path.isEmpty() ? name : path + "." + name, out);
                }
            }
            case Type.Opt o -> columns(o.of(), path, out);
            case Type.ListOf l -> columns(l.of(), path, out);
            default -> out.put(path, t);
        }
    }

    static Sheaf read(Bytes.Source s) {
        final Map<String, Object> foot = foot(s);
        final List<Map<?, ?>> parts = ((List<?>) foot.get("parts")).stream().<Map<?, ?>>map(p -> (Map<?, ?>) p).toList();
        final Type t = Buffers.type(parts.get(0).get("form"));
        final int[] starts = Stored.starts(parts.stream().mapToInt(p -> ((Number) p.get("rows")).intValue()).toArray());
        final int n = starts[starts.length - 1];
        final Layout[] read = new Layout[parts.size()];
        final Stored.Piece whole = (k, wanted) -> {
            synchronized (read) {
                if (read[k] == null) {
                    final Object form = parts.get(k).get("form");
                    read[k] = Buffers.together(form, starts[k + 1] - starts[k], store(s, (Map<?, ?>) parts.get(k).get("buffers"), Buffers.columns(form)), KEYS,
                        ByteOrder.LITTLE_ENDIAN);
                }
                return read[k];
            }
        };
        final Layout x;
        if (t instanceof Type.Rec r) {
            final List<Layout> c = new ArrayList<>();
            for (int i = 0; i < r.types().size(); i++) {
                final int f = i;
                c.add(Stored.pieces(r.types().get(i), starts, r.names() == null ? Integer.toString(i) : r.names().get(i),
                    (k, wanted) -> field(((Layout.Fields) whole.read(k, wanted).now()).contents.get(f), wanted)));
            }
            x = new Layout.Fields(r.names(), c, n, r.meta());
        } else {
            x = Stored.pieces(t, starts, "", whole);
        }
        final Map<?, ?> about = (Map<?, ?>) foot.get("about");
        Sheaf y = Boolean.TRUE.equals(about.get("single")) ? Sheaf.single(x) : Sheaf.of(x);
        if (about.get("axes") instanceof List<?> l) {
            y = Sheaf.named(y, new ArrayList<>(l.stream().map(a -> a == null ? null : a.toString()).toList()));
        }
        return about.get("notes") instanceof Map<?, ?> m ? y.noting(Stored.meta(m).map()) : y;
    }

    private static Layout field(Layout x, String wanted) {
        return x instanceof Layout.Later l ? l.get(wanted) : x;
    }

    /** What a file holds: its type, its parts, and how each buffer is kept. */
    static Map<String, Object> describe(Bytes.Source s) {
        final Map<String, Object> foot = foot(s);
        final Map<String, Object> m = new LinkedHashMap<>();
        m.put("file", s.name);
        m.put("size", s.size);
        m.put("type", foot.get("type"));
        long rows = 0;
        final Map<String, long[]> all = new LinkedHashMap<>();
        final Map<String, String> forms = new LinkedHashMap<>();
        for (Object p : (List<?>) foot.get("parts")) {
            rows += ((Number) ((Map<?, ?>) p).get("rows")).longValue();
            ((Map<?, ?>) ((Map<?, ?>) p).get("buffers")).forEach((k, v) -> {
                final List<?> l = (List<?>) v;
                final long[] z = all.computeIfAbsent(k.toString(), q -> new long[2]);
                z[0] += ((Number) l.get(1)).longValue();
                z[1] += ((Number) l.get(3)).longValue();
                forms.merge(k.toString(), (String) l.get(2), (a, b) -> a.contains(b) ? a : a + ", " + b);
            });
        }
        m.put("rows", rows);
        m.put("parts", (long) ((List<?>) foot.get("parts")).size());
        final List<Object> buffers = new ArrayList<>();
        all.forEach((k, z) -> {
            final Map<String, Object> b = new LinkedHashMap<>();
            b.put("buffer", k);
            b.put("bytes", z[1]);
            b.put("stored", z[0]);
            b.put("form", forms.get(k));
            buffers.add(b);
        });
        m.put("buffers", buffers);
        return m;
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Tensors
    // ------------------------------------------------------------------------------------------------------------------

    private static final Map<String, DType> TENSORS = Map.ofEntries(Map.entry("BOOL", DType.BOOL), Map.entry("U8", DType.UINT8), Map.entry("I8", DType.INT8),
        Map.entry("I16", DType.INT16), Map.entry("U16", DType.UINT16), Map.entry("F16", DType.FLOAT16), Map.entry("I32", DType.INT32), Map.entry("U32", DType.UINT32),
        Map.entry("F32", DType.FLOAT32), Map.entry("F64", DType.FLOAT64), Map.entry("I64", DType.INT64), Map.entry("U64", DType.UINT64),
        Map.entry("C64", DType.COMPLEX64));

    /** The buffers of an array as tensors, its form among the notes; or, when they are to be plain, its fields as they are. */
    static void writeTensors(Sheaf x, OutputStream out, boolean plain) throws IOException {
        final Map<String, Column> data = new LinkedHashMap<>();
        final Map<String, List<Long>> shapes = new LinkedHashMap<>();
        final Map<String, Object> said = new LinkedHashMap<>();
        if (plain) {
            final Layout y = x.layout().now();
            if (!(y instanceof Layout.Fields r)) {
                throw new IllegalArgumentException("plain tensors are the fields of records: give each a name with zip");
            }
            for (int i = 0; i < r.contents.size(); i++) {
                final List<Long> dims = new ArrayList<>();
                Layout c = r.contents.get(i).now();
                if (!x.isSingle()) {
                    dims.add((long) c.length);
                }
                while (c instanceof Layout.Lists l) {
                    final Layout.Lists p = l.packed();
                    dims.add((long) p.spans.toRegular().size);
                    c = p.content.now();
                }
                if (!(c instanceof Layout.Numbers n)) {
                    throw new IllegalArgumentException("field '" + r.name(i) + "' is not a dense array of numbers: " + r.contents.get(i).type().text());
                }
                data.put(r.name(i), n.column);
                shapes.put(r.name(i), dims);
            }
        } else {
            final Buffers.Parts p = Buffers.apart(x.layout(), KEYS, "node{id}", 0);
            data.putAll(p.buffers());
            said.put("form", Json.text(p.form()));
            said.put("length", Integer.toString(p.length()));
            if (x.isSingle()) {
                said.put("single", "true");
            }
        }
        final Map<String, Object> head = new LinkedHashMap<>();
        if (!said.isEmpty()) {
            head.put("__metadata__", said);
        }
        // the widest numbers first, so that all of them are aligned
        final List<String> names = new ArrayList<>(data.keySet());
        names.sort(java.util.Comparator.<String>comparingInt(k -> -data.get(k).type.bytes()).thenComparing(k -> k));
        long at = 0;
        for (String k : names) {
            final Column c = data.get(k);
            final List<Object> shape = new ArrayList<>(shapes.getOrDefault(k, List.of((long) c.length)));
            String code = null;
            for (Map.Entry<String, DType> e : TENSORS.entrySet()) {
                code = e.getValue().equals(c.type) ? e.getKey() : code;
            }
            if (code == null) {
                // dates are whole numbers, wide complex ones pairs of real ones
                code = c.type.isComplex() ? "F64" : "I64";
                if (c.type.isComplex()) {
                    shape.add(2L);
                }
            }
            final long size = (long) c.length * c.type.bytes();
            head.put(k, new LinkedHashMap<>(Map.of("dtype", code, "shape", shape, "data_offsets", List.of(at, at + size))));
            at += size;
        }
        final byte[] j = Json.text(head).getBytes(StandardCharsets.UTF_8);
        final int pad = (8 - j.length % 8) % 8;
        out.write(new Bytes.Out(8).i8(j.length + pad).done());
        out.write(j);
        out.write("       ".substring(0, pad).getBytes(StandardCharsets.UTF_8));
        for (String k : names) {
            out.write(Bytes.of(data.get(k)));
        }
    }

    /** An array written as its buffers, or the tensors of a file as the fields of one record. */
    static Sheaf readTensors(Bytes.Source s) {
        final long size = Bytes.long8(s.read(0, 8), 0);
        if (size < 2 || size > s.size - 8) {
            throw new IllegalArgumentException(s.name + " is not a file of tensors");
        }
        final Map<?, ?> head = (Map<?, ?>) Json.parse(new String(s.read(8, size), StandardCharsets.UTF_8));
        final long base = 8 + size;
        if (head.get("__metadata__") instanceof Map<?, ?> said && said.get("form") instanceof String form && said.get("length") != null) {
            final Layout x = Buffers.together(form, Long.parseLong(said.get("length").toString()), name -> {
                if (!(head.get(name) instanceof Map<?, ?> t)) {
                    return null;
                }
                final List<?> o = (List<?>) t.get("data_offsets");
                return s.read(base + ((Number) o.get(0)).longValue(), ((Number) o.get(1)).longValue() - ((Number) o.get(0)).longValue());
            }, KEYS, ByteOrder.LITTLE_ENDIAN);
            return "true".equals(said.get("single")) ? Sheaf.single(x) : Sheaf.of(x);
        }
        final List<String> names = new ArrayList<>();
        final List<Layout> contents = new ArrayList<>();
        head.forEach((k, v) -> {
            if (!"__metadata__".equals(k)) {
                final Map<?, ?> t = (Map<?, ?>) v;
                final List<?> o = (List<?>) t.get("data_offsets");
                final String code = (String) t.get("dtype");
                final boolean brain = "BF16".equals(code);
                final DType type = brain ? DType.FLOAT32 : TENSORS.get(code);
                if (type == null) {
                    throw new IllegalArgumentException("tensor '" + k + "' is of a type that is not known here, " + code);
                }
                final int[] dims = ((List<?>) t.get("shape")).stream().mapToInt(d -> ((Number) d).intValue()).toArray();
                int n = 1;
                for (int d : dims) {
                    n = Math.multiplyExact(n, d);
                }
                final int all = n;
                final Column c = Column.load(type, n, k.toString(), () -> {
                    final byte[] b = s.read(base + ((Number) o.get(0)).longValue(), (long) all * (brain ? 2 : type.bytes()));
                    if (!brain) {
                        return Bytes.store(type, b, 0, all, ByteOrder.LITTLE_ENDIAN);
                    }
                    final float[] f = new float[all];
                    for (int i = 0; i < all; i++) {
                        // the upper half of the bits of a 32-bit number
                        f[i] = Float.intBitsToFloat((b[2 * i] & 0xFF | (b[2 * i + 1] & 0xFF) << 8) << 16);
                    }
                    return f;
                });
                names.add(k.toString());
                final int[] shape = new int[dims.length + 1];
                shape[0] = 1;
                System.arraycopy(dims, 0, shape, 1, dims.length);
                contents.add(Layout.dense(c, shape));
            }
        });
        return Sheaf.single(new Layout.Fields(names, contents, 1, Meta.NONE));
    }
}
