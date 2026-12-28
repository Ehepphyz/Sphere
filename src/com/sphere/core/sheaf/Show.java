package com.sphere.core.sheaf;

import java.util.ArrayList;
import java.util.List;

/**
 * Arrays written for a reader. Lists are shown as they nest and cut to the room there is, from the middle, so that both ends
 * are seen; records are shown as a table with a column for each field. Only what is shown is computed.
 */
final class Show {

    /** How much is shown: lines, characters in a line, and digits of a real number (0 for all). */
    record Look(int rows, int cols, int digits) {
        static final Look USUAL = new Look(20, 100, 6);
        static final Look LINE = new Look(1, 100, 6);
    }

    private static final String MORE = "...";

    private Show() {
    }

    /** A number in full. */
    static String number(Column c, int i) {
        return number(c, i, 0);
    }

    static String number(Column c, int i, int digits) {
        final DType t = c.type;
        return switch (t.kind) {
            case BOOL -> c.truth(i) ? "true" : "false";
            case UINT64 -> Long.toUnsignedString(c.whole(i));
            case DATETIME -> Numerals.date(c.whole(i), t.unit);
            case TIMEDELTA -> Numerals.duration(c.whole(i), t.unit);
            case FLOAT16, FLOAT32 -> digits > 0 ? Numerals.brief(Double.parseDouble(Numerals.text((float) c.real(i)).replace("inf", "Infinity")
                .replace("nan", "NaN")), digits) : Numerals.text((float) c.real(i));
            case FLOAT64 -> digits > 0 ? Numerals.brief(c.real(i), digits) : Numerals.text(c.real(i));
            case COMPLEX64, COMPLEX128 -> {
                final double im = c.imaginary(i);
                yield (digits > 0 ? Numerals.brief(c.real(i), digits) : Numerals.text(c.real(i))) + (im < 0 || 1 / im < 0 ? "-" : "+")
                    + (digits > 0 ? Numerals.brief(Math.abs(im), digits) : Numerals.text(Math.abs(im))) + "j";
            }
            default -> Long.toString(c.whole(i));
        };
    }

    // ------------------------------------------------------------------------------------------------------------------
    // One element in one line
    // ------------------------------------------------------------------------------------------------------------------

    /** An element in at most so many characters, or what says that there is more. */
    static String element(Layout x, int i, int room, int digits) {
        final Layout y = x.now();
        return switch (y) {
            case Layout.Nothing _ -> "";
            case Layout.Numbers n -> number(n.column, i, digits);
            case Layout.Text t -> t.raw ? cut(bytes(t.bytes(i)), room) : cut(quoted(t.string(i)), room);
            case Layout.Lists l -> list(l.content, l.spans.lo(i), l.spans.hi(i), room, digits);
            case Layout.Options o -> o.index.at(i) < 0 ? "None" : element(o.content, o.index.at(i), room, digits);
            case Layout.Fields r -> record(r, i, room, digits);
            case Layout.Variants v -> element(v.contents.get(v.tags[i]), v.index.at(i), room, digits);
            case Layout.Coded c -> element(c.dictionary, c.codes.at(i), room, digits);
            case Layout.Later _ -> throw new IllegalStateException();
        };
    }

    private static String quoted(String s) {
        final StringBuilder sb = new StringBuilder();
        Json.quote(s, sb);
        return sb.toString();
    }

    private static String bytes(byte[] b) {
        final StringBuilder sb = new StringBuilder("b'");
        for (byte c : b) {
            if (c >= ' ' && c < 127 && c != '\'' && c != '\\') {
                sb.append((char) c);
            } else {
                sb.append(c == '\n' ? "\\n" : c == '\t' ? "\\t" : c == '\r' ? "\\r" : c == '\'' ? "\\'" : c == '\\' ? "\\\\"
                    : String.format("\\x%02x", c & 0xFF));
            }
        }
        return sb.append('\'').toString();
    }

    private static String cut(String s, int room) {
        return s.length() <= Math.max(room, 8) ? s : s.substring(0, Math.max(room, 8) - 4) + MORE + s.charAt(s.length() - 1);
    }

    /** As many elements as go in the room: from the start, and the last. */
    private static String list(Layout x, int lo, int hi, int room, int digits) {
        if (lo == hi) {
            return "[]";
        }
        final int inside = room - 2;
        final List<String> first = new ArrayList<>();
        int used = 0;
        int e = lo;
        // each is given what is left, but no less than shows something
        while (e < hi) {
            final String s = element(x, e, Math.max(12, inside - used - 5), digits);
            final int more = s.length() + (first.isEmpty() ? 0 : 2);
            if (used + more > inside) {
                break;
            }
            first.add(s);
            used += more;
            e++;
        }
        if (e == hi) {
            return "[" + String.join(", ", first) + "]";
        }
        String last = hi - e >= 1 ? element(x, hi - 1, Math.max(12, inside / 3), digits) : "";
        if (last.length() + 7 > inside) {
            last = "";
        }
        final int need = 5 + (last.isEmpty() ? 0 : last.length() + 2);
        while (!first.isEmpty() && used + need > inside) {
            final String s = first.remove(first.size() - 1);
            used -= s.length() + (first.isEmpty() ? 0 : 2);
        }
        final StringBuilder sb = new StringBuilder("[");
        for (String s : first) {
            sb.append(s).append(", ");
        }
        sb.append(MORE);
        if (!last.isEmpty()) {
            sb.append(", ").append(last);
        }
        return sb.append(']').toString();
    }

