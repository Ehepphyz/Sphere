package com.sphere.core.commands;

import com.sphere.core.commands.components.rootview.RootPlotsPanel;
import com.sphere.core.commandrouterincludes.Tokenizer;
import com.sphere.core.fs.WorkingDirectory;
import com.sphere.core.particles.RooFitWriter;
import com.sphere.core.particles.SpectrumAtlas;
import com.sphere.core.particles.SpectrumChecks;
import com.sphere.core.particles.SpectrumFit;
import com.sphere.core.particles.SpectrumPictures;
import com.sphere.utils.AppLogger;

import java.awt.GraphicsEnvironment;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * :root atlas, the spectrum atlas of com.sphere.core.particles at the prompt: for a final state, every structure the
 * catalog's decays put in its invariant-mass spectrum (peaks, reflections of misidentified particles, satellites of
 * partly reconstructed decays), drawn in the Plots tab; with --fit, a histogram fitted with that model; with --roofit,
 * the model written as a RooFit macro. The work runs beside the window; its text goes to the console.
 */
public final class AtlasCommands {

    private static final String USAGE = "Usage: :root atlas \"K- pi+\" [--range lo hi [GeV]] [--bins n] [--dp %] "
        + "[--p GeV] [--misid %] [--doca mm] [--pmin GeV] [--nocc] [--fit file[.root:hist]] [--unit GeV|MeV] [--free] "
        + "[--toy n] [--roofit] [--seed n] [--stat x]";

    private AtlasCommands() {
    }

    public static void register() {
        CommandDefinitions.register(":root atlas", "Atlas of an invariant-mass spectrum: the peaks, reflections and "
            + "partly reconstructed decays the particle catalog puts in it, fitted to data and written for RooFit. "
            + USAGE, AtlasCommands::atlas);
        CommandDefinitions.register(":root atlas validate", "Check the spectrum atlas against kinematics worked out "
            + "by hand and its fit against toys. Usage: :root atlas validate", (in, c) -> {
                AppLogger.info("Checking the atlas: about half a minute.");
                background(() -> print(SpectrumChecks.run()));
            });
    }

    /** What the command was asked: the final state and its options. */
    private static final class Request {
        String state = "";
        final SpectrumAtlas.Options options = new SpectrumAtlas.Options();
        boolean range;
        String fit;
        String unit;
        boolean free;
        int toy;
        boolean roofit;
        boolean statistics;
    }

    private static void atlas(String input, CommandExecutionContext c) {
        final String args = Handlers.args(input, ":root atlas");
        if (args.isEmpty() || args.equalsIgnoreCase("help") || args.equals("?")) {
            help();
            return;
        }
        final Request r;
        try {
            r = parse(Tokenizer.DEFAULT.tokenize(args));
        } catch (IllegalArgumentException e) {
            AppLogger.error(e.getMessage());
            AppLogger.info(USAGE);
            return;
        }
        AppLogger.info("Building the atlas of " + r.state + (r.fit != null ? " and fitting " + r.fit : "")
            + ": a few seconds.");
        background(() -> run(r));
    }

    private static void help() {
        final List<String> out = new ArrayList<>();
        out.add(":root atlas predicts the invariant-mass spectrum of a final state from the particle catalog:");
        out.add("  each decaying particle that can end in it, through every chain the catalog knows, at the momenta");
        out.add("  and resolution given; what peaks, what a misidentified particle reflects elsewhere, what a missed");
        out.add("  particle leaves as a satellite below. One lane per particle in the Plots tab.");
        out.add("");
        out.add("  :root atlas \"K- pi+\"                       the atlas, its window chosen from the peaks");
        out.add("  :root atlas \"mu+ mu-\" --range 2.8 3.9 GeV  a window of your own");
        out.add("  :root atlas \"K- pi+\" --fit data.root:hmass  your histogram fitted with it (also .txt of masses or");
        out.add("                                            rows \"mass count\", or HepMC events combined)");
        out.add("  :root atlas \"K- pi+\" --range 1.7 2.05 GeV --toy 20000   a toy made and fitted back");
        out.add("  :root atlas \"K- pi+\" --roofit               the model as a RooFit macro in atlas/ of the working folder");
        out.add("  :root atlas validate                       checks against kinematics worked out by hand");
        out.add("");
        out.add("  --dp 0.5      δp/p of a track, percent          --p 20      mean momentum of the decaying particle, GeV/c");
        out.add("  --misid 3     K↔π misidentified, percent         --doca 0.5  pieces of a candidate this close, mm (0: any)");
        out.add("  --pmin 2      smallest track momentum, GeV/c     --nocc      without the charge conjugate");
        out.add("  --free        every structure its own yield      --unit GeV  the data's axis (else guessed from the peaks)");
        print(out);
    }

    /* ---- the request -------------------------------------------------------------------------------------------------- */

