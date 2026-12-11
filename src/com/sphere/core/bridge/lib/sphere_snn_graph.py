"""sphere_snn_graph.py - the Sphere Neural Network drawn: a graph of cells and arrows, written as a program in C++,
Python or Julia and run where its modules are.

A cell is a module of the machine at work (ROOT, Geant4, LHAPDF, HepMC3, Pythia8, FastJet...) or code of one's own.
Its shape says what it does in the program, and so where its code goes:

   hexagon        prepare    once, before the events: a PDF set, a parameter, a geometry
   stadium        source     starts every event: an event generator, a particle gun
   rectangle      process    a computation on each event: jets, a selection, a quantity
   double bars    module     a library's own process on each event: a Geant4 simulation
   diamond        decision   if / else if / else, on each event
   parallelogram  output     shown as the events go: printed values
   cylinder       store      written as the events go: a HepMC3 file, a ROOT tree
   document       result     gathered over the events, written at the end: a histogram, statistics
   octagon        stop       the event goes no further

An arrow's color says what it does:

   gray    data          a value from an output to an input
   yellow  if/elif/else  from a decision: the cells it points to run on that branch only
   orange  for each      from a collection: the cell runs once per element
   green   then          the order alone
   red     on error      the cell it points to runs when the one it leaves fails, and the events go on

One graph, three programs. A module a language cannot reach is reached anyway: Geant4 from Python through a C++ library
built from the cell (ctypes), Pythia8, LHAPDF, HepMC3 and Geant4 from Julia through Sphere's gateway, in the Python of
WSL that holds them. Every run writes what its result cells hold, the same way in every language, so that the three
programs can be held to each other bin for bin.

    python sphere_snn.py graph catalog                      the cells, the arrows, the shapes, the modules of this side
    python sphere_snn.py graph example jets|calorimeter F   a graph to start from
    python sphere_snn.py graph generate F --lang cpp        the program, its line map and the libraries chosen
    python sphere_snn.py graph run F --lang python          generated, built, run; errors brought back to their cells
    python sphere_snn.py graph compare F                    the runs of every language, held to each other
"""

import ast
import copy
import difflib
import hashlib
import json
import math
import os
import re
import subprocess
import sys
import time

HERE = os.path.dirname(os.path.abspath(__file__))
if HERE not in sys.path:
    sys.path.insert(0, HERE)
import sphere_snn as snn  # noqa: E402

FORMAT = "sphere-snn-graph"
LANGUAGES = ("cpp", "python", "julia")
EXTENSION = {"cpp": ".cpp", "python": ".py", "julia": ".jl"}
MARK = "SNNGRAPH "


class GraphError(Exception):
    """What makes a graph not a program, said for the cell or the arrow it concerns."""

    def __init__(self, message, cell=None, wire=None):
        Exception.__init__(self, message)
        self.cell = cell
        self.wire = wire


# ======================================================================================================================
# The visual language: types, arrows, shapes
# ======================================================================================================================

TYPES = {
    "number": {"color": "#2F6DB5", "doc": "a number, NaN when it is not there"},
    "numbers": {"color": "#1F4E8C", "element": "number", "doc": "numbers, as many as the event gives"},
    "particles": {"color": "#C8571B", "element": "particle", "doc": "four-momenta with their PDG code and charge"},
    "jets": {"color": "#B78A0C", "element": "jet", "doc": "jets, the hardest first"},
    "particle": {"color": "#E08A3C", "doc": "one particle"},
    "jet": {"color": "#D9A93A", "doc": "one jet"},
    "pdf": {"color": "#7A4BA6", "doc": "an LHAPDF parton density set"},
    "values": {"color": "#2F6DB5", "doc": "a number, or numbers (each is filled)", "accepts": ["number", "numbers"]},
    "collection": {"color": "#8A6D3B", "doc": "particles, jets or numbers", "accepts": ["particles", "jets", "numbers"]},
    "element": {"color": "#E08A3C", "doc": "one particle or jet", "accepts": ["particle", "jet"]},
}
LAYOUT_ALIKE = {"particles": "rows", "jets": "rows", "particle": "row", "jet": "row"}

FUNCTIONS = {
    "data": {"color": "#59626E", "title": "data", "doc": "a value from an output to an input"},
    "if": {"color": "#F2C200", "title": "if", "doc": "from a decision: the cells it points to run when its condition holds"},
    "elif": {"color": "#F2C200", "title": "else if", "doc": "from a decision: run when the branches before fail and its condition holds"},
    "else": {"color": "#F2C200", "title": "else", "doc": "from a decision: run when no branch before held"},
    "foreach": {"color": "#F07F1A", "title": "for each", "doc": "from a collection: the cell runs once per element"},
    "then": {"color": "#2E9E44", "title": "then", "doc": "the order alone: the cell runs after the one it leaves"},
    "onerror": {"color": "#D93636", "title": "on error", "doc": "the cell runs when the one it leaves fails, and the events go on"},
}

ROLES = {
    "prepare": {"shape": "hexagon", "title": "Prepare", "doc": "once, before the events"},
    "source": {"shape": "stadium", "title": "Source", "doc": "starts every event"},
    "process": {"shape": "rectangle", "title": "Process", "doc": "a computation on each event"},
    "module": {"shape": "doublebar", "title": "Module", "doc": "a library's own process on each event"},
    "decision": {"shape": "diamond", "title": "Decision", "doc": "if / else if / else on each event"},
    "output": {"shape": "parallelogram", "title": "Output", "doc": "shown as the events go"},
    "store": {"shape": "cylinder", "title": "Store", "doc": "written as the events go"},
    "result": {"shape": "document", "title": "Result", "doc": "gathered over the events, written at the end"},
    "stop": {"shape": "octagon", "title": "Stop", "doc": "the event goes no further"},
}

# ======================================================================================================================
# The cells
# ======================================================================================================================

G4_INCLUDES = ["G4RunManagerFactory.hh", "G4RunManager.hh", "G4VUserDetectorConstruction.hh",
               "G4VUserPrimaryGeneratorAction.hh", "G4UserSteppingAction.hh", "G4NistManager.hh", "G4Box.hh", "G4Sphere.hh",
               "G4LogicalVolume.hh", "G4PVPlacement.hh", "G4PrimaryVertex.hh", "G4PrimaryParticle.hh", "G4Event.hh",
               "G4Step.hh", "G4PhysListFactory.hh", "G4VModularPhysicsList.hh", "G4UImanager.hh", "G4SystemOfUnits.hh",
               "G4UIsession.hh", "Randomize.hh"]

G4_CALORIMETER = r"""
#ifndef SPHERE_G4_${id}
#define SPHERE_G4_${id}
namespace sphere_${id} {
// Geant4's chatter kept out of the program's output; its warnings and errors still said.
class Quiet : public G4UIsession {
public:
   G4int ReceiveG4cout(const G4String &) override { return 0; }
   G4int ReceiveG4cerr(const G4String &said) override { std::cerr << said; return 0; }
};
struct State {
   double edep = 0;
   G4LogicalVolume *calorimeter = nullptr;
   std::vector<double> primaries; // px py pz e pid charge, per particle
   G4RunManager *run = nullptr;
};
inline State &state() { static State s; return s; }
class Geometry : public G4VUserDetectorConstruction {
public:
   G4VPhysicalVolume *Construct() override {
      G4NistManager *nist = G4NistManager::Instance();
      G4Material *vacuum = nist->FindOrBuildMaterial("G4_Galactic");
      G4Material *absorber = nist->FindOrBuildMaterial(${p:material});
      if (!absorber) throw std::runtime_error(std::string("Geant4 knows no material ") + ${p:material});
      const double r = ${p:radius} * cm, d = ${p:depth} * cm;
      auto *world = new G4LogicalVolume(new G4Box("world", 1.2 * (r + d), 1.2 * (r + d), 1.2 * (r + d)), vacuum, "world");
      state().calorimeter = new G4LogicalVolume(new G4Sphere("calorimeter", r, r + d, 0, CLHEP::twopi, 0, CLHEP::pi),
                                                absorber, "calorimeter");
      auto *placed = new G4PVPlacement(nullptr, G4ThreeVector(), world, "world", nullptr, false, 0);
      new G4PVPlacement(nullptr, G4ThreeVector(), state().calorimeter, "calorimeter", world, false, 0);
      return placed;
   }
};
class Primaries : public G4VUserPrimaryGeneratorAction {
public:
   void GeneratePrimaries(G4Event *event) override {
      auto *vertex = new G4PrimaryVertex(0, 0, 0, 0);
      const std::vector<double> &p = state().primaries;
      for (size_t i = 0; i + 5 < p.size(); i += 6)
         vertex->SetPrimary(new G4PrimaryParticle(int(p[i + 4]), p[i] * GeV, p[i + 1] * GeV, p[i + 2] * GeV));
      event->AddPrimaryVertex(vertex);
   }
};
class Stepping : public G4UserSteppingAction {
public:
   void UserSteppingAction(const G4Step *step) override {
      if (step->GetPreStepPoint()->GetTouchableHandle()->GetVolume()->GetLogicalVolume() == state().calorimeter)
         state().edep += step->GetTotalEnergyDeposit();
   }
};
inline void setup(long seed) {
   G4UImanager::GetUIpointer()->SetCoutDestination(new Quiet);
   G4Random::setTheSeed(seed);
   State &s = state();
   s.run = G4RunManagerFactory::CreateRunManager(G4RunManagerType::Serial);
   s.run->SetUserInitialization(new Geometry);
   G4PhysListFactory factory;
   G4VModularPhysicsList *physics = factory.GetReferencePhysList(${p:physics});
   if (!physics) throw std::runtime_error(std::string("Geant4 has no physics list ") + ${p:physics});
   physics->SetDefaultCutValue(${p:cut} * mm);
   s.run->SetUserInitialization(physics);
   s.run->SetUserAction(new Primaries);
   s.run->SetUserAction(new Stepping);
   for (const char *quiet : {"/control/verbose 0", "/run/verbose 0", "/event/verbose 0", "/tracking/verbose 0"})
      G4UImanager::GetUIpointer()->ApplyCommand(quiet);
   s.run->Initialize();
}
inline double event(const double *rows, int n) {
   State &s = state();
   s.primaries.assign(rows, rows + 6 * n);
   s.edep = 0;
   if (n > 0) s.run->BeamOn(1);
   return s.edep / GeV;
}
} // namespace sphere_${id}
#endif
"""

G4_ISLAND_API = r"""
extern "C" {
void sphere_${id}_setup(long seed) { sphere_${id}::setup(seed); }
double sphere_${id}_event(const double *rows, int n) { return sphere_${id}::event(rows, n); }
}
"""

