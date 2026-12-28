package com.sphere.core.sheaf;

import com.sphere.core.commands.components.rootview.RootAxis;
import com.sphere.core.commands.components.rootview.RootHistogram;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * How the numbers of an array are spread, over all of its lists: along one axis, along two, or for texts how many there are of
 * each. The bins, when they are not said, are as wide as the spread of the numbers asks for and end at round numbers; whole
 * numbers each have a bin of their own when there are not too many, and a few that lie very far from the rest are counted
 * beyond the ends instead of squeezing it into one bin.
 */
public final class Histogram {

    /** Between two of these additions are made in the same order, so that the sums never depend on the processors. */
    private static final int PIECE = 1 << 16;

    /** What bins there should be: any part may be left to the numbers. */
    public record Bins(Integer count, Double from, Double to) {
        public static final Bins ANY = new Bins(null, null, null);
    }

    public final String title;
    /** Where the bins end along the first axis, one more than there are bins. */
    public final double[] x;
    /** Those along the second one; null when there is one axis. */
    public final double[] y;
    /** The words counted, in place of numbers; null for numbers. */
    public final String[] words;
    /** The sum of the weights in each bin; bin 0 is what is below the first, the last one what is above, along each axis. */
    public final double[] sums;
    /** The sum of the squares of the weights, whose root is the uncertainty. */
    public final double[] squares;
    /** How many numbers there were, and how many places without one: missing, or not a number. */
    public final long entries;
    public final long none;
    /** The sums of w, w x and w x^2 of what is in the bins. */
    private final double[] moments;

    private Histogram(String title, double[] x, double[] y, String[] words, double[] sums, double[] squares, long entries, long none, double[] moments) {
        this.title = title;
        this.x = x;
        this.y = y;
        this.words = words;
        this.sums = sums;
        this.squares = squares;
        this.entries = entries;
        this.none = none;
        this.moments = moments;
    }

    /** The histogram of the numbers of an array, or of its texts. */
    public static Histogram of(Sheaf values, Sheaf weight, Bins bins, String title) {
        final Column[] c = columns(values, null, weight);
        if (c == null) {
            return words(values, weight, title);
        }
        final double[] v = c[0].doubles();
        final double[] edges = edges(v, c[0].type, bins);
        return filled(v, null, c[2] == null ? null : c[2].doubles(), edges, null, (int) (missing(values)), title);
    }

    /** The numbers of an array against those of another. */
    public static Histogram of(Sheaf values, Sheaf against, Sheaf weight, Bins bins, Bins other, String title) {
        final Column[] c = columns(values, against, weight);
        if (c == null) {
            throw new IllegalArgumentException("only numbers are drawn against each other");
        }
        final double[] v = c[0].doubles();
        final double[] u = c[1].doubles();
        return filled(v, u, c[2] == null ? null : c[2].doubles(), edges(v, c[0].type, bins), edges(u, c[1].type, other), 0, title);
    }

    /** The numbers of up to three arrays side by side, in one row; null when the first holds texts. */
    private static Column[] columns(Sheaf values, Sheaf against, Sheaf weight) {
        final List<Sheaf> all = new ArrayList<>(List.of(values));
        if (against != null) {
            all.add(against);
        }
        if (weight != null) {
            all.add(weight);
        }
        final Type t = inner(values.type());
        if (t instanceof Type.Str || t instanceof Type.Cat) {
            return null;
        }
        if (t instanceof Type.Rec r && !r.types().isEmpty()) {
            throw new IllegalArgumentException("a record is not drawn, one of its fields is: " + String.join(", ", r.fields()));
        }
        final Column[] out = new Column[3];
        if (all.size() == 1) {
            out[0] = numbers(Shapes.flatten(values.layout(), null));
            return out;
        }
        final Column[] c = beside(all);
        out[0] = c[0];
        out[1] = against == null ? null : c[1];
        out[2] = weight == null ? null : c[c.length - 1];
        return out;
    }

    /** The numbers of several arrays laid over one another, in rows: a place counts when each of them has a number there. */
    static Column[] beside(List<Sheaf> all) {
        Layout z = ((Sheaf) Catalog.call("zip", List.of(all), Map.of("optiontype_outside_record", true))).layout().now();
        while (true) {
            if (z instanceof Layout.Options o) {
                z = o.present().now();
            } else if (z instanceof Layout.Lists l) {
                z = l.packed().content.now();
            } else {
                break;
            }
        }
        if (!(z instanceof Layout.Fields r) || r.contents.size() != all.size()) {
            throw new IllegalArgumentException("arrays of numbers go together, not " + z.type().text());
        }
        final Column[] out = new Column[all.size()];
        for (int k = 0; k < out.length; k++) {
            out[k] = numbers(r.contents.get(k));
        }
        return out;
    }