    static Request parse(List<String> words) {
        final Request r = new Request();
        final List<String> state = new ArrayList<>();
        int i = 0;
        while (i < words.size() && !words.get(i).startsWith("--")) {
            state.add(words.get(i++));
        }
        r.state = String.join(" ", state).trim();
        if (r.state.isEmpty()) {
            throw new IllegalArgumentException("Which final state? For instance :root atlas \"K- pi+\".");
        }
        final SpectrumAtlas.Options o = r.options;
        while (i < words.size()) {
            final String w = words.get(i++).toLowerCase(Locale.ROOT);
            switch (w) {
                case "--range" -> {
                    final double[] lo = mass(word(words, i++, w));
                    final double[] hi = mass(word(words, i++, w));
                    double scale = 1;
                    if (i < words.size() && unit(words.get(i)) > 0) {
                        scale = unit(words.get(i++));
                    }
                    o.lo = lo[0] * (lo[1] > 0 ? lo[1] : scale);
                    o.hi = hi[0] * (hi[1] > 0 ? hi[1] : scale);
                    if (!(o.hi > o.lo) || o.lo < 0) {
                        throw new IllegalArgumentException("--range wants two masses, the lower first.");
                    }
                    r.range = true;
                }
                case "--bins" -> o.bins = (int) number(words, i++, w, 5, 20000);
                case "--dp" -> o.resolution = number(words, i++, w, 0.001, 50) / 100;
                case "--p" -> o.momentum = number(words, i++, w, 0, 1e5) * 1000;
                case "--misid" -> o.misid = number(words, i++, w, 0, 50) / 100;
                case "--doca" -> o.doca = number(words, i++, w, 0, 1e6);
                case "--pmin" -> o.pmin = number(words, i++, w, 0, 1e5) * 1000;
                case "--nocc" -> o.conjugate = false;
                case "--seed" -> o.seed = (long) number(words, i++, w, -9e18, 9e18);
                case "--stat" -> {
                    o.statistics = number(words, i++, w, 0.05, 20);
                    r.statistics = true;
                }
                case "--fit" -> r.fit = word(words, i++, w);
                case "--unit" -> {
                    r.unit = word(words, i++, w);
                    if (unit(r.unit) < 0) {
                        throw new IllegalArgumentException("--unit is GeV or MeV.");
                    }
                    r.unit = unit(r.unit) == 1000 ? "GeV" : "MeV";
                }
                case "--free" -> r.free = true;
                case "--toy" -> r.toy = (int) number(words, i++, w, 10, 1e9);
                case "--roofit" -> r.roofit = true;
                default -> throw new IllegalArgumentException("Unknown option " + w + ".");
            }
        }
        if (r.fit != null && r.toy > 0) {
            throw new IllegalArgumentException("--fit and --toy: one or the other.");
        }
        return r;
    }

    private static String word(List<String> words, int i, String option) {
        if (i >= words.size()) {
            throw new IllegalArgumentException(option + " wants a value.");
        }
        return words.get(i);
    }

    private static double number(List<String> words, int i, String option, double min, double max) {
        final String s = word(words, i, option).replace("%", "");
        final double v;
        try {
            v = Double.parseDouble(s);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(option + " wants a number, not " + s + ".");
        }
        if (!(v >= min && v <= max)) {
            throw new IllegalArgumentException(option + " is between " + min + " and " + max + ".");
        }
        return v;
    }

    /** A mass, its unit attached or not ("1.7GeV", "1700"): the number and its unit in MeV, 0 when none was. */
    private static double[] mass(String s) {
        final String t = s.trim();
        final String lower = t.toLowerCase(Locale.ROOT);
        double scale = 0;
        String n = t;
        if (lower.endsWith("gev")) {
            scale = 1000;
            n = t.substring(0, t.length() - 3);
        } else if (lower.endsWith("mev")) {
            scale = 1;
            n = t.substring(0, t.length() - 3);
        }
        try {
            return new double[]{Double.parseDouble(n), scale};
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Not a mass: " + s + ".");
        }
    }

    private static double unit(String s) {
        return switch (s.toLowerCase(Locale.ROOT)) {
            case "gev" -> 1000;
            case "mev" -> 1;
            default -> -1;
        };
    }

    /* ---- the work ------------------------------------------------------------------------------------------------------ */

