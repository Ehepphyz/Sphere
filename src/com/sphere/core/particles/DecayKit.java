package com.sphere.core.particles;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.DoubleSupplier;

/**
 * One decay at a time, for a code that carries each daughter itself: through matter a daughter may stop or interact
 * before it decays, so a decay is not unfolded down its tree at once. A mode is drawn by its measured fraction among the
 * exclusive ones, the daughters' masses from their line shapes, their momenta from phase space, boosted to the
 * laboratory. A K⁰ or K̄⁰ turns into a K⁰S or a K⁰L, half the time each, with its momentum.
 *
 * <p>Not shared between threads: each one gets its own, with its own seed.
 */
public final class DecayKit {

    /** A particle a decay made: px, py, pz, E in MeV in the laboratory. */
    public record Product(Particle particle, double[] p4) {
    }

    /** A particle's exclusive decays one level deep, their running shares, and how much of its width they cover. */
    private record Ways(List<DecayGenerator.Node> nodes, double[] cumulative, double coverage) {
    }

    private final DecayGenerator gen;
    private final DecayGenerator.Expander one = new DecayGenerator.Expander(p -> true);
    private final Map<Particle, Ways> ways = new HashMap<>();
    /**
     * GENBOD's bound on the weight per mass and daughters' masses, learned once for all kits: the largest weight of
     * 20000 draws of its own, with a 30 % margin. Two million draws met none above it, for two to eight pions.
     */
    private static final Map<String, Double> LEARNED = new ConcurrentHashMap<>();
    /** This kit's bounds: the learned ones, raised if ever a weight of its own passes them. */
    private final Map<String, double[]> peaks = new HashMap<>();

    public DecayKit(long seed) {
        gen = new DecayGenerator(seed);
    }

    public double uniform() {
        return gen.uniform();
    }

    public double gauss() {
        return gen.gauss();
    }

    /** The mean proper decay length cτ in mm: infinite for a stable particle, 0 for a K⁰ (a K⁰S or a K⁰L at once). */
    public static double cTau(Particle p) {
        return DecayGenerator.flavorKaon(p) ? 0 : ChainGenerator.cTau(p);
    }

    /** A K⁰ or K̄⁰: seen as a K⁰S or a K⁰L. */
    public static boolean flavorKaon(Particle p) {
        return DecayGenerator.flavorKaon(p);
    }

    /** Whether the catalog knows an exclusive way it decays. */
    public boolean decays(Particle p) {
        return !ways(p).nodes().isEmpty();
    }

    /** The share of its decays its exclusive modes cover, 1 when they cover them all. */
    public double coverage(Particle p) {
        return Math.min(1, ways(p).coverage());
    }

    /**
     * The products of one decay of a particle of this mass and four-momentum (MeV, laboratory); empty when the catalog
     * knows no exclusive mode for it.
     */
    public List<Product> decay(Particle p, double mass, double[] p4) {
        final Ways w = ways(p);
        if (w.nodes().isEmpty()) {
            return List.of();
        }
        final double u = gen.uniform();
        int i = 0;
        while (i < w.cumulative().length - 1 && u > w.cumulative()[i]) {
            i++;
        }
        final DecayGenerator.Node n = w.nodes().get(i);
        if (n.mode == DecayGenerator.FLAVOR) {
            return List.of(new Product(n.kids[0].particle, p4.clone()));
        }
        final double[] masses = gen.kidMasses(mass, n.kids);
        final List<Particle> kids = new ArrayList<>(n.kids.length);
        for (DecayGenerator.Node k : n.kids) {
            kids.add(k.particle);
        }
        return spread(kids, masses, mass, p4);
    }

    /**
     * Particles made together in phase space from a system of this mass and four-momentum: an annihilation, a capture.
     * Each at its catalog mass.
     */
    public List<Product> phaseSpace(List<Particle> products, double mass, double[] p4) {
        final double[] masses = new double[products.size()];
        for (int k = 0; k < masses.length; k++) {
            masses[k] = products.get(k).mass;
        }
        return spread(products, masses, mass, p4);
    }

    private List<Product> spread(List<Particle> kids, double[] masses, double mass, double[] p4) {
        final double[][] rest = masses.length <= 4 ? gen.phaseSpace(mass, masses) : genbod(mass, masses);
        final List<Product> out = new ArrayList<>(kids.size());
        for (int k = 0; k < kids.size(); k++) {
            DecayGenerator.boost(rest[k], p4, mass);
            out.add(new Product(kids.get(k), rest[k]));
        }
        return out;
    }