    private static Column numbers(Layout x) {
        final Layout.Numbers n = x.now() instanceof Layout.Nothing ? new Layout.Numbers(Column.of(new double[0])) : Sheaf.of(x).layout().now() instanceof Layout.Numbers m ? m : null;
        if (n == null || n.column.type.isComplex()) {
            throw new IllegalArgumentException("numbers are needed for a histogram, not " + x.type().text());
        }
        return n.column;
    }

    private static Type inner(Type t) {
        return switch (t) {
            case Type.ListOf l -> inner(l.of());
            case Type.Opt o -> inner(o.of());
            default -> t;
        };
    }

    private static long missing(Sheaf x) {
        return inner(x.type()) instanceof Type.Num && x.type().text().contains("?") ? missing(x.layout()) : 0;
    }

    private static long missing(Layout x) {
        return switch (x.now()) {
            case Layout.Options o -> (long) o.length - o.index.present().length + missing(o.present());
            case Layout.Lists l -> missing(l.packed().content);
            default -> 0;
        };
    }

    // ------------------------------------------------------------------------------------------------------------------
    // The bins
    // ------------------------------------------------------------------------------------------------------------------

    static double[] edges(double[] v, DType type, Bins bins) {
        final Integer count = bins.count();
        if (count != null && (count < 1 || count > 1_000_000)) {
            throw new IllegalArgumentException("there are 1 to 1000000 bins, not " + count);
        }
        double lo = Double.POSITIVE_INFINITY;
        double hi = Double.NEGATIVE_INFINITY;
        for (double d : v) {
            if (d - d == 0) {
                lo = Math.min(lo, d);
                hi = Math.max(hi, d);
            }
        }
        if (!(lo <= hi)) {
            lo = 0;
            hi = 1;
        }
        final double from = bins.from() == null ? lo : bins.from();
        final double to = bins.to() == null ? hi : bins.to();
        if (bins.from() != null && bins.to() != null && !(from < to)) {
            throw new IllegalArgumentException("the bins go from less to more, not from " + Numerals.text(from) + " to " + Numerals.text(to));
        }
        final boolean whole = type.isInteger() || type.isBool();
        if (bins.from() != null && bins.to() != null) {
            return even(from, to, count != null ? count : whole && to - from <= 200 && to - from == Math.rint(to - from) ? (int) (to - from) : 60);
        }
        // a few of the numbers, in order, say how the others are spread
        final int step = Math.max(1, v.length >> 16);
        double[] s = new double[v.length / step + 1];
        int n = 0;
        for (int i = 0; i < v.length; i += step) {
            if (v[i] >= from && v[i] <= to) {
                s[n++] = v[i];
            }
        }
        s = Arrays.copyOf(s, n);
        Arrays.sort(s);
        double a = from;
        double b = to;
        if (n > 100) {
            // what lies ten times farther from the middle half than that is wide is counted beyond the end: a long tail, or a
            // value that stands for none, would leave one bin for all of the rest
            double low = s[n / 4];
            double high = s[n - 1 - n / 4];
            if (low == high) {
                low = s[n / 200];
                high = s[n - 1 - n / 200];
            }
            final double wide = high - low;
            if (wide > 0) {
                a = bins.from() == null ? Math.max(a, low - 10 * wide) : a;
                b = bins.to() == null ? Math.min(b, high + 10 * wide) : b;
            }
        }
        if (a > b) {
            // nothing is on the side that was asked for
            if (bins.from() != null) {
                b = a + Math.max(1, Math.abs(a) / 10);
            } else {
                a = b - Math.max(1, Math.abs(b) / 10);
            }
        }
        if (whole) {
            a = Math.floor(a);
            b = Math.floor(b) + 1;
            final double most = count == null ? 120 : count;
            final double each = b - a <= most ? 1 : Math.ceil((b - a) / most);
            final int k = (int) Math.max(1, Math.ceil((b - a) / each));
            // each bin holds as many whole numbers as the others, and its middle is the number when it holds one
            return even(a - 0.5, a - 0.5 + k * each, k);
        }
        if (a == b) {
            a -= 0.5;
            b += 0.5;
        }
        if (count != null) {
            return even(a, b, count);
        }
        final double spread = n < 4 ? 0 : s[(int) (0.75 * (n - 1))] - s[(int) (0.25 * (n - 1))];
        final double width = spread > 0 ? 2 * spread / Math.cbrt(v.length) : (b - a) / 40;
        final double many = Math.clamp((b - a) / width, 12, 120);
        final double each = round((b - a) / many);
        final double start = Math.floor(a / each + 1e-9) * each;
        final int k = (int) Math.max(1, Math.ceil((b - start) / each - 1e-9));
        final double[] out = new double[k + 1];
        final long first = Math.round(start / each);
        for (int i = 0; i <= k; i++) {
            // 0.3 rather than 0.30000000000000004
            out[i] = each >= 1 ? (first + i) * each : (first + i) / (double) Math.round(1 / each * 1e6) * 1e6;
            if (Math.abs(out[i] - (first + i) * each) > 1e-9 * each) {
                out[i] = (first + i) * each;
            }
        }
        if (b >= out[k]) {
            out[k] = Math.max(out[k], b);
        }
        return out;
    }

