package com.sphere.core.geant4;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Checks of the generative design and of the shower engine under it, each against a value known apart from them: the
 * PDG's critical energies, NIST's photon attenuations (XCOM) and electron ranges (ESTAR), the Molière radius, GFLASH's
 * shower depth, CALICE's measured resolution, stacks the fast model was not fitted to; then the search itself.
 */
public final class DesignChecks {

    private final List<String> lines = new ArrayList<>();
    private int passed, failed;
    private final MaterialTable table = new MaterialTable();

    private DesignChecks() {
    }

    /** Every check, as lines for the console; the last says how many passed. */
    public static List<String> run() {
        final DesignChecks c = new DesignChecks();
        c.lines.add("Checks of the generative design, each against a value known apart from it:");
        c.lines.add("");
        c.physics();
        c.showers();
        c.model();
        c.search();
        c.lines.add("");
        c.lines.add(String.format(Locale.ROOT, "%d of %d checks passed%s", c.passed, c.passed + c.failed,
            c.failed == 0 ? "." : ": the failures above say what differed."));
        return c.lines;
    }

    private void check(boolean ok, String what, String detail) {
        lines.add((ok ? "  ✓ " : "  ✗ ") + what + ": " + detail);
        if (ok) {
            passed++;
        } else {
            failed++;
        }
    }

    /* ---- the physics tables ------------------------------------------------------------------------------------------ */

    private void physics() {
        // Critical energies, Rossi's definition, as the PDG tabulates them for electrons
        final String[] names = {"G4_Pb", "G4_W", "G4_Fe", "G4_Cu", "G4_Si", "G4_POLYSTYRENE", "G4_WATER", "G4_lAr"};
        final double[] pdg = {7.43, 7.97, 21.68, 19.42, 40.19, 93.11, 78.33, 32.84};
        double worst = 0;
        String at = "";
        for (int i = 0; i < names.length; i++) {
            final double ec = new EmPhysics(table.material(names[i]), 10).criticalEnergy();
            final double d = Math.abs(ec / pdg[i] - 1);
            if (d > worst) {
                worst = d;
                at = String.format(Locale.ROOT, "%s %.2f MeV against %.2f", names[i].substring(3), ec, pdg[i]);
            }
        }
        check(worst < 0.04, "critical energies of 8 media against the PDG's", String.format(Locale.ROOT,
            "within %.1f %% (the farthest, %s)", 100 * worst, at));

        // Photon attenuation against XCOM's totals (coherent scattering, which does not shower, is left out)
        final Object[][] xcom = {{"G4_Pb", 0.1, 5.549}, {"G4_Pb", 1.0, 0.07102}, {"G4_Pb", 10.0, 0.04972},
            {"G4_Pb", 100.0, 0.09312}, {"G4_Fe", 1.0, 0.05995}, {"G4_WATER", 1.0, 0.07072}};
        worst = 0;
        for (Object[] x : xcom) {
            final EmPhysics p = new EmPhysics(table.material((String) x[0]), 10);
            final double q = EmPhysics.at((Double) x[1]);
            final double mu = (EmPhysics.read(p.muPe, q) + EmPhysics.read(p.muCompton, q) + EmPhysics.read(p.muPair, q))
                * 10 / p.density;
            final double d = Math.abs(mu / (Double) x[2] - 1);
            if (d > worst) {
                worst = d;
                at = String.format(Locale.ROOT, "%s at %s MeV, %.4g cm²/g against %.4g", ((String) x[0]).substring(3),
                    Units.num((Double) x[1]), mu, (Double) x[2]);
            }
        }
        check(worst < 0.08, "photon attenuation from 0.1 MeV to 100 MeV against NIST XCOM", String.format(Locale.ROOT,
            "within %.1f %% (the farthest, %s)", 100 * worst, at));

        // Electron ranges (continuous slowing down) in water against ESTAR
        final EmPhysics w = new EmPhysics(table.material("G4_WATER"), 10);
        final double[][] estar = {{0.1, 0.01431}, {1, 0.4367}, {10, 4.975}};
        worst = 0;
        for (double[] e : estar) {
            final double r = csda(w, e[0]) * w.density / 10;
            final double d = Math.abs(r / e[1] - 1);
            if (d > worst) {
                worst = d;
                at = String.format(Locale.ROOT, "%s MeV, %.4g g/cm² against %.4g", Units.num(e[0]), r, e[1]);
            }
        }
        check(worst < 0.03, "electron ranges in water from 0.1 to 10 MeV against NIST ESTAR", String.format(Locale.ROOT,
            "within %.1f %% (the farthest, %s)", 100 * worst, at));
    }

