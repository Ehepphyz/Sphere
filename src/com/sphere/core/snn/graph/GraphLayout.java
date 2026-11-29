package com.sphere.core.snn.graph;

import com.sphere.core.snn.graph.GraphModel.Cell;
import com.sphere.core.snn.graph.GraphModel.Wire;

import java.awt.geom.Point2D;
import java.awt.geom.Rectangle2D;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * Cells placed by their arrows, the way a reader follows them: in columns by how far each is from the sources (the
 * longest way to it), ordered in its column by where its neighbors are (a few sweeps of barycentres, which uncross
 * the arrows), then each set at the height of what feeds it, so that a chain reads as a straight line.
 */
final class GraphLayout {

    private GraphLayout() {
    }

    static final double LEFT = 40;
    static final double TOP = 40;
    static final double COLUMN_GAP = 90;
    static final double ROW_GAP = 34;

    static Map<Cell, Point2D> arrange(GraphModel g, Function<Cell, Rectangle2D> size) {
        final Map<String, Cell> byId = new LinkedHashMap<>();
        for (Cell c : g.cells) {
            byId.put(c.id, c);
        }
        final Map<String, Set<String>> succ = new HashMap<>();
        final Map<String, Set<String>> pred = new HashMap<>();
        for (String id : byId.keySet()) {
            succ.put(id, new LinkedHashSet<>());
            pred.put(id, new LinkedHashSet<>());
        }
        for (Wire w : g.wires) {
            final String a = w.fromCell();
            final String b = w.toCell();
            if (byId.containsKey(a) && byId.containsKey(b) && !a.equals(b)) {
                succ.get(a).add(b);
                pred.get(b).add(a);
            }
        }
        // columns: the longest way from a source (Kahn's order); what a cycle holds goes after the deepest
        final Map<String, Integer> layer = new HashMap<>();
        final Map<String, Integer> missing = new HashMap<>();
        final Deque<String> ready = new ArrayDeque<>();
        for (String id : byId.keySet()) {
            missing.put(id, pred.get(id).size());
            if (pred.get(id).isEmpty()) {
                ready.add(id);
                layer.put(id, 0);
            }
        }
        while (!ready.isEmpty()) {
            final String a = ready.poll();
            for (String b : succ.get(a)) {
                layer.merge(b, layer.get(a) + 1, Math::max);
                if (missing.merge(b, -1, Integer::sum) == 0) {
                    ready.add(b);
                }
            }
        }
        int deepest = 0;
        for (int l : layer.values()) {
            deepest = Math.max(deepest, l);
        }
        for (String id : byId.keySet()) {
            if (!layer.containsKey(id) || missing.get(id) > 0) {
                layer.put(id, deepest + 1);
            }
        }
        // a source that feeds only cells far to the right sits just before the first of them (a PDF set before its generator)
        for (String id : byId.keySet()) {
            if (pred.get(id).isEmpty() && !succ.get(id).isEmpty()) {
                int first = Integer.MAX_VALUE;
                for (String b : succ.get(id)) {
                    first = Math.min(first, layer.get(b));
                }
                layer.put(id, Math.max(0, first - 1));
            }
        }
        int columns = 0;
        for (int l : layer.values()) {
            columns = Math.max(columns, l + 1);
        }
        final List<List<String>> col = new ArrayList<>();
        for (int i = 0; i < columns; i++) {
            col.add(new ArrayList<>());
        }
        final List<String> ids = new ArrayList<>(byId.keySet());
        ids.sort(Comparator.comparingDouble((String id) -> byId.get(id).y).thenComparingDouble(id -> byId.get(id).x));
        for (String id : ids) {
            col.get(layer.get(id)).add(id);
        }
        // order in each column: barycentres of the neighbors, down then up, a few times
        final Map<String, Double> rank = new HashMap<>();
        final Runnable ranks = () -> {
            for (List<String> c : col) {
                for (int i = 0; i < c.size(); i++) {
                    rank.put(c.get(i), (double) i);
                }
            }
        };
        ranks.run();
        for (int sweep = 0; sweep < 6; sweep++) {
            final boolean down = sweep % 2 == 0;
            for (int k = 0; k < columns; k++) {
                final List<String> c = col.get(down ? k : columns - 1 - k);
                final Map<String, Double> bary = new HashMap<>();
                for (String id : c) {
                    final Set<String> near = down ? pred.get(id) : succ.get(id);
                    double sum = 0;
                    int n = 0;
                    for (String o : near) {
                        sum += rank.get(o);
                        n++;
                    }
                    bary.put(id, n == 0 ? rank.get(id) : sum / n);
                }
                c.sort(Comparator.comparingDouble(bary::get));
                for (int i = 0; i < c.size(); i++) {
                    rank.put(c.get(i), (double) i);
                }
            }
        }
        // x by column; y wanted at the height of what feeds it, then kept apart in its column's order
        final Map<Cell, Point2D> at = new LinkedHashMap<>();
        final Map<String, Double> center = new HashMap<>();
        double x = LEFT;
        for (List<String> c : col) {
            double width = 0;
            double y = TOP;
            final double[] want = new double[c.size()];
            final double[] h = new double[c.size()];
            for (int i = 0; i < c.size(); i++) {
                final Rectangle2D b = size.apply(byId.get(c.get(i)));
                width = Math.max(width, b.getWidth());
                h[i] = b.getHeight();
                double sum = 0;
                int n = 0;
                for (String o : pred.get(c.get(i))) {
                    if (center.containsKey(o)) {
                        sum += center.get(o);
                        n++;
                    }
                }
                want[i] = n == 0 ? y + h[i] / 2 : sum / n;
                y += h[i] + ROW_GAP;
            }
            final double[] top = settle(want, h);
            for (int i = 0; i < c.size(); i++) {
                final Cell cell = byId.get(c.get(i));
                at.put(cell, new Point2D.Double(Math.round(x / 10) * 10.0, Math.round(top[i] / 10) * 10.0));
                center.put(c.get(i), top[i] + h[i] / 2);
            }
            x += width + COLUMN_GAP;
        }
        return at;
    }

