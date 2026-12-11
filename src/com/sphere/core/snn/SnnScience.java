package com.sphere.core.snn;

import com.sphere.components.rootview.Json;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The network at the service of the research done with it, for a program (C++, a ROOT macro, Python, a notebook,
 * Julia, Fortran, Java), a Sphere graph (.snng), a Pythia command file (.cmnd), a Geant4 macro (.mac) or a MadGraph
 * card:
 *
 * <ul>
 *   <li>{@link #read} -- what it uses (its includes, imports and calls, each module with the line that says so) and the
 *       physics it sets: jet algorithm, radius and cuts, grooming and substructure, beams and collision energy,
 *       processes, tune, PDF set and its order and alpha_s, Geant4 physics list and cuts, test statistic and the way
 *       limits are computed, optimizer, epochs and seeds, the files read and written;</li>
 *   <li>{@link #lint} -- the mistakes HEP programs are known for, read by a lint that knows physics: phi from atan,
 *       delta phi left unwrapped, a mass from sqrt(E^2 - p^2), jets outliving their ClusterSequence or taken as
 *       pT-ordered, HepMC3's GeV given to Geant4's MeV, Geant4 lengths and cuts without units, a histogram ROOT never
 *       writes or deletes twice, Pythia's seed the same in every job, seeds from the clock...;</li>
 *   <li>{@link #references} and {@link #bibtex} -- the papers to cite for every module and every method used;</li>
 *   <li>{@link #methods} -- the "methods" paragraph of a paper, written from what the program really does, with
 *       versions and citations (plain or LaTeX);</li>
 *   <li>{@link #lock} and {@link #verify} -- a lock file holding the program's fingerprint, every module's version and
 *       installation, the physics set; and the check, later or elsewhere, that the result can still be reproduced;</li>
 *   <li>{@link #passport} -- all of it in one Markdown page, the analysis's passport.</li>
 * </ul>
 *
 * Everything is read, nothing is run: it says what the text says, with the line that says it.
 */
public final class SnnScience {

    private SnnScience() {
    }

    // ------------------------------------------------------------------
    // Reading a program
    // ------------------------------------------------------------------

    /** A module a program uses, the first line that says so. */
    public record Evidence(String module, int line, String text) {
    }

    /** A setting of the physics (or of the run), as the program writes it. */
    public record Param(String key, String title, String value, int line) {
    }

    /** What a program uses and sets. */
    public record Reading(Path file, String language, List<String> lines, Map<String, Evidence> modules, List<Param> physics,
                          String sha256) {
        public Set<String> ids() {
            return modules.keySet();
        }

        public String value(String key) {
            for (Param p : physics) {
                if (p.key().equals(key)) {
                    return p.value();
                }
            }
            return null;
        }

        public List<String> values(String key) {
            final List<String> out = new ArrayList<>();
            for (Param p : physics) {
                if (p.key().equals(key) && !out.contains(p.value())) {
                    out.add(p.value());
                }
            }
            return out;
        }

        public boolean has(String key) {
            return value(key) != null;
        }

        public String text() {
            return String.join("\n", lines);
        }

        /** The language a program in it is run in, as the network names languages. */
        public String runLanguage() {
            return switch (language) {
                case "python", "julia", "java", "fortran" -> language;
                case "graph", "pythia", "g4mac", "mg5" -> null;
                default -> "cpp";
            };
        }
    }

    /** The language of a file, from its name. */
    public static String languageOf(Path p) {
        final String n = p.getFileName().toString();
        final String l = n.toLowerCase(Locale.ROOT);
        if (l.endsWith(".snng")) {
            return "graph";
        }
        if (l.endsWith(".ipynb")) {
            return "notebook";
        }
        if (l.endsWith(".py")) {
            return "python";
        }
        if (l.endsWith(".jl")) {
            return "julia";
        }
        if (l.endsWith(".java")) {
            return "java";
        }
        if (l.matches(".*\\.(f|for|f90|f95|f03|f08)$")) {
            return "fortran";
        }
        if (l.endsWith(".cmnd")) {
            return "pythia";
        }
        if (l.endsWith(".mac")) {
            return "g4mac";
        }
        if (l.endsWith(".mg5") || l.matches(".*(proc|run)_card.*\\.dat$")) {
            return "mg5";
        }
        return "cpp";
    }

    /** Reads a file: its modules and its physics. A notebook is read as the Python of its code cells, in order. */
    public static Reading read(Path file) throws IOException {
        final byte[] bytes = Files.readAllBytes(file);
        if (bytes.length > 16L << 20) {
            throw new IOException(file.getFileName() + " is larger than 16 MB: not a program");
        }
        final String raw = new String(bytes, StandardCharsets.UTF_8);
        String lang = languageOf(file);
        String text = raw;
        if (lang.equals("notebook")) {
            final StringBuilder s = new StringBuilder();
            for (Object cell : Json.list(Json.parse(raw), "cells")) {
                if (!"code".equals(Json.text(cell, "cell_type", ""))) {
                    continue;
                }
                final Object src = Json.get(cell, "source");
                if (src instanceof List<?> parts) {
                    parts.forEach(x -> s.append(x));
                } else if (src != null) {
                    s.append(src);
                }
                s.append('\n');
            }
            text = s.toString();
            lang = "python";
        }
        final List<String> lines = List.of(text.split("\r?\n", -1));
        final Map<String, Evidence> modules = new LinkedHashMap<>();
        final List<Param> physics = new ArrayList<>();
        if (lang.equals("graph")) {
            readGraph(raw, modules, physics);
        } else {
            readModules(lines, lang, modules);
            readPhysics(lines, lang, physics);
        }
        return new Reading(file.toAbsolutePath().normalize(), lang, lines, modules, physics, sha256(bytes));
    }

    static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            return "";
        }
    }

    private static void found(Map<String, Evidence> modules, String module, int line, String text) {
        if (module != null && !module.isEmpty()) {
            modules.putIfAbsent(module, new Evidence(module, line + 1, cut(text.trim(), 96)));
        }
    }

    static String cut(String s, int n) {
        return s.length() <= n ? s : s.substring(0, n - 1) + "…";
    }

    /** The module an include names. */
    static String includeModule(String inc) {
        final String p = inc.replace('\\', '/').trim();
        final String first = p.contains("/") ? p.substring(0, p.indexOf('/')) : "";
        final String file = p.substring(p.lastIndexOf('/') + 1);
        if (p.startsWith("fastjet/contrib/")) {
            return "fjcontrib";
        }
        if (p.startsWith("fastjet/")) {
            return "fastjet";
        }
        switch (first) {
            case "HepMC3":
                return "hepmc3";
            case "Pythia8", "Pythia8Plugins":
                return "pythia8";
            case "LHAPDF":
                return "lhapdf";
            case "Rivet":
                return "rivet";
            case "YODA":
                return "yoda";
            case "CLHEP":
                return "clhep";
            case "torch":
                return "torch";
            case "tensorflow":
                return "tensorflow";
            case "Minuit2":
                return "minuit2";
            case "TMVA":
                return "tmva";
            case "VecGeom":
                return "vecgeom";
            case "ExRootAnalysis", "classes", "modules":
                return file.startsWith("Delphes") || first.equals("ExRootAnalysis") ? "delphes" : null;
            case "RooStats":
                return "roofit";
            case "ROOT":
                return file.startsWith("RDataFrame") || file.startsWith("RDF") ? "rdataframe"
                    : file.startsWith("RNTuple") ? "rntuple" : "root";
            case "Math":
                if (file.contains("MathMore") || file.startsWith("GSL")) {
                    return "mathmore";
                }
                return file.matches("(Vector[234]D|LorentzVector|Point[23]D|GenVector|VectorUtil|Rotation\\w*|Boost\\w*|Transform3D"
                    + "|DisplacementVector\\w*|PositionVector\\w*|PxPyPzE4D|PtEtaPhi\\w*|Polar\\w*|Cartesian\\w*|Cylindrical\\w*)\\.h")
                    || p.contains("GenVector/") ? "genvector" : "root";
            default:
                break;
        }
        if (file.startsWith("G4") || file.equals("globals.hh") || file.equals("Randomize.hh")) {
            return "geant4";
        }
        if (file.matches("Roo[A-Z]\\w*\\.h")) {
            return "roofit";
        }
        if (file.matches("TGeo\\w*\\.h")) {
            return "tgeo";
        }
        if (file.matches("T[A-Z]\\w*\\.h")) {
            return "root";
        }
        if (file.startsWith("Minuit2")) {
            return "minuit2";
        }
        return switch (file) {
            case "sphere_mlink.hpp", "sphere_mlink.h" -> "mlink";
            case "sphere_graph.hpp" -> "sphere-nn";
            case "tensorflow/c/c_api.h", "c_api.h" -> p.contains("tensorflow") ? "tensorflow" : null;
            default -> null;
        };
    }

    private static final Map<String, String> PYTHON_IMPORTS = Map.ofEntries(
        Map.entry("ROOT", "root"), Map.entry("cppyy", "root"), Map.entry("pyhepmc", "hepmc3"), Map.entry("pyhepmc_ng", "hepmc3"),
        Map.entry("fastjet", "fastjet"), Map.entry("pythia8", "pythia8"), Map.entry("lhapdf", "lhapdf"), Map.entry("rivet", "rivet"),
        Map.entry("yoda", "yoda"), Map.entry("uproot", "uproot"), Map.entry("uproot3", "uproot"), Map.entry("awkward", "awkward"),
        Map.entry("awkward1", "awkward"), Map.entry("vector", "vector"), Map.entry("hist", "hist"), Map.entry("mplhep", "mplhep"),
        Map.entry("matplotlib", "matplotlib"), Map.entry("numpy", "numpy"), Map.entry("scipy", "scipy"), Map.entry("pandas", "pandas"),
        Map.entry("numba", "numba"), Map.entry("torch", "torch"), Map.entry("tensorflow", "tensorflow"), Map.entry("keras", "keras"),
        Map.entry("jax", "jax"), Map.entry("sklearn", "sklearn"), Map.entry("onnx", "onnx"), Map.entry("onnxruntime", "onnx"),
        Map.entry("pyhf", "pyhf"), Map.entry("iminuit", "iminuit"), Map.entry("zfit", "zfit"), Map.entry("spey", "spey"),
        Map.entry("coffea", "coffea"), Map.entry("particle", "particle"), Map.entry("pylhe", "pylhe"),
        Map.entry("pyg4ometry", "pyg4ometry"), Map.entry("geant4_pybind", "geant4"), Map.entry("sphere_mlink", "mlink"),
        Map.entry("torch_geometric", "torch"));

    private static final Map<String, String> JULIA_USING = Map.of("JetReconstruction", "jetreconstruction", "LorentzVectorHEP",
        "lorentzvectorhep", "PythonCall", "pythoncall", "PyCall", "pythoncall");

    /** Names a C++ program calls, and the module they belong to. */
    private static final String[][] CPP_NAMES = {
        {"\\bfastjet::contrib::", "fjcontrib"}, {"\\bfastjet::", "fastjet"}, {"\\bHepMC3::", "hepmc3"},
        {"\\bPythia8::", "pythia8"}, {"\\bLHAPDF::", "lhapdf"}, {"\\bRivet::", "rivet"}, {"\\bYODA::", "yoda"},
        {"\\bCLHEP::", "clhep"}, {"\\btorch::", "torch"}, {"\\bTF_[A-Z]\\w*\\(", "tensorflow"},
        {"\\bROOT::(?:RDataFrame|RDF::)", "rdataframe"}, {"\\bRNTuple(?:Model|Reader|Writer)\\b", "rntuple"},
        {"\\bROOT::Math::(?:PxPyPzE|PtEtaPhi|LorentzVector|XYZ|Polar|VectorUtil|Boost|Rotation|PxPyPzM)", "genvector"},
        {"\\bROOT::Minuit2::", "minuit2"}, {"\\bTMVA::", "tmva"}, {"\\b(?:RooStats::|Roo[A-Z]\\w+)", "roofit"},
        {"\\bTGeo\\w*", "tgeo"}, {"\\bG4[A-Z]\\w+", "geant4"}, {"\\bvecgeom::", "vecgeom"},
        {"\\bT(?:H[123][DFICS]|File|Tree|Chain|Canvas|LorentzVector|Graph\\w*|F[123]|Random3|ROOT|Profile)\\b", "root"},
        {"\\bsphere::mlink::", "mlink"}, {"\\bsnn::cls\\(", "pyhf"}, {"\\bsnn::(?:tensor|tf_tensor)\\(", "torch"},
    };

    private static void readModules(List<String> lines, String lang, Map<String, Evidence> modules) {
        final Pattern include = Pattern.compile("^\\s*#\\s*include\\s*[<\"]([^>\"]+)[>\"]");
        final Pattern pyImport = Pattern.compile("^\\s*(?:import\\s+([\\w.]+(?:\\s*,\\s*[\\w.]+)*)|from\\s+([\\w.]+)\\s+import\\b)");
        final Pattern snnUse = Pattern.compile("\\bsnn\\.(?:use|cpp)\\(([^)]*)\\)");
        final Pattern quoted = Pattern.compile("[\"']([\\w-]+)[\"']");
        final Pattern jlUsing = Pattern.compile("^\\s*(?:using|import)\\s+([\\w.: ,]+)");
        final Pattern fortranUse = Pattern.compile("(?i)^\\s*use\\s+(\\w+)");
        final List<Pattern[]> names = new ArrayList<>();
        for (String[] n : CPP_NAMES) {
            names.add(new Pattern[] {Pattern.compile(n[0])});
        }
        for (int i = 0; i < lines.size(); i++) {
            final String line = lines.get(i);
            final String t = line.trim();
            if (t.startsWith("//") || t.startsWith("#!")) {
                continue;
            }
            switch (lang) {
                case "python" -> {
                    if (t.startsWith("#")) {
                        continue;
                    }
                    final Matcher m = pyImport.matcher(line);
                    if (m.find()) {
                        final String what = m.group(1) != null ? m.group(1) : m.group(2);
                        for (String one : what.split("\\s*,\\s*")) {
                            final String top = one.trim().split("\\.")[0];
                            found(modules, PYTHON_IMPORTS.get(top), i, line);
                            if (one.trim().startsWith("ROOT.")) {
                                found(modules, pyRootPart(one.trim()), i, line);
                            }
                        }
                    }
                    final Matcher u = snnUse.matcher(line);
                    while (u.find()) {
                        final Matcher q = quoted.matcher(u.group(1));
                        while (q.find()) {
                            found(modules, Snn.neuronId(q.group(1)), i, line);
                        }
                    }
                    final Matcher part = Pattern.compile("\\bROOT\\.(\\w+(?:\\.\\w+)?)").matcher(line);
                    while (part.find()) {
                        found(modules, pyRootPart("ROOT." + part.group(1)), i, line);
                    }
                }
                case "julia" -> {
                    if (t.startsWith("#")) {
                        continue;
                    }
                    final Matcher m = jlUsing.matcher(line);
                    if (m.find()) {
                        for (String one : m.group(1).split("[,:\\s]+")) {
                            found(modules, JULIA_USING.get(one.replace(".", "")), i, line);
                        }
                    }
                    if (line.contains("SphereSNN.jets(") && line.contains(":fastjet")) {
                        found(modules, "fastjet", i, line);
                    }
                    if (line.contains("SphereSNN.jets(")) {
                        found(modules, "jetreconstruction", i, line);
                    }
                    if (line.contains("SphereSNN.material(")) {
                        found(modules, "geant4", i, line);
                    }
                    if (line.contains("SphereSNN.pyhf(")) {
                        found(modules, "pyhf", i, line);
                    }
                    if (line.contains("SphereSNN.golem95(")) {
                        found(modules, "golem95", i, line);
                    }
                    if (line.contains("SphereSNN.hub(") || line.contains("SphereMLink.")) {
                        found(modules, "mlink", i, line);
                    }
                    if (line.contains("SphereSNN.hub(") && line.contains("ROOT")) {
                        found(modules, "root", i, line);
                    }
                }
                case "fortran" -> {
                    final Matcher m = fortranUse.matcher(line);
                    if (m.find()) {
                        final String mod = m.group(1).toLowerCase(Locale.ROOT);
                        if (mod.startsWith("golem") || List.of("precision_golem", "matrice_s", "form_factor_type", "form_factor_1p",
                            "form_factor_2p", "form_factor_3p", "form_factor_4p", "form_factor_5p", "form_factor_6p", "tens_rec",
                            "tens_comb", "spinor", "parametre", "avh_olo").contains(mod)) {
                            found(modules, "golem95", i, line);
                        } else if (mod.equals("sphere_mlink")) {
                            found(modules, "mlink", i, line);
                        }
                    }
                }
                case "java" -> {
                    final Matcher m = Pattern.compile("^\\s*import\\s+(?:static\\s+)?com\\.sphere\\.core\\.(fastjet|hepmc3|minuit2|minuit|clhep"
                        + "|golem95|fjcontrib)\\b").matcher(line);
                    if (m.find()) {
                        found(modules, "sphere-java", i, line);
                    }
                    if (line.matches("^\\s*import\\s+com\\.sphere\\.core\\.ml\\..*")) {
                        found(modules, "mlink", i, line);
                    }
                }
                case "pythia" -> found(modules, line.matches("(?i)^\\s*PDF:pSet\\s*=\\s*LHAPDF.*") ? "lhapdf" : "pythia8", i, line);
                case "g4mac" -> {
                    if (t.startsWith("/")) {
                        found(modules, "geant4", i, line);
                    }
                }
                case "mg5" -> {
                    if (t.matches("(?i)^(generate|add process|import model|output|launch|set \\w+).*")) {
                        found(modules, "madgraph", i, line);
                    }
                    if (t.matches("(?i).*\\b(lhaid|pdlabel\\s*=\\s*lhapdf).*")) {
                        found(modules, "lhapdf", i, line);
                    }
                }
                default -> {                       // C++, ROOT macros
                    final Matcher m = include.matcher(line);
                    if (m.find()) {
                        found(modules, includeModule(m.group(1)), i, line);
                        if (m.group(1).contains("Pythia8Plugins/HepMC3")) {
                            found(modules, "hepmc3", i, line);
                        }
                        if (m.group(1).contains("Pythia8Plugins/FastJet3")) {
                            found(modules, "fastjet", i, line);
                        }
                        continue;
                    }
                    for (int k = 0; k < CPP_NAMES.length; k++) {
                        if (names.get(k)[0].matcher(line).find()) {
                            found(modules, CPP_NAMES[k][1], i, line);
                        }
                    }
                }
            }
        }
    }

    /**
     * For each module a program uses, the first line that uses it -- not the line including or importing it: the order
     * the program's data meets the modules (what the network replays when it dreams). A module only imported keeps its
     * import's line.
     */
    public static Map<String, Integer> usage(Reading r) {
        final Map<String, Integer> out = new LinkedHashMap<>();
        if (r.language().equals("graph")) {
            return out;
        }
        final List<String> code = code(r.lines(), r.language());
        final Map<String, String> alias = new LinkedHashMap<>();       // Python: the names a program gives its modules
        if (r.language().equals("python")) {
            final Pattern imp = Pattern.compile("^\\s*import\\s+([\\w.]+)(?:\\s+as\\s+(\\w+))?");
            final Pattern frm = Pattern.compile("^\\s*from\\s+([\\w.]+)\\s+import\\s+(.+)$");
            for (String l : code) {
                Matcher m = imp.matcher(l);
                if (m.find()) {
                    final String mod = PYTHON_IMPORTS.get(m.group(1).split("\\.")[0]);
                    if (mod != null) {
                        alias.put(m.group(2) != null ? m.group(2) : m.group(1).split("\\.")[0], mod);
                    }
                    continue;
                }
                m = frm.matcher(l);
                if (m.find()) {
                    final String mod = PYTHON_IMPORTS.get(m.group(1).split("\\.")[0]);
                    if (mod != null) {
                        for (String name : m.group(2).replaceAll("[()]", "").split(",")) {
                            final String[] as = name.trim().split("\\s+as\\s+");
                            if (!as[as.length - 1].isBlank()) {
                                alias.put(as[as.length - 1].trim(), mod);
                            }
                        }
                    }
                }
            }
        }
        final List<Pattern> names = new ArrayList<>();
        for (String[] n : CPP_NAMES) {
            names.add(Pattern.compile(n[0]));
        }
        final Map<String, Pattern> called = new LinkedHashMap<>();
        alias.forEach((a, mod) -> called.put(a, Pattern.compile("\\b" + Pattern.quote(a) + "\\s*[.(\\[]")));
        for (int i = 0; i < code.size(); i++) {
            final String l = code.get(i);
            final String t = l.trim();
            if (t.isEmpty() || t.startsWith("#include") || t.startsWith("import ") || t.startsWith("from ") || t.startsWith("using ")) {
                continue;
            }
            final int line = i + 1;
            switch (r.language()) {
                case "python" -> called.forEach((a, p) -> {
                    if (p.matcher(l).find()) {
                        out.putIfAbsent(alias.get(a), line);
                    }
                });
                case "cpp" -> {
                    for (int k = 0; k < CPP_NAMES.length; k++) {
                        if (names.get(k).matcher(l).find()) {
                            out.putIfAbsent(CPP_NAMES[k][1], line);
                        }
                    }
                }
                default -> {
                    final Map<String, Evidence> one = new LinkedHashMap<>();
                    readModules(List.of(l), r.language(), one);
                    one.keySet().forEach(mod -> out.putIfAbsent(mod, line));
                }
            }
        }
        for (Evidence e : r.modules().values()) {
            out.putIfAbsent(e.module(), e.line());
        }
        final List<Map.Entry<String, Integer>> sorted = new ArrayList<>(out.entrySet());
        sorted.sort(Map.Entry.comparingByValue());
        final Map<String, Integer> ordered = new LinkedHashMap<>();
        sorted.forEach(e -> ordered.put(e.getKey(), e.getValue()));
        return ordered;
    }

    /**
     * The flows of a graph from module to module: each wire from a module's cell to another module's cell, through any
     * cells of no module between them (a selection, a decision, a leading jet...).
     */
    public static List<String[]> flows(Path graph) throws IOException {
        final Object g = Json.parse(Files.readString(graph, StandardCharsets.UTF_8));
        final Map<String, String> module = new LinkedHashMap<>();
        for (Object c : Json.list(g, "cells")) {
            final String kind = Json.text(c, "kind", "");
            final String m = kind.contains(".") ? kind.substring(0, kind.indexOf('.')) : "";
            module.put(Json.text(c, "id", ""), m.isEmpty() || List.of("sphere", "flow", "source", "particles", "jets", "collection",
                "element", "param").contains(m) ? null : Snn.neuronId(m));
        }
        final Map<String, List<String>> next = new LinkedHashMap<>();
        for (Object w : Json.list(g, "wires")) {
            final String a = Json.text(w, "from", "").split("\\.")[0];
            final String b = Json.text(w, "to", "").split("\\.")[0];
            if (!a.isEmpty() && !b.isEmpty() && !a.equals(b)) {
                next.computeIfAbsent(a, k -> new ArrayList<>()).add(b);
            }
        }
        final List<String[]> out = new ArrayList<>();
        final Set<String> pairs = new java.util.HashSet<>();
        for (Map.Entry<String, String> start : module.entrySet()) {
            if (start.getValue() == null) {
                continue;
            }
            final java.util.Deque<String> todo = new java.util.ArrayDeque<>(next.getOrDefault(start.getKey(), List.of()));
            final Set<String> visited = new java.util.HashSet<>(List.of(start.getKey()));
            while (!todo.isEmpty()) {
                final String c = todo.poll();
                if (!visited.add(c)) {
                    continue;
                }
                final String m = module.get(c);
                if (m != null) {
                    if (!m.equals(start.getValue()) && pairs.add(start.getValue() + ">" + m)) {
                        out.add(new String[] {start.getValue(), m});
                    }
                    continue;                           // a module's cell ends the flow from this one
                }
                todo.addAll(next.getOrDefault(c, List.of()));
            }
        }
        return out;
    }

    private static String pyRootPart(String name) {
        if (name.matches("ROOT\\.(RDataFrame|RDF)\\b.*")) {
            return "rdataframe";
        }
        if (name.matches("ROOT\\.(Roo\\w+|RooFit|RooStats)\\b.*")) {
            return "roofit";
        }
        if (name.startsWith("ROOT.TMVA")) {
            return "tmva";
        }
        if (name.startsWith("ROOT.Math")) {
            return "genvector";
        }
        if (name.startsWith("ROOT.TGeo")) {
            return "tgeo";
        }
        if (name.contains("RNTuple")) {
            return "rntuple";
        }
        if (name.startsWith("ROOT.Minuit2")) {
            return "minuit2";
        }
        return null;
    }

    private static void readGraph(String raw, Map<String, Evidence> modules, List<Param> physics) {
        final Object g = Json.parse(raw);
        final List<Object> cells = Json.list(g, "cells");
        if (Json.get(g, "events") instanceof Number n) {
            physics.add(new Param("gen.events", "events", String.valueOf(n.longValue()), 0));
        }
        if (Json.get(g, "seed") instanceof Number n) {
            physics.add(new Param("seed", "seed", String.valueOf(n.longValue()) + " (the graph's)", 0));
        }
        for (int i = 0; i < cells.size(); i++) {
            final Object c = cells.get(i);
            final String kind = Json.text(c, "kind", "");
            final String title = Json.text(c, "title", Json.text(c, "id", kind));
            final String module = kind.contains(".") ? kind.substring(0, kind.indexOf('.')) : "";
            if (!module.isEmpty() && !List.of("sphere", "flow", "source", "particles", "jets", "collection", "element", "param")
                .contains(module)) {
                found(modules, Snn.neuronId(module), i, "cell '" + title + "' (" + kind + ")");
            }
            final Object p = Json.get(c, "params");
            final int at = -(i + 1);            // a cell, not a line: shown as the cell's number
            switch (kind) {
                case "fastjet.cluster" -> {
                    add(physics, "jet.algorithm", algorithm(Json.text(p, "algorithm", "")), at);
                    add(physics, "jet.R", Json.text(p, "R", null), at);
                    add(physics, "jet.ptmin", Json.text(p, "ptmin", null), at);
                }
                case "pythia8.generator" -> {
                    final String settings = Json.text(p, "settings", "");
                    final List<String> ls = List.of(settings.split("\\r?\\n"));
                    final List<Param> inner = new ArrayList<>();
                    readPhysics(ls, "pythia", inner);
                    for (Param q : inner) {
                        physics.add(new Param(q.key(), q.title(), q.value(), at));
                    }
                }
                case "lhapdf.pdf" -> {
                    add(physics, "pdf.set", Json.text(p, "set", null), at);
                    add(physics, "pdf.member", Json.text(p, "member", null), at);
                }
                case "geant4.calorimeter" -> {
                    add(physics, "g4.materials", Json.text(p, "material", null), at);
                    add(physics, "g4.physics", Json.text(p, "physics", null), at);
                    add(physics, "g4.cut", Json.text(p, "cut", null), at);
                }
                case "particles.select" -> {
                    add(physics, "particles.ptmin", Json.text(p, "ptmin", null), at);
                    add(physics, "particles.etamax", Json.text(p, "etamax", null), at);
                }
                case "root.tree", "root.hist1d", "hepmc3.writer" -> add(physics, "io.output", Json.text(p, "file", null), at);
                default -> {
                }
            }
        }
    }

    private static void add(List<Param> physics, String key, String value, int line) {
        if (value != null && !value.isBlank() && !value.equals("null")) {
            physics.add(new Param(key, TITLES.getOrDefault(key, key), value.trim(), line));
        }
    }

    // ------------------------------------------------------------------
    // The physics a program sets
    // ------------------------------------------------------------------

    static final Map<String, String> TITLES = Map.ofEntries(
        Map.entry("jet.algorithm", "jet algorithm"), Map.entry("jet.R", "jet radius R"), Map.entry("jet.ptmin", "jet pT min [GeV]"),
        Map.entry("jet.etamax", "jet |eta| max"), Map.entry("jet.rapmax", "jet |y| max"), Map.entry("jet.variableR", "variable-R jets"),
        Map.entry("groom.softdrop", "SoftDrop (beta, z_cut)"), Map.entry("groom.trimming", "trimming"), Map.entry("groom.pruning", "pruning"),
        Map.entry("substructure", "substructure"), Map.entry("pileup", "pile-up subtraction"),
        Map.entry("gen.sqrts", "sqrt(s) [GeV]"), Map.entry("gen.beams", "beams"), Map.entry("gen.process", "process"),
        Map.entry("gen.pthatmin", "pT-hat min [GeV]"), Map.entry("gen.mhatmin", "m-hat min [GeV]"), Map.entry("gen.tune", "tune"),
        Map.entry("gen.events", "events"), Map.entry("gen.off", "switched off"), Map.entry("gen.mgmodel", "model (MadGraph)"),
        Map.entry("seed", "seed"), Map.entry("pdf.set", "PDF set"), Map.entry("pdf.member", "PDF member"),
        Map.entry("g4.physics", "Geant4 physics list"), Map.entry("g4.em", "Geant4 EM physics"), Map.entry("g4.materials", "materials"),
        Map.entry("g4.cut", "production cut"), Map.entry("g4.gun", "particle gun"),
        Map.entry("stat.method", "statistical method"), Map.entry("stat.teststat", "test statistic"), Map.entry("stat.calc", "calculator"),
        Map.entry("stat.model", "statistical model"), Map.entry("stat.minimizer", "minimizer"),
        Map.entry("ml.optimizer", "optimizer"), Map.entry("ml.lr", "learning rate"), Map.entry("ml.epochs", "epochs"),
        Map.entry("ml.batch", "batch size"), Map.entry("ml.deterministic", "deterministic"), Map.entry("ml.architecture", "architecture"),
        Map.entry("particles.ptmin", "particle pT min [GeV]"), Map.entry("particles.etamax", "particle |eta| max"),
        Map.entry("io.input", "reads"), Map.entry("io.output", "writes"));

    /** A rule reading a setting: the pattern, the key, how the value is made from the match. */
    private record Rule(Pattern pattern, String key, Function<Matcher, String> value, Set<String> languages) {
    }

    private static final List<Rule> RULES = new ArrayList<>();

    /** The opening of a constructor's arguments, the variable it makes named or not: "(", " def(", " sd{". */
    private static final String NAMED = "(?:[A-Za-z_]\\w*\\s*)?[({]";

    private static void rule(String regex, String key, Function<Matcher, String> value, String... langs) {
        RULES.add(new Rule(Pattern.compile(regex), key, value, Set.of(langs)));
    }

    private static Function<Matcher, String> group(int g) {
        return m -> m.group(g);
    }

    static {
        // Jets
        // a constructor is written JetDefinition(...), or with the variable it makes: JetDefinition def(...), SoftDrop sd{...}
        rule("JetDefinition\\s*" + NAMED + "\\s*(?:[\\w:.]*?)(antikt|kt|cambridge|ee_kt|ee_genkt|genkt|cambridge_for_passive)_algorithm"
            + "\\s*,\\s*([0-9.]+)", "jet.R", group(2));
        rule("JetDefinition\\s*" + NAMED + "\\s*(?:[\\w:.]*?)(antikt|kt|cambridge|ee_kt|ee_genkt|genkt|cambridge_for_passive)_algorithm",
            "jet.algorithm", m -> algorithm(m.group(1)));
        rule("JetAlgorithm\\.(AntiKt|Kt|CA|Cambridge|Durham|EEKt|GenKt)\\b", "jet.algorithm", m -> algorithm(m.group(1)), "julia");
        rule("algorithm\\s*=\\s*:(antikt|kt|ca|cambridge|durham|ee_kt|genkt)\\b", "jet.algorithm", m -> algorithm(m.group(1)), "julia");
        rule("SphereSNN\\.jets\\([^)]*\\bR\\s*=\\s*([0-9.]+)", "jet.R", group(1), "julia");
        rule("SphereSNN\\.jets\\(", "jet.algorithm", m -> "anti-kt", "julia");
        rule("\\binclusive_jets\\s*\\(\\s*(?:ptmin\\s*=\\s*)?([0-9]+(?:\\.[0-9]*)?)", "jet.ptmin", group(1));
        rule("\\bSelectorPtMin\\s*\\(\\s*([0-9.]+)", "jet.ptmin", group(1));
        rule("\\bSelectorAbsEtaMax\\s*\\(\\s*([0-9.]+)", "jet.etamax", group(1));
        rule("\\bSelectorAbsRapMax\\s*\\(\\s*([0-9.]+)", "jet.rapmax", group(1));
        rule("\\b(?:std::)?f?abs\\s*\\(\\s*[\\w.\\[\\]()>-]*\\.eta\\(\\)\\s*\\)\\s*<=?\\s*([0-9.]+)", "jet.etamax", group(1));
        rule("\\bVariableRPlugin\\b|\\bVariableR\\s*\\(", "jet.variableR", m -> "yes");
        rule("(?<!Recursive)\\bSoftDrop\\s*" + NAMED + "\\s*(?:beta\\s*=\\s*)?([-0-9.]+)\\s*,\\s*(?:symmetry_cut\\s*=\\s*|zcut\\s*=\\s*)?([0-9.]+)",
            "groom.softdrop", m -> "beta = " + m.group(1) + ", z_cut = " + m.group(2));
        rule("\\bRecursiveSoftDrop\\s*" + NAMED, "substructure", m -> "recursive SoftDrop");
        rule("\\bNsubjettiness(?:Ratio)?\\s*" + NAMED, "substructure", m -> "N-subjettiness");
        rule("\\bEnergyCorrelator(?:Ratio|C2|D2|N2|M2|U\\d)?\\s*" + NAMED, "substructure", m -> "energy correlation functions");
        rule("\\bLund(?:Generator|Declustering|Plane)\\b", "substructure", m -> "Lund jet plane");
        rule("\\bPruner\\s*" + NAMED, "groom.pruning", m -> "yes");
        rule("\\bFilter\\s*" + NAMED + ".*SelectorPtFractionMin", "groom.trimming", m -> "yes");
        rule("\\b(?:Grid|Jet)MedianBackgroundEstimator\\b", "pileup", m -> "area-median (rho)");
        rule("\\bConstituentSubtractor\\b", "pileup", m -> "constituent subtraction");
        rule("\\bAreaDefinition\\s*" + NAMED + "|\\bClusterSequenceArea\\b", "pileup", m -> "jet areas");
        // Generators: Pythia 8 settings, wherever they are written (readString, a .cmnd file, a graph's cell)
        rule("Beams:eCM\\s*=\\s*([0-9.eE+]+)", "gen.sqrts", m -> number(m.group(1)));
        rule("Beams:id([AB])\\s*=\\s*(-?\\d+)", "gen.beams", m -> m.group(1) + ": " + particle(m.group(2)));
        rule("\\b((?:HardQCD|SoftQCD|Top|HiggsSM|HiggsBSM|WeakSingleBoson|WeakDoubleBoson|WeakBosonAndParton|PromptPhoton"
            + "|Charmonium|Bottomonium|NewGaugeBoson|SUSY|ExcitedFermion|LeptoQuark|HiddenValley|ExtraDimensions\\w*|Onia)"
            + ":[\\w*]+)\\s*=\\s*(?:on|true|1)\\b", "gen.process", group(1));
        rule("PhaseSpace:pTHatMin\\s*=\\s*([0-9.eE+]+)", "gen.pthatmin", m -> number(m.group(1)));
        rule("PhaseSpace:mHatMin\\s*=\\s*([0-9.eE+]+)", "gen.mhatmin", m -> number(m.group(1)));
        rule("Tune:(pp|ee)\\s*=\\s*(\\d+)", "gen.tune", m -> "Tune:" + m.group(1) + " = " + m.group(2));
        rule("PDF:pSet\\s*=\\s*(?:LHAPDF6:)?([A-Za-z][\\w.+-]*)", "pdf.set", group(1));
        rule("Random:seed\\s*=\\s*(\\d+)", "seed", m -> m.group(1) + " (Pythia)");
        rule("Main:numberOfEvents\\s*=\\s*(\\d+)", "gen.events", group(1));
        rule("((?:HadronLevel:all|HadronLevel:Hadronize|PartonLevel:MPI|PartonLevel:ISR|PartonLevel:FSR|PartonLevel:all))"
            + "\\s*=\\s*(?:off|false|0)\\b", "gen.off", group(1));
        // MadGraph cards
        rule("(?i)^\\s*(?:generate|add process)\\s+(.+?)\\s*(?:@\\d+)?\\s*$", "gen.process", m -> m.group(1).trim(), "mg5");
        rule("(?i)^\\s*import model\\s+(\\S+)", "gen.mgmodel", group(1), "mg5");
        rule("(?i)^\\s*set\\s+(?:run_card\\s+)?ebeam1\\s+([0-9.eE+]+)", "gen.sqrts", m -> number(String.valueOf(2 * Double.parseDouble(m.group(1)))), "mg5");
        rule("(?i)^\\s*set\\s+(?:run_card\\s+)?nevents\\s+(\\d+)", "gen.events", group(1), "mg5");
        rule("(?i)^\\s*set\\s+(?:run_card\\s+)?iseed\\s+(\\d+)", "seed", m -> m.group(1) + " (MadGraph)", "mg5");
        rule("(?i)^\\s*set\\s+(?:run_card\\s+)?lhaid\\s+(\\d+)", "pdf.set", m -> "LHAPDF id " + m.group(1), "mg5");
        // PDFs
        rule("\\bmkPDF\\s*\\(\\s*[\"']([^\"']+)[\"']\\s*(?:,\\s*(\\d+))?", "pdf.set", group(1));
        rule("\\bmkPDF\\s*\\(\\s*[\"'][^\"']+[\"']\\s*,\\s*(\\d+)", "pdf.member", group(1));
        // Geant4
        rule("\\bnew\\s+(FTFP_BERT\\w*|QGSP_\\w+|QBBC\\w*|Shielding\\w*|LBE|FTFP_INCLXX\\w*|QGS_BIC|FTF_BIC|NuBeam)\\b", "g4.physics", group(1));
        rule("GetReferencePhysList\\s*\\(\\s*\"(\\w+)\"", "g4.physics", group(1));
        rule("\\b(G4Em(?:Standard|Livermore|Penelope|LowEP)Physics(?:_option\\d|_SS|_WVI|_GS)?)\\b", "g4.em", group(1));
        rule("FindOrBuildMaterial\\s*\\(\\s*\"(G4_\\w+)\"", "g4.materials", group(1));
        rule("Set(?:Default)?CutValue\\s*\\(\\s*([0-9.]+)\\s*\\*\\s*(\\w+)", "g4.cut", m -> m.group(1) + " " + m.group(2));
        rule("^\\s*/run/setCut\\s+([0-9.]+)\\s*(\\w*)", "g4.cut", m -> m.group(1) + " " + (m.group(2).isEmpty() ? "mm" : m.group(2)), "g4mac");
        rule("^\\s*/gun/particle\\s+(\\S+)", "g4.gun", group(1), "g4mac");
        rule("^\\s*/gun/energy\\s+([0-9.]+)\\s*(\\w+)", "g4.gun", m -> m.group(1) + " " + m.group(2), "g4mac");
        rule("^\\s*/run/beamOn\\s+(\\d+)", "gen.events", group(1), "g4mac");
        rule("BeamOn\\s*\\(\\s*(\\d+)", "gen.events", group(1));
        // Statistics
        rule("\\bpyhf\\.infer\\.hypotest\\s*\\(", "stat.method", m -> "CLs hypothesis test");
        rule("\\bupper_limits?\\b|\\bupperlimit\\b", "stat.method", m -> "CLs upper limit");
        rule("\\btest_stat\\s*=\\s*[\"'](\\w+)[\"']", "stat.teststat", group(1));
        rule("\\bcalctype\\s*=\\s*[\"'](\\w+)[\"']", "stat.calc", group(1));
        rule("\\bpyhf\\.simplemodels\\.(\\w+)", "stat.model", m -> "pyhf " + m.group(1));
        rule("\\bpyhf\\.Workspace\\s*\\(", "stat.model", m -> "HistFactory workspace");
        rule("\\b(HypoTestInverter|ProfileLikelihoodCalculator|AsymptoticCalculator|FrequentistCalculator|HybridCalculator)\\b",
            "stat.method", group(1));
        rule("\\bsnn::cls\\s*\\(", "stat.method", m -> "CLs (pyhf, through the gateway)");
        rule("\\.(migrad|hesse|minos)\\s*\\(", "stat.minimizer", m -> m.group(1).toUpperCase(Locale.ROOT));
        rule("\\bMn(Migrad|Hesse|Minos|Simplex|Scan)\\b", "stat.minimizer", m -> m.group(1).toUpperCase(Locale.ROOT));
        // Machine learning
        rule("\\b(?:optim\\.|optimizers\\.)(Adam|AdamW|SGD|RMSprop|Adagrad|Nadam|Lion|LBFGS)\\b", "ml.optimizer", group(1));
        rule("\\b(?:lr|learning_rate)\\s*=\\s*([0-9.]+(?:[eE][-+]?\\d+)?)", "ml.lr", group(1));
        rule("\\bepochs\\s*=\\s*(\\d+)", "ml.epochs", group(1));
        rule("\\bfor\\s+epoch\\s+in\\s+range\\s*\\(\\s*(\\d+)\\s*\\)", "ml.epochs", group(1));
        rule("\\bbatch_size\\s*=\\s*(\\d+)", "ml.batch", group(1));
        rule("use_deterministic_algorithms\\s*\\(\\s*True|enable_op_determinism\\s*\\(", "ml.deterministic", m -> "yes");
        rule("\\bnn\\.(Conv[123]d)\\b|\\blayers\\.(Conv[123]D)\\b", "ml.architecture", m -> "convolutional");
        rule("\\bnn\\.(LSTM|GRU|RNN)\\b|\\blayers\\.(LSTM|GRU|SimpleRNN)\\b", "ml.architecture", m -> "recurrent");
        rule("\\bnn\\.(TransformerEncoder\\w*|MultiheadAttention)\\b|\\blayers\\.MultiHeadAttention\\b", "ml.architecture", m -> "attention (transformer)");
        rule("\\bnn\\.Linear\\b|\\blayers\\.Dense\\b", "ml.architecture", m -> "fully connected");
        rule("\\btorch_geometric\\b", "ml.architecture", m -> "graph neural network (PyTorch Geometric)");
        // Seeds
        rule("\\btorch\\.manual_seed\\s*\\(\\s*(\\d+)", "seed", m -> m.group(1) + " (PyTorch)");
        rule("\\b(?:tf\\.random\\.set_seed|keras\\.utils\\.set_random_seed)\\s*\\(\\s*(\\d+)", "seed", m -> m.group(1) + " (TensorFlow/Keras)");
        rule("\\bnp\\.random\\.seed\\s*\\(\\s*(\\d+)", "seed", m -> m.group(1) + " (numpy)");
        rule("\\bdefault_rng\\s*\\(\\s*(\\d+)", "seed", m -> m.group(1) + " (numpy Generator)");
        rule("\\bjax\\.random\\.(?:PRNGKey|key)\\s*\\(\\s*(\\d+)", "seed", m -> m.group(1) + " (JAX)");
        rule("\\bTRandom3\\s*\\w*\\s*[({]\\s*([1-9]\\d*)\\s*[)}]", "seed", m -> m.group(1) + " (TRandom3)");
        rule("\\bSetSeed\\s*\\(\\s*([1-9]\\d*)\\s*\\)", "seed", m -> m.group(1) + " (ROOT)");
        rule("\\bsetTheSeed\\s*\\(\\s*([1-9]\\d*)", "seed", m -> m.group(1) + " (CLHEP/Geant4)");
        rule("\\bRandom\\.seed!\\s*\\(\\s*(\\d+)", "seed", m -> m.group(1) + " (Julia)", "julia");
        // Files read and written
        rule("\\bTFile(?:::Open)?\\s*(?:\\w+\\s*)?\\(\\s*\"([^\"]+)\"\\s*,\\s*\"(?i:recreate|new|create|update)\"", "io.output", group(1));
        rule("\\bTFile::Open\\s*\\(\\s*\"([^\"]+)\"\\s*\\)|\\bTFile::Open\\s*\\(\\s*\"([^\"]+)\"\\s*,\\s*\"(?i:read)\"",
            "io.input", m -> m.group(1) != null ? m.group(1) : m.group(2));
        rule("\\bROOT\\.TFile(?:\\.Open)?\\s*\\(\\s*[\"']([^\"']+)[\"']\\s*,\\s*[\"'](?i:recreate|new|create|update)[\"']", "io.output", group(1));
        rule("\\buproot\\.open\\s*\\(\\s*[\"']([^\"']+)", "io.input", group(1));
        rule("\\buproot\\.(?:recreate|create|update)\\s*\\(\\s*[\"']([^\"']+)", "io.output", group(1));
        rule("\\bRDataFrame\\s*\\(\\s*[\"']\\w+[\"']\\s*,\\s*[\"']([^\"']+)", "io.input", group(1));
        rule("\\.Snapshot\\s*\\(\\s*[\"']\\w+[\"']\\s*,\\s*[\"']([^\"']+)", "io.output", group(1));
        rule("\\bWriterAscii\\w*\\s*(?:\\w+\\s*)?\\(\\s*[\"']([^\"']+)", "io.output", group(1));
        rule("\\bReaderAscii\\w*\\s*(?:\\w+\\s*)?\\(\\s*[\"']([^\"']+)", "io.input", group(1));
        rule("\\bpyhepmc\\.open\\s*\\(\\s*[\"']([^\"']+)[\"']\\s*,\\s*[\"']w", "io.output", group(1));
        rule("\\bsavefig\\s*\\(\\s*[\"']([^\"']+)", "io.output", group(1));
        rule("\\btorch\\.save\\s*\\([^,]+,\\s*[\"']([^\"']+)", "io.output", group(1));
        rule("\\bsnn\\.jets_to_root\\s*\\(\\s*[\"']([^\"']+)", "io.output", group(1));
    }

    private static void readPhysics(List<String> lines, String lang, List<Param> physics) {
        final Set<String> seen = new java.util.HashSet<>();
        for (int i = 0; i < lines.size(); i++) {
            final String line = lines.get(i);
            final String t = line.trim();
            if (t.startsWith("//") || (t.startsWith("#") && !lang.equals("cpp")) || t.startsWith("!")) {
                continue;
            }
            for (Rule r : RULES) {
                if (!r.languages().isEmpty() && !r.languages().contains(lang)) {
                    continue;
                }
                final Matcher m = r.pattern().matcher(line);
                while (m.find()) {
                    final String v;
                    try {
                        v = r.value().apply(m);
                    } catch (RuntimeException e) {
                        continue;
                    }
                    if (v != null && !v.isBlank() && seen.add(r.key() + "\u0000" + v)) {
                        physics.add(new Param(r.key(), TITLES.getOrDefault(r.key(), r.key()), v, i + 1));
                    }
                }
            }
        }
        // the events generated: the bound of the loop that asks the generator for them
        final Pattern cLoop = Pattern.compile("for\\s*\\(\\s*(?:int|long|size_t|auto|unsigned)?\\s*\\w+\\s*=\\s*0\\s*;\\s*\\w+\\s*<\\s*(\\d+)\\s*;");
        final Pattern pyLoop = Pattern.compile("^\\s*for\\s+\\w+\\s+in\\s+(?:range|tqdm\\.trange|trange)\\s*\\(\\s*(\\d+)\\s*\\)");
        for (int i = 0; i < lines.size(); i++) {
            final Matcher m = (lang.equals("python") ? pyLoop : cLoop).matcher(lines.get(i));
            if (!m.find()) {
                continue;
            }
            for (int j = i; j < Math.min(lines.size(), i + 4); j++) {
                if (lines.get(j).matches(".*\\b\\w+\\s*(?:\\.|->)\\s*next\\s*\\(\\s*\\).*") && seen.add("gen.events\u0000" + m.group(1))) {
                    physics.add(new Param("gen.events", TITLES.get("gen.events"), m.group(1), i + 1));
                    break;
                }
            }
        }
    }

    /** A jet algorithm as a paper names it. */
    static String algorithm(String raw) {
        final String a = raw == null ? "" : raw.toLowerCase(Locale.ROOT).replace("_algorithm", "").replace("-", "").replace("_", "");
        return switch (a) {
            case "antikt" -> "anti-kt";
            case "kt" -> "kt";
            case "cambridge", "ca", "cambridgeaachen", "cambridgeforpassive" -> "Cambridge/Aachen";
            case "eekt", "durham" -> "Durham (e+e- kt)";
            case "eegenkt", "genkt" -> "generalized kt";
            default -> raw;
        };
    }

    private static String number(String s) {
        try {
            final double v = Double.parseDouble(s);
            return v == Math.rint(v) && Math.abs(v) < 1e15 ? String.valueOf((long) v) : String.valueOf(v);
        } catch (NumberFormatException e) {
            return s;
        }
    }

    private static String particle(String pdg) {
        return switch (pdg.trim()) {
            case "2212" -> "p";
            case "-2212" -> "pbar";
            case "11" -> "e-";
            case "-11" -> "e+";
            case "13" -> "mu-";
            case "-13" -> "mu+";
            case "2112" -> "n";
            case "22" -> "gamma";
            case "1000822080" -> "Pb";
            case "1000791970" -> "Au";
            default -> "PDG " + pdg.trim();
        };
    }

    // ------------------------------------------------------------------
    // The lint that knows physics
    // ------------------------------------------------------------------

    /** A mistake found: the rule, how bad (error, warn, hint), the line, what is wrong and how to set it right. */
    public record Hint(String rule, String severity, int line, String text, String fix) {
    }

    /** The lines with their comments blanked out (strings kept: settings live in them). */
    static List<String> code(List<String> lines, String lang) {
        final List<String> out = new ArrayList<>();
        final boolean cLike = !List.of("python", "julia", "pythia", "g4mac", "mg5", "fortran").contains(lang);
        boolean block = false;
        for (String line : lines) {
            final StringBuilder s = new StringBuilder(line.length());
            char quote = 0;
            for (int k = 0; k < line.length(); k++) {
                final char c = line.charAt(k);
                final char d = k + 1 < line.length() ? line.charAt(k + 1) : 0;
                if (block) {
                    if (cLike && c == '*' && d == '/' || !cLike && c == '=' && d == '#') {
                        block = false;
                        k++;
                    }
                    s.append(' ');
                    continue;
                }
                if (quote != 0) {
                    s.append(c);
                    if (c == '\\' && d != 0) {
                        s.append(d);
                        k++;
                    } else if (c == quote) {
                        quote = 0;
                    }
                    continue;
                }
                if (cLike && c == '\'') {             // a character literal: '"', '\'', 'x'
                    final int end = line.indexOf('\'', k + (d == '\\' ? 3 : 2));
                    if (end > k && end - k <= 4) {
                        s.append(line, k, end + 1);
                        k = end;
                        continue;
                    }
                }
                if (c == '"' || c == '\'' && !cLike) {
                    quote = c;
                    s.append(c);
                    continue;
                }
                if (cLike && c == '/' && d == '/' || !cLike && c == '#' && d != '=' || lang.equals("fortran") && c == '!') {
                    break;
                }
                if (cLike && c == '/' && d == '*' || lang.equals("julia") && c == '#' && d == '=') {
                    block = true;
                    k++;
                    s.append("  ");
                    continue;
                }
                s.append(c);
            }
            out.add(s.toString());
        }
        return out;
    }

    private static int indent(String l) {
        int k = 0;
        while (k < l.length() && (l.charAt(k) == ' ' || l.charAt(k) == '\t')) {
            k += l.charAt(k) == '\t' ? 4 : 1;
        }
        return k;
    }

    /** Whether a line runs inside a loop: braces walked back in C-like code, indentation in Python and Julia. */
    static boolean insideLoop(List<String> code, int idx, String lang) {
        if (lang.equals("python") || lang.equals("julia")) {
            int level = indent(code.get(idx));
            for (int j = idx - 1; j >= 0 && level > 0; j--) {
                final String l = code.get(j);
                if (l.isBlank()) {
                    continue;
                }
                final int ind = indent(l);
                if (ind < level) {
                    final String t = l.trim();
                    if (t.matches("(?:async\\s+)?(?:for|while)\\b.*")) {
                        return true;
                    }
                    if (t.matches("(?:def|class|function|module|struct)\\b.*")) {
                        return false;
                    }
                    level = ind;
                }
            }
            return false;
        }
        if (idx > 0 && code.get(idx - 1).matches("^\\s*(?:for|while)\\s*\\(.*\\)\\s*$")) {
            return true;
        }
        int depth = 0;
        for (int j = idx - 1; j >= 0; j--) {
            final String l = code.get(j);
            for (int c = l.length() - 1; c >= 0; c--) {
                final char ch = l.charAt(c);
                if (ch == '}') {
                    depth++;
                } else if (ch == '{') {
                    if (depth > 0) {
                        depth--;
                        continue;
                    }
                    String head = l.substring(0, c).trim();
                    if (head.isEmpty() && j > 0) {
                        head = code.get(j - 1).trim();
                    }
                    if (head.matches(".*\\b(?:for|while|do)\\b.*")) {
                        return true;
                    }
                    if (head.matches(".*\\)\\s*(?:const)?\\s*(?:override|noexcept)?\\s*") && !head.matches(".*\\b(?:if|switch|catch)\\b.*")
                        || head.matches(".*\\b(?:class|struct|namespace)\\b.*")) {
                        return false;               // a function's body: no loop around it here
                    }
                }
            }
        }
        return false;
    }

    private static final Pattern ENERGY = Pattern.compile("(?:[A-Za-z_][\\w\\[\\]]*(?:\\.|->))?(?:E|e|energy|Energy|en|En)(?:\\(\\))?");

    public static List<Hint> lint(Reading r) {
        final List<Hint> out = new ArrayList<>();
        final String lang = r.language();
        if (lang.equals("graph")) {
            return out;
        }
        final List<String> code = code(r.lines(), lang);
        final String all = String.join("\n", code);
        final boolean py = lang.equals("python");
        final boolean cpp = lang.equals("cpp");

        // Pythia objects, by name
        final Set<String> pythias = new TreeSet<>();
        final Matcher pv = Pattern.compile("(?:Pythia8::)?\\bPythia\\s+(\\w+)\\s*[({;]|(\\w+)\\s*=\\s*pythia8\\.Pythia\\s*\\(|"
            + "(?:Pythia8::)?Pythia\\s*\\*\\s*(\\w+)\\s*=").matcher(all);
        while (pv.find()) {
            pythias.add(pv.group(1) != null ? pv.group(1) : pv.group(2) != null ? pv.group(2) : pv.group(3));
        }
        final boolean usesPythia = !pythias.isEmpty() || all.contains("Pythia8::Pythia") || all.contains("pythia8.Pythia(");

        final Pattern atan = Pattern.compile("\\b(?:std::)?(?:atan|arctan)\\s*\\(([^;]*?)/([^;]*?)\\)");
        final Pattern dphi = Pattern.compile("([\\w.\\[\\]>-]*[pP]hi\\w*(?:\\(\\))?)\\s*-\\s*([\\w.\\[\\]>-]*[pP]hi\\w*(?:\\(\\))?)");
        final Pattern wrapped = Pattern.compile("(?i)delta_?phi|phi_mpi_pi|mpi_pi|M_PI|\\bpi\\b|TMath::Pi|np\\.pi|math\\.pi|remainder|fmod|"
            + "twopi|TwoPi|wrap|% *\\(?2|deltaR|delta_R|DeltaR|\\.delta_phi_to|π");
        final Pattern sqrt = Pattern.compile("\\bsqrt\\s*\\((.*)\\)");
        final Pattern csTemp = Pattern.compile("ClusterSequence(?:Area|ActiveArea|PassiveArea)?\\s*\\((?:[^()]|\\([^()]*\\))*\\)\\s*\\.\\s*"
            + "(inclusive_jets|exclusive_jets\\w*)");
        final Pattern jetsAssigned = Pattern.compile("(?:auto|std::vector\\s*<\\s*(?:fastjet::)?PseudoJet\\s*>|vector\\s*<\\s*PseudoJet\\s*>)?"
            + "\\s*\\b(\\w+)\\s*=\\s*[^;=]*?\\binclusive_jets\\s*\\(");
        final Pattern g4print = Pattern.compile("(?:->|\\.)Get(?:Radlen|NuclearInterLength|Density|KineticEnergy|TotalEnergyDeposit|StepLength"
            + "|TrackLength)\\s*\\(\\s*\\)(?!\\s*/)");
        final Pattern unitlessCut = Pattern.compile("\\bSet(?:Cut|DefaultCut)Value\\s*\\(\\s*[0-9.]+\\s*[,)]|\\bSetProductionCut\\s*\\(\\s*[0-9.]+\\s*[,)]");
        final Pattern unitlessSolid = Pattern.compile("\\bnew\\s+G4(?:Box|Tubs|Cons|Sphere|Trd|Orb|Para)\\s*\\(\\s*\"[^\"]*\"\\s*,\\s*[0-9.]+\\s*[,)]");
        final Pattern clockSeed = Pattern.compile("\\bTRandom3\\s*\\w*\\s*[({]\\s*0\\s*[)}]|\\bSetSeed\\s*\\(\\s*0\\s*\\)|\\bsrand\\s*\\(\\s*(?:time|std::time)\\s*\\("
            + "|\\bseed\\s*\\(\\s*(?:int\\s*\\()?\\s*time\\.time\\s*\\(|\\bnp\\.random\\.seed\\s*\\(\\s*\\)|\\brandom\\.seed\\s*\\(\\s*\\)"
            + "|\\bdefault_rng\\s*\\(\\s*\\)|\\btorch\\.seed\\s*\\(\\s*\\)|\\bstd::random_device\\b");
        final Pattern floatEq = Pattern.compile("\\b(?:pt|perp|m|eta|rap|phi|E|e|px|py|pz|m2|Pt|Eta|Phi|M)\\s*\\(\\s*\\)\\s*[!=]=\\s*[-+]?[0-9.]+");
        final Pattern absPath = Pattern.compile("[\"'](?:[A-Za-z]:[\\\\/]|/home/|/Users/|/afs/|/eos/|/cvmfs/)[^\"']*[\"']");
        final Pattern bigThreshold = Pattern.compile("\\b(?:pt|perp|E|e|m|Et)\\s*\\(\\s*\\)\\s*[<>]=?\\s*(\\d{5,}(?:\\.\\d*)?)");
        final boolean gev = all.contains("Units::GEV");

        for (int i = 0; i < code.size(); i++) {
            final String l = code.get(i);
            if (l.isBlank()) {
                continue;
            }
            final int line = i + 1;
            Matcher m = atan.matcher(l);
            if (m.find() && m.group(1).matches("(?i).*(?:p_?y|\\by\\b|\\.y\\(\\)).*") && m.group(2).matches("(?i).*(?:p_?x|\\bx\\b|\\.x\\(\\)).*")) {
                out.add(new Hint("phi-atan", "error", line, "phi from atan(py/px) folds two quadrants into one: it is off by pi whenever px < 0.",
                    py ? "math.atan2(py, px), np.arctan2(py, px), or the library's phi()" : "std::atan2(py, px), or the library's phi() / phi_std()"));
            }
            m = dphi.matcher(l);
            if (m.find() && !m.group(1).equals(m.group(2))) {
                final String around = String.join(" ", code.subList(Math.max(0, i - 1), Math.min(code.size(), i + 3)));
                if (!wrapped.matcher(around).find()) {
                    out.add(new Hint("dphi-wrap", "warn", line, "a delta phi taken as a plain difference is not wrapped into [-pi, pi]: "
                        + "Delta R and back-to-back cuts go wrong near phi = +-pi (unless it is wrapped further on).",
                        cpp ? "fastjet's j1.delta_phi_to(j2), TVector2::Phi_mpi_pi(d), ROOT::Math::VectorUtil::DeltaPhi(a, b)"
                            : "d = (d + pi) % (2*pi) - pi, or vector's deltaphi()"));
                }
            }
            m = sqrt.matcher(l);
            if (m.find()) {
                final String inner = m.group(1);
                final String e = ENERGY.pattern();
                if (inner.contains("-") && !inner.matches(".*\\b(?:max|fmax|abs|fabs)\\s*\\(.*")
                    && (Pattern.compile("(" + e + ")\\s*\\*\\s*\\1(?![\\w(])").matcher(inner).find()
                    || Pattern.compile(e + "\\s*\\*\\*\\s*2").matcher(inner).find()
                    || Pattern.compile("pow\\s*\\(\\s*" + e + "\\s*,\\s*2").matcher(inner).find())) {
                    out.add(new Hint("mass-sqrt", "warn", line, "sqrt(E^2 - p^2) is NaN when rounding leaves m^2 a little below 0 "
                        + "(massless or light particles).", "the library's m() (FastJet and ROOT keep the sign), or sqrt(max(0, m2))"));
                }
            }
            if (cpp || py) {
                m = csTemp.matcher(l);
                if (m.find()) {
                    final boolean structure = all.matches("(?s).*(constituents|\\barea\\s*\\(|SoftDrop|Nsubjettiness|EnergyCorrelator|"
                        + "exclusive_subjets|pieces\\s*\\(|Lund|Recluster|has_constituents).*");
                    out.add(cpp
                        ? new Hint("cs-temporary", structure ? "error" : "warn", line, "the jets outlive the ClusterSequence they come from"
                            + " (a temporary): their constituents(), areas and substructure (SoftDrop, N-subjettiness...) throw "
                            + "('ClusterSequence has gone out of scope').", "keep it in a variable: fastjet::ClusterSequence cs(particles, def);"
                            + " auto jets = cs.inclusive_jets(ptmin);")
                        : new Hint("cs-temporary", "hint", line, "the ClusterSequence is a temporary: once it is collected, asking the jets "
                            + "for their constituents or substructure may fail.", "cs = fastjet.ClusterSequence(particles, jetdef); "
                            + "jets = cs.inclusive_jets(ptmin)"));
                }
                if (l.matches(".*\\binclusive_jets\\s*\\(\\s*\\).*")) {
                    out.add(new Hint("jets-no-ptmin", "hint", line, "inclusive_jets() with no pT threshold keeps every soft jet, down to"
                        + " single particles.", "inclusive_jets(ptmin), e.g. inclusive_jets(20.0)"));
                }
                m = jetsAssigned.matcher(l);
                if (m.find() && !l.contains("sorted_by_pt")) {
                    final String v = m.group(1);
                    final Pattern first = Pattern.compile("\\b" + Pattern.quote(v) + "\\s*(?:\\[\\s*0\\s*\\]|\\.front\\s*\\(\\s*\\)|\\.at\\s*\\(\\s*0\\s*\\))");
                    final Pattern sorted = Pattern.compile("sorted_by_pt\\s*\\(\\s*" + Pattern.quote(v) + "\\s*\\)");
                    for (int j = i; j < Math.min(code.size(), i + 25); j++) {
                        if (sorted.matcher(code.get(j)).find()) {
                            break;
                        }
                        if (first.matcher(code.get(j)).find()) {
                            out.add(new Hint("jets-unsorted", "warn", j + 1, "'" + v + "' is taken as pT-ordered, but inclusive_jets() returns the"
                                + " jets in no particular order: " + v + "[0] is not the leading jet.", "sorted_by_pt(...inclusive_jets(ptmin))"));
                            break;
                        }
                    }
                }
                if (l.matches(".*\\.Range\\s*\\(.*") && all.contains("EnableImplicitMT")) {
                    out.add(new Hint("rdf-range-mt", "error", line, "RDataFrame's Range() is not available once implicit multithreading is"
                        + " on (EnableImplicitMT): it throws.", "Filter on rdfentry_ instead, or no EnableImplicitMT for this loop"));
                }
                if (l.matches(".*\\bTLorentzVector\\b.*") && !l.trim().startsWith("#include")) {
                    out.add(new Hint("tlorentzvector", "hint", line, "TLorentzVector is legacy in ROOT: slower, a TObject for each vector.",
                        "ROOT::Math::PtEtaPhiMVector or PxPyPzEVector (GenVector)"));
                }
                if (floatEq.matcher(l).find()) {
                    out.add(new Hint("float-equality", "hint", line, "a kinematic quantity compared for exact equality: rounding makes"
                        + " it fail where it should hold.", "a tolerance: std::abs(a - b) < 1e-9 * scale"));
                }
                if (gev) {
                    m = bigThreshold.matcher(l);
                    if (m.find()) {
                        out.add(new Hint("units-mev", "hint", line, "a threshold of " + m.group(1) + " on an event in GeV (Units::GEV)"
                            + " reads as MeV.", "write it in GeV, or build the event in MeV"));
                    }
                }
            }
            if (cpp) {
                m = g4print.matcher(l);
                if (m.find() && (l.contains("<<") || l.contains("printf")) && !l.contains("G4BestUnit")) {
                    out.add(new Hint("g4-units-print", "hint", line, "Geant4 gives quantities in its internal units (mm, MeV, g/mm3...):"
                        + " printed as they are, the numbers are not in cm, GeV or g/cm3.", "divide by the unit printed (x / cm), or G4BestUnit(x, \"Length\")"));
                }
                if (unitlessCut.matcher(l).find()) {
                    out.add(new Hint("g4-units-cut", "warn", line, "a production cut with no unit is read in mm, Geant4's internal unit.",
                        "write the unit: SetCutValue(0.7*mm, \"gamma\")"));
                }
                if (unitlessSolid.matcher(l).find()) {
                    out.add(new Hint("g4-units-solid", "hint", line, "a solid's dimensions with no unit are read in mm.",
                        "write the unit: new G4Box(\"world\", 1*m, 1*m, 1*m)"));
                }
                if (l.matches(".*\\bnew\\s+TH[123]\\w*\\s*\\(.*") && insideLoop(code, i, lang)) {
                    out.add(new Hint("hist-in-loop", "hint", line, "a histogram made at each turn of a loop: memory grows, and ROOT replaces"
                        + " objects of the same name.", "make it once, before the loop (unless each one is a histogram of its own)"));
                }
            }
            if (py && l.matches(".*\\bROOT\\.TH[123]\\w\\s*\\(.*") && insideLoop(code, i, lang)) {
                out.add(new Hint("hist-in-loop", "hint", line, "a histogram made at each turn of a loop: memory grows, and ROOT replaces"
                    + " objects of the same name.", "make it once, before the loop"));
            }
            if (l.matches(".*\\bmkPDF\\s*\\(.*") && insideLoop(code, i, lang)) {
                out.add(new Hint("lhapdf-in-loop", "warn", line, "a PDF set loaded at each turn of a loop: LHAPDF reads its grid files"
                    + " from disk each time.", "load it once before the loop (all members: mkPDFs)"));
            }
            if (clockSeed.matcher(l).find()) {
                out.add(new Hint("seed-clock", "warn", line, "a seed from the clock or the system's entropy: the run cannot be made again"
                    + " with the same numbers.", "a seed of your own, written in the output (and different per job)"));
            }
            if (absPath.matcher(l).find()) {
                out.add(new Hint("absolute-path", "hint", line, "an absolute path: the program runs only on a machine where it exists.",
                    "a path given as an argument, or read from the environment"));
            }
            for (String p : pythias) {
                if (l.matches("^\\s*" + Pattern.quote(p) + "\\s*(?:\\.|->)\\s*init\\s*\\(\\s*\\)\\s*;?\\s*$")) {
                    out.add(new Hint("pythia-init", "hint", line, p + ".init() returns false when the settings are wrong, and the run goes"
                        + " on with nothing generated.", "if (!" + p + ".init()) return 1;"));
                }
                if (l.matches("^\\s*" + Pattern.quote(p) + "\\s*(?:\\.|->)\\s*next\\s*\\(\\s*\\)\\s*;?\\s*$")) {
                    out.add(new Hint("pythia-next", "hint", line, p + ".next() returns false for an event that failed: it is analyzed as"
                        + " if it had worked.", "if (!" + p + ".next()) continue;"));
                }
            }
        }

        // Whole-file rules
        if (usesPythia && !all.matches("(?s).*Random:setSeed\\s*=\\s*(?:on|true|1).*")) {
            out.add(new Hint("pythia-seed", "hint", lineOf(code, "Pythia"), "Pythia starts from the same seed in every run (Random:seed ="
                + " 19780503 unless set): two jobs generate the same events.", "Random:setSeed = on and Random:seed = <a number of each job>"));
        }
        if (cpp && all.contains("Units::GEV") && all.contains("G4PrimaryParticle") && !all.matches("(?s).*\\*\\s*(?:CLHEP::)?GeV\\b.*")
            && !all.matches("(?s).*set_units\\s*\\(\\s*(?:HepMC3::)?Units::MEV.*") && !all.contains("HepMC3Primaries")) {
            out.add(new Hint("hepmc-units", "warn", lineOf(code, "G4PrimaryParticle"), "the HepMC3 event is in GeV and its momenta go to"
                + " Geant4, whose energy unit is MeV: every particle is a thousand times too soft.",
                "multiply by GeV (p.px()*GeV), or evt.set_units(HepMC3::Units::MEV, HepMC3::Units::MM) first"));
        }
        if (cpp && all.matches("(?s).*\\bG4(?:MT|Task)?RunManager(?:Factory)?\\b.*") && all.contains("Initialize")
            && !all.matches("(?s).*(PhysicsList|PhysList|FTFP_|QGSP_|QBBC|Shielding|G4VModularPhysicsList|G4VUserPhysicsList|"
            + "GetReferencePhysList|\\bLBE\\b).*")) {
            out.add(new Hint("g4-physics", "warn", lineOf(code, "RunManager"), "the run manager is given no physics list here:"
                + " Initialize() stops the run (unless it is set in another file).", "runManager->SetUserInitialization(new FTFP_BERT);"));
        }
        if (cpp) {
            stackHistograms(code, out);
        }
        if (py) {
            final boolean trains = all.matches("(?s).*(\\.backward\\s*\\(|optimizer\\.step\\s*\\().*");
            if (r.ids().contains("torch") && trains && !all.contains("manual_seed")) {
                out.add(new Hint("ml-seed", "hint", lineOf(code, ".backward("), "a network trained with no seed: its weights, and every"
                    + " number it gives, change from run to run.", "torch.manual_seed(1234) at the start (and torch.use_deterministic_algorithms(True))"));
            }
            if ((r.ids().contains("tensorflow") || r.ids().contains("keras")) && all.contains(".fit(")
                && !all.matches("(?s).*(set_seed|set_random_seed).*")) {
                out.add(new Hint("ml-seed", "hint", lineOf(code, ".fit("), "a model trained with no seed: it changes from run to run.",
                    "keras.utils.set_random_seed(1234)"));
            }
            pythonLoops(code, r, out);
        }
        out.sort(java.util.Comparator.comparingInt(Hint::line).thenComparing(Hint::rule));
        return out;
    }

    /** The first line using something (not the line including its header, not an import of it). */
    private static int lineOf(List<String> code, String what) {
        int any = 0;
        for (int i = 0; i < code.size(); i++) {
            final String l = code.get(i);
            if (!l.contains(what)) {
                continue;
            }
            if (any == 0) {
                any = i + 1;
            }
            final String t = l.trim();
            if (!t.startsWith("#include") && !t.startsWith("import ") && !t.startsWith("from ")) {
                return i + 1;
            }
        }
        return any == 0 ? 1 : any;
    }

    /**
     * Two ways ROOT histograms on the stack go wrong with files. Made before the output file was opened, a histogram
     * lives in gROOT and file.Write() leaves it out. Attached to a file made with new, it is deleted by file->Close(),
     * then deleted again when its scope ends.
     */
    private static void stackHistograms(List<String> code, List<Hint> out) {
        final Pattern hist = Pattern.compile("^\\s*(?:ROOT::)?TH[123][DFICS]\\s+(\\w+)\\s*[({]");
        final Pattern stackFile = Pattern.compile("^\\s*TFile\\s+(\\w+)\\s*[({]\\s*\"[^\"]*\"\\s*,\\s*\"(?i:recreate|new|create|update)\"");
        final Pattern heapFile = Pattern.compile("\\bTFile\\s*\\*\\s*(\\w+)\\s*=\\s*(?:new\\s+TFile|TFile::Open)\\s*\\(");
        final String all = String.join("\n", code);
        for (int i = 0; i < code.size(); i++) {
            final Matcher h = hist.matcher(code.get(i));
            if (!h.find()) {
                continue;
            }
            final String name = h.group(1);
            final boolean detached = all.matches("(?s).*\\b" + Pattern.quote(name) + "\\s*(?:\\.|->)\\s*SetDirectory\\s*\\(.*")
                || all.matches("(?s).*TH1::AddDirectory\\s*\\(\\s*(?:false|kFALSE|0)\\s*\\).*");
            // the end of the function holding it: the first line back at column 0 with a closing brace
            int end = code.size();
            for (int j = i + 1; j < code.size(); j++) {
                if (code.get(j).startsWith("}")) {
                    end = j;
                    break;
                }
            }
            for (int j = i + 1; j < end; j++) {
                final Matcher f = stackFile.matcher(code.get(j));
                if (f.find()) {
                    final String file = f.group(1);
                    final String rest = String.join("\n", code.subList(j, end));
                    final boolean writesFile = rest.matches("(?s).*\\b" + Pattern.quote(file) + "\\s*\\.\\s*Write\\s*\\(.*");
                    final boolean writesHist = rest.matches("(?s).*\\b" + Pattern.quote(name) + "\\s*\\.\\s*Write\\s*\\(.*")
                        || rest.matches("(?s).*Write(?:Object|TObject)\\s*\\(\\s*&?\\s*" + Pattern.quote(name) + "\\b.*");
                    if (writesFile && !writesHist && !detached) {
                        out.add(new Hint("root-hist-gdirectory", "warn", i + 1, "'" + name + "' is made before '" + file + "' is opened:"
                            + " it lives in gROOT, and " + file + ".Write() does not write it.", "open the file first, or " + name
                            + ".SetDirectory(&" + file + "), or " + name + ".Write() once the file is open"));
                    }
                    break;
                }
            }
            for (int j = i - 1; j >= 0 && !code.get(j).startsWith("}"); j--) {
                final Matcher f = heapFile.matcher(code.get(j));
                if (f.find()) {
                    final String file = f.group(1);
                    final String rest = String.join("\n", code.subList(i, end));
                    if (rest.matches("(?s).*\\b" + Pattern.quote(file) + "\\s*->\\s*Close\\s*\\(.*") && !detached) {
                        out.add(new Hint("root-double-delete", "error", i + 1, "'" + name + "', on the stack, belongs to '" + file + "': "
                            + file + "->Close() deletes it, and its destructor deletes it again when the scope ends (a crash).",
                            name + ".SetDirectory(nullptr) once filled and written, or make it with new"));
                    }
                    break;
                }
            }
        }
    }

    /** Event loops in Python over columnar data or a ROOT tree: correct, and a hundred times slower than columns. */
    private static void pythonLoops(List<String> code, Reading r, List<Hint> out) {
        final Set<String> columnar = new TreeSet<>();
        final Set<String> trees = new TreeSet<>();
        final Pattern assign = Pattern.compile("^\\s*(\\w+)\\s*=\\s*(.*)$");
        for (String l : code) {
            final Matcher m = assign.matcher(l);
            if (m.find()) {
                final String rhs = m.group(2);
                if (rhs.matches(".*\\.arrays\\s*\\(.*|.*\\bak\\.(?:from_\\w+|Array|zip)\\s*\\(.*|.*NanoEventsFactory.*")) {
                    columnar.add(m.group(1));
                }
                if (rhs.matches(".*\\.Get\\s*\\(\\s*[\"']\\w+[\"']\\s*\\).*|.*ROOT\\.TChain\\s*\\(.*")) {
                    trees.add(m.group(1));
                }
            }
        }
        final Pattern loop = Pattern.compile("^\\s*for\\s+\\w+(?:\\s*,\\s*\\w+)*\\s+in\\s+(\\w+)\\s*:");
        for (int i = 0; i < code.size(); i++) {
            final Matcher m = loop.matcher(code.get(i));
            if (!m.find()) {
                continue;
            }
            if (columnar.contains(m.group(1)) && (r.ids().contains("awkward") || r.ids().contains("uproot"))) {
                out.add(new Hint("python-event-loop", "hint", i + 1, "a Python loop over the events of '" + m.group(1) + "', a columnar"
                    + " array: correct, and about a hundred times slower than working on whole columns.", "ak.* and numpy on the columns,"
                    + " vector for kinematics, or numba for what must loop"));
            } else if (trees.contains(m.group(1))) {
                out.add(new Hint("python-event-loop", "hint", i + 1, "a Python loop over the entries of the ROOT tree '" + m.group(1) + "':"
                    + " each entry crosses from C++ to Python.", "ROOT.RDataFrame on the tree, or uproot's arrays"));
            }
        }
    }

    // ------------------------------------------------------------------
    // References
    // ------------------------------------------------------------------

    /** A reference: its key, its kind (article, inproceedings, report, misc), authors, title, where, arXiv, DOI. */
    public record Ref(String key, String type, String authors, String title, String venue, String volume, String pages,
                      String year, String eprint, String doi, String extra) {

        /** "Cacciari, Salam and Soyez", "Agostinelli et al.", "ATLAS Collaboration". */
        public String who() {
            if (authors.startsWith("{")) {
                return authors.replace("{", "").replace("}", "");
            }
            final String[] all = authors.split(" and ");
            final List<String> last = new ArrayList<>();
            boolean others = false;
            for (String a : all) {
                if (a.trim().equals("others")) {
                    others = true;
                } else {
                    last.add(a.contains(",") ? a.substring(0, a.indexOf(',')).trim() : a.trim());
                }
            }
            last.replaceAll(Ref::accents);
            if (others || last.size() > 3) {
                return last.get(0) + " et al.";
            }
            return last.size() == 1 ? last.get(0) : String.join(", ", last.subList(0, last.size() - 1)) + " and " + last.get(last.size() - 1);
        }

        private static String accents(String s) {
            return s.replace("\\\"o", "ö").replace("\\\"u", "ü").replace("\\'i", "í").replace("\\'e", "é").replace("\\c{c}", "ç");
        }

        /** One line: who, "title", where (year), arXiv, DOI. */
        public String line() {
            final StringBuilder s = new StringBuilder(who()).append(", \"").append(plainTitle()).append('"');
            if (venue != null && !venue.isEmpty()) {
                s.append(", ").append(venue);
                if (volume != null && !volume.isEmpty()) {
                    s.append(' ').append(volume);
                }
            }
            if (year != null && !year.isEmpty()) {
                s.append(" (").append(year).append(')');
            }
            if (pages != null && !pages.isEmpty()) {
                s.append(' ').append(pages.replace("--", "-"));
            }
            if (eprint != null && !eprint.isEmpty()) {
                s.append(", arXiv:").append(eprint);
            }
            if (doi != null && !doi.isEmpty()) {
                s.append(", doi:").append(doi);
            }
            if (extra != null && !extra.isEmpty() && (venue == null || venue.isEmpty() || type.equals("report"))) {
                s.append(", ").append(extra);
            }
            return s.toString();
        }

        String plainTitle() {
            return title.replace("$N^{3}$", "N^3").replace("$k_t$", "kt").replace("$K_t$", "Kt").replace("\\%", "%")
                .replace("{", "").replace("}", "").replace("$", "");
        }

        public String inspire() {
            return eprint != null && !eprint.isEmpty() ? "https://inspirehep.net/search?p=arxiv:" + eprint
                : doi != null && !doi.isEmpty() ? "https://inspirehep.net/search?p=doi:" + doi : null;
        }

        public String bibtex() {
            final StringBuilder s = new StringBuilder("@").append(type).append('{').append(key).append(",\n");
            field(s, "author", authors);
            field(s, "title", "{" + title + "}");
            switch (type) {
                case "article" -> {
                    field(s, "journal", venue);
                    field(s, "volume", volume);
                    field(s, "pages", pages);
                }
                case "inproceedings" -> {
                    field(s, "booktitle", venue);
                    field(s, "volume", volume);
                    field(s, "pages", pages);
                }
                case "report" -> {
                    field(s, "institution", venue);
                    field(s, "number", extra);
                }
                default -> {
                    field(s, "howpublished", venue);
                    if (extra != null && extra.startsWith("http")) {
                        field(s, "url", extra);
                    } else {
                        field(s, "note", extra);
                    }
                }
            }
            field(s, "year", year);
            if (eprint != null && !eprint.isEmpty()) {
                field(s, "eprint", eprint);
                field(s, "archivePrefix", "arXiv");
            }
            field(s, "doi", doi);
            final int last = s.lastIndexOf(",\n");
            if (last == s.length() - 2) {
                s.setLength(last);
                s.append('\n');
            }
            return s.append("}\n").toString();
        }

        private static void field(StringBuilder s, String name, String value) {
            if (value != null && !value.isEmpty()) {
                s.append("  ").append(name).append(" = \"").append(value).append("\",\n");
            }
        }
    }

    /** Sphere's table of references: the papers each module and method asks to be cited for. */
    private static final Map<String, Ref> REFS = new LinkedHashMap<>();

    private static void ref(String key, String type, String authors, String title, String venue, String volume, String pages,
                            String year, String eprint, String doi, String extra) {
        REFS.put(key, new Ref(key, type, authors, title, venue, volume, pages, year, eprint, doi, extra));
    }

    static {
        // Jets
        ref("fastjet", "article", "Cacciari, Matteo and Salam, Gavin P. and Soyez, Gregory", "FastJet User Manual",
            "Eur. Phys. J. C", "72", "1896", "2012", "1111.6097", "10.1140/epjc/s10052-012-1896-2", null);
        ref("fastjet-n3", "article", "Cacciari, Matteo and Salam, Gavin P.", "Dispelling the $N^{3}$ myth for the $k_t$ jet-finder",
            "Phys. Lett. B", "641", "57--61", "2006", "hep-ph/0512210", "10.1016/j.physletb.2006.08.037", null);
        ref("antikt", "article", "Cacciari, Matteo and Salam, Gavin P. and Soyez, Gregory", "The anti-$k_t$ jet clustering algorithm",
            "JHEP", "04", "063", "2008", "0802.1189", "10.1088/1126-6708/2008/04/063", null);
        ref("kt-catani", "article", "Catani, S. and Dokshitzer, Yuri L. and Seymour, M. H. and Webber, B. R.",
            "Longitudinally invariant $K_t$ clustering algorithms for hadron hadron collisions", "Nucl. Phys. B", "406", "187--224",
            "1993", null, "10.1016/0550-3213(93)90166-M", null);
        ref("kt-ellis", "article", "Ellis, Stephen D. and Soper, Davison E.", "Successive combination jet algorithm for hadron collisions",
            "Phys. Rev. D", "48", "3160--3166", "1993", "hep-ph/9305266", "10.1103/PhysRevD.48.3160", null);
        ref("cambridge", "article", "Dokshitzer, Yuri L. and Leder, G. D. and Moretti, S. and Webber, B. R.", "Better jet clustering algorithms",
            "JHEP", "08", "001", "1997", "hep-ph/9707323", "10.1088/1126-6708/1997/08/001", null);
        ref("aachen", "inproceedings", "Wobisch, M. and Wengler, T.", "Hadronization corrections to jet cross-sections in deep inelastic scattering",
            "Workshop on Monte Carlo Generators for HERA Physics", null, null, "1999", "hep-ph/9907280", null, null);
        ref("durham", "article", "Catani, S. and Dokshitzer, Yuri L. and Olsson, M. and Turnock, G. and Webber, B. R.",
            "New clustering algorithm for multi-jet cross-sections in e+ e- annihilation", "Phys. Lett. B", "269", "432--438", "1991",
            null, "10.1016/0370-2693(91)90196-W", null);
        ref("fjcontrib", "misc", "{The FastJet Contrib authors}", "FastJet Contrib", "https://fastjet.hepforge.org/contrib/", null, null,
            null, null, null, "cite also the paper of each tool used");
        ref("softdrop", "article", "Larkoski, Andrew J. and Marzani, Simone and Soyez, Gregory and Thaler, Jesse", "Soft Drop",
            "JHEP", "05", "146", "2014", "1402.2657", "10.1007/JHEP05(2014)146", null);
        ref("mmdt", "article", "Dasgupta, Mrinal and Fregoso, Alessandro and Marzani, Simone and Salam, Gavin P.",
            "Towards an understanding of jet substructure", "JHEP", "09", "029", "2013", "1307.0007", "10.1007/JHEP09(2013)029", null);
        ref("nsubjettiness", "article", "Thaler, Jesse and Van Tilburg, Ken", "Identifying Boosted Objects with N-subjettiness",
            "JHEP", "03", "015", "2011", "1011.2268", "10.1007/JHEP03(2011)015", null);
        ref("ecf", "article", "Larkoski, Andrew J. and Salam, Gavin P. and Thaler, Jesse", "Energy Correlation Functions for Jet Substructure",
            "JHEP", "06", "108", "2013", "1305.0007", "10.1007/JHEP06(2013)108", null);
        ref("rsd", "article", "Dreyer, Frederic A. and Necib, Lina and Soyez, Gregory and Thaler, Jesse", "Recursive Soft Drop",
            "JHEP", "06", "093", "2018", "1804.03657", "10.1007/JHEP06(2018)093", null);
        ref("lund", "article", "Dreyer, Frederic A. and Salam, Gavin P. and Soyez, Gregory", "The Lund Jet Plane",
            "JHEP", "12", "064", "2018", "1807.04758", "10.1007/JHEP12(2018)064", null);
        ref("jet-area", "article", "Cacciari, Matteo and Salam, Gavin P. and Soyez, Gregory", "The Catchment Area of Jets",
            "JHEP", "04", "005", "2008", "0802.1188", "10.1088/1126-6708/2008/04/005", null);
        ref("area-median", "article", "Cacciari, Matteo and Salam, Gavin P.", "Pileup subtraction using jet areas",
            "Phys. Lett. B", "659", "119--126", "2008", "0707.1378", "10.1016/j.physletb.2007.09.077", null);
        ref("cs", "article", "Berta, Peter and Spousta, Martin and Miller, David W. and Leitner, Rupert",
            "Particle-level pileup subtraction for jets and jet shapes", "JHEP", "06", "092", "2014", "1403.3108", "10.1007/JHEP06(2014)092", null);
        ref("variable-r", "article", "Krohn, David and Thaler, Jesse and Wang, Lian-Tao", "Jets with Variable R",
            "JHEP", "06", "059", "2009", "0903.0392", "10.1088/1126-6708/2009/06/059", null);
        ref("trimming", "article", "Krohn, David and Thaler, Jesse and Wang, Lian-Tao", "Jet Trimming",
            "JHEP", "02", "084", "2010", "0912.1342", "10.1007/JHEP02(2010)084", null);
        ref("pruning", "article", "Ellis, Stephen D. and Vermilion, Christopher K. and Walsh, Jonathan R.",
            "Recombination Algorithms and Jet Substructure: Pruning as a Tool for Heavy Particle Searches", "Phys. Rev. D", "81", "094023",
            "2010", "0912.0033", "10.1103/PhysRevD.81.094023", null);
        ref("jetreconstruction", "misc", "{JuliaHEP}", "JetReconstruction.jl", "https://github.com/JuliaHEP/JetReconstruction.jl", null,
            null, null, null, null, null);
        // Simulation
        ref("geant4-2003", "article", "Agostinelli, S. and others", "GEANT4: A simulation toolkit", "Nucl. Instrum. Meth. A", "506",
            "250--303", "2003", null, "10.1016/S0168-9002(03)01368-8", null);
        ref("geant4-2006", "article", "Allison, J. and others", "Geant4 developments and applications", "IEEE Trans. Nucl. Sci.", "53",
            "270", "2006", null, "10.1109/TNS.2006.869826", null);
        ref("geant4-2016", "article", "Allison, J. and others", "Recent developments in Geant4", "Nucl. Instrum. Meth. A", "835",
            "186--225", "2016", null, "10.1016/j.nima.2016.06.125", null);
        ref("clhep", "article", "L\\\"onnblad, Leif", "CLHEP: A project for designing a C++ class library for high-energy physics",
            "Comput. Phys. Commun.", "84", "307--316", "1994", null, null, null);
        ref("vecgeom", "article", "Apostolakis, J. and others", "Towards a high performance geometry library for particle-detector simulations",
            "J. Phys. Conf. Ser.", "608", "012023", "2015", null, "10.1088/1742-6596/608/1/012023", null);
        ref("delphes", "article", "de Favereau, J. and others", "DELPHES 3, A modular framework for fast simulation of a generic collider experiment",
            "JHEP", "02", "057", "2014", "1307.6346", "10.1007/JHEP02(2014)057", null);
        ref("pyg4ometry", "article", "Walker, S. D. and others", "pyg4ometry: A Python library for the creation of Monte Carlo radiation"
            + " transport physical geometries", "Comput. Phys. Commun.", "272", "108228", "2022", null, "10.1016/j.cpc.2021.108228", null);
        // ROOT
        ref("root", "article", "Brun, R. and Rademakers, F.", "ROOT: An object oriented data analysis framework", "Nucl. Instrum. Meth. A",
            "389", "81--86", "1997", null, "10.1016/S0168-9002(97)00048-X", null);
        ref("rdataframe", "article", "Piparo, Danilo and others", "RDataFrame: Easy Parallel ROOT Analysis at 100 Threads",
            "EPJ Web Conf.", "214", "06029", "2019", null, "10.1051/epjconf/201921406029", null);
        ref("rntuple", "article", "Blomer, Jakob and others", "Evolution of the ROOT Tree I/O", "EPJ Web Conf.", "245", "02030", "2020",
            null, "10.1051/epjconf/202024502030", null);
        ref("roofit", "article", "Verkerke, Wouter and Kirkby, David P.", "The RooFit toolkit for data modeling", "eConf", "C0303241",
            "MOLT007", "2003", "physics/0306116", null, null);
        ref("roostats", "article", "Moneta, Lorenzo and others", "The RooStats Project", "PoS", "ACAT2010", "057", "2010", "1009.1003", null, null);
        ref("tmva", "article", "Hoecker, Andreas and others", "TMVA - Toolkit for Multivariate Data Analysis", "PoS", "ACAT", "040", "2007",
            "physics/0703039", null, null);
        ref("tgeo", "article", "Brun, R. and Gheata, A. and Gheata, M.", "The ROOT geometry package", "Nucl. Instrum. Meth. A", "502",
            "676--680", "2003", null, null, null);
        ref("minuit", "article", "James, F. and Roos, M.", "Minuit: A System for Function Minimization and Analysis of the Parameter Errors"
            + " and Correlations", "Comput. Phys. Commun.", "10", "343--367", "1975", null, "10.1016/0010-4655(75)90039-9", null);
        // Generators, event records, PDFs
        ref("pythia83", "article", "Bierlich, Christian and others", "A comprehensive guide to the physics and usage of PYTHIA 8.3",
            "SciPost Phys. Codeb.", null, "8", "2022", "2203.11601", "10.21468/SciPostPhysCodeb.8", null);
        ref("monash", "article", "Skands, Peter and Carrazza, Stefano and Rojo, Juan", "Tuning PYTHIA 8.1: the Monash 2013 Tune",
            "Eur. Phys. J. C", "74", "3024", "2014", "1404.5630", "10.1140/epjc/s10052-014-3024-y", null);
        ref("a14", "report", "{ATLAS Collaboration}", "ATLAS Pythia 8 tunes to 7 TeV data", "CERN", null, null, "2014", null, null,
            "ATL-PHYS-PUB-2014-021");
        ref("herwig7", "article", "Bellm, Johannes and others", "Herwig 7.0/Herwig++ 3.0 release note", "Eur. Phys. J. C", "76", "196",
            "2016", "1512.01178", "10.1140/epjc/s10052-016-4018-8", null);
        ref("herwig73", "misc", "Bewick, Gavin and others", "Herwig 7.3 release note", null, null, null, "2023", "2312.05175", null, null);
        ref("madgraph", "article", "Alwall, J. and others", "The automated computation of tree-level and next-to-leading order differential"
            + " cross sections, and their matching to parton shower simulations", "JHEP", "07", "079", "2014", "1405.0301",
            "10.1007/JHEP07(2014)079", null);
        ref("hepmc3", "article", "Buckley, Andy and others", "The HepMC3 event record library for Monte Carlo event generators",
            "Comput. Phys. Commun.", "260", "107310", "2021", "1912.08005", "10.1016/j.cpc.2020.107310", null);
        ref("lhapdf6", "article", "Buckley, Andy and others", "LHAPDF6: parton density access in the LHC precision era",
            "Eur. Phys. J. C", "75", "132", "2015", "1412.7420", "10.1140/epjc/s10052-015-3318-8", null);
        ref("rivet3", "article", "Bierlich, Christian and others", "Robust Independent Validation of Experiment and Theory: Rivet version 3",
            "SciPost Phys.", "8", "026", "2020", "1912.05451", "10.21468/SciPostPhys.8.2.026", null);
        ref("yoda", "misc", "{The YODA authors}", "YODA: Yet more Objects for Data Analysis", "https://yoda.hepforge.org", null, null,
            null, null, null, "cited with Rivet");
        ref("nnpdf23", "article", "Ball, Richard D. and others", "Parton distributions with LHC data", "Nucl. Phys. B", "867", "244--289",
            "2013", "1207.1303", "10.1016/j.nuclphysb.2012.10.003", null);
        ref("nnpdf23qed", "article", "Ball, Richard D. and others", "Parton distributions with QED corrections", "Nucl. Phys. B", "877",
            "290--320", "2013", "1308.0598", "10.1016/j.nuclphysb.2013.10.010", null);
        ref("nnpdf30", "article", "Ball, Richard D. and others", "Parton distributions for the LHC Run II", "JHEP", "04", "040", "2015",
            "1410.8849", "10.1007/JHEP04(2015)040", null);
        ref("nnpdf31", "article", "Ball, Richard D. and others", "Parton distributions from high-precision collider data", "Eur. Phys. J. C",
            "77", "663", "2017", "1706.00428", "10.1140/epjc/s10052-017-5199-5", null);
        ref("nnpdf40", "article", "Ball, Richard D. and others", "The path to proton structure at 1\\% accuracy", "Eur. Phys. J. C", "82",
            "428", "2022", "2109.02653", "10.1140/epjc/s10052-022-10328-7", null);
        ref("ct14", "article", "Dulat, Sayipjamal and others", "New parton distribution functions from a global analysis of quantum"
            + " chromodynamics", "Phys. Rev. D", "93", "033006", "2016", "1506.07443", "10.1103/PhysRevD.93.033006", null);
        ref("ct18", "article", "Hou, Tie-Jiun and others", "New CTEQ global analysis of quantum chromodynamics with high-precision data"
            + " from the LHC", "Phys. Rev. D", "103", "014013", "2021", "1912.10053", "10.1103/PhysRevD.103.014013", null);
        ref("mmht14", "article", "Harland-Lang, L. A. and Martin, A. D. and Motylinski, P. and Thorne, R. S.",
            "Parton distributions in the LHC era: MMHT 2014 PDFs", "Eur. Phys. J. C", "75", "204", "2015", "1412.3989",
            "10.1140/epjc/s10052-015-3397-6", null);
        ref("msht20", "article", "Bailey, S. and Cridge, T. and Harland-Lang, L. A. and Martin, A. D. and Thorne, R. S.",
            "Parton distributions from LHC, HERA, Tevatron and fixed target data: MSHT20 PDFs", "Eur. Phys. J. C", "81", "341", "2021",
            "2012.04684", "10.1140/epjc/s10052-021-09057-0", null);
        ref("pdf4lhc15", "article", "Butterworth, Jon and others", "PDF4LHC recommendations for LHC Run II", "J. Phys. G", "43", "023001",
            "2016", "1510.03865", "10.1088/0954-3899/43/2/023001", null);
        ref("pdf4lhc21", "article", "{PDF4LHC Working Group}", "The PDF4LHC21 combination of global PDF fits for the LHC Run III",
            "J. Phys. G", "49", "080501", "2022", "2203.05506", null, null);
        ref("cteq6", "article", "Pumplin, J. and others", "New generation of parton distributions with uncertainties from global QCD analysis",
            "JHEP", "07", "012", "2002", "hep-ph/0201195", "10.1088/1126-6708/2002/07/012", null);
        // One loop
        ref("golem95", "article", "Binoth, T. and Guillet, J.-Ph. and Heinrich, G. and Pilon, E. and Reiter, T.",
            "Golem95: A Numerical program to calculate one-loop tensor integrals with up to six external legs", "Comput. Phys. Commun.",
            "180", "2317--2330", "2009", "0810.0992", "10.1016/j.cpc.2009.06.024", null);
        ref("golem95c", "article", "Cullen, G. and Guillet, J.-Ph. and Heinrich, G. and Kleinschmidt, T. and Pilon, E. and Reiter, T. and"
            + " Rodgers, M.", "Golem95C: A library for one-loop integrals with complex masses", "Comput. Phys. Commun.", "182",
            "2276--2284", "2011", "1101.5595", null, null);
        ref("golem95-13", "article", "Guillet, J.-Ph. and Heinrich, G. and von Soden-Fraunhofen, J. F.", "Tools for NLO automation:"
            + " extension of the golem95C integral library", "Comput. Phys. Commun.", "185", "1828--1834", "2014", "1312.3887", null, null);
        ref("oneloop", "article", "van Hameren, A.", "OneLOop: For the evaluation of one-loop scalar functions", "Comput. Phys. Commun.",
            "182", "2427--2438", "2011", "1007.4716", "10.1016/j.cpc.2011.06.011", null);
        // Statistics
        ref("pyhf", "article", "Heinrich, Lukas and Feickert, Matthew and Stark, Giordon and Cranmer, Kyle",
            "pyhf: pure-Python implementation of HistFactory statistical models", "J. Open Source Softw.", "6", "2823", "2021", null,
            "10.21105/joss.02823", null);
        ref("histfactory", "report", "Cranmer, Kyle and Lewis, George and Moneta, Lorenzo and Shibata, Akira and Verkerke, Wouter",
            "HistFactory: A tool for creating statistical models for use with RooFit and RooStats", "CERN", null, null, "2012", null, null,
            "CERN-OPEN-2012-016");
        ref("cls", "article", "Read, Alexander L.", "Presentation of search results: The CL(s) technique", "J. Phys. G", "28", "2693--2704",
            "2002", null, "10.1088/0954-3899/28/10/313", null);
        ref("asymptotics", "article", "Cowan, Glen and Cranmer, Kyle and Gross, Eilam and Vitells, Ofer",
            "Asymptotic formulae for likelihood-based tests of new physics", "Eur. Phys. J. C", "71", "1554", "2011", "1007.1727",
            "10.1140/epjc/s10052-011-1554-0", null);
        ref("iminuit", "misc", "Dembinski, Hans and Ongmongkolkul, Piti and others", "scikit-hep/iminuit", "https://github.com/scikit-hep/iminuit",
            null, null, null, null, null, "cite the Zenodo DOI of the version used (in iminuit's README)");
        ref("zfit", "article", "Eschle, Jonas and Puig Navarro, Albert and Silva Coutinho, Rafael and Serra, Nicola", "zfit: scalable pythonic fitting",
            "SoftwareX", "11", "100508", "2020", "1910.13429", "10.1016/j.softx.2020.100508", null);
        ref("spey", "article", "Araz, Jack Y.", "Spey: smooth inference for reinterpretation studies", "SciPost Phys.", "16", "032", "2024",
            "2307.06996", "10.21468/SciPostPhys.16.1.032", null);
        // Columnar analysis (Scikit-HEP)
        ref("awkward", "article", "Pivarski, Jim and Elmer, Peter and Lange, David", "Awkward Arrays in Python, C++, and Numba",
            "EPJ Web Conf.", "245", "05023", "2020", "2001.06307", "10.1051/epjconf/202024505023", null);
        ref("coffea", "article", "Smith, Nicholas and others", "Coffea: Columnar Object Framework For Effective Analysis", "EPJ Web Conf.",
            "245", "06012", "2020", "2008.12712", "10.1051/epjconf/202024506012", null);
        for (String[] sk : new String[][] {{"uproot", "uproot5"}, {"vector", "vector"}, {"hist", "hist"}, {"mplhep", "mplhep"},
            {"particle", "particle"}, {"pylhe", "pylhe"}}) {
            ref(sk[0], "misc", "{Scikit-HEP}", sk[0], "https://github.com/scikit-hep/" + sk[1], null, null, null, null, null,
                "cite the Zenodo DOI of the version used (in its README)");
        }
        // Machine learning, numerics
        ref("pytorch", "inproceedings", "Paszke, Adam and others", "PyTorch: An Imperative Style, High-Performance Deep Learning Library",
            "Advances in Neural Information Processing Systems", "32", "8024--8035", "2019", "1912.01703", null, null);
        ref("tensorflow", "misc", "Abadi, Mart\\'in and others", "TensorFlow: Large-Scale Machine Learning on Heterogeneous Distributed Systems",
            null, null, null, "2016", "1603.04467", null, null);
        ref("keras", "misc", "Chollet, Fran\\c{c}ois and others", "Keras", "https://keras.io", null, null, "2015", null, null, null);
        ref("jax", "misc", "Bradbury, James and others", "JAX: composable transformations of Python+NumPy programs",
            "https://github.com/jax-ml/jax", null, null, "2018", null, null, null);
        ref("sklearn", "article", "Pedregosa, F. and others", "Scikit-learn: Machine Learning in Python", "J. Mach. Learn. Res.", "12",
            "2825--2830", "2011", "1201.0490", null, null);
        ref("adam", "misc", "Kingma, Diederik P. and Ba, Jimmy", "Adam: A Method for Stochastic Optimization", null, null, null, "2014",
            "1412.6980", null, null);
        ref("pyg", "misc", "Fey, Matthias and Lenssen, Jan Eric", "Fast Graph Representation Learning with PyTorch Geometric", null, null,
            null, "2019", "1903.02428", null, null);
        ref("onnx", "misc", "{ONNX}", "Open Neural Network Exchange", "https://onnx.ai", null, null, null, null, null, null);
        ref("numpy", "article", "Harris, Charles R. and others", "Array programming with NumPy", "Nature", "585", "357--362", "2020",
            "2006.10256", "10.1038/s41586-020-2649-2", null);
        ref("scipy", "article", "Virtanen, Pauli and others", "SciPy 1.0: Fundamental Algorithms for Scientific Computing in Python",
            "Nature Meth.", "17", "261", "2020", "1907.10121", "10.1038/s41592-019-0686-2", null);
        ref("matplotlib", "article", "Hunter, J. D.", "Matplotlib: A 2D graphics environment", "Comput. Sci. Eng.", "9", "90--95", "2007",
            null, "10.1109/MCSE.2007.55", null);
        ref("pandas", "inproceedings", "McKinney, Wes", "Data Structures for Statistical Computing in Python",
            "Proceedings of the 9th Python in Science Conference", null, "56--61", "2010", null, "10.25080/Majora-92bf1922-00a", null);
        ref("numba", "inproceedings", "Lam, Siu Kwan and Pitrou, Antoine and Seibert, Stanley", "Numba: A LLVM-based Python JIT Compiler",
            "Proceedings of the Second Workshop on the LLVM Compiler Infrastructure in HPC", null, "7", "2015", null,
            "10.1145/2833157.2833162", null);
        ref("julia", "article", "Bezanson, Jeff and Edelman, Alan and Karpinski, Stefan and Shah, Viral B.",
            "Julia: A fresh approach to numerical computing", "SIAM Rev.", "59", "65--98", "2017", "1411.1607", "10.1137/141000671", null);
    }

    /** The references a module asks for. */
    private static final Map<String, List<String>> MODULE_REFS = Map.ofEntries(
        Map.entry("fastjet", List.of("fastjet", "fastjet-n3")), Map.entry("fjcontrib", List.of("fjcontrib")),
        Map.entry("jetreconstruction", List.of("jetreconstruction")),
        Map.entry("root", List.of("root")), Map.entry("rdataframe", List.of("root", "rdataframe")), Map.entry("rntuple", List.of("root", "rntuple")),
        Map.entry("roofit", List.of("root", "roofit")), Map.entry("tmva", List.of("root", "tmva")), Map.entry("tgeo", List.of("root", "tgeo")),
        Map.entry("genvector", List.of("root")), Map.entry("minuit2", List.of("root", "minuit")), Map.entry("mathmore", List.of("root")),
        Map.entry("geant4", List.of("geant4-2003", "geant4-2006", "geant4-2016")), Map.entry("clhep", List.of("clhep")),
        Map.entry("vecgeom", List.of("vecgeom")), Map.entry("delphes", List.of("delphes")), Map.entry("pyg4ometry", List.of("pyg4ometry")),
        Map.entry("pythia8", List.of("pythia83")), Map.entry("herwig", List.of("herwig7")), Map.entry("thepeg", List.of("herwig7")),
        Map.entry("madgraph", List.of("madgraph")), Map.entry("hepmc3", List.of("hepmc3")), Map.entry("lhapdf", List.of("lhapdf6")),
        Map.entry("rivet", List.of("rivet3")), Map.entry("yoda", List.of("yoda", "rivet3")),
        Map.entry("golem95", List.of("golem95", "golem95c", "golem95-13", "oneloop")),
        Map.entry("pyhf", List.of("pyhf", "histfactory")), Map.entry("iminuit", List.of("minuit", "iminuit")), Map.entry("zfit", List.of("zfit")),
        Map.entry("spey", List.of("spey")), Map.entry("awkward", List.of("awkward")), Map.entry("coffea", List.of("coffea")),
        Map.entry("uproot", List.of("uproot")), Map.entry("vector", List.of("vector")), Map.entry("hist", List.of("hist")),
        Map.entry("mplhep", List.of("mplhep")), Map.entry("particle", List.of("particle")), Map.entry("pylhe", List.of("pylhe")),
        Map.entry("torch", List.of("pytorch")), Map.entry("tensorflow", List.of("tensorflow")), Map.entry("keras", List.of("keras")),
        Map.entry("jax", List.of("jax")), Map.entry("sklearn", List.of("sklearn")), Map.entry("onnx", List.of("onnx")),
        Map.entry("numpy", List.of("numpy")), Map.entry("scipy", List.of("scipy")), Map.entry("matplotlib", List.of("matplotlib")),
        Map.entry("pandas", List.of("pandas")), Map.entry("numba", List.of("numba")), Map.entry("julia", List.of("julia")));

    /** The PDF family of a set's name: its reference key, its name in a paper. */
    static String[] pdfFamily(String set) {
        final String s = set == null ? "" : set.toUpperCase(Locale.ROOT);
        final String[][] families = {{"NNPDF40", "nnpdf40", "NNPDF4.0"}, {"NNPDF31", "nnpdf31", "NNPDF3.1"}, {"NNPDF30", "nnpdf30", "NNPDF3.0"},
            {"NNPDF23", "nnpdf23", "NNPDF2.3"}, {"CT18", "ct18", "CT18"}, {"CT14", "ct14", "CT14"}, {"MSHT20", "msht20", "MSHT20"},
            {"MMHT2014", "mmht14", "MMHT2014"}, {"PDF4LHC21", "pdf4lhc21", "PDF4LHC21"}, {"PDF4LHC15", "pdf4lhc15", "PDF4LHC15"},
            {"CTEQ6L1", "cteq6", "CTEQ6L1"}, {"CTEQ6", "cteq6", "CTEQ6"}};
        for (String[] f : families) {
            if (s.startsWith(f[0])) {
                if (f[1].equals("nnpdf23") && s.contains("QED")) {
                    return new String[] {"nnpdf23qed", "NNPDF2.3 QED"};
                }
                return new String[] {f[1], f[2]};
            }
        }
        return null;
    }

    /** The perturbative order and alpha_s(MZ) a PDF set's name says ("NNPDF31_nnlo_as_0118": NNLO, 0.118). */
    static String pdfDetails(String set) {
        final List<String> out = new ArrayList<>();
        final Matcher o = Pattern.compile("(?i)(?:^|_)(n3lo|nnlo|nlo|lo)(?:_|$)").matcher(set);
        if (o.find()) {
            out.add(o.group(1).toUpperCase(Locale.ROOT));
        }
        final Matcher a = Pattern.compile("(?i)as_?0?(\\d{3,4})").matcher(set);
        if (a.find()) {
            out.add("alpha_s(M_Z) = 0." + a.group(1).replaceFirst("^0", ""));
        }
        return String.join(", ", out);
    }

    /** Why a method's reference is cited. */
    private static final Map<String, String> METHOD_WHY = Map.ofEntries(
        Map.entry("antikt", "the anti-kt algorithm"), Map.entry("kt-catani", "the kt algorithm"), Map.entry("kt-ellis", "the kt algorithm"),
        Map.entry("cambridge", "the Cambridge/Aachen algorithm"), Map.entry("aachen", "the Cambridge/Aachen algorithm"),
        Map.entry("durham", "the Durham algorithm"), Map.entry("fastjet", "the graph's jets (FastJet)"),
        Map.entry("fastjet-n3", "the graph's jets (FastJet)"), Map.entry("softdrop", "SoftDrop"),
        Map.entry("mmdt", "SoftDrop with beta = 0 (the modified Mass Drop Tagger)"), Map.entry("nsubjettiness", "N-subjettiness"),
        Map.entry("ecf", "energy correlation functions"), Map.entry("lund", "the Lund jet plane"), Map.entry("rsd", "recursive SoftDrop"),
        Map.entry("trimming", "trimming"), Map.entry("pruning", "pruning"), Map.entry("variable-r", "variable-R jets"),
        Map.entry("jet-area", "jet areas"), Map.entry("area-median", "area-median pile-up subtraction"),
        Map.entry("cs", "constituent subtraction"), Map.entry("monash", "the Monash 2013 tune (Pythia's default)"),
        Map.entry("a14", "the ATLAS A14 tune"), Map.entry("lhapdf6", "the graph's PDFs (LHAPDF)"), Map.entry("cls", "the CLs method"),
        Map.entry("asymptotics", "asymptotic formulae"), Map.entry("roostats", "RooStats"), Map.entry("minuit", "MINUIT"),
        Map.entry("adam", "the Adam optimizer"), Map.entry("pyg", "PyTorch Geometric"), Map.entry("julia", "Julia"),
        Map.entry("geant4-2003", "Geant4"), Map.entry("geant4-2006", "Geant4"), Map.entry("geant4-2016", "Geant4"),
        Map.entry("pythia83", "Pythia 8.3"));

    /**
     * Every reference a reading asks for, with why: the modules it uses, the methods it applies (the jet algorithm,
     * the grooming, the tune, the PDF set, the statistical method...), each key once, in the order of use.
     */
    public static Map<Ref, List<String>> cited(Reading r, List<String> extra) {
        final Map<String, List<String>> why = new LinkedHashMap<>();
        for (String id : r.ids()) {
            for (String k : MODULE_REFS.getOrDefault(id, List.of())) {
                why.computeIfAbsent(k, x -> new ArrayList<>()).add(id);
            }
        }
        for (String k : methodKeys(r)) {
            final String[] pdf = k.matches("nnpdf.*|ct1\\d|mmht14|msht20|pdf4lhc\\d\\d|cteq6") ? new String[] {"the PDF set"} : null;
            why.computeIfAbsent(k, x -> new ArrayList<>()).add(pdf != null ? pdf[0] : METHOD_WHY.getOrDefault(k, k));
        }
        if (extra != null) {
            for (String o : extra) {
                for (String k : MODULE_REFS.getOrDefault(o, List.of())) {
                    why.computeIfAbsent(k, x -> new ArrayList<>()).add(o);
                }
            }
        }
        final Map<Ref, List<String>> out = new LinkedHashMap<>();
        why.forEach((k, w) -> {
            if (REFS.containsKey(k)) {
                out.put(REFS.get(k), w.stream().distinct().toList());
            }
        });
        return out;
    }

    /** What to cite for a reading: each module's papers, then each method's, each key once, in the order of use. */
    public static List<Ref> references(Reading r, List<String> extra) {
        return new ArrayList<>(cited(r, extra).keySet());
    }

    /** What to cite for modules named, with the module each reference is for. */
    public static Map<Ref, List<String>> cited(java.util.Collection<String> modules) {
        final Map<Ref, List<String>> out = new LinkedHashMap<>();
        for (String m : modules) {
            final String id = Snn.neuronId(m);
            for (String k : MODULE_REFS.getOrDefault(id, List.of())) {
                if (REFS.containsKey(k)) {
                    out.computeIfAbsent(REFS.get(k), x -> new ArrayList<>()).add(id);
                }
            }
        }
        return out;
    }

    /** Whether Sphere knows what to cite for a module. */
    public static boolean citable(String module) {
        return MODULE_REFS.containsKey(module);
    }

    private static List<String> methodKeys(Reading r) {
        final List<String> k = new ArrayList<>();
        final String alg = r.value("jet.algorithm");
        if (alg != null) {
            switch (alg) {
                case "anti-kt" -> k.add("antikt");
                case "kt" -> k.addAll(List.of("kt-catani", "kt-ellis"));
                case "Cambridge/Aachen" -> k.addAll(List.of("cambridge", "aachen"));
                case "Durham (e+e- kt)" -> k.add("durham");
                default -> {
                }
            }
            if (!r.ids().contains("fastjet") && !r.ids().contains("jetreconstruction") && r.language().equals("graph")) {
                k.addAll(List.of("fastjet", "fastjet-n3"));
            }
        }
        final String sd = r.value("groom.softdrop");
        if (sd != null) {
            k.add("softdrop");
            if (sd.matches("beta = -?0(?:\\.0*)?,.*")) {
                k.add("mmdt");
            }
        }
        for (String s : r.values("substructure")) {
            switch (s) {
                case "N-subjettiness" -> k.add("nsubjettiness");
                case "energy correlation functions" -> k.add("ecf");
                case "Lund jet plane" -> k.add("lund");
                case "recursive SoftDrop" -> k.add("rsd");
                default -> {
                }
            }
        }
        if (r.has("groom.trimming")) {
            k.add("trimming");
        }
        if (r.has("groom.pruning")) {
            k.add("pruning");
        }
        if (r.has("jet.variableR")) {
            k.add("variable-r");
        }
        for (String p : r.values("pileup")) {
            switch (p) {
                case "jet areas" -> k.add("jet-area");
                case "area-median (rho)" -> k.addAll(List.of("jet-area", "area-median"));
                case "constituent subtraction" -> k.add("cs");
                default -> {
                }
            }
        }
        final String tune = r.value("gen.tune");
        if (tune != null && tune.equals("Tune:pp = 14") || tune == null && r.ids().contains("pythia8")) {
            k.add("monash");
        } else if ("Tune:pp = 21".equals(tune)) {
            k.add("a14");
        }
        for (String set : r.values("pdf.set")) {
            final String[] f = pdfFamily(set);
            if (f != null) {
                k.add(f[0]);
            }
        }
        if (r.has("pdf.set") && !r.ids().contains("lhapdf") && r.language().equals("graph")) {
            k.add("lhapdf6");
        }
        final List<String> stat = r.values("stat.method");
        if (stat.stream().anyMatch(s -> s.startsWith("CLs"))) {
            k.add("cls");
            final String calc = r.value("stat.calc");
            if (calc == null || calc.toLowerCase(Locale.ROOT).startsWith("asymptotic")) {
                k.add("asymptotics");
            }
        }
        if (stat.stream().anyMatch(s -> s.matches("HypoTestInverter|ProfileLikelihoodCalculator|AsymptoticCalculator|FrequentistCalculator|HybridCalculator"))) {
            k.add("roostats");
            if (stat.contains("AsymptoticCalculator")) {
                k.add("asymptotics");
            }
        }
        if (!r.values("stat.minimizer").isEmpty()) {
            k.add("minuit");
        }
        if ("Adam".equals(r.value("ml.optimizer")) || "AdamW".equals(r.value("ml.optimizer"))) {
            k.add("adam");
        }
        if (r.values("ml.architecture").stream().anyMatch(a -> a.contains("PyTorch Geometric"))) {
            k.add("pyg");
        }
        if (r.language().equals("julia")) {
            k.add("julia");
        }
        return k;
    }

    public static String bibtex(List<Ref> refs) {
        final StringBuilder s = new StringBuilder("% Written by Sphere (':snn cite'). Check each entry against INSPIRE before submitting.\n\n");
        for (Ref r : refs) {
            s.append(r.bibtex()).append('\n');
        }
        return s.toString();
    }

    // ------------------------------------------------------------------
    // The methods paragraph
    // ------------------------------------------------------------------

    /** Numbers [1] or LaTeX's \cite{}, each reference numbered once, in the order cited. */
    public static final class Citer {
        private final boolean latex;
        private final List<Ref> order = new ArrayList<>();

        public Citer(boolean latex) {
            this.latex = latex;
        }

        public String cite(String... keys) {
            final List<String> got = new ArrayList<>();
            for (String k : keys) {
                final Ref r = REFS.get(k);
                if (r == null) {
                    continue;
                }
                if (!order.contains(r)) {
                    order.add(r);
                }
                got.add(latex ? r.key() : String.valueOf(order.indexOf(r) + 1));
            }
            if (got.isEmpty()) {
                return "";
            }
            return latex ? "~\\cite{" + String.join(",", got) + "}" : " [" + String.join(", ", got) + "]";
        }

        public List<Ref> cited() {
            return order;
        }
    }

    /** A module's version where the program runs, else on any platform; empty when no platform says a number. */
    public static Map<String, String> versions(Reading r) {
        final Map<String, String> out = new TreeMap<>();
        final String lang = r.runLanguage();
        final Snn.Placement place = Snn.place(lang, r.ids(), Snn.side());
        for (Snn.Neuron n : Snn.everyNeuron()) {
            // a version a paper can print: 3.5.2, 2.22.0rc0, 8.317 (not "55 tools", "Geant4 11.4.0's own", "?")
            if (!r.ids().contains(n.id()) || !n.version().matches("[vV]?\\d+(?:\\.\\d+)*(?:[-.]?(?:rc|a|b|alpha|beta|post|dev)\\d*)?")) {
                continue;
            }
            if (n.side().equals(place.side()) || !out.containsKey(n.id())) {
                out.put(n.id(), n.version());
            }
        }
        return out;
    }

    /**
     * The methods paragraph of a paper, from what the program does: the generation (generator, collision, process,
     * tune, PDFs), the event record, the detector simulation, jets and their substructure, the analysis tools, the
     * machine learning, the statistics -- each with its version and its citations, in the order a paper tells it.
     */
    public static String methods(Reading r, Map<String, String> versions, Citer c) {
        final Set<String> ids = r.ids();
        final List<String> s = new ArrayList<>();
        final Function<String, String> v = id -> versions.containsKey(id) ? " " + versions.get(id) : "";

        // Generation
        final StringBuilder gen = new StringBuilder();
        final List<String> processes = r.values("gen.process");
        if (ids.contains("madgraph")) {
            gen.append("Hard-scattering events").append(processes.isEmpty() || !r.language().equals("mg5") ? "" : " (" + String.join("; ", processes) + ")")
                .append(" were generated with MadGraph5_aMC@NLO").append(v.apply("madgraph")).append(c.cite("madgraph"))
                .append(r.value("gen.mgmodel") == null ? "" : " in the " + r.value("gen.mgmodel") + " model");
        }
        if (ids.contains("pythia8") || r.language().equals("pythia")) {
            gen.append(gen.length() == 0 ? "Events were generated with Pythia" + v.apply("pythia8") + c.cite("pythia83")
                : ", showered and hadronized with Pythia" + v.apply("pythia8") + c.cite("pythia83"));
            final String sqrts = r.value("gen.sqrts");
            final String beams = beams(r);
            if (sqrts != null || beams != null) {
                gen.append(" for ").append(beams == null ? "pp" : beams).append(" collisions");
                if (sqrts != null) {
                    gen.append(" at sqrt(s) = ").append(energy(sqrts));
                }
            }
            if (!processes.isEmpty() && !r.language().equals("mg5")) {
                gen.append(" (").append(String.join(", ", processes)).append(')');
            }
            if (r.value("gen.pthatmin") != null) {
                gen.append(", with a minimum transverse momentum of the hard process of ").append(r.value("gen.pthatmin")).append(" GeV");
            }
            final String tune = r.value("gen.tune");
            if (tune == null || tune.equals("Tune:pp = 14")) {
                gen.append(tune == null ? ", with its default tune, Monash 2013" : ", with the Monash 2013 tune").append(c.cite("monash"));
            } else if (tune.equals("Tune:pp = 21")) {
                gen.append(", with the ATLAS A14 tune").append(c.cite("a14"));
            } else {
                gen.append(", with ").append(tune);
            }
        } else if (ids.contains("herwig")) {
            gen.append(gen.length() == 0 ? "Events were generated with Herwig" : ", showered and hadronized with Herwig").append(v.apply("herwig"))
                .append(c.cite(versions.getOrDefault("herwig", "").startsWith("7.3") ? new String[] {"herwig7", "herwig73"} : new String[] {"herwig7"}));
        }
        final String pdf = r.value("pdf.set");
        if (pdf != null || ids.contains("lhapdf")) {
            final String[] fam = pdf == null ? null : pdfFamily(pdf);
            final String details = pdf == null ? "" : pdfDetails(pdf);
            final String text = pdf == null ? "parton distribution functions were accessed through LHAPDF" + v.apply("lhapdf") + c.cite("lhapdf6")
                : "the " + (fam == null ? pdf : fam[1] + " (" + pdf + (details.isEmpty() ? "" : ", " + details) + ")")
                + " parton distribution functions" + (fam == null ? "" : c.cite(fam[0]))
                + (ids.contains("lhapdf") || r.language().equals("graph") ? ", accessed through LHAPDF" + v.apply("lhapdf") + c.cite("lhapdf6") : "");
            gen.append(gen.length() == 0 ? capital(text) : (pdf == null ? "; " : ", using ") + text);
        }
        if (gen.length() > 0) {
            s.add(gen.append('.').toString());
        }
        final List<String> off = r.values("gen.off");
        if (!off.isEmpty()) {
            s.add("In the generator, " + String.join(", ", off) + (off.size() > 1 ? " were" : " was") + " switched off.");
        }
        final String events = r.value("gen.events");
        final List<String> seeds = r.values("seed");
        if (events != null || !seeds.isEmpty()) {
            s.add((events != null ? capital(events + " events were processed") : "The random numbers were seeded")
                + (seeds.isEmpty() ? "." : (events != null ? ", with the seed " : " with ") + String.join(", ", seeds) + "."));
        }
        if (ids.contains("hepmc3")) {
            s.add("Events were exchanged in the HepMC3 event record" + c.cite("hepmc3")
                + (versions.containsKey("hepmc3") ? " (version " + versions.get("hepmc3") + ")" : "") + ".");
        }
        // Detector
        if (ids.contains("geant4") || r.language().equals("g4mac")) {
            final StringBuilder d = new StringBuilder("The detector response was simulated with Geant4").append(v.apply("geant4"))
                .append(c.cite("geant4-2003", "geant4-2006", "geant4-2016"));
            final String list = r.value("g4.physics");
            if (list != null) {
                d.append(" with the ").append(list).append(" physics list");
            }
            final String em = r.value("g4.em");
            if (em != null) {
                d.append(list == null ? " with " : " and ").append(em);
            }
            final List<String> mats = r.values("g4.materials");
            if (!mats.isEmpty()) {
                d.append(", in ").append(String.join(", ", mats));
            }
            if (r.value("g4.cut") != null) {
                d.append(", with a production cut of ").append(r.value("g4.cut")).append(r.value("g4.cut").matches(".*[a-z].*") ? "" : " mm");
            }
            if (ids.contains("vecgeom")) {
                d.append(", the geometry navigated by VecGeom").append(v.apply("vecgeom")).append(c.cite("vecgeom"));
            }
            s.add(d.append('.').toString());
        }
        if (ids.contains("delphes")) {
            s.add("The detector response was parametrized with Delphes" + v.apply("delphes") + c.cite("delphes") + ".");
        }
        if (ids.contains("rivet")) {
            s.add("Particle-level observables were analyzed with Rivet" + v.apply("rivet") + c.cite("rivet3") + ".");
        }
        // Jets
        final String alg = r.value("jet.algorithm");
        if (alg != null || ids.contains("fastjet") || ids.contains("jetreconstruction")) {
            final StringBuilder j = new StringBuilder("Jets were clustered");
            if (alg != null) {
                j.append(" with the ").append(alg).append(" algorithm").append(c.cite(switch (alg) {
                    case "anti-kt" -> new String[] {"antikt"};
                    case "kt" -> new String[] {"kt-catani", "kt-ellis"};
                    case "Cambridge/Aachen" -> new String[] {"cambridge", "aachen"};
                    case "Durham (e+e- kt)" -> new String[] {"durham"};
                    default -> new String[0];
                }));
            }
            final List<String> cuts = new ArrayList<>();
            if (r.value("jet.R") != null) {
                cuts.add("R = " + r.value("jet.R"));
            }
            if (r.value("jet.ptmin") != null) {
                cuts.add("pT > " + r.value("jet.ptmin") + " GeV");
            }
            if (r.value("jet.etamax") != null) {
                cuts.add("|eta| < " + r.value("jet.etamax"));
            }
            if (r.value("jet.rapmax") != null) {
                cuts.add("|y| < " + r.value("jet.rapmax"));
            }
            if (!cuts.isEmpty()) {
                j.append(" (").append(String.join(", ", cuts)).append(')');
            }
            if (ids.contains("jetreconstruction")) {
                j.append(", as implemented in JetReconstruction.jl").append(v.apply("jetreconstruction")).append(c.cite("jetreconstruction"));
                if (ids.contains("fastjet")) {
                    j.append(" and FastJet").append(v.apply("fastjet")).append(c.cite("fastjet", "fastjet-n3"));
                }
            } else if (ids.contains("fastjet") || r.language().equals("graph")) {
                j.append(", as implemented in FastJet").append(v.apply("fastjet")).append(c.cite("fastjet", "fastjet-n3"));
            } else if (ids.contains("sphere-java")) {
                j.append(", with Sphere's Java translation of FastJet").append(c.cite("fastjet", "fastjet-n3"));
            }
            if (r.has("jet.variableR")) {
                j.append(", with a variable radius").append(c.cite("variable-r"));
            }
            s.add(j.append('.').toString());
        }
        final List<String> sub = new ArrayList<>();
        final String sd = r.value("groom.softdrop");
        if (sd != null) {
            final boolean mmdt = sd.matches("beta = -?0(?:\\.0*)?,.*");
            sub.add("groomed with SoftDrop" + c.cite("softdrop") + " (" + sd
                + (mmdt ? "; with beta = 0 it is the modified Mass Drop Tagger" + c.cite("mmdt") : "") + ")");
        }
        if (r.has("groom.trimming")) {
            sub.add("trimmed" + c.cite("trimming"));
        }
        if (r.has("groom.pruning")) {
            sub.add("pruned" + c.cite("pruning"));
        }
        for (String x : r.values("substructure")) {
            switch (x) {
                case "N-subjettiness" -> sub.add("characterized by N-subjettiness" + c.cite("nsubjettiness"));
                case "energy correlation functions" -> sub.add("characterized by energy correlation functions" + c.cite("ecf"));
                case "Lund jet plane" -> sub.add("declustered into the Lund jet plane" + c.cite("lund"));
                case "recursive SoftDrop" -> sub.add("groomed with recursive SoftDrop" + c.cite("rsd"));
                default -> {
                }
            }
        }
        if (!sub.isEmpty()) {
            s.add("Jets were " + join(sub) + (ids.contains("fjcontrib") ? ", with FastJet Contrib" + v.apply("fjcontrib") + c.cite("fjcontrib") : "") + ".");
        }
        final List<String> pu = r.values("pileup");
        if (!pu.isEmpty()) {
            final List<String> p = new ArrayList<>();
            for (String x : pu) {
                switch (x) {
                    case "jet areas" -> p.add("jet areas" + c.cite("jet-area"));
                    case "area-median (rho)" -> p.add("the area-median pile-up subtraction" + c.cite("jet-area", "area-median"));
                    case "constituent subtraction" -> p.add("constituent subtraction" + c.cite("cs"));
                    default -> {
                    }
                }
            }
            s.add("Pile-up was handled with " + join(p) + ".");
        }
        // Analysis tools
        final List<String> tools = new ArrayList<>();
        if (ids.contains("root") || ids.stream().anyMatch(SnnBrain.ROOT_PARTS::contains)) {
            final String rootCite = c.cite("root");             // ROOT numbered before its parts
            final List<String> parts = new ArrayList<>();
            if (ids.contains("rdataframe")) {
                parts.add("RDataFrame" + c.cite("rdataframe"));
            }
            if (ids.contains("rntuple")) {
                parts.add("RNTuple" + c.cite("rntuple"));
            }
            if (ids.contains("tgeo")) {
                parts.add("its geometry package" + c.cite("tgeo"));
            }
            if (ids.contains("tmva")) {
                parts.add("TMVA" + c.cite("tmva"));
            }
            tools.add("ROOT" + (versions.containsKey("root") ? " " + versions.get("root") : "") + rootCite
                + (parts.isEmpty() ? "" : " (" + String.join(", ", parts) + ")"));
        }
        for (String[] t : new String[][] {{"uproot", "uproot"}, {"awkward", "Awkward Array"}, {"coffea", "coffea"}, {"vector", "vector"},
            {"hist", "hist"}, {"particle", "particle"}, {"pylhe", "pylhe"}, {"yoda", "YODA"}, {"pyg4ometry", "pyg4ometry"}}) {
            if (ids.contains(t[0]) && !(t[0].equals("yoda") && ids.contains("rivet"))) {
                tools.add(t[1] + v.apply(t[0]) + c.cite(MODULE_REFS.get(t[0]).toArray(String[]::new)));
            }
        }
        if (!tools.isEmpty()) {
            s.add("The analysis used " + join(tools) + ".");
        }
        // Machine learning
        final List<String> ml = new ArrayList<>();
        for (String[] t : new String[][] {{"torch", "PyTorch", "pytorch"}, {"tensorflow", "TensorFlow", "tensorflow"}, {"keras", "Keras", "keras"},
            {"jax", "JAX", "jax"}, {"sklearn", "scikit-learn", "sklearn"}}) {
            if (ids.contains(t[0])) {
                ml.add(t[1] + v.apply(t[0]) + c.cite(t[2]));
            }
        }
        if (!ml.isEmpty()) {
            final StringBuilder m = new StringBuilder("Machine-learning models were built and trained with ").append(join(ml));
            final List<String> arch = r.values("ml.architecture");
            if (!arch.isEmpty()) {
                m.append(" (").append(String.join(", ", arch)).append(arch.stream().anyMatch(a -> a.contains("Geometric")) ? c.cite("pyg") : "").append(" layers)");
            }
            final String opt = r.value("ml.optimizer");
            if (opt != null) {
                m.append(", using the ").append(opt).append(" optimizer").append(opt.startsWith("Adam") ? c.cite("adam") : "");
                if (r.value("ml.lr") != null) {
                    m.append(" with a learning rate of ").append(r.value("ml.lr"));
                }
            }
            if (r.value("ml.epochs") != null) {
                m.append(", for ").append(r.value("ml.epochs")).append(" epochs");
            }
            if (r.value("ml.batch") != null) {
                m.append(" in batches of ").append(r.value("ml.batch"));
            }
            if (r.has("ml.deterministic")) {
                m.append(", with deterministic algorithms");
            }
            if (ids.contains("onnx")) {
                m.append("; models were exported to ONNX").append(c.cite("onnx"));
            }
            if (ids.contains("sphere-nn")) {
                m.append("; models were run in C++ and Java as portable graphs by Sphere");
            }
            s.add(m.append('.').toString());
        }
        // Statistics
        final List<String> st = new ArrayList<>();
        if (ids.contains("pyhf")) {
            st.add("pyhf" + v.apply("pyhf") + c.cite("pyhf") + ", an implementation of the HistFactory model" + c.cite("histfactory"));
        }
        if (ids.contains("roofit")) {
            st.add("RooFit" + c.cite("roofit") + (r.values("stat.method").stream().anyMatch(x -> x.matches("[A-Z]\\w+(Calculator|Inverter)"))
                ? " and RooStats" + c.cite("roostats") : ""));
        }
        if (ids.contains("zfit")) {
            st.add("zfit" + v.apply("zfit") + c.cite("zfit"));
        }
        if (ids.contains("spey")) {
            st.add("spey" + v.apply("spey") + c.cite("spey"));
        }
        final List<String> methodsUsed = r.values("stat.method");
        if (!st.isEmpty() || !methodsUsed.isEmpty()) {
            final StringBuilder m = new StringBuilder("The statistical analysis used ").append(st.isEmpty() ? "the CLs method" : join(st));
            if (methodsUsed.stream().anyMatch(x -> x.startsWith("CLs"))) {
                m.append(st.isEmpty() ? "" : ", with the CLs method").append(c.cite("cls"));
                final String calc = r.value("stat.calc");
                if (calc == null || calc.toLowerCase(Locale.ROOT).startsWith("asymptotic")) {
                    m.append(" and asymptotic formulae").append(c.cite("asymptotics"));
                } else {
                    m.append(" and pseudo-experiments (").append(calc).append(')');
                }
                final String ts = r.value("stat.teststat");
                if (ts != null || ids.contains("pyhf")) {
                    m.append("; the test statistic was ").append(switch (ts == null ? "qtilde" : ts) {
                        case "qtilde" -> "q~_mu";
                        case "q" -> "q_mu";
                        case "q0" -> "q_0";
                        default -> ts;
                    }).append(ts == null ? " (pyhf's default)" : "");
                }
            }
            s.add(m.append('.').toString());
        }
        final List<String> minimizer = r.values("stat.minimizer");
        if (!minimizer.isEmpty() || ids.contains("iminuit") || ids.contains("minuit2")) {
            s.add("Likelihoods were minimized with MINUIT" + c.cite("minuit") + (ids.contains("iminuit") ? " through iminuit" + v.apply("iminuit")
                + c.cite("iminuit") : ids.contains("minuit2") ? " (Minuit2" + v.apply("minuit2") + ")" : "")
                + (minimizer.isEmpty() ? "" : ", with " + String.join(", ", minimizer)) + ".");
        }
        if (ids.contains("golem95")) {
            s.add("One-loop tensor integrals were evaluated with Golem95" + v.apply("golem95") + c.cite("golem95", "golem95c", "golem95-13")
                + ", its scalar integrals with OneLOop" + c.cite("oneloop") + ".");
        }
        // Numerics
        final List<String> num = new ArrayList<>();
        for (String[] t : new String[][] {{"numpy", "NumPy"}, {"scipy", "SciPy"}, {"pandas", "pandas"}, {"numba", "Numba"},
            {"matplotlib", "Matplotlib"}, {"mplhep", "mplhep"}}) {
            if (ids.contains(t[0])) {
                num.add(t[1] + v.apply(t[0]) + c.cite(MODULE_REFS.get(t[0]).toArray(String[]::new)));
            }
        }
        if (r.language().equals("julia")) {
            num.add(0, "Julia" + c.cite("julia"));
        }
        if (!num.isEmpty()) {
            s.add("Numerical work and figures used " + join(num) + ".");
        }
        return String.join(" ", s);
    }

    private static String beams(Reading r) {
        String a = null;
        String b = null;
        for (String x : r.values("gen.beams")) {
            if (x.startsWith("A: ")) {
                a = x.substring(3);
            } else if (x.startsWith("B: ")) {
                b = x.substring(3);
            }
        }
        if (a == null && b == null) {
            return null;
        }
        a = a == null ? "p" : a;
        b = b == null ? "p" : b;
        if (a.equals("p") && b.equals("p")) {
            return "pp";
        }
        if (Set.of(a, b).equals(Set.of("p", "pbar"))) {
            return "p-pbar";
        }
        if (Set.of(a, b).equals(Set.of("e+", "e-"))) {
            return "e+e-";
        }
        return a + "-" + b;
    }

    private static String energy(String gev) {
        try {
            final double e = Double.parseDouble(gev);
            if (e >= 1000) {
                final double tev = e / 1000;
                return (tev == Math.rint(tev) ? String.valueOf((long) tev) : String.valueOf(tev)) + " TeV";
            }
            return (e == Math.rint(e) ? String.valueOf((long) e) : String.valueOf(e)) + " GeV";
        } catch (NumberFormatException ex) {
            return gev + " GeV";
        }
    }

    private static String capital(String s) {
        return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    private static String join(List<String> parts) {
        if (parts.size() <= 1) {
            return parts.isEmpty() ? "" : parts.get(0);
        }
        return String.join(", ", parts.subList(0, parts.size() - 1)) + " and " + parts.get(parts.size() - 1);
    }

    // ------------------------------------------------------------------
    // Lock and verify
    // ------------------------------------------------------------------

    /** The lock of a program: its fingerprint, the platform it ran on, every module's version and installation, its physics. */
    public static String lock(Reading r) {
        final String lang = r.runLanguage();
        final Snn.Placement place = Snn.place(lang, r.ids(), Snn.side());
        final List<Snn.Neuron> mods = new ArrayList<>();
        for (String id : r.ids()) {
            Snn.Neuron best = null;
            for (Snn.Neuron n : Snn.everyNeuron()) {
                if (n.id().equals(id) && (best == null || n.side().equals(place.side()))) {
                    best = n;
                }
            }
            if (best != null) {
                mods.add(best);
            }
        }
        final StringBuilder fp = new StringBuilder();
        mods.stream().map(n -> n.id() + "=" + n.version()).sorted().forEach(x -> fp.append(x).append('\n'));
        final StringBuilder s = new StringBuilder("{\n");
        s.append(" \"format\": \"sphere-snn-lock\",\n \"version\": 1,\n");
        s.append(" \"made\": ").append(q(Instant.now().truncatedTo(ChronoUnit.SECONDS).toString())).append(",\n");
        s.append(" \"program\": {\"file\": ").append(q(r.file().toString())).append(", \"name\": ").append(q(r.file().getFileName().toString()))
            .append(", \"language\": ").append(q(r.language())).append(", \"sha256\": ").append(q(r.sha256()))
            .append(", \"lines\": ").append(r.lines().size()).append("},\n");
        s.append(" \"platform\": {\"side\": ").append(q(place.side())).append(", \"name\": ").append(q(place.platform())).append("},\n");
        s.append(" \"fingerprint\": ").append(q(sha256(fp.toString().getBytes(StandardCharsets.UTF_8)).substring(0, 16))).append(",\n");
        s.append(" \"modules\": [");
        for (int k = 0; k < mods.size(); k++) {
            final Snn.Neuron n = mods.get(k);
            s.append(k == 0 ? "\n" : ",\n").append("  {\"id\": ").append(q(n.id())).append(", \"version\": ").append(q(n.version()))
                .append(", \"side\": ").append(q(n.side())).append(", \"languages\": ").append(q(n.languages()))
                .append(", \"where\": ").append(q(n.where())).append('}');
        }
        s.append("\n ],\n \"physics\": [");
        for (int k = 0; k < r.physics().size(); k++) {
            final Param p = r.physics().get(k);
            s.append(k == 0 ? "\n" : ",\n").append("  {\"key\": ").append(q(p.key())).append(", \"value\": ").append(q(p.value()))
                .append(", \"line\": ").append(p.line()).append('}');
        }
        return s.append("\n ]\n}\n").toString();
    }

    static String q(String s) {
        final StringBuilder b = new StringBuilder("\"");
        for (char c : (s == null ? "" : s).toCharArray()) {
            switch (c) {
                case '"' -> b.append("\\\"");
                case '\\' -> b.append("\\\\");
                case '\n' -> b.append("\\n");
                case '\r' -> b.append("\\r");
                case '\t' -> b.append("\\t");
                default -> {
                    if (c < 0x20) {
                        b.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    } else {
                        b.append(c);
                    }
                }
            }
        }
        return b.append('"').toString();
    }

    /** A finding of verify: how much it matters (ok, low, medium, high) and what. */
    public record Check(String level, String what) {
    }

    /** What a version change can do to results, by the kind of module. */
    private static String risk(String id, String drift) {
        if (drift.equals("same")) {
            return "ok";
        }
        if (Set.of("pythia8", "herwig", "thepeg", "madgraph", "geant4", "delphes", "lhapdf", "golem95", "vecgeom", "clhep").contains(id)) {
            return "high";          // generators, simulation, PDFs: a release can change the physics itself
        }
        if (Set.of("torch", "tensorflow", "jax", "keras", "onnx", "sklearn").contains(id)) {
            return "medium";        // the last bits of every number; models may load differently
        }
        if (Set.of("pyhf", "iminuit", "zfit", "spey", "minuit2", "roofit").contains(id)) {
            return drift.equals("patch") ? "low" : "medium";
        }
        return switch (drift) {
            case "patch" -> "low";
            case "minor" -> "medium";
            case "major" -> "high";
            default -> "medium";
        };
    }

    private static int rank(String level) {
        return switch (level) {
            case "high" -> 3;
            case "medium" -> 2;
            case "low" -> 1;
            default -> 0;
        };
    }

    /**
     * A lock held to the network now: the program (still there, changed, its physics changed), every module (same
     * version, a patch, a minor or a major release away, another installation, gone), each with what it can do to the
     * results. The verdict is the worst of them.
     */
    public static List<Check> verify(Path lockFile) throws IOException {
        final Object lock = Json.parse(Files.readString(lockFile, StandardCharsets.UTF_8));
        if (!"sphere-snn-lock".equals(Json.text(lock, "format", ""))) {
            throw new IOException(lockFile.getFileName() + " is not a lock of Sphere's network");
        }
        final List<Check> out = new ArrayList<>();
        final Object program = Json.get(lock, "program");
        final Path file = Path.of(Json.text(program, "file", ""));
        Path found = Files.isRegularFile(file) ? file : lockFile.resolveSibling(Json.text(program, "name", "?"));
        if (!Files.isRegularFile(found)) {
            out.add(new Check("medium", "the program " + Json.text(program, "name", "?") + " is not where it was locked, nor beside the lock"));
            found = null;
        }
        if (found != null) {
            final Reading now = read(found);
            if (now.sha256().equals(Json.text(program, "sha256", ""))) {
                out.add(new Check("ok", "the program is the one locked, byte for byte (sha256 " + now.sha256().substring(0, 12) + ")"));
            } else {
                out.add(new Check("medium", "the program changed since it was locked"));
                final Map<String, List<String>> before = new TreeMap<>();
                for (Object p : Json.list(lock, "physics")) {
                    before.computeIfAbsent(Json.text(p, "key", ""), k -> new ArrayList<>()).add(Json.text(p, "value", ""));
                }
                final Map<String, List<String>> after = new TreeMap<>();
                for (Param p : now.physics()) {
                    after.computeIfAbsent(p.key(), k -> new ArrayList<>()).add(p.value());
                }
                final Set<String> keys = new TreeSet<>(before.keySet());
                keys.addAll(after.keySet());
                for (String k : keys) {
                    final List<String> a = before.getOrDefault(k, List.of());
                    final List<String> b = after.getOrDefault(k, List.of());
                    if (!new TreeSet<>(a).equals(new TreeSet<>(b))) {
                        out.add(new Check(k.startsWith("io.") ? "low" : "high", "its physics changed: " + TITLES.getOrDefault(k, k) + " "
                            + (a.isEmpty() ? "(not set)" : String.join(", ", a)) + " -> " + (b.isEmpty() ? "(not set)" : String.join(", ", b))));
                    }
                }
            }
        }
        final String side = Json.text(Json.get(lock, "platform"), "side", "");
        final List<Snn.Neuron> all = Snn.everyNeuron();
        for (Object m : Json.list(lock, "modules")) {
            final String id = Json.text(m, "id", "");
            final String version = Json.text(m, "version", "");
            final String where = Json.text(m, "where", "");
            Snn.Neuron same = null;
            Snn.Neuron other = null;
            for (Snn.Neuron n : all) {
                if (!n.id().equals(id)) {
                    continue;
                }
                if (n.side().equals(Json.text(m, "side", side))) {
                    same = n;
                } else if (other == null || n.version().equals(version)) {
                    other = n;
                }
            }
            final Snn.Neuron n = same != null ? same : other;
            if (n == null) {
                out.add(new Check("high", id + " " + version + ": installed on no platform now: the program cannot run as it did"));
                continue;
            }
            final String drift = SnnTime.drift(version, n.version());
            final String level = risk(id, drift);
            final String on = same == null ? " (now only on " + Snn.platform(n.side()) + ")" : "";
            if (drift.equals("same")) {
                out.add(new Check(n.where().equals(where) ? "ok" : "low", id + " " + version + (n.where().equals(where) ? ", as locked"
                    : ", the same version from another installation: " + n.where()) + on));
            } else {
                final int c = SnnTime.compareVersions(version, n.version());
                out.add(new Check(level, id + " " + version + " -> " + n.version() + " (" + (c < 0 ? "newer" : c > 0 ? "older" : "other")
                    + ", " + drift + ")" + on + switch (level) {
                        case "high" -> ": the physics itself may differ";
                        case "medium" -> ": numbers may differ";
                        default -> "";
                    }));
            }
        }
        out.sort((a, b) -> rank(b.level()) - rank(a.level()));
        return out;
    }

    /** The verdict of a verify: the worst finding, said as a sentence. */
    public static String verdict(List<Check> checks) {
        final int worst = checks.stream().mapToInt(c -> rank(c.level())).max().orElse(0);
        return switch (worst) {
            case 0 -> "reproducible: the program and every module as locked";
            case 1 -> "compatible: only patch releases or other installations of the same versions";
            case 2 -> "at risk: numbers may differ from the locked result";
            default -> "not reproducible as locked: the physics may differ, or a module is gone";
        };
    }

    // ------------------------------------------------------------------
    // The passport
    // ------------------------------------------------------------------

    /** Everything Sphere can say of a program, as a Markdown page: the analysis's passport. */
    public static String passport(Reading r, List<Hint> hints, SnnBrain.Tree tree, String lockText) {
        final Map<String, String> versions = versions(r);
        final Citer citer = new Citer(false);
        final String methods = methods(r, versions, citer);
        final List<Ref> refs = new ArrayList<>(citer.cited());
        for (Ref x : references(r, null)) {
            if (!refs.contains(x)) {
                refs.add(x);
            }
        }
        final StringBuilder s = new StringBuilder();
        s.append("# Analysis passport: ").append(r.file().getFileName()).append("\n\n");
        s.append("Written by Sphere (`:snn passport`) on ").append(Instant.now().truncatedTo(ChronoUnit.SECONDS)).append(".\n\n");
        s.append("| | |\n|---|---|\n");
        s.append("| File | `").append(r.file()).append("` |\n");
        s.append("| Language | ").append(r.language()).append(" |\n");
        s.append("| Lines | ").append(r.lines().size()).append(" |\n");
        s.append("| SHA-256 | `").append(r.sha256()).append("` |\n\n");

        s.append("## Modules\n\n| Module | Version | Read from |\n|---|---|---|\n");
        for (Evidence e : r.modules().values()) {
            s.append("| ").append(e.module()).append(" | ").append(versions.getOrDefault(e.module(), "—")).append(" | ")
                .append(e.line() > 0 ? "line " + e.line() + ": " : "").append('`').append(e.text().replace("|", "\\|").replace("`", "'")).append("` |\n");
        }
        final String lang = r.runLanguage();
        final Snn.Placement p = Snn.place(lang, r.ids(), Snn.side());
        s.append("\nWhere it runs: **").append(p.summary()).append("**");
        if (!p.missing().isEmpty()) {
            s.append(" — held nowhere: ").append(String.join(", ", p.missing()));
        }
        s.append(".\n\n");

        if (tree != null && !tree.steps().isEmpty()) {
            s.append("## Data flow\n\nThe synapses joining what it uses (a Steiner tree over the network):\n\n");
            for (SnnBrain.Step st : tree.steps()) {
                s.append("- ").append(st.arc().from()).append(st.arc().synapse().both() ? " ⇄ " : " → ").append(st.arc().to())
                    .append(": ").append(st.arc().synapse().what()).append('\n');
            }
            if (!tree.implied().isEmpty()) {
                s.append("\nModules it needs between those it names: ").append(String.join(", ", tree.implied())).append(".\n");
            }
            s.append(String.format(Locale.ROOT, "%nLikelihood this wiring works, from the network's checks and memory: %.0f%%.%n%n", 100 * tree.p()));
        }

        if (!r.physics().isEmpty()) {
            s.append("## Physics\n\n| Setting | Value | Line |\n|---|---|---|\n");
            for (Param x : r.physics()) {
                s.append("| ").append(x.title()).append(" | ").append(x.value().replace("|", "\\|")).append(" | ")
                    .append(x.line() > 0 ? String.valueOf(x.line()) : x.line() < 0 ? "cell " + (-x.line()) : "graph").append(" |\n");
            }
            s.append('\n');
        }

        s.append("## Lint\n\n");
        if (hints.isEmpty()) {
            s.append("Nothing found by the physics lint.\n\n");
        } else {
            for (Hint h : hints) {
                s.append("- **").append(h.severity()).append("** line ").append(h.line()).append(" (`").append(h.rule()).append("`): ")
                    .append(h.text()).append(" *Fix:* ").append(h.fix()).append('\n');
            }
            s.append('\n');
        }

        s.append("## Methods\n\n").append(methods.isEmpty() ? "(nothing the network can describe)" : methods).append("\n\n");
        s.append("## References\n\n");
        for (int k = 0; k < refs.size(); k++) {
            s.append(k + 1).append(". ").append(refs.get(k).line()).append('\n');
        }
        s.append("\nReferences come from Sphere's table: check each against INSPIRE before submitting.\n\n");
        s.append("## Reproducibility\n\n");
        final List<String> seeds = r.values("seed");
        s.append("- Seeds: ").append(seeds.isEmpty() ? "none found in the program" : String.join(", ", seeds)).append('\n');
        final long seedHints = hints.stream().filter(h -> h.rule().contains("seed")).count();
        if (seedHints > 0) {
            s.append("- ").append(seedHints).append(" lint finding").append(seedHints > 1 ? "s" : "").append(" about seeds (above)\n");
        }
        if (lockText != null) {
            final Object lock = Json.parse(lockText);
            s.append("- Lock fingerprint: `").append(Json.text(lock, "fingerprint", "")).append("` (")
                .append(Json.list(lock, "modules").size()).append(" modules, on ").append(Json.text(Json.get(lock, "platform"), "name", "?"))
                .append("); `:snn verify` holds the network to it later\n");
        }
        return s.toString();
    }
}