    /** The range of an electron slowing down without cuts, mm. */
    private static double csda(EmPhysics p, double e) {
        final int n = 4000;
        final double lo = 0.001;
        double r = 0, prev = 0, ep = lo;
        for (int k = 0; k <= n; k++) {
            final double ee = lo * Math.pow(e / lo, (double) k / n);
            final double loss = p.collisionFull(ee) + p.radiativeFull(ee);
            if (k > 0) {
                r += (ee - ep) * 0.5 * (1 / loss + 1 / prev);
            }
            prev = loss;
            ep = ee;
        }
        return r;
    }

    /* ---- the showers ------------------------------------------------------------------------------------------------- */

    private void showers() {
        final Material pwo = table.material("G4_PbWO4");
        final double x0 = pwo.radiationLength();

        // Energy kept or carried out, to the last eV
        final Material pb = table.material("G4_Pb"), sc = table.material("G4_PLASTIC_SC_VINYLTOLUENE");
        final List<EmCascade.Slab> stack = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            stack.add(new EmCascade.Slab(pb, 2, false));
            stack.add(new EmCascade.Slab(sc, 4, true));
        }
        final EmCascade.Run run = new EmCascade(stack, 40).run(EmCascade.ELECTRON, 2000, 60, 3);
        double worst = 0;
        for (int i = 0; i < run.visible.length; i++) {
            worst = Math.max(worst, Math.abs(run.deposited[i] + run.back[i] + run.side[i] + run.front[i] - 2000));
        }
        check(worst < 1e-6, "energy of a 2 GeV shower deposited or carried out, through the back, sides and front",
            String.format(Locale.ROOT, "off by %.2g MeV at worst over 60 showers that leak on every side", worst));

        // The Molière radius: a cylinder of one R_M holds 90 % of a shower; a square of the same area should too
        final double rm = pwo.moliereRadius();
        final EmCascade.Run m = new EmCascade(List.of(new EmCascade.Slab(pwo, 25 * x0, true)), 0.886 * rm)
            .run(EmCascade.ELECTRON, 5000, 200, 21);
        final double kept = m.containment()[0];
        check(Math.abs(kept - 0.90) < 0.02, "a 5 GeV shower in PbWO4 within the square of one Molière radius's area",
            String.format(Locale.ROOT, "%.1f %% kept (90 %% by the radius's definition, R_M %.1f mm)", 100 * kept, rm));

        // The depth of a shower against GFLASH's mean profile
        final List<EmCascade.Slab> slices = new ArrayList<>();
        for (int i = 0; i < 60; i++) {
            slices.add(new EmCascade.Slab(pwo, x0 / 2, true));
        }
        final EmCascade slicer = new EmCascade(slices, 1000);
        final CaloDesigner.Medium medium = CaloDesigner.crystals(table).get(0);
        final CaloDesigner.Structure s = new CaloDesigner.Structure(CaloDesigner.CRYSTAL, medium, medium, 30 * x0, 0,
            0, 0);
        double far = 0;
        final StringBuilder b = new StringBuilder();
        for (double e : new double[] {1000, 10_000, 50_000}) {
            final EmCascade.Run r = slicer.run(EmCascade.ELECTRON, e, e > 20_000 ? 40 : 150, 5);
            double sum = 0, weight = 0;
            for (int k = 0; k < r.profile.length; k++) {
                sum += (k + 0.5) * 0.5 * r.profile[k];
                weight += r.profile[k];
            }
            final double lny = Math.log(e / s.ecEff);
            final double alpha = 0.21 + (0.492 + 2.38 / s.zEff) * lny, beta = (alpha - 1) / (lny - 0.858);
            far = Math.max(far, Math.abs(sum / weight - alpha / beta));
            b.append(String.format(Locale.ROOT, "%s%s %.2f against %.2f", b.length() > 0 ? ", " : "",
                CaloDesigner.gev(e / 1000), sum / weight, alpha / beta));
        }
        check(far < 0.4, "the mean depth of showers in PbWO4 against GFLASH's profile", b + " X0");

