package com.sphere.core.commands.components.spherebrowser;

import com.sphere.core.commands.components.rootview.RootGraph;
import com.sphere.core.commands.components.rootview.RootGraph2D;
import com.sphere.core.commands.components.rootview.RootHistogram;
import com.sphere.core.commands.components.rootview.RootScene;
import com.sphere.core.commands.components.rootview.RootScene.Graph;
import com.sphere.core.commands.components.rootview.RootScene.Graph2D;
import com.sphere.core.commands.components.rootview.RootScene.Hist;
import com.sphere.core.commands.components.rootview.RootScene.Item;
import com.sphere.core.commands.components.rootview.RootScene.Pad;

/**
 * Scenes made here rather than read: an object of a .root file read without
 * ROOT, a result of the analysis, two pads one above the other.
 */
final class Scenes {

    private Scenes() {
    }

    /** One object alone on a canvas, as TBrowser draws what is double-clicked. */
    static RootScene single(Item item, String title) {
        final RootScene s = new RootScene();
        s.name = item.name;
        s.title = title == null ? item.title : title;
        s.width = 800;
        s.height = 560;
        s.pad = new Pad();
        s.pad.name = item.name;
        s.pad.title = s.title;
        s.pad.lm = 0.12;
        s.pad.rm = item instanceof Hist h && h.dim == 2 ? 0.14 : 0.05;
        s.pad.items.add(item);
        return s;
    }

    /** Two pads: the data with its fit above, a smaller panel below (pulls, a ratio). */
    static RootScene stacked(Item top, Item bottom, String title) {
        final RootScene s = new RootScene();
        s.name = title;
        s.title = title;
        s.width = 800;
        s.height = 720;
        final Pad canvas = new Pad();
        canvas.name = "canvas";
        final Pad upper = new Pad();
        upper.name = "upper";
        upper.px = 0;
        upper.py = 0.3;
        upper.pw = 1;
        upper.ph = 0.7;
        upper.lm = 0.12;
        upper.rm = 0.05;
        upper.bm = 0.02;
        upper.items.add(top);
        final Pad lower = new Pad();
        lower.name = "lower";
        lower.px = 0;
        lower.py = 0;
        lower.pw = 1;
        lower.ph = 0.3;
        lower.lm = 0.12;
        lower.rm = 0.05;
        lower.tm = 0.04;
        lower.bm = 0.3;
        lower.gridy = true;
        lower.items.add(bottom);
        canvas.pads.add(upper);
        canvas.pads.add(lower);
        s.pad = canvas;
        return s;
    }

    /* ------------------------------------------------------------------ */
    /* Objects of a .root file, read by Sphere's own reader                */
    /* ------------------------------------------------------------------ */

    static Hist hist(RootHistogram r) {
        return com.sphere.core.commands.components.rootview.RootCanvasScene.hist(r);
    }

    static Graph graph(RootGraph r) {
        return com.sphere.core.commands.components.rootview.RootCanvasScene.graph(r);
    }

    static Graph2D graph2d(RootGraph2D r) {
        return com.sphere.core.commands.components.rootview.RootCanvasScene.graph2d(r);
    }

    /** The first histogram of a pad, or of the canvas's pads, for the analysis. */
    static Hist firstHist(Pad pad) {
        if (pad == null) return null;
        for (Item i : pad.items) if (i instanceof Hist h && !h.isFunction()) return h;
        for (Item i : pad.items) {
            if (i instanceof RootScene.Group g) {
                for (Item m : g.items) if (m instanceof Hist h && !h.isFunction()) return h;
            }
        }
        for (Pad p : pad.pads) {
            final Hist h = firstHist(p);
            if (h != null) return h;
        }
        return null;
    }

    /** The pad holding an item, searching the pads below. */
    static Pad padOf(Pad pad, Item item) {
        if (pad.items.contains(item)) return pad;
        for (RootScene.Item i : pad.items) {
            if (i instanceof RootScene.Group g && g.items.contains(item)) return pad;
        }
        for (Pad p : pad.pads) {
            final Pad found = padOf(p, item);
            if (found != null) return found;
        }
        return null;
    }
}
