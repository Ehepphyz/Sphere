package com.sphere.core.sheaf;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/** Arrays of numbers, of strings and of records in .npy files, and several of them in one .npz file. */
final class Npy {

    private static final String MAGIC = "\u0093NUMPY";

    private Npy() {
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Reading
    // ------------------------------------------------------------------------------------------------------------------

    static Sheaf read(byte[] b) {
        if (b.length < 10 || !new String(b, 0, 6, StandardCharsets.ISO_8859_1).equals(MAGIC)) {
            throw new IllegalArgumentException("not an .npy file");
        }
        final Bytes.In in = new Bytes.In(b, 6, b.length - 6);
        final int version = in.u1();
        in.skip(1);
        final int size = version == 1 ? in.u2() : in.i4();
        final Map<?, ?> h = (Map<?, ?>) literal(new String(in.bytes(size), version < 3 ? StandardCharsets.ISO_8859_1 : StandardCharsets.UTF_8));
        final int[] dims = ints(h.get("shape"));
        final Object descr = h.get("descr");
        Layout x = elements(b, in.at, product(dims, 0), size(descr), descr);
        if (Boolean.TRUE.equals(h.get("fortran_order")) && dims.length > 1) {
            x = x.take(turned(dims, x.length));
        }
        return dims.length == 0 ? Sheaf.single(x) : Sheaf.of(shaped(x, dims));
    }

    private static int[] ints(Object shape) {
        return shape instanceof List<?> l ? l.stream().mapToInt(d -> Math.toIntExact((Long) d)).toArray()
            : new int[] {Math.toIntExact((Long) shape)};
    }

    private static int product(int[] dims, int from) {
        int n = 1;
        for (int d = from; d < dims.length; d++) {
            n = Math.multiplyExact(n, dims[d]);
        }
        return n;
    }

    /** The elements in lists of the inner dimensions. */
    private static Layout shaped(Layout x, int[] dims) {
        Layout y = x;
        for (int d = dims.length - 1; d > 0; d--) {
            int count = 1;
            for (int k = 0; k < d; k++) {
                count *= dims[k];
            }
            y = new Layout.Lists(Spans.regular(count, dims[d]), y);
        }
        return y;
    }

    /** Where the elements of an array written first dimension fastest are, last dimension fastest. */
    private static Index turned(int[] dims, int n) {
        final int[] step = new int[dims.length];
        for (int d = 0, s = 1; d < dims.length; d++) {
            step[d] = s;
            s *= dims[d];
        }
        return Index.fill(n, i -> {
            int rest = i;
            int at = 0;
            for (int d = dims.length - 1; d >= 0; d--) {
                at += rest % dims[d] * step[d];
                rest /= dims[d];
            }
            return at;
        });
    }

    private static final Pattern CODE = Pattern.compile("([<>|=]?)([biufcMmSaUVO])(\\d*)(\\[.*])?");

    private static Matcher code(String s) {
        final Matcher m = CODE.matcher(s);
        if (!m.matches()) {
            throw new IllegalArgumentException("no type is written " + s);
        }
        if (m.group(2).equals("O")) {
            throw new IllegalArgumentException("the elements are Python objects, which only Python can read");
        }
        return m;
    }

    /** The bytes one element takes. */
    private static int size(Object descr) {
        if (descr instanceof String s) {
            final Matcher m = code(s);
            return Integer.parseInt(m.group(3)) * (m.group(2).equals("U") ? 4 : 1);
        }
        int n = 0;
        for (Object p : (List<?>) descr) {
            final List<?> part = (List<?>) p;
            n += size(part.get(1)) * (part.size() > 2 ? product(ints(part.get(2)), 0) : 1);
        }
        return n;
    }

    /** n elements, the first at a byte and each so many bytes after the one before. */
    private static Layout elements(byte[] b, int at, int n, int step, Object descr) {
        final int size = size(descr);
        if (descr instanceof List<?> parts) {
            final List<String> names = new ArrayList<>();
            final List<Layout> contents = new ArrayList<>();
            int from = at;
            for (Object p : parts) {
                final List<?> part = (List<?>) p;
                final String name = part.get(0) instanceof List<?> titled ? titled.get(1).toString() : part.get(0).toString();
                final int[] shape = part.size() > 2 ? ints(part.get(2)) : new int[0];
                final int one = size(part.get(1));
                final int all = one * product(shape, 0);
                // what has no name fills the space between the others
                if (!name.isEmpty()) {
                    names.add(name);
                    if (shape.length == 0) {
                        contents.add(elements(b, from, n, step, part.get(1)));
                    } else {
                        final int[] dims = new int[shape.length + 1];
                        dims[0] = n;
                        System.arraycopy(shape, 0, dims, 1, shape.length);
                        contents.add(shaped(elements(gathered(b, from, n, step, all), 0, product(dims, 0), one, part.get(1)), dims));
                    }
                }
                from += all;
            }
            return new Layout.Fields(names, contents, n, Meta.NONE);
        }
        final Matcher m = code((String) descr);
        final byte[] g = step == size && at + (long) n * size <= b.length ? b : gathered(b, at, n, step, size);
        final int start = g == b ? at : 0;
        switch (m.group(2)) {
            case "U", "S", "a" -> {
                final boolean wide = m.group(2).equals("U");
                final boolean big = m.group(1).equals(">");
                final Strings.Out out = new Strings.Out(n, n * size / (wide ? 4 : 1));
                for (int i = 0; i < n; i++) {
                    int end = size;
                    final int unit = wide ? 4 : 1;
                    while (end > 0 && zero(g, start + i * size + end - unit, unit)) {
                        end -= unit;
                    }
                    for (int k = 0; k < end; k += unit) {
                        final int p = start + i * size + k;
                        if (wide) {
                            final int c = Bytes.int4(g, p);
                            out.character(big ? Integer.reverseBytes(c) : c);
                        } else {
                            out.add(g[p]);
                        }
                    }
                    out.end();
                }
                final Layout.Text t = out.text(null);
                return new Layout.Text(t.spans, t.chars, !wide, Meta.NONE);
            }
            case "V" -> {
                return new Layout.Lists(Spans.regular(n, size), new Layout.Numbers(Bytes.column(DType.UINT8, g, start, n * size)));
            }
            default -> {
                final DType t = DType.of((String) descr);
                return new Layout.Numbers(Column.of(t, Bytes.store(t, g, start, n, m.group(1).equals(">") ? ByteOrder.BIG_ENDIAN : ByteOrder.LITTLE_ENDIAN)));
            }
        }
    }

    private static boolean zero(byte[] b, int at, int n) {
        for (int i = 0; i < n; i++) {
            if (b[at + i] != 0) {
                return false;
            }
        }
        return true;
    }

    private static byte[] gathered(byte[] b, int at, int n, int step, int size) {
        final byte[] out = new byte[Math.multiplyExact(n, size)];
        for (int i = 0; i < n; i++) {
            System.arraycopy(b, at + i * step, out, i * size, size);
        }
        return out;
    }

    /** The arrays of an .npz file as the fields of one record. */
    static Sheaf readZip(byte[] b) throws IOException {
        final List<String> names = new ArrayList<>();
        final List<Layout> contents = new ArrayList<>();
        try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(b))) {
            for (ZipEntry e = in.getNextEntry(); e != null; e = in.getNextEntry()) {
                if (e.getName().endsWith(".npy")) {
                    names.add(e.getName().substring(0, e.getName().length() - 4));
                    final Sheaf s = read(in.readAllBytes());
                    contents.add(s.isSingle() ? s.layout() : Axis.whole(s.layout()));
                }
            }
        }
        return Sheaf.single(new Layout.Fields(names, contents, 1, Meta.NONE));
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Writing
    // ------------------------------------------------------------------------------------------------------------------

