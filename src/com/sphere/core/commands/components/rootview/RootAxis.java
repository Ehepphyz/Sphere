package com.sphere.core.commands.components.rootview;

/** A TAxis: how many bins, over what range, and their labels if uneven. */
public final class RootAxis {

    public String name = "";
    public String title = "";
    public int bins;
    public double min;
    public double max;
    /** Bin edges when the binning is not uniform; empty when it is. */
    public double[] edges = new double[0];
    /**
     * The bins' text labels (TAxis::SetBinLabel), indexed by bin from 1; null
     * when the axis has none. A labeled axis is a list of categories, and the
     * numbers under it mean nothing to whoever reads the plot.
     */
    public String[] labels;

    public boolean hasLabels() {
        return labels != null;
    }

    /** The label of a bin counted from 1; null when it has none. */
    public String label(int bin) {
        return labels != null && bin >= 1 && bin < labels.length ? labels[bin] : null;
    }

    public boolean isVariable() {
        return edges.length == bins + 1;
    }

    public double edge(int bin) {
        if (isVariable()) {
            return edges[Math.max(0, Math.min(bins, bin))];
        }
        if (bins <= 0) {
            return min;
        }
        return min + (max - min) * bin / bins;
    }

    public double center(int bin) {
        return (edge(bin) + edge(bin + 1)) / 2.0;
    }

    public double width(int bin) {
        return edge(bin + 1) - edge(bin);
    }

    /**
     * Reads a TAxis. The members up to the bin edges are the ones a viewer
     * needs, then the bin labels when there are some; the attributes and
     * whatever is not understood are stepped over through the byte count.
     */
    static RootAxis read(RootBuffer b) {
        RootAxis axis = new RootAxis();
        RootBuffer.Header header = b.beginObject();

        String[] named = b.readTNamed();
        axis.name = named[0];
        axis.title = named[1];

        // TAttAxis, whose own byte count says where it ends
        RootBuffer.Header attributes = b.beginObject();
        b.endObject(attributes);

        axis.bins = b.i32();
        axis.min = b.f64();
        axis.max = b.f64();
        axis.edges = b.readArrayD();

        if (header.hasCount() && header.version >= 9 && axis.bins > 0) {
            try {
                axis.labels = readLabels(b, header.end, axis.bins);
            } catch (RuntimeException unreadable) {
                // The labels are a bonus: the axis is right without them.
                axis.labels = null;
            }
        }

        b.endObject(header);
        return axis;
    }

    /** kNewClassTag, kClassMask and kByteCountMask of TBufferFile. */
    private static final long NEW_CLASS = 0xFFFFFFFFL;
    private static final long CLASS_MASK = 0x80000000L;
    private static final long COUNT_MASK = 0x40000000L;

    /**
     * What follows the edges: fFirst, fLast, fBits2, fTimeDisplay,
     * fTimeFormat, then fLabels, a THashList of TObjString that carry their
     * bin in fUniqueID (that is how TAxis::SetBinLabel files them). Every
     * object is behind a byte count, so whatever is not the expected shape
     * ends the reading instead of being misread, and the axis keeps no labels.
     */
    private static String[] readLabels(RootBuffer b, int axisEnd, int bins) {
        b.i32();                                     // fFirst
        b.i32();                                     // fLast
        b.u16();                                     // fBits2
        b.u8();                                      // fTimeDisplay
        b.string();                                  // fTimeFormat
        if (b.position() + 8 > axisEnd) {
            return null;
        }
        final int listAt = b.position();
        final long word = b.u32();
        // No list, or one met before (a reference): nothing to read here.
        if (word == 0 || word == NEW_CLASS || (word & COUNT_MASK) == 0) {
            return null;
        }
        final int listEnd = listAt + 4 + (int) (word & ~COUNT_MASK);
        if (listEnd > axisEnd) {
            return null;
        }
        if (!classTag(b, listEnd)) {
            return null;
        }
        final RootBuffer.Header list = b.beginObject();
        if (list.version <= 3) {
            return null;                             // a TList older than its option strings
        }
        b.skipTObject();
        b.string();                                  // fName
        final int count = b.i32();
        if (count <= 0 || count > 1_000_000) {
            return null;
        }
        final String[] labels = new String[bins + 1];
        boolean any = false;
        for (int i = 0; i < count && b.position() + 4 <= listEnd; i++) {
            final int itemAt = b.position();
            final long item = b.u32();
            if (item == 0) {
                b.string();                          // an empty slot keeps its option too
                continue;
            }
            if (item == NEW_CLASS || (item & COUNT_MASK) == 0) {
                break;                               // a reference: the rest cannot be placed
            }
            final int itemEnd = itemAt + 4 + (int) (item & ~COUNT_MASK);
            if (itemEnd > listEnd || !classTag(b, itemEnd)) {
                break;
            }
            b.beginObject();                         // TObjString's own header
            if ((b.u16() & 0x4000) != 0) {           // TObject: its version...
                b.u16();
                b.u16();
            }
            final int bin = b.i32();                 // ...fUniqueID, the bin...
            final int bits = b.i32();                // ...and fBits
            if ((bits & (1 << 4)) != 0) {
                b.u16();                             // the process id of a referenced object
            }
            final String text = b.string();
            b.position(itemEnd);
            b.string();                              // the option TList keeps beside each item
            if (bin >= 1 && bin <= bins) {
                labels[bin] = text;
                any = true;
            }
        }
        return any ? labels : null;
    }

    /** A class tag: a new class with its name, or a class met before; false for anything else. */
    private static boolean classTag(RootBuffer b, int limit) {
        final long tag = b.u32();
        if (tag == NEW_CLASS) {
            while (b.position() < limit && b.u8() != 0) {
                // the class name, up to its terminating zero
            }
            return b.position() < limit;
        }
        return (tag & CLASS_MASK) != 0;
    }

    @Override
    public String toString() {
        return String.format(java.util.Locale.ROOT, "%d bins, %.4g to %.4g",
                             bins, min, max);
    }
}