    /**
     * GENBOD for five bodies and more. Its usual bound on the weight, the product of the largest momenta each stage could
     * reach, grows far above the weights met as the bodies multiply: eight pions take thousands of draws per event. The
     * bound here is learned (see LEARNED), which keeps one draw in five or more.
     */
    private double[][] genbod(double big, double[] m) {
        final int n = m.length;
        final double[][] out = new double[n][4];
        double sum = 0;
        final StringBuilder key = new StringBuilder(Long.toString(Math.round(big * 1000)));
        for (double x : m) {
            sum += x;
            key.append(':').append(Math.round(x * 1000));
        }
        final double te = big - sum;
        if (!(te > 0)) {
            for (int i = 0; i < n; i++) {
                out[i][3] = m[i];
            }
            return out;
        }
        final double[] rno = new double[n];
        final double[] inv = new double[n];
        final double[] pd = new double[n];
        final double[] peak = peaks.computeIfAbsent(key.toString(), k -> new double[] {LEARNED.computeIfAbsent(k, x -> {
            // its own generator, seeded by the key, so that the bound is the same whichever kit asks first
            final SplittableRandom own = new SplittableRandom(x.hashCode());
            final double[] r = new double[n];
            final double[] v = new double[n];
            final double[] q = new double[n];
            double most = 0;
            for (int i = 0; i < 20000; i++) {
                most = Math.max(most, weight(te, m, r, v, q, own::nextDouble));
            }
            return 1.3 * most;
        })});
        while (true) {
            final double wt = weight(te, m, rno, inv, pd, gen::uniform);
            if (wt > peak[0]) {
                peak[0] = 1.1 * wt;
            }
            if (gen.uniform() * peak[0] > wt) {
                continue;
            }
            set(out[0], pd[0], m[0]);
            set(out[1], -pd[0], m[1]);
            int i = 1;
            while (true) {
                final double cz = 2 * gen.uniform() - 1;
                final double sz = Math.sqrt(Math.max(0, 1 - cz * cz));
                final double ang = 2 * Math.PI * gen.uniform();
                final double cy = Math.cos(ang);
                final double sy = Math.sin(ang);
                for (int j = 0; j <= i; j++) {
                    final double[] v = out[j];
                    double x = v[0];
                    final double y = v[1];
                    v[0] = cz * x - sz * y;
                    v[1] = sz * x + cz * y;
                    x = v[0];
                    final double z = v[2];
                    v[0] = cy * x - sy * z;
                    v[2] = sy * x + cy * z;
                }
                if (i == n - 1) {
                    break;
                }
                final double beta = pd[i] / Math.sqrt(pd[i] * pd[i] + inv[i] * inv[i]);
                final double g = 1 / Math.sqrt(1 - beta * beta);
                for (int j = 0; j <= i; j++) {
                    final double y = out[j][1];
                    final double e = out[j][3];
                    out[j][1] = g * (y + beta * e);
                    out[j][3] = g * (e + beta * y);
                }
                i++;
                set(out[i], -pd[i - 1], m[i]);
            }
            return out;
        }
    }

    /** One draw of GENBOD's intermediate masses, and its weight: the product of the momenta at each stage. */
    private static double weight(double te, double[] m, double[] rno, double[] inv, double[] pd, DoubleSupplier u) {
        final int n = m.length;
        rno[0] = 0;
        for (int i = 1; i < n - 1; i++) {
            rno[i] = u.getAsDouble();
        }
        Arrays.sort(rno, 1, n - 1);
        rno[n - 1] = 1;
        double s = 0;
        for (int i = 0; i < n; i++) {
            s += m[i];
            inv[i] = rno[i] * te + s;
        }
        double wt = 1;
        for (int i = 0; i < n - 1; i++) {
            pd[i] = DecayGenerator.pdk(inv[i + 1], inv[i], m[i + 1]);
            wt *= pd[i];
        }
        return wt;
    }

    /** A four-vector along y with this momentum and mass. */
    private static void set(double[] v, double py, double mass) {
        v[0] = 0;
        v[1] = py;
        v[2] = 0;
        v[3] = Math.sqrt(py * py + mass * mass);
    }

    private Ways ways(Particle p) {
        final Ways known = ways.get(p);
        if (known != null) {
            return known;
        }
        final List<DecayGenerator.Node> kept = new ArrayList<>();
        double sum = 0;
        for (DecayGenerator.Node n : one.decays(p)) {
            if (n.probability > 0 && Double.isFinite(n.probability)) {
                kept.add(n);
                sum += n.probability;
            }
        }
        final double[] c = new double[kept.size()];
        double run = 0;
        for (int i = 0; i < c.length; i++) {
            run += kept.get(i).probability;
            c[i] = run / sum;
        }
        final Ways w = new Ways(kept, c, sum);
        ways.put(p, w);
        return w;
    }
}