KINDS = [
    # ---------------------------------------------------------------- Sphere: the language's own cells
    {"kind": "param", "title": "Parameter", "module": "sphere", "family": "Flow", "role": "prepare",
     "doc": "a number chosen once, for the cells that read it",
     "outputs": [{"name": "value", "type": "number"}],
     "params": [{"name": "value", "type": "number", "default": 1.0}],
     "code": {"cpp": {"setup": "${out:value} = ${p:value};"}, "python": {"setup": "${out:value} = ${p:value}"},
              "julia": {"setup": "${out:value} = ${p:value}"}}},
    {"kind": "flow.expr", "title": "Expression", "module": "sphere", "family": "Flow", "role": "process",
     "doc": "a number computed from a, b, c and d: + - * /, comparisons, && || !, abs sqrt exp log pow min max hypot ...",
     "inputs": [{"name": n, "type": "number", "optional": True} for n in "abcd"],
     "outputs": [{"name": "value", "type": "number"}],
     "params": [{"name": "expression", "type": "expression", "default": "a"}],
     "code": {"cpp": {"event": "${out:value} = ${expr:expression};"}, "python": {"event": "${out:value} = ${expr:expression}"},
              "julia": {"event": "${out:value} = ${expr:expression}"}}},
    {"kind": "flow.decision", "title": "Decision", "module": "sphere", "family": "Flow", "role": "decision",
     "doc": "if / else if / else: each yellow arrow it sends carries a condition on a, b, c and d (the last may be 'else')",
     "inputs": [{"name": n, "type": "number", "optional": True} for n in "abcd"],
     "code": {"cpp": {}, "python": {}, "julia": {}}},
    {"kind": "flow.skip", "title": "Skip event", "module": "sphere", "family": "Flow", "role": "stop",
     "doc": "the event goes no further: the cells after it do not run for it",
     "code": {"cpp": {"event": "throw SphereSkip();"}, "python": {"event": "raise SphereSkip()"},
              "julia": {"event": "throw(SphereSkip())"}}},
    {"kind": "source.gun", "title": "Particle gun", "module": "sphere", "family": "Sources", "role": "source",
     "doc": "one particle per event along z (a cone of half-angle theta around it), its momentum spread uniformly",
     "outputs": [{"name": "particles", "type": "particles"}],
     "params": [{"name": "pid", "type": "integer", "default": 11, "doc": "PDG code"},
                {"name": "momentum", "type": "number", "default": 10.0, "doc": "GeV"},
                {"name": "spread", "type": "number", "default": 0.0, "doc": "GeV, uniform around the momentum"},
                {"name": "theta", "type": "number", "default": 0.0, "doc": "rad, the cone around z"}],
     "code": {
         "cpp": {"setup": "SphereRandom ${id}_rng(sphere_seed(${seed}, ${index}));",
                 "event": "{\n   const double p = ${p:momentum} + ${p:spread} * (2 * ${id}_rng.uniform() - 1);\n"
                          "   const double th = ${p:theta} * ${id}_rng.uniform(), ph = 2 * SPHERE_PI * ${id}_rng.uniform();\n"
                          "   const double m = sphere_mass(${p:pid});\n"
                          "   ${out:particles}.assign(1, SphereP{p * std::sin(th) * std::cos(ph), p * std::sin(th) * std::sin(ph),"
                          " p * std::cos(th), std::sqrt(p * p + m * m), double(${p:pid}), sphere_charge(${p:pid})});\n}"},
         "python": {"setup": "${id}_rng = SphereRandom(sphere_seed(${seed}, ${index}))",
                    "event": "p = ${p:momentum} + ${p:spread} * (2 * ${id}_rng.uniform() - 1)\n"
                             "th = ${p:theta} * ${id}_rng.uniform()\nph = 2 * SPHERE_PI * ${id}_rng.uniform()\n"
                             "m = sphere_mass(${p:pid})\n"
                             "${out:particles} = sphere_rows_of([[p * math.sin(th) * math.cos(ph), p * math.sin(th) * math.sin(ph),"
                             " p * math.cos(th), math.sqrt(p * p + m * m), float(${p:pid}), sphere_charge(${p:pid})]])"},
         "julia": {"setup": "${id}_rng = SphereRandom(sphere_seed(${seed}, ${index}))",
                   "event": "let p = ${p:momentum} + ${p:spread} * (2 * sphere_uniform(${id}_rng) - 1),\n"
                            "    th = ${p:theta} * sphere_uniform(${id}_rng), ph = 2 * SPHERE_PI * sphere_uniform(${id}_rng),\n"
                            "    m = sphere_mass(${p:pid})\n"
                            "    ${out:particles} = [p * sin(th) * cos(ph) p * sin(th) * sin(ph) p * cos(th) sqrt(p * p + m * m)"
                            " Float64(${p:pid}) sphere_charge(${p:pid})]\nend"}}},
    {"kind": "particles.select", "title": "Select particles", "module": "sphere", "family": "Analysis", "role": "process",
     "doc": "the particles with pT >= ptmin and |eta| <= etamax, the charged ones only if asked",
     "inputs": [{"name": "particles", "type": "particles"}], "outputs": [{"name": "particles", "type": "particles"}],
     "params": [{"name": "ptmin", "type": "number", "default": 0.5}, {"name": "etamax", "type": "number", "default": 2.5},
                {"name": "charged", "type": "bool", "default": False}],
     "code": {
         "cpp": {"event": "for (const SphereP &q : ${in:particles})\n"
                          "   if (sphere_pt(q) >= ${p:ptmin} && std::abs(sphere_eta(q)) <= ${p:etamax} && (!${p:charged} || q.charge != 0))\n"
                          "      ${out:particles}.push_back(q);"},
         "python": {"event": "${out:particles} = sphere_rows_of([q for q in ${in:particles} if sphere_pt(q) >= ${p:ptmin} and"
                             " abs(sphere_eta(q)) <= ${p:etamax} and (not ${p:charged} or q[5] != 0)])"},
         "julia": {"event": "${out:particles} = sphere_rows_of([q for q in eachrow(${in:particles}) if sphere_pt(q) >= ${p:ptmin} &&"
                            " abs(sphere_eta(q)) <= ${p:etamax} && (!${p:charged} || q[6] != 0)])"}}},
    {"kind": "jets.leading", "title": "Leading jet", "module": "sphere", "family": "Analysis", "role": "process",
     "doc": "the pT and eta of the hardest jet (NaN when there is none)",
     "inputs": [{"name": "jets", "type": "jets"}],
     "outputs": [{"name": "pt", "type": "number"}, {"name": "eta", "type": "number"}],
     "code": {"cpp": {"event": "if (!${in:jets}.empty()) {\n   ${out:pt} = sphere_pt(${in:jets}[0]);\n   ${out:eta} = sphere_eta(${in:jets}[0]);\n}"},
              "python": {"event": "if len(${in:jets}):\n   ${out:pt} = sphere_pt(${in:jets}[0])\n   ${out:eta} = sphere_eta(${in:jets}[0])"},
              "julia": {"event": "if size(${in:jets}, 1) > 0\n   ${out:pt} = sphere_pt(view(${in:jets}, 1, :))\n"
                                 "   ${out:eta} = sphere_eta(view(${in:jets}, 1, :))\nend"}}},
    {"kind": "collection.count", "title": "Count", "module": "sphere", "family": "Analysis", "role": "process",
     "doc": "how many particles, jets or numbers",
     "inputs": [{"name": "items", "type": "collection"}], "outputs": [{"name": "count", "type": "number"}],
     "code": {"cpp": {"event": "${out:count} = sphere_len(${in:items});"},
              "python": {"event": "${out:count} = sphere_len(${in:items})"},
              "julia": {"event": "${out:count} = sphere_len(${in:items})"}}},
    {"kind": "element.kinematics", "title": "Kinematics", "module": "sphere", "family": "Analysis", "role": "process",
     "doc": "pT, eta, phi, mass and energy of one particle or jet (fed by an orange arrow)",
     "inputs": [{"name": "item", "type": "element"}],
     "outputs": [{"name": n, "type": "number"} for n in ("pt", "eta", "phi", "m", "e")],
     "code": {"cpp": {"event": "${out:pt} = sphere_pt(${in:item});\n${out:eta} = sphere_eta(${in:item});\n${out:phi} = sphere_phi(${in:item});\n"
                               "${out:m} = sphere_m(${in:item});\n${out:e} = sphere_e(${in:item});"},
              "python": {"event": "${out:pt} = sphere_pt(${in:item})\n${out:eta} = sphere_eta(${in:item})\n${out:phi} = sphere_phi(${in:item})\n"
                                  "${out:m} = sphere_m(${in:item})\n${out:e} = sphere_e(${in:item})"},
              "julia": {"event": "${out:pt} = sphere_pt(${in:item})\n${out:eta} = sphere_eta(${in:item})\n${out:phi} = sphere_phi(${in:item})\n"
                                 "${out:m} = sphere_m(${in:item})\n${out:e} = sphere_e(${in:item})"}}},
    {"kind": "stats", "title": "Statistics", "module": "sphere", "family": "Results", "role": "result",
     "doc": "count, mean, RMS, minimum and maximum of a number over the events (NaN left out)",
     "inputs": [{"name": "value", "type": "values"}],
     "params": [{"name": "title", "type": "text", "default": "value"}],
     "code": {"cpp": {"setup": "SphereStats ${id}_s;", "event": "${id}_s.add(${in:value});",
                      "end": "${id}_s.print(${p:title});\nsphere_out.stats(\"${id}\", ${p:title}, ${id}_s);"},
              "python": {"setup": "${id}_s = SphereStats()", "event": "${id}_s.add(${in:value})",
                         "end": "${id}_s.print(${p:title})\nsphere_out.stats(\"${id}\", ${p:title}, ${id}_s)"},
              "julia": {"setup": "${id}_s = SphereStats()", "event": "sphere_add!(${id}_s, ${in:value})",
                        "end": "sphere_print(${id}_s, ${p:title})\nsphere_stats!(sphere_out, \"${id}\", ${p:title}, ${id}_s)"}}},
    {"kind": "print", "title": "Print", "module": "sphere", "family": "Results", "role": "output",
     "doc": "the value of the first events, as they go",
     "inputs": [{"name": "value", "type": "number"}],
     "params": [{"name": "title", "type": "text", "default": "value"}, {"name": "first", "type": "integer", "default": 5}],
     "code": {"cpp": {"event": "if (sphere_event < ${p:first}) std::printf(\"event %ld: %s = %.10g\\n\", sphere_event, ${p:title}, ${in:value});"},
              "python": {"event": "if sphere_event < ${p:first}:\n   print(\"event %d: %s = %.10g\" % (sphere_event, ${p:title}, ${in:value}))"},
              "julia": {"event": "sphere_event < ${p:first} && println(\"event $(sphere_event): \", ${p:title}, \" = \", sphere_g(${in:value}))"}}},
    # ---------------------------------------------------------------- LHAPDF
    {"kind": "lhapdf.pdf", "title": "PDF set", "module": "lhapdf", "family": "LHAPDF", "role": "prepare",
     "doc": "an LHAPDF set and member, and its alpha_s at the Z mass",
     "outputs": [{"name": "pdf", "type": "pdf"}, {"name": "alphas_mz", "type": "number"}],
     "params": [{"name": "set", "type": "text", "default": "NNPDF23_nlo_as_0119_qed"},
                {"name": "member", "type": "integer", "default": 0}],
     "includes": {"cpp": ["LHAPDF/LHAPDF.h"]}, "imports": {"python": ["import lhapdf"]}, "hub": ["lhapdf"],
     "code": {"cpp": {"setup": "LHAPDF::setVerbosity(0);\n${out:pdf} = LHAPDF::mkPDF(${p:set}, ${p:member});\n"
                               "${out:alphas_mz} = ${out:pdf}->alphasQ(91.1876);",
                      "end": "sphere_out.value(\"${id}\", \"alpha_s(mZ)\", ${out:alphas_mz});"},
              "python": {"setup": "lhapdf.setVerbosity(0)\n${out:pdf} = lhapdf.mkPDF(${p:set}, ${p:member})\n"
                                  "${out:alphas_mz} = ${out:pdf}.alphasQ(91.1876)",
                         "end": "sphere_out.value(\"${id}\", \"alpha_s(mZ)\", ${out:alphas_mz})"}}},
    {"kind": "lhapdf.xfx", "title": "x f(x, Q)", "module": "lhapdf", "family": "LHAPDF", "role": "process",
     "doc": "x times the density of a parton at x and Q (GeV)",
     "inputs": [{"name": "pdf", "type": "pdf"}, {"name": "x", "type": "number"}, {"name": "q", "type": "number"}],
     "outputs": [{"name": "xf", "type": "number"}],
     "params": [{"name": "parton", "type": "integer", "default": 21, "doc": "PDG code: 21 gluon, 1 d, 2 u ..."}],
     "includes": {"cpp": ["LHAPDF/LHAPDF.h"]}, "imports": {"python": ["import lhapdf"]}, "hub": ["lhapdf"],
     "code": {"cpp": {"event": "${out:xf} = ${in:pdf}->xfxQ(${p:parton}, ${in:x}, ${in:q});"},
              "python": {"event": "${out:xf} = ${in:pdf}.xfxQ(${p:parton}, ${in:x}, ${in:q})"}}},
    # ---------------------------------------------------------------- Pythia8
    {"kind": "pythia8.generator", "title": "Pythia8 events", "module": "pythia8", "family": "Pythia8", "role": "source",
     "doc": "events from Pythia8, set line by line; the final particles (the visible ones by default). Its PDF comes from"
            " the LHAPDF set an arrow brings it.",
     "inputs": [{"name": "pdf", "type": "pdf", "optional": True}],
     "outputs": [{"name": "particles", "type": "particles"}],
     "params": [{"name": "settings", "type": "lines", "default": "Beams:eCM = 13000.\nHardQCD:all = on\nPhaseSpace:pTHatMin = 100."},
                {"name": "visible", "type": "bool", "default": True}],
     "includes": {"cpp": ["Pythia8/Pythia.h"]}, "imports": {"python": ["import pythia8"]}, "hub": ["pythia8"],
     "code": {
         "cpp": {"setup": "Pythia8::Pythia ${id}_pythia(std::getenv(\"PYTHIA8DATA\") ? std::getenv(\"PYTHIA8DATA\") :"
                          " \"../share/Pythia8/xmldoc\", false);\n"
                          "for (const char *quiet : {\"Next:numberShowEvent = 0\", \"Next:numberShowInfo = 0\", \"Next:numberShowProcess = 0\","
                          " \"Next:numberCount = 0\", \"Init:showChangedSettings = off\", \"Init:showChangedParticleData = off\"})\n"
                          "   ${id}_pythia.readString(quiet);\n"
                          "for (const std::string &line : sphere_lines(${p:settings})) ${id}_pythia.readString(line);\n"
                          "${if:pdf}${id}_pythia.readString(std::string(\"PDF:pSet = LHAPDF6:\") + ${src:pdf:set} + \"/\" + std::to_string(${src:pdf:member}));\n${endif}"
                          "${id}_pythia.readString(\"Random:setSeed = on\");\n"
                          "${id}_pythia.readString(\"Random:seed = \" + std::to_string(sphere_seed(${seed}, ${index})));\n"
                          "${id}_pythia.readString(\"Next:numberCount = 0\");\n"
                          "if (!${id}_pythia.init()) throw std::runtime_error(\"Pythia8 could not start: its messages above say why\");",
                 "event": "if (!${id}_pythia.next()) throw std::runtime_error(\"Pythia8 did not make the event\");\n"
                          "for (int i = 0; i < ${id}_pythia.event.size(); ++i) {\n"
                          "   const Pythia8::Particle &q = ${id}_pythia.event[i];\n"
                          "   if (!q.isFinal() || (${p:visible} && !q.isVisible())) continue;\n"
                          "   ${out:particles}.push_back(SphereP{q.px(), q.py(), q.pz(), q.e(), double(q.id()), q.charge()});\n}",
                 "end": "sphere_out.value(\"${id}\", \"cross section (mb)\", ${id}_pythia.info.sigmaGen());"},
         "python": {"setup": "${id}_pythia = pythia8.Pythia(os.environ.get(\"PYTHIA8DATA\", \"../share/Pythia8/xmldoc\"), False)\n"
                             "for line in (\"Next:numberShowEvent = 0\", \"Next:numberShowInfo = 0\", \"Next:numberShowProcess = 0\",\n"
                             "             \"Next:numberCount = 0\", \"Init:showChangedSettings = off\", \"Init:showChangedParticleData = off\"):\n"
                             "   ${id}_pythia.readString(line)\n"
                             "for line in sphere_lines(${p:settings}):\n   ${id}_pythia.readString(line)\n"
                             "${if:pdf}${id}_pythia.readString(\"PDF:pSet = LHAPDF6:%s/%d\" % (${src:pdf:set}, ${src:pdf:member}))\n${endif}"
                             "${id}_pythia.readString(\"Random:setSeed = on\")\n"
                             "${id}_pythia.readString(\"Random:seed = %d\" % sphere_seed(${seed}, ${index}))\n"
                             "${id}_pythia.readString(\"Next:numberCount = 0\")\n"
                             "if not ${id}_pythia.init():\n   raise RuntimeError(\"Pythia8 could not start: its messages above say why\")",
                    "event": "if not ${id}_pythia.next():\n   raise RuntimeError(\"Pythia8 did not make the event\")\n"
                             "${id}_ev = ${id}_pythia.event\n"
                             "${out:particles} = sphere_rows_of([[q.px(), q.py(), q.pz(), q.e(), float(q.id()), q.charge()]\n"
                             "   for q in (${id}_ev[i] for i in range(${id}_ev.size())) if q.isFinal() and (not ${p:visible} or q.isVisible())])",
                    "end": "sphere_out.value(\"${id}\", \"cross section (mb)\", ${id}_pythia.info.sigmaGen())"}}},
    # ---------------------------------------------------------------- HepMC3
    {"kind": "hepmc3.writer", "title": "HepMC3 file", "module": "hepmc3", "family": "HepMC3", "role": "store",
     "doc": "each event's particles written to a HepMC3 file (Asciiv3), outgoing from one vertex",
     "inputs": [{"name": "particles", "type": "particles"}],
     "params": [{"name": "file", "type": "text", "default": "events.hepmc3"}],
     "includes": {"cpp": ["HepMC3/GenEvent.h", "HepMC3/GenParticle.h", "HepMC3/GenVertex.h", "HepMC3/WriterAscii.h"]},
     "imports": {"python": ["import pyhepmc"]}, "hub": ["pyhepmc"],
     "code": {"cpp": {"setup": "HepMC3::WriterAscii ${id}_writer(sphere_path(${p:file}));",
                      "event": "{\n   HepMC3::GenEvent ev(HepMC3::Units::GEV, HepMC3::Units::MM);\n   ev.set_event_number(int(sphere_event));\n"
                               "   auto vertex = std::make_shared<HepMC3::GenVertex>();\n"
                               "   for (const SphereP &q : ${in:particles})\n"
                               "      vertex->add_particle_out(std::make_shared<HepMC3::GenParticle>(HepMC3::FourVector(q.px, q.py, q.pz, q.e), int(q.pid), 1));\n"
                               "   ev.add_vertex(vertex);\n   ${id}_writer.write_event(ev);\n}",
                      "end": "${id}_writer.close();"},
              "python": {"setup": "${id}_writer = pyhepmc.io.WriterAscii(sphere_path(${p:file}))",
                         "event": "${id}_ev = pyhepmc.GenEvent(pyhepmc.Units.GEV, pyhepmc.Units.MM)\n${id}_ev.event_number = sphere_event\n"
                                  "${id}_v = pyhepmc.GenVertex()\nfor q in ${in:particles}:\n"
                                  "   ${id}_v.add_particle_out(pyhepmc.GenParticle((float(q[0]), float(q[1]), float(q[2]), float(q[3])), int(q[4]), 1))\n"
                                  "${id}_ev.add_vertex(${id}_v)\n${id}_writer.write(${id}_ev)",
                         "end": "${id}_writer.close()"}}},
    # ---------------------------------------------------------------- Geant4
    {"kind": "geant4.calorimeter", "title": "Geant4 calorimeter", "module": "geant4", "family": "Geant4", "role": "module",
     "doc": "the particles simulated by Geant4 from the origin into a spherical shell of absorber: the energy it receives"
            " (GeV) and its fraction of theirs",
     "inputs": [{"name": "particles", "type": "particles"}],
     "outputs": [{"name": "edep", "type": "number"}, {"name": "fraction", "type": "number"}],
     "params": [{"name": "material", "type": "text", "default": "G4_PbWO4"},
                {"name": "radius", "type": "number", "default": 50.0, "doc": "cm, inner radius of the shell"},
                {"name": "depth", "type": "number", "default": 25.0, "doc": "cm"},
                {"name": "physics", "type": "text", "default": "FTFP_BERT"},
                {"name": "cut", "type": "number", "default": 1.0, "doc": "mm, production cut"}],
     "includes": {"cpp": G4_INCLUDES}, "imports": {"python": ["import ctypes"]}, "hub": ["np"], "island": ["geant4"],
     "code": {"cpp": {"global": G4_CALORIMETER, "setup": "sphere_${id}::setup(sphere_seed(${seed}, ${index}));",
                      "event": "{\n   const std::vector<double> rows = sphere_rows(${in:particles});\n"
                               "   ${out:edep} = sphere_${id}::event(rows.data(), int(${in:particles}.size()));\n"
                               "   ${out:fraction} = ${out:edep} / sphere_energy(${in:particles});\n}"},
              "python": {"setup": "${id}_lib = sphere_island()\n${id}_lib.sphere_${id}_setup.argtypes = [ctypes.c_long]\n"
                                  "${id}_lib.sphere_${id}_event.restype = ctypes.c_double\n"
                                  "${id}_lib.sphere_${id}_event.argtypes = [ctypes.POINTER(ctypes.c_double), ctypes.c_int]\n"
                                  "${id}_lib.sphere_${id}_setup(sphere_seed(${seed}, ${index}))",
                         "event": "${id}_rows = np.ascontiguousarray(${in:particles}, dtype=np.float64)\n"
                                  "${out:edep} = ${id}_lib.sphere_${id}_event(${id}_rows.ctypes.data_as(ctypes.POINTER(ctypes.c_double)), len(${id}_rows))\n"
                                  "${out:fraction} = ${out:edep} / sphere_energy(${in:particles})"}}},
    # ---------------------------------------------------------------- FastJet
    {"kind": "fastjet.cluster", "title": "FastJet jets", "module": "fastjet", "family": "FastJet", "role": "process",
     "julia_via": "jetreconstruction|gateway",     # SphereSNN.jets: JetReconstruction.jl, else FastJet through the gateway
     "doc": "jets of the particles: anti-kt, kt or Cambridge/Aachen, radius R, above ptmin, the hardest first",
     "inputs": [{"name": "particles", "type": "particles"}], "outputs": [{"name": "jets", "type": "jets"}],
     "params": [{"name": "algorithm", "type": "choice", "default": "antikt", "choices": {
                    "antikt": {"cpp": "fastjet::antikt_algorithm", "python": "fastjet.antikt_algorithm", "julia": "-1"},
                    "kt": {"cpp": "fastjet::kt_algorithm", "python": "fastjet.kt_algorithm", "julia": "1"},
                    "cambridge": {"cpp": "fastjet::cambridge_algorithm", "python": "fastjet.cambridge_algorithm", "julia": "0"}}},
                {"name": "R", "type": "number", "default": 0.4}, {"name": "ptmin", "type": "number", "default": 20.0}],
     "includes": {"cpp": ["fastjet/ClusterSequence.hh"]}, "imports": {"python": ["import fastjet"]},
     "code": {"cpp": {"setup": "fastjet::ClusterSequence::set_fastjet_banner_stream(nullptr);\n"
                               "const fastjet::JetDefinition ${id}_def(${p:algorithm}, ${p:R});",
                      "event": "{\n   std::vector<fastjet::PseudoJet> in;\n   in.reserve(${in:particles}.size());\n"
                               "   for (const SphereP &q : ${in:particles}) in.emplace_back(q.px, q.py, q.pz, q.e);\n"
                               "   fastjet::ClusterSequence cs(in, ${id}_def);\n"
                               "   for (const fastjet::PseudoJet &j : fastjet::sorted_by_pt(cs.inclusive_jets(${p:ptmin})))\n"
                               "      ${out:jets}.push_back(SphereP{j.px(), j.py(), j.pz(), j.e(), 0, 0});\n}"},
              "python": {"setup": "${id}_def = fastjet.JetDefinition(${p:algorithm}, ${p:R})",
                         "event": "${id}_cs = fastjet.ClusterSequence([fastjet.PseudoJet(float(q[0]), float(q[1]), float(q[2]), float(q[3]))"
                                  " for q in ${in:particles}], ${id}_def)\n"
                                  "${out:jets} = sphere_rows_of([[j.px(), j.py(), j.pz(), j.e(), 0.0, 0.0]"
                                  " for j in fastjet.sorted_by_pt(${id}_cs.inclusive_jets(${p:ptmin}))])"},
              "julia": {"event": "let r = ${in:particles}\n"
                                 "   js = size(r, 1) == 0 ? NamedTuple[] : SphereSNN.jets(r[:, 1], r[:, 2], r[:, 3], r[:, 4];"
                                 " R = ${p:R}, p = ${p:algorithm}, ptmin = ${p:ptmin})\n"
                                 "   ${out:jets} = sphere_rows_of([[j.px, j.py, j.pz, j.E, 0.0, 0.0] for j in js])\nend"}}},
    # ---------------------------------------------------------------- ROOT
    {"kind": "root.hist1d", "title": "ROOT histogram", "module": "root", "family": "ROOT", "role": "result",
     "julia_via": "sphere",                         # Julia fills Sphere's own histogram, the same bins as ROOT's TH1D
     "doc": "a TH1D filled with a number (or each of numbers) per event, drawn into the Plots tab at the end",
     "inputs": [{"name": "value", "type": "values"}, {"name": "weight", "type": "number", "optional": True}],
     "params": [{"name": "title", "type": "text", "default": "value"}, {"name": "bins", "type": "integer", "default": 50},
                {"name": "xmin", "type": "number", "default": 0.0}, {"name": "xmax", "type": "number", "default": 100.0},
                {"name": "plot", "type": "bool", "default": True}],
     "includes": {"cpp": ["TH1D.h", "TCanvas.h", "TROOT.h"]}, "imports": {"python": ["import ROOT"]}, "hub": ["ROOT"],
     "code": {
         "cpp": {"setup": "gROOT->SetBatch(true);\nTH1D ${id}_h(\"${id}\", ${p:title}, ${p:bins}, ${p:xmin}, ${p:xmax});\n${id}_h.SetDirectory(nullptr);",
                 "event": "sphere_fill(${id}_h, ${in:value}, ${in:weight|1.0});",
                 "end": "sphere_out.hist(\"${id}\", ${p:title}, ${id}_h);\n"
                        "if (${p:plot}) {\n   TCanvas c(\"c_${id}\", ${p:title}, 800, 600);\n   ${id}_h.Draw(\"hist\");\n"
                        "   c.SaveAs(sphere_plot(\"${graph}_${id}.png\").c_str());\n}"},
         "python": {"setup": "ROOT.gROOT.SetBatch(True)\n${id}_h = ROOT.TH1D(\"${id}\", ${p:title}, ${p:bins}, ${p:xmin}, ${p:xmax})\n"
                             "${id}_h.SetDirectory(ROOT.nullptr)",
                    "event": "sphere_fill(${id}_h, ${in:value}, ${in:weight|1.0})",
                    "end": "sphere_out.hist(\"${id}\", ${p:title}, ${id}_h)\nif ${p:plot}:\n"
                           "   ${id}_c = ROOT.TCanvas(\"c_${id}\", ${p:title}, 800, 600)\n   ${id}_h.Draw(\"hist\")\n"
                           "   ${id}_c.SaveAs(sphere_plot(\"${graph}_${id}.png\"))"},
         "julia": {"setup": "${id}_h = SphereHist(${p:bins}, ${p:xmin}, ${p:xmax})",
                   "event": "sphere_fill!(${id}_h, ${in:value}, ${in:weight|1.0})",
                   "end": "sphere_hist!(sphere_out, \"${id}\", ${p:title}, ${id}_h)"}}},
    {"kind": "root.tree", "title": "ROOT tree", "module": "root", "family": "ROOT", "role": "store",
     "doc": "a, b, c and d written each event as the branches of a TTree, its file closed at the end",
     "inputs": [{"name": n, "type": "number", "optional": True} for n in "abcd"],
     "params": [{"name": "file", "type": "text", "default": "graph.root"}, {"name": "tree", "type": "text", "default": "events"},
                {"name": "names", "type": "text", "default": "a,b,c,d"}],
     "includes": {"cpp": ["TFile.h", "TTree.h"]}, "imports": {"python": ["import ROOT", "import array"]}, "hub": ["ROOT"],
     "code": {"cpp": {"setup": "TFile ${id}_file(sphere_path(${p:file}).c_str(), \"RECREATE\");\nTTree ${id}_tree(${p:tree}, ${p:tree});\n"
                               "double ${id}_x[4] = {0, 0, 0, 0};\n{\n   const std::vector<std::string> names = sphere_names(${p:names});\n"
                               "   for (int k = 0; k < 4; ++k) ${id}_tree.Branch(names[k].c_str(), &${id}_x[k], (names[k] + \"/D\").c_str());\n}",
                      "event": "${id}_x[0] = ${in:a};\n${id}_x[1] = ${in:b};\n${id}_x[2] = ${in:c};\n${id}_x[3] = ${in:d};\n${id}_tree.Fill();",
                      "end": "${id}_file.cd();\n${id}_tree.Write();\n${id}_file.Close();"},
              "python": {"setup": "${id}_file = ROOT.TFile(sphere_path(${p:file}), \"RECREATE\")\n${id}_tree = ROOT.TTree(${p:tree}, ${p:tree})\n"
                                  "${id}_x = [array.array(\"d\", [0.0]) for k in range(4)]\n"
                                  "for k, name in enumerate(sphere_names(${p:names})):\n   ${id}_tree.Branch(name, ${id}_x[k], name + \"/D\")",
                         "event": "for k, v in enumerate((${in:a}, ${in:b}, ${in:c}, ${in:d})):\n   ${id}_x[k][0] = v\n${id}_tree.Fill()",
                         "end": "${id}_file.cd()\n${id}_tree.Write()\n${id}_file.Close()"}}},
    # ---------------------------------------------------------------- any code, any module
    {"kind": "code", "title": "Code", "module": "sphere", "family": "Code", "role": "process", "custom": True,
     "doc": "code of one's own, in each language wanted: its inputs and outputs, its libraries found (auto), named (manual)"
            " or both (mixed)", "code": {}},
]
KIND = {k["kind"]: k for k in KINDS}
# The names Sphere's gateway routes a Julia request by: every call of a graph names them, so all of it stays in the one
# Python that holds them.
HUB_NAMES = {"lhapdf": "lhapdf", "pythia8": "pythia8", "hepmc3": "pyhepmc", "root": "ROOT", "geant4": "g4"}

# ======================================================================================================================
# The preludes: what every program of a graph starts with, the same in its three languages
# ======================================================================================================================

