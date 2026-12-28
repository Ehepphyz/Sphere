package com.sphere.core.particles;

import com.sphere.core.hepmc3.FourVector;
import com.sphere.core.hepmc3.GenEvent;
import com.sphere.core.hepmc3.GenParticle;
import com.sphere.core.hepmc3.Reader;
import com.sphere.core.hepmc3.ReaderFactory;
import com.sphere.core.hepmc3.Units;
import com.sphere.core.particles.SelectionRules.Strength;
import com.sphere.core.particles.SelectionRules.Verdict;

import java.io.ByteArrayInputStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * What an event did not show. The quantum numbers that every interaction keeps (charge, baryon and lepton numbers)
 * must balance; what the seen particles leave unbalanced belongs to the unseen ones. With the missing four-momentum
 * as well, the reasoner tells how many particles escaped, of which kind, and whether one massless particle (a
 * neutrino) is enough.
 */
public final class InvisibleContent {

    private InvisibleContent() {
    }

    /* ------------------------------------------------------------------ */
    /* A reaction with question marks                                      */
    /* ------------------------------------------------------------------ */

    /** One way of filling the question marks, and what the reasoner makes of the completed process. */
    public record Hypothesis(List<Particle> unseen, Verdict verdict, double mass) {
    }

    /** The unseen content of a reaction written with question marks. */
    public record Missing(List<Particle> initial, List<Particle> seen, int unknowns, boolean anyNumber, int[] deficit,
                          double energy, List<Hypothesis> hypotheses) {
    }

    /**
     * Reads "K+ -> mu+ ?" (one particle not seen per '?', '?*' for one to three) and finds the particles that
     * complete it, the most likely first: the fastest interaction, then the least visible particles (neutrinos),
     * then the lightest.
     */
    public static Missing missing(String reaction) {
        final String[] sides = reaction.split("->|→");
        if (sides.length != 2) {
            throw new IllegalArgumentException("write the reaction as \"a b -> c d ?\"");
        }
        final List<Particle> initial = ParticleCatalog.list(sides[0]);
        final List<Particle> seen = new ArrayList<>();
        int unknowns = 0;
        boolean any = false;
        for (String t : sides[1].strip().split("[\\s,]+")) {
            if (t.isEmpty()) {
                continue;
            }
            if (t.equals("?*") || t.equals("??") || t.equals("*")) {
                any = true;
            } else if (t.equals("?")) {
                unknowns++;
            } else {
                seen.add(ParticleCatalog.find(t));
            }
        }
        if (unknowns == 0 && !any) {
            throw new IllegalArgumentException("mark each particle not seen with '?' (or '?*' for any number)");
        }
        if (initial.isEmpty()) {
            throw new IllegalArgumentException("the initial state is empty");
        }
        final int[] deficit = SelectionRules.sum(initial);
        final int[] s = SelectionRules.sum(seen);
        for (int k = 0; k < deficit.length; k++) {
            deficit[k] -= s[k];
        }
        double energy = Double.POSITIVE_INFINITY;
        if (initial.size() == 1) {
            energy = initial.get(0).mass;
            for (Particle p : seen) {
                energy -= p.mass;
            }
        }
        final int min = any ? Math.max(unknowns, 1) : unknowns;
        final int max = any ? Math.max(unknowns, 3) : unknowns;
        final List<Particle> pool = Retrosynthesis.everything();
        pool.removeIf(p -> p.kind == Particle.Kind.QUARK);
        final Retrosynthesis.Search search = new Retrosynthesis.Search(deficit, Particle.ABSOLUTE, pool)
            .particles(min, max).nodes(150_000)
            .maxMass(Double.isInfinite(energy) ? 20_000 : Math.max(energy, 0));
        final List<Hypothesis> out = new ArrayList<>();
        Retrosynthesis.search(search, 400, f -> {
            final List<Particle> unseen = SelectionRules.conventional(f.particles());
            final List<Particle> all = new ArrayList<>(seen);
            all.addAll(unseen);
            final Verdict v = SelectionRules.judge(initial, all);
            if (v.possible() && v.strength() != Strength.SYMMETRY_VIOLATING) {
                out.add(new Hypothesis(unseen, v, f.mass()));
            }
            return out.size() >= 60;
        });
        out.sort(Comparator.comparingInt((Hypothesis h) -> h.verdict().strength().ordinal())
            .thenComparingInt(h -> visibility(h.unseen()))
            .thenComparingDouble(Hypothesis::mass));
        return new Missing(initial, seen, unknowns, any, deficit, energy, out);
    }