    private static String record(Layout.Fields r, int i, int room, int digits) {
        final String name = r.meta.record();
        final StringBuilder sb = new StringBuilder(name == null ? "" : name);
        sb.append(r.isTuple() ? '(' : '{');
        final int k = r.contents.size();
        for (int f = 0; f < k; f++) {
            final String label = (f == 0 ? "" : ", ") + (r.isTuple() ? "" : Type.Writer.quoted(r.name(f)) + ": ");
            final int left = room - sb.length() - label.length() - (f < k - 1 ? 6 : 1);
            if (f > 0 && left < 4) {
                sb.append(", ").append(MORE);
                break;
            }
            final String s = element(r.contents.get(f), i, Math.max(left, 6), digits);
            if (f > 0 && s.length() > left) {
                sb.append(", ").append(MORE);
                break;
            }
            sb.append(label).append(s);
        }
        return sb.append(r.isTuple() ? k == 1 ? ",)" : ")" : "}").toString();
    }

    // ------------------------------------------------------------------------------------------------------------------
    // An array in passing
    // ------------------------------------------------------------------------------------------------------------------

    /** Said of what is still in a file, all of it or a part. */
    static final String UNREAD = "not read yet";

    /**
     * An array in the line that {@link #array} makes of it, for those who show all there is and are asked for nothing: no file
     * is read for it, and of what is not computed yet only the numbers in that line are, however long the array is.
     */
    static String glimpse(Layout x, boolean single, int cols) {
        if (isUnread(x)) {
            return UNREAD;
        }
        // an element takes three characters at least with what follows it: no more of them go in the line
        final Layout.Lists all = new Layout.Lists(Spans.regular(1, x.length), x);
        return array(((Layout.Lists) ends(all, cols / 3 + 2)).content, single, new Look(1, cols, Look.LINE.digits));
    }

    private static boolean isUnread(Layout x) {
        return switch (x) {
            case Layout.Later l -> !l.isRead() || isUnread(l.now());
            case Layout.Numbers n -> n.column.isUnread();
            case Layout.Text t -> t.chars.isUnread();
            default -> x.parts().stream().anyMatch(Show::isUnread);
        };
    }