PRELUDE = {}
PRELUDE["cpp"] = r"""#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <exception>
#include <fstream>
#include <iostream>
#include <limits>
#include <map>
#include <memory>
#include <sstream>
#include <stdexcept>
#include <string>
#include <vector>
@INCLUDES@
// ---- Sphere: the values the arrows carry, and what every language computes the same way ----------------------------
static const double SPHERE_NAN = std::numeric_limits<double>::quiet_NaN();
static const double SPHERE_PI = 3.14159265358979323846;
struct SphereP { double px, py, pz, e, pid, charge; };
using SphereParticles = std::vector<SphereP>;
struct SphereSkip {};
static long sphere_event = 0;
inline double sphere_pt(const SphereP &q) { return std::sqrt(q.px * q.px + q.py * q.py); }
inline double sphere_eta(const SphereP &q) { const double pt = sphere_pt(q); return pt > 0 ? std::asinh(q.pz / pt) : std::copysign(INFINITY, q.pz); }
inline double sphere_phi(const SphereP &q) { return std::atan2(q.py, q.px); }
inline double sphere_m(const SphereP &q) { const double m2 = q.e * q.e - q.px * q.px - q.py * q.py - q.pz * q.pz; return m2 > 0 ? std::sqrt(m2) : 0.0; }
inline double sphere_e(const SphereP &q) { return q.e; }
inline double sphere_px(const SphereP &q) { return q.px; }
inline double sphere_py(const SphereP &q) { return q.py; }
inline double sphere_pz(const SphereP &q) { return q.pz; }
inline double sphere_pid(const SphereP &q) { return q.pid; }
inline double sphere_charge_of(const SphereP &q) { return q.charge; }
inline double sphere_len(const SphereParticles &v) { return double(v.size()); }
inline double sphere_len(const std::vector<double> &v) { return double(v.size()); }
inline double sphere_pow(double a, double b) { return std::pow(a, b); }
inline double sphere_mod(double a, double b) { return std::fmod(a, b); }
inline double sphere_hypot(double a, double b) { return std::sqrt(a * a + b * b); }
inline bool sphere_truth(bool b) { return b; }
inline bool sphere_truth(double x) { return x != 0 && !std::isnan(x); }
inline long sphere_seed(long seed, long index) { return (seed * 1000003 + index * 7919) % 900000000 + 1; }
struct SphereRandom { // SplitMix64: the same numbers in C++, Python and Julia
   uint64_t state;
   explicit SphereRandom(long seed) : state(uint64_t(seed)) {}
   double uniform() {
      uint64_t z = (state += 0x9E3779B97F4A7C15ULL);
      z = (z ^ (z >> 30)) * 0xBF58476D1CE4E5B9ULL;
      z = (z ^ (z >> 27)) * 0x94D049BB133111EBULL;
      return double((z ^ (z >> 31)) >> 11) * (1.0 / 9007199254740992.0);   // 2^-53, exact (C++11: no hex float)
   }
};
inline double sphere_mass(int pid) {
   switch (std::abs(pid)) { case 11: return 0.000510999; case 13: return 0.1056584; case 211: return 0.13957;
      case 111: return 0.13498; case 321: return 0.493677; case 130: return 0.497611; case 2212: return 0.938272;
      case 2112: return 0.939565; default: return 0.0; }
}
inline double sphere_charge(int pid) {
   switch (pid) { case 11: case 13: case -211: case -321: case -2212: return -1; case -11: case -13: case 211: case 321:
      case 2212: return 1; default: return 0; }
}
inline std::string sphere_trim(const std::string &s) {
   const size_t a = s.find_first_not_of(" \t\r"), b = s.find_last_not_of(" \t\r");
   return a == std::string::npos ? std::string() : s.substr(a, b - a + 1);
}
inline std::vector<std::string> sphere_lines(const std::string &text) {
   std::vector<std::string> out; std::string line; std::istringstream in(text);
   while (std::getline(in, line)) if (!sphere_trim(line).empty() && sphere_trim(line)[0] != '!') out.push_back(sphere_trim(line));
   return out;
}
inline std::vector<std::string> sphere_names(const std::string &text) {
   std::vector<std::string> out; std::string name; std::istringstream in(text);
   while (std::getline(in, name, ',')) out.push_back(sphere_trim(name));
   while (out.size() < 4) out.push_back("x" + std::to_string(out.size()));
   return out;
}
inline std::string sphere_path(const std::string &name) {
   const char *dir = std::getenv("SPHERE_GRAPH_DIR");
   return name.empty() || name[0] == '/' || !dir ? name : std::string(dir) + "/" + name;
}
inline std::string sphere_plot(const std::string &name) {
   const char *dir = std::getenv("SPHERE_PLOTS");
   return dir && *dir ? std::string(dir) + "/" + name : sphere_path(name);
}
inline std::vector<double> sphere_rows(const SphereParticles &v) {
   std::vector<double> r; r.reserve(6 * v.size());
   for (const SphereP &q : v) { r.push_back(q.px); r.push_back(q.py); r.push_back(q.pz); r.push_back(q.e); r.push_back(q.pid); r.push_back(q.charge); }
   return r;
}
inline double sphere_energy(const SphereParticles &v) { double s = 0; for (const SphereP &q : v) s += q.e; return s; }
struct SphereStats {
   double n = 0, sum = 0, sum2 = 0, lo = INFINITY, hi = -INFINITY;
   void add(double x) { if (std::isnan(x)) return; n += 1; sum += x; sum2 += x * x; lo = std::min(lo, x); hi = std::max(hi, x); }
   void add(const std::vector<double> &v) { for (double x : v) add(x); }
   double mean() const { return n > 0 ? sum / n : SPHERE_NAN; }
   double rms() const { return n > 0 ? std::sqrt(std::abs(sum2 / n - mean() * mean())) : SPHERE_NAN; }
   void print(const std::string &title) const {
      std::printf("%s: %.0f values, mean %.10g, rms %.10g, min %.10g, max %.10g\n", title.c_str(), n, mean(), rms(), lo, hi);
   }
};
template <typename H> void sphere_fill(H &h, double x, double w) { if (!std::isnan(x)) h.Fill(x, w); }
template <typename H> void sphere_fill(H &h, const std::vector<double> &v, double w) { for (double x : v) sphere_fill(h, x, w); }
struct SphereOut { // what the result cells hold, written for the other languages to be held to
   std::string graph; long events; std::ostringstream cells; bool first = true;
   SphereOut(std::string g, long n) : graph(std::move(g)), events(n) {}
   static std::string q(const std::string &s) {
      std::string o = "\"";
      for (char c : s) { if (c == '"' || c == '\\') o += '\\'; if (c == '\n') { o += "\\n"; continue; } o += c; }
      return o + "\"";
   }
   static std::string n(double x) { if (!std::isfinite(x)) return "null"; char b[40]; std::snprintf(b, sizeof b, "%.17g", x); return b; }
   void add(const std::string &id, const std::string &json) { cells << (first ? "" : ",") << q(id) << ":" << json; first = false; }
   void value(const std::string &id, const std::string &title, double v) {
      add(id, "{\"kind\":\"value\",\"title\":" + q(title) + ",\"value\":" + n(v) + "}");
   }
   void stats(const std::string &id, const std::string &title, const SphereStats &s) {
      add(id, "{\"kind\":\"stats\",\"title\":" + q(title) + ",\"count\":" + n(s.n) + ",\"mean\":" + n(s.mean()) + ",\"rms\":" +
              n(s.rms()) + ",\"min\":" + n(s.lo) + ",\"max\":" + n(s.hi) + "}");
   }
   template <typename H> void hist(const std::string &id, const std::string &title, const H &h) {
      std::string bins;
      for (int i = 0; i <= h.GetNbinsX() + 1; ++i) bins += (i ? "," : "") + n(h.GetBinContent(i));
      add(id, "{\"kind\":\"hist\",\"title\":" + q(title) + ",\"bins\":[" + bins + "],\"xmin\":" + n(h.GetXaxis()->GetXmin()) +
              ",\"xmax\":" + n(h.GetXaxis()->GetXmax()) + ",\"entries\":" + n(h.GetEntries()) + ",\"mean\":" + n(h.GetMean()) +
              ",\"rms\":" + n(h.GetStdDev()) + "}");
   }
   std::string probes;
   void write(const std::string &provenance) {
      const char *path = std::getenv("SPHERE_GRAPH_OUT");
      std::ofstream f(path && *path ? std::string(path) : graph + ".out.json");
      f << "{\"graph\":" << q(graph) << ",\"language\":\"cpp\",\"events\":" << events << ",\"cells\":{" << cells.str()
        << "},\"probes\":{" << probes << "},\"provenance\":" << provenance << "}\n";
   }
};
// What flows on each arrow that carries numbers: its statistics in the order of the events, its quantiles at the nearest
// rank (the 99.5 % one rounded up, so that [0.5 %, 99.5 %] holds 99 % of the values at least, all of a small sample), a
// histogram of 20 bins between those two; the same arithmetic in every language.
struct SphereProbes {
   struct One { double calls = 0, n = 0, sum = 0, sum2 = 0, lo = INFINITY, hi = -INFINITY, missing = 0; bool integers = true;
                std::vector<double> kept; };
   std::vector<One> p;
   explicit SphereProbes(std::size_t n) : p(n) {}
   static void one(One &o, double x) {
      if (!std::isfinite(x)) { o.missing += 1; return; }
      o.n += 1; o.sum += x; o.sum2 += x * x; o.lo = std::min(o.lo, x); o.hi = std::max(o.hi, x);
      if (x != std::floor(x)) o.integers = false;
      if (o.kept.size() < 200000) o.kept.push_back(x);
   }
   void add(std::size_t k, double x) { p[k].calls += 1; one(p[k], x); }
   void add(std::size_t k, const std::vector<double> &v) { p[k].calls += 1; for (double x : v) one(p[k], x); }
   static double at(const std::vector<double> &s, double q) { return s[static_cast<std::size_t>(q * static_cast<double>(s.size() - 1))]; }
   static double up(const std::vector<double> &s, double q) { return s[static_cast<std::size_t>(std::ceil(q * static_cast<double>(s.size() - 1)))]; }
   std::string json(const std::vector<std::string> &names) const {
      std::string out;
      for (std::size_t k = 0; k < p.size(); ++k) {
         const One &a = p[k];
         std::vector<double> s = a.kept;
         std::sort(s.begin(), s.end());
         const double mean = a.n > 0 ? a.sum / a.n : SPHERE_NAN;
         const double rms = a.n > 0 ? std::sqrt(std::abs(a.sum2 / a.n - mean * mean)) : SPHERE_NAN;
         double q005 = SPHERE_NAN, q25 = SPHERE_NAN, q50 = SPHERE_NAN, q75 = SPHERE_NAN, q995 = SPHERE_NAN;
         double lo = SPHERE_NAN, hi = SPHERE_NAN, under = 0, over = 0, b[20] = {0};
         if (!s.empty()) {
            q005 = at(s, 0.005); q25 = at(s, 0.25); q50 = at(s, 0.5); q75 = at(s, 0.75); q995 = up(s, 0.995);
            lo = q005; hi = q995;
            if (!(hi > lo)) { lo = q005 - 0.5; hi = q005 + 0.5; }
            for (double x : a.kept) {
               if (x < lo) under += 1;
               else if (x > hi) over += 1;
               else { long i = static_cast<long>(std::floor((x - lo) / (hi - lo) * 20.0)); if (i > 19) i = 19; b[i] += 1; }
            }
         }
         std::string bins;
         for (int i = 0; i < 20; ++i) bins += (i ? "," : "") + SphereOut::n(b[i]);
         out += (k ? "," : "") + SphereOut::q(names[k]) + ":{\"calls\":" + SphereOut::n(a.calls) + ",\"count\":" + SphereOut::n(a.n) +
                ",\"missing\":" + SphereOut::n(a.missing) + ",\"mean\":" + SphereOut::n(mean) + ",\"rms\":" + SphereOut::n(rms) +
                ",\"min\":" + SphereOut::n(a.lo) + ",\"max\":" + SphereOut::n(a.hi) + ",\"q005\":" + SphereOut::n(q005) +
                ",\"q25\":" + SphereOut::n(q25) + ",\"q50\":" + SphereOut::n(q50) + ",\"q75\":" + SphereOut::n(q75) +
                ",\"q995\":" + SphereOut::n(q995) + ",\"integers\":" + (a.integers && a.n > 0 ? "true" : "false") +
                ",\"lo\":" + SphereOut::n(lo) + ",\"hi\":" + SphereOut::n(hi) + ",\"under\":" + SphereOut::n(under) +
                ",\"over\":" + SphereOut::n(over) + ",\"bins\":[" + bins + "]}";
      }
      return out;
   }
};
"""

PRELUDE["python"] = r'''import ctypes
import json
import math
import os
import sys

import numpy as np
@IMPORTS@
# ---- Sphere: the values the arrows carry, and what every language computes the same way ------------------------------
SPHERE_NAN = float("nan")
SPHERE_PI = 3.14159265358979323846
SPHERE_MASK = (1 << 64) - 1


class SphereSkip(BaseException):
    """The event goes no further."""


def sphere_none():
    return np.zeros((0, 6))


def sphere_rows_of(rows):
    return np.asarray(rows, dtype=np.float64).reshape(-1, 6) if len(rows) else np.zeros((0, 6))


def sphere_pt(q):
    return math.sqrt(q[0] * q[0] + q[1] * q[1])


def sphere_eta(q):
    pt = sphere_pt(q)
    return math.asinh(q[2] / pt) if pt > 0 else math.copysign(math.inf, q[2])


def sphere_phi(q):
    return math.atan2(q[1], q[0])


def sphere_m(q):
    m2 = q[3] * q[3] - q[0] * q[0] - q[1] * q[1] - q[2] * q[2]
    return math.sqrt(m2) if m2 > 0 else 0.0


def sphere_e(q):
    return float(q[3])


def sphere_px(q):
    return float(q[0])


def sphere_py(q):
    return float(q[1])


def sphere_pz(q):
    return float(q[2])


def sphere_pid(q):
    return float(q[4])


def sphere_charge_of(q):
    return float(q[5])


def sphere_len(c):
    return float(len(c))


def sphere_pow(a, b):
    return math.pow(a, b)


def sphere_mod(a, b):
    return math.fmod(a, b)


def sphere_hypot(a, b):
    return math.sqrt(a * a + b * b)


def sphere_truth(x):
    return bool(x) and not (isinstance(x, float) and math.isnan(x))


def sphere_seed(seed, index):
    return (seed * 1000003 + index * 7919) % 900000000 + 1


class SphereRandom:
    """SplitMix64: the same numbers in C++, Python and Julia."""

    def __init__(self, seed):
        self.state = seed & SPHERE_MASK

    def uniform(self):
        self.state = (self.state + 0x9E3779B97F4A7C15) & SPHERE_MASK
        z = self.state
        z = ((z ^ (z >> 30)) * 0xBF58476D1CE4E5B9) & SPHERE_MASK
        z = ((z ^ (z >> 27)) * 0x94D049BB133111EB) & SPHERE_MASK
        return ((z ^ (z >> 31)) >> 11) * 2.0 ** -53


def sphere_mass(pid):
    return {11: 0.000510999, 13: 0.1056584, 211: 0.13957, 111: 0.13498, 321: 0.493677, 130: 0.497611, 2212: 0.938272,
            2112: 0.939565}.get(abs(int(pid)), 0.0)


def sphere_charge(pid):
    return {11: -1.0, 13: -1.0, -211: -1.0, -321: -1.0, -2212: -1.0, -11: 1.0, -13: 1.0, 211: 1.0, 321: 1.0,
            2212: 1.0}.get(int(pid), 0.0)


def sphere_lines(text):
    return [line.strip() for line in text.splitlines() if line.strip() and not line.strip().startswith("!")]


def sphere_names(text):
    names = [n.strip() for n in text.split(",")]
    return names + ["x%d" % k for k in range(len(names), 4)]


def sphere_path(name):
    d = os.environ.get("SPHERE_GRAPH_DIR")
    return name if not name or os.path.isabs(name) or not d else os.path.join(d, name)


def sphere_plot(name):
    d = os.environ.get("SPHERE_PLOTS")
    return os.path.join(d, name) if d else sphere_path(name)


def sphere_energy(rows):
    s = 0.0
    for q in rows:
        s += float(q[3])
    return s


def sphere_island():
    """The C++ library built from the cells this language cannot reach otherwise (Geant4)."""
    return ctypes.CDLL(os.environ.get("SPHERE_GRAPH_ISLAND") or @ISLAND@, mode=getattr(ctypes, "RTLD_GLOBAL", 0))


class SphereStats:
    def __init__(self):
        self.n, self.sum, self.sum2, self.lo, self.hi = 0.0, 0.0, 0.0, math.inf, -math.inf

    def add(self, x):
        if isinstance(x, (list, tuple, np.ndarray)):
            for v in x:
                self.add(float(v))
            return
        x = float(x)
        if math.isnan(x):
            return
        self.n += 1
        self.sum += x
        self.sum2 += x * x
        self.lo = min(self.lo, x)
        self.hi = max(self.hi, x)

    def mean(self):
        return self.sum / self.n if self.n > 0 else SPHERE_NAN

    def rms(self):
        return math.sqrt(abs(self.sum2 / self.n - self.mean() * self.mean())) if self.n > 0 else SPHERE_NAN

    def print(self, title):
        print("%s: %.0f values, mean %.10g, rms %.10g, min %.10g, max %.10g" % (title, self.n, self.mean(), self.rms(), self.lo, self.hi))


def sphere_fill(h, x, w):
    if isinstance(x, (list, tuple, np.ndarray)):
        for v in x:
            sphere_fill(h, float(v), w)
    elif not math.isnan(x):
        h.Fill(x, w)


def sphere_number(x):
    return None if x is None or math.isnan(x) or math.isinf(x) else float(x)


class SphereOut:
    """What the result cells hold, written for the other languages to be held to."""

    def __init__(self, graph, events):
        self.graph, self.events, self.cells = graph, events, {}

    def value(self, cid, title, v):
        self.cells[cid] = {"kind": "value", "title": title, "value": sphere_number(float(v))}

    def stats(self, cid, title, s):
        self.cells[cid] = {"kind": "stats", "title": title, "count": s.n, "mean": sphere_number(s.mean()),
                           "rms": sphere_number(s.rms()), "min": sphere_number(s.lo), "max": sphere_number(s.hi)}

    def hist(self, cid, title, h):
        self.cells[cid] = {"kind": "hist", "title": title, "bins": [h.GetBinContent(i) for i in range(h.GetNbinsX() + 2)],
                           "xmin": h.GetXaxis().GetXmin(), "xmax": h.GetXaxis().GetXmax(), "entries": h.GetEntries(),
                           "mean": sphere_number(h.GetMean()), "rms": sphere_number(h.GetStdDev())}

    probes = {}

    def write(self, provenance):
        path = os.environ.get("SPHERE_GRAPH_OUT") or self.graph + ".out.json"
        with open(path, "w") as fh:
            json.dump({"graph": self.graph, "language": "python", "events": self.events, "cells": self.cells,
                       "probes": self.probes, "provenance": provenance}, fh)


class SphereProbes:
    """What flows on each arrow that carries numbers: its statistics in the order of the events, its quantiles at the
    nearest rank (the 99.5 % one rounded up, so that [0.5 %, 99.5 %] holds 99 % of the values at least, all of a small
    sample), a histogram of 20 bins between those two; the same arithmetic in every language."""

    def __init__(self, n):
        self.p = [{"calls": 0.0, "n": 0.0, "sum": 0.0, "sum2": 0.0, "lo": math.inf, "hi": -math.inf, "missing": 0.0,
                   "integers": True, "kept": []} for _ in range(n)]

    @staticmethod
    def _one(o, x):
        x = float(x)
        if not math.isfinite(x):
            o["missing"] += 1
            return
        o["n"] += 1
        o["sum"] += x
        o["sum2"] += x * x
        o["lo"] = min(o["lo"], x)
        o["hi"] = max(o["hi"], x)
        if x != math.floor(x):
            o["integers"] = False
        if len(o["kept"]) < 200000:
            o["kept"].append(x)

    def add(self, k, x):
        o = self.p[k]
        o["calls"] += 1
        if isinstance(x, (list, tuple, np.ndarray)):
            for v in x:
                self._one(o, v)
        else:
            self._one(o, x)

    def json(self, names):
        out = {}
        for k, a in enumerate(self.p):
            s = sorted(a["kept"])
            mean = a["sum"] / a["n"] if a["n"] > 0 else SPHERE_NAN
            rms = math.sqrt(abs(a["sum2"] / a["n"] - mean * mean)) if a["n"] > 0 else SPHERE_NAN
            at = (lambda q: s[int(q * (len(s) - 1))]) if s else (lambda q: SPHERE_NAN)
            up = (lambda q: s[int(math.ceil(q * (len(s) - 1)))]) if s else (lambda q: SPHERE_NAN)
            lo = hi = SPHERE_NAN
            under = over = 0.0
            bins = [0.0] * 20
            if s:
                lo, hi = at(0.005), up(0.995)
                if not hi > lo:
                    lo, hi = at(0.005) - 0.5, at(0.005) + 0.5
                for x in a["kept"]:
                    if x < lo:
                        under += 1
                    elif x > hi:
                        over += 1
                    else:
                        i = int(math.floor((x - lo) / (hi - lo) * 20.0))
                        bins[min(i, 19)] += 1
            out[names[k]] = {"calls": a["calls"], "count": a["n"], "missing": a["missing"], "mean": sphere_number(mean),
                             "rms": sphere_number(rms), "min": sphere_number(a["lo"]), "max": sphere_number(a["hi"]),
                             "q005": sphere_number(at(0.005)), "q25": sphere_number(at(0.25)), "q50": sphere_number(at(0.5)),
                             "q75": sphere_number(at(0.75)), "q995": sphere_number(up(0.995)),
                             "integers": bool(a["integers"] and a["n"] > 0), "lo": sphere_number(lo), "hi": sphere_number(hi),
                             "under": under, "over": over, "bins": bins}
        return out
'''

PRELUDE["julia"] = r'''using Printf
using SphereSNN
# ---- Sphere: the values the arrows carry, and what every language computes the same way ------------------------------
const SPHERE_NAN = NaN
const SPHERE_PI = 3.14159265358979323846
struct SphereSkip <: Exception end
sphere_none() = zeros(0, 6)
sphere_rows_of(rows) = isempty(rows) ? zeros(0, 6) : Matrix{Float64}(permutedims(reduce(hcat, [Float64.(collect(r)) for r in rows])))
sphere_pt(q) = sqrt(q[1] * q[1] + q[2] * q[2])
sphere_eta(q) = (pt = sphere_pt(q); pt > 0 ? asinh(q[3] / pt) : copysign(Inf, q[3]))
sphere_phi(q) = atan(q[2], q[1])
sphere_m(q) = (m2 = q[4] * q[4] - q[1] * q[1] - q[2] * q[2] - q[3] * q[3]; m2 > 0 ? sqrt(m2) : 0.0)
sphere_e(q) = Float64(q[4])
sphere_px(q) = Float64(q[1])
sphere_py(q) = Float64(q[2])
sphere_pz(q) = Float64(q[3])
sphere_pid(q) = Float64(q[5])
sphere_charge_of(q) = Float64(q[6])
sphere_len(c::AbstractMatrix) = Float64(size(c, 1))
sphere_len(c::AbstractVector) = Float64(length(c))
sphere_pow(a, b) = Float64(a)^Float64(b)
sphere_mod(a, b) = rem(Float64(a), Float64(b))
sphere_hypot(a, b) = sqrt(a * a + b * b)
sphere_truth(x::Bool) = x
sphere_truth(x::Number) = x != 0 && !isnan(x)
sphere_seed(seed, index) = (seed * 1000003 + index * 7919) % 900000000 + 1
sphere_g(x) = @sprintf("%.10g", x)
mutable struct SphereRandom
    state::UInt64
end
SphereRandom(seed::Integer) = SphereRandom(UInt64(seed))
function sphere_uniform(r::SphereRandom)
    r.state += 0x9E3779B97F4A7C15
    z = r.state
    z = (z ⊻ (z >> 30)) * 0xBF58476D1CE4E5B9
    z = (z ⊻ (z >> 27)) * 0x94D049BB133111EB
    Float64((z ⊻ (z >> 31)) >> 11) * 2.0^-53
end
const SPHERE_MASS = Dict(11 => 0.000510999, 13 => 0.1056584, 211 => 0.13957, 111 => 0.13498, 321 => 0.493677,
                         130 => 0.497611, 2212 => 0.938272, 2112 => 0.939565)
sphere_mass(pid) = get(SPHERE_MASS, abs(Int(pid)), 0.0)
const SPHERE_CHARGE = Dict(11 => -1.0, 13 => -1.0, -211 => -1.0, -321 => -1.0, -2212 => -1.0, -11 => 1.0, -13 => 1.0,
                           211 => 1.0, 321 => 1.0, 2212 => 1.0)
sphere_charge(pid) = get(SPHERE_CHARGE, Int(pid), 0.0)
sphere_energy(rows) = (s = 0.0; for i in 1:size(rows, 1); s += rows[i, 4]; end; s)
mutable struct SphereStats
    n::Float64; sum::Float64; sum2::Float64; lo::Float64; hi::Float64
end
SphereStats() = SphereStats(0.0, 0.0, 0.0, Inf, -Inf)
function sphere_add!(s::SphereStats, x::Real)
    isnan(x) && return
    s.n += 1; s.sum += x; s.sum2 += x * x; s.lo = min(s.lo, x); s.hi = max(s.hi, x)
end
sphere_add!(s::SphereStats, v::AbstractVector) = foreach(x -> sphere_add!(s, x), v)
sphere_mean(s::SphereStats) = s.n > 0 ? s.sum / s.n : NaN
sphere_rms(s::SphereStats) = s.n > 0 ? sqrt(abs(s.sum2 / s.n - sphere_mean(s) * sphere_mean(s))) : NaN
sphere_print(s::SphereStats, title) = @printf("%s: %.0f values, mean %.10g, rms %.10g, min %.10g, max %.10g\n", title, s.n,
                                              sphere_mean(s), sphere_rms(s), s.lo, s.hi)
mutable struct SphereHist  # ROOT's TH1D: bin 0 the underflow, nbins + 1 the overflow, its statistics from in-range fills
    nbins::Int; xmin::Float64; xmax::Float64; bins::Vector{Float64}; entries::Float64
    sumw::Float64; sumwx::Float64; sumwx2::Float64
end
SphereHist(n, lo, hi) = SphereHist(n, lo, hi, zeros(n + 2), 0.0, 0.0, 0.0, 0.0)
function sphere_fill!(h::SphereHist, x::Real, w::Real)
    isnan(x) && return
    h.entries += 1
    bin = x < h.xmin ? 0 : x >= h.xmax ? h.nbins + 1 : 1 + Int(trunc(h.nbins * (x - h.xmin) / (h.xmax - h.xmin)))
    h.bins[bin + 1] += w
    if 1 <= bin <= h.nbins
        h.sumw += w; h.sumwx += w * x; h.sumwx2 += w * x * x
    end
end
sphere_fill!(h::SphereHist, v::AbstractVector, w::Real) = foreach(x -> sphere_fill!(h, x, w), v)
mutable struct SphereOut
    graph::String; events::Int; cells::Vector{Pair{String,String}}; probes::String
end
SphereOut(graph, events) = SphereOut(graph, events, Pair{String,String}[], "")
sphere_json(x::Real) = isfinite(x) ? @sprintf("%.17g", x) : "null"
sphere_json(s::AbstractString) = "\"" * replace(String(s), "\\" => "\\\\", "\"" => "\\\"", "\n" => "\\n") * "\""
sphere_value!(o::SphereOut, id, title, v) = push!(o.cells, id => "{\"kind\":\"value\",\"title\":$(sphere_json(title)),\"value\":$(sphere_json(Float64(v)))}")
sphere_stats!(o::SphereOut, id, title, s::SphereStats) = push!(o.cells, id => string("{\"kind\":\"stats\",\"title\":", sphere_json(title),
    ",\"count\":", sphere_json(s.n), ",\"mean\":", sphere_json(sphere_mean(s)), ",\"rms\":", sphere_json(sphere_rms(s)),
    ",\"min\":", sphere_json(s.lo), ",\"max\":", sphere_json(s.hi), "}"))
function sphere_hist!(o::SphereOut, id, title, h::SphereHist)
    mean = h.sumw != 0 ? h.sumwx / h.sumw : 0.0
    rms = h.sumw != 0 ? sqrt(abs(h.sumwx2 / h.sumw - mean * mean)) : 0.0
    push!(o.cells, id => string("{\"kind\":\"hist\",\"title\":", sphere_json(title), ",\"bins\":[", join(sphere_json.(h.bins), ","),
        "],\"xmin\":", sphere_json(h.xmin), ",\"xmax\":", sphere_json(h.xmax), ",\"entries\":", sphere_json(h.entries),
        ",\"mean\":", sphere_json(mean), ",\"rms\":", sphere_json(rms), "}"))
end
function sphere_write(o::SphereOut, provenance::AbstractString)
    path = get(ENV, "SPHERE_GRAPH_OUT", o.graph * ".out.json")
    open(path, "w") do fh
        print(fh, "{\"graph\":", sphere_json(o.graph), ",\"language\":\"julia\",\"events\":", o.events, ",\"cells\":{",
              join([sphere_json(k) * ":" * v for (k, v) in o.cells], ","), "},\"probes\":{", o.probes, "},\"provenance\":",
              provenance, "}\n")
    end
end
# What flows on each arrow that carries numbers: its statistics in the order of the events, its quantiles at the nearest
# rank (the 99.5 % one rounded up, so that [0.5 %, 99.5 %] holds 99 % of the values at least, all of a small sample), a
# histogram of 20 bins between those two; the same arithmetic in every language.
mutable struct SphereProbe
    calls::Float64; n::Float64; sum::Float64; sum2::Float64; lo::Float64; hi::Float64; missing::Float64; integers::Bool
    kept::Vector{Float64}
end
SphereProbe() = SphereProbe(0.0, 0.0, 0.0, 0.0, Inf, -Inf, 0.0, true, Float64[])
SphereProbes(n) = [SphereProbe() for _ in 1:n]
function sphere_probe_one!(o::SphereProbe, x::Real)
    x = Float64(x)
    if !isfinite(x)
        o.missing += 1
        return
    end
    o.n += 1; o.sum += x; o.sum2 += x * x; o.lo = min(o.lo, x); o.hi = max(o.hi, x)
    x != floor(x) && (o.integers = false)
    length(o.kept) < 200000 && push!(o.kept, x)
    return
end
sphere_probe!(p, k, x::Real) = (o = p[k]; o.calls += 1; sphere_probe_one!(o, x))
sphere_probe!(p, k, v::AbstractVector) = (o = p[k]; o.calls += 1; foreach(x -> sphere_probe_one!(o, x), v))
function sphere_probes_json(p, names)
    parts = String[]
    for (k, a) in enumerate(p)
        s = sort(a.kept)
        mean = a.n > 0 ? a.sum / a.n : NaN
        rms = a.n > 0 ? sqrt(abs(a.sum2 / a.n - mean * mean)) : NaN
        at(q) = isempty(s) ? NaN : s[floor(Int, q * (length(s) - 1)) + 1]
        up(q) = isempty(s) ? NaN : s[ceil(Int, q * (length(s) - 1)) + 1]
        lo = NaN; hi = NaN; under = 0.0; over = 0.0; bins = zeros(20)
        if !isempty(s)
            lo = at(0.005); hi = up(0.995)
            if !(hi > lo)
                lo = at(0.005) - 0.5; hi = at(0.005) + 0.5
            end
            for x in a.kept
                if x < lo
                    under += 1
                elseif x > hi
                    over += 1
                else
                    i = floor(Int, (x - lo) / (hi - lo) * 20.0)
                    bins[min(i, 19) + 1] += 1
                end
            end
        end
        push!(parts, string(sphere_json(names[k]), ":{\"calls\":", sphere_json(a.calls), ",\"count\":", sphere_json(a.n),
            ",\"missing\":", sphere_json(a.missing), ",\"mean\":", sphere_json(mean), ",\"rms\":", sphere_json(rms),
            ",\"min\":", sphere_json(a.lo), ",\"max\":", sphere_json(a.hi), ",\"q005\":", sphere_json(at(0.005)),
            ",\"q25\":", sphere_json(at(0.25)), ",\"q50\":", sphere_json(at(0.5)), ",\"q75\":", sphere_json(at(0.75)),
            ",\"q995\":", sphere_json(up(0.995)), ",\"integers\":", (a.integers && a.n > 0) ? "true" : "false",
            ",\"lo\":", sphere_json(lo), ",\"hi\":", sphere_json(hi), ",\"under\":", sphere_json(under),
            ",\"over\":", sphere_json(over), ",\"bins\":[", join(sphere_json.(bins), ","), "]}"))
    end
    return join(parts, ",")
end
# ---- Sphere's gateway: the cells Julia cannot reach run in the Python of WSL that holds their modules -----------------
const SPHERE_SESSION = @SESSION@
sphere_hub(code; arrays...) = SphereSNN.hub(@HUBNAMES@ * "\n" * code; session = SPHERE_SESSION, arrays...)
sphere_num(x) = x === nothing ? NaN : x isa Number ? Float64(x) : Float64(first(x))
function sphere_fetch_rows(name)
    n = Int(sphere_num(sphere_hub("numpy.array([len($name)], dtype=float)")))
    n == 0 ? zeros(0, 6) : reshape(Float64.(sphere_hub("numpy.ascontiguousarray($name, dtype=float).reshape(-1, 6)")), n, 6)
end
function sphere_fetch_numbers(name)
    n = Int(sphere_num(sphere_hub("numpy.array([len($name)], dtype=float)")))
    n == 0 ? Float64[] : vec(Float64.(sphere_hub("numpy.asarray($name, dtype=float).ravel()")))
end
sphere_fetch_number(name) = sphere_num(sphere_hub("numpy.array([float($name)])"))
sphere_send_rows(r) = size(r, 1) == 0 ? zeros(1, 6) : Matrix{Float64}(r)
'''

