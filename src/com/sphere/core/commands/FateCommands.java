package com.sphere.core.commands;

import com.sphere.core.commands.components.rootview.RootPlotsPanel;
import com.sphere.core.fs.WorkingDirectory;
import com.sphere.core.geant4.BeamPhysics;
import com.sphere.core.geant4.Expr;
import com.sphere.core.geant4.Fate;
import com.sphere.core.geant4.FateChecks;
import com.sphere.core.geant4.FatePictures;
import com.sphere.core.geant4.Gdml;
import com.sphere.core.geant4.Geometry;
import com.sphere.core.geant4.GeometryException;
import com.sphere.core.geant4.GeometryFiles;
import com.sphere.core.geant4.Inputs;
import com.sphere.core.geant4.LayerStack;
import com.sphere.core.geant4.Units;
import com.sphere.core.geant4.Vec3;
import com.sphere.core.particles.Geant4Names;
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
 * :g4 fate, the fate of a particle in matter of com.sphere.core.geant4.Fate at the prompt: sent into a design or into
 * layers written on the line, thousands of times in a second or two. The report goes to the console, the picture to the
 * Plots tab, and what a Geant4 run of the same beam needs is worked out: how many events, and the command.
 */
public final class FateCommands {

    private static final String USAGE = "Usage: :g4 fate <design.gdml|layers> [particle] [100MeV|3GeV/c] [n=10000] "
        + "[from=x,y,z] [dir=x,y,z] [eta= phi=] [save=design.gdml] [g4=events] [seed=1]";

    /** An option: its name, then its value, a word standing alone. */
    private static final Pattern OPTION = Pattern.compile(
        "(?i)(n|events|p|momentum|t|e|from|dir|direction|eta|η|phi|φ|save|side|g4|seed)=(.+)");
    /** An energy, or a momentum when it is per c. */
    private static final Pattern ENERGY = Pattern.compile("(?i)([0-9.]+(?:e[+-]?[0-9]+)?)([kmgtp]?eV)(/c)?");
    /** Particles sent at most. */
    private static final int MOST = 1_000_000;

    private FateCommands() {
    }

    /** What was asked: the request, its design when it has one, and what to do of it. */
    private static final class Asked {
        final Fate.Request request = new Fate.Request();
        /** The design's file as typed; null for layers. */
        String file;
        List<Fate.Layer> layers;
        String save;
        double side;
        int g4;
        /** Whether the beam is what :g4 run shoots: along z from the back of the world. */
        boolean straight = true;
    }

    public static void register() {
        CommandDefinitions.register(":g4 fate", "What becomes of a particle in matter, in a second: decay in flight, "
            + "nuclear collision, stop or shower, the cascade that follows, the energy each volume holds and what gets "
            + "out, in a design or in layers written on the line. " + USAGE, FateCommands::fate);
        CommandDefinitions.register(":g4 fate validate", "Check the fate of particles against NIST's ranges, the PDG's "
            + "lengths, closed formulas and Sphere's shower Monte Carlo. Usage: :g4 fate validate", (in, c) -> {
                AppLogger.info("Checking the fate of particles in matter: about ten seconds.");
                background(() -> print(FateChecks.run()), "fate checks");
            });
    }

    private static void fate(String input, CommandExecutionContext c) {
        final List<String> words = joined(G4Commands.words(input, ":g4 fate"));
        if (words.isEmpty() || words.size() == 1 && (words.get(0).equalsIgnoreCase("help") || words.get(0).equals("?"))) {
            help();
            return;
        }
        // a large design takes a moment to read: the whole of it beside the window
        background(() -> {
            final Asked a;
            try {
                a = parse(words);
            } catch (IllegalArgumentException e) {
                AppLogger.error(e.getMessage());
                AppLogger.info(USAGE);
                return;
            }
            run(a, c);
        }, "fate");
    }

