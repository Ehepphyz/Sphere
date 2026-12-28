package com.sphere.core.geant4;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.stream.IntStream;

/**
 * An electromagnetic shower followed particle by particle through a stack of slabs, the way Geant4 follows it with
 * its standard electromagnetic physics, but in a stack only: each slab a material and a thickness, all of one square
 * face. A photon converts, scatters or is absorbed; an electron or positron radiates, knocks out δ-rays, loses energy
 * continuously with Bohr's straggling and scatters by Highland's angle at every step; a positron at rest annihilates
 * into two photons. What leaves through the back, the sides and the front is counted, so that what is deposited and
 * what leaks add up to what came in.
 *
 * <p>The tables are {@link EmPhysics}'s; the step is limited by the next interaction, the slab's faces, a fifth of the
 * remaining range and a scattering angle of about a radian, as Geant4's step limits are.
 */
final class EmCascade {
    static final int GAMMA = 0, ELECTRON = 1, POSITRON = 2;
    private static final double ME = EmPhysics.ME;
    /** The scattering angle a step may reach, radian, and the share of the remaining range it may take. */
    private static final double MSC = 1, RANGE_STEP = 0.2;
    /** Below this kinetic energy an electron that cannot leave its slab ends there at once (EGS's range rejection). */
    private static final double REJECT = 3;

    /**
     * A slab of the stack: its material, its thickness in mm, whether it is read out, and the weight its signal gets in
     * the sum (a section sampled more coarsely is calibrated up by the ratio of the sampling fractions).
     */
    record Slab(Material material, double thickness, boolean active, double weight) {
        Slab(Material material, double thickness, boolean active) {
            this(material, thickness, active, 1);
        }
    }

    /** What a set of showers left. */
    static final class Run {
        /** Per shower: the energy in the active slabs, in all slabs, and what left by the back, the sides, the front. */
        final double[] visible, deposited, back, side, front;
        /** Mean energy left in each slab, MeV. */
        final double[] profile;
        final double energy;
        long nanos;

        Run(int events, int slabs, double energy) {
            visible = new double[events];
            deposited = new double[events];
            back = new double[events];
            side = new double[events];
            front = new double[events];
            profile = new double[slabs];
            this.energy = energy;
        }

        /** Mean and standard deviation of an array. */
        static double[] stats(double[] x) {
            double s = 0, s2 = 0;
            for (double v : x) {
                s += v;
            }
            final double m = s / x.length;
            for (double v : x) {
                s2 += (v - m) * (v - m);
            }
            return new double[] {m, Math.sqrt(s2 / Math.max(1, x.length - 1))};
        }

        /**
         * The sampling fluctuation alone: the spread of the visible share of what each shower deposited, as a
         * stochastic term (σ/E at 1 GeV deposited), and its statistical error. What leaks, and how much it
         * fluctuates, drops out.
         */
        double[] sampling() {
            final double[] share = new double[visible.length];
            for (int i = 0; i < share.length; i++) {
                share[i] = deposited[i] > 0 ? visible[i] / deposited[i] : 0;
            }
            final double[] st = stats(share);
            final double a = st[0] > 0 ? st[1] / st[0] * Math.sqrt(stats(deposited)[0] / 1000) : Double.NaN;
            return new double[] {a, a / Math.sqrt(2.0 * share.length)};
        }

        /** σ / mean of the visible energy, and its statistical error. */
        double[] resolution() {
            final double[] st = stats(visible);
            final double r = st[0] > 0 ? st[1] / st[0] : 0;
            return new double[] {r, r / Math.sqrt(2.0 * visible.length)};
        }

        /** The mean share of the energy deposited anywhere in the stack, and its error. */
        double[] containment() {
            final double[] st = stats(deposited);
            return new double[] {st[0] / energy, st[1] / energy / Math.sqrt(deposited.length)};
        }
    }

    final Slab[] slabs;
    final EmPhysics[] physics;
    final double[] edge;
    final double half;
    final int n;
    private final ThreadLocal<Tracker> trackers = ThreadLocal.withInitial(Tracker::new);