    static byte[] write(Sheaf x) {
        final List<Integer> dims = new ArrayList<>();
        Layout y = plain(x.layout());
        if (!x.isSingle()) {
            dims.add(y.length);
            y = inner(y, dims);
        }
        final String shape = dims.isEmpty() ? "()" : "(" + String.join(", ", dims.stream().map(Object::toString).toList()) + (dims.size() == 1 ? ",)" : ")");
        final String text = "{'descr': " + descr(y) + ", 'fortran_order': False, 'shape': " + shape + ", }";
        final boolean wide = !text.chars().allMatch(c -> c < 128);
        final byte[] h = text.getBytes(StandardCharsets.UTF_8);
        final int before = wide || h.length > 65000 ? 12 : 10;
        final int pad = 63 - (before + h.length) % 64;
        final Bytes.Out out = new Bytes.Out(before + h.length + pad + 1);
        out.bytes(MAGIC.getBytes(StandardCharsets.ISO_8859_1)).u1(before == 10 ? 1 : 3).u1(0);
        if (before == 10) {
            out.u2(h.length + pad + 1);
        } else {
            out.i4(h.length + pad + 1);
        }
        out.bytes(h);
        for (int i = 0; i < pad; i++) {
            out.u1(' ');
        }
        out.u1('\n');
        final int size = size(literal(descr(y)));
        final byte[] data = new byte[Math.multiplyExact(y.length, size)];
        put(y, data, 0, size);
        return out.bytes(data).done();
    }

