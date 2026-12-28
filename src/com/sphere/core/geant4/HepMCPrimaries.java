package com.sphere.core.geant4;

import com.sphere.core.hepmc3.FourVector;
import com.sphere.core.hepmc3.GenEvent;
import com.sphere.core.hepmc3.GenParticle;
import com.sphere.core.hepmc3.GenVertex;
import com.sphere.core.hepmc3.Reader;
import com.sphere.core.hepmc3.ReaderAscii;
import com.sphere.core.hepmc3.ReaderRootTree;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

/**
 * The particles that leave the events of a HepMC3 file, as the Geant4 bridge takes its primaries: a line "E n" opens
 * each event, a line "P pdg px py pz E x y z t" gives each particle (MeV, mm, ns), from the vertex it was made at.
 * Geant4 then decays and transports them itself; the decays the generator already made stay made.
 */
public final class HepMCPrimaries {

    /** c in mm/ns. */
    private static final double C_MM_NS = 299.792458;

    /** What was written: the file, its events, their particles. */
    public record Written(Path file, int events, long particles) {
    }

    private HepMCPrimaries() {
    }

    /** The first events of a HepMC3 file (text, or a ROOT tree when its name ends in .root), at most max of them. */
    public static Written write(Path hepmc, int max, Path out) throws IOException {
        if (!Files.isRegularFile(hepmc)) {
            throw new IOException("no HepMC3 file " + hepmc);
        }
        final Reader r = hepmc.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".root")
            ? new ReaderRootTree(hepmc.toString()) : new ReaderAscii(hepmc);
        int events = 0;
        long particles = 0;
        try (BufferedWriter w = Files.newBufferedWriter(out, StandardCharsets.UTF_8)) {
            w.write("# primaries for the Geant4 bridge from " + hepmc.getFileName() + ": E event; P pdg px py pz E (MeV) "
                + "x y z (mm) t (ns)\n");
            while (events < max) {
                final GenEvent e = new GenEvent();
                if (!r.readEvent(e) || r.failed()) {
                    break;
                }
                final double toMeV = e.momentumUnit() == com.sphere.core.hepmc3.Units.MomentumUnit.GEV ? 1000 : 1;
                final double toMm = e.lengthUnit() == com.sphere.core.hepmc3.Units.LengthUnit.CM ? 10 : 1;
                w.write("E " + e.eventNumber() + "\n");
                for (GenParticle p : e.particles()) {
                    if (p.status() != 1) {
                        continue;
                    }
                    final FourVector m = p.momentum();
                    final GenVertex v = p.productionVertex();
                    final FourVector x = v == null ? null : v.position();
                    w.write(String.format(Locale.ROOT, "P %d %.10g %.10g %.10g %.10g %.10g %.10g %.10g %.10g%n", p.pid(),
                        m.px() * toMeV, m.py() * toMeV, m.pz() * toMeV, m.e() * toMeV,
                        x == null ? 0 : x.x() * toMm, x == null ? 0 : x.y() * toMm, x == null ? 0 : x.z() * toMm,
                        x == null ? 0 : x.t() * toMm / C_MM_NS));
                    particles++;
                }
                events++;
            }
        } finally {
            r.close();
        }
        if (events == 0) {
            throw new IOException("no event read from " + hepmc);
        }
        return new Written(out, events, particles);
    }
}
