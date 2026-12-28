package com.sphere.core.sheaf;

import com.sphere.core.fastjet.ClusterSequence;
import com.sphere.core.fastjet.JetDefinition;
import com.sphere.core.fastjet.PseudoJet;
import com.sphere.core.hepmc3.Compression;
import com.sphere.core.hepmc3.GenCrossSection;
import com.sphere.core.hepmc3.GenEvent;
import com.sphere.core.hepmc3.GenParticle;
import com.sphere.core.hepmc3.GenPdfInfo;
import com.sphere.core.hepmc3.GenVertex;
import com.sphere.core.hepmc3.LHEF;
import com.sphere.core.hepmc3.Reader;
import com.sphere.core.hepmc3.ReaderFactory;
import com.sphere.core.hepmc3.ReaderRoot;
import com.sphere.core.hepmc3.Units;
import com.sphere.core.hepmc3.cxx.CInput;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * What particle physics keeps in events: the records of generators as arrays whose particles are vectors and know their parents
 * and children by place, the jets of each list of particles, and the flat columns of analysis files ({@code Muon_pt},
 * {@code Muon_eta}) as lists of objects and back.
 */
final class Events {

    private Events() {
    }

    static void define() {

        Catalog.file("cluster", "particles, algorithm=\"antikt\", R=0.4, p=-1, ptmin=0, njets=None, dcut=None, scheme=\"E\"",
            "Jets of each list of particles by sequential recombination, the hardest first, with their constituents; njets or dcut for exclusive jets.", c -> {
                final JetDefinition d = JetDefinition.parse(c.text("algorithm") + ":" + c.real("R") + ":" + c.real("p") + ",scheme=" + c.text("scheme"));
                return c.array("particles").isSingle() && !(c.layout("particles").type() instanceof Type.ListOf)
                    ? jets(c.layout("particles"), d, c)
                    : Catalog.like(c.array("particles"), jets(c.layout("particles"), d, c).layout());
            });
        Catalog.file("nest", "array, sep=\"_\"", "Columns with the same beginning put together: Muon_pt, Muon_eta, ... as one list of records Muon, "
            + "MET_pt and MET_phi as a record MET. Nothing is read.", c -> Catalog.like(c.array("array"), nest(c.layout("array"), c.text("sep"))));
        Catalog.file("unnest", "array, sep=\"_\"", "The reverse: a column for each field of each record, with the numbers of elements of the lists.",
            c -> Catalog.like(c.array("array"), unnest(c.layout("array"), c.text("sep"))));
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Columns being filled
    // ------------------------------------------------------------------------------------------------------------------

    private static final class Fill {
        private final DType type;
        private final Grow.Longs of = new Grow.Longs();

        Fill(DType type) {
            this.type = type;
        }

        void add(double v) {
            of.add(Double.doubleToRawLongBits(v));
        }

        void add(long v) {
            of.add(v);
        }

        Layout done() {
            if (type.isFloat()) {
                final double[] v = new double[of.size()];
                of.doubles(v, 0, 1);
                return new Layout.Numbers(Column.of(v));
            }
            return new Layout.Numbers(Column.of(of.array()).cast(type));
        }
    }

    /** Lists of numbers being filled. */
    private static final class Lines {
        final Fill of;
        final Grow.Ints ends = new Grow.Ints().add(0);

        Lines(DType t) {
            of = new Fill(t);
        }

        void end() {
            ends.add(of.of.size());
        }

        Layout done() {
            return new Layout.Lists(Spans.offsets(ends.array()), of.done());
        }
    }

    private static Map<String, Fill> fills(String real, String whole) {
        final Map<String, Fill> m = new LinkedHashMap<>();
        for (String n : whole.split(" ")) {
            m.put(n, new Fill(DType.INT32));
        }
        for (String n : real.split(" ")) {
            m.put(n, new Fill(DType.FLOAT64));
        }
        return m;
    }

    private static Layout.Fields record(String kind, int n, Map<String, Layout> of) {
        return new Layout.Fields(new ArrayList<>(of.keySet()), new ArrayList<>(of.values()), n, kind == null ? Meta.NONE : Meta.named(kind));
    }

    /** A place among others: missing where it is negative. */
    private static Layout places(Fill f) {
        final int[] v = ((Layout.Numbers) f.done()).column.ints();
        return Layout.options(Index.fill(v.length, i -> v[i] < 0 ? Index.NOWHERE : i), new Layout.Numbers(Column.of(DType.INT32, v)));
    }

    // ------------------------------------------------------------------------------------------------------------------
    // HepMC
    // ------------------------------------------------------------------------------------------------------------------

    static Sheaf hepmc(String path, int limit, int skip) throws IOException {
        if (!Files.isRegularFile(Path.of(path))) {
            throw new java.nio.file.NoSuchFileException(path);
        }
        Reader r = Trees.is(Path.of(path)) && !hasTree(path) ? new ReaderRoot(path) : ReaderFactory.deduceReader(path);
        if (r == null || r.failed()) {
            throw new IllegalArgumentException(path + " is not a file of events HepMC knows");
        }
        final Map<String, Fill> p = fills("px py pz E mass", "pid status production decay");
        final Map<String, Fill> v = fills("x y z t", "status");
        final Lines parents = new Lines(DType.INT32);
        final Lines children = new Lines(DType.INT32);
        final Lines weights = new Lines(DType.FLOAT64);
        final Fill number = new Fill(DType.INT32);
        final Fill xs = new Fill(DType.FLOAT64);
        final Fill xe = new Fill(DType.FLOAT64);
        final Map<String, Fill> pdf = fills("x1 x2 scale xf1 xf2", "id1 id2 set1 set2");
        final Grow.Ints withXs = new Grow.Ints();
        final Grow.Ints withPdf = new Grow.Ints();
        final Grow.Ints np = new Grow.Ints().add(0);
        final Grow.Ints nv = new Grow.Ints().add(0);
        final Builder said = new Builder();
        boolean any = false;
        List<String> names = List.of();
        final List<Object> tools = new ArrayList<>();
        int n = 0;
        int particles = 0;
        int vertices = 0;
        try {
            if (skip > 0) {
                r.skip(skip);
            }
            while (n < limit) {
                final GenEvent e = new GenEvent();
                if (!r.readEvent(e) || r.failed()) {
                    break;
                }
                e.setUnits(Units.MomentumUnit.GEV, Units.LengthUnit.MM);
                number.add((long) e.eventNumber());
                e.weights().forEach(w -> weights.of.add(w.doubleValue()));
                weights.end();
                if (n == 0) {
                    if (e.runInfo() != null) {
                        names = List.copyOf(e.runInfo().weightNames());
                        e.runInfo().tools().forEach(t -> tools.add(String.join(" ", t.name, t.version).strip()));
                    }
                }
                for (GenParticle q : e.particles()) {
                    final GenVertex from = q.productionVertex();
                    final GenVertex to = q.endVertex();
                    p.get("pid").add((long) q.pid());
                    p.get("status").add((long) q.status());
                    p.get("production").add(from == null || from.id() >= 0 ? -1L : -from.id() - 1);
                    p.get("decay").add(to == null || to.id() >= 0 ? -1L : -to.id() - 1);
                    p.get("px").add(q.momentum().px());
                    p.get("py").add(q.momentum().py());
                    p.get("pz").add(q.momentum().pz());
                    p.get("E").add(q.momentum().e());
                    p.get("mass").add(q.generatedMass());
                    if (from != null && from.id() < 0) {
                        from.particlesIn().forEach(k -> parents.of.add((long) k.id() - 1));
                    }
                    if (to != null) {
                        to.particlesOut().forEach(k -> children.of.add((long) k.id() - 1));
                    }
                    parents.end();
                    children.end();
                    particles++;
                }
                for (GenVertex q : e.vertices()) {
                    v.get("status").add((long) q.status());
                    v.get("x").add(q.position().x());
                    v.get("y").add(q.position().y());
                    v.get("z").add(q.position().z());
                    v.get("t").add(q.position().t());
                    vertices++;
                }
                np.add(particles);
                nv.add(vertices);
                final GenCrossSection x = e.crossSection();
                withXs.add(x == null || x.xsecs().isEmpty() ? Index.NOWHERE : xs.of.size());
                if (x != null && !x.xsecs().isEmpty()) {
                    xs.add(x.xsec());
                    xe.add(x.xsecErr());
                }
                final GenPdfInfo f = e.pdfInfo();
                withPdf.add(f == null ? Index.NOWHERE : pdf.get("x1").of.size());
                if (f != null) {
                    for (int k = 0; k < 2; k++) {
                        pdf.get("id" + (k + 1)).add((long) f.partonId[k]);
                        pdf.get("set" + (k + 1)).add((long) f.pdfId[k]);
                        pdf.get("x" + (k + 1)).add(f.x[k]);
                        pdf.get("xf" + (k + 1)).add(f.xf[k]);
                    }
                    pdf.get("scale").add(f.scale);
                }
                said.beginRecord();
                for (String a : e.attributeNames(0)) {
                    if (!List.of("GenCrossSection", "GenPdfInfo", "GenHeavyIon", "weights").contains(a)) {
                        any = true;
                        said.field(a);
                        value(said, e.attributeAsString(a, 0));
                    }
                }
                said.endRecord();
                n++;
            }
        } finally {
            r.close();
        }
        final Map<String, Layout> particle = new LinkedHashMap<>();
        p.forEach((k, f) -> particle.put(k, k.equals("production") || k.equals("decay") ? places(f) : f.done()));
        particle.put("parents", parents.done());
        particle.put("children", children.done());
        final Map<String, Layout> vertex = new LinkedHashMap<>();
        v.forEach((k, f) -> vertex.put(k, f.done()));
        final Map<String, Layout> event = new LinkedHashMap<>();
        event.put("number", number.done());
        event.put("weights", weights.done());
        if (xs.of.size() > 0) {
            final Map<String, Layout> m = new LinkedHashMap<>();
            m.put("value", xs.done());
            m.put("error", xe.done());
            event.put("cross_section", Layout.options(Index.of(withXs.array()), record(null, xs.of.size(), m)));
        }
        if (pdf.get("x1").of.size() > 0) {
            final Map<String, Layout> m = new LinkedHashMap<>();
            pdf.forEach((k, f) -> m.put(k, f.done()));
            event.put("pdf", Layout.options(Index.of(withPdf.array()), record(null, pdf.get("x1").of.size(), m)));
        }
        if (any) {
            event.put("attributes", said.snapshot().layout());
        }
        event.put("particles", new Layout.Lists(Spans.offsets(np.array()), record("Particle", particles, particle)));
        event.put("vertices", new Layout.Lists(Spans.offsets(nv.array()), record("Vertex", vertices, vertex)));
        final Map<String, Object> notes = new LinkedHashMap<>();
        notes.put("units", Map.of("momentum", "GeV", "length", "mm"));
        if (!names.isEmpty()) {
            notes.put("weights", names);
        }
        if (!tools.isEmpty()) {
            notes.put("tools", tools);
        }
        return Sheaf.of(record(null, n, event)).noting(notes);
    }

    /** Whether a ROOT file keeps its events in a tree, or each on its own. */
    private static boolean hasTree(String path) throws IOException {
        final com.sphere.core.rootio.RootIO io = com.sphere.core.rootio.RootIO.open(path);
        try {
            return !io.trees().isEmpty();
        } finally {
            io.close();
        }
    }

    /** A value written as text: a number when it is one, a list of them, or the text. */
    private static void value(Builder b, String s) {
        final String t = s.strip();
        if (t.matches("[+-]?\\d{1,18}")) {
            b.add(Long.parseLong(t));
        } else if (t.matches("[+-]?(\\d+\\.?\\d*|\\.\\d+)([eE][+-]?\\d+)?")) {
            b.add(Double.parseDouble(t));
        } else {
            b.add(s);
        }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Les Houches
    // ------------------------------------------------------------------------------------------------------------------

    static Sheaf lhe(String path, int limit, int skip) throws IOException {
        if (!Files.isRegularFile(Path.of(path))) {
            throw new java.nio.file.NoSuchFileException(path);
        }
        final Path file = Path.of(path);
        final LHEF.Reader r = Compression.detect(file) == Compression.PLAINTEXT ? new LHEF.Reader(file)
            : new LHEF.Reader(new CInput(Compression.open(file)));
        final Map<String, Fill> p = fills("px py pz E mass lifetime spin", "pid status mother1 mother2 color1 color2");
        final Map<String, Fill> v = fills("weight scale alpha_qed alpha_qcd", "process");
        final Lines weights = new Lines(DType.FLOAT64);
        final Grow.Ints np = new Grow.Ints().add(0);
        final Set<String> names = new LinkedHashSet<>();
        int particles = 0;
        int n = 0;
        for (int k = 0; n < limit && r.readEvent(); k++) {
            if (k < skip) {
                continue;
            }
            final LHEF.HEPEUP e = r.hepeup;
            v.get("process").add((long) e.IDPRUP);
            v.get("weight").add(e.XWGTUP);
            v.get("scale").add(e.SCALUP);
            v.get("alpha_qed").add(e.AQEDUP);
            v.get("alpha_qcd").add(e.AQCDUP);
            for (LHEF.WeightValue w : e.weights) {
                weights.of.add(w.first);
                if (n == 0 && w.second != null) {
                    names.add(w.second.name.isEmpty() ? w.second.attributes.getOrDefault("id", "nominal") : w.second.name);
                }
            }
            weights.end();
            for (int i = 0; i < e.NUP; i++) {
                final double[] q = e.PUP.get(i);
                p.get("pid").add(e.IDUP.get(i).longValue());
                p.get("status").add(e.ISTUP.get(i).longValue());
                // counted from 1 in the file, 0 being none
                p.get("mother1").add((long) e.MOTHUP.get(i)[0] - 1);
                p.get("mother2").add((long) e.MOTHUP.get(i)[1] - 1);
                p.get("color1").add((long) e.ICOLUP.get(i)[0]);
                p.get("color2").add((long) e.ICOLUP.get(i)[1]);
                p.get("px").add(q[0]);
                p.get("py").add(q[1]);
                p.get("pz").add(q[2]);
                p.get("E").add(q[3]);
                p.get("mass").add(q[4]);
                p.get("lifetime").add(e.VTIMUP.get(i).doubleValue());
                p.get("spin").add(e.SPINUP.get(i).doubleValue());
                particles++;
            }
            np.add(particles);
            n++;
        }
        final Map<String, Layout> particle = new LinkedHashMap<>();
        p.forEach((k, f) -> particle.put(k, k.startsWith("mother") ? places(f) : f.done()));
        final Map<String, Layout> event = new LinkedHashMap<>();
        v.forEach((k, f) -> event.put(k, f.done()));
        if (weights.of.of.size() > 0) {
            event.put("weights", weights.done());
        }
        event.put("particles", new Layout.Lists(Spans.offsets(np.array()), record("Particle", particles, particle)));
        final LHEF.HEPRUP h = r.heprup;
        final Map<String, Object> notes = new LinkedHashMap<>();
        notes.put("beams", List.of(h.IDBMUP[0], h.IDBMUP[1]));
        notes.put("energies", List.of(h.EBMUP[0], h.EBMUP[1]));
        final List<Object> processes = new ArrayList<>();
        for (int i = 0; i < h.XSECUP.size(); i++) {
            final Map<String, Object> m = new LinkedHashMap<>();
            m.put("process", h.LPRUP.get(i).longValue());
            m.put("cross_section", h.XSECUP.get(i));
            m.put("error", h.XERRUP.get(i));
            processes.add(m);
        }
        notes.put("processes", processes);
        if (!names.isEmpty()) {
            notes.put("weights", new ArrayList<Object>(names));
        }
        return Sheaf.of(record(null, n, event)).noting(notes);
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Jets
    // ------------------------------------------------------------------------------------------------------------------

    private static Sheaf jets(Layout x, JetDefinition d, Call c) {
        final double ptmin = c.real("ptmin");
        final Integer njets = c.given("njets") ? c.integer("njets") : null;
        final Double dcut = c.given("dcut") ? c.real("dcut") : null;
        if (x.type() instanceof Type.Rec) {
            return Sheaf.of(Axis.unwrap(jets(Axis.whole(x), d, ptmin, njets, dcut)));
        }
        return Sheaf.of(lists(x, d, ptmin, njets, dcut));
    }

    private static Layout lists(Layout x, JetDefinition d, double ptmin, Integer njets, Double dcut) {
        final Layout y = x.now();
        return switch (y) {
            case Layout.Lists l when isRecord(l.content.type()) -> jets(l, d, ptmin, njets, dcut);
            case Layout.Lists l -> {
                final Layout.Lists p = l.packed();
                yield new Layout.Lists(p.spans, lists(p.content, d, ptmin, njets, dcut), p.meta);
            }
            case Layout.Options o -> Layout.options(o.index.ranks(), lists(o.present(), d, ptmin, njets, dcut), o.meta);
            default -> throw new IllegalArgumentException("jets are made of lists of vectors, not of " + x.type().text());
        };
    }

    private static boolean isRecord(Type t) {
        return t instanceof Type.Rec || t instanceof Type.Opt o && o.of() instanceof Type.Rec;
    }

    private static Layout jets(Layout.Lists all, JetDefinition d, double ptmin, Integer njets, Double dcut) {
        final Layout.Lists l = all.packed();
        final Layout in = l.content.now();
        final Index at = in instanceof Layout.Options o ? o.index : null;
        final Layout.Fields r = (Layout.Fields) (in instanceof Layout.Options o ? o.content.now() : in);
        final Kinematics.Vector v = new Kinematics.Vector(r);
        final double[] px = component(v, "px");
        final double[] py = component(v, "py");
        final double[] pz = component(v, "pz");
        final double[] e = component(v, v.has("E") ? "E" : "p");
        final int n = l.length;
        final double[][] found = new double[n][];
        final int[][] inside = new int[n][];
        final int[][] sizes = new int[n][];
        Par.loop(n, 1, (lo, hi) -> {
            for (int i = lo; i < hi; i++) {
                final List<PseudoJet> p = new ArrayList<>();
                for (int k = l.spans.lo(i); k < l.spans.hi(i); k++) {
                    final int q = at == null ? k : at.at(k);
                    if (q >= 0) {
                        final PseudoJet j = new PseudoJet(px[q], py[q], pz[q], e[q]);
                        j.setUserIndex(k - l.spans.lo(i));
                        p.add(j);
                    }
                }
                List<PseudoJet> out = List.of();
                ClusterSequence cs = null;
                if (!p.isEmpty()) {
                    cs = new ClusterSequence(p, d);
                    out = njets != null ? cs.exclusiveJetsUpTo(njets) : dcut != null ? cs.exclusiveJets(dcut) : cs.inclusiveJets(ptmin);
                    if ((njets != null || dcut != null) && ptmin > 0) {
                        out = out.stream().filter(j -> j.pt() >= ptmin).toList();
                    }
                    out = new ArrayList<>(out);
                    out.sort(java.util.Comparator.comparingDouble((PseudoJet j) -> -j.pt2()));
                }
                found[i] = new double[4 * out.size()];
                sizes[i] = new int[out.size()];
                final List<int[]> parts = new ArrayList<>();
                int total = 0;
                for (int k = 0; k < out.size(); k++) {
                    final PseudoJet j = out.get(k);
                    found[i][4 * k] = j.px();
                    found[i][4 * k + 1] = j.py();
                    found[i][4 * k + 2] = j.pz();
                    found[i][4 * k + 3] = j.E();
                    final int[] of = cs.constituents(j).stream().mapToInt(PseudoJet::userIndex).sorted().toArray();
                    parts.add(of);
                    sizes[i][k] = of.length;
                    total += of.length;
                }
                inside[i] = new int[total];
                int to = 0;
                for (int[] of : parts) {
                    System.arraycopy(of, 0, inside[i], to, of.length);
                    to += of.length;
                }
            }
        });
        final int[] counts = Arrays.stream(sizes).mapToInt(s -> s.length).toArray();
        final Spans jets = Spans.counts(counts);
        final int m = jets.total();
        final double[][] c = new double[4][m];
        final int[] many = new int[m];
        int total = 0;
        for (int i = 0, j = 0; i < n; i++) {
            for (int k = 0; k < sizes[i].length; k++, j++) {
                for (int q = 0; q < 4; q++) {
                    c[q][j] = found[i][4 * k + q];
                }
                many[j] = sizes[i][k];
            }
            total += inside[i].length;
        }
        final int[] places = new int[total];
        final int[] which = new int[total];
        int to = 0;
        for (int i = 0; i < n; i++) {
            for (int k : inside[i]) {
                places[to] = k;
                which[to++] = k + l.spans.lo(i);
            }
        }
        final Spans of = Spans.counts(many);
        final Map<String, Layout> f = new LinkedHashMap<>();
        for (int q = 0; q < 4; q++) {
            f.put(List.of("px", "py", "pz", "E").get(q), new Layout.Numbers(Column.of(c[q])));
        }
        f.put("constituents", new Layout.Lists(of, l.content.take(Index.of(which))));
        f.put("places", new Layout.Lists(of, new Layout.Numbers(Column.of(DType.INT32, places))));
        return new Layout.Lists(jets, record("Jet", m, f));
    }

    private static double[] component(Kinematics.Vector v, String name) {
        final Layout x = Kinematics.quantity(v, name).now();
        if (!(x instanceof Layout.Numbers n)) {
            throw new IllegalArgumentException("the " + name + " of some particles is missing");
        }
        return n.column.doubles();
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Flat columns and objects
    // ------------------------------------------------------------------------------------------------------------------

    static Layout nest(Layout x, String sep) {
        final Layout y = x.now();
        if (!(y instanceof Layout.Fields r) || r.names == null) {
            throw new IllegalArgumentException("columns with names are put together, not " + x.type().text());
        }
        final Map<String, List<Integer>> groups = new LinkedHashMap<>();
        for (int i = 0; i < r.contents.size(); i++) {
            final int at = r.name(i).indexOf(sep);
            if (at > 0 && at + sep.length() < r.name(i).length()) {
                groups.computeIfAbsent(r.name(i).substring(0, at), k -> new ArrayList<>()).add(i);
            }
        }
        final Set<Integer> done = new LinkedHashSet<>();
        final Map<Integer, Map<String, Layout>> made = new LinkedHashMap<>();
        groups.forEach((name, which) -> {
            if (r.names.contains(name)) {
                return;
            }
            final List<Integer> lists = which.stream().filter(i -> r.contents.get(i).type() instanceof Type.ListOf l && l.size() == Type.VAR).toList();
            final List<Integer> rest = which.stream().filter(i -> !lists.contains(i)).toList();
            if (!lists.isEmpty()) {
                final int count = r.names.indexOf("n" + name);
                final Layout counts;
                if (count >= 0 && r.contents.get(count).type() instanceof Type.Num t && t.of().isInteger()) {
                    counts = r.contents.get(count);
                    done.add(count);
                } else {
                    // nothing says how many there are but the lists themselves
                    final Layout first = r.contents.get(lists.get(0));
                    counts = new Layout.Later(new Type.Num(DType.INT32, Meta.NONE), r.length, "n" + name, (from, to, wanted) -> {
                        final Layout.Lists l = (Layout.Lists) first.slice(from, to).now();
                        final int[] n = new int[l.length];
                        for (int i = 0; i < n.length; i++) {
                            n[i] = l.spans.length(i);
                        }
                        return new Layout.Numbers(Column.of(DType.INT32, n));
                    });
                }
                final Map<String, Object> of = new LinkedHashMap<>();
                lists.forEach(i -> of.put(r.name(i).substring(name.length() + sep.length()), r.contents.get(i)));
                made.put(lists.get(0), Map.of(name, Trees.zipped(name, counts, of, vector(of.keySet()))));
                done.addAll(lists);
            } else if (rest.size() > 1) {
                final Map<String, Layout> of = new LinkedHashMap<>();
                rest.forEach(i -> of.put(r.name(i).substring(name.length() + sep.length()), r.contents.get(i)));
                made.put(rest.get(0), Map.of(name, record(vector(of.keySet()), r.length, of)));
                done.addAll(rest);
            }
        });
        for (int i = 0; i < r.contents.size(); i++) {
            // how long a list of numbers is, the list says itself
            final int count = r.contents.get(i).type() instanceof Type.ListOf l && l.size() == Type.VAR ? r.names.indexOf("n" + r.name(i)) : -1;
            if (count >= 0 && r.contents.get(count).type() instanceof Type.Num t && t.of().isInteger()) {
                done.add(count);
            }
        }
        final Map<String, Layout> out = new LinkedHashMap<>();
        for (int i = 0; i < r.contents.size(); i++) {
            if (made.containsKey(i)) {
                out.putAll(made.get(i));
            } else if (!done.contains(i)) {
                out.put(r.name(i), r.contents.get(i));
            }
        }
        return new Layout.Fields(new ArrayList<>(out.keySet()), new ArrayList<>(out.values()), r.length, r.meta);
    }

    /** The name of the vectors some fields are the coordinates of; null when they are not. */
    private static String vector(Set<String> fields) {
        final boolean flat = fields.contains("pt") && fields.contains("phi") || fields.contains("px") && fields.contains("py");
        if (!flat) {
            return null;
        }
        final boolean along = fields.contains("eta") || fields.contains("pz") || fields.contains("rapidity") || fields.contains("y") && fields.contains("pt");
        final boolean energy = List.of("mass", "m", "E", "energy", "M", "e").stream().anyMatch(fields::contains);
        return Kinematics.name(true, along && energy ? 4 : along ? 3 : 2);
    }

    static Layout unnest(Layout x, String sep) {
        final Layout y = x.now();
        if (!(y instanceof Layout.Fields r) || r.names == null) {
            throw new IllegalArgumentException("records are taken apart, not " + x.type().text());
        }
        final Map<String, Layout> out = new LinkedHashMap<>();
        for (int i = 0; i < r.contents.size(); i++) {
            apart(r.name(i), r.contents.get(i), sep, out);
        }
        return new Layout.Fields(new ArrayList<>(out.keySet()), new ArrayList<>(out.values()), r.length, r.meta);
    }

    private static void apart(String name, Layout x, String sep, Map<String, Layout> out) {
        final Type t = x.type();
        if (t instanceof Type.Rec) {
            for (String f : t.fields()) {
                apart(name + sep + f, Slicer.find(x, f), sep, out);
            }
        } else if (t instanceof Type.ListOf l && l.size() == Type.VAR && l.of() instanceof Type.Rec) {
            final Layout.Lists p = (Layout.Lists) x.now();
            final int[] n = new int[p.length];
            for (int i = 0; i < n.length; i++) {
                n[i] = p.spans.length(i);
            }
            out.put("n" + name, new Layout.Numbers(Column.of(DType.INT32, n)));
            for (String f : l.of().fields()) {
                apart(name + sep + f, new Layout.Lists(p.spans, Slicer.find(p.content, f)), sep, out);
            }
        } else {
            out.put(name, x);
        }
    }
}