# The Python of a gateway session, for the cells Julia reaches through it.
HUB_PRELUDE = PRELUDE["python"].replace("@IMPORTS@", "").replace("import numpy as np", "import numpy as np\nimport numpy")


# ======================================================================================================================
# Expressions: one small language for decisions and expressions, written in C++, Python and Julia
# ======================================================================================================================

FUNCTIONS_OF = {
    "abs": ("std::abs", "abs", "abs"), "sqrt": ("std::sqrt", "math.sqrt", "sqrt"), "exp": ("std::exp", "math.exp", "exp"),
    "log": ("std::log", "math.log", "log"), "log10": ("std::log10", "math.log10", "log10"), "sin": ("std::sin", "math.sin", "sin"),
    "cos": ("std::cos", "math.cos", "cos"), "tan": ("std::tan", "math.tan", "tan"), "asin": ("std::asin", "math.asin", "asin"),
    "acos": ("std::acos", "math.acos", "acos"), "atan": ("std::atan", "math.atan", "atan"),
    "atan2": ("std::atan2", "math.atan2", "atan"), "sinh": ("std::sinh", "math.sinh", "sinh"), "cosh": ("std::cosh", "math.cosh", "cosh"),
    "tanh": ("std::tanh", "math.tanh", "tanh"), "pow": ("sphere_pow", "sphere_pow", "sphere_pow"), "mod": ("sphere_mod", "sphere_mod", "sphere_mod"),
    "min": ("std::fmin", "min", "min"), "max": ("std::fmax", "max", "max"), "floor": ("std::floor", "math.floor", "floor"),
    "ceil": ("std::ceil", "math.ceil", "ceil"), "hypot": ("sphere_hypot", "sphere_hypot", "sphere_hypot"),
    "isnan": ("std::isnan", "math.isnan", "isnan"), "len": ("sphere_len", "sphere_len", "sphere_len"),
    "pt": ("sphere_pt", "sphere_pt", "sphere_pt"), "eta": ("sphere_eta", "sphere_eta", "sphere_eta"),
    "phi": ("sphere_phi", "sphere_phi", "sphere_phi"), "m": ("sphere_m", "sphere_m", "sphere_m"), "e": ("sphere_e", "sphere_e", "sphere_e"),
    "px": ("sphere_px", "sphere_px", "sphere_px"), "py": ("sphere_py", "sphere_py", "sphere_py"), "pz": ("sphere_pz", "sphere_pz", "sphere_pz"),
    "pid": ("sphere_pid", "sphere_pid", "sphere_pid"), "charge": ("sphere_charge_of", "sphere_charge_of", "sphere_charge_of"),
}
CONSTANTS = {"pi": ("SPHERE_PI",) * 3, "nan": ("SPHERE_NAN",) * 3, "NaN": ("SPHERE_NAN",) * 3,
             "true": ("true", "True", "true"), "false": ("false", "False", "false")}
LANG_INDEX = {"cpp": 0, "python": 1, "julia": 2}
TOKEN = re.compile(r"\s*(?:(\d+\.?\d*(?:[eE][-+]?\d+)?|\.\d+(?:[eE][-+]?\d+)?)|([A-Za-z_]\w*)|(&&|\|\||==|!=|<=|>=|[-+*/()<>!,]))")


class Expression:
    """The small language of decisions and expressions: numbers, names, + - * /, comparisons, && || ! (and, or, not),
    and the functions above; parsed once, written in each language fully parenthesised."""

    def __init__(self, text, names):
        self.text, self.names = text, set(names)
        self.tokens, pos = [], 0
        while pos < len(text):
            m = TOKEN.match(text, pos)
            if not m or m.end() == pos:
                if text[pos:].strip() == "":
                    break
                raise GraphError("cannot read %r in the expression %r" % (text[pos:pos + 10], text))
            num, name, op = m.groups()
            self.tokens.append(("num", num) if num else ("name", name) if name else ("op", op))
            pos = m.end()
        self.at = 0
        self.tree = self._or()
        if self.at != len(self.tokens):
            raise GraphError("the expression %r does not end where it should (near %r)" % (text, self.tokens[self.at][1]))

    def _peek(self, *values):
        t = self.tokens[self.at] if self.at < len(self.tokens) else None
        return t is not None and (t[1] in values or (t[0] == "name" and t[1] in values))

    def _take(self):
        t = self.tokens[self.at]
        self.at += 1
        return t

    def _or(self):
        node = self._and()
        while self._peek("||", "or"):
            self._take()
            node = ("or", node, self._and())
        return node

    def _and(self):
        node = self._not()
        while self._peek("&&", "and"):
            self._take()
            node = ("and", node, self._not())
        return node

    def _not(self):
        if self._peek("!", "not"):
            self._take()
            return ("not", self._not())
        return self._cmp()

    def _cmp(self):
        node = self._add()
        if self._peek("==", "!=", "<", "<=", ">", ">="):
            op = self._take()[1]
            node = ("cmp", op, node, self._add())
        return node

    def _add(self):
        node = self._mul()
        while self._peek("+", "-"):
            op = self._take()[1]
            node = ("bin", op, node, self._mul())
        return node

    def _mul(self):
        node = self._unary()
        while self._peek("*", "/"):
            op = self._take()[1]
            node = ("bin", op, node, self._unary())
        return node

    def _unary(self):
        if self._peek("-", "+"):
            op = self._take()[1]
            return ("neg", self._unary()) if op == "-" else self._unary()
        return self._primary()

    def _primary(self):
        if self.at >= len(self.tokens):
            raise GraphError("the expression %r ends too soon" % self.text)
        kind, value = self._take()
        if kind == "num":
            return ("num", value)
        if kind == "op" and value == "(":
            node = self._or()
            if not self._peek(")"):
                raise GraphError("a ( is not closed in %r" % self.text)
            self._take()
            return node
        if kind == "name":
            if self._peek("("):
                if value not in FUNCTIONS_OF:
                    raise GraphError("%r is no function of the expressions (%s)" % (value, ", ".join(sorted(FUNCTIONS_OF))))
                self._take()
                args = []
                if not self._peek(")"):
                    args.append(self._or())
                    while self._peek(","):
                        self._take()
                        args.append(self._or())
                if not self._peek(")"):
                    raise GraphError("a ( is not closed in %r" % self.text)
                self._take()
                return ("call", value, args)
            if value in CONSTANTS:
                return ("const", value)
            if value not in self.names:
                raise GraphError("%r in %r is none of the decision's inputs (%s)" % (value, self.text, ", ".join(sorted(self.names))))
            return ("var", value)
        raise GraphError("unexpected %r in %r" % (value, self.text))

    def write(self, lang, var):
        i = LANG_INDEX[lang]

        def w(n):
            k = n[0]
            if k == "num":
                v = n[1]
                if lang == "cpp" and not re.search(r"[.eE]", v):
                    v += ".0"
                return v
            if k == "const":
                return CONSTANTS[n[1]][i]
            if k == "var":
                return var(n[1])
            if k == "call":
                return "%s(%s)" % (FUNCTIONS_OF[n[1]][i], ", ".join(w(a) for a in n[2]))
            if k == "neg":
                return "(-%s)" % w(n[1])
            if k == "not":
                return "(not %s)" % w(n[1]) if lang == "python" else "(!%s)" % w(n[1])
            if k in ("and", "or"):
                op = {"python": k}.get(lang, "&&" if k == "and" else "||")
                return "(%s %s %s)" % (w(n[1]), op, w(n[2]))
            if k in ("bin", "cmp"):
                return "(%s %s %s)" % (w(n[2]), n[1], w(n[3]))
            raise GraphError("cannot write %r" % (n,))
        return w(self.tree)


# ======================================================================================================================
# The graph: read, checked, its cells placed
# ======================================================================================================================

def _kind_of(cell):
    k = KIND.get(cell.get("kind"))
    if k is None:
        raise GraphError("no cell of kind %r" % cell.get("kind"), cell.get("id"))
    return k


def ports(cell, side):
    """The inputs or outputs of a cell: its kind's, or its own for a code cell."""
    k = _kind_of(cell)
    if k.get("custom"):
        return list((cell.get("ports") or {}).get(side, []))
    return list(k.get(side, []))


def role_of(cell):
    k = _kind_of(cell)
    return cell.get("role") if k.get("custom") and cell.get("role") in ROLES else k["role"]


def param(cell, name):
    k = _kind_of(cell)
    for p in k.get("params", []):
        if p["name"] == name:
            return (cell.get("params") or {}).get(name, p.get("default"))
    return (cell.get("params") or {}).get(name)


def load(path):
    with open(snn.native(path), encoding="utf-8") as fh:
        g = json.load(fh)
    if g.get("format") != FORMAT:
        raise GraphError("%s is not a Sphere graph (format %r)" % (path, g.get("format")))
    g.setdefault("name", os.path.splitext(os.path.basename(path))[0])
    g.setdefault("events", 100)
    g.setdefault("seed", 12345)
    g.setdefault("cells", [])
    g.setdefault("wires", [])
    g["_path"] = os.path.abspath(snn.native(path))
    return g


def _ident(text):
    s = re.sub(r"\W", "_", str(text))
    return s if re.match(r"[A-Za-z_]", s) else "c" + s


def _split(end):
    cell, _, port = str(end).partition(".")
    return cell, port


def _accepts(wanted, given):
    if wanted == given:
        return True
    if given in TYPES.get(wanted, {}).get("accepts", []):
        return True
    return LAYOUT_ALIKE.get(wanted) is not None and LAYOUT_ALIKE.get(wanted) == LAYOUT_ALIKE.get(given)


class Plan:
    """A graph checked and placed: every cell's context (top level, a branch, a loop, an error handler), what feeds
    every input, the order of everything."""

    def __init__(self, g):
        self.g = g
        self.cells = {}
        for c in g["cells"]:
            cid = _ident(c.get("id", ""))
            if cid in self.cells:
                raise GraphError("two cells are called %s" % cid, cid)
            c["id"] = cid
            self.cells[cid] = c
            _kind_of(c)
        self.order = [c["id"] for c in g["cells"]]
        self.index = {cid: i for i, cid in enumerate(self.order)}
        self.feeds = {}        # (cell, input) -> [(from cell, from port, wire)]
        self.control = {}      # cell -> ("branch", decision, n) | ("loop", "cell.port") | ("handler", cell)
        self.branches = {}     # decision -> [(function, condition, [cells])]
        self.loops = {}        # "cell.port" -> [(target cell, target port)]
        self.handlers = {}     # cell -> [cells]
        self.after = {}        # cell -> cells it must come after (green arrows)
        for w in g["wires"]:
            self._wire(w)
        for d, branches in self.branches.items():
            fns = [b[0] for b in branches]
            if fns.count("if") != 1:
                raise GraphError("the decision %s needs one yellow 'if' arrow (it has %d)" % (d, fns.count("if")), d)
            if fns.count("else") > 1:
                raise GraphError("the decision %s has more than one 'else' arrow" % d, d)
            branches.sort(key=lambda b: {"if": 0, "elif": 1, "else": 2}[b[0]])
            for n, (fn, cond, targets) in enumerate(branches):
                for t in targets:
                    self._control(t, ("branch", d, n))
        for key, targets in self.loops.items():
            for t, _ in targets:
                self._control(t, ("loop", key))
        for s, targets in self.handlers.items():
            for t in targets:
                self._control(t, ("handler", s))
        self._check_inputs()
        self.topo = self._topological()
        self.context = {}
        for cid in self.topo:
            self.context[cid] = self._context(cid)

    # ---- arrows ------------------------------------------------------------------------------------------------------
    def _wire(self, w):
        fn = w.get("function", "data")
        if fn not in FUNCTIONS:
            raise GraphError("an arrow does %r, which no arrow does (%s)" % (fn, ", ".join(FUNCTIONS)), wire=w.get("id"))
        a, ap = _split(w.get("from", ""))
        b, bp = _split(w.get("to", ""))
        a, b = _ident(a), _ident(b)
        for x in (a, b):
            if x not in self.cells:
                raise GraphError("an arrow reaches %s, which is no cell of the graph" % x, wire=w.get("id"))
        if fn == "data":
            out = {p["name"]: p for p in ports(self.cells[a], "outputs")}
            inp = {p["name"]: p for p in ports(self.cells[b], "inputs")}
            if ap not in out:
                raise GraphError("%s has no output %r" % (a, ap), a, w.get("id"))
            if bp not in inp:
                raise GraphError("%s has no input %r" % (b, bp), b, w.get("id"))
            if not _accepts(inp[bp]["type"], out[ap]["type"]):
                raise GraphError("%s.%s gives %s, %s.%s takes %s" % (a, ap, out[ap]["type"], b, bp, inp[bp]["type"]), b, w.get("id"))
            self.feeds.setdefault((b, bp), []).append((a, ap, w))
        elif fn in ("if", "elif", "else"):
            if role_of(self.cells[a]) != "decision":
                raise GraphError("a yellow arrow (%s) leaves %s, which is no decision" % (fn, a), a, w.get("id"))
            cond = (w.get("condition") or "").strip()
            if fn != "else" and not cond:
                raise GraphError("the '%s' arrow from %s needs its condition" % (fn, a), a, w.get("id"))
            names = [p["name"] for p in ports(self.cells[a], "inputs")]
            if fn != "else":
                Expression(cond, names)
            br = self.branches.setdefault(a, [])
            same = next((x for x in br if x[0] == fn and x[1] == cond), None)
            if same:
                same[2].append(b)
            else:
                br.append((fn, cond, [b]))
        elif fn == "foreach":
            out = {p["name"]: p for p in ports(self.cells[a], "outputs")}
            if ap not in out or "element" not in TYPES.get(out[ap]["type"], {}):
                raise GraphError("an orange arrow leaves a collection: %s.%s is not one" % (a, ap), a, w.get("id"))
            inp = {p["name"]: p for p in ports(self.cells[b], "inputs")}
            if bp not in inp:
                raise GraphError("%s has no input %r for the orange arrow" % (b, bp), b, w.get("id"))
            elem = TYPES[out[ap]["type"]]["element"]
            if not _accepts(inp[bp]["type"], elem):
                raise GraphError("each element of %s.%s is a %s, %s.%s takes %s" % (a, ap, elem, b, bp, inp[bp]["type"]), b, w.get("id"))
            self.loops.setdefault("%s.%s" % (a, ap), []).append((b, bp))
            self.feeds.setdefault((b, bp), []).append(("@loop", "%s.%s" % (a, ap), w))
        elif fn == "then":
            self.after.setdefault(b, []).append(a)
        elif fn == "onerror":
            self.handlers.setdefault(a, []).append(b)

    def _control(self, cell, ctl):
        if cell in self.control and self.control[cell] != ctl:
            raise GraphError("%s is reached by two arrows of control (%s and %s): give it one" % (cell, self.control[cell][0], ctl[0]), cell)
        self.control[cell] = ctl

    def _check_inputs(self):
        for cid, c in self.cells.items():
            for p in ports(c, "inputs"):
                given = self.feeds.get((cid, p["name"]), [])
                if not given and not p.get("optional"):
                    raise GraphError("%s needs an arrow into its input %r (%s)" % (cid, p["name"], p["type"]), cid)

    # ---- order -------------------------------------------------------------------------------------------------------
    def producers(self, cid):
        """The cells whose values a cell reads: through gray arrows, or the collection an orange arrow runs over."""
        out = []
        for (b, _), feeds in self.feeds.items():
            if b == cid:
                for a, key, _ in feeds:
                    out.append(_split(key)[0] if a == "@loop" else a)
        return out

    def deps(self, cid):
        d = set(self.producers(cid)) | set(self.after.get(cid, []))
        ctl = self.control.get(cid)
        if ctl:
            d.add(ctl[1] if ctl[0] != "loop" else _split(ctl[1])[0])
        return d

    def _topological(self):
        seen, done, out = set(), set(), []

        def visit(c, path):
            if c in done:
                return
            if c in seen:
                cycle = path[path.index(c):] + [c]
                raise GraphError("the arrows make a cycle: %s" % " -> ".join(cycle), c)
            seen.add(c)
            for d in sorted(self.deps(c), key=lambda x: self.index.get(x, 0)):
                visit(d, path + [c])
            done.add(c)
            out.append(c)
        for c in self.order:
            visit(c, [])
        return out

    def scope(self, cid):
        return "setup" if role_of(self.cells[cid]) == "prepare" else "event"

    def _context(self, cid):
        ctl = self.control.get(cid)
        if ctl:
            head = ctl[1] if ctl[0] != "loop" else _split(ctl[1])[0]
            return self.context[head] + (ctl,)
        ctxs = [self.context[p] for p in self.producers(cid) + self.after.get(cid, []) if self.scope(p) == "event"]
        if not ctxs:
            return ()
        common = ctxs[0]
        for x in ctxs[1:]:
            k = 0
            while k < len(common) and k < len(x) and common[k] == x[k]:
                k += 1
            common = common[:k]
        return common


# ======================================================================================================================
# Libraries: each cell's, found (auto), named (manual) or both (mixed)
# ======================================================================================================================

_CACHE = {}


def _cached(key, make, seconds=60.0):
    """A value made at most once a minute in a cortex kept running (the window's, 'serve'): the network read again from
    WSL's /mnt took half a second each time, and a program read back writes the program several times."""
    now = time.time()
    hit = _CACHE.get(key)
    if hit is not None and now - hit[0] < seconds:
        return hit[1]
    value = make()
    _CACHE[key] = (now, value)
    return value


def _api():
    try:
        return _cached("api", lambda: snn.api_index(_cached("detect", lambda: snn.detect(local=True))))
    except Exception:
        return {}