    private static void run(Request r) {
        final long start = System.nanoTime();
        SpectrumAtlas atlas = SpectrumAtlas.predict(r.state, r.options);
        if (r.fit == null && r.toy == 0) {
            print(atlas.report());
            picture(SpectrumPictures.atlas(atlas), "atlas " + atlas.fileName());
            if (r.roofit) {
                macro(atlas, null);
            }
            AppLogger.info(String.format(Locale.ROOT, "Atlas built in %.1f s.", (System.nanoTime() - start) / 1e9));
            return;
        }
        SpectrumFit.Data data;
        if (r.toy > 0) {
            // A toy from an atlas made apart (its own seed, twice the statistics), so the fit does not meet its own
            // generated shapes again.
            final SpectrumAtlas.Options m = r.options.copy();
            m.seed = r.options.seed + 7919;
            m.statistics = 2 * r.options.statistics;
            final SpectrumAtlas maker = SpectrumAtlas.predict(r.state, m);
            final SpectrumFit.Truth t = SpectrumFit.truth(maker, maker.edges(), r.toy, 2.5 * r.toy);
            data = SpectrumFit.toy(maker, atlas.edges(), t, r.options.seed + 1);
            AppLogger.info(String.format(Locale.ROOT, "Toy: %,d decays of each particle in the window, %,d of "
                    + "background, δp/p %.3f %%, mass scale 1 + %.1e, misidentification × %.2f.", r.toy,
                (long) (2.5 * r.toy), 100 * t.eps, t.alpha, t.kappa));
        } else {
            final Source s = source(r.fit);
            if (!s.file.isFile()) {
                AppLogger.error("No file " + s.file + ".");
                return;
            }
            try {
                data = SpectrumFit.read(r.fit, s.file.toPath(), s.histogram, atlas, r.unit, r.options.bins);
            } catch (IOException | RuntimeException e) {
                AppLogger.error("Could not read " + s.file.getName() + ": " + e.getMessage());
                return;
            }
            if (r.range) {
                data = data.within(r.options.lo, r.options.hi);
            }
            // The atlas again on the data's own window, with statistics to match the data's.
            final SpectrumAtlas.Options o = r.options.copy();
            o.lo = data.edges[0];
            o.hi = data.edges[data.edges.length - 1];
            o.bins = data.counts.length;
            if (!r.statistics) {
                o.statistics = Math.max(1, Math.min(3, data.entries() / 60000));
            }
            if (o.lo != atlas.lo() || o.hi != atlas.hi() || o.statistics != r.options.statistics) {
                atlas = SpectrumAtlas.predict(r.state, o);
            }
        }
        final SpectrumFit.Result fit = SpectrumFit.fit(atlas, data, r.free);
        print(atlas.report());
        AppLogger.result("");
        print(SpectrumFit.report(fit));
        picture(SpectrumPictures.atlas(atlas), "atlas " + atlas.fileName());
        picture(SpectrumPictures.fit(fit), "atlas fit " + atlas.fileName());
        if (r.roofit) {
            macro(atlas, fit);
        }
        AppLogger.info(String.format(Locale.ROOT, "Atlas and fit in %.1f s.", (System.nanoTime() - start) / 1e9));
    }

    /** A file, and the histogram in it when the name says one: "data.root:hmass". */
    private record Source(File file, String histogram) {
    }

    static Source source(String spec) {
        final int colon = spec.lastIndexOf(':');
        if (colon > 0) {
            final String before = spec.substring(0, colon);
            final String after = spec.substring(colon + 1);
            if (before.toLowerCase(Locale.ROOT).endsWith(".root") && !after.isEmpty() && after.indexOf('\\') < 0
                && !after.startsWith("/")) {
                return new Source(Handlers.resolve(before), after);
            }
        }
        return new Source(Handlers.resolve(spec), null);
    }

    private static void macro(SpectrumAtlas atlas, SpectrumFit.Result fit) {
        final Path folder = WorkingDirectory.get().resolve("atlas");
        final Path file = folder.resolve("atlas_" + atlas.fileName() + ".C");
        try {
            Files.createDirectories(folder);
            Files.writeString(file, RooFitWriter.macro(atlas, fit), StandardCharsets.UTF_8);
            AppLogger.success("RooFit macro: " + file + "   (root -l " + file.getFileName() + ")");
        } catch (IOException e) {
            AppLogger.error("Could not write " + file + ": " + e.getMessage());
        }
    }

    /* ---- showing ------------------------------------------------------------------------------------------------------- */

    private static void print(List<String> lines) {
        for (String line : ParticleCommands.wrap(lines, 100)) {
            AppLogger.result(line);
        }
    }

    private static void picture(BufferedImage img, String name) {
        if (img == null) {
            return;
        }
        if (GraphicsEnvironment.isHeadless()) {
            final File f = RootPlotsPanel.plotsFolder()
                .resolve(name.replaceAll("[^A-Za-z0-9._+-]", "_") + ".png").toFile();
            try {
                javax.imageio.ImageIO.write(img, "png", f);
                AppLogger.info("Picture: " + f);
            } catch (IOException e) {
                AppLogger.error("Could not write the picture " + f + ": " + e.getMessage());
            }
            return;
        }
        final File f = RootPlotsPanel.showRendered(img, name);
        if (f != null) {
            AppLogger.info("Picture in the Plots tab: " + f.getName());
        }
    }

    /** Beside the window when there is one, so the console stays live; in turn without one. */
    private static void background(Runnable work) {
        final Runnable guarded = () -> {
            try {
                work.run();
            } catch (IllegalArgumentException e) {
                AppLogger.error(e.getMessage());
            } catch (RuntimeException | OutOfMemoryError e) {
                AppLogger.error(":root atlas failed: " + e);
            }
        };
        if (GraphicsEnvironment.isHeadless()) {
            guarded.run();
            return;
        }
        final Thread t = new Thread(guarded, "spectrum atlas");
        t.setDaemon(true);
        t.start();
    }
}
