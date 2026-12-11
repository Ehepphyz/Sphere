package com.sphere.core.snn.graph;

import com.sphere.core.snn.feynman.FeynCode;
import com.sphere.core.snn.feynman.FeynDiagram;
import com.sphere.core.snn.feynman.FeynGeometry;
import com.sphere.core.snn.feynman.FeynPainter;
import com.sphere.core.snn.graph.GraphModel.Cell;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.geom.Rectangle2D;
import java.awt.geom.RoundRectangle2D;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A cell of the ':snn' graph that draws Feynman diagrams at the end of a run, into the Plots tab (a PNG each, and one
 * PDF of them all). It keeps its diagrams as .feyn text among its parameters, so that the studio can open them again;
 * its code, in C++ (plain C++, or ROOT), Python and Julia, is made from them whenever they change.
 */
final class FeynCell {

    /** The parameter holding the diagrams, as .feyn text. */
    static final String DIAGRAMS = "feynman";
    /** The parameter saying the cell's C++ draws with ROOT. */
    static final String ROOT = "feynman_root";

    private FeynCell() {
    }

    static boolean is(Cell c) {
        return c != null && c.params.get(DIAGRAMS) instanceof String s && !s.isBlank();
    }

    static boolean root(Cell c) {
        final Object r = c.params.get(ROOT);
        return Boolean.TRUE.equals(r) || "true".equals(String.valueOf(r));
    }

    /** The cell's diagrams (none when its text cannot be read). */
    static List<FeynDiagram> diagrams(Cell c) {
        if (!is(c)) {
            return List.of();
        }
        try {
            return FeynDiagram.parse((String) c.params.get(DIAGRAMS));
        } catch (FeynDiagram.ParseException | RuntimeException e) {
            return List.of();
        }
    }

    /** The cell made into one drawing these diagrams: its title, role, code, libraries and parameters. */
    static void fill(Cell c, List<FeynDiagram> ds, boolean root) {
        final FeynCode.Cell fc = FeynCode.cell(ds, root);
        c.title = fc.title();
        c.role = "result";
        c.inputs.clear();
        c.outputs.clear();
        c.code.clear();
        for (Map.Entry<String, Map<String, String>> lang : fc.code().entrySet()) {
            c.code.put(lang.getKey(), new LinkedHashMap<>(lang.getValue()));
        }
        c.libraryMode = "mixed";
        c.libraryLines.clear();
        for (Map.Entry<String, List<String>> l : fc.libraries().entrySet()) {
            c.libraryLines.put(l.getKey(), new ArrayList<>(l.getValue()));
        }
        c.libraryNeurons.clear();
        c.libraryNeurons.addAll(fc.neurons());
        c.params.put(DIAGRAMS, FeynDiagram.toText(ds));
        c.params.put(ROOT, root);
        CACHE.remove(c.id);
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Its picture on the canvas
    // ------------------------------------------------------------------------------------------------------------------

    private record Drawn(String text, FeynGeometry geo, int count) {
    }

    /** The drawings of the cells, made again only when their diagrams change. */
    private static final Map<String, Drawn> CACHE = new LinkedHashMap<>(16, 0.75f, true) {
        private static final long serialVersionUID = 1L;

        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Drawn> eldest) {
            return size() > 64;
        }
    };

    private static Drawn drawn(Cell c) {
        final String text = (String) c.params.get(DIAGRAMS);
        final Drawn have = CACHE.get(c.id);
        if (have != null && have.text().equals(text)) {
            return have;
        }
        final List<FeynDiagram> ds = diagrams(c);
        final Drawn d = new Drawn(text, ds.isEmpty() ? null : FeynGeometry.of(ds.get(0)), ds.size());
        CACHE.put(c.id, d);
        return d;
    }

    /** How much taller and wider a cell of diagrams is drawn: room for its picture above its title. */
    static double height(double h) {
        return Math.max(h, 156);
    }

    static double width(double w) {
        return Math.max(w, 232);
    }

    /** The first diagram drawn small on its card, at the top of the cell (and how many more there are). */
    static void paint(Graphics2D g, Cell c, Rectangle2D b) {
        final Drawn d = drawn(c);
        final double x = b.getX() + 14;
        final double y = b.getY() + 10;
        final double w = b.getWidth() - 28;
        final double h = b.getHeight() - 62;
        if (w < 20 || h < 20) {
            return;
        }
        final RoundRectangle2D card = new RoundRectangle2D.Double(x, y, w, h, 8, 8);
        g.setColor(Color.WHITE);
        g.fill(card);
        g.setColor(CreoLook.line());
        g.setStroke(new BasicStroke(1f));
        g.draw(card);
        if (d.geo() != null) {
            final Graphics2D k = (Graphics2D) g.create();
            k.translate(x, y);
            k.clip(new Rectangle2D.Double(0, 0, w, h));
            FeynPainter.paint(k, d.geo(), FeynPainter.fit(d.geo().bounds(), w, h, 6, Color.BLACK, Color.WHITE));
            k.dispose();
        }
        if (d.count() > 1) {
            final String more = "+" + (d.count() - 1);
            g.setFont(CreoLook.ui(10f, true));
            final double tw = CreoLook.width(g, more) + 10;
            final RoundRectangle2D chip = new RoundRectangle2D.Double(x + w - tw - 4, y + 4, tw, 16, 8, 8);
            g.setColor(CreoLook.accent());
            g.fill(chip);
            g.setColor(Color.WHITE);
            CreoLook.drawString(g, more, (float) (x + w - tw + 1), (float) (y + 16));
        }
    }
}
