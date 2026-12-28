package com.sphere.core.commands.components.rootview;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The histograms and graphs a saved TCanvas (or TPad) carries in its list of
 * primitives, pulled out without reading the pad itself.
 *
 * A pad's own members are many and change with every ROOT version; the way
 * the objects drawn in it are written does not. TList::Streamer writes each
 * one through TBufferFile::WriteObjectAny -- a byte count, a class tag
 * (kNewClassTag and the class name, or kClassMask | the offset where that
 * name was first written, plus kMapOffset), then the object, which opens with
 * its own byte count -- and after it the option it was drawn with. That shape
 * is looked for in the pad's bytes, and a candidate is kept only when
 *   - the byte count in front of the tag covers exactly the tag and the object,
 *   - the object decodes the way its own class says it was written,
 *   - it does not sit inside an object already kept (a TGraph's own axis
 *     histogram, the statistics of a histogram).
 * Sub-pads are found the same way, so each object knows which pad holds it.
 *
 * All of it is a guard rail around the readers that were already there: an
 * error on a candidate drops that candidate, an error on the pad leaves the
 * list empty, and the caller then shows the pad exactly as it did before.
 */
public final class RootCanvasContents {

    private static final int NEW_CLASS = 0xFFFFFFFF;
    private static final int CLASS_MASK = 0x80000000;
    private static final int COUNT_MASK = 0x40000000;
    /** TBufferFile's kMapOffset: offsets in the class map start past it. */
    private static final int MAP_OFFSET = 2;
    private static final int MAX_OBJECTS = 256;
    private static final int MAX_OPTION = 64;

    /** What the file's opening reads of its canvases at most; the rest is read when one is picked. */
    private static final long OPEN_BUDGET_BYTES = 64L * 1024 * 1024;
    private static final long OPEN_MAX_PAD_BYTES = 32L * 1024 * 1024;
    private static final int OPEN_MAX_PADS = 2000;

    private RootCanvasContents() {
    }

    /** One object found in a pad. */
    public static final class Primitive {
        public final String className;
        public final String name;
        public final String title;
        /** The object's bytes, from its own byte count on: what RootHistogram.decode and the others read. */
        public final byte[] bytes;
        /** The draw option the pad's list kept with it, "" when none was found. */
        public final String option;
        /** 0 for the canvas itself, k for the k-th sub-pad written in it. */
        public final int pad;
        /** How the buffer refers to this object once written (a legend entry names it so). */
        public final int ref;

        Primitive(String className, String name, String title, byte[] bytes, String option, int pad, int ref) {
            this.className = className;
            this.name = name;
            this.title = title;
            this.bytes = bytes;
            this.option = option;
            this.pad = pad;
            this.ref = ref;
        }
    }

    /** One line of a saved TLegend. */
    public static final class LegendLine {
        public final String label;
        public final String option;
        /** The object it stands for, as the buffer refers to it (Primitive.ref); 0 for none. */
        public final int ref;
        /** The entry's own colors, for a line that names no object. */
        public final RootAttributes look;

        LegendLine(String label, String option, int ref, RootAttributes look) {
            this.label = label;
            this.option = option;
            this.ref = ref;
            this.look = look;
        }
    }

    /** A saved TLegend: where its author put it, and its lines. */
    public static final class Legend {
        /** The box in the pad's NDC; NaN when it could not be read. */
        public double x1 = Double.NaN;
        public double y1 = Double.NaN;
        public double x2 = Double.NaN;
        public double y2 = Double.NaN;
        public int columns = 1;
        public double textSize;
        public final int pad;
        public final List<LegendLine> lines = new ArrayList<>();
        final int start;
        final int end;

        Legend(int start, int end, int pad) {
            this.start = start;
            this.end = end;
            this.pad = pad;
        }

        public boolean hasBox() {
            return !Double.isNaN(x1);
        }
    }

    /** What a pad's bytes gave: the objects drawn in it, and the colors saved with it. */
    public static final class Contents {
        public final List<Primitive> primitives = new ArrayList<>();
        /** The legends drawn in it, with their lines. */
        public final List<Legend> legends = new ArrayList<>();
        /**
         * TColor objects written with the canvas, by index. ROOT saves the
         * colors made at run time (TColor::GetColor("#d55e00")...) with the
         * first canvas written after they were made, and restores them when
         * that canvas is read, over the ones of the same index.
         */
        public final Map<Integer, java.awt.Color> colors = new HashMap<>();
    }

    public static boolean isPad(String className) {
        return "TCanvas".equals(className) || "TPad".equals(className);
    }

