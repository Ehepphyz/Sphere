package com.sphere.core.commands.components.sedit;

import java.awt.geom.Rectangle2D;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.zip.GZIPInputStream;

/**
 * Which place of the PDF each line of the source made, and back: read from the file LaTeX leaves with -synctex=1. Places
 * of the PDF are in points from the top left corner of the page.
 */
final class SyncTex {

    /** A stretch of a printed line, from a page counted from 0. */
    record Spot(int page, Rectangle2D box) {
    }

    /** A line of a file, from 1. */
    record Line(Path file, int line) {
    }

    /** Scaled points of TeX in a point of PDF. */
    private static final double SP = 65536 * 72.27 / 72;

    // one entry a record: what it is, its file, its line, its place, its size; the box that holds it
    private byte[] kind = new byte[4096];
    private int[] tag = new int[4096], line = new int[4096], h = new int[4096], v = new int[4096], w = new int[4096],
        up = new int[4096], down = new int[4096], in = new int[4096];
    private int n;
    private final List<int[]> pages = new ArrayList<>();
    private final Map<Integer, Path> files = new HashMap<>();
    private double unit = 1;
    private int dx, dy;

    private SyncTex() {
    }

    /** Reads a .synctex.gz; files gives the document's file a name stands for, or null for one that is not its own. */
    static SyncTex read(Path gz, Function<String, Path> files) throws IOException {
        final SyncTex s = new SyncTex();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(new GZIPInputStream(Files.newInputStream(gz), 1 << 16),
            StandardCharsets.UTF_8), 1 << 16)) {
            String l;
            int first = 0, depth = 0;
            final int[] open = new int[4096];
            double magnification = 1000;
            while ((l = r.readLine()) != null) {
                if (l.isEmpty()) {
                    continue;
                }
                final char c = l.charAt(0);
                switch (c) {
                    case 'I' -> {
                        if (l.startsWith("Input:")) {
                            final int b = l.indexOf(':', 6);
                            final Path p = files.apply(l.substring(b + 1));
                            if (p != null) {
                                s.files.put(Integer.parseInt(l.substring(6, b)), p);
                            }
                        }
                    }
                    case 'M' -> {
                        if (l.startsWith("Magnification:")) {
                            magnification = Double.parseDouble(l.substring(14));
                        }
                    }
                    case 'U' -> {
                        if (l.startsWith("Unit:")) {
                            s.unit = Double.parseDouble(l.substring(5)) * magnification / 1000;
                        }
                    }
                    case 'X' -> s.dx = l.startsWith("X Offset:") ? Integer.parseInt(l.substring(9)) : s.dx;
                    case 'Y' -> s.dy = l.startsWith("Y Offset:") ? Integer.parseInt(l.substring(9)) : s.dy;
                    case '{' -> {
                        first = s.n;
                        depth = 0;
                    }
                    case '}' -> {
                        final int page = Integer.parseInt(l.substring(1));
                        while (s.pages.size() < page) {
                            s.pages.add(new int[] {0, 0});
                        }
                        s.pages.set(page - 1, new int[] {first, s.n});
                    }
                    case '[', '(', 'h', 'v', 'x', 'g', 'k', '$', 'r' -> {
                        s.add(l, c, depth == 0 ? -1 : open[Math.min(depth, open.length) - 1]);
                        if (c == '[' || c == '(') {
                            if (depth < open.length) {
                                open[depth] = s.n - 1;
                            }
                            depth++;
                        }
                    }
                    case ']', ')' -> depth = Math.max(0, depth - 1);
                    default -> {
                    }
                }
            }
        } catch (NumberFormatException e) {
            throw new IOException("This SyncTeX file cannot be read: " + e.getMessage());
        }
        return s;
    }

    private static int number(String l, int[] at) {
        int k = at[0];
        boolean minus = false;
        if (k < l.length() && l.charAt(k) == '-') {
            minus = true;
            k++;
        }
        int x = 0;
        while (k < l.length() && l.charAt(k) >= '0' && l.charAt(k) <= '9') {
            x = x * 10 + l.charAt(k++) - '0';
        }
        // past the sign that follows: a comma or a colon
        at[0] = k + 1;
        return minus ? -x : x;
    }

    private void add(String l, char c, int box) {
        if (n == kind.length) {
            final int m = n * 2;
            kind = Arrays.copyOf(kind, m);
            tag = Arrays.copyOf(tag, m);
            line = Arrays.copyOf(line, m);
            h = Arrays.copyOf(h, m);
            v = Arrays.copyOf(v, m);
            w = Arrays.copyOf(w, m);
            up = Arrays.copyOf(up, m);
            down = Arrays.copyOf(down, m);
            in = Arrays.copyOf(in, m);
        }
        final int[] at = {1};
        kind[n] = (byte) c;
        tag[n] = number(l, at);
        line[n] = number(l, at);
        h[n] = number(l, at);
        v[n] = number(l, at);
        w[n] = at[0] < l.length() ? number(l, at) : 0;
        up[n] = at[0] < l.length() ? number(l, at) : 0;
        down[n] = at[0] < l.length() ? number(l, at) : 0;
        in[n] = box;
        n++;
    }

    private double x(int sp) {
        return (sp * unit + dx) / SP;
    }

    private double y(int sp) {
        return (sp * unit + dy) / SP;
    }

    int pageCount() {
        return pages.size();
    }

    /** True for a file that made something of the PDF. */
    boolean knows(Path file) {
        return files.containsValue(file);
    }

    /** The places a line printed; those of the nearest line that printed something when it did not itself. */
    List<Spot> find(Path file, int wanted) {
        int best = Integer.MAX_VALUE, near = -1;
        for (int k = 0; k < n; k++) {
            if (leaf(k) && file.equals(files.get(tag[k]))) {
                // a line below counts as nearer than one above: a formula is known by its end
                final int d = line[k] >= wanted ? 2 * (line[k] - wanted) : 2 * (wanted - line[k]) + 1;
                if (d < best) {
                    best = d;
                    near = line[k];
                }
            }
        }
        if (near < 0 || best > 60) {
            return List.of();
        }
        // the stretch of each printed line the records of that source line cover
        final Map<Integer, int[]> boxes = new LinkedHashMap<>();
        for (int k = 0; k < n; k++) {
            if (line[k] == near && leaf(k) && file.equals(files.get(tag[k])) && in[k] >= 0) {
                int b = in[k];
                while (b >= 0 && kind[b] != '(') {
                    b = in[b];
                }
                if (b < 0) {
                    continue;
                }
                final int[] r = boxes.computeIfAbsent(b, q -> new int[] {Integer.MAX_VALUE, Integer.MIN_VALUE, 0});
                // letters and boxes mark what is printed; spaces count only where there is nothing else
                final boolean ink = kind[k] == 'x' || kind[k] == 'h' && w[k] > 0 || kind[k] == 'r';
                if (ink && r[2] == 0) {
                    r[0] = Integer.MAX_VALUE;
                    r[1] = Integer.MIN_VALUE;
                    r[2] = 1;
                } else if (!ink && r[2] == 1) {
                    continue;
                }
                r[0] = Math.min(r[0], kind[k] == 'x' ? Math.min(h[k], rightBefore(k)) : h[k]);
                r[1] = Math.max(r[1], kind[k] == 'h' || kind[k] == 'r' ? h[k] + Math.max(0, w[k]) : h[k]);
            }
        }
        final List<Spot> out = new ArrayList<>();
        for (Map.Entry<Integer, int[]> e : boxes.entrySet()) {
            final int b = e.getKey();
            final double left = x(e.getValue()[0]), right = x(e.getValue()[1]);
            final double top = y(v[b] - up[b]), bottom = y(v[b] + down[b]);
            if (bottom - top > 1 && bottom - top < 400) {
                out.add(new Spot(page(b), new Rectangle2D.Double(left, top, Math.max(4, right - left), bottom - top)));
            }
        }
        return out;
    }

    /** Where what stands before a record in its box ends: letters are written with their right end only. */
    private int rightBefore(int k) {
        int p = k - 1;
        while (p > in[k] && in[p] != in[k]) {
            p = in[p];
        }
        return p <= in[k] ? h[Math.max(0, in[k])] : kind[p] == 'h' || kind[p] == 'r' || kind[p] == '(' || kind[p] == '['
            ? h[p] + w[p] : h[p];
    }

    private boolean leaf(int k) {
        return kind[k] != '[' && kind[k] != '(' && kind[k] != 'v';
    }

    private int page(int k) {
        for (int p = 0; p < pages.size(); p++) {
            if (k >= pages.get(p)[0] && k < pages.get(p)[1]) {
                return p;
            }
        }
        return 0;
    }

    /** The line that printed what stands at a place, or null. */
    Line at(int page, double px, double py) {
        if (page < 0 || page >= pages.size()) {
            return null;
        }
        final int[] r = pages.get(page);
        // the smallest line box that holds the place, else the nearest
        int box = -1;
        double least = Double.MAX_VALUE;
        for (int k = r[0]; k < r[1]; k++) {
            if (kind[k] != '(' && kind[k] != 'h' || w[k] <= 0) {
                continue;
            }
            final double a = x(h[k]), b = x(h[k] + w[k]), t = y(v[k] - up[k]), d = y(v[k] + down[k]);
            final double gapX = Math.max(0, Math.max(a - px, px - b)), gapY = Math.max(0, Math.max(t - py, py - d));
            if (gapX > 30 || gapY > 24 || owner(k, r[1]) == null) {
                continue;
            }
            final double cost = (gapX + 2 * gapY) * 1e6 + (b - a) * Math.max(1, d - t);
            if (cost < least) {
                least = cost;
                box = k;
            }
        }
        if (box < 0) {
            return null;
        }
        // in it, the record that ends the stretch the place is in
        int after = -1, before = -1;
        for (int k = box + 1; k < r[1]; k++) {
            if (!inside(k, box)) {
                if (in[k] < box) {
                    break;
                }
                continue;
            }
            if (!leaf(k) || files.get(tag[k]) == null) {
                continue;
            }
            if (x(h[k]) >= px && (after < 0 || h[k] < h[after])) {
                after = k;
            } else if (x(h[k]) < px && (before < 0 || h[k] >= h[before])) {
                before = k;
            }
        }
        final int k = after >= 0 ? after : before >= 0 ? before : files.get(tag[box]) != null ? box : -1;
        return k < 0 ? null : new Line(files.get(tag[k]), line[k]);
    }

    private boolean inside(int k, int box) {
        int b = in[k];
        while (b > box) {
            b = in[b];
        }
        return b == box;
    }

    /** The file of a box, or of something in it; null when none is the document's. */
    private Path owner(int box, int end) {
        final Path own = files.get(tag[box]);
        if (own != null) {
            return own;
        }
        for (int k = box + 1; k < end && k < box + 60 && inside(k, box); k++) {
            if (files.get(tag[k]) != null) {
                return files.get(tag[k]);
            }
        }
        return null;
    }
}