def found_libraries(text, lang, idx):
    """The libraries code names, read in it: C++ classes and namespaces through the network's API index (TH1D -> ROOT,
    TH1D.h), Python modules by the names code takes from them, Julia's packages by name. (lines, neurons, why)."""
    lines, neurons, why = [], [], {}
    if lang == "cpp":
        for inc in re.findall(r'^\s*#\s*include\s*[<"]([^>"]+)[>"]', text, re.M):
            for pattern, n in snn.INCLUDE_NEURONS:
                if re.search(pattern, inc):
                    neurons.append(n)
                    why[n] = "#include <%s>" % inc
                    break
        classes, spaces = idx.get("classes", {}), idx.get("namespaces", {})
        inner = re.compile(r"(^|/)(detail|details|internal|impl|eigen\d*|src)/", re.I)
        for name in sorted(set(re.findall(r"\b[A-Za-z_]\w*(?:::\w+)*", re.sub(r'"(?:\\.|[^"\\])*"', '""', text)))):
            parts = name.split("::")
            hit = None
            # A class is read by its name only where the name is the library's own: qualified by a namespace of a
            # neuron (fastjet::ClusterSequence), or spelled as ROOT, Geant4 and RooFit spell theirs (TH1D, G4Box,
            # RooRealVar); a word like Matrix or Event names a class in too many libraries to say which.
            owner_ns = spaces.get(parts[0]) if len(parts) > 1 else None
            if len(parts) > 1 and owner_ns:
                for owner, header, _ in classes.get(parts[-1], []):
                    if owner == owner_ns and not inner.search(header):
                        hit = (owner, header)
                        break
            elif len(parts) == 1 and re.match(r"^(T[A-Z]\w+|G4[A-Z]\w*|Roo[A-Z]\w+)$", name):
                for owner, header, _ in classes.get(name, []):
                    if not inner.search(header):
                        hit = (owner, header)
                        break
            if hit:
                line = "#include <%s>" % hit[1]
                if line not in lines:
                    lines.append(line)
                if hit[0] not in neurons:
                    neurons.append(hit[0])
                    why[hit[0]] = "%s (%s)" % (name, hit[1])
            elif len(parts) > 1 and parts[0] in spaces and spaces[parts[0]] not in neurons:
                neurons.append(spaces[parts[0]])
                why[spaces[parts[0]]] = "namespace %s" % parts[0]
        for pattern, n in snn.CODE_NEURONS:
            if n not in neurons and re.search(pattern, text):
                neurons.append(n)
                why[n] = "uses %s" % pattern
    elif lang == "python":
        mods = dict(idx.get("modules", {}))
        mods.update(snn.PY_MODULE_NEURONS)
        for name in sorted(set(re.findall(r"\b([A-Za-z_]\w*)\.", text))):
            if name in mods:
                line = "import %s" % name
                if line not in lines:
                    lines.append(line)
                if mods[name] not in neurons:
                    neurons.append(mods[name])
                    why[mods[name]] = "%s." % name
    else:
        for name in sorted(set(re.findall(r"\b([A-Z]\w*)\.", text))):
            if name in snn.JULIA_PACKAGES:
                lines.append("using %s" % name)
                neurons.append(snn.JULIA_PACKAGES[name])
                why[snn.JULIA_PACKAGES[name]] = "%s." % name
    return lines, neurons, why


def cell_libraries(cell, lang, code_text, idx):
    """The lines a cell's code needs at the top of its program, and its neurons, as its mode says."""
    k = _kind_of(cell)
    lib = cell.get("libraries") or {}
    mode = lib.get("mode", "auto")
    key = {"cpp": "includes", "python": "imports", "julia": "using"}[lang]
    base = list((k.get("includes") or {}).get(lang, []) if lang == "cpp" else (k.get("imports") or {}).get(lang, []))
    base = ["#include <%s>" % h for h in base] if lang == "cpp" else base
    own = [l.strip() for l in lib.get(key, []) if l.strip()]
    if lang == "cpp":
        own = [l if l.startswith("#") else "#include <%s>" % l for l in own]
    elif lang == "python":
        own = [l if l.startswith(("import ", "from ")) else "import %s" % l for l in own]
    else:
        own = [l if l.startswith(("using ", "import ")) else "using %s" % l for l in own]
    # The cells of the catalog say what they include; what is read in code is the user's code of a code cell.
    reads = mode in ("auto", "mixed") and k.get("custom")
    found, neurons, why = found_libraries(code_text, lang, idx) if reads else ([], [], {})
    lines = base + (own if mode in ("manual", "mixed") else []) + found
    seen, out = set(), []
    for l in lines:
        if l not in seen:
            seen.add(l)
            out.append(l)
    named = [n for n in lib.get("neurons", [])] if mode in ("manual", "mixed") else []
    mod = k.get("module")
    allneurons = [mod] if mod and mod != "sphere" else []
    for n in named + neurons:
        if n not in allneurons:
            allneurons.append(n)
    reason = {n: why.get(n, "named in the cell" if n in named else "the cell's module") for n in allneurons}
    return {"mode": mode, "lines": out, "neurons": allneurons, "why": reason}


# ======================================================================================================================
# Writing the program
# ======================================================================================================================

class Text:
    """Lines of a program and the cell each comes from."""

    def __init__(self, indent):
        self.lines, self.owners, self.indent = [], [], indent

    def add(self, text, depth=0, cell=None):
        for line in str(text).split("\n"):
            self.lines.append((self.indent * depth + line) if line.strip() else "")
            self.owners.append(cell)

    def ranges(self, offset=0):
        out = {}
        for i, c in enumerate(self.owners):
            if c:
                out.setdefault(c, []).append(i + 1 + offset)
        return {c: [min(v), max(v)] for c, v in out.items()}


def _literal(value, ptype, lang, choices=None):
    if ptype == "choice":
        entry = (choices or {}).get(value) or next(iter((choices or {}).values()), {})
        return entry.get(lang, str(value))
    if ptype == "bool":
        b = bool(value) if not isinstance(value, str) else value.strip().lower() in ("1", "true", "yes", "on")
        return {"cpp": "true" if b else "false", "python": "True" if b else "False", "julia": "true" if b else "false"}[lang]
    if ptype == "integer":
        try:
            return str(int(float(value)))
        except (TypeError, ValueError):
            raise GraphError("%r is not an integer" % (value,))
    if ptype == "number":
        try:
            x = float(value)
        except (TypeError, ValueError):
            raise GraphError("%r is not a number" % (value,))
        if math.isnan(x):
            return "SPHERE_NAN"
        s = repr(x)
        return s if lang != "julia" or "e" in s or "." in s else s + ".0"
    s = str(value if value is not None else "")
    if lang == "python":
        return repr(s)
    out = s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n")
    if lang == "julia":
        out = out.replace("$", "\\$")
    return "\"%s\"" % out