    /**
     * The stack, its front face at z = 0; halfWidth is half the side of its square face, mm (0 or less: no sides).
     * One set of tables per material, its cuts set by its thinnest slab.
     */
    EmCascade(List<Slab> list, double halfWidth) {
        n = list.size();
        slabs = list.toArray(new Slab[0]);
        physics = new EmPhysics[n];
        edge = new double[n + 1];
        half = halfWidth > 0 ? halfWidth : Double.POSITIVE_INFINITY;
        final Map<String, Double> thinnest = new HashMap<>();
        for (Slab s : slabs) {
            thinnest.merge(s.material().name(), s.thickness(), Math::min);
        }
        final Map<String, EmPhysics> made = new HashMap<>();
        for (int i = 0; i < n; i++) {
            final Material m = slabs[i].material();
            physics[i] = made.computeIfAbsent(m.name(), k -> new EmPhysics(m, thinnest.get(k)));
            edge[i + 1] = edge[i] + slabs[i].thickness();
        }
    }

    double depth() {
        return edge[n];
    }

    /** Showers of one kind and energy (MeV) entering the middle of the front face along the axis, in parallel. */
    Run run(int kind, double energy, int events, long seed) {
        final long t0 = System.nanoTime();
        final Run out = new Run(events, n, energy);
        final double[][] perEvent = new double[events][];
        IntStream.range(0, events).parallel().forEach(i -> {
            final Tracker t = trackers.get();
            final SplittableRandom r = new SplittableRandom(seed * 0x9E3779B97F4A7C15L + i * 0xBF58476D1CE4E5B9L + 7);
            final double[] dep = new double[n];
            final double[] leak = new double[3];
            t.shower(kind, energy, 0, 0, 0, 0, 1, r, dep, leak);
            double vis = 0, all = 0;
            for (int k = 0; k < n; k++) {
                all += dep[k];
                if (slabs[k].active()) {
                    vis += dep[k] * slabs[k].weight();
                }
            }
            out.visible[i] = vis;
            out.deposited[i] = all;
            out.back[i] = leak[0];
            out.side[i] = leak[1];
            out.front[i] = leak[2];
            perEvent[i] = dep;
        });
        for (double[] dep : perEvent) {
            for (int k = 0; k < n; k++) {
                out.profile[k] += dep[k] / events;
            }
        }
        out.nanos = System.nanoTime() - t0;
        return out;
    }

    /** The follower of one shower: its particles waiting on a stack of plain arrays. */
    private final class Tracker {
        private int top;
        private int[] kind = new int[256], slab = new int[256];
        private double[] en = new double[256], px = new double[256], py = new double[256], pz = new double[256];
        private double[] du = new double[256], dv = new double[256], dw = new double[256];

        // the particle being followed
        private double e, x, y, z, u, v, w;
        private int at;
        private double[] dep, leak;
        private SplittableRandom r;
        private boolean side;

        void shower(int k, double energy, double x0, double y0, double u0, double v0, double w0, SplittableRandom rng,
                    double[] deposit, double[] leakage) {
            r = rng;
            dep = deposit;
            leak = leakage;
            top = 0;
            push(k, energy, x0, y0, edge[0], u0, v0, w0, 0);
            while (top > 0) {
                top--;
                final int kk = kind[top];
                e = en[top];
                x = px[top];
                y = py[top];
                z = pz[top];
                u = du[top];
                v = dv[top];
                w = dw[top];
                at = slab[top];
                if (kk == GAMMA) {
                    photon();
                } else {
                    electron(kk == POSITRON);
                }
            }
        }

        private void push(int k, double energy, double x0, double y0, double z0, double u0, double v0, double w0, int s) {
            if (top == kind.length) {
                final int m = top * 2;
                kind = java.util.Arrays.copyOf(kind, m);
                slab = java.util.Arrays.copyOf(slab, m);
                en = java.util.Arrays.copyOf(en, m);
                px = java.util.Arrays.copyOf(px, m);
                py = java.util.Arrays.copyOf(py, m);
                pz = java.util.Arrays.copyOf(pz, m);
                du = java.util.Arrays.copyOf(du, m);
                dv = java.util.Arrays.copyOf(dv, m);
                dw = java.util.Arrays.copyOf(dw, m);
            }
            kind[top] = k;
            en[top] = energy;
            px[top] = x0;
            py[top] = y0;
            pz[top] = z0;
            du[top] = u0;
            dv[top] = v0;
            dw[top] = w0;
            slab[top] = s;
            top++;
        }

