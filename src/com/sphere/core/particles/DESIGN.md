# :particle — particle retrosynthesis and the selection-rule reasoner (work in progress)

Status (2026-12-19): only `Particle.java` is written. Nothing is registered yet, so Sphere builds and runs as before.

## The idea

A reasoner that knows the conservation laws and selection rules of every interaction and uses them three ways:

1. **Why a particle lives as long as it does** (`:particle why <name>`): every channel the absolute laws allow
   (Q, B, Le, Lμ, Lτ, energy), judged interaction by interaction — strong (flavor, isospin with Clebsch–Gordan
   zeros, G-parity, C, parity and L for two bodies, Bose symmetry, OZI), electromagnetic (multipoles E1/M1,
   Landau–Yang, C, ΔI ≤ 1), weak (one or two W vertices matched on the net quark numbers, CKM λ^n,
   ΔQ = ΔS, FCNC, helicity suppression, CP for K⁰S/K⁰L). The faster interactions that are closed are shown with
   the mass gap that closes them (Ω⁻: Ξ K̄ needs 136 MeV more) on a threshold ladder drawn in the Plots tab.
2. **How to make a particle** (`:particle make <name>`): retrosynthesis — the cheapest co-products that balance
   the ledger (A* over multisets, heuristic = mass per unit of each quantum number), thresholds in fixed target
   or collider, secondary beams (K⁻ for the Ω⁻) with the primary energy they need, decay routes (ν beams).
3. **What an event did not show** (`:particle missing`, `:particle event`): the deficit of the ledger and the
   missing four-momentum name the invisible particles (net neutrino flavors, pairs from the missing mass);
   checked on the 21 hadron-level events of the HepMC3 test inputs (inputIO6, inputMass, inputMultipleCopies2,
   inputSherpa140Crash, read through `com.sphere.core.hepmc3.validation.References`).

## Files still to write (package com.sphere.core.particles)

- `ParticleCatalog` — ~150 particles + generated antiparticles (PDG 2024 masses, widths/lifetimes, I^G(J^PC),
  net quark content from which Q, B, S, C, B', T and I3 are derived; main decay modes with fractions).
- `SelectionRules` (+ `QuarkFlow`) — the reasoner; `Kinematics` — p*, thresholds, Dalitz area, secondary-beam energy.
- `DecayOracle`, `Retrosynthesis`, `InvisibleContent`, `ParticleValidation`, `ParticlePictures`.
- `core/commands/ParticleCommands` registered in `CommandDefinitions` after `GolemCommands.register()`.

## `:particle validate` must reproduce

Antiproton threshold T = 6 m_p = 5.63 GeV (Bevatron 1955); K⁻ p → Ω⁻ K⁺ K⁰ as the cheapest Ω⁻ route (BNL 1964,
threshold 3.14 GeV/c); π⁻ p → Λ K⁰ (associated production); e⁺e⁻ → Λc⁺ Λ̄c⁻ at √s ≥ 4.573 GeV; J/ψ formed in
e⁺e⁻ but not ηc (ηc formed in p p̄); p → e⁺π⁰ forbidden; Σ⁰ → Λγ M1; Σ⁺ → n e⁺ν violates ΔQ = ΔS; Ξ⁻ → n π⁻
ΔS = 2; ρ⁰ → π⁰π⁰ forbidden; ω → π⁺π⁻ and η → 3π violate G-parity; J/ψ → γγ and Z → γγ forbidden; J/ψ → 3π
OZI-suppressed; D⁰ → K⁻π⁺ / π⁺π⁻ / K⁺π⁻ = CF / SCS / DCS; K⁺ → π⁺νν̄ and K⁰L → μ⁺μ⁻ FCNC; K⁰L → π⁺π⁻
CP-violating; Δ⁺ → pπ⁰ : nπ⁺ = 2 : 1; lifetime class of every catalog particle; first-principles τ_μ, τ_τ, τ_π,
Γ(π⁰→γγ), τ_n, Γ_W, N_ν, Γ_t.