class Writer:
    """One graph written in one language."""

    def __init__(self, plan, lang, island_path=None, hub_dir=None):
        self.plan, self.lang = plan, lang
        self.g = plan.g
        self.island_path = island_path
        self.hub_dir = hub_dir
        self.indent = {"cpp": "   ", "python": "    ", "julia": "    "}[lang]
        self.idx = _api() if lang in ("cpp", "python") else {}
        self.libraries = {}
        self.hub = set()           # Julia: the cells it reaches through the gateway
        self.island = []           # the cells built into the C++ library of the Python or Julia program
        self.warnings = []
        for cid in plan.order:
            c = plan.cells[cid]
            k = _kind_of(c)
            if self._code(c) or k["kind"] == "flow.decision":
                pass
            elif lang == "julia" and self._code(c, "python"):
                self.hub.add(cid)       # Julia reaches it through the gateway, in the Python that holds its module
            elif k.get("custom"):
                raise GraphError("the code cell %s has no %s code%s" % (cid, {"cpp": "C++", "python": "Python", "julia": "Julia"}[lang],
                                 " (nor Python, which Julia would reach through the gateway)" if lang == "julia" else ""), cid)
            else:
                raise GraphError("%s (%s) is not written in %s" % (cid, k["title"], lang), cid)
            if lang in ("python", "julia") and k.get("island"):
                self.island.append(cid)
        self.collect = {}          # (producer, port) -> name of the numbers gathered across its loop
        self.merged = {}           # (consumer, input) -> merged variable
        # what flows on each arrow carrying numbers, as its consumer receives it (placed by _plan_probes)
        self.probe_arrows = []     # (producer, port, consumer, input, site), in the same order in every language
        self.probed_ports = set()  # (producer, port) whose numbers a probe records

    # ---- the code of a cell --------------------------------------------------------------------------------------------
    def _code(self, cell, lang=None):
        lang = lang or self.lang
        k = _kind_of(cell)
        if k.get("custom"):
            own = (cell.get("code") or {}).get(lang) or {}
            return own if any((own.get(s) or "").strip() for s in ("global", "setup", "event", "end")) else {}
        return (k.get("code") or {}).get(lang) or {}

    def var(self, cid, port):
        return "v_%s_%s" % (cid, _ident(port))

    def input_expr(self, cid, port, ptype, lang=None):
        lang = lang or self.lang
        feeds = self.plan.feeds.get((cid, port), [])
        if not feeds:
            default = {"number": "SPHERE_NAN", "numbers": {"cpp": "std::vector<double>()", "python": "[]", "julia": "Float64[]"}[lang],
                       "values": "SPHERE_NAN"}.get(ptype)
            if default is None:
                default = {"cpp": "SphereParticles()", "python": "sphere_none()", "julia": "sphere_none()"}[lang]
            return default
        if len(feeds) > 1:
            return self.merged.setdefault((cid, port), "m_%s_%s" % (cid, _ident(port)))
        a, ap, _ = feeds[0]
        if a == "@loop":
            return "e_" + _ident(ap)
        if (a, ap) in self.collect and not self._inside_loop_of(cid, a):
            return self.collect[(a, ap)]
        return self.var(a, ap)

    def _inside_loop_of(self, consumer, producer):
        pc, cc = self.plan.context.get(producer, ()), self.plan.context.get(consumer, ())
        loops = [x for x in pc if x[0] == "loop"]
        return all(l in cc for l in loops)

    def expand(self, template, cell, julia_hub=False):
        cid = cell["id"]
        k = _kind_of(cell)
        lang = "python" if julia_hub else self.lang
        inputs = {p["name"]: p for p in ports(cell, "inputs")}
        outputs = {p["name"]: p for p in ports(cell, "outputs")}
        pdefs = {p["name"]: p for p in k.get("params", [])}

        def has(port):
            return bool(self.plan.feeds.get((cid, port)))
        template = re.sub(r"\$\{if:(\w+)\}(.*?)\$\{endif\}", lambda m: m.group(2) if has(m.group(1)) else "", template, flags=re.S)

        def sub(m):
            what, arg = m.group(1), m.group(2) or ""
            if what == "id":
                return cid
            if what == "index":
                return str(self.plan.index[cid])
            if what == "seed":
                return str(int(self.g.get("seed", 12345)))
            if what == "events":
                return str(int(self.g.get("events", 100)))
            if what == "graph":
                return _ident(self.g["name"])
            if what == "out":
                if arg not in outputs:
                    raise GraphError("the code of %s names an output %r it does not have" % (cid, arg), cid)
                return self.var(cid, arg)
            if what == "in":
                name, _, fallback = arg.partition("|")
                if name not in inputs:
                    raise GraphError("the code of %s names an input %r it does not have" % (cid, name), cid)
                if fallback and not has(name):
                    return fallback
                if julia_hub:
                    return self._hub_input_name(cid, name)
                return self.input_expr(cid, name, inputs[name]["type"])
            if what == "p":
                pd = pdefs.get(arg)
                if pd is None:
                    raise GraphError("%s has no parameter %r" % (cid, arg), cid)
                return _literal(param(cell, arg), pd["type"], lang, pd.get("choices"))
            if what == "expr":
                text = str(param(cell, arg) or "")
                names = [p["name"] for p in ports(cell, "inputs")]
                e = Expression(text, names)
                body = e.write(lang, lambda n: self.input_expr(cid, n, inputs[n]["type"], lang))
                return {"cpp": "double%s", "python": "float%s", "julia": "Float64%s"}[lang] % ("(" + body + ")" if not body.startswith("(") else body)
            if what == "has":
                return _literal(has(arg), "bool", lang)
            if what == "src":
                port, _, pname = arg.partition(".")
                if not pname:
                    port, pname = arg, m.group(3)
                feeds = self.plan.feeds.get((cid, port), [])
                if not feeds:
                    return '""'
                src = self.plan.cells[feeds[0][0]]
                sk = _kind_of(src)
                pd = next((p for p in sk.get("params", []) if p["name"] == pname), {"type": "text"})
                return _literal(param(src, pname), pd["type"], lang, pd.get("choices"))
            if what == "island":
                return _literal(self.island_path or "", "text", lang)
            raise GraphError("the code of %s has an unknown ${%s}" % (cid, what), cid)
        return re.sub(r"\$\{(\w+)(?::([\w.|]+))?(?::(\w+))?\}", sub, template)

    # ---- Julia through the gateway -------------------------------------------------------------------------------------
    def _hub_input_name(self, cid, port):
        feeds = self.plan.feeds.get((cid, port), [])
        if not feeds:
            return "SPHERE_NAN"
        a, ap, _ = feeds[0]
        if a != "@loop" and a in self.hub:
            return self.var(a, ap)        # the producer lives in the same gateway session
        return "in_%s_%s" % (cid, _ident(port))

    def _hub_call(self, code, cell, out, depth, send=True):
        cid = cell["id"]
        args, prologue = [], []
        for p in ports(cell, "inputs") if send else []:
            feeds = self.plan.feeds.get((cid, p["name"]), [])
            if not feeds:
                continue
            a, ap, _ = feeds[0]
            if a != "@loop" and a in self.hub:
                continue
            name = "in_%s_%s" % (cid, _ident(p["name"]))
            expr = self.input_expr(cid, p["name"], p["type"], "julia")
            t = p["type"]
            given = t
            if a != "@loop":
                given = next((q["type"] for q in ports(self.plan.cells[a], "outputs") if q["name"] == ap), t)
            if given in ("particles", "jets"):
                args.append("%s = sphere_send_rows(%s), %s_n = [Float64(size(%s, 1))]" % (name, expr, name, expr))
                prologue.append("%s = numpy.asarray(%s, dtype=float).reshape(-1, 6)[:int(numpy.ravel(%s_n)[0])]" % (name, name, name))
            elif given in ("particle", "jet"):
                args.append("%s = collect(Float64, %s)" % (name, expr))
                prologue.append("%s = numpy.asarray(%s, dtype=float).ravel()" % (name, name))
            elif given == "numbers":
                args.append("%s = vcat(Float64.(%s), 0.0), %s_n = [Float64(length(%s))]" % (name, expr, name, expr))
                prologue.append("%s = list(numpy.ravel(%s)[:int(numpy.ravel(%s_n)[0])])" % (name, name, name))
            else:
                args.append("%s = [Float64(%s)]" % (name, expr))
                prologue.append("%s = float(numpy.ravel(%s)[0])" % (name, name))
        body = "\n".join(prologue + [code, "0"])
        call = "sphere_hub(%s%s)" % (_literal(body, "text", "julia"), ("; " + ", ".join(args)) if args else "")
        out.add(call, depth, cid)

    def _hub_fetch(self, cell, out, depth):
        cid = cell["id"]
        for p in ports(cell, "outputs"):
            # only what a Julia cell reads comes back: what stays in the gateway is read there
            readers = [b for (b, _), feeds in self.plan.feeds.items() for a, ap, _ in feeds if a == cid and ap == p["name"]]
            readers += [_split(key)[0] for key in self.plan.loops if key == "%s.%s" % (cid, p["name"])]
            readers += [d for d, branches in self.plan.branches.items() if any(
                a == cid for (b, _), feeds in self.plan.feeds.items() if b == d for a, _, _ in feeds)]
            if not any(r not in self.hub for r in readers) and (cid, p["name"]) not in self.probed_ports:
                continue                 # (the numbers an arrow carries come back too, for its probe)
            v = self.var(cid, p["name"])
            t = p["type"]
            if t in ("particles", "jets"):
                out.add("%s = sphere_fetch_rows(%s)" % (v, _literal(v, "text", "julia")), depth, cid)
            elif t == "numbers":
                out.add("%s = sphere_fetch_numbers(%s)" % (v, _literal(v, "text", "julia")), depth, cid)
            elif t == "number":
                out.add("%s = sphere_fetch_number(%s)" % (v, _literal(v, "text", "julia")), depth, cid)

    # ---- sections ------------------------------------------------------------------------------------------------------
    def section(self, cell, which, out, depth):
        cid = cell["id"]
        if self.lang == "julia" and cid in self.hub:
            code = self._code(cell, "python").get(which, "")
            if code.strip():
                self._hub_call(self.expand(code, cell, julia_hub=True), cell, out, depth, send=(which == "event"))
                # what a cell gives is fetched where it is made: a prepared value after setup, the others each event
                if (which == "setup") == (self.plan.scope(cid) == "setup") and which != "end":
                    self._hub_fetch(cell, out, depth)
            return
        code = self._code(cell).get(which, "")
        if not code.strip():
            return
        if _kind_of(cell).get("custom") and which == "event":
            self._custom_event(cell, code, out, depth)
            return
        out.add(self.expand(code, cell), depth, cid)

    def _custom_event(self, cell, code, out, depth):
        """A code cell's event code, written with its ports as plain names: its inputs given, its outputs taken back."""
        cid, lang = cell["id"], self.lang
        ins, outs = ports(cell, "inputs"), ports(cell, "outputs")
        typed = {"number": "double {n} = SPHERE_NAN;", "numbers": "std::vector<double> {n};", "particles": "SphereParticles {n};",
                 "jets": "SphereParticles {n};", "particle": "SphereP {n}{{}};", "jet": "SphereP {n}{{}};"}
        fresh = {"python": {"number": "SPHERE_NAN", "numbers": "[]", "particles": "sphere_none()", "jets": "sphere_none()",
                            "particle": "np.zeros(6)", "jet": "np.zeros(6)"},
                 "julia": {"number": "NaN", "numbers": "Float64[]", "particles": "sphere_none()", "jets": "sphere_none()",
                           "particle": "zeros(6)", "jet": "zeros(6)"}}
        body = self.expand(code, cell)
        if lang == "cpp":
            out.add("{", depth, cid)
            for p in ins:
                out.add("const auto &%s = %s;" % (_ident(p["name"]), self.input_expr(cid, p["name"], p["type"])), depth + 1, cid)
            for p in outs:
                out.add(typed.get(p["type"], typed["number"]).format(n=_ident(p["name"])), depth + 1, cid)
            out.add(body, depth + 1, cid)
            for p in outs:
                out.add("%s = %s;" % (self.var(cid, p["name"]), _ident(p["name"])), depth + 1, cid)
            out.add("}", depth, cid)
        elif lang == "python":
            for p in ins:
                out.add("%s = %s" % (_ident(p["name"]), self.input_expr(cid, p["name"], p["type"])), depth, cid)
            for p in outs:
                out.add("%s = %s" % (_ident(p["name"]), fresh["python"].get(p["type"], "SPHERE_NAN")), depth, cid)
            out.add(body, depth, cid)
            for p in outs:
                out.add("%s = %s" % (self.var(cid, p["name"]), _ident(p["name"])), depth, cid)
        else:
            binds = ["%s = %s" % (_ident(p["name"]), self.input_expr(cid, p["name"], p["type"])) for p in ins]
            binds += ["%s = %s" % (_ident(p["name"]), fresh["julia"].get(p["type"], "NaN")) for p in outs]
            out.add("let " + ", ".join(binds) if binds else "let", depth, cid)
            out.add(body, depth + 1, cid)
            for p in outs:
                out.add("%s = %s" % (self.var(cid, p["name"]), _ident(p["name"])), depth + 1, cid)
            out.add("end", depth, cid)

    def declarations(self, out, depth):
        lang = self.lang
        decl = {"cpp": {"number": "double {v} = SPHERE_NAN;", "numbers": "std::vector<double> {v};", "particles": "SphereParticles {v};",
                        "jets": "SphereParticles {v};", "particle": "SphereP {v}{{}};", "jet": "SphereP {v}{{}};",
                        "pdf": "LHAPDF::PDF *{v} = nullptr;"},
                "python": {"number": "{v} = SPHERE_NAN", "numbers": "{v} = []", "particles": "{v} = sphere_none()",
                           "jets": "{v} = sphere_none()", "particle": "{v} = np.zeros(6)", "jet": "{v} = np.zeros(6)", "pdf": "{v} = None"},
                "julia": {"number": "{v} = NaN", "numbers": "{v} = Float64[]", "particles": "{v} = sphere_none()",
                          "jets": "{v} = sphere_none()", "particle": "{v} = zeros(6)", "jet": "{v} = zeros(6)", "pdf": "{v} = nothing"}}[lang]
        for cid in self.plan.order:
            c = self.plan.cells[cid]
            for p in ports(c, "outputs"):
                if lang == "julia" and cid in self.hub and p["type"] == "pdf":
                    continue
                out.add(decl.get(p["type"], decl["number"]).format(v=self.var(cid, p["name"])), depth, cid)
        for (cid, port), name in self.merged.items():
            t = next(p["type"] for p in ports(self.plan.cells[cid], "inputs") if p["name"] == port)
            out.add(decl.get(t, decl["number"]).format(v=name), depth, cid)
        for (cid, port), name in self.collect.items():
            out.add(decl["numbers"].format(v=name), depth, cid)

    def resets(self, out, depth):
        lang = self.lang
        reset = {"cpp": {"number": "{v} = SPHERE_NAN;", "numbers": "{v}.clear();", "particles": "{v}.clear();", "jets": "{v}.clear();"},
                 "python": {"number": "{v} = SPHERE_NAN", "numbers": "{v} = []", "particles": "{v} = sphere_none()", "jets": "{v} = sphere_none()"},
                 "julia": {"number": "{v} = NaN", "numbers": "{v} = Float64[]", "particles": "{v} = sphere_none()", "jets": "{v} = sphere_none()"}}[lang]
        names = []
        for cid in self.plan.order:
            if self.plan.scope(cid) != "event":
                continue
            for p in ports(self.plan.cells[cid], "outputs"):
                if p["type"] in reset:
                    names.append((p["type"], self.var(cid, p["name"])))
        for (cid, port), name in self.merged.items():
            t = next(p["type"] for p in ports(self.plan.cells[cid], "inputs") if p["name"] == port)
            if t in reset:
                names.append((t, name))
        for (_, _), name in self.collect.items():
            names.append(("numbers", name))
        if not names:
            return
        if lang == "cpp":
            out.add(" ".join(reset[t].format(v=v) for t, v in names), depth)
        else:
            for t, v in names:
                out.add(reset[t].format(v=v), depth)

    # ---- the control flow of an event ---------------------------------------------------------------------------------
    def _contained(self, item, ctx):
        """The cells an item of a block holds: a cell itself; a decision and its branches; a cell and its error handler;
        the body of a loop."""
        kind, key = item
        n = len(ctx)

        def under(test):
            return {c for c in self.plan.topo if len(self.plan.context[c]) > n and self.plan.context[c][:n] == ctx
                    and test(self.plan.context[c][n])}
        if kind == "cell":
            return {key}
        if kind == "decision":
            return {key} | under(lambda m: m[0] == "branch" and m[1] == key)
        if kind == "try":
            return {key} | under(lambda m: m == ("handler", key))
        if kind == "loop":
            return under(lambda m: m == ("loop", key))
        return set()

    def block(self, ctx):
        members = [c for c in self.plan.topo if self.plan.scope(c) == "event" and self.plan.context[c] == ctx]
        items = []
        for c in members:
            if role_of(self.plan.cells[c]) == "decision":
                items.append(("decision", c))
            elif c in self.plan.handlers:
                items.append(("try", c))
            else:
                items.append(("cell", c))
        for key in self.plan.loops:
            src = _split(key)[0]
            if self.plan.context.get(src) == ctx or (self.plan.scope(src) == "setup" and ctx == ()):
                items.append(("loop", key))
        holds = {it: self._contained(it, ctx) for it in items}
        owner = {}
        for it, cells in holds.items():
            for c in cells:
                owner.setdefault(c, it)
        deps = {}
        for it, cells in holds.items():
            d = set()
            for c in cells:
                for p in self.plan.deps(c):
                    if p not in cells and p in owner:
                        d.add(owner[p])
            if it[0] == "loop":
                src = _split(it[1])[0]
                if src in owner and owner[src] != it:
                    d.add(owner[src])
            deps[it] = d
        ordered, done, seen = [], set(), set()

        def visit(it):
            if it in done:
                return
            if it in seen:
                raise GraphError("the cells of a branch, a loop or a handler need one another in a circle", it[1])
            seen.add(it)
            for d in sorted(deps[it], key=lambda x: self.plan.index.get(_split(x[1])[0], 0)):
                visit(d)
            done.add(it)
            ordered.append(it)
        for it in sorted(items, key=lambda x: min([self.plan.topo.index(c) for c in holds[x]] or [0])):
            visit(it)
        return ordered

    def emit_block(self, ctx, out, depth):
        for kind, key in self.block(ctx):
            if kind == "cell":
                self.emit_event_cell(key, out, depth)
            elif kind == "decision":
                self.emit_decision(key, ctx, out, depth)
            elif kind == "try":
                self.emit_try(key, ctx, out, depth)
            elif kind == "loop":
                self.emit_loop(key, ctx, out, depth)

    def emit_event_cell(self, cid, out, depth):
        cell = self.plan.cells[cid]
        mark = {"cpp": 'sphere_cell = "%s";', "python": 'sphere_cell = "%s"', "julia": 'sphere_cell[] = "%s"'}[self.lang] % cid
        out.add(mark, depth, cid)
        self._probe(cid, "consumer", out, depth)
        self.section(cell, "event", out, depth)
        self._after_producer(cid, out, depth)

    def _after_producer(self, cid, out, depth):
        """What follows a producer: its numbers gathered across a loop, its value copied into a merged input, the probes
        of the arrows recorded where the value is made."""
        for (a, ap), name in self.collect.items():
            if a == cid:
                v = self.var(a, ap)
                out.add({"cpp": "%s.push_back(%s);", "python": "%s.append(%s)", "julia": "push!(%s, %s)"}[self.lang] % (name, v), depth, cid)
        for (b, bp), name in self.merged.items():
            for a, ap, _ in self.plan.feeds.get((b, bp), []):
                if a == cid:
                    out.add({"cpp": "%s = %s;", "python": "%s = %s", "julia": "%s = %s"}[self.lang] % (name, self.var(a, ap)), depth, cid)
        self._probe(cid, "producer", out, depth)

    def _plan_probes(self):
        """The arrows carrying numbers, each recorded where its probe holds what reached its consumer:
        - 'setup': right after a prepared value is made, since it flows once;
        - 'consumer': where the consumer reads it, inside the consumer's branch, loop and handler, so that an arrow into
          a branch holds only the events that took the branch (and the numbers gathered across the producer's loop
          when the consumer stands outside it);
        - 'producer': right after the value is made, when the consumer reads it where the producer may not have run
          this event (an input merged from the branches of a decision, a consumer outside the producer's branch) or
          reads it again on each element of a loop the producer is not in."""
        arrows = []
        for (b, bp), feeds in self.plan.feeds.items():
            for a, ap, _ in feeds:
                if a == "@loop":
                    continue
                outs = [p["name"] for p in ports(self.plan.cells[a], "outputs")]
                t = next((p["type"] for p in ports(self.plan.cells[a], "outputs") if p["name"] == ap), None)
                if t not in ("number", "numbers"):
                    continue
                pc, cc = self.plan.context.get(a, ()), self.plan.context.get(b, ())
                if self.plan.scope(a) == "setup":
                    site = "setup"
                elif self.plan.scope(b) == "setup" or (b, bp) in self.merged:
                    site = "producer"
                elif (a, ap) in self.collect and not self._inside_loop_of(b, a):
                    site = "consumer"
                elif cc[:len(pc)] == pc and not any(x[0] == "loop" and x not in pc for x in cc):
                    site = "consumer"
                else:
                    site = "producer"
                ins = [p["name"] for p in ports(self.plan.cells[b], "inputs")]
                order = (self.plan.index[a], outs.index(ap), self.plan.index[b], ins.index(bp) if bp in ins else 0)
                arrows.append((order, (a, ap, b, bp, site)))
        self.probe_arrows = [x for _, x in sorted(arrows)]
        self.probed_ports = {(a, ap) for a, ap, _, _, _ in self.probe_arrows}

    def _probe(self, cid, site, out, depth):
        """The probes recorded here: of the arrows leaving a producer ('setup', 'producer'), or of the arrows into a
        consumer ('consumer'), each with its index, the same in every language."""
        for k, (a, ap, b, bp, s) in enumerate(self.probe_arrows):
            if s != site or (b if site == "consumer" else a) != cid:
                continue
            gathered = site == "consumer" and (a, ap) in self.collect and not self._inside_loop_of(b, a)
            v = self.collect[(a, ap)] if gathered else self.var(a, ap)
            out.add({"cpp": "sphere_probes.add(%d, %s);" % (k, v), "python": "sphere_probes.add(%d, %s)" % (k, v),
                     "julia": "sphere_probe!(sphere_probes, %d, %s)" % (k + 1, v)}[self.lang], depth, cid)

    def _probe_names(self):
        """The probes' names: the arrow, as producer.output>consumer.input."""
        return ["%s.%s>%s.%s" % x[:4] for x in self.probe_arrows]

    def emit_decision(self, d, ctx, out, depth):
        cell = self.plan.cells[d]
        names = [p["name"] for p in ports(cell, "inputs")]
        types = {p["name"]: p["type"] for p in ports(cell, "inputs")}
        out.add({"cpp": 'sphere_cell = "%s";', "python": 'sphere_cell = "%s"', "julia": 'sphere_cell[] = "%s"'}[self.lang] % d, depth, d)
        self._probe(d, "consumer", out, depth)
        branches = self.plan.branches.get(d, [])
        for n, (fn, cond, _) in enumerate(branches):
            if fn != "else":
                e = Expression(cond, names).write(self.lang, lambda x: self.input_expr(d, x, types[x]))
                test = "sphere_truth(%s)" % e
            if self.lang == "cpp":
                head = ("if (%s) {" % test) if fn == "if" else ("} else if (%s) {" % test) if fn == "elif" else "} else {"
            elif self.lang == "python":
                head = ("if %s:" % test) if fn == "if" else ("elif %s:" % test) if fn == "elif" else "else:"
            else:
                head = ("if %s" % test) if fn == "if" else ("elseif %s" % test) if fn == "elif" else "else"
            out.add(head, depth, d)
            before = len(out.lines)
            self.emit_block(ctx + (("branch", d, n),), out, depth + 1)
            if self.lang == "python" and len(out.lines) == before:
                out.add("pass", depth + 1, d)
        if branches:
            out.add({"cpp": "}", "python": None, "julia": "end"}[self.lang] or "", depth, d) if self.lang != "python" else None

    def emit_try(self, s, ctx, out, depth):
        lang = self.lang
        if lang == "cpp":
            out.add("try {", depth, s)
            self.emit_event_cell(s, out, depth + 1)
            out.add("} catch (const std::exception &sphere_error) {", depth, s)
            out.add('std::fprintf(stderr, "event %%ld: %s failed (%%s); its red arrow goes on\\n", sphere_event, sphere_error.what());' % s, depth + 1, s)
        elif lang == "python":
            out.add("try:", depth, s)
            self.emit_event_cell(s, out, depth + 1)
            out.add("except Exception as sphere_error:", depth, s)
            out.add('print("event %%d: %s failed (%%s); its red arrow goes on" %% (sphere_event, sphere_error), file=sys.stderr)' % s, depth + 1, s)
        else:
            out.add("try", depth, s)
            self.emit_event_cell(s, out, depth + 1)
            out.add("catch sphere_error", depth, s)
            out.add("sphere_error isa SphereSkip && rethrow()", depth + 1, s)
            out.add('println(stderr, "event $(sphere_event): %s failed ($(sprint(showerror, sphere_error))); its red arrow goes on")' % s, depth + 1, s)
        before = len(out.lines)
        self.emit_block(ctx + (("handler", s),), out, depth + 1)
        if lang == "python" and len(out.lines) == before:
            out.add("pass", depth + 1, s)
        if lang == "cpp":
            out.add("}", depth, s)
        elif lang == "julia":
            out.add("end", depth, s)

    def emit_loop(self, key, ctx, out, depth):
        src, port = _split(key)
        coll = self.var(src, port)
        e = "e_" + _ident(key)
        for (a, ap), name in self.collect.items():
            if (("loop", key) in self.plan.context.get(a, ())):
                out.add({"cpp": "%s.clear();", "python": "%s = []", "julia": "%s = Float64[]"}[self.lang] % name, depth, src)
        ctype = next((p["type"] for p in ports(self.plan.cells[src], "outputs") if p["name"] == port), "particles")
        if self.lang == "cpp":
            out.add("for (const %s %s : %s) {" % ("double" if ctype == "numbers" else "SphereP &", e, coll), depth, src)
        elif self.lang == "python":
            out.add("for %s in %s:" % (e, coll), depth, src)
        else:
            out.add("for %s in (%s isa AbstractMatrix ? eachrow(%s) : %s)" % (e, coll, coll, coll), depth, src)
        before = len(out.lines)
        self.emit_block(ctx + (("loop", key),), out, depth + 1)
        if self.lang == "python" and len(out.lines) == before:
            out.add("pass", depth + 1, src)
        if self.lang != "python":
            out.add({"cpp": "}", "julia": "end"}[self.lang], depth, src)

    def _plan_collects(self):
        for (b, bp), feeds in self.plan.feeds.items():
            for a, ap, _ in feeds:
                if a == "@loop":
                    continue
                pa = self.plan.context.get(a, ())
                loops = [x for x in pa if x[0] == "loop"]
                if not loops:
                    continue
                if all(l in self.plan.context.get(b, ()) for l in loops):
                    continue
                t = next(p["type"] for p in ports(self.plan.cells[a], "outputs") if p["name"] == ap)
                want = next(p["type"] for p in ports(self.plan.cells[b], "inputs") if p["name"] == bp)
                if t != "number" or want not in ("numbers", "values"):
                    raise GraphError("%s.%s is made once per element of an orange arrow's loop; outside the loop, %s.%s can only"
                                     " gather numbers" % (a, ap, b, bp), b)
                self.collect[(a, ap)] = "all_%s_%s" % (a, _ident(ap))

    # ---- the whole program -----------------------------------------------------------------------------------------------
    def write(self):
        self._plan_collects()
        for (b, bp), feeds in self.plan.feeds.items():
            if len(feeds) > 1:
                ctxs = [self.plan.context.get(a, ()) for a, _, _ in feeds]
                br = [next((x for x in c if x[0] == "branch"), None) for c in ctxs]
                if None in br or len({x[1] for x in br}) != 1 or len({x[2] for x in br}) != len(br):
                    raise GraphError("%s.%s is fed by several arrows: only the branches of one decision may each feed it" % (b, bp), b)
                self.merged[(b, bp)] = "m_%s_%s" % (b, _ident(bp))
        self._plan_probes()
        lang = self.lang
        libs, lines, neurons = {}, [], []
        for cid in self.plan.order:
            c = self.plan.cells[cid]
            code = self._code(c) if not (lang == "julia" and cid in self.hub) else {}
            text = "\n".join(code.get(s, "") for s in ("global", "setup", "event", "end"))
            libs[cid] = cell_libraries(c, lang, text, self.idx)
            if lang == "julia" and cid in self.hub:
                libs[cid]["through"] = "Sphere's gateway (the Python of WSL holding %s)" % (_kind_of(c).get("module"))
            if lang in ("python", "julia") and cid in self.island:
                libs[cid]["through"] = "a C++ library built from the cell (%s)" % ", ".join(_kind_of(c).get("island", []))
            for l in libs[cid]["lines"]:
                if l not in lines:
                    lines.append(l)
            for n in libs[cid]["neurons"]:
                if n not in neurons:
                    neurons.append(n)
        self.libraries = libs
        body = Text(self.indent)
        name = _ident(self.g["name"])
        events = int(self.g.get("events", 100))
        if lang == "cpp":
            for cid in self.plan.order:
                self.section(self.plan.cells[cid], "global", body, 0)
            body.add("")
            body.add("int main(int argc, char **argv) {")
            body.add('const long sphere_events = std::getenv("SPHERE_GRAPH_EVENTS") ? std::atol(std::getenv("SPHERE_GRAPH_EVENTS")) :'
                     ' (argc > 1 ? std::atol(argv[1]) : %d);' % events, 1)
            body.add('SphereOut sphere_out("%s", sphere_events);' % name, 1)
            body.add('const char *sphere_cell = "";', 1)
            body.add("try {", 1)
            self.declarations(body, 2)
            body.add("SphereProbes sphere_probes(%d);" % len(self.probe_arrows), 2)
            body.add("// ---- prepare: once, before the events", 2)
            for cid in self.plan.topo:
                body.add('sphere_cell = "%s";' % cid, 2, cid)
                self.section(self.plan.cells[cid], "setup", body, 2)
                if self.plan.scope(cid) == "setup":
                    self._probe(cid, "setup", body, 2)
            body.add("// ---- every event", 2)
            body.add("for (sphere_event = 0; sphere_event < sphere_events; ++sphere_event) {", 2)
            self.resets(body, 3)
            body.add("try {", 3)
            self.emit_block((), body, 4)
            body.add("} catch (const SphereSkip &) {", 3)
            body.add("}", 3)
            body.add("}", 2)
            body.add("// ---- at the end", 2)
            for cid in self.plan.topo:
                if self._code(self.plan.cells[cid]).get("end"):
                    body.add('sphere_cell = "%s";' % cid, 2, cid)
                self.section(self.plan.cells[cid], "end", body, 2)
            body.add("sphere_out.probes = sphere_probes.json({%s});" % ", ".join(_literal(n, "text", "cpp") for n in self._probe_names()), 2)
            body.add("sphere_out.write(%s);" % _literal(json.dumps(self.provenance(neurons)), "text", "cpp"), 2)
            body.add("} catch (const std::exception &e) {", 1)
            body.add('std::fprintf(stderr, "SNNGRAPH-FAILED cell %s at event %ld: %s\\n", sphere_cell, sphere_event, e.what());', 2)
            body.add("return 1;", 2)
            body.add("}", 1)
            body.add("return 0;", 1)
            body.add("}")
            head = PRELUDE["cpp"].replace("@INCLUDES@", "\n".join(l for l in lines if l.startswith("#")))
        elif lang == "python":
            for cid in self.plan.order:
                self.section(self.plan.cells[cid], "global", body, 0)
            body.add("")
            body.add("")
            body.add("def main():")
            body.add('global sphere_cell', 1)
            body.add('sphere_events = int(os.environ.get("SPHERE_GRAPH_EVENTS") or (sys.argv[1] if len(sys.argv) > 1 else %d))' % events, 1)
            body.add('sphere_out = SphereOut("%s", sphere_events)' % name, 1)
            body.add("sphere_probes = SphereProbes(%d)" % len(self.probe_arrows), 1)
            self.declarations(body, 1)
            body.add("# ---- prepare: once, before the events", 1)
            for cid in self.plan.topo:
                body.add('sphere_cell = "%s"' % cid, 1, cid)
                self.section(self.plan.cells[cid], "setup", body, 1)
                if self.plan.scope(cid) == "setup":
                    self._probe(cid, "setup", body, 1)
            body.add("# ---- every event", 1)
            body.add("for sphere_event in range(sphere_events):", 1)
            self.resets(body, 2)
            body.add("try:", 2)
            before = len(body.lines)
            self.emit_block((), body, 3)
            if len(body.lines) == before:
                body.add("pass", 3)
            body.add("except SphereSkip:", 2)
            body.add("pass", 3)
            body.add("# ---- at the end", 1)
            for cid in self.plan.topo:
                if self._code(self.plan.cells[cid]).get("end"):
                    body.add('sphere_cell = "%s"' % cid, 1, cid)
                self.section(self.plan.cells[cid], "end", body, 1)
            body.add("sphere_out.probes = sphere_probes.json(%r)" % self._probe_names(), 1)
            body.add("sphere_out.write(%s)" % repr(self.provenance(neurons)), 1)
            body.add("")
            body.add("")
            body.add("sphere_cell = \"\"")
            body.add("if __name__ == \"__main__\":")
            body.add("try:", 1)
            body.add("main()", 2)
            body.add("except Exception as sphere_failure:", 1)
            body.add('print("SNNGRAPH-FAILED cell %s: %s" % (sphere_cell, sphere_failure), file=sys.stderr)', 2)
            body.add("raise", 2)
            imports = [l for l in lines if l.startswith(("import ", "from "))]
            head = PRELUDE["python"].replace("@IMPORTS@", "\n".join(imports)).replace("@ISLAND@", _literal(self.island_path or "", "text", "python"))
        else:
            hub_names = sorted({HUB_NAMES.get(_kind_of(self.plan.cells[c]).get("module"), "numpy") for c in self.hub} | {"numpy"})
            for cid in self.plan.order:
                if cid not in self.hub:
                    self.section(self.plan.cells[cid], "global", body, 0)
            body.add("const sphere_cell = Ref(\"\")")
            body.add("function main()")
            body.add('sphere_events = parse(Int, get(ENV, "SPHERE_GRAPH_EVENTS", isempty(ARGS) ? "%d" : ARGS[1]))' % events, 1)
            body.add('sphere_out = SphereOut("%s", sphere_events)' % name, 1)
            body.add("sphere_probes = SphereProbes(%d)" % len(self.probe_arrows), 1)
            body.add("sphere_event = 0", 1)
            if self.hub:
                imports = []
                for cid in sorted(self.hub):
                    for line in (_kind_of(self.plan.cells[cid]).get("imports") or {}).get("python", []):
                        if line not in imports:
                            imports.append(line)
                    for line in self.libraries.get(cid, {}).get("lines", []):
                        if line.startswith(("import ", "from ")) and line not in imports:
                            imports.append(line)
                init = (HUB_PRELUDE.replace("@ISLAND@", _literal(self.island_path or "", "text", "python")) + "\n" +
                        "\n".join(imports) + "\nsphere_out = SphereOut(%r, %d)\nsphere_event = 0\n" % (name, events))
                if self.hub_dir:     # the files the gateway's cells write go to this run's folder, as WSL names it
                    init += "os.environ['SPHERE_GRAPH_DIR'] = %r\nos.makedirs(%r, exist_ok=True)\n" % (self.hub_dir, self.hub_dir)
                body.add("sphere_hub(%s)" % _literal(init, "text", "julia"), 1)
            self.declarations(body, 1)
            body.add("# ---- prepare: once, before the events", 1)
            for cid in self.plan.topo:
                body.add('sphere_cell[] = "%s"' % cid, 1, cid)
                self.section(self.plan.cells[cid], "setup", body, 1)
                if self.plan.scope(cid) == "setup":
                    self._probe(cid, "setup", body, 1)
            body.add("# ---- every event", 1)
            body.add("for event in 0:sphere_events-1", 1)
            body.add("sphere_event = event", 2)
            if self.hub:
                body.add('sphere_hub("sphere_event = int(numpy.ravel(n)[0])"; n = [Float64(event)])', 2)
            self.resets(body, 2)
            body.add("try", 2)
            self.emit_block((), body, 3)
            body.add("catch sphere_skip", 2)
            body.add("sphere_skip isa SphereSkip || rethrow()", 3)
            body.add("end", 2)
            body.add("end", 1)
            body.add("# ---- at the end", 1)
            for cid in self.plan.topo:
                code = self._code(self.plan.cells[cid]) if cid not in self.hub else self._code(self.plan.cells[cid], "python")
                if code.get("end"):
                    body.add('sphere_cell[] = "%s"' % cid, 1, cid)
                self.section(self.plan.cells[cid], "end", body, 1)
            if self.hub:
                body.add("sphere_merge_hub!(sphere_out)", 1)
            body.add("sphere_out.probes = sphere_probes_json(sphere_probes, String[%s])" % ", ".join(
                _literal(n, "text", "julia") for n in self._probe_names()), 1)
            body.add("sphere_write(sphere_out, %s)" % _literal(json.dumps(self.provenance(neurons)), "text", "julia"), 1)
            body.add("end")
            body.add("try")
            body.add("main()", 1)
            body.add("catch sphere_failure", 0)
            body.add('println(stderr, "SNNGRAPH-FAILED cell $(sphere_cell[]): $(sprint(showerror, sphere_failure))")', 1)
            body.add("rethrow()", 1)
            body.add("end")
            # Geant4 makes one run manager in the life of a process: a graph that holds it in the gateway is served by a
            # process of its own, which ends with this program ("own:<pid>:..." sessions, sphere_mlink.py)
            session = ('"own:" * string(getpid()) * ":snngraph_" * string(time_ns(); base = 36)' if self.island
                       else '"snngraph_" * string(getpid())')
            head = PRELUDE["julia"].replace("@HUBNAMES@", _literal(", ".join(hub_names), "text", "julia")).replace("@SESSION@", session)
            head += "\n" + "\n".join(l for l in lines if l.startswith(("using ", "import "))) + "\n"
            if self.hub:
                head += JULIA_HUB_RESULTS
        banner = {"cpp": "// ", "python": "# ", "julia": "# "}[lang]
        top = (banner + "The Sphere Neural Network graph \"%s\", written in %s by Sphere from %s.\n" % (
            self.g["name"], {"cpp": "C++", "python": "Python", "julia": "Julia"}[lang], os.path.basename(self.g["_path"])) +
               banner + "Its cells and arrows are the program: change the graph, and it is written again.\n" +
               banner + "Opened from the graph window in SphereCoder (:scode), it is one with the graph: a value, a condition or\n" +
               banner + "a code cell's code changed here changes the graph, and the graph changed rewrites it.\n")
        head = top + head
        offset = head.count("\n")
        text = head + "\n".join(body.lines) + "\n"
        return {"language": lang, "text": text, "map": body.ranges(offset), "libraries": libs, "neurons": neurons,
                "hub": sorted(self.hub), "island": self.island_source() if self.island else None, "warnings": self.warnings,
                # the cell each line of the program comes from (None: the graph's own lines, its head), line by line
                "owners": [None] * offset + list(body.owners)}

    def provenance(self, neurons):
        try:
            c = _cached("detect", lambda: snn.detect(local=True))
            versions = {n: (c["neurons"].get(n, {}).get("providers") or [{}])[0].get("version", "?") for n in neurons}
        except Exception:
            versions = {}
        g = {k: v for k, v in self.g.items() if not k.startswith("_")}
        return {"graph_sha1": hashlib.sha1(json.dumps(g, sort_keys=True).encode("utf-8")).hexdigest(), "neurons": versions,
                "written": time.strftime("%Y-%m-%dT%H:%M:%S"), "sphere": "sphere_snn_graph"}

    def island_source(self):
        """The C++ library of the cells the Python or Julia program cannot reach otherwise, with a C interface."""
        lines, neurons = [], []
        for cid in self.island:
            c = self.plan.cells[cid]
            for h in (_kind_of(c).get("includes") or {}).get("cpp", []):
                if "#include <%s>" % h not in lines:
                    lines.append("#include <%s>" % h)
            for n in _kind_of(c).get("island", []):
                if n not in neurons:
                    neurons.append(n)
        cpp = Writer.__new__(Writer)
        cpp.__dict__.update(self.__dict__)
        cpp.lang = "cpp"
        parts = [PRELUDE["cpp"].split("// ---- Sphere: the values")[0].replace("@INCLUDES@", "\n".join(lines)),
                 "struct SphereP { double px, py, pz, e, pid, charge; };\nusing SphereParticles = std::vector<SphereP>;\n"]
        for cid in self.island:
            c = self.plan.cells[cid]
            parts.append(cpp.expand(_kind_of(c)["code"]["cpp"].get("global", ""), c))
            parts.append(cpp.expand(G4_ISLAND_API, c))
        return {"text": "\n".join(parts), "neurons": neurons, "cells": list(self.island)}