    private static double[] even(double from, double to, int count) {
        final double[] e = new double[count + 1];
        for (int i = 0; i <= count; i++) {
            e[i] = i == count ? to : from + (to - from) * i / count;
        }
        return e;
    }

    /** The next 1, 2, 2.5 or 5 times a power of ten. */
    private static double round(double w) {
        final double p = Math.pow(10, Math.floor(Math.log10(w)));
        final double m = w / p;
        return (m <= 1 ? 1 : m <= 2 ? 2 : m <= 2.5 ? 2.5 : m <= 5 ? 5 : 10) * p;
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Filling
    // ------------------------------------------------------------------------------------------------------------------

    /** The bin of a number: 0 below the first, one more than the last above it, -1 for what is no number. */
    private static int bin(double d, double[] e, double each) {
        final int n = e.length - 1;
        if (!(d >= e[0])) {
            return d != d ? -1 : 0;
        }
        if (d >= e[n]) {
            // the last bin has its end
            return d == e[n] ? n : n + 1;
        }
        if (each > 0) {
            int k = Math.min(n - 1, (int) ((d - e[0]) * each));
            while (d < e[k]) {
                k--;
            }
            while (d >= e[k + 1]) {
                k++;
            }
            return k + 1;
        }
        final int s = Arrays.binarySearch(e, d);
        return s >= 0 ? s + 1 : -s - 1;
    }

    /** One over the width of the bins when they are all as wide; 0 when they are not. */
    private static double each(double[] e) {
        final int n = e.length - 1;
        final double w = (e[n] - e[0]) / n;
        for (int i = 0; i < n; i++) {
            if (Math.abs(e[i + 1] - e[i] - w) > 0.4 * w) {
                return 0;
            }
        }
        return 1 / w;
    }

    static Histogram filled(double[] v, double[] u, double[] w, double[] x, double[] y, long none, String title) {
        final int nx = x.length + 1;
        final int size = nx * (y == null ? 1 : y.length + 1);
        final int pieces = Math.max(1, Math.ceilDiv(v.length, PIECE));
        final double[][] sums = new double[pieces][];
        final double[][] squares = new double[pieces][];
        final double[][] moments = new double[pieces][3];
        final long[] nans = new long[pieces];
        final double ex = each(x);
        final double ey = y == null ? 0 : each(y);
        final boolean few = size < 1 << 16;
        final double[] one = few ? null : new double[size];
        final double[] two = few || w == null ? null : new double[size];
        final Par.Piece fill = (a, b) -> {
            for (int p = a; p < b; p++) {
                final double[] s = few ? new double[size] : one;
                final double[] q = w == null ? null : few ? new double[size] : two;
                final double[] m = moments[p];
                for (int i = p * PIECE, end = Math.min(v.length, i + PIECE); i < end; i++) {
                    int k = bin(v[i], x, ex);
                    boolean in = k > 0 && k < nx - 1;
                    if (y != null && k >= 0) {
                        final int j = bin(u[i], y, ey);
                        in &= j > 0 && j < y.length;
                        k = j < 0 ? -1 : k + nx * j;
                    }
                    if (k < 0) {
                        nans[p]++;
                        continue;
                    }
                    final double c = w == null ? 1 : w[i];
                    s[k] += c;
                    if (q != null) {
                        q[k] += c * c;
                    }
                    if (in) {
                        m[0] += c;
                        m[1] += c * v[i];
                        m[2] += c * v[i] * v[i];
                    }
                }
                sums[p] = s;
                squares[p] = q;
            }
        };
        if (few) {
            Par.loop(pieces, 1, fill);
        } else {
            fill.run(0, pieces);
        }
        final double[] s = sums[0] == null ? new double[size] : sums[0];
        final double[] q = squares[0];
        final double[] m = moments[0];
        long nan = nans[0];
        for (int p = 1; p < pieces; p++) {
            for (int k = 0; few && k < size; k++) {
                s[k] += sums[p][k];
                if (q != null) {
                    q[k] += squares[p][k];
                }
            }
            for (int k = 0; k < 3; k++) {
                m[k] += moments[p][k];
            }
            nan += nans[p];
        }
        return new Histogram(title, x, y, null, s, q == null ? s : q, v.length - nan, none + nan, m);
    }

    private static Histogram words(Sheaf values, Sheaf weight, String title) {
        final Map<String, double[]> all = new TreeMap<>();
        Layout t = Shapes.flatten(values.layout(), null).now();
        if (weight != null) {
            throw new IllegalArgumentException("texts are counted, not weighed");
        }
        if (t instanceof Layout.Coded c) {
            t = c.decoded().now();
        }
        final Layout.Coded c = Groups.encode(t);
        final double[] n = new double[c.dictionary.length];
        for (int k : c.codes.array()) {
            if (k >= 0) {
                n[k]++;
            }
        }
        for (int k = 0; k < n.length; k++) {
            all.put(String.valueOf(c.dictionary.get(k)), new double[] {n[k]});
        }
        final List<Map.Entry<String, double[]>> order = new ArrayList<>(all.entrySet());
        order.sort((a, b) -> Double.compare(b.getValue()[0], a.getValue()[0]));
        final int most = Math.min(order.size(), 60);
        final double[] s = new double[most + 2];
        final String[] words = new String[most];
        long total = 0;
        for (int k = 0; k < order.size(); k++) {
            if (k < most) {
                words[k] = order.get(k).getKey();
                s[k + 1] = order.get(k).getValue()[0];
            } else {
                s[most + 1] += order.get(k).getValue()[0];
            }
            total += (long) order.get(k).getValue()[0];
        }
        return new Histogram(title, even(0, Math.max(1, most), Math.max(1, most)), null, words, s, s, total, 0, new double[3]);
    }

    // ------------------------------------------------------------------------------------------------------------------
    // What it says
    // ------------------------------------------------------------------------------------------------------------------

    public double mean() {
        return moments[1] / moments[0];
    }

    /** The standard deviation of what is in the bins. */
    public double deviation() {
        final double m = mean();
        return Math.sqrt(Math.max(0, moments[2] / moments[0] - m * m));
    }

    /** What is in the bins, those beyond the ends left out. */
    public double inside() {
        return words == null ? moments[0] : Arrays.stream(sums, 1, words.length + 1).sum();
    }

    /** A line on what there is. */
    public String summary() {
        final StringBuilder sb = new StringBuilder(entries + (entries == 1 ? " entry" : " entries"));
        if (words != null) {
            sb.append(", ").append(words.length).append(" words").append(sums[words.length + 1] > 0 ? " and others" : "");
        } else {
            if (moments[0] != 0) {
                sb.append(", mean ").append(Numerals.brief(mean(), 5)).append(", deviation ").append(Numerals.brief(deviation(), 5));
            }
            if (y == null) {
                sb.append(sums[0] != 0 ? ", " + Numerals.brief(sums[0], 6) + " below " + Numerals.brief(x[0], 6) : "")
                    .append(sums[x.length] != 0 ? ", " + Numerals.brief(sums[x.length], 6) + " above " + Numerals.brief(x[x.length - 1], 6) : "");
            }
        }
        return sb.append(none > 0 ? ", " + none + " without a number" : "").toString();
    }

    /** As Sphere draws it, in its Plots tab and elsewhere. */
    public RootHistogram plot() {
        if (words != null) {
            final RootHistogram h = RootHistogram.categories("sheaf", title, words, Arrays.copyOfRange(sums, 1, words.length + 1));
            h.xAxis.title = title;
            return h;
        }
        final RootHistogram h = new RootHistogram();
        h.name = "sheaf";
        h.title = title;
        h.className = y == null ? "TH1D" : "TH2D";
        h.dimensions = y == null ? 1 : 2;
        h.xAxis = axis(x);
        h.xAxis.title = title;
        if (y != null) {
            h.yAxis = axis(y);
        }
        h.contents = sums.clone();
        h.sumw2 = squares.clone();
        h.entries = entries;
        h.tsumw = moments[0];
        h.tsumw2 = Arrays.stream(squares).sum();
        h.tsumwx = moments[1];
        h.tsumwx2 = moments[2];
        return h;
    }

    private static RootAxis axis(double[] e) {
        final RootAxis a = new RootAxis();
        a.bins = e.length - 1;
        a.min = e[0];
        a.max = e[e.length - 1];
        final double w = (a.max - a.min) / a.bins;
        for (int i = 0; i < e.length; i++) {
            if (Math.abs(e[i] - (a.min + i * w)) > 1e-9 * w * a.bins) {
                a.edges = e.clone();
                break;
            }
        }
        return a;
    }

    /** Bars of text, for a console so many letters wide. */
    public String text(int wide) {
        if (y != null) {
            return map(wide);
        }
        final int n = x.length - 1;
        final String[] left = new String[words == null ? n : words.length];
        final String[] right = new String[left.length];
        int l = 0;
        int r = 0;
        double top = 0;
        double low = 0;
        for (int k = 0; k < left.length; k++) {
            left[k] = words != null ? words[k].length() > 32 ? words[k].substring(0, 29) + "..." : words[k]
                : x[k] + 0.5 == Math.rint(x[k] + 0.5) && x[k + 1] - x[k] == 1 && x[k] != Math.rint(x[k]) ? Numerals.brief(x[k] + 0.5, 12) : Numerals.brief(x[k], 6);
            right[k] = sums[k + 1] == Math.rint(sums[k + 1]) && Math.abs(sums[k + 1]) < 1e15 ? Long.toString((long) sums[k + 1]) : Numerals.brief(sums[k + 1], 5);
            l = Math.max(l, left[k].length());
            r = Math.max(r, right[k].length());
            top = Math.max(top, sums[k + 1]);
            low = Math.min(low, sums[k + 1]);
        }
        final int room = Math.max(10, wide - l - r - 4);
        final StringBuilder sb = new StringBuilder(title).append('\n');
        for (int k = 0; k < left.length; k++) {
            final double part = top - low > 0 ? Math.max(0, sums[k + 1]) / (top - low) * room : 0;
            final int eighths = (int) Math.round(part * 8);
            sb.append(words != null ? left[k] + " ".repeat(l - left[k].length()) : " ".repeat(l - left[k].length()) + left[k]).append("  ").append(" ".repeat(r - right[k].length())).append(right[k]).append("  ")
                .append("\u2588".repeat(eighths / 8)).append(eighths % 8 == 0 ? "" : String.valueOf((char) (0x2590 - eighths % 8))).append(sums[k + 1] > 0 && eighths == 0 ? "\u258f" : "").append('\n');
        }
        return sb.append(summary()).toString();
    }

    /** Two axes as shades. */
    private String map(int wide) {
        final int nx = x.length - 1;
        final int ny = y.length - 1;
        final int across = Math.ceilDiv(nx, Math.max(1, wide - 14));
        final int down = Math.ceilDiv(ny, 40);
        final double[][] cell = new double[Math.ceilDiv(ny, down)][Math.ceilDiv(nx, across)];
        double top = 0;
        for (int j = 0; j < ny; j++) {
            for (int i = 0; i < nx; i++) {
                top = Math.max(top, cell[j / down][i / across] += sums[i + 1 + (nx + 2) * (j + 1)]);
            }
        }
        final StringBuilder sb = new StringBuilder(title).append('\n');
        final String shades = " \u2591\u2592\u2593\u2588";
        for (int j = cell.length - 1; j >= 0; j--) {
            sb.append(String.format(Locale.ROOT, "%11s ", Numerals.brief(y[j * down], 5)));
            for (double c : cell[j]) {
                sb.append(shades.charAt(c <= 0 ? 0 : 1 + Math.min(3, (int) (4 * Math.sqrt(c / top)))));
            }
            sb.append('\n');
        }
        return sb.append(" ".repeat(12)).append(Numerals.brief(x[0], 5)).append(" ... ").append(Numerals.brief(x[nx], 5)).append('\n').append(summary()).toString();
    }
}