        /** The distance to the slab's faces along the direction; side tells whether a side face is the nearest. */
        private double toFace() {
            double d = w > 0 ? (edge[at + 1] - z) / w : w < 0 ? (edge[at] - z) / w : Double.POSITIVE_INFINITY;
            side = false;
            if (half < Double.POSITIVE_INFINITY) {
                final double dx = u > 0 ? (half - x) / u : u < 0 ? (-half - x) / u : Double.POSITIVE_INFINITY;
                final double dy = v > 0 ? (half - y) / v : v < 0 ? (-half - y) / v : Double.POSITIVE_INFINITY;
                if (dx < d || dy < d) {
                    d = Math.min(dx, dy);
                    side = true;
                }
            }
            return Math.max(d, 0);
        }

        private void move(double s) {
            x += s * u;
            y += s * v;
            z += s * w;
        }

        /** Through the face just reached: into the next slab, or out of the stack (false), what it carries counted. */
        private boolean cross(double carried) {
            if (side) {
                leak[1] += carried;
                return false;
            }
            if (w > 0) {
                if (at == n - 1) {
                    leak[0] += carried;
                    return false;
                }
                at++;
                z = edge[at];
            } else {
                if (at == 0) {
                    leak[2] += carried;
                    return false;
                }
                at--;
                z = edge[at + 1];
            }
            return true;
        }

        private double flat() {
            return 1 - r.nextDouble();
        }

        // ------------------------------------------------------------------
        // Photons
        // ------------------------------------------------------------------

        private void photon() {
            while (true) {
                if (e < physics[at].gCut) {
                    dep[at] += e;
                    return;
                }
                // the mean free paths to the next interaction, spent slab by slab at each slab's attenuation
                final double q = EmPhysics.at(e);
                double paths = -Math.log(flat());
                double mPe, mC, mP, mu;
                while (true) {
                    final EmPhysics p = physics[at];
                    mPe = EmPhysics.read(p.muPe, q);
                    mC = EmPhysics.read(p.muCompton, q);
                    mP = e > 2 * ME ? EmPhysics.read(p.muPair, q) : 0;
                    mu = mPe + mC + mP;
                    final double s = paths / mu;
                    final double d = toFace();
                    if (s < d) {
                        move(s);
                        break;
                    }
                    move(d);
                    paths -= d * mu;
                    if (!cross(e)) {
                        return;
                    }
                }
                final double pick = r.nextDouble() * mu;
                if (pick < mPe) {
                    // the photoelectron takes the energy (the binding energy, a few tens of keV, stays nearby)
                    if (e > physics[at].tTrack) {
                        push(ELECTRON, e, x, y, z, u, v, w, at);
                    } else {
                        dep[at] += e;
                    }
                    return;
                }
                if (pick < mPe + mC) {
                    compton();
                    continue;
                }
                pair();
                return;
            }
        }

        /** Klein–Nishina, sampled as G4KleinNishinaCompton does; the photon goes on, the electron is stacked. */
        private void compton() {
            final double e0m = e / ME;
            final double eps0 = 1 / (1 + 2 * e0m), eps0sq = eps0 * eps0, alpha1 = -Math.log(eps0);
            final double alpha2 = alpha1 + 0.5 * (1 - eps0sq);
            double eps, epsq, onecost, sint2, greject;
            do {
                if (alpha1 > alpha2 * r.nextDouble()) {
                    eps = Math.exp(-alpha1 * r.nextDouble());
                    epsq = eps * eps;
                } else {
                    epsq = eps0sq + (1 - eps0sq) * r.nextDouble();
                    eps = Math.sqrt(epsq);
                }
                onecost = (1 - eps) / (eps * e0m);
                sint2 = onecost * (2 - onecost);
                greject = 1 - eps * sint2 / (1 + epsq);
            } while (greject < r.nextDouble());
            final double cost = 1 - onecost, sint = Math.sqrt(Math.max(0, sint2));
            final double phi = 2 * Math.PI * r.nextDouble();
            final double e1 = eps * e;
            final double u0 = u, v0 = v, w0 = w;
            rotate(cost, sint, phi);
            final double t = e - e1;
            // the electron takes the momentum the photon lost
            double ex = e * u0 - e1 * u, ey = e * v0 - e1 * v, ez = e * w0 - e1 * w;
            final double norm = Math.sqrt(ex * ex + ey * ey + ez * ez);
            if (t > physics[at].tTrack && norm > 0) {
                push(ELECTRON, t, x, y, z, ex / norm, ey / norm, ez / norm, at);
            } else {
                dep[at] += t;
            }
            e = e1;
        }

