package com.sphere.core.commands;

import com.sphere.core.commands.components.rootview.RootPlotsPanel;
import com.sphere.core.fs.WorkingDirectory;
import com.sphere.core.particles.ChainChecks;
import com.sphere.core.particles.ChainGenerator;
import com.sphere.core.particles.ChainPictures;
import com.sphere.utils.AppLogger;

import java.awt.GraphicsEnvironment;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * :particle generate, the chain generator of com.sphere.core.particles.ChainGenerator at the prompt: events of any decay
 * or reaction the reasoner knows, written as HepMC3 text and as a HepMC3 ROOT tree under chains/, held for the :hepmc
 * commands, drawn in the Plots tab, and shot through a Geant4 design when one is named. The work runs beside the window;
 * its text goes to the console.
 */
public final class ChainCommands {

    private static final String USAGE = "Usage: :particle generate <process> [n=1000] [p=10GeV] [sqrts=10.58GeV] "
        + "[stable=10mm|none] [seed=1] [into=design.gdml] [g4=200]";

    /** An option: its name, then its value, a word standing alone. */
    private static final Pattern OPTION = Pattern.compile(
        "(?<![^\\s\"])(?i)(n|events|p|momentum|sqrts|√s|stable|seed|into|g4)=(\"[^\"]*\"|\\S+)");

    /** Events sent through Geant4 when into= names a design and g4= does not say. */
    private static final int G4_EVENTS = 200;

    private ChainCommands() {
    }

    /** What was asked: the generator's request, and where to send the events. */
    record Asked(ChainGenerator.Request request, String design, int g4) {
    }

    public static void register() {
        CommandDefinitions.register(":particle generate", "Events of any decay or reaction the reasoner knows: each decay "
            + "by its measured fractions, wide states along their line shapes, long-lived particles flown to displaced "
            + "vertices; written as HepMC3 text and ROOT tree, held for :hepmc, drawn in the Plots tab, shot through a "
            + "Geant4 design with into=. " + USAGE, ChainCommands::generate);
        CommandDefinitions.register(":particle generate validate", "Check the chain generator against the PDG's momenta, "
            + "lifetimes and fractions, classic thresholds, phase space, and its files read back. Usage: :particle "
            + "generate validate", (in, c) -> {
                AppLogger.info("Checking the chain generator: about ten seconds.");
                background(() -> print(ChainChecks.run()), "chain checks");
            });
    }

    private static void generate(String input, CommandExecutionContext c) {
        final String args = Handlers.args(input, ":particle generate").trim();
        if (args.isEmpty() || args.equalsIgnoreCase("help") || args.equals("?")) {
            help();
            return;
        }
        final Asked a;
        try {
            a = parse(args);
        } catch (IllegalArgumentException e) {
            AppLogger.error(e.getMessage());
            AppLogger.info(USAGE);
            return;
        }
        AppLogger.info(String.format(Locale.ROOT, "Generating %,d events of %s%s.", a.request().events,
            a.request().process, a.design() == null ? "" : String.format(Locale.ROOT, ", then %d of them through %s in "
                + "Geant4", a.g4() > 0 ? a.g4() : Math.min(G4_EVENTS, a.request().events), a.design())));
        background(() -> run(a, c), "chain generator");
    }

