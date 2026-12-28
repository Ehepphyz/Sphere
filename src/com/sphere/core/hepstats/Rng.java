package com.sphere.core.hepstats;

/**
 * Hepstats' random numbers: xoshiro256** seeded by splitmix64. The integers are the same in Java, C++, Python and
 * Julia for the same seed, so that toys, bootstraps and Monte Carlo propagations draw the same samples everywhere.
 * Normal numbers come from the polar method, Poisson numbers from inversion below a mean of 10 and from the
 * transformed rejection method with squeeze above.
 */
public final class Rng {

    private long s0;
    private long s1;
    private long s2;
    private long s3;
    private double spare = Double.NaN;

    public Rng(long seed) {
        long x = seed;
        x += 0x9E3779B97F4A7C15L;
        s0 = mix(x);
        x += 0x9E3779B97F4A7C15L;
        s1 = mix(x);
        x += 0x9E3779B97F4A7C15L;
        s2 = mix(x);
        x += 0x9E3779B97F4A7C15L;
        s3 = mix(x);
    }

    private static long mix(long z) {
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        return z ^ (z >>> 31);
    }

    /** The next 64 random bits. */
    public long next() {
        final long result = Long.rotateLeft(s1 * 5, 7) * 9;
        final long t = s1 << 17;
        s2 ^= s0;
        s3 ^= s1;
        s1 ^= s2;
        s0 ^= s3;
        s2 ^= t;
        s3 = Long.rotateLeft(s3, 45);
        return result;
    }

    /** A uniform number in [0, 1), 53 random bits. */
    public double uniform() {
        return (next() >>> 11) * 0x1.0p-53;
    }

    /** A standard normal number. */
    public double normal() {
        if (!Double.isNaN(spare)) {
            final double v = spare;
            spare = Double.NaN;
            return v;
        }
        double u;
        double v;
        double s;
        do {
            u = 2 * uniform() - 1;
            v = 2 * uniform() - 1;
            s = u * u + v * v;
        } while (s >= 1 || s == 0);
        final double f = Math.sqrt(-2 * Math.log(s) / s);
        spare = v * f;
        return u * f;
    }

    /** A Poisson number of mean mu. */
    public long poisson(double mu) {
        if (!(mu > 0)) return 0;
        if (mu < 10) {
            final double u = uniform();
            double p = Math.exp(-mu);
            double f = p;
            long k = 0;
            while (u > f && k < 1000) {
                k++;
                p *= mu / k;
                f += p;
            }
            return k;
        }
        final double slam = Math.sqrt(mu);
        final double loglam = Math.log(mu);
        final double b = 0.931 + 2.53 * slam;
        final double a = -0.059 + 0.02483 * b;
        final double invalpha = 1.1239 + 1.1328 / (b - 3.4);
        final double vr = 0.9277 - 3.6224 / (b - 2);
        while (true) {
            final double u = uniform() - 0.5;
            final double v = uniform();
            final double us = 0.5 - Math.abs(u);
            final long k = (long) Math.floor((2 * a / us + b) * u + mu + 0.43);
            if (us >= 0.07 && v <= vr) return k;
            if (k < 0 || (us < 0.013 && v > us)) continue;
            if (Math.log(v) + Math.log(invalpha) - Math.log(a / (us * us) + b) <= -mu + k * loglam - Special.lgamma(k + 1.0)) {
                return k;
            }
        }
    }

    /** A uniform integer in [0, n). */
    public int below(int n) {
        return (int) Math.floor(uniform() * n);
    }
}