        /** Bethe–Heitler: ε by rejection under the material's bound, the electron and positron at Tsai's angles. */
        private void pair() {
            final EmPhysics p = physics[at];
            final double q = EmPhysics.at(e);
            final double bound = EmPhysics.read(p.pairTop, q) * 1.02;
            final double lo = ME / e;
            double eps;
            int guard = 0;
            while (true) {
                eps = lo + (0.5 - lo) * r.nextDouble();
                double f = 0;
                for (int k = 0; k < p.z.length; k++) {
                    f += p.atoms[k] * p.pairDensity(k, e, eps);
                }
                if (r.nextDouble() * bound <= f || ++guard > 1000) {
                    break;
                }
            }
            if (r.nextBoolean()) {
                eps = 1 - eps;
            }
            final double tMinus = Math.max(0, eps * e - ME), tPlus = Math.max(0, (1 - eps) * e - ME);
            final double phi = 2 * Math.PI * r.nextDouble();
            final double u0 = u, v0 = v, w0 = w;
            final double c1 = tsai(tMinus);
            rotate(c1, Math.sqrt(Math.max(0, 1 - c1 * c1)), phi);
            push(ELECTRON, tMinus, x, y, z, u, v, w, at);
            u = u0;
            v = v0;
            w = w0;
            final double c2 = tsai(tPlus);
            rotate(c2, Math.sqrt(Math.max(0, 1 - c2 * c2)), phi + Math.PI);
            push(POSITRON, tPlus, x, y, z, u, v, w, at);
        }

        /** The cosine of the angle of a lepton or photon of kinetic energy t: G4ModifiedTsai. */
        private double tsai(double t) {
            final double uMax = 2 * (1 + t / ME);
            double uu;
            int guard = 0;
            do {
                final double l = -Math.log(flat() * flat());
                uu = r.nextDouble() < 0.25 ? l * 1.6 : l * 1.6 / 3;
            } while (uu > uMax && ++guard < 100);
            return 1 - 2 * uu * uu / (uMax * uMax);
        }

        // ------------------------------------------------------------------
        // Electrons and positrons
        // ------------------------------------------------------------------

        private void electron(boolean positron) {
            while (true) {
                final EmPhysics p = physics[at];
                if (e <= p.tTrack) {
                    dep[at] += e;
                    if (positron) {
                        annihilate();
                    }
                    return;
                }
                final double q = EmPhysics.at(e);
                final double range = rangeAt(p, e, q, positron);
                // range rejection: an electron of a few MeV whose range is shorter than its distance to every face of
                // its slab leaves all its energy there, whatever path it takes (its radiation is negligible)
                if (e < REJECT && range < nearestFace()) {
                    dep[at] += e;
                    if (positron) {
                        annihilate();
                    }
                    return;
                }
                final double muB = EmPhysics.read(p.muBrem, q);
                final double muD = EmPhysics.read(positron ? p.muBhabha : p.muMoller, q);
                final double muX = muB + muD;
                final double sInt = muX > 0 ? -Math.log(flat()) / muX : Double.POSITIVE_INFINITY;
                final double pc = Math.sqrt(e * (e + 2 * ME)), beta = pc / (e + ME);
                final double sMsc = Math.max(MSC * MSC * p.x0 * (beta * pc / 13.6) * (beta * pc / 13.6), 1e-4);
                final double sRange = range > 0.05 ? Math.max(RANGE_STEP * range, 0.05) : range;
                double s = Math.min(sInt, Math.min(sMsc, sRange));
                final double d = toFace();
                final boolean geo = d <= s;
                if (geo) {
                    s = d;
                }
                if (s >= range) {
                    move(range);
                    dep[at] += e;
                    if (positron) {
                        annihilate();
                    }
                    return;
                }
                final double tEnd = p.energyAtRange(range - s, positron, (int) q);
                double lost = e - tEnd;
                final double sig2 = EmPhysics.read(p.bohr, q) * s;
                if (sig2 > 0) {
                    lost += Math.sqrt(sig2) * r.nextGaussian();
                    lost = Math.max(0, Math.min(lost, Math.min(e, 2 * (e - tEnd) + 1e-9)));
                }
                dep[at] += lost;
                e -= lost;
                move(s);
                if (geo) {
                    if (!cross(e + (positron ? 2 * ME : 0))) {
                        return;
                    }
                    scatter(s, p.x0, beta, pc);
                    continue;
                }
                if (s == sInt && e > p.tTrack) {
                    if (r.nextDouble() * muX < muB) {
                        radiate(p);
                    } else {
                        knock(p, positron);
                    }
                }
                scatter(s, p.x0, beta, pc);
            }
        }