    private static void run(Asked a, CommandExecutionContext c) {
        final Fate.Request q = a.request;
        final Fate.Result r = Fate.run(q);
        final List<String> lines = new ArrayList<>(Fate.report(r));
        if (!r.meetsMatter()) {
            lines.add("  Its line meets no matter: from= and dir= aim it, or eta= and phi= from the centre.");
        }
        final String needs = needs(r);
        if (!needs.isEmpty()) {
            lines.add("  Events of Geant4 for 100 of each: " + needs + ".");
        }
        print(lines);
        final String name = Geant4Names.of(q.particle);
        final String file = a.save != null ? save(a) : a.file;
        final double kinetic = kinetic(q);
        // named for its beam and its layers: the Plots tab keeps one picture of a name
        final String into = a.file == null ? q.medium.name().replaceAll("[^A-Za-z0-9.]+", " ").strip()
            : q.medium.name().replaceFirst("\\.[^.]+$", "");
        picture(FatePictures.picture(r), "fate " + (name == null ? q.particle.name() : name) + " "
            + (kinetic > 0 ? Fate.energy(kinetic).replace(" ", "") : "at rest") + " "
            + (into.length() > 40 ? into.substring(0, 40).strip() : into));
        if (name == null || kinetic <= 0) {
            return;
        }
        if (file == null) {
            if (a.layers != null) {
                AppLogger.info("As a Geant4 design:  the same line with save=layers.gdml");
            }
            return;
        }
        if (!a.straight) {
            AppLogger.info(":g4 run shoots along z from the back of the world: this beam is not one it can send.");
            return;
        }
        final String command = ":g4 run " + G4Commands.quoted(file) + " " + (a.g4 > 0 ? a.g4 : events(r)) + " " + name + " "
            + Units.num(kinetic) + "MeV";
        AppLogger.info((a.g4 > 0 ? "Through Geant4:  " : "The same in Geant4:  ") + command);
        if (a.g4 > 0) {
            G4Commands.run(command, c);
        }
    }

    private static double kinetic(Fate.Request q) {
        final double m = q.particle.mass();
        return q.momentum * q.momentum / (Math.sqrt(q.momentum * q.momentum + m * m) + m);
    }

    /** How many events of Geant4 hold a hundred of each end, the commonest first; nothing when there is only one. */
    private static String needs(Fate.Result r) {
        final List<Fate.End> ends = ends(r);
        if (ends.size() < 2) {
            return "";
        }
        final List<String> out = new ArrayList<>();
        for (Fate.End e : ends) {
            final double n = 100 / r.share(e);
            final double unit = Math.pow(10, Math.max(0, Math.floor(Math.log10(n)) - 1));
            out.add(String.format(Locale.ROOT, "%s %,.0f", e == Fate.End.ESCAPE ? "gets through" : e.label,
                Math.ceil(n / unit - 1e-9) * unit));
        }
        return String.join(", ", out);
    }

    /** The ends met, the commonest first, those seen fewer than ten times aside. */
    private static List<Fate.End> ends(Fate.Result r) {
        final List<Fate.End> out = new ArrayList<>();
        for (Fate.End e : Fate.End.values()) {
            if (e != Fate.End.FLAVOR && r.share(e) * r.primaries() >= 10) {
                out.add(e);
            }
        }
        out.sort((x, y) -> Double.compare(r.share(y), r.share(x)));
        return out;
    }

    /** Events for a hundred of the rarest end that takes a percent or more, a round number from 200 to 10,000. */
    private static int events(Fate.Result r) {
        double n = 200;
        for (Fate.End e : ends(r)) {
            if (r.share(e) >= 0.01) {
                n = Math.max(n, 100 / r.share(e));
            }
        }
        for (int round : new int[] {200, 500, 1000, 2000, 5000}) {
            if (n <= round) {
                return round;
            }
        }
        return 10_000;
    }

    /** Writes the layers as a design; returns its file as typed, or null when it could not. */
    private static String save(Asked a) {
        final String typed = a.save.matches("(?i).*\\.gdml") ? a.save : a.save + ".gdml";
        final Path p = WorkingDirectory.get().resolve(typed).normalize();
        final double side = a.side > 0 ? a.side : LayerStack.width(a.layers);
        if (Files.exists(p)) {
            AppLogger.error(typed + " exists already: the layers are not written over it.");
            return null;
        }
        try {
            final String name = Geant4Names.of(a.request.particle);
            final Geometry g = LayerStack.geometry(a.layers, side, name == null ? "e-" : name, kinetic(a.request));
            if (p.getParent() != null) {
                Files.createDirectories(p.getParent());
            }
            Gdml.write(g, p);
            AppLogger.success(String.format(Locale.ROOT, "The layers written as a design, %s square: %s", Fate.length(side),
                typed));
            AppLogger.info("Open it in G4editor:  :g4editor " + G4Commands.quoted(typed));
            return typed;
        } catch (IOException | GeometryException e) {
            AppLogger.error("Could not write " + typed + ": " + e.getMessage());
            return null;
        }
    }