    /** The same array, of each list that has more elements than so many only the first ones and the last. */
    private static Layout ends(Layout x, int most) {
        return switch (x.now()) {
            case Layout.Lists l -> {
                final int[] o = new int[l.length + 1];
                for (int i = 0; i < l.length; i++) {
                    o[i + 1] = o[i] + Math.min(l.spans.length(i), most);
                }
                final int[] at = new int[o[l.length]];
                for (int i = 0; i < l.length; i++) {
                    for (int k = o[i]; k < o[i + 1]; k++) {
                        at[k] = k == o[i + 1] - 1 ? l.spans.hi(i) - 1 : l.spans.lo(i) + k - o[i];
                    }
                }
                yield new Layout.Lists(Spans.offsets(o), ends(l.content.take(Index.of(at)), most), l.meta);
            }
            case Layout.Options o -> Layout.options(o.index.ranks(), ends(o.present(), most), o.meta);
            case Layout.Variants v -> v.packed().map(p -> ends(p, most));
            case Layout.Fields r -> r.map(p -> ends(p, most));
            case Layout.Coded c -> ends(c.decoded(), most);
            case Layout.Text t -> t.packed();
            case Layout y -> y;
        };
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Arrays over several lines
    // ------------------------------------------------------------------------------------------------------------------

    /** An array element by element, or as a table when it is one of records. */
    static String array(Layout x, boolean single, Look look) {
        if (single) {
            return x.now() instanceof Layout.Fields r && look.rows > 1 ? sheet(r, look) : element(x, 0, look.cols, look.digits);
        }
        if (look.rows <= 1) {
            return list(x, 0, x.length, look.cols, look.digits);
        }
        if (isTable(x)) {
            return table(x, look);
        }
        final Layout y = x.now();
        final String flat = x.length > look.cols ? "" : list(x, 0, x.length, look.cols, look.digits);
        final boolean nested = !Broadcast.isLeaf(y);
        if (!flat.isEmpty() && !flat.contains(MORE) && (!nested || flat.length() <= look.cols / 2)) {
            return flat;
        }
        if (!nested) {
            return list(x, 0, x.length, look.cols, look.digits);
        }
        final StringBuilder sb = new StringBuilder();
        final int[] rows = rows(x.length, look.rows);
        for (int k = 0; k < rows.length; k++) {
            sb.append(k == 0 ? "[" : " ");
            sb.append(rows[k] < 0 ? MORE : element(x, rows[k], look.cols - 2, look.digits));
            sb.append(k == rows.length - 1 ? "]" : ",\n");
        }
        return rows.length == 0 ? "[]" : sb.toString();
    }

    /** The rows shown of n: the first ones, -1 for those left out, the last ones. */
    static int[] rows(int n, int most) {
        final int k = Math.min(n, Math.max(most, 3));
        final int[] r = new int[k];
        if (n <= k) {
            for (int i = 0; i < n; i++) {
                r[i] = i;
            }
            return r;
        }
        final int head = k / 2;
        for (int i = 0; i < head; i++) {
            r[i] = i;
        }
        r[head] = -1;
        for (int i = head + 1; i < k; i++) {
            r[i] = n - k + i;
        }
        return r;
    }

    /** Whether each element is a record, missing or not. */
    static boolean isTable(Layout x) {
        final Type t = x.type();
        final Type r = t instanceof Type.Opt o ? o.of() : t;
        return r instanceof Type.Rec k && !k.types().isEmpty();
    }

    /** A column for each field, those of records in records one by one. */
    record Header(String name, Layout column) {
    }

    static List<Header> headers(Layout x) {
        final List<Header> out = new ArrayList<>();
        headers(x, "", out);
        return out;
    }

    private static void headers(Layout x, String path, List<Header> out) {
        final Type t = x.type();
        final Type r = t instanceof Type.Opt o ? o.of() : t;
        if (r instanceof Type.Rec k && !k.types().isEmpty()) {
            for (String f : r.fields()) {
                headers(Slicer.field(x, f), path.isEmpty() ? f : path + "." + f, out);
            }
        } else {
            out.add(new Header(path, x));
        }
    }

    static String table(Layout x, Look look) {
        final List<Header> h = headers(x);
        final int[] rows = rows(x.length, look.rows);
        final int k = h.size();
        final String[][] cell = new String[rows.length + 1][k + 1];
        cell[0][0] = "";
        final boolean[] right = new boolean[k + 1];
        right[0] = true;
        for (int f = 0; f < k; f++) {
            cell[0][f + 1] = h.get(f).name;
            final Type t = h.get(f).column.type();
            right[f + 1] = (t instanceof Type.Opt o ? o.of() : t) instanceof Type.Num;
        }
        // a wide field may take what the others leave
        final int each = Math.max(14, (look.cols - 6) / Math.max(1, k) + 8);
        for (int r = 0; r < rows.length; r++) {
            cell[r + 1][0] = rows[r] < 0 ? "" : Integer.toString(rows[r]);
            for (int f = 0; f < k; f++) {
                cell[r + 1][f + 1] = rows[r] < 0 ? MORE : element(h.get(f).column, rows[r], each, look.digits);
            }
        }
        return grid(cell, right, look.cols);
    }

    /** Cells in columns, those that do not fit left out with a word on how many. */
    static String grid(String[][] cell, boolean[] right, int cols) {
        final int k = cell[0].length;
        final int[] width = new int[k];
        for (String[] row : cell) {
            for (int f = 0; f < k; f++) {
                width[f] = Math.max(width[f], row[f].length());
            }
        }
        int shown = 0;
        int used = 0;
        while (shown < k && (used + width[shown] + 2 <= cols || shown < 2)) {
            used += width[shown++] + 2;
        }
        final StringBuilder sb = new StringBuilder();
        for (int r = 0; r < cell.length; r++) {
            for (int f = 0; f < shown; f++) {
                final String s = cell[r][f];
                final String pad = " ".repeat(width[f] - s.length());
                sb.append(f == 0 ? "" : "  ").append(right[f] ? pad + s : f == shown - 1 ? s : s + pad);
            }
            if (shown < k) {
                sb.append(r == 0 ? "  (+" + (k - shown) + ")" : "");
            }
            sb.append(r < cell.length - 1 ? "\n" : "");
        }
        return sb.toString();
    }

    /** One record, a line for each field. */
    private static String sheet(Layout.Fields r, Look look) {
        final List<Header> h = headers(r);
        int width = 0;
        for (Header f : h) {
            width = Math.max(width, f.name.length());
        }
        final StringBuilder sb = new StringBuilder();
        for (int f = 0; f < h.size(); f++) {
            if (f == look.rows && h.size() > look.rows + 1) {
                sb.append("... ").append(h.size() - f).append(" more fields");
                break;
            }
            sb.append(h.get(f).name).append(" ".repeat(width - h.get(f).name.length() + 2))
                .append(element(h.get(f).column, 0, look.cols - width - 2, look.digits)).append(f < h.size() - 1 ? "\n" : "");
        }
        return sb.toString();
    }
}