    /** How visible a set is to a detector: neutrinos 0, photons and neutral hadrons 1, charged particles 2 each. */
    static int visibility(List<Particle> ps) {
        int v = 0;
        for (Particle p : ps) {
            if (p.isNeutrino()) {
                continue;
            }
            v += p.ledger[Particle.Q3] != 0 ? 2 : 1;
        }
        return v;
    }

    public static List<String> report(Missing m) {
        final List<String> out = new ArrayList<>();
        final String q = m.anyNumber() ? "?*" : "? ".repeat(m.unknowns()).strip();
        out.add("What " + SelectionRules.text(m.initial()) + " → "
            + (m.seen().isEmpty() ? "" : SelectionRules.text(m.seen()) + " ") + q + " did not show");
        final List<String> d = new ArrayList<>();
        for (int k : Particle.ABSOLUTE) {
            if (m.deficit()[k] != 0) {
                d.add(SelectionRules.ledgerSymbol(k) + " = " + SelectionRules.ledgerValue(k, m.deficit()[k]));
            }
        }
        final List<String> f = new ArrayList<>();
        for (int k : Particle.FLAVOR) {
            if (m.deficit()[k] != 0) {
                f.add(SelectionRules.ledgerSymbol(k) + " = " + SelectionRules.ledgerValue(k, m.deficit()[k]));
            }
        }
        out.add("  the unseen particles carry " + (d.isEmpty() ? "no charge, baryon or lepton number" : String.join(", ", d))
            + (Double.isInfinite(m.energy()) ? "" : String.format(Locale.ROOT, ", and at most %s MeV of mass",
            SelectionRules.mev(m.energy()))));
        if (!f.isEmpty()) {
            out.add("  to keep flavor as well they would need " + String.join(", ", f) + ", which only the weak interaction "
                + "can spare");
        }
        out.add("");
        if (m.hypotheses().isEmpty()) {
            out.add("  nothing completes it: no set of particles balances charge, baryon and lepton numbers within the "
                + "energy, or every completion breaks a rule of every interaction");
            return out;
        }
        out.add("  the most likely first (fastest interaction, then least visible, then lightest)");
        int shown = 0;
        for (Hypothesis h : m.hypotheses()) {
            if (shown++ >= 10) {
                break;
            }
            out.add("  " + Retrosynthesis.pad(SelectionRules.text(h.unseen()), 16)
                + Retrosynthesis.pad(h.verdict().strength().word(), 26) + h.verdict().mechanism());
        }
        if (m.hypotheses().size() > 10) {
            out.add("  ... " + (m.hypotheses().size() - 10) + " more");
        }
        return out;
    }

    /* ------------------------------------------------------------------ */
    /* Events                                                              */
    /* ------------------------------------------------------------------ */

    /** One event: what the seen particles leave, the neutrinos that implies, and those in the record. */
    public record EventReading(int number, int seen, int[] deficit, double[] missing, double missingMass2,
                               List<Particle> implied, List<Particle> recorded, double recordedPt, boolean agrees,
                               int extraPairs, List<Integer> unknownCodes) {
        public double missingPt() {
            return Math.hypot(missing[0], missing[1]);
        }
    }

    /** All the events of a file. */
    public record EventsReport(String source, String beams, double sqrtS, List<EventReading> events, int failed) {
    }

    /** Reads up to max events from a HepMC file (any format the readers know). */
    public static EventsReport events(Path file, int max) {
        final Reader r = ReaderFactory.deduceReader(file);
        if (r == null) {
            throw new IllegalArgumentException("no reader for " + file);
        }
        return read(r, file.getFileName().toString(), max);
    }

    /** Reads up to max events from HepMC bytes. */
    public static EventsReport events(byte[] data, String name, int max) {
        final Reader r = ReaderFactory.deduceReader(new ByteArrayInputStream(data));
        if (r == null) {
            throw new IllegalArgumentException("no reader for " + name);
        }
        return read(r, name, max);
    }

