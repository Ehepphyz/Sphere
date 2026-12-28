package com.sphere.core.commands.components.rootview;

/**
 * TAttLine, TAttFill and TAttMarker of an object read from a file: the colors
 * and styles it was drawn with. -1 (NaN for the marker size) means the block
 * was not read, and whoever draws the object keeps its own default.
 *
 * Reading them changes nothing for the decoders that call this: a block is
 * read only when it carries its byte count, never past the end that count
 * declares, and the decoder still jumps to that end itself afterwards.
 */
public final class RootAttributes {

    public int lineColor = -1;
    public int lineStyle = -1;
    public int lineWidth = -1;
    public int fillColor = -1;
    public int fillStyle = -1;
    public int markerColor = -1;
    public int markerStyle = -1;
    public double markerSize = Double.NaN;

    /** TAttLine (which 0), TAttFill (1) or TAttMarker (2), right after its header was read. */
    void read(RootBuffer b, RootBuffer.Header header, int which) {
        if (!header.hasCount()) {
            return;
        }
        final int room = header.end - b.position();
        try {
            switch (which) {
                case 0 -> {
                    if (room < 6) return;
                    lineColor = b.i16();
                    lineStyle = b.i16();
                    lineWidth = b.i16();
                }
                case 1 -> {
                    if (room < 4) return;
                    fillColor = b.i16();
                    fillStyle = b.i16();
                }
                case 2 -> {
                    if (room < 8) return;
                    markerColor = b.i16();
                    markerStyle = b.i16();
                    markerSize = Float.intBitsToFloat(b.i32());
                }
                default -> {
                }
            }
        } catch (RuntimeException unreadable) {
            // A short block: what was not read stays at its "not read" value.
        }
    }

    public boolean hasLine() {
        return lineColor >= 0;
    }

    public boolean hasFill() {
        return fillColor >= 0 && fillStyle >= 0;
    }

    public boolean hasMarker() {
        return markerColor >= 0;
    }
}