JULIA_HUB_RESULTS = r'''
# The result cells that ran in the gateway: what they hold, brought back into this run's results
function sphere_merge_hub!(o::SphereOut)
    text = sphere_hub("numpy.frombuffer(json.dumps(sphere_out.cells).encode(), dtype=numpy.uint8).astype(float)")
    text === nothing && return
    s = String(UInt8.(round.(Int, vec(text))))
    isempty(s) || s == "{}" || push!(o.cells, "@hub" => s)
end
'''


def generate(g, lang, island_path=None):
    plan = Plan(g)
    return Writer(plan, lang, island_path).write()


# ======================================================================================================================
# Taken back: the program as a hand changed it, read into the graph
# ======================================================================================================================
#
# The program is written from the graph; a hand may change it (in SphereCoder, :scode). What changed is read back into
# the graph -- a parameter, a condition, an expression, the code of a code cell, the events and the seed -- and every
# change is proved before it is kept: the graph changed so is written again, and must give the very lines the hand
# wrote. How a change is found, whatever the cell: the program is written once more with a sentinel in place of each
# value that could have changed (918273001.0 for a number, 'Snnq001q' for a text...); the lines it gives, the sentinels
# made holes, are a pattern the hand's lines must fit, and each hole then holds the value written there. What fits no
# pattern -- a library cell's own code rewritten, the head of the program -- is said, line by line, and left alone.

_S_NUM, _S_INT, _S_EXP = 918273000, 918274000, 918275000
_STRING = {"python": r"""(?:'(?:[^'\\\n]|\\.)*'|"(?:[^"\\\n]|\\.)*")""", "cpp": r'"(?:[^"\\\n]|\\.)*"', "julia": r'"(?:[^"\\\n]|\\.)*"'}
_NUMBER = r"[-+]?(?:\d+\.?\d*|\.\d+)(?:[eE][-+]?\d+)?|SPHERE_NAN|NaN|nan"
_SENTINEL = re.compile(r"'Snnq(\d{3})q'|\"Snnq(\d{3})q\"|Snnb(\d{3})b|918273(\d{3})\.0|918274(\d{3})|918275(\d{3})(?:\.0)?")
_NUM_IN_CODE = re.compile(r"(?<![\w.])(?:\d+\.?\d*|\.\d+)(?:[eE][-+]?\d+)?(?![\w.])")


_VOLATILE = re.compile(r"\b[0-9a-f]{40}\b|\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d")


def _squeezed(lines):
    """The lines that are not blank, each with its spaces squeezed, and where each was. What changes at every writing
    (the graph's SHA-1 and the time in the provenance) is masked: no hand wrote it."""
    flat, where = [], []
    for i, line in enumerate(lines):
        n = _VOLATILE.sub("#", " ".join(line.split()))
        if n:
            flat.append(n)
            where.append(i)
    return flat, where


def _program(g, lang):
    """The program of a graph: its lines squeezed, the cell each comes from, and its writer."""
    w = Writer(Plan(g), lang)
    gen = w.write()
    lines = gen["text"].split("\n")
    owners = list(gen.get("owners") or []) + [None] * len(lines)
    flat, where = _squeezed(lines)
    return flat, [owners[i] for i in where], w


def _loose(line, lang):
    """A line as it means: its numbers written one way (300 and 300.0 alike), Python's texts in one kind of quote."""
    out, k = [], 0
    for m in re.finditer(_STRING[lang], line):
        out.append(_NUM_IN_CODE.sub(lambda x: repr(float(x.group(0))), line[k:m.start()]))
        text = m.group(0)
        if lang == "python":
            try:
                text = repr(ast.literal_eval(text))
            except (ValueError, SyntaxError):
                pass
        out.append(text)
        k = m.end()
    out.append(_NUM_IN_CODE.sub(lambda x: repr(float(x.group(0))), line[k:]))
    return "".join(out)


def _same(a, b, lang):
    return len(a) == len(b) and all(x == y or _loose(x, lang) == _loose(y, lang) for x, y in zip(a, b))


def _with_sentinels(g, cells, lang, graph_too, choose=None):
    """A copy of the graph in which every value a hand may change in these cells is a sentinel, and what each one is."""
    s = copy.deepcopy(g)
    holes, n = {}, [0]

    def key():
        n[0] += 1
        return n[0]
    for c in s["cells"]:
        if c["id"] not in cells:
            continue
        k = _kind_of(c)
        params = c.setdefault("params", {})
        for pd in k.get("params", []):
            name, t = pd["name"], pd["type"]
            if choose and (c["id"], name) in choose:
                params[name] = choose[(c["id"], name)]
            elif t in ("number", "integer", "text", "lines", "expression"):
                h = key()
                params[name] = {"number": _S_NUM + h + 0.0, "integer": _S_INT + h, "expression": str(_S_EXP + h)}.get(t, "Snnq%03dq" % h)
                holes[h] = ("param", c["id"], name, t)
        if k.get("custom"):
            code = c.setdefault("code", {}).setdefault(lang, {})
            for sec in ("global", "setup", "event", "end"):
                if (code.get(sec) or "").strip():
                    h = key()
                    code[sec] = "Snnb%03db" % h
                    holes[h] = ("body", c["id"], sec, None)
    for i, w in enumerate(s.get("wires", [])):
        if _split(w.get("from", ""))[0] in cells and w.get("function") in ("if", "elif"):
            h = key()
            w["condition"] = str(_S_EXP + h)
            holes[h] = ("condition", i, None, None)
    if graph_too:
        for name in ("events", "seed"):
            h = key()
            s[name] = _S_INT + h
            holes[h] = ("graph", name, None, None)
    return s, holes


def _pattern(flat, lang):
    """The sentinels' program as a regular expression whose groups are its holes, and what each group is."""
    text = "\n".join(flat)
    parts, groups, k = [], [], 0
    for m in _SENTINEL.finditer(text):
        before = text[k:m.start()]
        s1, s2, b, num, i, e = m.groups()
        g = "g%d" % len(groups)
        if b:
            # a code cell's body: the hand's lines in place of the sentinel's, none or many, each with its newline
            if before.endswith("\n"):
                before = before[:-1]
            parts.append(re.escape(before))
            parts.append("(?P<%s>(?:\n[^\n]*)*?)" % g)
            groups.append((g, "body", int(b)))
        else:
            parts.append(re.escape(before))
            kind, h = ("text", int(s1 or s2)) if (s1 or s2) else ("number", int(num)) if num else ("integer", int(i)) if i else ("expression", int(e))
            rx = {"text": _STRING[lang], "number": _NUMBER, "integer": r"[-+]?\d+", "expression": r"[^\n]+"}[kind]
            parts.append("(?P<%s>%s)" % (g, rx))
            groups.append((g, kind, h))
        k = m.end()
    parts.append(re.escape(text[k:]))
    return re.compile("".join(parts)), groups


def _decode(kind, raw, lang):
    if kind == "number":
        return float("nan") if raw in ("SPHERE_NAN", "NaN", "nan") else float(raw)
    if kind == "integer":
        return int(raw)
    if lang == "python":
        return ast.literal_eval(raw)
    return re.sub(r"\\(.)", lambda m: {"n": "\n", "t": "\t"}.get(m.group(1), m.group(1)), raw[1:-1])


def _unwrite(code, lang, inputs):
    """An expression as the program writes it, said again in the expressions' own words: the variables of the inputs
    named a, b, c, d, the functions and constants by their own names, the outer parentheses taken off."""
    i = LANG_INDEX[lang]
    text = code.strip()
    for name, written in sorted(inputs.items(), key=lambda kv: -len(kv[1])):
        text = re.sub(r"(?<![\w.])" + re.escape(written) + r"(?!\w)", name, text)
    for written, name in sorted(((v[i], k) for k, v in FUNCTIONS_OF.items()), key=lambda kv: -len(kv[0])):
        if written != name:
            text = re.sub(r"(?<![\w.:])" + re.escape(written) + r"(?=\s*\()", name, text)
    for name, written in (("pi", CONSTANTS["pi"][i]), ("nan", CONSTANTS["nan"][i]), ("true", CONSTANTS["true"][i]),
                          ("false", CONSTANTS["false"][i])):
        if written != name:
            text = re.sub(r"(?<![\w.])" + re.escape(written) + r"(?!\w)", name, text)
    while text.startswith("(") and text.endswith(")"):
        depth, whole = 0, True
        for j, ch in enumerate(text):
            depth += ch == "("
            depth -= ch == ")"
            if depth == 0 and j < len(text) - 1:
                whole = False
                break
        if not whole:
            break
        text = text[1:-1].strip()
    return text


def _inputs_of(writer, cid):
    """The input names of a cell and how the program writes each."""
    cell = writer.plan.cells[cid]
    return {p["name"]: writer.input_expr(cid, p["name"], p["type"]) for p in ports(cell, "inputs")}


def _chunks(owners, cid):
    """The runs of lines a cell writes, in order: [start, end) of each."""
    out, start = [], None
    for i, o in enumerate(owners + [None]):
        if o == cid and start is None:
            start = i
        elif o != cid and start is not None:
            out.append((start, i))
            start = None
    return out


def absorb(g, lang, text):
    """What a hand changed in the graph's program, read back into the graph: see above. Answers the graph as it is now,
    the changes, what was not taken (with its lines) and whether the graph gives the hand's program exactly."""
    raw_lines = text.replace("\r\n", "\n").replace("\r", "\n").split("\n")
    user, uwhere = _squeezed(raw_lines)
    base, bown, bwriter = _program(g, lang)
    if _same(base, user, lang):
        return {"same": True, "exact": True, "changes": [], "untaken": [], "follows": [], "rewrite": False, "graph": _public(g),
                "owners": _owners_of(raw_lines, uwhere, bown)}
    sm = difflib.SequenceMatcher(a=base, b=user, autojunk=False)
    touched, head = set(), False
    for tag, i1, i2, j1, j2 in sm.get_opcodes():
        if tag == "equal":
            continue
        own = {bown[i] for i in range(i1, i2) if bown[i]}
        if not own:     # lines put in between: the cell they are put in, or the head
            own = {bown[i] for i in (i1 - 1, i1) if 0 <= i < len(bown) and bown[i]}
        if own:
            touched |= own
        else:
            head = True
    new = copy.deepcopy(g)
    taken = {}           # hole -> value, from the whole program at once, else cell by cell

    def fill(groups, m, holes, kept):
        for name, kind, h in groups:
            what = holes.get(h)
            if what is None:
                continue
            raw = m.group(name)
            if kind == "body":
                first = raw.count("\n")
                span = m.start(name)
                k0 = m.string.count("\n", 0, span)
                rows = [raw_lines[uwhere[j]] for j in range(k0 + 1, k0 + 1 + first)]
                value = _dedent(rows)
            elif kind == "expression":
                value = raw.strip()
            else:
                try:
                    value = _decode(kind, raw, lang)
                except (ValueError, SyntaxError):
                    continue
            seen = kept.setdefault(h, [])
            if value not in seen:
                seen.append(value)                # one value written in several places, two ways: resolved below
    # 1. the whole program at once: a value one cell gives another (a PDF set in Pythia) is seen everywhere it is written
    tried, picked = [], {}      # picked: the choices and switches the hand changed, found by trying each
    for choose in [None] + _alternatives(g, touched):
        sg, holes = _with_sentinels(g, touched, lang, True, choose)
        try:
            flat, own, _ = _program(sg, lang)
        except GraphError:
            continue
        rx, groups = _pattern(flat, lang)
        m = rx.fullmatch("\n".join(user))
        if m:
            fill(groups, m, holes, taken)
            picked.update(choose or {})
            tried = [(holes, taken)]
            break
    if not tried:
        # 2. cell by cell: each changed run of lines matched alone, so one change the graph cannot hold keeps no other out
        amap = {}
        for tag, i1, i2, j1, j2 in sm.get_opcodes():
            if tag == "equal":
                for d in range(i2 - i1):
                    amap[i1 + d] = j1 + d
        for cid in sorted(touched):
            for choose in [None] + _alternatives(g, {cid}):
                sg, holes = _with_sentinels(g, {cid}, lang, True, choose)
                try:
                    flat, own, _ = _program(sg, lang)
                except GraphError:
                    continue
                runs_b, runs_s = _chunks(bown, cid), _chunks(own, cid)
                if len(runs_b) != len(runs_s):
                    continue
                kept, ok = {}, True
                for (b0, b1), (s0, s1) in zip(runs_b, runs_s):
                    before = max([amap[i] for i in range(0, b0) if i in amap] or [-1])
                    after = min([amap[i] for i in range(b1, len(base)) if i in amap] or [len(user)])
                    rx, groups = _pattern(flat[s0:s1], lang)
                    m = rx.fullmatch("\n".join(user[before + 1:after]))
                    if not m:
                        ok = False
                        break
                    # the group offsets count lines from the run's first: the body reader needs the program's
                    fill(groups, _Shifted(m, before + 1, user), holes, kept)
                if ok:
                    for h, v in kept.items():
                        taken[(cid, h)] = (holes[h], v)
                    picked.update(choose or {})
                    break
        holes_of = {k: v[0] for k, v in taken.items()}
        values = {k: v[1] for k, v in taken.items()}
    else:
        holes_of = tried[0][0]
        values = taken
    changes = _apply(new, holes_of, values, g, lang, bwriter)
    for (cid, pname), v in picked.items():
        was = param(_cell(g, cid), pname)
        _cell(new, cid).setdefault("params", {})[pname] = v
        if v != was:
            changes.append({"cell": cid, "what": pname, "from": was, "to": v})
    # 3. proved: the graph changed so is written again, and its lines are compared with the hand's
    try:
        final, fown, _ = _program(new, lang)
    except GraphError as e:
        return {"same": False, "exact": False, "changes": [], "graph": _public(g),
                "untaken": [{"lines": [], "cell": e.cell, "why": "the graph changed so cannot be written: %s" % e}]}
    exact = _same(final, user, lang)
    untaken, follows = [], []
    kept_lines = set()          # the hand's lines it did not touch (the same as in the program it was given)
    for tag, i1, i2, j1, j2 in sm.get_opcodes():
        if tag == "equal":
            kept_lines.update(range(j1, j2))
    if not exact:
        sm2 = difflib.SequenceMatcher(a=[_loose(x, lang) for x in final], b=[_loose(x, lang) for x in user], autojunk=False)
        for tag, i1, i2, j1, j2 in sm2.get_opcodes():
            if tag == "equal":
                continue
            own = sorted({fown[i] for i in range(i1, i2) if fown[i]} or {fown[i] for i in (i1 - 1, i1) if 0 <= i < len(fown) and fown[i]})
            lines = [uwhere[j] + 1 for j in range(j1, j2)] or ([uwhere[j1 - 1] + 1] if j1 > 0 else [1])
            if j2 > j1 and all(j in kept_lines for j in range(j1, j2)):
                follows.extend(lines)       # untouched by the hand: written again from the graph, its new value there too
                continue
            if own:
                k = _kind_of(_cell(new, own[0]))
                why = ("its own code, which the network writes for every %s cell: make it a code cell to change it by hand"
                       % k["title"]) if not k.get("custom") else "a change the code cell cannot hold here"
            else:
                why = "the head of the program (its includes, imports and helpers), written from the cells"
            untaken.append({"lines": lines, "cell": own[0] if own else None, "why": why})
    # exact: the graph gives the hand's program; rewrite: it gives it but for lines the hand did not touch, which follow
    return {"same": False, "exact": exact, "changes": changes, "untaken": untaken, "follows": follows,
            "rewrite": not exact and not untaken, "graph": _public(new),
            "owners": _owners_of(raw_lines, uwhere, fown) if exact else None}


def _owners_of(raw_lines, where, owners):
    """The cell each of the hand's lines comes from, when its program is the graph's line for line (blank lines none)."""
    out = [None] * len(raw_lines)
    for k, j in enumerate(where):
        if k < len(owners):
            out[j] = owners[k]
    return out


class _Shifted:
    """A match over a run of lines, answering as if over the whole program (its line numbers moved by the run's start)."""

    def __init__(self, m, first, user):
        self.m, self.first = m, first
        self.string = "\n" * first + m.string

    def group(self, name):
        return self.m.group(name)

    def start(self, name):
        return self.m.start(name) + self.first


def _dedent(rows):
    """A body's lines with the indentation they share taken off (Python's own kept inside)."""
    rows = [r.rstrip() for r in rows]
    pad = min([len(r) - len(r.lstrip()) for r in rows if r.strip()] or [0])
    return "\n".join(r[pad:] for r in rows).strip("\n")


def _alternatives(g, cells):
    """The other values of the choices and switches of these cells, one at a time: what a hand may have picked."""
    out = []
    for c in g["cells"]:
        if c["id"] not in cells:
            continue
        for pd in _kind_of(c).get("params", []):
            cur = param(c, pd["name"])
            if pd["type"] == "choice":
                for v in (pd.get("choices") or {}):
                    if v != cur:
                        out.append({(c["id"], pd["name"]): v})
            elif pd["type"] == "bool":
                out.append({(c["id"], pd["name"]): not bool(cur)})
    return out


def _cell(g, cid):
    return next(c for c in g["cells"] if c["id"] == cid)


def _public(g):
    return {k: v for k, v in g.items() if not k.startswith("_")}


def _apply(new, holes, values, old, lang, writer):
    """The values the hand wrote put into the graph; the changes, in words a person reads."""
    changes = []
    for h, value in values.items():
        what = holes[h]
        # a value written in several places: the hand changed one of them, the one that differs from the graph's
        value = next((v for v in value if not _alike(v, _current(old, what), lang)), value[0])
        kind = what[0]
        if kind == "param":
            _, cid, name, t = what
            cell = _cell(new, cid)
            was = param(_cell(old, cid), name)
            if t == "expression":
                value = _unwrite(value, lang, _inputs_of(writer, cid))
                try:
                    Expression(value, [p["name"] for p in ports(cell, "inputs")])
                except GraphError:
                    continue
            if t == "integer":
                value = int(value)
            if not _alike(value, was, lang, t == "expression"):
                cell.setdefault("params", {})[name] = value
                changes.append({"cell": cid, "what": name, "from": was, "to": value})
        elif kind == "body":
            _, cid, sec, _ = what
            cell = _cell(new, cid)
            was = (((_cell(old, cid).get("code") or {}).get(lang) or {}).get(sec) or "")
            if value.strip() != was.strip():
                cell.setdefault("code", {}).setdefault(lang, {})[sec] = value
                changes.append({"cell": cid, "what": "%s code" % sec, "from": was, "to": value})
        elif kind == "condition":
            i = what[1]
            w = new["wires"][i]
            src = _split(w["from"])[0]
            value = _unwrite(value, lang, _inputs_of(writer, src))
            try:
                Expression(value, [p["name"] for p in ports(_cell(new, src), "inputs")])
            except GraphError:
                continue
            was = old["wires"][i].get("condition", "")
            if not _alike(value, was, lang, True):
                w["condition"] = value
                changes.append({"wire": "%s>%s" % (w["from"], w["to"]), "what": "condition", "from": was, "to": value})
        elif kind == "graph":
            name = what[1]
            was = old.get(name)
            if int(value) != int(was if was is not None else 0):
                new[name] = int(value)
                changes.append({"graph": True, "what": name, "from": was, "to": int(value)})
    return changes


def _alike(a, b, lang, expression=False):
    """Two values that mean the same: 0.4 and 0.40, 'a > 150' and '(a > 150.0)'."""
    if a == b:
        return True
    if isinstance(a, (int, float)) and isinstance(b, (int, float)) and not isinstance(a, bool) and not isinstance(b, bool):
        return float(a) == float(b) or (math.isnan(float(a)) and math.isnan(float(b)))
    if expression and isinstance(a, str) and isinstance(b, str):
        def canon(x):
            x = _NUM_IN_CODE.sub(lambda m: repr(float(m.group(0))), " ".join(x.split()))
            while x.startswith("(") and x.endswith(")") and _unwrite(x, lang, {}) != x:
                x = _unwrite(x, lang, {})
            return x.replace(" ", "")
        return canon(a) == canon(b)
    return False


def _current(g, what):
    if what[0] == "param":
        return param(_cell(g, what[1]), what[2])
    if what[0] == "graph":
        return g.get(what[1])
    return None


# ======================================================================================================================
# Running: built, run where its modules are, errors brought back to their cells
# ======================================================================================================================

def run_folder(g, lang):
    base = os.path.splitext(g["_path"])[0] + ".sphere"
    path = os.path.join(base, lang)
    os.makedirs(path, exist_ok=True)
    return path


def build_island(island, folder):
    """The cells' C++ library, built once for its source and flags. Its standard is the compiler's own, unless that is
    older than what its neurons and the headers it includes need (or than ROOT's, which ROOT insists on): f["cflags"]
    then carries the -std."""
    c = snn.detect(local=True)
    cxx = snn._compiler(snn.settings())
    src = os.path.join(folder, "island.cpp")
    snn._write_text(src, island["text"])
    f = snn.flags(c, island["neurons"], cxx=cxx, need=snn.source_need([src]))
    key = hashlib.sha1((island["text"] + cxx + " ".join(f["cflags"] + f["libs"])).encode("utf-8")).hexdigest()[:12]
    lib = os.path.join(folder, "island_%s.so" % key)
    if os.path.isfile(lib):
        return lib, ""
    cmd = [cxx, "-O2", "-shared", "-fPIC", src, "-o", lib + ".part"] + f["cflags"] + f["libs"]
    p = subprocess.run(cmd, capture_output=True, text=True)
    if p.returncode != 0:
        raise GraphError("the C++ library of %s did not build:\n%s" % (", ".join(island["cells"]), (p.stderr or p.stdout)[-4000:]),
                         island["cells"][0])
    os.replace(lib + ".part", lib)
    return lib, p.stderr


DIAGNOSTIC = {
    "cpp": re.compile(r"^(?P<file>[^:\s]+\.cpp):(?P<line>\d+):(?:\d+:)?\s*(?P<kind>error|fatal error|warning):\s*(?P<what>.*)$"),
    "python": re.compile(r'^\s*File "(?P<file>[^"]+\.py)", line (?P<line>\d+)'),
    "julia": re.compile(r"(?P<file>[^\s@]+\.jl):(?P<line>\d+)"),
}


def _owner(mapping, line):
    best = None
    for cid, (a, b) in mapping.items():
        if a <= line <= b and (best is None or b - a < best[1]):
            best = (cid, b - a)
    return best[0] if best else None


def diagnose(lang, output, program, mapping):
    """The errors of a run, each brought back to the cell its line comes from."""
    found = []
    base = os.path.basename(program)
    lines = output.splitlines()
    for i, line in enumerate(lines):
        m = DIAGNOSTIC[lang].search(line)
        if m and os.path.basename(m.group("file")) == base:
            n = int(m.group("line"))
            what = m.groupdict().get("what") or ""
            if lang == "python":
                what = next((l.strip() for l in lines[i + 1:] if l.strip() and not l.strip().startswith("File ")), "")
                tail = next((l for l in reversed(lines) if re.match(r"^\w*(Error|Exception)\b", l.strip())), "")
                what = tail or what
            if lang == "cpp" and m.group("kind") == "warning":
                continue
            found.append({"cell": _owner(mapping, n), "line": n, "message": what.strip()})
        m = re.search(r"SNNGRAPH-FAILED cell (\w*)(?: at event (\d+))?:\s*(.*)$", line)
        if m:
            found.append({"cell": m.group(1) or None, "line": None, "event": int(m.group(2)) if m.group(2) else None,
                          "message": m.group(3).strip()})
    out, seen = [], set()
    for f in found:
        key = (f["cell"], f["message"])
        if key not in seen:
            seen.add(key)
            out.append(f)
    return out[:20]


def _merge_hub(results):
    """The result cells a Julia run's gateway held, among the others."""
    cells = results.get("cells") or {}
    hub = cells.pop("@hub", None)
    if isinstance(hub, str):
        try:
            hub = json.loads(hub)
        except ValueError:
            hub = None
    if isinstance(hub, dict):
        cells.update(hub)


