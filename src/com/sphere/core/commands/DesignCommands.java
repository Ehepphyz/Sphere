package com.sphere.core.commands;

import com.sphere.core.commands.components.rootview.RootPlotsPanel;
import com.sphere.core.commandrouterincludes.Tokenizer;
import com.sphere.core.fs.WorkingDirectory;
import com.sphere.core.geant4.CaloDesigner;
import com.sphere.core.geant4.DesignChecks;
import com.sphere.core.geant4.DesignPictures;
import com.sphere.core.geant4.GeometryException;
import com.sphere.utils.AppLogger;

import java.awt.GraphicsEnvironment;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * :g4 design, the generative design of com.sphere.core.geant4.CaloDesigner at the prompt: an electromagnetic
 * calorimeter from what it must do, its Pareto front of resolution, depth and mass drawn in the Plots tab, its designs
 * written as GDML for G4editor and :g4 run. The work runs beside the window; its text goes to the console.
 */
public final class DesignCommands {

    private static final String USAGE = "Usage: :g4 design <e-|e+|gamma> <energy> [resolution<1%] [kept>95%] "
        + "[depth<40cm] [mass<500kg] [face=12cm] [layers<120] [readout=2%] [only=lead,scintillator] [without=uranium] "
        + "[picks=8] [seed=1] [--model]";

    /** An ask: a name, a comparison, a value with or without its unit. */
    private static final Pattern ASK = Pattern.compile(
        "([A-Za-zσ_]+)\\s*(<=|>=|<|>|=)\\s*([0-9.eE+-]+(?:\\s*(?:%|mm|cm|m|kg|g|t))?(?=\\s|$)|[^\\s<>=]+)");

    private DesignCommands() {
    }

    public static void register() {
        CommandDefinitions.register(":g4 design", "Generative design of an electromagnetic calorimeter: from the "
            + "resolution, containment, depth and mass asked, every structure weighed (crystals, uniform and graded "
            + "sampling stacks), the Pareto front simulated shower by shower and written as G4editor designs. " + USAGE,
            DesignCommands::design);
        CommandDefinitions.register(":g4 design validate", "Check the generative design and its shower engine against "
            + "PDG, NIST and CALICE values and the search against known answers. Usage: :g4 design validate",
            (in, c) -> {
                AppLogger.info("Checking the generative design: about a minute.");
                background(() -> print(DesignChecks.run(), 110));
            });
    }

    private static void design(String input, CommandExecutionContext c) {
        final String args = Handlers.args(input, ":g4 design");
        if (args.isEmpty() || args.equalsIgnoreCase("help") || args.equals("?")) {
            help();
            return;
        }
        final CaloDesigner.Request q;
        try {
            q = parse(args);
        } catch (IllegalArgumentException e) {
            AppLogger.error(e.getMessage());
            AppLogger.info(USAGE);
            return;
        }
        AppLogger.info(String.format(Locale.ROOT, "Designing a calorimeter for %s %s%s.", gev(q.energy),
            q.particle.equals("gamma") ? "photons" : q.particle.equals("e+") ? "positrons" : "electrons",
            q.simulate ? ": the search, then showers through the designs it picks, about half a minute"
                : ", from the model alone"));
        background(() -> run(q));
    }

    private static void run(CaloDesigner.Request q) {
        final CaloDesigner.Result r = CaloDesigner.design(q, AppLogger::info);
        print(CaloDesigner.report(r), 130);
        if (!r.found()) {
            return;
        }
        final Path folder = CaloDesigner.freshFolder(WorkingDirectory.get().resolve("designs"), q);
        try {
            final List<Path> files = CaloDesigner.writeAll(r, folder);
            final String shown = relative(folder).toString().replace('\\', '/');
            AppLogger.success(String.format(Locale.ROOT, "%d designs written to %s (design_1.gdml is the finest)",
                files.size(), shown));
            AppLogger.info("Open one in G4editor:  :g4editor " + shown + "/design_1.gdml");
            AppLogger.info("Run it in Geant4:      :g4 run " + shown + "/design_1.gdml 200");
        } catch (IOException | GeometryException e) {
            AppLogger.error("Could not write the designs to " + folder + ": " + e.getMessage());
        }
        picture(DesignPictures.front(r), "design " + folder.getFileName());
    }

    private static Path relative(Path p) {
        final Path wd = WorkingDirectory.get();
        return p.startsWith(wd) ? wd.relativize(p) : p;
    }

