package com.sphere.core.particles;

import com.sphere.core.commands.components.rootview.RootNode;
import com.sphere.core.hepmc3.GenEvent;
import com.sphere.core.hepmc3.GenParticle;
import com.sphere.core.hepmc3.Reader;
import com.sphere.core.hepmc3.ReaderFactory;
import com.sphere.core.hepmc3.Units;
import com.sphere.core.hepstats.Special;
import com.sphere.core.minuit2.FCNBase;
import com.sphere.core.minuit2.FunctionMinimum;
import com.sphere.core.minuit2.MnHesse;
import com.sphere.core.minuit2.MnMigrad;
import com.sphere.core.minuit2.MnStrategy;
import com.sphere.core.minuit2.MnUserParameterState;
import com.sphere.core.minuit2.MnUserParameters;
import com.sphere.core.particles.SpectrumAtlas.Component;
import com.sphere.core.particles.SpectrumAtlas.Family;
import com.sphere.core.particles.SpectrumAtlas.Kind;
import com.sphere.core.rootio.RootIO;
import com.sphere.core.rootlab.FileCompare;
import com.sphere.core.rootlab.hist.LabHist;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * A measured spectrum fitted with its atlas: one yield per family, the ratios inside a family fixed by the catalog,
 * and three numbers shared by every component: the momentum resolution (which sets every peak's width at once), the
 * mass scale, and the misidentification rate (which sets every reflection's size at once), over a combinatorial
 * background that starts at threshold. Binned Poisson likelihood, minimized by Minuit2 (Migrad, then Hesse), started
 * from the yields an EM iteration finds. What the atlas does not explain is searched for in the residuals.
 */
public final class SpectrumFit {

    private SpectrumFit() {
    }

    /** A histogram: bin edges in MeV and the counts. */
    public static final class Data {
        public final String name;
        public final double[] edges;
        public final double[] counts;
        public final String note;

        public Data(String name, double[] edges, double[] counts, String note) {
            this.name = name;
            this.edges = edges;
            this.counts = counts;
            this.note = note;
        }

        public double entries() {
            double s = 0;
            for (double c : counts) {
                s += c;
            }
            return s;
        }

        /** The same histogram on [lo, hi]: the bins whose centers fall inside. */
        public Data within(double lo, double hi) {
            int a = 0;
            int b = counts.length;
            while (a < b && 0.5 * (edges[a] + edges[a + 1]) < lo) {
                a++;
            }
            while (b > a && 0.5 * (edges[b - 1] + edges[b]) > hi) {
                b--;
            }
            if (b - a < 5) {
                throw new IllegalArgumentException("Fewer than five bins of " + name + " lie in the window.");
            }
            return new Data(name, Arrays.copyOfRange(edges, a, b + 1), Arrays.copyOfRange(counts, a, b), note);
        }
    }

    /* ---- reading ----------------------------------------------------------------------------------------------------- */

    /**
     * A histogram from a file: "file.root:name" (a TH1 of the file, the first when no name is given), a text file of
     * masses (one per line) or of rows "mass count", or HepMC events, whose particles are combined into the final
     * state. unit is "MeV", "GeV", or null to take the one under which the atlas's peaks fall inside the axis.
     */
    public static Data read(String spec, Path file, String hist, SpectrumAtlas atlas, String unit, int bins)
        throws IOException {
        final String lower = file.getFileName().toString().toLowerCase(Locale.ROOT);
        if (lower.endsWith(".root")) {
            return scaled(root(file, hist), atlas, unit);
        }
        if (lower.endsWith(".txt") || lower.endsWith(".csv") || lower.endsWith(".dat") || lower.endsWith(".tsv")) {
            return scaled(text(file, bins), atlas, unit);
        }
        return hepmc(file, atlas, bins);
    }

    private static Data root(Path file, String hist) throws IOException {
        try (RootIO io = RootIO.open(file)) {
            final List<RootNode> found = new ArrayList<>();
            collect(io.file().tree(), found);
            if (found.isEmpty()) {
                throw new IllegalArgumentException(file.getFileName() + " holds no one-dimensional histogram.");
            }
            RootNode node = found.get(0);
            if (hist != null && !hist.isBlank()) {
                node = null;
                for (RootNode n : found) {
                    if (n.name.equals(hist)) {
                        node = n;
                    }
                }
                if (node == null) {
                    final List<String> names = new ArrayList<>();
                    for (RootNode n : found) {
                        names.add(n.name);
                    }
                    throw new IllegalArgumentException("No histogram " + hist + " in " + file.getFileName()
                        + ": " + String.join(", ", names) + ".");
                }
            }
            final LabHist h = FileCompare.readHistogram(io, node);
            final int n = h.xaxis.nbins;
            final double[] e = new double[n + 1];
            for (int i = 0; i <= n; i++) {
                e[i] = h.xaxis.xbins.length == n + 1 ? h.xaxis.xbins[i] : h.xaxis.xmin + (h.xaxis.xmax - h.xaxis.xmin) * i / n;
            }
            final double[] c = new double[n];
            for (int i = 0; i < n; i++) {
                c[i] = Math.max(0, h.array[i + 1]);
            }
            return new Data(file.getFileName() + ":" + node.name, e, c, "");
        }
    }

    private static void collect(RootNode dir, List<RootNode> out) {
        for (RootNode n : dir.children) {
            if (n.directory) {
                collect(n, out);
            } else if (n.key != null && n.className != null && n.className.startsWith("TH1")) {
                out.add(n);
            }
        }
    }

    private static Data text(Path file, int bins) throws IOException {
        final List<double[]> rows = new ArrayList<>();
        for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            final String t = line.strip();
            if (t.isEmpty() || t.startsWith("#") || t.startsWith("//")) {
                continue;
            }
            final String[] w = t.split("[\\s,;]+");
            try {
                if (w.length >= 2) {
                    rows.add(new double[]{Double.parseDouble(w[0]), Double.parseDouble(w[1])});
                } else {
                    rows.add(new double[]{Double.parseDouble(w[0])});
                }
            } catch (NumberFormatException e) {
                // A header line.
            }
        }
        if (rows.size() < 5) {
            throw new IllegalArgumentException(file.getFileName() + " has fewer than five numbers to read.");
        }
        int pairs = 0;
        for (double[] r : rows) {
            pairs += r.length == 2 ? 1 : 0;
        }
        if (pairs * 2 > rows.size()) {
            final int n = rows.size();
            final double[] x = new double[n];
            final double[] c = new double[n];
            for (int i = 0; i < n; i++) {
                x[i] = rows.get(i)[0];
                c[i] = rows.get(i).length == 2 ? Math.max(0, rows.get(i)[1]) : 0;
            }
            final double[] e = new double[n + 1];
            for (int i = 1; i < n; i++) {
                e[i] = 0.5 * (x[i - 1] + x[i]);
            }
            e[0] = x[0] - 0.5 * (x[1] - x[0]);
            e[n] = x[n - 1] + 0.5 * (x[n - 1] - x[n - 2]);
            return new Data(file.getFileName().toString(), e, c, "");
        }
        final double[] v = new double[rows.size()];
        for (int i = 0; i < v.length; i++) {
            v[i] = rows.get(i)[0];
        }
        return histogram(file.getFileName().toString(), v, v.length, bins, "");
    }

    /** Values made into a histogram of `bins` bins between the smallest and the largest. */
    static Data histogram(String name, double[] v, int count, int bins, String note) {
        double lo = Double.MAX_VALUE;
        double hi = -Double.MAX_VALUE;
        for (int i = 0; i < count; i++) {
            lo = Math.min(lo, v[i]);
            hi = Math.max(hi, v[i]);
        }
        if (!(hi > lo)) {
            throw new IllegalArgumentException(name + ": every value is the same.");
        }
        final int n = bins > 0 ? bins : 200;
        final double[] e = SpectrumAtlas.edges(lo, hi + 1e-9 * (hi - lo), n, false);
        final double[] c = new double[n];
        for (int i = 0; i < count; i++) {
            final int k = SpectrumAtlas.bin(e, v[i]);
            if (k >= 0) {
                c[k]++;
            }
        }
        return new Data(name, e, c, note);
    }

    /** An axis read in GeV when the atlas's peaks fall inside it that way, and not in MeV. */
    private static Data scaled(Data d, SpectrumAtlas atlas, String unit) {
        final double f;
        if (unit != null) {
            f = unit.equalsIgnoreCase("GeV") ? 1000 : 1;
        } else {
            int asMeV = 0;
            int asGeV = 0;
            for (Component c : atlas.components()) {
                final double m = c.position();
                asMeV += m >= d.edges[0] && m <= d.edges[d.edges.length - 1] ? 1 : 0;
                asGeV += m >= 1000 * d.edges[0] && m <= 1000 * d.edges[d.edges.length - 1] ? 1 : 0;
            }
            f = asGeV > asMeV || asGeV == asMeV && d.edges[d.edges.length - 1] < 200 ? 1000 : 1;
        }
        if (f == 1) {
            return new Data(d.name, d.edges, d.counts, "axis read in MeV");
        }
        final double[] e = d.edges.clone();
        for (int i = 0; i < e.length; i++) {
            e[i] *= f;
        }
        return new Data(d.name, e, d.counts, "axis read in GeV");
    }

    /** The final state's mass in HepMC events: every combination of final particles of the right kinds. */
    private static Data hepmc(Path file, SpectrumAtlas atlas, int bins) {
        final Reader r = ReaderFactory.deduceReader(file);
        if (r == null) {
            throw new IllegalArgumentException("No reader for " + file.getFileName()
                + ": a .root histogram, a text file or HepMC events.");
        }
        final List<Particle> fs = atlas.finalState();
        final List<List<Particle>> states = new ArrayList<>();
        states.add(fs);
        if (atlas.conjugateIncluded()) {
            final List<Particle> c = new ArrayList<>();
            for (Particle p : fs) {
                c.add(p.anti);
            }
            states.add(c);
        }
        double[] v = new double[1 << 16];
        int count = 0;
        int events = 0;
        try {
            while (events < 5_000_000) {
                final GenEvent e = new GenEvent();
                if (!r.readEvent(e) || r.failed()) {
                    break;
                }
                events++;
                final double unit = e.momentumUnit() == Units.MomentumUnit.GEV ? 1000 : 1;
                final List<double[]> finals = new ArrayList<>();
                final List<Integer> ids = new ArrayList<>();
                for (GenParticle p : e.particles()) {
                    if (p.status() == 1) {
                        finals.add(new double[]{p.momentum().px() * unit, p.momentum().py() * unit,
                            p.momentum().pz() * unit, p.momentum().e() * unit});
                        ids.add(p.pid());
                    }
                }
                for (List<Particle> st : states) {
                    final List<Double> masses = new ArrayList<>();
                    combine(st, finals, ids, masses);
                    for (double m : masses) {
                        if (count == v.length) {
                            v = Arrays.copyOf(v, v.length * 2);
                        }
                        v[count++] = m;
                    }
                }
            }
        } finally {
            r.close();
        }
        if (count < 10) {
            throw new IllegalArgumentException(events + " events of " + file.getFileName() + " give " + count
                + " combinations " + atlas.stateText() + ": too few to fit.");
        }
        return histogram(file.getFileName().toString(), v, count, bins,
            String.format(Locale.ROOT, "%d combinations from %d events (generator truth, no resolution)", count, events));
    }

    private static void combine(List<Particle> st, List<double[]> finals, List<Integer> ids, List<Double> out) {
        final List<Particle> slots = new ArrayList<>(st);
        slots.sort((a, b) -> a.name.compareTo(b.name));
        final int[] pick = new int[slots.size()];
        final boolean[] used = new boolean[finals.size()];
        combine(slots, 0, finals, ids, pick, used, out);
    }

    private static void combine(List<Particle> slots, int s, List<double[]> finals, List<Integer> ids, int[] pick,
                                boolean[] used, List<Double> out) {
        if (out.size() > 200_000) {
            return;
        }
        if (s == slots.size()) {
            double e = 0;
            double x = 0;
            double y = 0;
            double z = 0;
            for (int i : pick) {
                final double[] p = finals.get(i);
                x += p[0];
                y += p[1];
                z += p[2];
                e += p[3];
            }
            out.add(Math.sqrt(Math.max(0, e * e - x * x - y * y - z * z)));
            return;
        }
        for (int i = 0; i < finals.size(); i++) {
            if (used[i] || ids.get(i) != slots.get(s).pdg) {
                continue;
            }
            if (s > 0 && slots.get(s - 1) == slots.get(s) && i < pick[s - 1]) {
                continue;
            }
            used[i] = true;
            pick[s] = i;
            combine(slots, s + 1, finals, ids, pick, used, out);
            used[i] = false;
        }
    }

    /* ---- the fit ----------------------------------------------------------------------------------------------------- */

    /** A fitted spectrum. */
    public static final class Result {
        public final SpectrumAtlas atlas;
        public final Data data;
        public final List<List<Component>> groups;
        public final List<String> groupNames;
        public final double[] yield;
        public final double[] yieldError;
        public final double eps;
        public final double epsError;
        public final double alpha;
        public final double alphaError;
        public final double kappa;
        public final double kappaError;
        public final boolean kappaFree;
        public final double background;
        public final double backgroundError;
        public final double[] model;
        public final double[] backgroundShape;
        /** Per component, its expected counts in each bin. */
        public final Map<Component, double[]> parts;
        public final double chi2;
        public final int ndf;
        public final boolean valid;
        public final Excess excess;
        /** Families the fit could not tell from the combinatorial background here, counted in it, with why. */
        public final List<String> absorbed = new ArrayList<>();
        /** The groups of {@link #absorbed}, by index. */
        final List<Integer> absorbedGroups = new ArrayList<>();
        /** The background's shape: (m − threshold)^power·exp(−slope (m − threshold)/window). */
        public double power = 1;
        public double slope = 1;

        /** Whether a family's group was counted in the background. */
        public boolean absorbedFamily(Family f) {
            for (int g : absorbedGroups) {
                if (!groups.get(g).isEmpty() && groups.get(g).get(0).family == f) {
                    return true;
                }
            }
            return false;
        }

        Result(SpectrumAtlas atlas, Data data, List<List<Component>> groups, List<String> groupNames, double[] yield,
               double[] yieldError, double eps, double epsError, double alpha, double alphaError, double kappa,
               double kappaError, boolean kappaFree, double background, double backgroundError, double[] model,
               double[] backgroundShape, Map<Component, double[]> parts, double chi2, int ndf, boolean valid,
               Excess excess) {
            this.atlas = atlas;
            this.data = data;
            this.groups = groups;
            this.groupNames = groupNames;
            this.yield = yield;
            this.yieldError = yieldError;
            this.eps = eps;
            this.epsError = epsError;
            this.alpha = alpha;
            this.alphaError = alphaError;
            this.kappa = kappa;
            this.kappaError = kappaError;
            this.kappaFree = kappaFree;
            this.background = background;
            this.backgroundError = backgroundError;
            this.model = model;
            this.backgroundShape = backgroundShape;
            this.parts = parts;
            this.chi2 = chi2;
            this.ndf = ndf;
            this.valid = valid;
            this.excess = excess;
        }

        public double pValue() {
            return ndf > 0 ? Special.gammaQ(0.5 * ndf, 0.5 * chi2) : Double.NaN;
        }

        /** The fitted yield of the group a family's components are in, NaN when the family was not fitted. */
        public double familyYield(Family f) {
            for (int g = 0; g < groups.size(); g++) {
                if (!groups.get(g).isEmpty() && groups.get(g).get(0).family == f) {
                    return yield[g];
                }
            }
            return Double.NaN;
        }
    }

    /** The largest excess of the data over the model: where, how wide, how significant, and what might make it. */
    public record Excess(double mass, double width, double local, double global, List<String> candidates) {
    }

    /** The parameters past the yields: resolution, mass scale, misidentification, background count and shape. */
    private static final int EPS = 0;
    private static final int ALPHA = 1;
    private static final int KAPPA = 2;
    private static final int NB = 3;
    private static final int POWER = 4;
    private static final int SLOPE = 5;

    /** The model of the spectrum as Minuit sees it: yields, then the six shared parameters. */
    private static final class Model implements FCNBase {
        final double[] e;
        final double[] n;
        final List<List<Component>> groups;
        final List<Component> all = new ArrayList<>();
        final Map<Component, double[]> cache = new LinkedHashMap<>();
        /**
         * Per group, the fewest particles mistaken in any of its components: a group made of reflections alone
         * measures its yield times κ to that power, not the two apart, so its yield takes that factor.
         */
        final int[] floor;
        double cachedEps = Double.NaN;
        double cachedAlpha = Double.NaN;
        final double t0;
        final double width;

        Model(SpectrumAtlas atlas, Data d, List<List<Component>> groups) {
            this.e = d.edges;
            this.n = d.counts;
            this.groups = groups;
            for (List<Component> g : groups) {
                all.addAll(g);
            }
            this.t0 = atlas.threshold();
            this.width = e[e.length - 1] - e[0];
            this.floor = new int[groups.size()];
            for (int g = 0; g < groups.size(); g++) {
                int least = Integer.MAX_VALUE;
                for (Component c : groups.get(g)) {
                    least = Math.min(least, c.misids);
                }
                floor[g] = groups.get(g).isEmpty() ? 0 : least;
            }
        }

        int yields() {
            return groups.size();
        }

        void templates(double eps, double alpha) {
            if (eps == cachedEps && alpha == cachedAlpha) {
                return;
            }
            for (Component c : all) {
                cache.put(c, SpectrumAtlas.template(c, e, eps, alpha));
            }
            cachedEps = eps;
            cachedAlpha = alpha;
        }

        /** The background's shape, (m − threshold)^a·exp(−b (m − threshold)/window), its bins summing to 1. */
        double[] background(double a, double b) {
            final double[] out = new double[n.length];
            double sum = 0;
            final double[] x = {-Math.sqrt(0.6), 0, Math.sqrt(0.6)};
            final double[] w = {5 / 9.0, 8 / 9.0, 5 / 9.0};
            for (int i = 0; i < out.length; i++) {
                final double c = 0.5 * (e[i] + e[i + 1]);
                final double h = 0.5 * (e[i + 1] - e[i]);
                double s = 0;
                for (int k = 0; k < 3; k++) {
                    final double u = c + h * x[k] - t0;
                    if (u > 0) {
                        s += w[k] * Math.pow(u, a) * Math.exp(-b * u / width);
                    }
                }
                out[i] = s * h;
                sum += out[i];
            }
            for (int i = 0; i < out.length; i++) {
                out[i] = sum > 0 ? out[i] / sum : 1.0 / out.length;
            }
            return out;
        }

        double[] expected(double[] p) {
            final int g0 = yields();
            templates(p[g0 + EPS], p[g0 + ALPHA]);
            final double[] mu = new double[n.length];
            for (int g = 0; g < g0; g++) {
                for (Component c : groups.get(g)) {
                    final double w = p[g] * c.weight * Math.pow(p[g0 + KAPPA], c.misids - floor[g]);
                    final double[] t = cache.get(c);
                    for (int i = 0; i < mu.length; i++) {
                        mu[i] += w * t[i];
                    }
                }
            }
            final double[] b = background(p[g0 + POWER], p[g0 + SLOPE]);
            for (int i = 0; i < mu.length; i++) {
                mu[i] += p[g0 + NB] * b[i];
            }
            return mu;
        }

        /** −2 ln of the Poisson likelihood ratio (Baker and Cousins): a χ² for the goodness of fit as well. */
        @Override
        public double value(double[] p) {
            final double[] mu = expected(p);
            double s = 0;
            for (int i = 0; i < mu.length; i++) {
                final double m = Math.max(mu[i], 1e-12);
                s += m - n[i] + (n[i] > 0 ? n[i] * Math.log(n[i] / m) : 0);
            }
            return 2 * s;
        }

        @Override
        public double up() {
            return 1;
        }
    }

    /**
     * The data fitted with the atlas. With free set, every component gets its own yield instead of following its
     * family's.
     */
    public static Result fit(SpectrumAtlas atlas, Data data, boolean free) {
        final double eps0 = atlas.options().resolution;
        final List<List<Component>> groups = new ArrayList<>();
        final List<String> names = new ArrayList<>();
        // Groups whose shapes put nothing in the window carry no information: left out.
        for (Family f : atlas.families()) {
            if (free) {
                for (Component c : f.parts) {
                    if (sum(SpectrumAtlas.template(c, data.edges, eps0, 0)) > 1e-7) {
                        groups.add(List.of(c));
                        names.add(c.label);
                    }
                }
            } else {
                final List<Component> in = new ArrayList<>();
                for (Component c : f.parts) {
                    if (sum(SpectrumAtlas.template(c, data.edges, eps0, 0)) * c.weight > 0) {
                        in.add(c);
                    }
                }
                if (!in.isEmpty() && sum(SpectrumAtlas.family(f, data.edges, eps0, 0, 1)) > 0) {
                    groups.add(in);
                    names.add(f.label);
                }
            }
        }
        final Model model = new Model(atlas, data, groups);
        final int g0 = groups.size();
        final boolean misid = measures(groups, data.edges, eps0);
        // Starting yields: the EM iteration for a mixture of fixed shapes, at the assumed resolution.
        final double total = Math.max(1, data.entries());
        final double[] start = new double[g0 + 6];
        start[g0 + EPS] = eps0;
        start[g0 + ALPHA] = 0;
        start[g0 + KAPPA] = 1;
        start[g0 + POWER] = 1;
        start[g0 + SLOPE] = 1;
        em(model, start, total);
        final MnUserParameters upar = new MnUserParameters();
        for (int g = 0; g < g0; g++) {
            upar.add("N" + g, start[g], Math.max(1, 0.05 * start[g] + Math.sqrt(Math.max(start[g], 1))));
            upar.setLowerLimit(g, 0);
        }
        upar.add("eps", eps0, 0.05 * eps0);
        upar.setLimits(g0 + EPS, 0.1 * eps0, 10 * eps0);
        upar.add("alpha", 0, 2e-4);
        upar.setLimits(g0 + ALPHA, -0.03, 0.03);
        upar.add("kappa", 1, 0.1);
        upar.setLimits(g0 + KAPPA, 0, 40);
        if (!misid) {
            upar.fix(g0 + KAPPA);
        }
        upar.add("Nb", start[g0 + NB], Math.max(1, 0.05 * start[g0 + NB] + Math.sqrt(Math.max(start[g0 + NB], 1))));
        upar.setLowerLimit(g0 + NB, 0);
        upar.add("a", 1, 0.1);
        upar.setLimits(g0 + POWER, 0, 8);
        upar.add("b", 1, 0.2);
        upar.setLimits(g0 + SLOPE, -20, 60);
        FunctionMinimum min = minimize(model, new MnUserParameterState(upar));
        new MnHesse().apply(model, min);
        // A family whose shape in the window the background's can take on is measured by nothing: its yield and the
        // background's trade against each other. Each one (correlation past 0.95, yield uncertain by a third, both
        // from the Fisher information, which Hesse's failing does not stop) is counted in the background, and the
        // fit made again.
        final List<String> absorbed = new ArrayList<>();
        final List<Integer> absorbedGroups = new ArrayList<>();
        for (int round = 0; round < g0; round++) {
            final MnUserParameterState now = min.userState();
            final double[] q = new double[g0 + 6];
            final boolean[] fixed = new boolean[g0];
            for (int i = 0; i < q.length; i++) {
                q[i] = now.value(i);
            }
            for (int g = 0; g < g0; g++) {
                fixed[g] = now.parameter(g).isFixed();
            }
            final double[][] fi = fisher(model, q, fixed);
            int worst = -1;
            double corr = 0;
            for (int g = 0; g < g0; g++) {
                if (fixed[g] || fi[g] == null) {
                    continue;
                }
                final double r = fi[g][0];
                final boolean loose = !(q[g] > 0) || fi[g][1] > 0.33 * q[g];
                if (Math.abs(r) > 0.95 && loose && Math.abs(r) > Math.abs(corr)) {
                    worst = g;
                    corr = r;
                }
            }
            if (worst < 0) {
                break;
            }
            absorbed.add(String.format(Locale.ROOT, "%s (correlation %+.2f)", names.get(worst), corr));
            absorbedGroups.add(worst);
            final MnUserParameterState next = now.copy();
            next.setValue(worst, 0);
            next.fix(worst);
            min = minimize(model, next);
            new MnHesse().apply(model, min);
        }
        final MnUserParameterState st = min.userState();
        final double[] p = new double[g0 + 6];
        final double[] err = new double[g0 + 6];
        for (int i = 0; i < p.length; i++) {
            p[i] = st.value(i);
            err[i] = st.parameter(i).isFixed() ? 0 : st.error(i);
        }
        final double[] mu = model.expected(p);
        final Map<Component, double[]> parts = new LinkedHashMap<>();
        for (int g = 0; g < g0; g++) {
            for (Component c : groups.get(g)) {
                final double w = p[g] * c.weight * Math.pow(p[g0 + KAPPA], c.misids - model.floor[g]);
                final double[] t = model.cache.get(c).clone();
                for (int i = 0; i < t.length; i++) {
                    t[i] *= w;
                }
                parts.put(c, t);
            }
        }
        final double[] bshape = model.background(p[g0 + POWER], p[g0 + SLOPE]);
        for (int i = 0; i < bshape.length; i++) {
            bshape[i] *= p[g0 + NB];
        }
        int free_ = 0;
        for (int i = 0; i < p.length; i++) {
            free_ += st.parameter(i).isFixed() ? 0 : 1;
        }
        final double chi2 = model.value(p);
        final int ndf = Math.max(1, data.counts.length - free_);
        final Excess ex = excess(atlas, data, mu, p[g0 + EPS], groups);
        // A group of reflections alone: its decays are its yield over κ to the power it took.
        final double[] yield = Arrays.copyOf(p, g0);
        final double[] yieldError = Arrays.copyOf(err, g0);
        final double kappa = p[g0 + KAPPA];
        final double kappaRel = misid && kappa > 0 ? err[g0 + KAPPA] / kappa : 0;
        for (int g = 0; g < g0; g++) {
            final int f = model.floor[g];
            if (f > 0 && kappa > 0) {
                final double rel = yield[g] > 0 ? yieldError[g] / yield[g] : 0;
                yield[g] /= Math.pow(kappa, f);
                yieldError[g] = yield[g] > 0 ? yield[g] * Math.hypot(rel, f * kappaRel) : yieldError[g];
            }
        }
        final Result r = new Result(atlas, data, groups, names, yield, yieldError, p[g0 + EPS],
            err[g0 + EPS], p[g0 + ALPHA], err[g0 + ALPHA], p[g0 + KAPPA], misid ? err[g0 + KAPPA] : 0, misid,
            p[g0 + NB], err[g0 + NB], mu, bshape, parts, chi2, ndf, min.isValid(), ex);
        r.absorbed.addAll(absorbed);
        r.absorbedGroups.addAll(absorbedGroups);
        r.power = p[g0 + POWER];
        r.slope = p[g0 + SLOPE];
        return r;
    }

    /**
     * Per family, its yield's correlation with the background's and its yield's uncertainty, from the Fisher
     * information of the binned Poisson likelihood at p: the yields and the background's count enter linearly, the
     * background's two shape parameters through their derivatives. Null for a fixed family.
     */
    private static double[][] fisher(Model m, double[] p, boolean[] fixed) {
        final int g0 = m.yields();
        final double[] mu = m.expected(p);
        final List<double[]> cols = new ArrayList<>();
        final int[] at = new int[g0];
        for (int g = 0; g < g0; g++) {
            at[g] = -1;
            if (fixed[g]) {
                continue;
            }
            final double[] col = new double[mu.length];
            for (Component c : m.groups.get(g)) {
                final double w = c.weight * Math.pow(p[g0 + KAPPA], c.misids - m.floor[g]);
                final double[] t = m.cache.get(c);
                for (int i = 0; i < col.length; i++) {
                    col[i] += w * t[i];
                }
            }
            at[g] = cols.size();
            cols.add(col);
        }
        final int nb = cols.size();
        final double a = p[g0 + POWER];
        final double b = p[g0 + SLOPE];
        final double[] shape = m.background(a, b);
        cols.add(shape);
        if (p[g0 + NB] > 0) {
            final double da = 1e-3 * Math.max(1, Math.abs(a));
            final double db = 1e-3 * Math.max(1, Math.abs(b));
            final double[] sa = m.background(a + da, b);
            final double[] sb = m.background(a, b + db);
            final double[] ca = new double[mu.length];
            final double[] cb = new double[mu.length];
            for (int i = 0; i < mu.length; i++) {
                ca[i] = p[g0 + NB] * (sa[i] - shape[i]) / da;
                cb[i] = p[g0 + NB] * (sb[i] - shape[i]) / db;
            }
            cols.add(ca);
            cols.add(cb);
        }
        final int n = cols.size();
        final double[][] info = new double[n][n];
        for (int j = 0; j < n; j++) {
            for (int k = j; k < n; k++) {
                double v = 0;
                final double[] x = cols.get(j);
                final double[] y = cols.get(k);
                for (int i = 0; i < mu.length; i++) {
                    v += x[i] * y[i] / Math.max(mu[i], 1e-9);
                }
                info[j][k] = v;
                info[k][j] = v;
            }
        }
        // Inverted as a correlation matrix, with a whisper of ridge: a singular point gives correlations near ±1.
        final double[] d = new double[n];
        for (int j = 0; j < n; j++) {
            d[j] = Math.sqrt(Math.max(info[j][j], 1e-300));
        }
        final double[][] r = new double[n][n];
        for (int j = 0; j < n; j++) {
            for (int k = 0; k < n; k++) {
                r[j][k] = info[j][k] / (d[j] * d[k]) + (j == k ? 1e-10 : 0);
            }
        }
        final double[][] c = invert(r);
        final double[][] out = new double[g0][];
        for (int g = 0; g < g0; g++) {
            if (at[g] < 0 || c == null) {
                continue;
            }
            final int j = at[g];
            final double corr = c[j][nb] / Math.sqrt(Math.max(c[j][j] * c[nb][nb], 1e-300));
            final double error = Math.sqrt(Math.max(c[j][j], 0)) / d[j];
            out[g] = new double[]{Math.max(-1, Math.min(1, corr)), error};
        }
        return out;
    }

    /** The inverse of a symmetric matrix by Gauss–Jordan elimination with partial pivoting; null when singular. */
    static double[][] invert(double[][] a) {
        final int n = a.length;
        final double[][] m = new double[n][2 * n];
        for (int i = 0; i < n; i++) {
            System.arraycopy(a[i], 0, m[i], 0, n);
            m[i][n + i] = 1;
        }
        for (int col = 0; col < n; col++) {
            int piv = col;
            for (int i = col + 1; i < n; i++) {
                if (Math.abs(m[i][col]) > Math.abs(m[piv][col])) {
                    piv = i;
                }
            }
            if (Math.abs(m[piv][col]) < 1e-300) {
                return null;
            }
            final double[] tmp = m[col];
            m[col] = m[piv];
            m[piv] = tmp;
            final double f = m[col][col];
            for (int k = 0; k < 2 * n; k++) {
                m[col][k] /= f;
            }
            for (int i = 0; i < n; i++) {
                if (i != col && m[i][col] != 0) {
                    final double g = m[i][col];
                    for (int k = 0; k < 2 * n; k++) {
                        m[i][k] -= g * m[col][k];
                    }
                }
            }
        }
        final double[][] out = new double[n][n];
        for (int i = 0; i < n; i++) {
            System.arraycopy(m[i], n, out[i], 0, n);
        }
        return out;
    }

    /**
     * Whether the misidentification rate can be measured: only where one family shows both its decays with fewer and
     * with more particles mistaken, each a percent of what it puts in the window at least.
     */
    private static boolean measures(List<List<Component>> groups, double[] edges, double eps0) {
        for (List<Component> group : groups) {
            final Map<Integer, Double> by = new LinkedHashMap<>();
            double all = 0;
            for (Component c : group) {
                final double w = c.weight * sum(SpectrumAtlas.template(c, edges, eps0, 0));
                by.merge(c.misids, w, Double::sum);
                all += w;
            }
            int counts = 0;
            for (double w : by.values()) {
                counts += w >= 0.01 * all && w > 0 ? 1 : 0;
            }
            if (counts >= 2) {
                return true;
            }
        }
        return false;
    }

    /** Whether the atlas's families, as the window sees them, can measure the misidentification rate. */
    static boolean measuresKappa(SpectrumAtlas atlas, double[] edges) {
        final List<List<Component>> groups = new ArrayList<>();
        for (Family f : atlas.families()) {
            groups.add(f.parts);
        }
        return measures(groups, edges, atlas.options().resolution);
    }

    /** Migrad at strategy 1, again at strategy 2 when that does not converge. */
    private static FunctionMinimum minimize(Model model, MnUserParameterState state) {
        FunctionMinimum min = new MnMigrad(model, state, new MnStrategy(1)).minimize(0, 0.1);
        if (!min.isValid()) {
            min = new MnMigrad(model, min.userState(), new MnStrategy(2)).minimize(0, 0.1);
        }
        return min;
    }

    /** Yields and background found by expectation–maximization: each multiplied by its share of the data. */
    private static void em(Model m, double[] p, double total) {
        final int g0 = m.yields();
        m.templates(p[g0 + EPS], 0);
        final double[][] shape = new double[g0 + 1][];
        for (int g = 0; g < g0; g++) {
            shape[g] = new double[m.n.length];
            for (Component c : m.groups.get(g)) {
                final double[] t = m.cache.get(c);
                for (int i = 0; i < t.length; i++) {
                    shape[g][i] += c.weight * t[i];
                }
            }
        }
        shape[g0] = m.background(1, 1);
        final double[] y = new double[g0 + 1];
        final double[] norm = new double[g0 + 1];
        for (int g = 0; g <= g0; g++) {
            norm[g] = Math.max(sum(shape[g]), 1e-300);
            y[g] = total / (g0 + 1) / norm[g];
        }
        final double[] mu = new double[m.n.length];
        for (int it = 0; it < 400; it++) {
            Arrays.fill(mu, 0);
            for (int g = 0; g <= g0; g++) {
                for (int i = 0; i < mu.length; i++) {
                    mu[i] += y[g] * shape[g][i];
                }
            }
            for (int g = 0; g <= g0; g++) {
                double s = 0;
                for (int i = 0; i < mu.length; i++) {
                    if (mu[i] > 0) {
                        s += m.n[i] * shape[g][i] / mu[i];
                    }
                }
                y[g] *= s / norm[g];
            }
        }
        for (int g = 0; g < g0; g++) {
            p[g] = Math.max(y[g], 1);
        }
        p[g0 + NB] = Math.max(y[g0], 1);
    }

    static double sum(double[] v) {
        double s = 0;
        for (double x : v) {
            s += x;
        }
        return s;
    }

    /* ---- what the model leaves --------------------------------------------------------------------------------------- */

    /**
     * The most significant excess: every run of up to 16 bins, its local significance from the Poisson likelihood
     * ratio, a trials factor of the number of independent windows for the global one.
     */
    private static Excess excess(SpectrumAtlas atlas, Data d, double[] mu, double eps, List<List<Component>> groups) {
        final int n = mu.length;
        double best = 0;
        int ba = 0;
        int bw = 1;
        for (int w = 1; w <= Math.min(16, n); w++) {
            for (int a = 0; a + w <= n; a++) {
                double s = 0;
                double m = 0;
                for (int i = a; i < a + w; i++) {
                    s += d.counts[i];
                    m += mu[i];
                }
                if (s > m && m > 0) {
                    final double z = Math.sqrt(2 * (s * Math.log(s / m) - (s - m)));
                    if (z > best) {
                        best = z;
                        ba = a;
                        bw = w;
                    }
                }
            }
        }
        final double center = 0.5 * (d.edges[ba] + d.edges[ba + bw]);
        final double width = d.edges[ba + bw] - d.edges[ba];
        final double pLocal = 0.5 * Special.gammaQ(0.5, 0.5 * best * best);
        final double trials = Math.max(1, (double) n / bw);
        final double pGlobal = -Math.expm1(trials * Math.log1p(-Math.min(pLocal, 0.999999)));
        final double global = pGlobal >= 0.5 ? 0 : Special.normIsf(pGlobal);
        final List<String> candidates = new ArrayList<>();
        if (best >= 3) {
            final java.util.Set<Particle> fitted = new java.util.HashSet<>();
            for (List<Component> g : groups) {
                for (Component c : g) {
                    fitted.add(c.family.particle);
                    fitted.add(c.family.particle.anti);
                }
            }
            for (Particle x : ParticleCatalog.all()) {
                if (fitted.contains(x) || SpectrumAtlas.seenWhole(x) || x.kind == Particle.Kind.QUARK) {
                    continue;
                }
                final double reach = Math.max(width, Math.max(0, x.width));
                if (Math.abs(x.mass - center) > reach) {
                    continue;
                }
                try {
                    final SelectionRules.Verdict v = SelectionRules.judge(List.of(x), atlas.finalState());
                    if (v.possible() && v.open() && SpectrumAtlas.competes(x, v.strength())) {
                        candidates.add(x.display + " (" + v.strength().word() + ")");
                    }
                } catch (RuntimeException e) {
                    // Not judged, not offered.
                }
            }
        }
        return new Excess(center, width, best, global, candidates);
    }

    /* ---- the report -------------------------------------------------------------------------------------------------- */

    /** The fit as lines for the console. */
    public static List<String> report(Result r) {
        final List<String> out = new ArrayList<>();
        final Data d = r.data;
        out.add(String.format(Locale.ROOT, "Fit of %s with the %s atlas: %,.0f entries in %d bins from %s to %s%s.",
            d.name, r.atlas.stateText(), d.entries(), d.counts.length, SpectrumAtlas.mass(d.edges[0]),
            SpectrumAtlas.mass(d.edges[d.edges.length - 1]), d.note.isEmpty() ? "" : " (" + d.note + ")"));
        out.add("Binned Poisson likelihood, Minuit2 Migrad and Hesse" + (r.valid ? "" : ": NOT CONVERGED") + ".");
        out.add("");
        out.add(String.format(Locale.ROOT, "  %-34s %-24s %s", "family", "decays (fitted)", "in the window"));
        for (int g = 0; g < r.groups.size(); g++) {
            double in = 0;
            for (Component c : r.groups.get(g)) {
                in += sum(r.parts.get(c));
            }
            if (in <= 0 && !(r.yieldError[g] > 0)) {
                continue;
            }
            out.add(String.format(Locale.ROOT, "  %-34s %-24s %,.0f", r.groupNames.get(g),
                plusMinus(r.yield[g], r.yieldError[g]), in));
        }
        out.add(String.format(Locale.ROOT, "  %-34s %-24s %s", "combinatorial background", "",
            plusMinus(r.background, r.backgroundError)));
        if (!r.absorbed.isEmpty()) {
            out.add("  Not told apart from the background in this window, so counted in it: "
                + String.join(", ", r.absorbed) + ".");
        }
        // The largest structures that are not peaks: what the catalog made the data hold besides.
        final List<Component> others = new ArrayList<>();
        for (Map.Entry<Component, double[]> e : r.parts.entrySet()) {
            if (e.getKey().kind != Kind.PEAK && sum(e.getValue()) >= 0.5) {
                others.add(e.getKey());
            }
        }
        others.sort((a, b) -> Double.compare(sum(r.parts.get(b)), sum(r.parts.get(a))));
        if (!others.isEmpty()) {
            out.add("");
            out.add("Besides the peaks, the catalog puts in the window:");
            for (Component c : others.subList(0, Math.min(5, others.size()))) {
                out.add(String.format(Locale.ROOT, "  %,10.0f   %s", sum(r.parts.get(c)), c.label));
            }
        }
        out.add("");
        final double eps0 = r.atlas.options().resolution;
        out.add(String.format(Locale.ROOT, "δp/p = %s %% (assumed %.2f %%), the width of every peak at once.",
            plusMinus(100 * r.eps, 100 * r.epsError), 100 * eps0));
        out.add(String.format(Locale.ROOT, "Mass scale 1 %s (%s)×10⁻⁴.", r.alpha < 0 ? "−" : "+",
            plusMinus(1e4 * Math.abs(r.alpha), 1e4 * r.alphaError)));
        if (r.kappaFree) {
            out.add(String.format(Locale.ROOT, "K↔π misidentification %s %% (assumed %.1f %%), from the size of the "
                + "reflections.", plusMinus(100 * r.kappa * r.atlas.options().misid,
                100 * r.kappaError * r.atlas.options().misid), 100 * r.atlas.options().misid));
        }
        out.add(String.format(Locale.ROOT, "χ² = %.1f for %d degrees of freedom, p = %s.", r.chi2, r.ndf,
            pText(r.pValue())));
        final Excess x = r.excess;
        if (x.local() < 3) {
            out.add(String.format(Locale.ROOT, "Nothing the atlas leaves unexplained: the largest excess is %.1fσ "
                + "local, at %s.", x.local(), SpectrumAtlas.mass(x.mass())));
        } else {
            out.add(String.format(Locale.ROOT, "Unexplained excess at %s (%s wide): %.1fσ local, %.1fσ after the "
                    + "look-elsewhere effect.", SpectrumAtlas.mass(x.mass()), SpectrumAtlas.mass(x.width()), x.local(),
                x.global()));
            out.add(x.candidates().isEmpty()
                ? "  No particle of the catalog there decays into " + r.atlas.stateText() + ": a state it lacks, a "
                + "reflection of one, or the detector."
                : "  Allowed there into " + r.atlas.stateText() + ", without a measured mode: "
                + String.join(", ", x.candidates()) + ".");
        }
        return out;
    }

    static String plusMinus(double v, double e) {
        if (!(e > 0) || Double.isNaN(e)) {
            return format(v);
        }
        final int digits = Math.max(0, 1 - (int) Math.floor(Math.log10(e)));
        final String f = "%,." + Math.min(digits, 6) + "f";
        return String.format(Locale.ROOT, f + " ± " + f, v, e);
    }

    private static String format(double v) {
        return Math.abs(v) >= 100 ? String.format(Locale.ROOT, "%,.0f", v) : String.format(Locale.ROOT, "%.4g", v);
    }

    static String pText(double p) {
        return p >= 0.001 ? String.format(Locale.ROOT, "%.3f", p) : String.format(Locale.ROOT, "%.1e", p);
    }

    /* ---- toys -------------------------------------------------------------------------------------------------------- */

    /** What a toy spectrum is made of: the yields by family particle, and the shared parameters. */
    public static final class Truth {
        public final Map<String, Double> yields = new LinkedHashMap<>();
        public double eps;
        public double alpha;
        public double kappa = 1;
        public double background;
        public double power = 1;
        public double slope = 1;
    }

    /**
     * A toy spectrum from an atlas (best one generated apart from the atlas that will fit it, with its own seed): the
     * truth's yields, each bin drawn from the Poisson distribution.
     */
    public static Data toy(SpectrumAtlas atlas, double[] edges, Truth t, long seed) {
        final DecayGenerator rng = new DecayGenerator(seed);
        final double[] mu = new double[edges.length - 1];
        for (Family f : atlas.families()) {
            final Double y = t.yields.get(f.particle.name);
            if (y == null) {
                continue;
            }
            final double[] s = SpectrumAtlas.family(f, edges, t.eps, t.alpha, t.kappa);
            for (int i = 0; i < mu.length; i++) {
                mu[i] += y * s[i];
            }
        }
        final Model m = new Model(atlas, new Data("toy", edges, new double[mu.length], ""), List.of());
        final double[] b = m.background(t.power, t.slope);
        final double[] c = new double[mu.length];
        for (int i = 0; i < mu.length; i++) {
            c[i] = rng.poisson(mu[i] + t.background * b[i]);
        }
        return new Data("toy", edges, c, "a toy from the atlas");
    }

    /**
     * A truth for a toy: each family that reaches the window given decays enough to put `perFamily` events there,
     * the background `background` events, the resolution, scale and misidentification shifted from the atlas's own.
     */
    public static Truth truth(SpectrumAtlas atlas, double[] edges, double perFamily, double background) {
        final Truth t = new Truth();
        t.eps = 1.12 * atlas.options().resolution;
        t.alpha = 4e-4;
        t.kappa = 1.4;
        t.background = background;
        t.power = 1.3;
        t.slope = 2;
        for (Family f : atlas.families()) {
            final double in = sum(SpectrumAtlas.family(f, edges, t.eps, t.alpha, t.kappa));
            if (in > 1e-9) {
                t.yields.put(f.particle.name, perFamily / in);
            }
        }
        return t;
    }
}