    // ---- reading ------------------------------------------------------------

    /**
     * The drawable objects of a pad's payload, in the order they were written.
     * keylen is the length of the key header in front of the payload: the
     * class map counts from the start of the key, not of the object. Never
     * throws; an empty list means nothing could be read with confidence.
     */
    public static List<Primitive> extract(byte[] payload, int keylen) {
        return contents(payload, keylen).primitives;
    }

    /** The objects and the colors of a pad's payload. Never throws. */
    public static Contents contents(byte[] payload, int keylen) {
        final Contents found = new Contents();
        if (payload == null || payload.length < 16 || keylen < 0) {
            return found;
        }
        try {
            scan(payload, keylen, found);
        } catch (RuntimeException | StackOverflowError damaged) {
            // A pad written in a shape this scan does not expect: keep what was
            // already recovered, never let it reach the viewer as a crash.
        }
        return found;
    }

    /** The objects drawn in a pad's key, read from the file. Never throws. */
    public static List<Primitive> read(RootFile file, RootNode pad) {
        return readContents(file, pad).primitives;
    }

    /** The objects and colors of a pad's key, read from the file. Never throws. */
    public static Contents readContents(RootFile file, RootNode pad) {
        if (file == null || pad == null || pad.key == null || !pad.isPad()) {
            return new Contents();
        }
        try {
            return contents(file.payload(pad.key), pad.key.keylen);
        } catch (java.io.IOException | RuntimeException | OutOfMemoryError unreadable) {
            return new Contents();
        }
    }