    private static void run(Asked a, CommandExecutionContext c) {
        final ChainGenerator.Request q = a.request();
        final Path folder = fresh(WorkingDirectory.get().resolve("chains"), ChainGenerator.slug(q.process));
        final ChainGenerator.Result r;
        try {
            r = ChainGenerator.generate(q, folder, AppLogger::info);
        } catch (IOException e) {
            AppLogger.error("Could not write the events to " + folder + ": " + e.getMessage());
            return;
        }
        print(r.lines());
        final String shown = relative(folder).toString().replace('\\', '/');
        final List<String> sizes = new ArrayList<>();
        for (Path f : r.files()) {
            try {
                sizes.add(f.getFileName() + " (" + size(Files.size(f)) + ")");
            } catch (IOException e) {
                sizes.add(f.getFileName().toString());
            }
        }
        AppLogger.success(String.format(Locale.ROOT, "%,d events written to %s: %s", r.generated(), shown,
            String.join(", ", sizes)));
        HepMCCommands.hold(r.events(), r.run(), folder.resolve("events.hepmc3").toString(),
            "HepMC3 from :particle generate");
        AppLogger.info(String.format(Locale.ROOT, "Held for :hepmc, %s: :hepmc tree, :hepmc listing, :hepmc hist pt",
            r.events().size() < r.generated() ? String.format(Locale.ROOT, "the first %,d", r.events().size())
                : "all of them"));
        picture(ChainPictures.picture(r), "chain " + folder.getFileName());
        final String events = shown + "/events.hepmc3";
        if (a.design() == null) {
            AppLogger.info("Through a Geant4 design:  :g4 run <design.gdml> " + Math.min(G4_EVENTS, r.generated())
                + " hepmc=" + events);
            return;
        }
        final int n = a.g4() > 0 ? a.g4() : (int) Math.min(G4_EVENTS, r.generated());
        final String command = ":g4 run " + G4Commands.quoted(a.design()) + " " + n + " hepmc=" + G4Commands.quoted(events);
        AppLogger.info("Through Geant4:  " + command);
        G4Commands.run(command, c);
    }

    /* ---- the request -------------------------------------------------------------------------------------------------- */

    static Asked parse(String args) {
        final ChainGenerator.Request q = new ChainGenerator.Request();
        String design = null;
        int g4 = -1;
        final Matcher m = OPTION.matcher(args);
        final StringBuilder process = new StringBuilder();
        int at = 0;
        while (m.find()) {
            process.append(args, at, m.start()).append(' ');
            at = m.end();
            final String value = m.group(2);
            switch (m.group(1).toLowerCase(Locale.ROOT)) {
                case "n", "events" -> q.events = count(value, "n");
                case "p", "momentum" -> q.momentum = DesignCommands.energy(value.replaceAll("(?i)/c$", ""));
                case "sqrts", "√s" -> q.sqrts = DesignCommands.energy(value);
                case "stable" -> q.stable = stable(value);
                case "seed" -> {
                    try {
                        q.seed = Long.parseLong(value);
                    } catch (NumberFormatException e) {
                        throw new IllegalArgumentException("seed= is a whole number, not " + value + ".");
                    }
                }
                case "into" -> design = value.replace("\"", "");
                case "g4" -> g4 = count(value, "g4");
                default -> throw new IllegalArgumentException("No option " + m.group(1) + ".");
            }
        }
        process.append(args.substring(at));
        q.process = process.toString().replace("\"", " ").replace("'", " ").trim().replaceAll("\\s+", " ");
        if (q.process.isEmpty()) {
            throw new IllegalArgumentException("Name a process, for instance :particle generate \"B0 -> J/psi K_S0\".");
        }
        if (q.events > ChainGenerator.MAX_EVENTS) {
            throw new IllegalArgumentException(String.format(Locale.ROOT, "%,d events at most.", ChainGenerator.MAX_EVENTS));
        }
        // the process must parse before any work starts: a wrong name is answered at once
        ChainGenerator.slug(q.process);
        return new Asked(q, design, g4);
    }

    /** A count: "1000", "20k", "1e4". */
    private static int count(String w, String name) {
        final Matcher m = Pattern.compile("(?i)([0-9.eE+]+)(k|m)?").matcher(w);
        if (m.matches()) {
            try {
                final double v = Double.parseDouble(m.group(1)) * (m.group(2) == null ? 1
                    : m.group(2).equalsIgnoreCase("k") ? 1e3 : 1e6);
                if (v >= 1 && v <= Integer.MAX_VALUE && v == Math.rint(v)) {
                    return (int) v;
                }
            } catch (NumberFormatException ignored) {
                // said below
            }
        }
        throw new IllegalArgumentException(name + "= is a whole number of events, not " + w + ".");
    }