    private static void help() {
        final List<String> out = new ArrayList<>();
        out.add(":g4 fate sends a particle into matter ten thousand times and says what becomes of it, in a second or");
        out.add("  two and without Geant4: whether it decays in flight, meets a nucleus, stops or showers, and where;");
        out.add("  what its daughters do in turn; the energy each volume holds; what gets out, muons and neutrinos");
        out.add("  included. The picture goes to the Plots tab. It prepares a Geant4 run, with the events it needs, and");
        out.add("  :g4 run then sets the energy Geant4 finds in each volume beside the estimate.");
        out.add("");
        out.add("  :g4 fate design.gdml                                   the design's own gun");
        out.add("  :g4 fate design.gdml kaon- 1GeV/c                      a momentum; 1GeV alone is a kinetic energy");
        out.add("  :g4 fate water:40cm proton 200MeV                      one layer: a material, a thickness");
        out.add("  :g4 fate Si:300um,air:1m,PbWO4:23cm pi+ 5GeV/c         layers one behind another");
        out.add("  :g4 fate 40x(Pb:5mm,scintillator:5mm) e- 10GeV         a stack repeated");
        out.add("  :g4 fate vacuum:300m,Fe:50m pi+ 100GeV/c               a decay pipe and its dump: the muons left");
        out.add("  :g4 fate detector.gdml mu- 20GeV/c eta=0.7 phi=30deg   from the centre, as from a collision");
        out.add("  :g4 fate validate                                      checks against NIST, the PDG and closed formulas");
        out.add("");
        out.add("  p=, T=, E=    momentum, kinetic, total energy          n=        particles sent (10000)");
        out.add("  from=x,y,z    where they start (mm, or 5cm)            dir=x,y,z their direction");
        out.add("  eta= phi=     their direction by pseudorapidity        seed=     another seed, other particles");
        out.add("  save=f.gdml   the layers written as a design           side=     its width (1 to 5 m)");
        out.add("  g4=500        then the same beam through Geant4, 500 events, and the comparison");
        out.add("");
        out.add("  A particle goes straight: no magnetic field, no multiple scattering. The energy of electrons and");
        out.add("  photons is good to a few percent, less so below 100 MeV and in a light layer just before or behind a");
        out.add("  heavy one. Hadronic showers follow a mean profile, good to a tenth or two, without the muons and the");
        out.add("  neutrinos that their own pions and kaons decay into.");
        print(out);
    }

    /* ---- the request -------------------------------------------------------------------------------------------- */

    private static Asked parse(List<String> words) {
        final Asked a = new Asked();
        final Fate.Request q = a.request;
        final String what = words.get(0);
        if (what.chars().filter(c -> c == '(').count() != what.chars().filter(c -> c == ')').count()) {
            throw new IllegalArgumentException("A parenthesis is not closed in " + what + ".");
        }
        final Path path = resolve(what);
        BeamPhysics.Beam gun = null;
        if (LayerStack.looksLike(what) && (path == null || !Files.isRegularFile(path))) {
            a.layers = LayerStack.parse(what);
            q.medium = Fate.stack(a.layers, what);
        } else {
            if (path == null || !Files.isRegularFile(path)) {
                throw new IllegalArgumentException("No design called " + what + (what.matches("(?i).*\\.(gdml|root)") ? "."
                    : ", and layers read as water:40cm or Si:300um,air:1m,Fe:20cm."));
            }
            final Geometry g = design(path);
            a.file = what;
            gun = BeamPhysics.Beam.of(g);
            q.medium = Fate.of(g, path.getFileName().toString());
            q.origin = gun.origin();
            q.direction = gun.direction();
            a.straight = q.direction.sub(Vec3.Z).length() < 1e-9 && Math.hypot(q.origin.x(), q.origin.y()) < 1e-9;
        }
        beam(a, words, gun);
        return a;
    }