    private static final Map<RootFile, Map<Integer, java.awt.Color>> FILE_COLORS =
        java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());

    /**
     * Every color the canvases of a file carry, in the order written, read once
     * per open file and within the same budget as the opening. A canvas may
     * use colors that only another one carries: ROOT wrote them with whichever
     * canvas was saved first after they were made. Never throws.
     */
    public static Map<Integer, java.awt.Color> fileColors(RootFile file) {
        if (file == null) {
            return new HashMap<>();
        }
        final Map<Integer, java.awt.Color> known = FILE_COLORS.get(file);
        if (known != null) {
            return known;
        }
        final Map<Integer, java.awt.Color> all = new HashMap<>();
        try {
            collectColors(file, file.tree(), all, new long[] {OPEN_BUDGET_BYTES}, 0);
        } catch (java.io.IOException | RuntimeException | StackOverflowError unreadable) {
            // what was found so far is kept
        }
        final Map<Integer, java.awt.Color> kept = java.util.Collections.unmodifiableMap(all);
        FILE_COLORS.put(file, kept);
        return kept;
    }

    private static void collectColors(RootFile file, RootNode dir, Map<Integer, java.awt.Color> into,
                                      long[] budget, int depth) {
        if (dir == null || depth > 32) return;
        for (RootNode child : new ArrayList<>(dir.children)) {
            if (child.directory) {
                collectColors(file, child, into, budget, depth + 1);
                continue;
            }
            if (!child.isPad() || child.key == null) continue;
            final long size = Math.max(0, child.key.objlen);
            if (size > OPEN_MAX_PAD_BYTES || size > budget[0]) continue;
            budget[0] -= size;
            readContents(file, child).colors.forEach(into::putIfAbsent);
        }
    }

    private static void scan(byte[] p, int keylen, Contents found) {
        final ByteBuffer b = ByteBuffer.wrap(p).order(ByteOrder.BIG_ENDIAN);
        // Where each class name was first written, keyed as a class reference names it.
        final Map<Integer, String> classes = new HashMap<>();
        // Sub-pads met so far: {start, end, number}.
        final List<int[]> pads = new ArrayList<>();
        // The end of the last object kept: what is inside it is that object's business.
        int skipUntil = 0;

        for (int i = 4; i + 8 <= p.length && found.primitives.size() < MAX_OBJECTS; i++) {
            final int word = b.getInt(i);
            final String className;
            final int objectAt;

            if (word == NEW_CLASS) {
                final int nameEnd = nameEnd(p, i + 4);
                if (nameEnd < 0) continue;
                final String name = new String(p, i + 4, nameEnd - (i + 4), StandardCharsets.US_ASCII);
                if (!looksLikeClassName(name)) continue;
                // Recorded even inside a kept object: a later object may refer to it.
                classes.putIfAbsent(i + keylen + MAP_OFFSET, name);
                className = name;
                objectAt = nameEnd + 1;
            } else if ((word & CLASS_MASK) != 0 && (word & COUNT_MASK) == 0) {
                className = classes.get(word & ~CLASS_MASK);
                if (className == null) continue;
                objectAt = i + 4;
            } else {
                continue;
            }

            final int length = objectLength(b, p, objectAt);
            if (length < 0) continue;
            // The byte count in front of the tag covers the tag and the object, exactly.
            final int entry = b.getInt(i - 4);
            if ((entry & COUNT_MASK) == 0 || (entry & ~COUNT_MASK) != (objectAt - i) + length) continue;

            if ("TPad".equals(className)) {
                pads.add(new int[] {objectAt, objectAt + length, pads.size() + 1});
                continue;
            }
            if ("TColor".equals(className)) {
                color(p, objectAt, length, found.colors);
                continue;
            }
            if ("TLegend".equals(className)) {
                found.legends.add(legend(p, objectAt, length, padOf(pads, objectAt)));
                continue;
            }
            if ("TLegendEntry".equals(className)) {
                final Legend owner = legendAt(found.legends, objectAt);
                final LegendLine line = owner == null ? null : legendLine(p, objectAt, length);
                if (line != null) owner.lines.add(line);
                continue;
            }
            // An object written inside a legend entry is only named there, not drawn.
            if (i < skipUntil || !drawable(className) || legendAt(found.legends, objectAt) != null) continue;

            final byte[] bytes = java.util.Arrays.copyOfRange(p, objectAt, objectAt + length);
            // WriteObjectAny maps an object at its byte count's place, plus kMapOffset.
            final int ref = (i - 4) + keylen + MAP_OFFSET;
            final Primitive kept = verify(className, bytes, option(p, objectAt + length), padOf(pads, objectAt), ref);
            if (kept != null) {
                found.primitives.add(kept);
                skipUntil = objectAt + length;
            }
        }
    }

    /**
     * A TColor: TNamed, then fNumber, fRed, fGreen, fBlue, fHue, fLight,
     * fSaturation and, since its version 2, fAlpha. Kept only when it reads
     * as a color (an index, three components between 0 and 1).
     */
    private static void color(byte[] p, int at, int length, Map<Integer, java.awt.Color> into) {
        try {
            final RootBuffer b = new RootBuffer(java.util.Arrays.copyOfRange(p, at, at + length));
            final RootBuffer.Header outer = b.beginObject();
            if (!outer.hasCount()) return;
            b.readTNamed();
            if (outer.end - b.position() < 16) return;
            final int number = b.i32();
            final float red = b.f32();
            final float green = b.f32();
            final float blue = b.f32();
            float alpha = 1f;
            if (outer.end - b.position() >= 16) {
                b.f32();                    // fHue
                b.f32();                    // fLight
                b.f32();                    // fSaturation
                alpha = b.f32();
            }
            if (number < 0 || number > 1_000_000 || !unit(red) || !unit(green) || !unit(blue)) return;
            into.putIfAbsent(number, new java.awt.Color(red, green, blue, unit(alpha) ? alpha : 1f));
        } catch (RuntimeException unreadable) {
            // not a color after all
        }
    }

    private static boolean unit(float v) {
        return v >= 0f && v <= 1f;
    }

    /** The length of the object at a position, its own byte count included; -1 when there is none. */
    private static int objectLength(ByteBuffer b, byte[] p, int objectAt) {
        if (objectAt < 0 || objectAt + 6 > p.length) return -1;
        final int count = b.getInt(objectAt);
        if ((count & COUNT_MASK) == 0) return -1;
        final long length = (long) (count & ~COUNT_MASK) + 4;
        if (length < 6 || objectAt + length > p.length) return -1;
        return (int) length;
    }

    /** The innermost sub-pad holding a position, 0 for the canvas itself. */
    private static int padOf(List<int[]> pads, int at) {
        int best = 0;
        int bestSize = Integer.MAX_VALUE;
        for (int[] pad : pads) {
            if (at >= pad[0] && at < pad[1] && pad[1] - pad[0] < bestSize) {
                best = pad[2];
                bestSize = pad[1] - pad[0];
            }
        }
        return best;
    }

    /**
     * The option TList::Streamer writes after an object: one length byte, then
     * the characters. "" when what follows does not read as an option.
     */
    private static String option(byte[] p, int at) {
        if (at >= p.length) return "";
        final int n = p[at] & 0xFF;
        if (n == 0 || n > MAX_OPTION || at + 1 + n > p.length) return "";
        for (int k = at + 1; k <= at + n; k++) {
            final char c = (char) (p[k] & 0xFF);
            if (!(Character.isLetterOrDigit(c) || " ,;:.()[]_+-*/=<>!&|".indexOf(c) >= 0)) return "";
        }
        return new String(p, at + 1, n, StandardCharsets.US_ASCII).strip();
    }

    /** The innermost legend whose bytes hold a position, or null. */
    private static Legend legendAt(List<Legend> legends, int at) {
        Legend best = null;
        for (Legend l : legends) {
            if (at > l.start && at < l.end && (best == null || l.end - l.start < best.end - best.start)) best = l;
        }
        return best;
    }

    /**
     * A TLegend: TPave (TBox, then fX1NDC, fY1NDC, fX2NDC, fY2NDC...), TAttText,
     * then fPrimitives, fEntrySeparation, fMargin, fNColumns. Each part is
     * reached by the byte counts, and a value is kept only when it is sensible;
     * the lines are found as their own objects (TLegendEntry).
     */
    private static Legend legend(byte[] p, int at, int length, int pad) {
        final Legend l = new Legend(at, at + length, pad);
        try {
            final RootBuffer b = new RootBuffer(java.util.Arrays.copyOfRange(p, at, at + length));
            final RootBuffer.Header legend = b.beginObject();
            final RootBuffer.Header pave = b.beginObject();
            final RootBuffer.Header box = b.beginObject();
            if (!legend.hasCount() || !pave.hasCount() || !box.hasCount()) return l;
            // TBox ends with fX1, fY1, fX2, fY2 (what follows them is transient).
            double[] corners = null;
            if (box.end - box.start >= 32 + 6) {
                b.position(box.end - 32);
                corners = new double[] {b.f64(), b.f64(), b.f64(), b.f64()};
            }
            b.endObject(box);
            if (pave.end - b.position() >= 32) {
                final double[] ndc = {b.f64(), b.f64(), b.f64(), b.f64()};
                if (isBox(ndc)) {
                    box(l, ndc);
                } else if (corners != null && isBox(corners)) {
                    // Never painted (written in batch before any Update): ROOT fills the NDC
                    // corners at the first paint, and until then a legend's NDC box is in TBox's.
                    box(l, corners);
                }
            }
            b.endObject(pave);
            final RootBuffer.Header text = b.beginObject();
            if (text.hasCount() && text.end - b.position() >= 8) {
                b.f32();                                    // fTextAngle
                final float size = b.f32();
                if (size > 0 && size < 0.5) l.textSize = size;
            }
            b.endObject(text);
            final int primitives = b.i32();
            if ((primitives & COUNT_MASK) != 0) b.skip(primitives & ~COUNT_MASK);
            if (legend.end - b.position() >= 12) {
                b.f32();                                    // fEntrySeparation
                b.f32();                                    // fMargin
                final int columns = b.i32();
                if (columns >= 1 && columns <= 12) l.columns = columns;
            }
        } catch (RuntimeException unreadable) {
            // the box stays unread: the legend is placed by whoever draws it
        }
        return l;
    }

    private static boolean inPad(double v) {
        return v >= -0.05 && v <= 1.05;
    }

    /** Four numbers that make a box of the pad, in NDC. */
    private static boolean isBox(double[] c) {
        return inPad(c[0]) && inPad(c[1]) && inPad(c[2]) && inPad(c[3])
            && c[2] - c[0] > 0.01 && c[3] - c[1] > 0.01;
    }

    private static void box(Legend l, double[] c) {
        l.x1 = c[0];
        l.y1 = c[1];
        l.x2 = c[2];
        l.y2 = c[3];
    }

    /**
     * A TLegendEntry: TObject, TAttText, TAttLine, TAttFill, TAttMarker, then
     * fObject (a reference to an object written before it, 0, or an object
     * written right there), fLabel and fOption. Null when it does not read whole.
     */
    private static LegendLine legendLine(byte[] p, int at, int length) {
        try {
            final RootBuffer b = new RootBuffer(java.util.Arrays.copyOfRange(p, at, at + length));
            final RootBuffer.Header outer = b.beginObject();
            if (!outer.hasCount()) return null;
            b.skipTObject();
            final RootBuffer.Header text = b.beginObject();
            b.endObject(text);
            final RootAttributes look = new RootAttributes();
            for (int k = 0; k < 3; k++) {
                final RootBuffer.Header h = b.beginObject();
                look.read(b, h, k);
                b.endObject(h);
            }
            final int pointer = b.i32();
            int ref = 0;
            if ((pointer & COUNT_MASK) != 0) {
                b.skip(pointer & ~COUNT_MASK);              // an object written in the entry itself
            } else if ((pointer & CLASS_MASK) == 0) {
                ref = pointer;
            }
            final String label = b.string();
            final String option = b.string();
            if (!b.landedInside(outer) || label.length() > 400) return null;
            return new LegendLine(label, option == null ? "" : option.strip(), ref, look);
        } catch (RuntimeException unreadable) {
            return null;
        }
    }

    /** The object decoded by the reader of its class; null when it does not read back whole. */
    private static Primitive verify(String className, byte[] bytes, String option, int pad, int ref) {
        try {
            final RootNode probe = new RootNode("", "", className, null);
            if (probe.isHistogram()) {
                final RootHistogram h = RootHistogram.decode(bytes, className);
                if (!h.consistent) return null;
                return new Primitive(className, nonBlank(h.name, className), h.title, bytes, option, pad, ref);
            }
            if (probe.isGraph2D()) {
                final RootGraph2D g = RootGraph2D.decode(bytes, className);
                if (!g.consistent || g.size() == 0) return null;
                return new Primitive(className, nonBlank(g.name, className), g.title, bytes, option, pad, ref);
            }
            if (probe.isGraph()) {
                final RootGraph g = RootGraph.decode(bytes, className);
                if (!g.consistent || g.size() == 0) return null;
                return new Primitive(className, nonBlank(g.name, className), g.title, bytes, option, pad, ref);
            }
        } catch (RuntimeException | StackOverflowError | OutOfMemoryError unreadable) {
            // not this class after all, or damaged: dropped
        }
        return null;
    }

    private static boolean drawable(String className) {
        final RootNode probe = new RootNode("", "", className, null);
        return probe.isHistogram() || probe.isGraph() || probe.isGraph2D();
    }

    private static int nameEnd(byte[] p, int from) {
        for (int j = from; j < p.length && j < from + 120; j++) {
            if (p[j] == 0) return j > from ? j : -1;
        }
        return -1;
    }

    private static boolean looksLikeClassName(String s) {
        if (s.isEmpty() || !(Character.isLetter(s.charAt(0)) || s.charAt(0) == '_')) return false;
        for (int k = 0; k < s.length(); k++) {
            final char c = s.charAt(k);
            if (!(Character.isLetterOrDigit(c) || c == '_' || c == ':' || c == '<' || c == '>' || c == ',' || c == ' ')) {
                return false;
            }
        }
        return true;
    }

    private static String nonBlank(String s, String fallback) {
        return s == null || s.isBlank() ? fallback : s;
    }

    // ---- the file's tree --------------------------------------------------------

    /**
     * Puts the objects read out of a pad under its node, as nodes without a
     * key. Marks the pad as read either way. Call it where the tree is shown
     * (the Swing thread); returns how many were added.
     */
    public static int attach(RootNode pad, Contents contents) {
        if (pad == null) return 0;
        pad.padRead = true;
        if (contents == null || contents.primitives.isEmpty()) return 0;
        pad.padContents = contents;
        final List<Primitive> primitives = contents.primitives;
        boolean subPads = false;
        for (Primitive p : primitives) subPads |= p.pad > 0;
        int added = 0;
        for (Primitive p : primitives) {
            final String title = subPads ? (p.title.isBlank() ? "" : p.title + "  ") + "[pad " + p.pad + "]" : p.title;
            final RootNode child = new RootNode(p.name, title, p.className, null);
            child.embedded = p.bytes;
            child.container = pad;
            child.drawOption = p.option;
            child.padIndex = p.pad;
            pad.children.add(child);
            added++;
        }
        return added;
    }

    /**
     * Reads, when the file is opened, the canvases of every directory, within
     * a budget so a file full of large canvases still opens at once; those past
     * it are read when picked. Never throws. Returns how many objects were added.
     */
    public static int attachAll(RootFile file, RootNode top) {
        final long[] budget = {OPEN_BUDGET_BYTES, OPEN_MAX_PADS};
        try {
            return attachAll(file, top, budget, 0);
        } catch (RuntimeException | StackOverflowError unexpected) {
            return 0;
        }
    }

    private static int attachAll(RootFile file, RootNode dir, long[] budget, int depth) {
        if (dir == null || depth > 32) return 0;
        int added = 0;
        for (RootNode child : new ArrayList<>(dir.children)) {
            if (child.directory) {
                added += attachAll(file, child, budget, depth + 1);
                continue;
            }
            if (!child.isPad() || child.padRead || child.key == null) continue;
            final long size = Math.max(0, child.key.objlen);
            if (size > OPEN_MAX_PAD_BYTES || size > budget[0] || budget[1] <= 0) continue;
            budget[0] -= size;
            budget[1]--;
            added += attach(child, readContents(file, child));
        }
        return added;
    }
}