    private static void help() {
        final List<String> out = new ArrayList<>();
        out.add(":g4 design designs an electromagnetic calorimeter from what it must do. Every structure of a large");
        out.add("  space is weighed by a fast model fitted to the shower engine: five crystals (PbWO4, BGO, CsI, lead");
        out.add("  glass, LKr), five absorbers (lead, tungsten, copper, iron, uranium) with three active media");
        out.add("  (scintillator, liquid argon, silicon) in uniform stacks and in graded ones, every thickness, depth");
        out.add("  and face. The designs no other beats on resolution, depth and mass at once, the Pareto front, are");
        out.add("  then simulated shower by shower; what the showers show corrects the model, and the space is weighed");
        out.add("  again until the designs picked have all been simulated. They are written as G4editor designs, their");
        out.add("  gun the beam asked, ready for :g4 run; the front is drawn in the Plots tab.");
        out.add("");
        out.add("  :g4 design e- 50GeV resolution<1% depth<40cm              σ/E at 50 GeV within 1 %, 40 cm deep at most");
        out.add("  :g4 design gamma 10 kept>98% face=12cm mass<30kg          a face of 12 cm, 98 % of the shower kept");
        out.add("  :g4 design e- 2GeV resolution<5% without=uranium layers<40 no uranium, 40 readout layers at most");
        out.add("  :g4 design e- 1GeV only=lead,scintillator readout=3%      lead and scintillator, 3 %/√E photostatistics");
        out.add("  :g4 design validate                                     checks against PDG, NIST and CALICE values");
        out.add("");
        out.add("  resolution<x%   σ/E at the energy (else 20 %/√E)    kept>x%      the shower's share kept (95 %)");
        out.add("  depth<x cm      the stack's depth                   mass<x kg    its mass (t also)");
        out.add("  face=x cm       a square face (else 1.5 to 4 R_M)   layers<n     readout layers at most (120)");
        out.add("  readout=x%      a readout stochastic term to add    picks=n      designs written (8)");
        out.add("  only=a,b        these media only                    without=a,b  never these media");
        out.add("  --model         the fast model alone, no showers    seed=n       the showers' seed");
        out.add("  Media: " + String.join(", ", CaloDesigner.mediaNames()) + ".");
        print(out, 130);
    }

    /* ---- the request -------------------------------------------------------------------------------------------------- */

    static CaloDesigner.Request parse(String args) {
        final CaloDesigner.Request q = new CaloDesigner.Request();
        final List<String> words = Tokenizer.DEFAULT.tokenize(args);
        if (words.size() < 2) {
            throw new IllegalArgumentException("A particle and an energy, for instance :g4 design e- 50GeV.");
        }
        q.particle = particle(words.get(0));
        // the energy: "50", "50GeV", or "50 GeV"
        int next = 2;
        String e = words.get(1);
        if (words.size() > 2 && words.get(2).matches("(?i)[mgt]eV")) {
            e += words.get(2);
            next = 3;
        }
        q.energy = energy(e);
        final StringBuilder rest = new StringBuilder();
        for (int i = next; i < words.size(); i++) {
            final String w = words.get(i);
            if (w.equalsIgnoreCase("--model") || w.equalsIgnoreCase("--nosim")) {
                q.simulate = false;
            } else {
                rest.append(' ').append(w);
            }
        }
        final Matcher m = ASK.matcher(rest.toString());
        int at = 0;
        while (m.find()) {
            final String gap = rest.substring(at, m.start()).trim();
            if (!gap.isEmpty()) {
                throw new IllegalArgumentException("Not understood: " + gap);
            }
            ask(q, m.group(1).toLowerCase(Locale.ROOT), m.group(2), m.group(3).replace(" ", ""));
            at = m.end();
        }
        final String tail = rest.substring(at).trim();
        if (!tail.isEmpty()) {
            throw new IllegalArgumentException("Not understood: " + tail);
        }
        return q;
    }