        /** The distance to the nearest face of the slab, whatever the direction. */
        private double nearestFace() {
            double d = Math.min(z - edge[at], edge[at + 1] - z);
            if (half < Double.POSITIVE_INFINITY) {
                d = Math.min(d, Math.min(half - Math.abs(x), half - Math.abs(y)));
            }
            return d;
        }

        /** The range left, mm, read linearly in the energy between the table's points (as its inverse reads it). */
        private double rangeAt(EmPhysics p, double t, double q, boolean positron) {
            final double[] tab = positron ? p.rangeP : p.rangeE;
            final int i = (int) q;
            final double a = EmPhysics.GRID[i], b = EmPhysics.GRID[i + 1];
            final double f = Math.max(0, Math.min(1, (t - a) / (b - a)));
            return tab[i] + f * (tab[i + 1] - tab[i]);
        }

        /** A bremsstrahlung photon above the cut, from an element drawn by its share of the radiation. */
        private void radiate(EmPhysics p) {
            final int k = element(p);
            final double total = e + ME;
            final double cut = p.kCut;
            if (e <= cut) {
                return;
            }
            final double bound = p.bremShape(k, total, 1e-12) * 1.01;
            final double span = Math.log(e / cut);
            double kk;
            int guard = 0;
            do {
                kk = cut * Math.exp(span * r.nextDouble());
            } while (r.nextDouble() * bound > p.bremShape(k, total, kk / total) && ++guard < 1000);
            final double c = tsai(e);
            final double u0 = u, v0 = v, w0 = w;
            rotate(c, Math.sqrt(Math.max(0, 1 - c * c)), 2 * Math.PI * r.nextDouble());
            push(GAMMA, kk, x, y, z, u, v, w, at);
            u = u0;
            v = v0;
            w = w0;
            e -= kk;
        }

        private int element(EmPhysics p) {
            if (p.z.length == 1) {
                return 0;
            }
            double pick = r.nextDouble();
            for (int k = 0; k < p.z.length; k++) {
                pick -= p.weight[k];
                if (pick <= 0) {
                    return k;
                }
            }
            return p.z.length - 1;
        }