    /** The words after the design: the particle, its energy, the options. */
    private static void beam(Asked a, List<String> words, BeamPhysics.Beam gun) {
        final Fate.Request q = a.request;
        // how the energy was said: a momentum, a kinetic energy or a total one, MeV
        char kind = 0;
        double energy = 0;
        Double eta = null;
        double phi = 0;
        boolean from = false;
        for (int i = 1; i < words.size(); i++) {
            final String w = words.get(i);
            final Matcher m = OPTION.matcher(w);
            if (m.matches()) {
                final String value = m.group(2);
                switch (m.group(1).toLowerCase(Locale.ROOT)) {
                    case "n", "events" -> q.primaries = (int) whole(value, "n", 1, MOST);
                    case "seed" -> q.seed = whole(value, "seed", Long.MIN_VALUE, Long.MAX_VALUE);
                    case "g4" -> a.g4 = (int) whole(value, "g4", 1, 10_000_000);
                    case "p", "momentum" -> {
                        kind = 'p';
                        energy = energy(value.replaceAll("(?i)/c$", ""));
                    }
                    case "t" -> {
                        kind = 'T';
                        energy = value.matches("0+(\\.0*)?([kmgtKMGT]?eV)?") ? 0 : energy(value);
                    }
                    case "e" -> {
                        kind = 'E';
                        energy = energy(value);
                    }
                    case "from" -> {
                        q.origin = vector(value, "from", Units.Category.LENGTH);
                        from = true;
                        a.straight = false;
                    }
                    case "dir", "direction" -> {
                        q.direction = vector(value, "dir", Units.Category.NONE);
                        if (q.direction.length() < 1e-12) {
                            throw new IllegalArgumentException("A direction of no length.");
                        }
                        a.straight = false;
                    }
                    case "eta", "η" -> eta = value(value, "eta", Units.Category.NONE);
                    case "phi", "φ" -> phi = value(value, "phi", Units.Category.ANGLE);
                    case "save" -> a.save = value;
                    default -> a.side = value(value, "side", Units.Category.LENGTH);
                }
                continue;
            }
            // "3 GeV/c" in two words
            final String two = i + 1 < words.size() && w.matches("[0-9.]+([eE][+-]?[0-9]+)?") ? w + words.get(i + 1) : w;
            final Matcher e = ENERGY.matcher(two);
            if (e.matches()) {
                kind = e.group(3) == null ? 'T' : 'p';
                energy = energy(e.group(3) == null ? two : two.substring(0, two.length() - 2));
                i += two.equals(w) ? 0 : 1;
            } else if (w.matches("[0-9.]+([eE][+-]?[0-9]+)?")) {
                throw new IllegalArgumentException("Say the unit of " + w + ": " + w + "GeV is a kinetic energy, " + w
                    + "GeV/c a momentum.");
            } else if (q.particle == null) {
                q.particle = Geant4Names.find(w);
            } else {
                throw new IllegalArgumentException("Not understood: " + w + ".");
            }
        }
        if (q.particle == null) {
            if (gun == null) {
                throw new IllegalArgumentException("A particle to send into the layers, for instance :g4 fate water:40cm "
                    + "proton 200MeV.");
            }
            q.particle = Geant4Names.find(gun.particle().g4Name);
        }
        final double mass = q.particle.mass();
        if (kind == 0) {
            if (gun == null) {
                throw new IllegalArgumentException("An energy for the " + q.particle.name() + ": 200MeV, or 3GeV/c.");
            }
            kind = 'T';
            energy = gun.energy();
        }
        if (kind == 'E' && energy < mass) {
            throw new IllegalArgumentException("E= is the total energy, more than the mass, " + Fate.energy(mass)
                + "; T= is the kinetic one.");
        }
        q.momentum = kind == 'p' ? energy : kind == 'T' ? Math.sqrt(energy * (energy + 2 * mass))
            : Math.sqrt((energy - mass) * (energy + mass));
        if (q.momentum <= 0 && mass <= 0) {
            throw new IllegalArgumentException("A " + q.particle.name() + " at rest does not exist.");
        }
        if (eta != null) {
            q.direction = new Vec3(Math.cos(phi) / Math.cosh(eta), Math.sin(phi) / Math.cosh(eta), Math.tanh(eta));
            q.origin = from ? q.origin : Vec3.ZERO;
            a.straight = false;
        }
        if (a.save != null && a.layers == null) {
            throw new IllegalArgumentException("save= writes layers as a design; " + a.file + " is one already.");
        }
        if (a.g4 > 0 && a.layers != null && a.save == null) {
            throw new IllegalArgumentException("Geant4 needs the layers as a design: add save=layers.gdml.");
        }
        if (a.g4 > 0 && !a.straight) {
            throw new IllegalArgumentException(":g4 run shoots along z from the back of the world, so g4= goes without "
                + "from=, dir= and eta=.");
        }
    }