    private static Layout plain(Layout x) {
        final Layout y = x.now();
        return switch (y) {
            case Layout.Options o when o.index.isTotal() -> plain(o.present());
            case Layout.Options _ -> throw new IllegalArgumentException("an .npy file has no missing elements: fill_none first, or write .sheaf, .parquet");
            case Layout.Coded c -> plain(c.decoded());
            case Layout.Variants v when Merge.simplify(v) instanceof Layout.Numbers n -> n;
            case Layout.Variants v -> throw new IllegalArgumentException("an .npy file has elements of one type, not of " + v.type().text());
            default -> y;
        };
    }

    /** What is in the regular lists of an array, and their sizes. */
    private static Layout inner(Layout x, List<Integer> dims) {
        Layout y = plain(x);
        while (y instanceof Layout.Lists l) {
            final Spans s;
            try {
                s = l.packed().spans.toRegular();
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("an .npy file has lists of one length only: to_dense or pad_none first, or write .sheaf, .parquet");
            }
            dims.add(s.size);
            y = plain(l.packed().content);
        }
        return y;
    }

    private static String descr(Layout x) {
        return switch (x) {
            case Layout.Nothing _ -> "'<f8'";
            case Layout.Numbers n -> "'" + n.column.type.code() + "'";
            case Layout.Text t -> {
                int most = 1;
                final byte[] d = t.data();
                for (int i = 0; i < t.length; i++) {
                    most = Math.max(most, t.raw ? t.spans.length(i) : new String(d, t.spans.lo(i), t.spans.length(i), StandardCharsets.UTF_8)
                        .codePointCount(0, t.string(i).length()));
                }
                yield (t.raw ? "'|S" : "'<U") + most + "'";
            }
            case Layout.Fields r -> {
                final StringBuilder sb = new StringBuilder("[");
                for (int i = 0; i < r.contents.size(); i++) {
                    final List<Integer> dims = new ArrayList<>();
                    final Layout c = inner(r.contents.get(i), dims);
                    sb.append(i == 0 ? "" : ", ").append("('").append(r.isTuple() ? "f" + i : r.name(i).replace("\\", "\\\\").replace("'", "\\'"))
                        .append("', ").append(descr(c));
                    if (!dims.isEmpty()) {
                        sb.append(", (").append(String.join(", ", dims.stream().map(Object::toString).toList())).append(dims.size() == 1 ? ",)" : ")");
                    }
                    sb.append(')');
                }
                yield sb.append(']').toString();
            }
            default -> throw new IllegalArgumentException("an .npy file has no elements of type " + x.type().text());
        };
    }

