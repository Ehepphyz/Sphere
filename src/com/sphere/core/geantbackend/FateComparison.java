package com.sphere.core.geantbackend;

import com.sphere.core.geant4.Fate;
import com.sphere.core.geant4.Geometry;
import com.sphere.core.geant4.Vec3;
import com.sphere.core.particles.Geant4Names;
import com.sphere.core.particles.Particle;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * A run of one beam in Geant4 beside what :g4 fate expects of the same beam in the same design: the energy each volume
 * holds per event, with the run's own error. The estimate takes a second and shares no code with Geant4, so when the two
 * agree the run does what its layers and its beam ask for; when they do not, one of them has something wrong, a
 * material, a thickness, a position, a cut.
 */
public final class FateComparison {

    /** Particles sent for the estimate: its own chance is then small against what it is good for. */
    private static final int PRIMARIES = 4000;
    /** Volumes shown at most, those holding most first. */
    private static final int SHOWN = 8;

    private FateComparison() {
    }

    /** A volume's energy per event, MeV: Geant4's, its error, the estimate's, and whether the two agree. */
    record Line(String volume, double geant4, double error, double fate, boolean agrees) {
        double apart() {
            return fate > 0 ? geant4 / fate - 1 : Double.POSITIVE_INFINITY;
        }
    }

    /**
     * The comparison as lines for the console. Empty when the run is not of one known particle, a geantino's or the
     * particles of HepMC3 events.
     */
    public static List<String> lines(Map<String, Object> run, Geometry g, String design, Vec3 origin, Vec3 direction) {
        final List<String> out = new ArrayList<>();
        final int events = (int) G4Json.num(run, "events", 0);
        final double kinetic = G4Json.num(run, "energy_MeV", 0);
        final Particle p;
        try {
            p = Geant4Names.find(G4Json.str(run, "particle", ""));
        } catch (IllegalArgumentException e) {
            return out;
        }
        if (events <= 0 || !(kinetic > 0) || g == null) {
            return out;
        }
        final Fate.Request q = new Fate.Request();
        q.particle = p;
        q.momentum = Math.sqrt(kinetic * (kinetic + 2 * p.mass()));
        q.primaries = PRIMARIES;
        q.origin = origin;
        q.direction = direction;
        q.medium = Fate.of(g, design);
        final Fate.Result r = Fate.run(q);
        final double tolerance = tolerance(p, kinetic);
        final List<Line> lines = compare(G4Json.obj(run, "edep"), events, r, tolerance);
        if (lines.isEmpty()) {
            return out;
        }
        out.add(String.format(Locale.ROOT, "  Beside :g4 fate (%s, %,d particles in %.1f s), the energy each volume holds "
            + "per event:", p.display(), PRIMARIES, r.nanos / 1e9));
        final int wide = lines.stream().limit(SHOWN).mapToInt(l -> l.volume().length()).max().orElse(0);
        for (Line l : lines.subList(0, Math.min(SHOWN, lines.size()))) {
            out.add(String.format(Locale.ROOT, "    %s %-" + Math.max(8, wide) + "s  Geant4 %s, estimate %s%s",
                l.agrees() ? "=" : "≠", l.volume(), measured(l.geant4(), l.error()),
                l.fate() > 0 ? Fate.energy(l.fate()) : "nothing", l.fate() > 0 && l.geant4() > 0
                    ? String.format(Locale.ROOT, " (%+.1f %%)", 100 * l.apart()) : ""));
        }
        out.add("    " + verdict(lines, tolerance, events));
        return out;
    }

    /** "576.0 ± 1.1 MeV": a mean and its error in one unit, the error to two figures. */
    static String measured(double mean, double error) {
        if (!(mean > 0)) {
            return "nothing";
        }
        if (!(error > 0)) {
            return Fate.energy(mean);
        }
        final double most = Math.max(mean, error);
        final double unit = most >= 1e6 ? 1e6 : most >= 1000 ? 1000 : most >= 1 ? 1 : 1e-3;
        final int digits = Math.max(0, Math.min(6, 1 - (int) Math.floor(Math.log10(error / unit))));
        return String.format(Locale.ROOT, "%." + digits + "f ± %." + digits + "f %s", mean / unit, error / unit,
            unit == 1e6 ? "TeV" : unit == 1000 ? "GeV" : unit == 1 ? "MeV" : "keV");
    }

    /** Each volume that holds a thousandth of what the best holds, in either, the most first. */
    static List<Line> compare(Map<String, Object> edep, int events, Fate.Result r, double tolerance) {
        final Map<String, Double> expected = r.deposits();
        final Set<String> names = new LinkedHashSet<>(edep.keySet());
        names.addAll(expected.keySet());
        double most = 0;
        final List<Line> all = new ArrayList<>();
        for (String v : names) {
            final Object e = edep.get(v);
            final double mean = e == null ? 0 : G4Json.num(e, "mean_MeV", 0);
            final double rms = e == null ? 0 : G4Json.num(e, "rms_MeV", 0);
            final double fate = expected.getOrDefault(v, 0.0);
            final double error = rms / Math.sqrt(events);
            most = Math.max(most, Math.max(mean, fate));
            all.add(new Line(v, mean, error, fate, Math.abs(mean - fate) <= 3 * error + tolerance * Math.max(mean, fate)));
        }
        final double least = 1e-3 * most;
        all.removeIf(l -> Math.max(l.geant4(), l.fate()) <= least);
        all.sort((a, b) -> Double.compare(Math.max(b.geant4(), b.fate()), Math.max(a.geant4(), a.fate())));
        return all;
    }

    /**
     * How far apart the two may be before it means something, from what Fate is checked against: a few percent for
     * electrons, photons and muons, more in light layers between heavy ones and below 100 MeV; a fifth where nuclei count.
     */
    static double tolerance(Particle p, double kinetic) {
        if (p.isPhoton() || Math.abs(p.pdg()) == 11) {
            return kinetic >= 100 ? 0.08 : 0.2;
        }
        return Math.abs(p.pdg()) == 13 ? 0.1 : 0.2;
    }

    private static String verdict(List<Line> lines, double tolerance, int events) {
        Line worst = null;
        for (Line l : lines) {
            if (!l.agrees() && (worst == null || Math.abs(l.geant4() - l.fate()) > Math.abs(worst.geant4()
                - worst.fate()))) {
                worst = l;
            }
        }
        if (worst == null) {
            return String.format(Locale.ROOT, "They agree, to within the %.0f %% the estimate is good for%s.",
                100 * tolerance, events < 100 ? " and the wide errors of " + events + " events" : "");
        }
        if (worst.geant4() <= 0) {
            return worst.volume() + " stays empty in Geant4 where the beam should reach it: check the gun's position, its "
                + "direction and what stands before.";
        }
        return String.format(Locale.ROOT, "%s is where they differ most, by more than the %.0f %% the estimate is good for: "
            + "check its material, its thickness, what stands before it, and any cut or step limit.", worst.volume(),
            100 * tolerance);
    }
}
