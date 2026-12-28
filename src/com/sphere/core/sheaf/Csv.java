package com.sphere.core.sheaf;

import java.io.IOException;
import java.io.OutputStream;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Text tables, with commas or anything else between the cells. The file is gone through by all processors, twice: once to see
 * what every cell could be, so that the type of a column is the one all its cells agree on and not a guess from the first
 * ones, and once to read them, each number straight from its characters into its place. Cells may hold lists and records, as
 * JSON, and columns named {@code a.b} are records in records: any array can be written and read again.
 */
final class Csv {

    private Csv() {
    }

    /**
     * How a table is read.
     *
     * @param sep     what is between cells, a blank for any number of them, 0 to find it
     * @param header  whether the first line names the columns, null to find it
     * @param names   the names, when the file does not say them or others are wanted
     * @param missing what a cell with nothing in it says
     * @param comment how lines that are not of the table begin, null when none are
     * @param skip    lines before the table
     * @param limit   the most rows to read, or -1
     * @param types   the types of some columns
     * @param only    patterns of the names of the columns to read, null for all
     * @param sepOf   what is between the names of records in records, empty when names are only names
     */
    record Style(int sep, Boolean header, List<String> names, Set<String> missing, int quote, String comment, int skip, int limit, Map<String, Type> types,
                 List<String> only, String sepOf) {
        static final Set<String> MISSING = Set.of("", "NA", "N/A", "<NA>", "null", "NULL", "None", "NaT", "-");
        static final Style USUAL = new Style(0, null, null, MISSING, '"', null, 0, -1, Map.of(), null, ".");
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Cells
    // ------------------------------------------------------------------------------------------------------------------

    /** Goes from cell to cell of a row. */
    private static final class Cells {
        final byte[] b;
        final int n;
        final int sep;
        final int quote;
        private int at;
        /** The cell, without its quotes, or the blanks around it when it has none. */
        int from;
        int to;
        boolean quoted;
        /** Quotes inside are written twice. */
        boolean twice;

        Cells(byte[] b, int n, int sep, int quote) {
            this.b = b;
            this.n = n;
            this.sep = sep;
            this.quote = quote;
        }

        void row(int start) {
            at = start;
            if (sep == ' ') {
                while (at < n && (b[at] == ' ' || b[at] == '\t')) {
                    at++;
                }
                if (at == n || b[at] == '\n' || b[at] == '\r') {
                    at = -1;
                }
            }
        }

        /** Whether there was one more; after the last one the place is where the next row starts. */
        boolean next() {
            if (at < 0) {
                return false;
            }
            int p = at;
            quoted = p < n && b[p] == quote && quote != 0;
            if (quoted) {
                twice = false;
                from = ++p;
                while (true) {
                    while (p < n && b[p] != quote) {
                        p++;
                    }
                    if (p + 1 < n && b[p + 1] == quote && p < n) {
                        twice = true;
                        p += 2;
                        continue;
                    }
                    break;
                }
                to = Math.min(p, n);
                p++;
                // up to the separator there may only be blanks
                while (p < n && b[p] != sep && b[p] != '\n' && !(sep == ' ' && b[p] == '\t')) {
                    p++;
                }
            } else {
                from = p;
                if (sep == ' ') {
                    while (p < n && b[p] != ' ' && b[p] != '\t' && b[p] != '\n') {
                        p++;
                    }
                } else {
                    while (p < n && b[p] != sep && b[p] != '\n') {
                        p++;
                    }
                }
                to = p;
                if (to > from && b[to - 1] == '\r' && (p == n || b[p] == '\n')) {
                    to--;
                }
                while (from < to && (b[from] == ' ' || b[from] == '\t')) {
                    from++;
                }
                while (to > from && (b[to - 1] == ' ' || b[to - 1] == '\t')) {
                    to--;
                }
            }
            if (sep == ' ') {
                while (p < n && (b[p] == ' ' || b[p] == '\t' || b[p] == '\r')) {
                    p++;
                }
                at = p >= n || b[p] == '\n' ? -1 : p;
            } else {
                at = p >= n || b[p] == '\n' ? -1 : p + 1;
            }
            return true;
        }

        String text() {
            final String s = new String(b, from, to - from, StandardCharsets.UTF_8);
            return quoted && twice ? s.replace((char) quote + "" + (char) quote, String.valueOf((char) quote)) : s;
        }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // What a cell could be
    // ------------------------------------------------------------------------------------------------------------------

    private static final int GONE = 1;
    private static final int WHOLE = 2;
    private static final int NEGATIVE = 4;
    private static final int BIG = 8;
    private static final int HUGE = 16;
    private static final int REAL = 32;
    private static final int TRUTH = 64;
    private static final int DATE = 128;
    private static final int COMPLEX = 256;
    private static final int NESTED = 512;
    private static final int TEXT = 1024;
    private static final int UNIT = 2048;
    private static final String[] UNITS = {"D", "s", "ms", "us", "ns"};
    private static final byte[] MOST = "9223372036854775807".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] MOST_UNSIGNED = "18446744073709551615".getBytes(StandardCharsets.US_ASCII);

    /** The words that stand for nothing, by their length. */
    private static final class Words {
        private final byte[][][] of = new byte[24][][];

        Words(Set<String> words) {
            for (int k = 0; k < of.length; k++) {
                final int l = k;
                of[k] = words.stream().map(s -> s.getBytes(StandardCharsets.UTF_8)).filter(b -> b.length == l).toArray(byte[][]::new);
            }
        }

        boolean has(byte[] b, int from, int to) {
            if (to - from >= of.length) {
                return false;
            }
            for (byte[] w : of[to - from]) {
                if (Arrays.equals(w, 0, w.length, b, from, to)) {
                    return true;
                }
            }
            return false;
        }
    }

    private static int kind(byte[] b, int from, int to, boolean quoted, Words missing) {
        if (to > from && (b[from] == '[' && b[to - 1] == ']' || b[from] == '{' && b[to - 1] == '}')) {
            return NESTED;
        }
        if (quoted) {
            return TEXT;
        }
        if (missing.has(b, from, to)) {
            return GONE;
        }
        final int p = part(b, from, to);
        if (p == to) {
            return whole(b, from, to);
        }
        if (p > from) {
            if (b[to - 1] == 'j' && (p == to - 1 || (b[p] == '+' || b[p] == '-') && part(b, p, to - 1) == to - 1)) {
                return COMPLEX;
            }
            if (to - from >= 10 && b[from + 4] == '-') {
                final int u = date(b, from, to);
                return u < 0 ? TEXT : DATE | UNIT << u;
            }
            return TEXT;
        }
        return switch (to - from) {
            case 4 -> is(b, from, "true") || is(b, from, "True") || is(b, from, "TRUE") ? TRUTH : TEXT;
            case 5 -> is(b, from, "false") || is(b, from, "False") || is(b, from, "FALSE") ? TRUTH : TEXT;
            default -> TEXT;
        };
    }

    private static boolean is(byte[] b, int from, String word) {
        for (int i = 0; i < word.length(); i++) {
            if (b[from + i] != word.charAt(i)) {
                return false;
            }
        }
        return true;
    }

    /** Where a real number that starts at a place ends, NaN and infinity being two; -1 when none does. */
    private static int part(byte[] b, int from, int to) {
        final int p = b[from] == '-' || b[from] == '+' ? from + 1 : from;
        if (p == to) {
            return -1;
        }
        if (b[p] >= '0' && b[p] <= '9' || b[p] == '.') {
            return number(b, from, to);
        }
        if (to - p >= 8 && (is(b, p, "Infinity") || is(b, p, "infinity"))) {
            return p + 8;
        }
        if (to - p >= 3 && (is(b, p, "nan") || is(b, p, "NaN") || is(b, p, "NAN") || is(b, p, "inf") || is(b, p, "Inf") || is(b, p, "INF"))) {
            return p + 3;
        }
        return -1;
    }

    /** Where a decimal number that starts at a place ends; -1 when none does. */
    private static int number(byte[] b, int from, int to) {
        int p = from;
        if (p < to && (b[p] == '-' || b[p] == '+')) {
            p++;
        }
        final int start = p;
        while (p < to && b[p] >= '0' && b[p] <= '9') {
            p++;
        }
        int digits = p - start;
        if (p < to && b[p] == '.') {
            final int point = ++p;
            while (p < to && b[p] >= '0' && b[p] <= '9') {
                p++;
            }
            digits += p - point;
        }
        if (digits == 0) {
            return -1;
        }
        if (p < to && (b[p] == 'e' || b[p] == 'E')) {
            int q = p + 1;
            if (q < to && (b[q] == '-' || b[q] == '+')) {
                q++;
            }
            final int first = q;
            while (q < to && b[q] >= '0' && b[q] <= '9') {
                q++;
            }
            p = q > first ? q : p;
        }
        return p;
    }

    /** Which numbers a decimal number needs. */
    private static int whole(byte[] b, int from, int to) {
        int p = from;
        final boolean minus = b[p] == '-';
        if (minus || b[p] == '+') {
            p++;
        }
        for (int i = p; i < to; i++) {
            if (b[i] < '0') {
                return REAL;
            }
            if (b[i] > '9') {
                return REAL;
            }
        }
        while (p < to - 1 && b[p] == '0') {
            p++;
        }
        final int digits = to - p;
        final int sign = minus ? NEGATIVE : 0;
        if (digits < 19 || digits == 19 && Arrays.compare(b, p, to, MOST, 0, 19) <= 0) {
            return WHOLE | sign;
        }
        return digits < 20 || digits == 20 && Arrays.compare(b, p, to, MOST_UNSIGNED, 0, 20) <= 0 ? WHOLE | BIG | sign : WHOLE | HUGE | sign;
    }

    /** The unit a date is precise to, as a place in the list of them, or -1 when it is not one. */
    private static int date(byte[] b, int from, int to) {
        final int n = to - from;
        for (int i = 0; i < Math.min(n, 19); i++) {
            final int c = b[from + i];
            final boolean ok = switch (i) {
                case 4, 7 -> c == '-';
                case 10 -> c == 'T' || c == ' ';
                case 13, 16 -> c == ':';
                default -> c >= '0' && c <= '9';
            };
            if (!ok) {
                return -1;
            }
        }
        final int month = (b[from + 5] - '0') * 10 + b[from + 6] - '0';
        final int day = (b[from + 8] - '0') * 10 + b[from + 9] - '0';
        if (month < 1 || month > 12 || day < 1 || day > 31) {
            return -1;
        }
        final int end = n > 10 && b[to - 1] == 'Z' ? n - 1 : n;
        if (end == 10) {
            return 0;
        }
        if (end == 16 || end == 19) {
            return 1;
        }
        if (end < 21 || end > 29 || b[from + 19] != '.') {
            return -1;
        }
        for (int i = 20; i < end; i++) {
            if (b[from + i] < '0' || b[from + i] > '9') {
                return -1;
            }
        }
        return end <= 23 ? 2 : end <= 26 ? 3 : 4;
    }

    private static double real(byte[] b, int from, int to) {
        int p = from;
        final boolean minus = b[p] == '-';
        if (minus || b[p] == '+') {
            p++;
        }
        if (b[p] != '.' && (b[p] < '0' || b[p] > '9')) {
            final double v = b[p] == 'n' || b[p] == 'N' ? Double.NaN : Double.POSITIVE_INFINITY;
            return minus ? -v : v;
        }
        long w = 0;
        int digits = 0;
        int power = 0;
        boolean fraction = false;
        for (; p < to; p++) {
            final int c = b[p];
            if (c == '.') {
                fraction = true;
            } else if (c < '0' || c > '9') {
                break;
            } else if (digits < 19) {
                w = w * 10 + c - '0';
                digits += w != 0 ? 1 : 0;
                power -= fraction ? 1 : 0;
            } else {
                digits++;
                power += fraction ? 0 : 1;
            }
        }
        if (p < to) {
            p++;
            final boolean down = b[p] == '-';
            if (down || b[p] == '+') {
                p++;
            }
            int e = 0;
            for (; p < to; p++) {
                e = Math.min(100000, e * 10 + b[p] - '0');
            }
            power += down ? -e : e;
        }
        double v = digits > 19 ? Double.NaN : Decimal.of(w, power);
        if (v != v) {
            v = Math.abs(Double.parseDouble(new String(b, from, to - from, StandardCharsets.ISO_8859_1)));
        }
        return minus ? -v : v;
    }

    private static long integer(byte[] b, int from, int to) {
        int p = from;
        final boolean minus = b[p] == '-';
        if (minus || b[p] == '+') {
            p++;
        }
        long w = 0;
        for (; p < to; p++) {
            w = w * 10 + b[p] - '0';
        }
        return minus ? -w : w;
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Reading
    // ------------------------------------------------------------------------------------------------------------------

    /** Where each row starts, comments and lines without anything left out. */
    private static int[] rows(byte[] b, int from, int n, int sep, Style s) {
        final byte[] comment = s.comment == null ? null : s.comment.getBytes(StandardCharsets.UTF_8);
        final boolean[] has = new boolean[1];
        final int parts = Math.max(1, (n - from) >>> 20);
        Par.loop(parts, 1, (lo, hi) -> {
            for (int k = lo; k < hi && !has[0] && s.quote != 0; k++) {
                for (int i = edge(from, n, parts, k), end = edge(from, n, parts, k + 1); i < end; i++) {
                    if (b[i] == s.quote) {
                        has[0] = true;
                        break;
                    }
                }
            }
        });
        if (!has[0]) {
            // a line is a row: each part of the file has those that start in it
            final int[][] found = new int[parts][];
            Par.loop(parts, 1, (lo, hi) -> {
                for (int k = lo; k < hi; k++) {
                    final Grow.Ints at = new Grow.Ints();
                    final int end = edge(from, n, parts, k + 1);
                    for (int i = edge(from, n, parts, k); i < end; i++) {
                        if ((i == from || b[i - 1] == '\n') && isRow(b, i, n, sep, comment)) {
                            at.add(i);
                        }
                    }
                    found[k] = at.array();
                }
            });
            int total = 0;
            for (int[] f : found) {
                total += f.length;
            }
            final int[] out = new int[total];
            int o = 0;
            for (int[] f : found) {
                System.arraycopy(f, 0, out, o, f.length);
                o += f.length;
            }
            return out;
        }
        final Grow.Ints at = new Grow.Ints();
        int p = from;
        while (p < n) {
            if (!isRow(b, p, n, sep, comment)) {
                while (p < n && b[p++] != '\n') {
                    // to the next line
                }
                continue;
            }
            at.add(p);
            boolean start = true;
            for (; p < n && b[p] != '\n'; p++) {
                if (start && b[p] == s.quote) {
                    p++;
                    while (p < n && (b[p] != s.quote || p + 1 < n && b[p + 1] == s.quote)) {
                        p += b[p] == s.quote ? 2 : 1;
                    }
                    start = false;
                } else {
                    start = sep == 0 ? BETWEEN.indexOf(b[p]) >= 0 : b[p] == sep || sep == ' ' && b[p] == '\t';
                }
            }
            p++;
        }
        return at.array();
    }

    private static int edge(int from, int n, int parts, int k) {
        return from + (int) ((long) (n - from) * k / parts);
    }

    private static boolean isRow(byte[] b, int at, int n, int sep, byte[] comment) {
        if (comment != null && comment.length <= n - at && Arrays.equals(comment, 0, comment.length, b, at, at + comment.length)) {
            return false;
        }
        for (int i = at; i < n && b[i] != '\n'; i++) {
            if (b[i] != ' ' && (b[i] != '\t' || sep == '\t') && b[i] != '\r') {
                return true;
            }
        }
        return false;
    }

    /** What may be between cells, the one least likely to be in them first. */
    private static final String BETWEEN = "\t;|, ";

    /** What is between the cells: what every one of the first lines has the same number of, outside of quotes. */
    private static int between(byte[] b, int[] rows, int n, int quote) {
        final int kinds = BETWEEN.length();
        final int[] least = new int[kinds];
        final int[] most = new int[kinds];
        Arrays.fill(least, Integer.MAX_VALUE);
        for (int r = 0; r < Math.min(rows.length, 100); r++) {
            final int[] many = new int[kinds];
            int last = 0;
            int blank = 0;
            for (int p = rows[r]; p < n && b[p] != '\n'; p++) {
                if (b[p] == quote && (p == rows[r] || last > 0)) {
                    many[kinds - 1] += blank;
                    blank = 0;
                    p++;
                    while (p < n && (b[p] != quote || p + 1 < n && b[p + 1] == quote)) {
                        p += b[p] == quote ? 2 : 1;
                    }
                    last = 0;
                    continue;
                }
                final int k = BETWEEN.indexOf(b[p]);
                if (k == kinds - 1) {
                    // several blanks are one, and those at the ends none
                    blank = p > rows[r] ? 1 : 0;
                } else {
                    many[kinds - 1] += b[p] == '\r' ? 0 : blank;
                    blank = 0;
                    if (k >= 0) {
                        many[k]++;
                    }
                }
                last = k + 1;
            }
            for (int k = 0; k < kinds; k++) {
                least[k] = Math.min(least[k], many[k]);
                most[k] = Math.max(most[k], many[k]);
            }
        }
        for (int k = 0; k < kinds; k++) {
            if (least[k] == most[k] && most[k] > 0) {
                return BETWEEN.charAt(k);
            }
        }
        for (int k = 0; k < kinds - 1; k++) {
            if (least[k] > 0 && least[k] < Integer.MAX_VALUE) {
                return BETWEEN.charAt(k);
            }
        }
        return ',';
    }

    /** What reads the cells of a column into their places. */
    private abstract static class Reader {
        abstract void at(int part, int row, Cells c);

        abstract Layout done();
    }

    static Sheaf read(byte[] b, int length, Style s) {
        int from = length >= 3 && b[0] == (byte) 0xEF && b[1] == (byte) 0xBB && b[2] == (byte) 0xBF ? 3 : 0;
        int line = 1;
        for (int k = 0; k < s.skip && from < length; k++, line++) {
            while (from < length && b[from++] != '\n') {
                // the end of a line that is not of the table
            }
        }
        final int start = from;
        int[] rows = rows(b, start, length, s.sep, s);
        final int sep = s.sep == 0 ? between(b, rows, length, s.quote) : s.sep;
        if (s.sep == 0) {
            rows = rows(b, start, length, sep, s);
        }
        if (rows.length == 0) {
            final List<String> names = s.names == null ? List.of() : s.names;
            return Sheaf.of(new Layout.Fields(names, names.stream().map(x -> (Layout) new Layout.Nothing()).toList(), 0, Meta.NONE));
        }
        final Words missing = new Words(s.missing);
        // the first line
        final List<String> first = new ArrayList<>();
        boolean words = true;
        final Cells c = new Cells(b, length, sep, s.quote);
        c.row(rows[0]);
        while (c.next()) {
            first.add(c.text());
            words &= kind(b, c.from, c.to, c.quoted, missing) == TEXT;
        }
        List<String> names = s.names;
        int skip = 0;
        if (s.header == null ? words : s.header) {
            names = names == null ? first : names;
            skip = 1;
        } else if (names == null && s.header == null && s.comment != null) {
            names = comment(b, start, rows[0], s, sep, first.size());
        }
        final int k = first.size();
        if (names == null) {
            names = new ArrayList<>();
            for (int i = 0; i < k; i++) {
                names.add(k == 1 ? "values" : "f" + i);
            }
        }
        if (names.size() != k) {
            throw new IllegalArgumentException(names.size() + " names for " + k + " columns");
        }
        names = Tables.free(names.stream().map(String::strip).toList());
        final int n = s.limit < 0 ? rows.length - skip : Math.min(s.limit, rows.length - skip);
        final int[] at = Arrays.copyOfRange(rows, skip, skip + n);
        final boolean[] want = new boolean[k];
        final List<Pattern> only = s.only == null ? null : s.only.stream().map(Stored::glob).toList();
        for (int i = 0; i < k; i++) {
            final String name = names.get(i);
            want[i] = only == null || only.stream().anyMatch(p -> p.matcher(name).matches() || p.matcher(name.contains(".") ? name.substring(0, name.indexOf('.')) : name).matches());
        }
        final List<Layout> out = columns(b, length, at, sep, s, names, want, missing, start, line);
        final List<String> kept = new ArrayList<>();
        for (int i = 0; i < k; i++) {
            if (want[i]) {
                kept.add(names.get(i));
            }
        }
        return Sheaf.of(Tables.folded(kept, out, n, s.sepOf));
    }

    /** Names in the last comment before the table, when there are as many as columns. */
    private static List<String> comment(byte[] b, int from, int to, Style s, int sep, int k) {
        final String[] lines = new String(b, from, to - from, StandardCharsets.UTF_8).split("\r?\n");
        for (int i = lines.length - 1; i >= 0; i--) {
            if (lines[i].startsWith(s.comment)) {
                final byte[] l = lines[i].substring(s.comment.length()).strip().getBytes(StandardCharsets.UTF_8);
                for (int by : new int[] {sep, ' '}) {
                    final Cells c = new Cells(l, l.length, by, s.quote);
                    final List<String> names = new ArrayList<>();
                    c.row(0);
                    while (c.next()) {
                        names.add(c.text());
                    }
                    if (names.size() == k) {
                        return names;
                    }
                }
                return null;
            }
        }
        return null;
    }

    private static List<Layout> columns(byte[] b, int length, int[] at, int sep, Style s, List<String> names, boolean[] want, Words missing, int start, int line) {
        final int k = want.length;
        final int n = at.length;
        final int parts = Math.max(1, Math.min(n, (int) Math.min(1024, (long) length >>> 18) + 1));
        final int[][] kinds = new int[parts][k];
        Par.loop(parts, 1, (lo, hi) -> {
            final Cells c = new Cells(b, length, sep, s.quote);
            for (int p = lo; p < hi; p++) {
                final int[] kind = kinds[p];
                for (int r = edge(0, n, parts, p), end = edge(0, n, parts, p + 1); r < end; r++) {
                    c.row(at[r]);
                    int i = 0;
                    while (c.next()) {
                        if (i == k) {
                            // one separator at the end of each line is no cell
                            if (c.from == c.to && !c.quoted && !c.next()) {
                                break;
                            }
                            throw new IllegalArgumentException("line " + lineOf(b, start, at[r], line) + " has more cells than the " + k + " columns");
                        }
                        kind[i] |= want[i] ? kind(b, c.from, c.to, c.quoted, missing) : 0;
                        i++;
                    }
                    for (; i < k; i++) {
                        kind[i] |= GONE;
                    }
                }
            }
        });
        final Reader[] read = new Reader[k];
        final Type[] as = new Type[k];
        for (int i = 0; i < k; i++) {
            if (want[i]) {
                int kind = 0;
                for (int[] p : kinds) {
                    kind |= p[i];
                }
                as[i] = s.types.get(names.get(i));
                read[i] = reader(b, kind, as[i], n, parts, missing, names.get(i), (row, what) -> new IllegalArgumentException("line "
                    + lineOf(b, start, at[row], line) + ": " + what));
            }
        }
        Par.loop(parts, 1, (lo, hi) -> {
            final Cells c = new Cells(b, length, sep, s.quote);
            for (int p = lo; p < hi; p++) {
                for (int r = edge(0, n, parts, p), end = edge(0, n, parts, p + 1); r < end; r++) {
                    c.row(at[r]);
                    int i = 0;
                    for (; i < k && c.next(); i++) {
                        if (read[i] != null) {
                            read[i].at(p, r, c);
                        }
                    }
                    if (i < k) {
                        c.from = 0;
                        c.to = 0;
                        c.quoted = false;
                        for (; i < k; i++) {
                            if (read[i] != null) {
                                read[i].at(p, r, c);
                            }
                        }
                    }
                }
            }
        });
        final List<Layout> out = new ArrayList<>();
        for (int i = 0; i < k; i++) {
            if (read[i] != null) {
                final Layout x = read[i].done();
                final Type t = as[i] instanceof Type.Opt o ? o.of() : as[i];
                out.add(t == null ? x : Shapes.enforce(t instanceof Type.Str q && q.raw() ? JsonIO.bytes(x) : x, as[i]));
            }
        }
        return out;
    }

    private static int lineOf(byte[] b, int start, int at, int line) {
        int l = line;
        for (int i = start; i < at; i++) {
            l += b[i] == '\n' ? 1 : 0;
        }
        return l;
    }

    private interface Wrong {
        IllegalArgumentException at(int row, String what);
    }

    /** A column of numbers of one kind, and which of them are missing. */
    private abstract static class Fill extends Reader {
        final byte[] b;
        final boolean[] gone;
        final Words missing;
        final DType type;
        final Object to;

        Fill(byte[] b, int n, boolean some, Words missing, DType type) {
            this.b = b;
            this.gone = some ? new boolean[n] : null;
            this.missing = missing;
            this.type = type;
            this.to = type.store(n);
        }

        abstract void put(int row, int from, int end);

        @Override
        final void at(int part, int row, Cells c) {
            if (gone != null && !c.quoted && missing.has(b, c.from, c.to)) {
                gone[row] = true;
            } else {
                put(row, c.from, c.to);
            }
        }

        @Override
        Layout done() {
            final Layout x = new Layout.Numbers(Column.of(type, to));
            return gone == null ? x : some(x, gone);
        }
    }

    private static Layout some(Layout x, boolean[] gone) {
        return Layout.options(Index.fill(gone.length, i -> gone[i] ? Index.NOWHERE : i), x);
    }

    private static Reader reader(byte[] b, int kind, Type as, int n, int parts, Words missing, String name, Wrong wrong) {
        final boolean some = (kind & GONE) != 0;
        final Type t = as instanceof Type.Opt o ? o.of() : as;
        final int number = WHOLE | NEGATIVE | BIG | HUGE | REAL;
        final int what = kind & ~GONE;
        int way;
        if (t instanceof Type.Num d) {
            way = d.of().isBool() ? TRUTH : d.of().kind == DType.Kind.DATETIME ? DATE : d.of().isComplex() ? COMPLEX : d.of().isFloat() ? REAL
                : (what & (BIG | HUGE)) != 0 && !d.of().isUnsigned() ? REAL : WHOLE;
            final int able = way == REAL ? number : way == COMPLEX ? number | COMPLEX : way == WHOLE ? WHOLE | NEGATIVE | BIG : way == DATE ? DATE | UNIT * 31
                : TRUTH;
            if ((what & ~able) != 0) {
                return refuse(b, able, missing, name, d.of(), wrong);
            }
        } else if (t instanceof Type.Str || t instanceof Type.Cat) {
            way = TEXT;
        } else if (t != null) {
            way = NESTED;
        } else {
            way = what == 0 ? 0 : (what & TEXT) != 0 ? TEXT : (what & ~NESTED) == 0 ? NESTED : (what & ~TRUTH) == 0 ? TRUTH : (what & ~(DATE | UNIT * 31)) == 0 ? DATE
                : (what & ~number) == 0 ? (what & (REAL | HUGE)) != 0 || (what & BIG) != 0 && (what & NEGATIVE) != 0 ? REAL : WHOLE
                : (what & ~(number | COMPLEX)) == 0 ? COMPLEX : TEXT;
        }
        return switch (way) {
            case 0 -> new Reader() {
                @Override
                void at(int part, int row, Cells c) {
                    // there is nothing in it
                }

                @Override
                Layout done() {
                    return Layout.options(Index.fill(n, i -> Index.NOWHERE), new Layout.Nothing());
                }
            };
            case WHOLE -> new Fill(b, n, some, missing, (what & BIG) != 0 ? DType.UINT64 : DType.INT64) {
                private final long[] v = (long[]) to;

                @Override
                void put(int row, int from, int end) {
                    v[row] = integer(b, from, end);
                }
            };
            case REAL -> new Fill(b, n, some, missing, DType.FLOAT64) {
                private final double[] v = (double[]) to;

                @Override
                void put(int row, int from, int end) {
                    v[row] = real(b, from, end);
                }
            };
            case TRUTH -> new Fill(b, n, some, missing, DType.BOOL) {
                private final byte[] v = (byte[]) to;

                @Override
                void put(int row, int from, int end) {
                    v[row] = (byte) (b[from] == 't' || b[from] == 'T' ? 1 : 0);
                }
            };
            case COMPLEX -> new Fill(b, n, some, missing, DType.COMPLEX128) {
                private final double[] v = (double[]) to;

                @Override
                void put(int row, int from, int end) {
                    final int p = part(b, from, end);
                    if (p == end) {
                        v[2 * row] = real(b, from, end);
                    } else if (p == end - 1) {
                        v[2 * row + 1] = real(b, from, p);
                    } else {
                        v[2 * row] = real(b, from, p);
                        v[2 * row + 1] = real(b, p, end - 1);
                    }
                }
            };
            case DATE -> {
                int u = 0;
                for (int i = 0; i < UNITS.length; i++) {
                    u = (kind & UNIT << i) != 0 ? i : u;
                }
                final String unit = t instanceof Type.Num d ? d.of().unit : UNITS[u];
                yield new Fill(b, n, some, missing, DType.datetime(unit)) {
                    private final long[] v = (long[]) to;

                    @Override
                    void put(int row, int from, int end) {
                        final String s = new String(b, from, end - from, StandardCharsets.US_ASCII);
                        try {
                            v[row] = Numerals.parseDate(s, unit)[0];
                        } catch (java.time.DateTimeException e) {
                            throw wrong.at(row, "no date '" + s + "' in column '" + name + "'");
                        }
                    }
                };
            }
            case NESTED -> new Pieces(b, n, parts, some, missing) {
                @Override
                void put(Grow.Bytes into, int row, Cells c) {
                    // each on a line of its own; lines inside a cell are blanks to JSON
                    for (int i = c.from; i < c.to; i++) {
                        into.add(b[i] == '\n' || b[i] == '\r' ? ' ' : b[i]);
                        i += c.quoted && c.twice && b[i] == c.quote ? 1 : 0;
                    }
                }

                @Override
                Layout read(byte[] all, int[] end) {
                    final byte[] lines = new byte[all.length + 5 * n];
                    int o = 0;
                    for (int r = 0; r < n; r++) {
                        final int lo = r == 0 ? 0 : end[r - 1];
                        if (gone != null && gone[r] || end[r] == lo) {
                            o = copy("null".getBytes(StandardCharsets.US_ASCII), 0, 4, lines, o);
                        } else {
                            o = copy(all, lo, end[r], lines, o);
                        }
                        lines[o++] = '\n';
                    }
                    try {
                        final JsonIO.Style p = JsonIO.Style.PLAIN;
                        return JsonIO.read(new java.io.ByteArrayInputStream(lines, 0, o), new JsonIO.Style(true, null, null, null, null, null, t, p.indent())).layout();
                    } catch (IllegalArgumentException e) {
                        if (t != null) {
                            throw new IllegalArgumentException("column '" + name + "': " + e.getMessage(), e);
                        }
                        // it only looked like it
                        return text(all, end);
                    }
                }
            };
            default -> new Pieces(b, n, parts, some, missing) {
                @Override
                void put(Grow.Bytes into, int row, Cells c) {
                    if (!c.quoted || !c.twice) {
                        into.add(b, c.from, c.to);
                        return;
                    }
                    for (int i = c.from; i < c.to; i++) {
                        into.add(b[i]);
                        i += b[i] == c.quote ? 1 : 0;
                    }
                }

                @Override
                Layout read(byte[] all, int[] end) {
                    return text(all, end);
                }
            };
        };
    }

    private static int copy(byte[] from, int lo, int hi, byte[] to, int at) {
        System.arraycopy(from, lo, to, at, hi - lo);
        return at + hi - lo;
    }

    /** Says which cell cannot be what the column was said to be of. */
    private static Reader refuse(byte[] b, int able, Words missing, String name, DType type, Wrong wrong) {
        return new Reader() {
            @Override
            void at(int part, int row, Cells c) {
                if ((kind(b, c.from, c.to, c.quoted, missing) & ~(able | GONE)) != 0) {
                    throw wrong.at(row, "'" + c.text() + "' in column '" + name + "' is not of type " + type.name());
                }
            }

            @Override
            Layout done() {
                throw new IllegalStateException();
            }
        };
    }

    /** Cells kept as bytes, each part of the file in its own buffer until all are there. */
    private abstract static class Pieces extends Reader {
        final byte[] b;
        final int n;
        final boolean[] gone;
        final Words missing;
        private final Grow.Bytes[] part;
        private final int[] size;

        Pieces(byte[] b, int n, int parts, boolean some, Words missing) {
            this.b = b;
            this.n = n;
            this.gone = some ? new boolean[n] : null;
            this.missing = missing;
            part = new Grow.Bytes[parts];
            size = new int[n];
        }

        abstract void put(Grow.Bytes into, int row, Cells c);

        abstract Layout read(byte[] all, int[] end);

        @Override
        final void at(int p, int row, Cells c) {
            if (part[p] == null) {
                part[p] = new Grow.Bytes();
            }
            if (gone != null && !c.quoted && missing.has(b, c.from, c.to)) {
                gone[row] = true;
                return;
            }
            final int before = part[p].size();
            put(part[p], row, c);
            size[row] = part[p].size() - before;
        }

        final Layout text(byte[] all, int[] end) {
            final int[] o = new int[n + 1];
            System.arraycopy(end, 0, o, 1, n);
            final Layout x = new Layout.Text(Spans.offsets(o), Column.of(DType.UINT8, all), false, Meta.NONE);
            return gone == null ? x : some(x, gone);
        }

        @Override
        final Layout done() {
            long total = 0;
            for (Grow.Bytes p : part) {
                total += p == null ? 0 : p.size();
            }
            if (total > Integer.MAX_VALUE - 16) {
                throw Spans.tooMany();
            }
            final byte[] all = new byte[(int) total];
            int at = 0;
            for (Grow.Bytes p : part) {
                if (p != null) {
                    at = copy(p.array(), 0, p.size(), all, at);
                }
            }
            int sum = 0;
            for (int r = 0; r < n; r++) {
                sum += size[r];
                size[r] = sum;
            }
            return read(all, size);
        }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Writing
    // ------------------------------------------------------------------------------------------------------------------

    /** Puts a cell at the end of some bytes. */
    private interface Put {
        void at(int i, Grow.Bytes out);
    }

    /**
     * Writes a table: records in records as columns {@code a.b}, lists as JSON. Text that would be read as something else is
     * between quotes.
     *
     * @param digits how many digits real numbers have, 0 for as many as they need
     */
    static void write(Sheaf x, OutputStream out, int sep, boolean header, String missing, int digits) throws IOException {
        final Layout y = x.layout();
        final List<Show.Header> h = Show.isTable(y) ? Show.headers(y) : List.of(new Show.Header("values", y));
        final Words words = new Words(Style.MISSING);
        // a line with nothing on it is no row, and nothing between blanks is no cell
        final byte[] none = (missing != null ? missing : h.size() == 1 || sep == ' ' ? "NA" : "").getBytes(StandardCharsets.UTF_8);
        if (header) {
            final Grow.Bytes b = new Grow.Bytes();
            for (int f = 0; f < h.size(); f++) {
                if (f > 0) {
                    b.add(sep);
                }
                final byte[] name = h.get(f).name().getBytes(StandardCharsets.UTF_8);
                quoted(name, 0, name.length, sep, words, b);
            }
            b.add('\n');
            out.write(b.array());
        }
        final int block = 1 << 14;
        final int many = 8;
        for (int from = 0; from < y.length; from += block * many) {
            final int base = from;
            final int parts = Math.min(many, (y.length - from + block - 1) / block);
            final byte[][] done = new byte[parts][];
            Par.loop(parts, 1, (lo, hi) -> {
                for (int p = lo; p < hi; p++) {
                    final int a = base + p * block;
                    final int z = Math.min(y.length, a + block);
                    final Put[] put = new Put[h.size()];
                    for (int f = 0; f < put.length; f++) {
                        put[f] = put(h.get(f).column().slice(a, z), sep, none, words, digits);
                    }
                    final Grow.Bytes b = new Grow.Bytes();
                    for (int r = 0; r < z - a; r++) {
                        for (int f = 0; f < put.length; f++) {
                            if (f > 0) {
                                b.add(sep);
                            }
                            put[f].at(r, b);
                        }
                        b.add('\n');
                    }
                    done[p] = b.array();
                }
            });
            for (byte[] b : done) {
                out.write(b);
            }
        }
    }

    private static void ascii(String s, Grow.Bytes out) {
        for (int i = 0; i < s.length(); i++) {
            out.add(s.charAt(i));
        }
    }

    private static Put put(Layout x, int sep, byte[] none, Words words, int digits) {
        final Layout y = x.now();
        return switch (y) {
            case Layout.Options o -> {
                final Put p = put(o.content, sep, none, words, digits);
                yield (i, out) -> {
                    if (o.index.at(i) < 0) {
                        out.add(none, 0, none.length);
                    } else {
                        p.at(o.index.at(i), out);
                    }
                };
            }
            case Layout.Coded c -> {
                final Put p = put(c.dictionary, sep, none, words, digits);
                yield (i, out) -> p.at(c.codes.at(i), out);
            }
            case Layout.Numbers n when n.column.type.isTime() -> (i, out) -> {
                final long v = n.column.whole(i);
                if (v == Numerals.NAT) {
                    out.add(none, 0, none.length);
                } else {
                    ascii(n.column.type.kind == DType.Kind.DATETIME ? Numerals.date(v, n.column.type.unit) : Long.toString(v), out);
                }
            };
            case Layout.Numbers n -> (i, out) -> ascii(Show.number(n.column, i, digits), out);
            case Layout.Text t when !t.raw -> (i, out) -> {
                final byte[] b = t.bytes(i);
                quoted(b, 0, b.length, sep, words, out);
            };
            case Layout.Text t -> (i, out) -> {
                final byte[] b = Base64.getEncoder().encode(t.bytes(i));
                quoted(b, 0, b.length, sep, words, out);
            };
            default -> {
                // each element as a line of JSON
                final java.io.ByteArrayOutputStream lines = new java.io.ByteArrayOutputStream();
                JsonIO.write(y, false, JsonIO.Style.PLAIN.ofLines(), lines);
                final byte[] b = lines.toByteArray();
                final int[] end = new int[y.length];
                for (int i = 0, r = 0; r < end.length; i++) {
                    if (b[i] == '\n') {
                        end[r++] = i;
                    }
                }
                yield (i, out) -> quoted(b, i == 0 ? 0 : end[i - 1] + 1, end[i], sep, words, out);
            }
        };
    }

    /** Text as it is when it is read as itself, or between quotes. */
    private static void quoted(byte[] b, int from, int to, int sep, Words missing, Grow.Bytes out) {
        // bytes above 127 are negative, and as good as letters
        boolean plain = to > from && (b[from] > ' ' || b[from] < 0) && b[to - 1] != ' ' && b[to - 1] != '\t' && kind(b, from, to, false, missing) == TEXT;
        for (int i = from; i < to && plain; i++) {
            plain = b[i] != sep && b[i] != '"' && b[i] != '\n' && b[i] != '\r' && b[i] != '#' && (sep != ' ' || b[i] != '\t');
        }
        if (plain) {
            out.add(b, from, to);
            return;
        }
        out.add('"');
        for (int i = from; i < to; i++) {
            if (b[i] == '"') {
                out.add('"');
            }
            out.add(b[i]);
        }
        out.add('"');
    }


    /** Words that stand for nothing, the usual ones or those given. */
    static Set<String> missing(List<String> given) {
        return given == null ? Style.MISSING : new HashSet<>(given);
    }
}