    /**
     * The tops of a column's cells, in their order and never closer than the gap, as near as can be (least squares) to
     * the centers they want: blocks of cells that would overlap are merged and set at their mean wish.
     */
    static double[] settle(double[] wantCentre, double[] h) {
        final int n = wantCentre.length;
        final double[] wish = new double[n];
        for (int i = 0; i < n; i++) {
            wish[i] = wantCentre[i] - h[i] / 2;
        }
        final List<int[]> blocks = new ArrayList<>();       // [first, last]
        final List<Double> tops = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            blocks.add(new int[]{i, i});
            tops.add(wish[i]);
            while (blocks.size() > 1) {
                final int[] prev = blocks.get(blocks.size() - 2);
                final double prevBottom = tops.get(tops.size() - 2) + span(h, prev[0], prev[1]);
                if (prevBottom + ROW_GAP <= tops.get(tops.size() - 1) + 1e-9) {
                    break;
                }
                final int[] cur = blocks.remove(blocks.size() - 1);
                tops.remove(tops.size() - 1);
                prev[1] = cur[1];
                double sum = 0;
                double offset = 0;
                for (int k = prev[0]; k <= prev[1]; k++) {
                    sum += wish[k] - offset;
                    offset += h[k] + ROW_GAP;
                }
                tops.set(tops.size() - 1, sum / (prev[1] - prev[0] + 1));
            }
        }
        final double[] top = new double[n];
        for (int b = 0; b < blocks.size(); b++) {
            double y = tops.get(b);
            for (int k = blocks.get(b)[0]; k <= blocks.get(b)[1]; k++) {
                top[k] = y;
                y += h[k] + ROW_GAP;
            }
        }
        final double shift = n == 0 ? 0 : Math.max(0, TOP - top[0]);
        for (int i = 0; i < n; i++) {
            top[i] += shift;
        }
        return top;
    }

    private static double span(double[] h, int first, int last) {
        double s = 0;
        for (int k = first; k <= last; k++) {
            s += h[k] + (k < last ? ROW_GAP : 0);
        }
        return s;
    }
}