        // CALICE's silicon-tungsten prototype: 10 layers each of 1.4, 2.8 and 4.2 mm tungsten, 0.525 mm silicon
        final Material wm = table.material("G4_W"), si = table.material("G4_Si");
        final List<EmCascade.Slab> calice = new ArrayList<>();
        final double[] plates = {1.4, 2.8, 4.2};
        for (int section = 0; section < 3; section++) {
            for (int i = 0; i < 10; i++) {
                calice.add(new EmCascade.Slab(wm, plates[section], false));
                calice.add(new EmCascade.Slab(si, 0.525, true, section + 1));
            }
        }
        final double[] a = new EmCascade(calice, 1000).run(EmCascade.ELECTRON, 2000, 300, 9).sampling();
        check(Math.abs(a[0] / 0.1653 - 1) < 0.10, "CALICE's silicon-tungsten prototype, its sampling term",
            String.format(Locale.ROOT, "%.1f ± %.1f %%/√E against 16.5 %% measured (NIM A 608 (2009) 372)", 100 * a[0],
                100 * a[1]));
    }

    /* ---- the fast model ---------------------------------------------------------------------------------------------- */

    private void model() {
        // The sampling term's fit, on stacks it was not fitted to
        final Object[][] held = {{"G4_Pb", 0.3, "G4_PLASTIC_SC_VINYLTOLUENE", 3.0}, {"G4_W", 0.8, "G4_Si", 0.5},
            {"G4_Fe", 0.3, "G4_lAr", 3.0}, {"G4_Cu", 0.8, "G4_PLASTIC_SC_VINYLTOLUENE", 3.0}, {"G4_U", 0.6, "G4_lAr", 2.0}};
        double worst = 0;
        String at = "";
        for (Object[] h : held) {
            final CaloDesigner.Medium ab = medium(CaloDesigner.absorbers(table), (String) h[0]);
            final CaloDesigner.Medium ac = medium(CaloDesigner.actives(table), (String) h[2]);
            final double tA = (Double) h[1] * ab.x0, tS = (Double) h[3];
            final CaloDesigner.Structure s = new CaloDesigner.Structure(CaloDesigner.UNIFORM, ab, ac, tA, tS, 0, 0);
            final List<EmCascade.Slab> slabs = new ArrayList<>();
            for (int i = 0; i < (int) Math.ceil(28 / s.xp); i++) {
                slabs.add(new EmCascade.Slab(ab.material, tA, false));
                slabs.add(new EmCascade.Slab(ac.material, tS, true));
            }
            final double mc = new EmCascade(slabs, 1000).run(EmCascade.ELECTRON, 1000, 300, 13).sampling()[0];
            final double d = Math.abs(s.aFit / mc - 1);
            if (d > worst) {
                worst = d;
                at = String.format(Locale.ROOT, "%s %s + %s %s, %.2f %% against %.2f %%", CaloDesigner.mm(tA), ab.label,
                    CaloDesigner.mm(tS), ac.label, 100 * s.aFit, 100 * mc);
            }
        }
        check(worst < 0.12, "the fast model's sampling term on 5 stacks it was not fitted to",
            String.format(Locale.ROOT, "within %.1f %% of the showers (the farthest, %s)", 100 * worst, at));

        // The leakage through the back against the showers, 20 X0 deep at 5 GeV
        final CaloDesigner.Medium pwo = CaloDesigner.crystals(table).get(0);
        final CaloDesigner.Medium pb = medium(CaloDesigner.absorbers(table), "G4_Pb");
        final CaloDesigner.Medium u = medium(CaloDesigner.absorbers(table), "G4_U");
        final CaloDesigner.Medium sc = medium(CaloDesigner.actives(table), "G4_PLASTIC_SC_VINYLTOLUENE");
        final CaloDesigner.Medium si = medium(CaloDesigner.actives(table), "G4_Si");
        final CaloDesigner.Structure[] st = {new CaloDesigner.Structure(CaloDesigner.CRYSTAL, pwo, pwo, 20 * pwo.x0, 0, 0,
            0), new CaloDesigner.Structure(CaloDesigner.UNIFORM, pb, sc, 2, 4, 0, 0),
            new CaloDesigner.Structure(CaloDesigner.UNIFORM, u, si, 1, 0.5, 0, 0)};
        double ratio = 1;
        final StringBuilder b = new StringBuilder();
        for (CaloDesigner.Structure s : st) {
            final int n = s.kind == CaloDesigner.CRYSTAL ? 1 : (int) Math.round(20 / s.xp);
            final CaloDesigner.Design d = new CaloDesigner.Design(s, n, 2000);
            final EmCascade.Run r = new EmCascade(CaloDesigner.slabs(d), 2000).run(EmCascade.ELECTRON, 5000, 150, 3);
            final double mc = EmCascade.Run.stats(r.back)[0] / 5000;
            final double model = 1 - CaloDesigner.score(s, n, 2000, 5000, false, 0, new CaloDesigner.Corrections(), null)
                .longitudinal;
            ratio = Math.max(ratio, Math.max(mc / model, model / mc));
            b.append(String.format(Locale.ROOT, "%s%s %.2f %% against %.2f %%", b.length() > 0 ? ", " : "", s.media(),
                100 * model, 100 * mc));
        }
        check(ratio < 1.6, "the fast model's leakage through 20 X0 at 5 GeV against the showers", b.toString());
    }

    private static CaloDesigner.Medium medium(List<CaloDesigner.Medium> list, String nist) {
        for (CaloDesigner.Medium m : list) {
            if (m.nist.equals(nist)) {
                return m;
            }
        }
        throw new IllegalStateException(nist + " is not in the catalog");
    }

    /* ---- the search -------------------------------------------------------------------------------------------------- */

    private void search() {
        // A known answer: CMS's asks give lead tungstate
        final CaloDesigner.Request cms = new CaloDesigner.Request();
        cms.particle = "e-";
        cms.energy = 50_000;
        cms.resolution = 0.006;
        cms.depth = 260;
        cms.simulate = false;
        final CaloDesigner.Result r = CaloDesigner.design(cms, null);
        final Set<String> media = new HashSet<>();
        for (CaloDesigner.Design d : r.picks) {
            media.add(d.s.media());
        }
        check(media.contains("PbWO4"), "CMS's asks (0.6 % at 50 GeV within 26 cm) find CMS's crystal",
            "the picks are of " + String.join(", ", media.stream().sorted().toList()));

        // The front: no design of it beaten by another on all three counts
        int beaten = 0;
        for (CaloDesigner.Design a : r.front) {
            for (CaloDesigner.Design b : r.front) {
                if (a != b && b.model.resolution <= a.model.resolution && b.model.depth <= a.model.depth
                    && b.model.mass <= a.model.mass && (b.model.resolution < a.model.resolution
                    || b.model.depth < a.model.depth || b.model.mass < a.model.mass)) {
                    beaten++;
                }
            }
        }
        // and every design that meets the asks beaten by, or within 2 % of, one on the front
        int uncovered = 0;
        for (double[] c : r.cloud) {
            boolean covered = false;
            for (CaloDesigner.Design f : r.front) {
                if (f.model.resolution <= c[1] * 1.0001 && f.model.depth <= c[0] * 1.02 + 1
                    && f.model.mass <= c[2] * 1.02) {
                    covered = true;
                    break;
                }
            }
            if (!covered) {
                uncovered++;
            }
        }
        check(beaten == 0 && uncovered == 0, "the Pareto front", String.format(Locale.ROOT,
            "%d designs on it, none beaten by another; %,d of %,d designs that meet the asks lie behind it",
            r.front.size(), r.cloud.size() - uncovered, r.cloud.size()));

        // The same asks, the same answer
        final CaloDesigner.Result again = CaloDesigner.design(cms, null);
        boolean same = again.front.size() == r.front.size();
        for (int i = 0; same && i < r.front.size(); i++) {
            same = r.front.get(i).code().equals(again.front.get(i).code());
        }
        check(same, "the same asks twice", same ? "the same front, design for design" : "the fronts differ");

        // An ask no design meets: it says what the others allow
        final CaloDesigner.Request hard = new CaloDesigner.Request();
        hard.energy = 100_000;
        hard.resolution = 0.001;
        hard.depth = 100;
        hard.simulate = false;
        final CaloDesigner.Result none = CaloDesigner.design(hard, null);
        final String why = String.join(" ", none.notes);
        check(!none.found() && why.contains("The best σ/E"), "0.1 % at 100 GeV within 10 cm, which no medium allows",
            none.found() ? "a design was returned" : why);

        // The designs as GDML, read back and weighed again
        Path folder = null;
        try {
            folder = Files.createTempDirectory("sphere-design");
            final List<Path> files = CaloDesigner.writeAll(r, folder);
            double dx = 0, dm = 0;
            int missed = 0, warnings = 0;
            for (int i = 0; i < files.size(); i++) {
                final CaloDesigner.Design d = r.picks.get(i);
                final Gdml.Result g = Gdml.read(files.get(i));
                warnings += g.warnings().size();
                final BeamPhysics.Report rep = BeamPhysics.analyze(g.geometry(), BeamPhysics.Beam.of(g.geometry()));
                if (!rep.hit()) {
                    missed++;
                    continue;
                }
                dx = Math.max(dx, Math.abs(rep.x0() / d.model.x0 - 1));
                dm = Math.max(dm, Math.abs(GoalSeek.detectorMass(g.geometry()) / Units.KILOGRAM / d.model.mass - 1));
            }
            check(missed == 0 && warnings == 0 && dx < 0.01 && dm < 0.02, "the designs written as GDML and read back",
                String.format(Locale.ROOT, "%d files; the beam meets %d; depth in X0 within %.2g %%, mass within %.2g %%"
                    + "%s", files.size(), files.size() - missed, 100 * dx, 100 * dm,
                    warnings > 0 ? ", " + warnings + " warnings" : ""));
        } catch (IOException | GeometryException e) {
            check(false, "the designs written as GDML and read back", e.getMessage());
        } finally {
            delete(folder);
        }

        // The loop: the showers judge what the model picks, and agree with it
        final CaloDesigner.Request q = new CaloDesigner.Request();
        q.energy = 10_000;
        q.resolution = 0.03;
        q.depth = 300;
        q.only.addAll(List.of("lead", "tungsten", "scintillator", "silicon"));
        q.picks = 4;
        q.rounds = 2;
        final CaloDesigner.Result loop = CaloDesigner.design(q, null);
        double sFar = 1, lFar = 1;
        int judged = 0;
        boolean met = true;
        for (CaloDesigner.Design d : loop.picks) {
            if (d.showers == null) {
                continue;
            }
            judged++;
            final double rs = d.showers.samplingRatio(), rl = d.showers.leakageRatio();
            if (!Double.isNaN(rs)) {
                sFar = Math.max(sFar, Math.max(rs, 1 / rs));
            }
            if (!Double.isNaN(rl)) {
                lFar = Math.max(lFar, Math.max(rl, 1 / rl));
            }
            met &= d.showers.containment >= q.containment - 3 * d.showers.containmentError - 0.005
                && d.model.resolution <= q.resolution + 1e-12;
        }
        check(judged == loop.picks.size() && judged > 0 && sFar < 1.15 && lFar < 2 && met,
            "the showers judge the designs the model picks",
            String.format(Locale.ROOT, "%d of %d picks simulated; sampling terms within %.0f %% of the model, leakage "
                + "within a factor %.2f; every pick meets the asks by the showers", judged, loop.picks.size(),
                100 * (sFar - 1), lFar));
    }

    private static void delete(Path folder) {
        if (folder == null) {
            return;
        }
        try (Stream<Path> s = Files.walk(folder)) {
            s.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                    // a file left in the temporary folder
                }
            });
        } catch (IOException ignored) {
            // nothing to clean
        }
    }
}