    private static void ask(CaloDesigner.Request q, String name, String op, String value) {
        final boolean below = op.startsWith("<"), above = op.startsWith(">");
        switch (name) {
            case "resolution", "res", "sigma", "σ" -> {
                need(below || op.equals("="), name, "<");
                double v = number(value.replace("%", ""), name);
                q.resolution = value.endsWith("%") || v >= 0.2 ? v / 100 : v;
            }
            case "containment", "kept", "contained" -> {
                need(above || op.equals("="), name, ">");
                double v = number(value.replace("%", ""), name);
                q.containment = value.endsWith("%") || v > 1 ? v / 100 : v;
                if (!(q.containment > 0.5 && q.containment < 1)) {
                    throw new IllegalArgumentException("The share kept lies between 50 % and 100 %, not " + value + ".");
                }
            }
            case "depth", "length" -> {
                need(below || op.equals("="), name, "<");
                q.depth = length(value, name);
            }
            case "mass", "weight" -> {
                need(below || op.equals("="), name, "<");
                q.mass = mass(value);
            }
            case "face", "side", "width" -> q.face = length(value, name);
            case "layers" -> {
                need(below || op.equals("="), name, "<");
                q.layers = (int) number(value, name);
            }
            case "readout", "photostatistics" -> q.readout = number(value.replace("%", ""), name) / 100;
            case "picks", "designs" -> q.picks = Math.max(1, Math.min(20, (int) number(value, name)));
            case "rounds" -> q.rounds = Math.max(1, Math.min(8, (int) number(value, name)));
            case "seed" -> q.seed = (long) number(value, name);
            case "only", "without", "not" -> {
                for (String w : value.split(",")) {
                    final String word = w.trim().replace('_', ' ');
                    if (word.isEmpty()) {
                        continue;
                    }
                    if (!CaloDesigner.knows(word)) {
                        throw new IllegalArgumentException("No medium called " + w + ": "
                            + String.join(", ", CaloDesigner.mediaNames()) + ".");
                    }
                    (name.equals("only") ? q.only : q.without).add(word);
                }
            }
            default -> throw new IllegalArgumentException("No ask called " + name + ".");
        }
    }

    private static void need(boolean ok, String name, String op) {
        if (!ok) {
            throw new IllegalArgumentException("Ask " + name + op + "…");
        }
    }

    private static String particle(String w) {
        return switch (w.toLowerCase(Locale.ROOT)) {
            case "e-", "electron", "electrons" -> "e-";
            case "e+", "positron", "positrons" -> "e+";
            case "gamma", "photon", "photons", "γ" -> "gamma";
            default -> throw new IllegalArgumentException("An electromagnetic calorimeter is designed for e-, e+ or "
                + "gamma, not " + w + ".");
        };
    }

    /** An energy in MeV from "50", "50GeV", "500MeV" or "1TeV"; a bare number is in GeV. */
    static double energy(String w) {
        final Matcher m = Pattern.compile("(?i)([0-9.eE+-]+)\\s*(tev|gev|mev)?").matcher(w.trim());
        if (!m.matches()) {
            throw new IllegalArgumentException("Not an energy: " + w + ".");
        }
        final double v = number(m.group(1), "energy");
        final String unit = m.group(2) == null ? "gev" : m.group(2).toLowerCase(Locale.ROOT);
        return v * (unit.equals("tev") ? 1e6 : unit.equals("gev") ? 1e3 : 1);
    }

    /** A length in mm from "40cm", "400mm", "0.4m"; a bare number is in cm. */
    private static double length(String w, String name) {
        final Matcher m = Pattern.compile("([0-9.eE+-]+)(mm|cm|m)?").matcher(w);
        if (!m.matches()) {
            throw new IllegalArgumentException("Not a length for " + name + ": " + w + ".");
        }
        final double v = number(m.group(1), name);
        final String unit = m.group(2) == null ? "cm" : m.group(2);
        return v * (unit.equals("mm") ? 1 : unit.equals("cm") ? 10 : 1000);
    }

    /** A mass in kg from "500kg", "2t", "800g"; a bare number is in kg. */
    private static double mass(String w) {
        final Matcher m = Pattern.compile("([0-9.eE+-]+)(kg|g|t)?").matcher(w);
        if (!m.matches()) {
            throw new IllegalArgumentException("Not a mass: " + w + ".");
        }
        final double v = number(m.group(1), "mass");
        final String unit = m.group(2) == null ? "kg" : m.group(2);
        return v * (unit.equals("t") ? 1000 : unit.equals("g") ? 1e-3 : 1);
    }

    private static double number(String w, String name) {
        try {
            final double v = Double.parseDouble(w);
            if (!(v > 0) || Double.isInfinite(v)) {
                throw new NumberFormatException();
            }
            return v;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Not a positive number for " + name + ": " + w + ".");
        }
    }

    private static String gev(double mev) {
        return mev >= 1000 ? com.sphere.core.geant4.Units.num(mev / 1000) + " GeV"
            : com.sphere.core.geant4.Units.num(mev) + " MeV";
    }

    /* ---- showing ------------------------------------------------------------------------------------------------------- */

    private static void print(List<String> lines, int width) {
        for (String line : ParticleCommands.wrap(lines, width)) {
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
                AppLogger.error(":g4 design failed: " + e);
            }
        };
        if (GraphicsEnvironment.isHeadless()) {
            guarded.run();
            return;
        }
        final Thread t = new Thread(guarded, "generative design");
        t.setDaemon(true);
        t.start();
    }
}
