package com.sphere.core.sheaf;

/**
 * A column read by pieces small enough for the processor's cache: what consumes an expression (a sum, a maximum) reads it
 * this way as it is computed, and the whole of it never exists. A column that is an array already is read where it lies.
 */
final class Feed {

    static final int BLOCK = 1024;

    private final Column column;
    private final Plan plan;

    private Feed(Column column, Plan plan) {
        this.column = column;
        this.plan = plan;
    }

    /** Of real numbers as doubles, or of discrete ones as longs. */
    static Feed of(Column x) {
        final Column c = x.type.isDiscrete() ? x.type.bytes() == 8 ? x : x.cast(DType.INT64) : x.cast(DType.FLOAT64);
        if (c.node() instanceof Column.Node.Load) {
            c.force();
        }
        return new Feed(c, c.isReady() || c.length == 0 ? null : Plan.of(c));
    }

    Reader reader() {
        return new Reader();
    }

    /** One thread's hand on it: after {@link #load}, the numbers are at d (or l) from at on. */
    final class Reader {
        double[] d;
        long[] l;
        int at;
        private Plan.Runner runner;
        private int room;

        private Reader() {
            if (plan == null && column.length > 0) {
                final Object s = column.store();
                if (s instanceof double[] v) {
                    d = v;
                } else {
                    l = (long[]) s;
                }
            }
        }

        private int have;
        private int until;

        /**
         * Makes the numbers from one place on readable, n of them or as many as a block holds, {@code end} being where what
         * will be asked for ends; gives how many.
         */
        int seek(int from, int n, int end) {
            if (plan == null) {
                at = column.at() + from;
                return n;
            }
            if (from < have || from + Math.min(n, BLOCK) > until) {
                have = from;
                until = from + Math.min(BLOCK, end - from);
                load(from, until - from);
            }
            at = from - have;
            return Math.min(n, until - from);
        }

        void load(int from, int n) {
            if (plan == null) {
                at = column.at() + from;
                return;
            }
            if (n > room) {
                room = Math.max(n, Math.min(BLOCK, column.length));
                runner = plan.runner(room);
                if (column.type.isDiscrete()) {
                    l = new long[room];
                } else {
                    d = new double[room];
                }
            }
            at = 0;
            runner.run(l != null ? l : d, 0, from, from + n);
        }
    }
}
