package com.sphere.core.particles;

import com.sphere.core.geant4.BeamPhysics;

import java.util.HashMap;
import java.util.Map;

/**
 * The particles by the names Geant4 gives them, which its gun and its macros take: kaon-, anti_proton, kaon0L where the
 * catalog of :particle has K-, pbar, K_L0. Those that live too short for Geant4 to track have none here.
 */
public final class Geant4Names {

    private static final Map<Integer, String> BY_PDG = new HashMap<>();
    private static final Map<String, Integer> BY_NAME = new HashMap<>();

    static {
        final Object[][] names = {
            {11, "e-", "e+"}, {13, "mu-", "mu+"}, {15, "tau-", "tau+"},
            {12, "nu_e", "anti_nu_e"}, {14, "nu_mu", "anti_nu_mu"}, {16, "nu_tau", "anti_nu_tau"},
            {211, "pi+", "pi-"}, {321, "kaon+", "kaon-"}, {311, "kaon0", "anti_kaon0"},
            {411, "D+", "D-"}, {421, "D0", "anti_D0"}, {431, "Ds+", "Ds-"},
            {521, "B+", "B-"}, {511, "B0", "anti_B0"}, {531, "Bs0", "anti_Bs0"}, {541, "Bc+", "Bc-"},
            {2212, "proton", "anti_proton"}, {2112, "neutron", "anti_neutron"}, {3122, "lambda", "anti_lambda"},
            {3222, "sigma+", "anti_sigma+"}, {3212, "sigma0", "anti_sigma0"}, {3112, "sigma-", "anti_sigma-"},
            {3322, "xi0", "anti_xi0"}, {3312, "xi-", "anti_xi-"}, {3334, "omega-", "anti_omega-"},
            {4122, "lambda_c+", "anti_lambda_c+"}, {4232, "xi_c+", "anti_xi_c+"}, {4132, "xi_c0", "anti_xi_c0"},
            {4332, "omega_c0", "anti_omega_c0"}, {5122, "lambda_b", "anti_lambda_b"}, {5232, "xi_b0", "anti_xi_b0"},
            {5132, "xi_b-", "anti_xi_b-"}, {5332, "omega_b-", "anti_omega_b-"},
            {22, "gamma"}, {111, "pi0"}, {221, "eta"}, {331, "eta_prime"}, {130, "kaon0L"}, {310, "kaon0S"},
            {443, "J/psi"}, {553, "Upsilon"}};
        for (Object[] n : names) {
            final int pdg = (Integer) n[0];
            BY_PDG.put(pdg, (String) n[1]);
            BY_NAME.put((String) n[1], pdg);
            if (n.length > 2) {
                BY_PDG.put(-pdg, (String) n[2]);
                BY_NAME.put((String) n[2], -pdg);
            }
        }
    }

    private Geant4Names() {
    }

    /** What Geant4 calls a particle; null for one its gun cannot shoot. */
    public static String of(Particle p) {
        return p == null ? null : BY_PDG.get(p.pdg());
    }

    /**
     * The particle of Geant4's name, of the catalog's, or of a common one (electron, photon, muon). An
     * IllegalArgumentException says what is close to it otherwise.
     */
    public static Particle find(String name) {
        final String s = name == null ? "" : name.strip();
        final Integer pdg = BY_NAME.get(s);
        final Particle exact = pdg == null ? ParticleCatalog.lookup(s) : ParticleCatalog.byPdg(pdg);
        if (exact != null) {
            return exact;
        }
        final BeamPhysics.Particle common = BeamPhysics.Particle.of(s);
        if (common == BeamPhysics.Particle.GEANTINO) {
            throw new IllegalArgumentException("A geantino goes through everything untouched: choose a particle.");
        }
        final Integer beam = common == null ? null : BY_NAME.get(common.g4Name);
        return beam != null ? ParticleCatalog.byPdg(beam) : ParticleCatalog.find(s);
    }
}