        /** A δ-ray above the cut: Møller for an electron, Bhabha for a positron, as G4MollerBhabhaModel samples them. */
        private void knock(EmPhysics p, boolean positron) {
            final double tau = e / ME, gam = tau + 1, gamma2 = gam * gam, beta2 = tau * (tau + 2) / gamma2;
            final double xmin = p.tCut / e, xmax = positron ? 1 : 0.5;
            if (xmin >= xmax) {
                return;
            }
            double xx;
            int guard = 0;
            if (!positron) {
                final double gg = (2.0 * gam - 1.0) / gamma2;
                double yy = 1.0 - xmax;
                final double grej = 1.0 - gg * xmax + xmax * xmax * (1.0 - gg + (1.0 - gg * yy) / (yy * yy));
                double zz;
                do {
                    final double r0 = r.nextDouble();
                    xx = xmin * xmax / (xmin * (1.0 - r0) + xmax * r0);
                    yy = 1.0 - xx;
                    zz = 1.0 - gg * xx + xx * xx * (1.0 - gg + (1.0 - gg * yy) / (yy * yy));
                } while (grej * r.nextDouble() > zz && ++guard < 1000);
            } else {
                final double yb = 1.0 / (1.0 + gam), y2 = yb * yb, y12 = 1.0 - 2.0 * yb, b1 = 2.0 - y2;
                final double b2 = y12 * (3.0 + y2), y122 = y12 * y12, b4 = y122 * y12, b3 = b4 + y122;
                double yy = xmax * xmax;
                final double grej = 1.0 + (yy * yy * b4 - xmin * xmin * xmin * b3 + yy * b2 - xmin * b1) * beta2;
                double zz;
                do {
                    final double r0 = r.nextDouble();
                    xx = xmin * xmax / (xmin * (1.0 - r0) + xmax * r0);
                    yy = xx * xx;
                    zz = 1.0 + (yy * yy * b4 - xx * yy * b3 + yy * b2 - xx * b1) * beta2;
                } while (grej * r.nextDouble() > zz && ++guard < 1000);
            }
            final double td = xx * e;
            final double pTot = Math.sqrt(e * (e + 2 * ME)), pD = Math.sqrt(td * (td + 2 * ME));
            final double cost = Math.min(1, td * (e + 2 * ME) / (pD * pTot));
            final double sint = Math.sqrt(Math.max(0, 1 - cost * cost));
            final double phi = 2 * Math.PI * r.nextDouble();
            final double u0 = u, v0 = v, w0 = w;
            rotate(cost, sint, phi);
            final double du0 = u, dv0 = v, dw0 = w;
            push(ELECTRON, td, x, y, z, du0, dv0, dw0, at);
            // the primary keeps the rest of the momentum
            double ex = pTot * u0 - pD * du0, ey = pTot * v0 - pD * dv0, ez = pTot * w0 - pD * dw0;
            final double norm = Math.sqrt(ex * ex + ey * ey + ez * ez);
            if (norm > 0) {
                u = ex / norm;
                v = ey / norm;
                w = ez / norm;
            } else {
                u = u0;
                v = v0;
                w = w0;
            }
            e -= td;
        }

        /** Highland's angle over the step; the polar angle drawn from exp(−(1 − cos θ) / θ0²), isotropic when large. */
        private void scatter(double s, double x0, double beta, double pc) {
            if (s <= 0 || e <= 0) {
                return;
            }
            final double t = s / x0;
            final double corr = Math.max(0.5, 1 + 0.038 * Math.log(t / (beta * beta)));
            final double th = 13.6 / (beta * pc) * Math.sqrt(t) * corr;
            final double th2 = th * th;
            final double one = th2 > 50 ? 2 * r.nextDouble()
                : -th2 * Math.log(1 - r.nextDouble() * (1 - Math.exp(-2 / th2)));
            final double cost = Math.max(-1, 1 - one);
            turn(cost, Math.sqrt(Math.max(0, 1 - cost * cost)));
        }

        private void annihilate() {
            final double cost = 2 * r.nextDouble() - 1, sint = Math.sqrt(1 - cost * cost);
            final double phi = 2 * Math.PI * r.nextDouble();
            final double a = sint * Math.cos(phi), b = sint * Math.sin(phi);
            push(GAMMA, ME, x, y, z, a, b, cost, at);
            push(GAMMA, ME, x, y, z, -a, -b, -cost, at);
        }

        /** Turns the direction by a polar angle and a random azimuth about itself. */
        private void turn(double cost, double sint) {
            double a, b, q;
            do {
                a = 2 * r.nextDouble() - 1;
                b = 2 * r.nextDouble() - 1;
                q = a * a + b * b;
            } while (q > 1 || q < 1e-12);
            turnBy(cost, sint, (a * a - b * b) / q, 2 * a * b / q);
        }

        /** Turns the direction by a polar angle and an azimuth about itself. */
        private void rotate(double cost, double sint, double phi) {
            turnBy(cost, sint, Math.cos(phi), Math.sin(phi));
        }

        private void turnBy(double cost, double sint, double cp, double sp) {
            if (Math.abs(w) > 0.99999) {
                u = sint * cp;
                v = sint * sp;
                w = cost * Math.signum(w);
            } else {
                final double tmp = Math.sqrt(1 - w * w);
                final double nu = u * cost + sint * (u * w * cp - v * sp) / tmp;
                final double nv = v * cost + sint * (v * w * cp + u * sp) / tmp;
                final double nw = w * cost - sint * cp * tmp;
                u = nu;
                v = nv;
                w = nw;
            }
            final double norm = Math.sqrt(u * u + v * v + w * w);
            u /= norm;
            v /= norm;
            w /= norm;
        }
    }
}