    /** Layers and coordinates written with spaces after their commas are one word. */
    private static List<String> joined(List<String> words) {
        final List<String> out = new ArrayList<>();
        int open = 0;
        for (String w : words) {
            final String last = out.isEmpty() ? "" : out.get(out.size() - 1);
            if (!out.isEmpty() && (open > 0 || last.endsWith(",") || w.startsWith(",") || last.matches("\\d+[x*×]"))) {
                out.set(out.size() - 1, last + w);
            } else {
                out.add(w);
            }
            for (int i = 0; i < w.length(); i++) {
                open += w.charAt(i) == '(' ? 1 : w.charAt(i) == ')' ? -1 : 0;
            }
        }
        return out;
    }

    private static Path resolve(String file) {
        try {
            return WorkingDirectory.get().resolve(file).normalize();
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static Geometry design(Path p) {
        try {
            final GeometryFiles.Loaded l = GeometryFiles.read(p, null);
            for (String w : l.warnings()) {
                AppLogger.warn(w);
            }
            return l.geometry();
        } catch (IOException | GeometryException e) {
            throw new IllegalArgumentException("Cannot read " + p.getFileName() + ": " + e.getMessage());
        }
    }

    /** An energy in MeV, its unit said. */
    private static double energy(String w) {
        final Matcher m = ENERGY.matcher(w.trim());
        if (!m.matches() || m.group(3) != null) {
            throw new IllegalArgumentException("Not an energy: " + w + ". Its unit goes with it, as 200MeV or 3GeV.");
        }
        final double v;
        try {
            v = Double.parseDouble(m.group(1));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Not an energy: " + w + ".");
        }
        if (!(v > 0)) {
            throw new IllegalArgumentException("An energy above zero, not " + w + ".");
        }
        return v * switch (m.group(2).toLowerCase(Locale.ROOT)) {
            case "ev" -> 1e-6;
            case "kev" -> 1e-3;
            case "gev" -> 1e3;
            case "tev" -> 1e6;
            case "pev" -> 1e9;
            default -> 1;
        };
    }

    private static double value(String w, String name, Units.Category unit) {
        try {
            return Expr.eval(Inputs.normalize(w, unit, "mm"), null);
        } catch (GeometryException | RuntimeException e) {
            throw new IllegalArgumentException("Not a value for " + name + ": " + w + ".");
        }
    }

    private static Vec3 vector(String w, String name, Units.Category unit) {
        final String[] v = w.split(",");
        if (v.length != 3) {
            throw new IllegalArgumentException(name + "= takes three numbers, " + name + "=0,0,1, not " + w + ".");
        }
        return new Vec3(value(v[0].trim(), name, unit), value(v[1].trim(), name, unit), value(v[2].trim(), name, unit));
    }

    private static long whole(String w, String name, long least, long most) {
        final long v;
        try {
            v = Long.parseLong(w.replace("_", "").replaceAll("(?<=\\d),(?=\\d{3}(\\D|$))", ""));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Not a whole number for " + name + ": " + w + ".");
        }
        if (v < least || v > most) {
            throw new IllegalArgumentException(String.format(Locale.ROOT, "%s goes from %,d to %,d.", name, least, most));
        }
        return v;
    }

    /* ---- showing ------------------------------------------------------------------------------------------------ */

    private static void print(List<String> lines) {
        for (String line : ParticleCommands.wrap(lines, 130)) {
            AppLogger.result(line);
        }
    }

    private static void picture(BufferedImage img, String name) {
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
                AppLogger.error(":g4 fate failed: " + e);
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