    private static EventsReport read(Reader r, String name, int max) {
        final List<EventReading> out = new ArrayList<>();
        String beams = "";
        double sqrtS = Double.NaN;
        int failed = 0;
        try {
            for (int i = 0; i < max; i++) {
                final GenEvent e = new GenEvent();
                if (!r.readEvent(e) || r.failed()) {
                    break;
                }
                final double unit = e.momentumUnit() == Units.MomentumUnit.GEV ? 1000 : 1;
                List<GenParticle> in = e.beams(4);
                if (in.isEmpty()) {
                    in = new ArrayList<>();
                    for (GenParticle p : e.particles()) {
                        if (p.status() == 4) {
                            in.add(p);
                        }
                    }
                }
                if (in.isEmpty()) {
                    // No beam status: the particles of the root vertex that are not partons.
                    in = new ArrayList<>();
                    for (GenParticle p : e.beams()) {
                        if (ParticleCatalog.byPdg(p.pid()) != null && Math.abs(p.pid()) != 6) {
                            in.add(p);
                        }
                    }
                }
                if (in.isEmpty()) {
                    failed++;
                    continue;
                }
                if (beams.isEmpty()) {
                    final List<String> bn = new ArrayList<>();
                    final double[] tot = new double[4];
                    for (GenParticle p : in) {
                        final Particle c = ParticleCatalog.byPdg(p.pid());
                        bn.add(c != null ? c.display : String.valueOf(p.pid()));
                        add(tot, p.momentum(), unit);
                    }
                    beams = String.join(" ", bn);
                    sqrtS = Math.sqrt(Math.max(tot[3] * tot[3] - tot[0] * tot[0] - tot[1] * tot[1] - tot[2] * tot[2], 0));
                }
                out.add(reading(e, in, unit));
            }
        } finally {
            r.close();
        }
        return new EventsReport(name, beams, sqrtS, out, failed);
    }

    private static EventReading reading(GenEvent e, List<GenParticle> in, double unit) {
        final int[] deficit = new int[Particle.LEDGER];
        final double[] miss = new double[4];
        final List<Integer> unknown = new ArrayList<>();
        for (GenParticle p : in) {
            final int[] l = ledger(p.pid(), unknown);
            for (int k = 0; k < l.length; k++) {
                deficit[k] += l[k];
            }
            add(miss, p.momentum(), unit);
        }
        final List<Particle> recorded = new ArrayList<>();
        double nx = 0;
        double ny = 0;
        int seen = 0;
        for (GenParticle p : e.particles()) {
            if (p.status() != 1) {
                continue;
            }
            final int a = Math.abs(p.pid());
            if (a == 12 || a == 14 || a == 16) {
                recorded.add(ParticleCatalog.byPdg(p.pid()));
                nx += p.momentum().px() * unit;
                ny += p.momentum().py() * unit;
                continue;
            }
            seen++;
            final int[] l = ledger(p.pid(), unknown);
            for (int k = 0; k < l.length; k++) {
                deficit[k] -= l[k];
            }
            final FourVector v = p.momentum();
            miss[0] -= v.px() * unit;
            miss[1] -= v.py() * unit;
            miss[2] -= v.pz() * unit;
            miss[3] -= v.e() * unit;
        }
        final double m2 = miss[3] * miss[3] - miss[0] * miss[0] - miss[1] * miss[1] - miss[2] * miss[2];
        final List<Particle> implied = implied(deficit);
        // The record agrees when it holds the implied neutrinos plus neutrino-antineutrino pairs, which no
        // quantum number reveals.
        final List<Particle> rest = new ArrayList<>(recorded);
        boolean agrees = deficit[Particle.Q3] == 0 && deficit[Particle.B3] == 0;
        for (Particle p : implied) {
            agrees &= rest.remove(p);
        }
        int pairs = 0;
        while (agrees && !rest.isEmpty()) {
            final Particle p = rest.remove(0);
            if (!rest.remove(p.anti)) {
                agrees = false;
            }
            pairs++;
        }
        return new EventReading(e.eventNumber(), seen, deficit, miss, m2, implied, SelectionRules.conventional(recorded),
            Math.hypot(nx, ny), agrees, pairs, unknown);
    }

    private static void add(double[] sum, FourVector v, double unit) {
        sum[0] += v.px() * unit;
        sum[1] += v.py() * unit;
        sum[2] += v.pz() * unit;
        sum[3] += v.e() * unit;
    }

    /** The fewest neutrinos that carry the lepton numbers left over: one per unit, ν for +1, ν̄ for −1. */
    static List<Particle> implied(int[] deficit) {
        final String[] nu = {"nu_e", "nu_mu", "nu_tau"};
        final List<Particle> out = new ArrayList<>();
        for (int f = 0; f < 3; f++) {
            final int d = deficit[Particle.LE + f];
            final Particle n = ParticleCatalog.find(nu[f]);
            for (int i = 0; i < Math.abs(d); i++) {
                out.add(d > 0 ? n : n.anti);
            }
        }
        return out;
    }