    /** The elements at a byte of each record, the records so many bytes apart. */
    private static void put(Layout x, byte[] out, int at, int step) {
        switch (x) {
            case Layout.Numbers n -> {
                final byte[] b = Bytes.of(n.column);
                final int size = n.column.type.bytes();
                for (int i = 0; i < x.length; i++) {
                    System.arraycopy(b, i * size, out, at + i * step, size);
                }
            }
            case Layout.Text t -> {
                for (int i = 0; i < t.length; i++) {
                    int p = at + i * step;
                    if (t.raw) {
                        System.arraycopy(t.data(), t.spans.lo(i), out, p, t.spans.length(i));
                    } else {
                        for (int c : t.string(i).codePoints().toArray()) {
                            for (int k = 0; k < 4; k++) {
                                out[p++] = (byte) (c >> 8 * k);
                            }
                        }
                    }
                }
            }
            case Layout.Fields r -> {
                int from = at;
                for (Layout f : r.contents) {
                    final List<Integer> dims = new ArrayList<>();
                    final Layout c = inner(f, dims);
                    final int one = size(literal(descr(c)));
                    int many = 1;
                    for (int d : dims) {
                        many *= d;
                    }
                    if (dims.isEmpty()) {
                        put(c, out, from, step);
                    } else {
                        final byte[] b = new byte[c.length * one];
                        put(c, b, 0, one);
                        for (int i = 0; i < x.length; i++) {
                            System.arraycopy(b, i * many * one, out, from + i * step, many * one);
                        }
                    }
                    from += one * many;
                }
            }
            default -> {
            }
        }
    }

    /** Arrays by name; one record is taken for its fields, an array of records for its columns. */
    static void writeZip(Map<String, Sheaf> arrays, OutputStream to, boolean compressed) throws IOException {
        try (ZipOutputStream out = new ZipOutputStream(to)) {
            for (Map.Entry<String, Sheaf> a : arrays.entrySet()) {
                final byte[] b = write(a.getValue());
                final ZipEntry e = new ZipEntry(a.getKey() + ".npy");
                e.setTime(315532800000L);
                if (!compressed) {
                    final CRC32 crc = new CRC32();
                    crc.update(b);
                    e.setMethod(ZipEntry.STORED);
                    e.setSize(b.length);
                    e.setCrc(crc.getValue());
                }
                out.putNextEntry(e);
                out.write(b);
                out.closeEntry();
            }
        }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Headers
    // ------------------------------------------------------------------------------------------------------------------

    /** A value as Python writes it: dictionaries, tuples, strings, integers. */
    static Object literal(String text) {
        final Literal l = new Literal(text);
        return l.value();
    }

    private static final class Literal {
        private final String s;
        private int at;

        Literal(String s) {
            this.s = s;
        }

        private boolean next(char c) {
            while (at < s.length() && Character.isWhitespace(s.charAt(at))) {
                at++;
            }
            if (at < s.length() && s.charAt(at) == c) {
                at++;
                return true;
            }
            return false;
        }

        Object value() {
            if (next('{')) {
                final Map<Object, Object> m = new LinkedHashMap<>();
                while (!next('}')) {
                    final Object k = value();
                    if (!next(':')) {
                        throw damaged();
                    }
                    m.put(k, value());
                    next(',');
                }
                return m;
            }
            final boolean round = next('(');
            if (round || next('[')) {
                final List<Object> l = new ArrayList<>();
                while (!next(round ? ')' : ']')) {
                    l.add(value());
                    next(',');
                }
                return l;
            }
            if (at >= s.length()) {
                throw damaged();
            }
            final char q = s.charAt(at);
            if (q == '\'' || q == '"') {
                final StringBuilder sb = new StringBuilder();
                for (at++; at < s.length() && s.charAt(at) != q; at++) {
                    if (s.charAt(at) == '\\' && at + 1 < s.length()) {
                        at++;
                    }
                    sb.append(s.charAt(at));
                }
                at++;
                return sb.toString();
            }
            final int from = at;
            while (at < s.length() && (Character.isLetterOrDigit(s.charAt(at)) || "_+-.".indexOf(s.charAt(at)) >= 0)) {
                at++;
            }
            final String w = s.substring(from, at);
            return switch (w) {
                case "" -> throw damaged();
                case "True" -> true;
                case "False" -> false;
                case "None" -> null;
                default -> Long.parseLong(w.endsWith("L") ? w.substring(0, w.length() - 1) : w);
            };
        }

        private IllegalArgumentException damaged() {
            return new IllegalArgumentException("the header is damaged at " + at + ": " + s);
        }
    }
}