def run(g, lang, events=None, say=print):
    """The graph written in one language, built and run where its modules are; its results and its errors by cell."""
    folder = run_folder(g, lang)
    island_path, island_neurons = None, []
    plan = Plan(g)
    if lang in ("python", "julia") and any(_kind_of(plan.cells[c]).get("island") for c in plan.order):
        src = Writer(plan, lang).write()["island"]
        if src:
            island_neurons = src["neurons"]
            if snn.WINDOWS and not snn.can_build(neurons=island_neurons):
                island_path = _island_in_wsl(g, lang)     # this Windows cannot build it: a Linux it reaches does
            else:                                         # built where the program runs, on any platform that can
                say("graph %s: the C++ library of %s, built..." % (g["name"], ", ".join(src["cells"])))
                island_path, _ = build_island(src, folder)
    hub_dir = (snn.wsl_path(folder) if snn.WINDOWS else folder) if lang == "julia" else None
    gen = Writer(Plan(g), lang, island_path, hub_dir).write()
    program = os.path.join(folder, _ident(g["name"]) + EXTENSION[lang])
    snn._write_text(program, gen["text"])
    out_json = os.path.join(folder, "out.json")
    if os.path.isfile(out_json):
        os.remove(out_json)
    env = dict(os.environ, SPHERE_GRAPH_OUT=out_json, SPHERE_GRAPH_DIR=folder)
    if island_path:
        env["SPHERE_GRAPH_ISLAND"] = island_path
        if not snn.WINDOWS:
            # what the island's libraries read at run time (Geant4's data), as a C++ program of theirs is given it
            for name, value, how in snn.env_of(snn.detect(local=True), island_neurons):
                if how == "set" or (how == "default" and name not in env):
                    env[name] = value
                elif how in ("prepend", "append") and value:
                    was = env.get(name, "")
                    env[name] = (value + os.pathsep + was if how == "prepend" else was + os.pathsep + value) if was else value
    if events is not None:
        env["SPHERE_GRAPH_EVENTS"] = str(int(events))
    say("graph %s: %s written (%d lines), run by the network..." % (g["name"], os.path.basename(program), gen["text"].count("\n")))
    t0 = time.time()
    p = subprocess.Popen([sys.executable, os.path.join(HERE, "sphere_snn.py"), "run", program], env=env, cwd=folder,
                         stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, encoding="utf-8", errors="replace")
    captured = []
    for line in p.stdout:
        line = line.rstrip("\n")
        captured.append(line)
        say(line)
    code = p.wait()
    seconds = round(time.time() - t0, 2)
    errors = diagnose(lang, "\n".join(captured), program, gen["map"]) if code != 0 else []
    results = None
    if os.path.isfile(out_json):
        with open(out_json, encoding="utf-8") as fh:
            results = json.load(fh)
        _merge_hub(results)
    return {"graph": g["name"], "language": lang, "status": code, "seconds": seconds, "program": program, "results": results,
            "errors": errors, "libraries": gen["libraries"], "hub": gen["hub"], "island": island_path, "map": gen["map"]}


def _island_in_wsl(g, lang):
    """From Windows: the island built in the WSL distribution that holds its modules."""
    c = snn.detect(local=False)
    for side, r in (c.get("remote") or {}).items():
        if r.get("distro"):
            cmd = ["wsl.exe", "-d", r["distro"], "--", "env", "SPHERE_SNN=" + snn.wsl_path(snn.network_folder()),
                   "SPHERE_BRIDGE=" + snn.wsl_path(snn.bridge_folder()), "python3", snn.wsl_path(os.path.join(HERE, "sphere_snn.py")),
                   "graph", "island", snn.wsl_path(g["_path"]), "--lang", lang]
            p = subprocess.run(cmd, capture_output=True, text=True, encoding="utf-8", errors="replace")
            for line in (p.stdout or "").splitlines():
                if line.startswith(MARK):
                    got = json.loads(line[len(MARK):])
                    if got.get("island"):
                        return got["island"]
            raise GraphError("the C++ library of the graph did not build in WSL %s:\n%s" % (r["distro"], (p.stdout + p.stderr)[-3000:]))
    raise GraphError("the graph needs a C++ library of Geant4: no platform this machine reaches (Windows, Linux, MacOS or WSL) has Geant4 and a C++ compiler")


# ======================================================================================================================
# Held to each other: the runs of the three languages
# ======================================================================================================================

def compare(g):
    """Each result cell as each language left it, held to the first: bins exactly, statistics to 1e-12 relatively."""
    runs = {}
    for lang in LANGUAGES:
        path = os.path.join(os.path.splitext(g["_path"])[0] + ".sphere", lang, "out.json")
        if os.path.isfile(path):
            with open(path, encoding="utf-8") as fh:
                runs[lang] = json.load(fh)
            _merge_hub(runs[lang])
    if len(runs) < 2:
        return {"graph": g["name"], "languages": sorted(runs), "cells": {}, "agree": None,
                "said": "run the graph in two languages at least to hold them to each other"}
    langs = [l for l in LANGUAGES if l in runs]
    ref = langs[0]
    report, agree = {}, True
    for cid, cell in sorted(runs[ref]["cells"].items()):
        entry = {"kind": cell.get("kind"), "title": cell.get("title"), "languages": {}}
        for lang in langs[1:]:
            other = runs[lang]["cells"].get(cid)
            if other is None:
                entry["languages"][lang] = {"agree": False, "said": "not in this run"}
                agree = False
                continue
            said, ok, worst = [], True, 0.0
            if cell.get("kind") == "hist":
                a, b = cell.get("bins") or [], other.get("bins") or []
                diff = [i for i in range(max(len(a), len(b))) if (a[i] if i < len(a) else None) != (b[i] if i < len(b) else None)]
                if diff:
                    ok = False
                    said.append("%d bins differ (first: bin %d, %s against %s)" % (len(diff), diff[0], a[diff[0]] if diff[0] < len(a) else "-",
                                                                                  b[diff[0]] if diff[0] < len(b) else "-"))
                else:
                    said.append("%d bins equal" % len(a))
            for key in ("entries", "count", "mean", "rms", "min", "max", "value"):
                if key in cell or key in other:
                    x, y = cell.get(key), other.get(key)
                    if x is None and y is None:
                        continue
                    if x is None or y is None:
                        ok = False
                        said.append("%s: %s against %s" % (key, x, y))
                        continue
                    rel = abs(x - y) / max(abs(x), abs(y), 1e-300) if x != y else 0.0
                    worst = max(worst, rel)
                    if rel > 1e-12:
                        ok = False
                        said.append("%s %.15g against %.15g (%.1e)" % (key, x, y, rel))
            entry["languages"][lang] = {"agree": ok, "worst": worst, "said": "; ".join(said) or "equal"}
            agree = agree and ok
        report[cid] = entry
    # what flowed on the arrows, held exactly: the same values in the same order give the same bits in every language
    probes, probes_agree = {}, True
    for key, a in sorted((runs[ref].get("probes") or {}).items()):
        entry = {}
        for lang in langs[1:]:
            b = (runs[lang].get("probes") or {}).get(key)
            if b is None:
                entry[lang] = {"agree": False, "said": "not in this run"}
                probes_agree = False
                continue
            differ = [f for f in PROBE_FIELDS if a.get(f) != b.get(f)]
            entry[lang] = {"agree": not differ, "said": "equal" if not differ else "differ in " + ", ".join(differ)}
            probes_agree = probes_agree and not differ
        probes[key] = entry
    return {"graph": g["name"], "languages": langs, "reference": ref, "cells": report, "agree": agree,
            "probes": probes, "probes_agree": probes_agree if probes else None}


PROBE_FIELDS = ("calls", "count", "missing", "mean", "rms", "min", "max", "q005", "q25", "q50", "q75", "q995", "integers",
                "lo", "hi", "under", "over", "bins")


# ======================================================================================================================
# The catalog, and graphs to start from
# ======================================================================================================================

def installed(c=None):
    """What this side holds, language by language, as the detection of the network found it: the C++ modules with their
    main headers and every header the API index read of them, the Python modules by the name they are imported by,
    the Julia packages (and what Julia reaches through SphereSNN). A module that is not there is not listed."""
    c = c or snn.detect(local=True)
    idx = {}
    try:
        if any("cpp" in p.get("langs", []) or "python" in p.get("langs", []) for i in c["neurons"].values() for p in i.get("providers", [])):
            idx = snn.api_index(c)
    except Exception:
        idx = {}
    headers_of = {}
    for h, n in (idx.get("headers") or {}).items():
        headers_of.setdefault(n, []).append(h)
    julia_name = {v: k for k, v in snn.JULIA_PACKAGES.items()}
    out = {"cpp": [], "python": [], "julia": []}
    for n, info in sorted(c["neurons"].items()):
        provs = info.get("providers") or []
        title = (snn.NEURONS.get(n) or {}).get("title") or n
        for lang in LANGUAGES:
            mine = [p for p in provs if lang in p.get("langs", []) or (lang == "cpp" and "cling" in p.get("langs", []))]
            if not mine or (lang == "cpp" and n in ("java",)):
                continue
            p = mine[0]
            entry = {"neuron": n, "title": title, "version": str(p.get("version", "")), "family": (snn.NEURONS.get(n) or {}).get("family", "")}
            if lang == "cpp":
                main = list(snn.CLING_HEADERS.get(n, [])) or list(p.get("headers", []))[:6]
                if not main and not headers_of.get(n):
                    continue            # a tool, not a library a program includes
                entry["includes"] = main or sorted(headers_of.get(n, []))[:1]
                entry["headers"] = sorted(headers_of.get(n, []))[:600]
                entry["starter"] = "// %s %s: %s\ny = double(x.size());" % (title, entry["version"], ", ".join(entry["includes"][:3]))
            elif lang == "python":
                mod = p.get("module") or n
                entry["module"] = mod
                entry["import"] = "import %s" % mod
                entry["starter"] = "# %s %s, imported as %s\ny = float(len(x))" % (title, entry["version"], mod)
            else:
                pkg = julia_name.get(n)
                entry["package"] = pkg or "SphereSNN"
                entry["using"] = ("using %s" % pkg) if pkg else ""
                entry["starter"] = "# %s %s%s\ny = Float64(length(x))" % (title, entry["version"], (", through SphereSNN" if not pkg else ""))
            out[lang].append(entry)
    return out


def _gateway_reach(c):
    """What Sphere's gateway reaches from this side, where its sessions run in the Python that holds a module: the
    modules this side's Python imports (a C++ one through Cling too), and from Windows every WSL distribution's. With
    the modules whose C++ is where a cell's C++ library would be built (WSL's, from Windows)."""
    py, cpp = set(), set()

    def take(name, langs, local):
        if langs & {"python", "cpp", "cling"}:
            py.add(name)
        if "cpp" in langs and (local != snn.WINDOWS):
            cpp.add(name)

    for n, info in (c.get("neurons") or {}).items():
        take(n, {l for p in (info.get("providers") or []) for l in p.get("langs", [])}, True)
    if snn.WINDOWS:
        try:
            for r in (snn.detect(local=False).get("remote") or {}).values():
                for n, v in (r.get("neurons") or {}).items():
                    take(n, set(v.get("langs", [])), False)
        except Exception:
            pass
    return {"python": py, "cpp": cpp}


def catalog():
    """Everything the window draws its palette from: cells, types, arrows, shapes, and what this side holds in each
    language. A cell whose module this side lacks in a language says so for that language; Julia's column is true
    where Julia runs, the gateway's reach included."""
    try:
        c = snn.detect(local=True)
        have = installed(c)
        error = None
    except Exception as e:
        c, have, error = {"neurons": {}}, {"cpp": [], "python": [], "julia": []}, str(e)
    held = {lang: {m["neuron"] for m in have[lang]} for lang in LANGUAGES}
    through = _gateway_reach(c)
    kinds = []
    for k in KINDS:
        entry = {key: k[key] for key in ("kind", "title", "module", "family", "role", "doc") if key in k}
        entry["inputs"], entry["outputs"] = k.get("inputs", []), k.get("outputs", [])
        entry["params"] = []
        for p in k.get("params", []):
            q = {key: p[key] for key in ("name", "type", "default", "doc") if key in p}
            if p.get("choices"):
                q["choices"] = list(p["choices"])
            entry["params"].append(q)
        mod = k.get("module")
        langs = {}
        for l in LANGUAGES:
            written = bool((k.get("code") or {}).get(l)) or k["kind"] == "flow.decision"
            if k.get("custom"):
                langs[l] = "native"
            elif mod == "sphere":
                langs[l] = "native" if written else ""
            elif k.get("island") and l == "python":
                langs[l] = "C++ library" if mod in held["cpp"] else ""
            elif k.get("island") and l == "julia":
                # the library is built where the module's C++ is, and Julia calls it through the gateway
                langs[l] = "gateway, C++ library" if mod in through["cpp"] else ""
            elif l == "julia" and k.get("julia_via"):
                own, _, otherwise = k["julia_via"].partition("|")
                langs[l] = ("native" if own == "sphere" or own in held["julia"] else
                            "gateway" if otherwise == "gateway" and mod in through["python"] else "")
            elif written:
                langs[l] = "native" if mod in held[l] else ""
                if l == "python" and not langs[l] and mod == "pythia8" and mod in held["cpp"]:
                    langs[l] = "Cling"
            elif l == "julia" and (k.get("code") or {}).get("python"):
                langs[l] = "gateway" if mod in through["python"] else ""
            else:
                langs[l] = ""
        entry["languages"] = langs
        entry["custom"] = bool(k.get("custom"))
        kinds.append(entry)
    return {"format": FORMAT, "side": snn.side(), "kinds": kinds, "types": TYPES, "functions": FUNCTIONS, "roles": ROLES,
            "installed": have, "languages": list(LANGUAGES), "expression_functions": sorted(FUNCTIONS_OF), "error": error}


def example(name):
    """Graphs to start from: jets (LHAPDF, Pythia8, FastJet, ROOT, with every arrow) and calorimeter (Geant4)."""
    def cell(cid, kind, x, y, label=None, **params):
        return {"id": cid, "kind": kind, "title": label or KIND[kind]["title"], "x": x, "y": y, "params": params,
                "libraries": {"mode": "auto"}}

    def wire(a, b, fn="data", cond=None):
        w = {"from": a, "to": b, "function": fn}
        if cond:
            w["condition"] = cond
        return w
    if name == "calorimeter":
        cells = [cell("gun", "source.gun", 60, 140, "Electrons", pid=11, momentum=5.0),
                 cell("g4", "geant4.calorimeter", 330, 140, material="G4_PbWO4", radius=50.0, depth=25.0, cut=1.0),
                 cell("edep", "root.hist1d", 620, 60, "Energy in the calorimeter", title="E deposited (GeV)", bins=60, xmin=4.0, xmax=5.2),
                 cell("frac", "stats", 620, 220, title="fraction deposited"),
                 cell("show", "print", 620, 360, title="E deposited (GeV)", first=3),
                 cell("lost", "flow.skip", 330, 360, "Skip a failed event")]
        wires = [wire("gun.particles", "g4.particles"), wire("g4.edep", "edep.value"), wire("g4.fraction", "frac.value"),
                 wire("g4.edep", "show.value"), wire("g4", "lost", "onerror")]
        return {"format": FORMAT, "version": 1, "name": "calorimeter", "events": 20, "seed": 4242, "cells": cells, "wires": wires}
    cells = [cell("pdf", "lhapdf.pdf", 40, 40, set="NNPDF23_nlo_as_0119_qed", member=0),
             cell("gen", "pythia8.generator", 40, 200, settings="Beams:eCM = 13000.\nHardQCD:all = on\nPhaseSpace:pTHatMin = 100."),
             cell("sel", "particles.select", 300, 200, ptmin=0.5, etamax=4.5),
             cell("jets", "fastjet.cluster", 540, 200, algorithm="antikt", R=0.4, ptmin=30.0),
             cell("lead", "jets.leading", 780, 200),
             cell("hard", "flow.decision", 1010, 200, "Leading jet pT"),
             cell("hi", "root.hist1d", 1250, 60, "pT > 250 GeV", title="leading jet pT > 250 (GeV)", bins=40, xmin=250.0, xmax=650.0),
             cell("mid", "root.hist1d", 1250, 200, "150 < pT < 250 GeV", title="leading jet pT 150-250 (GeV)", bins=40, xmin=150.0, xmax=250.0),
             cell("soft", "flow.skip", 1250, 340, "Too soft: skip"),
             cell("kin", "element.kinematics", 780, 420, "Each jet"),
             cell("eta", "root.hist1d", 1010, 420, "Jet eta", title="jet eta", bins=50, xmin=-5.0, xmax=5.0),
             cell("pts", "stats", 1010, 560, title="jet pT (GeV)"),
             cell("njet", "collection.count", 780, 560, "Jets in the event"),
             cell("nst", "stats", 1250, 560, title="jets per event"),
             cell("file", "hepmc3.writer", 300, 400, "Events to HepMC3", file="jets.hepmc3"),
             cell("as", "print", 300, 40, "alpha_s(mZ)", title="alpha_s(mZ) of the set", first=1)]
    wires = [wire("pdf.pdf", "gen.pdf"), wire("gen.particles", "sel.particles"), wire("sel.particles", "jets.particles"),
             wire("jets.jets", "lead.jets"), wire("lead.pt", "hard.a"),
             wire("hard", "hi", "if", "a > 250"), wire("hard", "mid", "elif", "a > 150"), wire("hard", "soft", "else"),
             wire("lead.pt", "hi.value"), wire("lead.pt", "mid.value"),
             wire("jets.jets", "kin.item", "foreach"), wire("kin.eta", "eta.value"), wire("kin.pt", "pts.value"),
             wire("jets.jets", "njet.items"), wire("njet.count", "nst.value"), wire("gen.particles", "file.particles"),
             wire("pdf.alphas_mz", "as.value"), wire("hard", "njet", "then")]
    return {"format": FORMAT, "version": 1, "name": "jets", "events": 60, "seed": 12345, "cells": cells, "wires": wires}


# ======================================================================================================================
# The command line: 'sphere_snn.py graph ...'
# ======================================================================================================================

def _emit(obj):
    sys.stdout.write(MARK + json.dumps(obj, default=str) + "\n")
    sys.stdout.flush()


def _graph_of(req):
    """The graph a request carries (what the window holds, saved or not), else the one at its path."""
    g = req.get("graph")
    if g is None:
        return load(req["path"])
    if g.get("format") != FORMAT:
        raise GraphError("not a Sphere graph (format %r)" % (g.get("format"),))
    path = req.get("path") or "graph.snng"
    g.setdefault("name", os.path.splitext(os.path.basename(path))[0])
    g.setdefault("events", 100)
    g.setdefault("seed", 12345)
    g.setdefault("cells", [])
    g.setdefault("wires", [])
    g["_path"] = os.path.abspath(snn.native(path))
    return g


def serve():
    """The cortex kept running for the graph window: a request a line on stdin (JSON: id, cmd generate|absorb|ping,
    lang, path, the graph, the hand's text), its answer a line on stdout (MARK, then JSON with the same id). A Python
    started for each request took seconds in WSL; kept running, a program is written or read back in a few hundredths.
    What a request prints by the way goes to stderr: an answer line is never broken."""
    try:
        sys.stdin.reconfigure(encoding="utf-8")
        sys.stdout.reconfigure(encoding="utf-8")
    except (AttributeError, ValueError):
        pass
    out = sys.stdout
    for line in sys.stdin:
        line = line.strip()
        if not line:
            continue
        try:
            req = json.loads(line)
        except ValueError:
            continue
        sys.stdout = sys.stderr          # whatever a request prints, away from the answers
        try:
            cmd = req.get("cmd")
            if cmd == "ping":
                got = {"pong": True}
            elif cmd == "catalog":
                got = catalog()
            else:
                g = _graph_of(req)
                lang = req.get("lang", "cpp")
                if lang not in LANGUAGES:
                    raise GraphError("no language %r: cpp, python or julia" % lang)
                if cmd == "generate":
                    got = generate(g, lang)
                elif cmd == "absorb":
                    got = absorb(g, lang, req.get("text") or "")
                    got["graph_text"] = json.dumps(got["graph"], indent=1)
                else:
                    got = {"error": "no request %r (generate, absorb, ping)" % (cmd,)}
        except GraphError as e:
            got = {"error": str(e), "cell": e.cell, "wire": e.wire}
        except Exception as e:           # one bad request ends nothing: the window asks again
            got = {"error": "%s: %s" % (type(e).__name__, e)}
        finally:
            sys.stdout = out
        got["id"] = req.get("id")
        out.write(MARK + json.dumps(got, default=str) + "\n")
        out.flush()
    return 0


def main(argv):
    if not argv or argv[0] in ("-h", "--help", "help"):
        print(__doc__)
        return 0
    cmd, rest = argv[0], argv[1:]
    opts = {}
    words = []
    k = 0
    while k < len(rest):
        if rest[k].startswith("--") and k + 1 < len(rest) and not rest[k + 1].startswith("--") and rest[k] in ("--lang", "--events", "--out"):
            opts[rest[k][2:]] = rest[k + 1]
            k += 2
            continue
        if rest[k].startswith("--"):
            opts[rest[k][2:]] = True
        else:
            words.append(rest[k])
        k += 1
    try:
        if cmd == "catalog":
            _emit(catalog())
            return 0
        if cmd == "serve":
            return serve()
        if cmd == "example":
            g = example(words[0] if words else "jets")
            if len(words) > 1:
                path = snn.native(words[1])
                os.makedirs(os.path.dirname(os.path.abspath(path)), exist_ok=True)
                snn._write_text(path, json.dumps(g, indent=1))
                print("graph %s written to %s" % (g["name"], path))
            _emit(g)
            return 0
        if not words:
            sys.stderr.write("graph %s <file.snng> [--lang cpp|python|julia] [--events N]\n" % cmd)
            return 2
        g = load(words[0])
        lang = opts.get("lang", "cpp")
        if lang not in LANGUAGES:
            raise GraphError("no language %r: cpp, python or julia" % lang)
        if cmd == "check":
            plan = Plan(g)
            for l in LANGUAGES:
                try:
                    Writer(plan, l).write()
                except GraphError:
                    pass
            _emit({"graph": g["name"], "ok": True, "cells": len(plan.cells), "order": plan.topo})
            return 0
        if cmd == "generate":
            gen = generate(g, lang)
            if opts.get("out"):
                snn._write_text(snn.native(opts["out"]), gen["text"])
            _emit(gen)
            return 0
        if cmd == "absorb":
            if len(words) < 2:
                raise GraphError("graph absorb <file.snng> <program> --lang cpp|python|julia")
            with open(snn.native(words[1]), encoding="utf-8") as fh:
                got = absorb(g, lang, fh.read())
            got["graph_text"] = json.dumps(got["graph"], indent=1)      # what Sphere loads as it is
            _emit(got)
            return 0
        if cmd == "island":
            gen = Writer(Plan(g), lang).write()
            if not gen["island"]:
                _emit({"island": None})
                return 0
            lib, said = build_island(gen["island"], run_folder(g, lang))
            _emit({"island": lib, "said": said})
            return 0
        if cmd == "run":
            got = run(g, lang, opts.get("events"))
            _emit(got)
            return 0 if got["status"] == 0 else 1
        if cmd == "compare":
            _emit(compare(g))
            return 0
        sys.stderr.write("graph: no command %r (catalog, example, check, generate, absorb, island, run, compare)\n" % cmd)
        return 2
    except GraphError as e:
        _emit({"error": str(e), "cell": e.cell, "wire": e.wire})
        sys.stderr.write("graph: %s\n" % e)
        return 1


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