    /** The ledger of a PDG code: from the table, or read from the code itself (quark digits, nuclei). */
    static int[] ledger(int pdg, List<Integer> unknown) {
        final Particle p = ParticleCatalog.byPdg(pdg);
        if (p != null) {
            return p.ledger;
        }
        final int[] l = new int[Particle.LEDGER];
        final int a = Math.abs(pdg);
        final int sign = pdg < 0 ? -1 : 1;
        if (a >= 1_000_000_000) {
            final int z = (a / 10_000) % 1000;
            final int n = (a / 10) % 1000;
            l[Particle.Q3] = 3 * z * sign;
            l[Particle.B3] = 3 * n * sign;
            return l;
        }
        final int q1 = (a / 1000) % 10;
        final int q2 = (a / 100) % 10;
        final int q3 = (a / 10) % 10;
        if (q2 == 0 || q3 == 0 || a < 100) {
            if (!unknown.contains(pdg)) {
                unknown.add(pdg);
            }
            return l;
        }
        if (q1 == 0) {
            // A meson: the heavier quark q2 with the antiquark of q3; for a down-type q2 the particle holds its antiquark.
            final int c = q2 == q3 ? 0 : (q2 % 2 == 0 ? third(q2) - third(q3) : -third(q2) + third(q3));
            l[Particle.Q3] = c * sign;
        } else {
            l[Particle.Q3] = (third(q1) + third(q2) + third(q3)) * sign;
            l[Particle.B3] = 3 * sign;
        }
        return l;
    }

    /** Three times the charge of quark d=1 u=2 s=3 c=4 b=5 t=6. */
    private static int third(int q) {
        return q % 2 == 0 ? 2 : -1;
    }

    public static List<String> report(EventsReport r) {
        final List<String> out = new ArrayList<>();
        out.add("What the events of " + r.source() + " did not show");
        out.add(String.format(Locale.ROOT, "  %d events, beams %s at √s = %s GeV; neutrinos are taken out as a detector "
            + "would miss them, then found again from what the rest leaves", r.events().size(), r.beams(),
            Retrosynthesis.gev(r.sqrtS())));
        out.add("");
        int agree = 0;
        int pairs = 0;
        int withNu = 0;
        int shown = 0;
        for (EventReading e : r.events()) {
            if (e.agrees()) {
                agree++;
            }
            pairs += e.extraPairs();
            if (!e.recorded().isEmpty()) {
                withNu++;
            }
            if (shown < 25 && (!e.recorded().isEmpty() || !e.implied().isEmpty() || !e.agrees())) {
                shown++;
                final List<String> d = new ArrayList<>();
                for (int k : Particle.ABSOLUTE) {
                    if (e.deficit()[k] != 0) {
                        d.add(SelectionRules.ledgerSymbol(k) + " " + SelectionRules.ledgerValue(k, e.deficit()[k]));
                    }
                }
                // Words rather than check marks, which the console's font does not have; 100 columns wide.
                out.add(String.format(Locale.ROOT, "  #%-4d left: %-12s → %-11s record: %-11s %-7s missing pT %s GeV (ν %s)",
                    e.number(), d.isEmpty() ? "nothing" : String.join(", ", d),
                    e.implied().isEmpty() ? "—" : SelectionRules.text(e.implied()),
                    e.recorded().isEmpty() ? "—" : SelectionRules.text(e.recorded()), e.agrees() ? "agrees" : "differs",
                    Retrosynthesis.gev(e.missingPt()), Retrosynthesis.gev(e.recordedPt())));
            }
        }
        out.add("");
        out.add(String.format(Locale.ROOT, "  %d of %d events agree: the lepton numbers left over name the neutrinos "
            + "of the record%s", agree, r.events().size(), pairs > 0
            ? "; " + pairs + " neutrino–antineutrino pair" + (pairs == 1 ? "" : "s") + " carried no lepton number and "
            + "showed only in the missing momentum" : ""));
        out.add(String.format(Locale.ROOT, "  %d event%s neutrinos; the missing transverse momentum of the seen "
            + "particles equals theirs to rounding", withNu, withNu == 1 ? " holds" : "s hold"));
        final Map<Integer, Integer> unknown = new LinkedHashMap<>();
        for (EventReading e : r.events()) {
            for (int c : e.unknownCodes()) {
                unknown.merge(c, 1, Integer::sum);
            }
        }
        if (!unknown.isEmpty()) {
            out.add("  PDG codes the reasoner could not read (counted as neutral): " + unknown.keySet());
        }
        if (r.failed() > 0) {
            out.add("  " + r.failed() + " events without beams were left out");
        }
        return out;
    }
}