    /** A cτ in mm from "10mm", "1cm", "0.5m", "100um"; a bare number is in mm; none, all or inf decays everything. */
    private static double stable(String w) {
        if (w.matches("(?i)none|all|inf|infinite|∞")) {
            return Double.POSITIVE_INFINITY;
        }
        final Matcher m = Pattern.compile("(?i)([0-9.eE+-]+)(nm|um|µm|mm|cm|m)?").matcher(w);
        if (!m.matches()) {
            throw new IllegalArgumentException("stable= is a cτ, 10mm or 1cm, or none to decay everything; not " + w + ".");
        }
        final double v;
        try {
            v = Double.parseDouble(m.group(1));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("stable= is a cτ, 10mm or 1cm, or none to decay everything; not " + w + ".");
        }
        final String unit = m.group(2) == null ? "mm" : m.group(2).toLowerCase(Locale.ROOT);
        return v * switch (unit) {
            case "nm" -> 1e-6;
            case "um", "µm" -> 1e-3;
            case "cm" -> 10;
            case "m" -> 1000;
            default -> 1;
        };
    }

    private static void help() {
        final List<String> out = new ArrayList<>();
        out.add(":particle generate makes events of any decay or reaction the reasoner knows. Each particle decays by its");
        out.add("  measured fractions, renormalized over the exclusive decays the catalog lists; a wide state is made along");
        out.add("  its relativistic Breit–Wigner, its width running with the momentum of its decay; a long-lived one flies");
        out.add("  its exponential proper time to a displaced vertex. Every decay asked and every reaction is judged first:");
        out.add("  what a law forbids, or what lacks the energy, is refused with the reason. The events are written under");
        out.add("  chains/ as HepMC3 text and as a HepMC3 ROOT tree, held for the :hepmc commands, drawn in the Plots tab,");
        out.add("  and shot through a Geant4 design with into=.");
        out.add("");
        out.add("  :particle generate \"B0 -> (J/psi -> mu+ mu-) (K_S0 -> pi+ pi-)\" p=10GeV   the golden mode, a B⁰ of 10 GeV/c");
        out.add("  :particle generate D0 n=20000                                         the D⁰ by all its measured decays");
        out.add("  :particle generate \"pi- p -> K0 Lambda\" p=5GeV                         associated production, target at rest");
        out.add("  :particle generate \"e+ e- -> Upsilon(4S)\" stable=none                  B pairs at threshold, all decayed");
        out.add("  :particle generate \"pi- p -> rho0 n\" p=3GeV into=designs/d/design_1.gdml   through a Geant4 design");
        out.add("  :particle generate validate                                           checks against PDG values");
        out.add("");
        out.add("  n=…        events (1000; 200,000 at most)          seed=…    the generator's seed (1)");
        out.add("  p=…        the momentum along z of the decaying particle, or of the beam on a target at rest (GeV/c)");
        out.add("  sqrts=…    √s of two beams head on (GeV); a single product alone is formed at its mass");
        out.add("  stable=…   a cτ above which particles are left whole for Geant4 (10mm); none decays them all here");
        out.add("  into=…     a GDML design to shoot the events through   g4=…      events sent through it (200)");
        out.add("  A decay is asked in brackets, \"(J/psi -> mu+ mu-)\", or after a semicolon: \"B0 -> D- pi+; D- -> K+ pi- pi-\".");
        print(out);
    }

    /* ---- showing ------------------------------------------------------------------------------------------------------- */

    private static Path fresh(Path base, String name) {
        Path f = base.resolve(name);
        for (int i = 2; Files.exists(f); i++) {
            f = base.resolve(name + "_" + i);
        }
        return f;
    }

    private static Path relative(Path p) {
        final Path wd = WorkingDirectory.get();
        return p.startsWith(wd) ? wd.relativize(p) : p;
    }

    private static String size(long bytes) {
        return bytes >= 1 << 20 ? String.format(Locale.ROOT, "%.1f MB", bytes / 1048576.0)
            : String.format(Locale.ROOT, "%.0f kB", Math.max(1, bytes / 1024.0));
    }

    private static void print(List<String> lines) {
        for (String line : ParticleCommands.wrap(lines, 130)) {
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
    private static void background(Runnable work, String name) {
        final Runnable guarded = () -> {
            try {
                work.run();
            } catch (IllegalArgumentException e) {
                AppLogger.error(e.getMessage());
            } catch (RuntimeException | OutOfMemoryError e) {
                AppLogger.error(":particle generate failed: " + e);
            }
        };
        if (GraphicsEnvironment.isHeadless()) {
            guarded.run();
            return;
        }
        final Thread t = new Thread(guarded, name);
        t.setDaemon(true);
        t.start();
    }
}
