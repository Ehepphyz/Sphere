package com.sphere.core.commands.components.rootview;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.function.ToDoubleFunction;
import java.util.stream.IntStream;

/**
 * The ticks and the numbers of a logarithmic axis, as TGaxis paints them: 1, 10 and else powers of ten, or numbers in full when
 * the axis has no exponents. With many more decades than the divisions asked for, only one in every few is written.
 */
final class RootLogAxis {

    private RootLogAxis() {
    }

    /** The powers of ten of a range. */
    static double[] decades(double lo, double hi) {
        return powers(lo, hi).mapToDouble(p -> Math.pow(10, p)).filter(v -> v >= lo * 0.999 && v <= hi * 1.001).toArray();
    }

    /** Whether ticks are decades: an axis with less than two of them has round numbers instead, as one that is not logarithmic. */
    static boolean areDecades(double[] ticks) {
        return ticks.length < 2 || ticks[1] > 9 * ticks[0];
    }

    /** The ticks between the decades, at 2 to 9 times each, or only at 5 times when the decades are too many. */
    static double[] between(double lo, double hi, int divisions) {
        final boolean many = slots(lo, hi) > 2 * divisions;
        return powers(lo, hi).boxed()
            .flatMapToDouble(p -> IntStream.rangeClosed(2, 9).filter(k -> !many || k == 5).mapToDouble(k -> k * Math.pow(10, p)))
            .filter(v -> v >= lo * (1 - 1e-9) && v <= hi * (1 + 1e-9)).toArray();
    }

    /** The numbers of decades, "" for those left out. */
    static String[] numbers(double[] decades, double lo, double hi, int divisions, boolean full) {
        final int slots = slots(lo, hi);
        final int every = Math.max(1, slots / Math.max(1, divisions));
        final String[] out = new String[decades.length];
        for (int i = 0; i < out.length; i++) {
            final int p = (int) Math.round(Math.log10(decades[i]));
            final int slot = p - power(lo) + 2;
            out[i] = slot % every == 0 || slot == slots ? number(1, p, full) : "";
        }
        return out;
    }

    /**
     * The numbers of an axis without those that would touch the one before: round numbers come closer and closer.
     *
     * @param length how long a decade is on the screen
     * @param size how much of the axis a number takes
     */
    static String[] apart(double[] ticks, String[] numbers, double length, ToDoubleFunction<String> size) {
        final String[] out = numbers.clone();
        int before = -1;
        for (int i = 0; i < out.length; i++) {
            if (out[i].isEmpty()) continue;
            if (before >= 0 && length * Math.log10(ticks[i] / ticks[before])
                < 0.5 * (size.applyAsDouble(out[i]) + size.applyAsDouble(out[before])) + 4) out[i] = "";
            else before = i;
        }
        return out;
    }

    /**
     * The numbers of the ticks between the decades, "" for those left out: in each decade from the first on, until one would touch
     * the one before or the number of a decade.
     *
     * @param written the numbers of the decades
     * @param length how long a decade is on the screen
     * @param size how much of the axis a number takes
     */
    static String[] between(double[] ticks, double[] decades, String[] written, boolean full, double length,
                            ToDoubleFunction<String> size) {
        final String[] out = new String[ticks.length];
        Arrays.fill(out, "");
        int power = Integer.MIN_VALUE;
        double before = 0;
        double room = 0;
        for (int i = 0; i < out.length; i++) {
            final int p = (int) Math.floor(Math.log10(ticks[i]) + 1e-9);
            if (p != power) room = 0;
            power = p;
            final double here = length * Math.log10(ticks[i]);
            final String number = number(Math.round(ticks[i] / Math.pow(10, p)), p, full);
            final double half = 0.5 * size.applyAsDouble(number) + 4;
            if (room > 0 && here - before <= room || IntStream.range(0, decades.length).anyMatch(k -> !written[k].isEmpty()
                && Math.abs(here - length * Math.log10(decades[k])) < half + 0.5 * size.applyAsDouble(written[k]))) {
                room = Double.POSITIVE_INFINITY;
                continue;
            }
            out[i] = number;
            before = here;
            room = 1.3 * size.applyAsDouble(number);
        }
        return out;
    }

    /** k times a power of ten: in full up to 90, or as long as it fits by an axis without exponents. */
    private static String number(long k, int p, boolean full) {
        if (p == 0 || p == 1 || full && p >= -6 && p <= 8) return BigDecimal.valueOf(k).scaleByPowerOfTen(p).toPlainString();
        return (k == 1 ? "10" : k + "×10") + RootLatex.superscript(Integer.toString(p));
    }

    /** The powers from below a range to above it, 308 being the last one of a number, for a range without end. */
    private static IntStream powers(double lo, double hi) {
        return IntStream.rangeClosed((int) Math.floor(Math.log10(lo)), Math.min(308, (int) Math.ceil(Math.log10(hi))));
    }

    /** How many decades TGaxis counts in a range, with one at each end that is out of it. */
    private static int slots(double lo, double hi) {
        return 2 + power(hi) - power(lo);
    }

    /** The power of ten of a value, its decimals cut. */
    private static int power(double v) {
        final double p = Math.log10(v);
        return (int) (p > 0 ? p + 1e-6 : p - 1e-6);
    }
}
