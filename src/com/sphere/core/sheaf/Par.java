package com.sphere.core.sheaf;

import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.RecursiveAction;

/**
 * Loops cut over the processors when they are long enough to be worth it. Every loop written with it gives the same bits
 * whatever the number of processors: a piece writes only its own places, and what is added up is added up exactly
 * ({@link Exact}).
 */
final class Par {

    /** What one piece of a loop does, from a place to another. */
    interface Piece {
        void run(int from, int to);
    }

    /** A piece is never shorter: starting one costs about as much as this many simple steps. */
    static final int GRAIN = 1 << 14;
    private static volatile int threads = Math.max(1, Runtime.getRuntime().availableProcessors());

    private Par() {
    }

    static int threads() {
        return threads;
    }

    static void threads(int n) {
        threads = Math.max(1, n);
    }

    static void loop(int n, Piece body) {
        loop(n, GRAIN, body);
    }

    static void loop(int n, int grain, Piece body) {
        final int pieces = Math.min(threads * 4, n / Math.max(1, grain));
        if (threads < 2 || pieces < 2) {
            if (n > 0) {
                body.run(0, n);
            }
            return;
        }
        // the other threads keep to the rules of the program that asks
        final Piece same = !Broadcast.FIRST.isBound() ? body
            : (from, to) -> ScopedValue.where(Broadcast.FIRST, true).run(() -> body.run(from, to));
        ForkJoinPool.commonPool().invoke(new Cut(same, 0, n, Math.ceilDiv(n, pieces)));
    }

    private static final class Cut extends RecursiveAction {
        private static final long serialVersionUID = 1L;
        private final transient Piece body;
        private final int from;
        private final int to;
        private final int most;

        Cut(Piece body, int from, int to, int most) {
            this.body = body;
            this.from = from;
            this.to = to;
            this.most = most;
        }

        @Override
        protected void compute() {
            if (to - from <= most) {
                body.run(from, to);
                return;
            }
            final int mid = from + Math.max(1, (to - from) / 2);
            invokeAll(new Cut(body, from, mid, most), new Cut(body, mid, to, most));
        }
    }
}
