package com.sphere.core.hepstats;

import com.sphere.core.hepstats.Catalog.Entry;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.TreeSet;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;

/**
 * What Hepstats shows in each place of Sphere, and the parameters chosen for each entry, kept in
 * config/hepstats.properties: one list per place (plots, trees, SNN, charts, code), each one the user's to change.
 */
public final class HepstatsSettings {

    private HepstatsSettings() {
        throw new UnsupportedOperationException("Utility class cannot be instantiated.");
    }

    /** The places of Sphere, each with its own list. */
    public enum Context {
        PLOT("plot", "Plots and canvases", "The histograms, graphs and curves of the ROOT viewer, its canvases, RootLab and the pipeline"),
        TREE("tree", "Branches of trees", "The values of a branch of a tree"),
        SNN("snn", "SNN", "The values flowing through an SNN arrow, and a card's"),
        CHART("chart", "Charts and diagrams", "The series of Sphere's other charts: metrics, analyses, diagrams"),
        CODE("code", "Code", "What ':scode hepstats' and the Code menus write when no entry is named");

        public final String key;
        public final String title;
        public final String help;

        Context(String key, String title, String help) {
            this.key = key;
            this.title = title;
            this.help = help;
        }

        @Override
        public String toString() {
            return title;
        }

        public static Context of(String word) {
            for (Context c : values()) {
                if (c.key.equalsIgnoreCase(word) || c.name().equalsIgnoreCase(word)) {
                    return c;
                }
            }
            return null;
        }
    }

    private static final Map<Context, List<String>> DEFAULTS = Map.of(
        Context.PLOT, List.of("hist_mean", "hist_std", "hist_integral", "hist_median", "hist_fwhm", "hist_sigma_eff",
            "poisson_interval", "z_poisson", "efficiency", "chi2_two_hist", "mean", "std", "median",
            "weighted_average", "polyfit", "correlation", "derivative", "second_derivative", "gradient", "hessian"),
        Context.TREE, List.of("mean", "std", "rms", "median", "quantile_interval", "sigma_eff", "skewness", "kurtosis",
            "iqr", "n_eff", "bin_count", "ks_test"),
        Context.SNN, List.of("hist_mean", "hist_std", "hist_median", "hist_mode", "hist_fwhm", "hist_sigma_eff",
            "hist_quantile", "hist_integral", "mean", "std", "median", "skewness", "kurtosis", "sigma_eff"),
        Context.CHART, List.of("mean", "std", "median", "weighted_average", "polyfit", "correlation", "spearman",
            "runs_test", "hist_mean", "hist_std"),
        Context.CODE, List.of("mean", "std", "median", "quantile_interval", "hist_mean", "bin_errors", "poisson_interval",
            "feldman_cousins", "upper_limit", "z_asimov", "efficiency", "weighted_average", "quadrature", "chi2_test",
            "ks_test", "polyfit", "derivative", "hessian", "propagate", "nll_fit"));

    private static Properties props;
    private static final List<Runnable> LISTENERS = new CopyOnWriteArrayList<>();

    static Path file() {
        return Path.of("config", "hepstats.properties").toAbsolutePath().normalize();
    }

    private static Properties props() {
        if (props == null) {
            props = new Properties();
            final Path f = file();
            if (Files.isRegularFile(f)) {
                try (Reader in = Files.newBufferedReader(f, StandardCharsets.UTF_8)) {
                    props.load(in);
                } catch (IOException | IllegalArgumentException unreadable) {
                    props.clear();
                }
            }
        }
        return props;
    }

    private static void save() {
        final Path f = file();
        try {
            Files.createDirectories(f.getParent());
            final StringBuilder sb = new StringBuilder("# Hepstats: what each place of Sphere shows, and the parameters chosen\n");
            for (String k : new TreeSet<>(props().stringPropertyNames())) {
                sb.append(escape(k)).append('=').append(escape(props().getProperty(k))).append('\n');
            }
            try (Writer out = Files.newBufferedWriter(f, StandardCharsets.UTF_8)) {
                out.write(sb.toString());
            }
        } catch (IOException e) {
            com.sphere.utils.AppLogger.warn("Hepstats: " + f + " could not be written: " + e.getMessage());
        }
        for (Runnable r : LISTENERS) {
            r.run();
        }
    }

    private static String escape(String s) {
        final StringBuilder sb = new StringBuilder();
        for (char c : s.toCharArray()) {
            switch (c) {
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '=', ':', '#', '!' -> sb.append('\\').append(c);
                default -> sb.append(c);
            }
        }
        return sb.toString();
    }

    /** Called whenever a list or a parameter changes, so that what is shown follows. */
    public static void addListener(Runnable r) {
        LISTENERS.add(r);
    }

    public static void removeListener(Runnable r) {
        LISTENERS.remove(r);
    }

    // ---- the lists -----------------------------------------------------------------------------------------------------

    /**
     * The ids a place shows, in order. What is kept is either what the user changed in Sphere's choice
     * ("+hist_mode,-ks_test"), so that an entry Sphere's choice gains later is shown too, or a list of their own
     * ("mean,std"), which stays as it is.
     */
    public static synchronized List<String> ids(Context c) {
        final List<String> out = own(c) ? new ArrayList<>() : new ArrayList<>(DEFAULTS.get(c));
        for (String w : props().getProperty("select." + c.key, "").split("[,\\s]+")) {
            final boolean less = w.startsWith("-");
            final Entry e = Catalog.get(less || w.startsWith("+") ? w.substring(1) : w);
            if (e != null && less) {
                out.remove(e.id);
            } else if (e != null && !out.contains(e.id)) {
                out.add(e.id);
            }
        }
        return out;
    }

    /** Whether a place shows a list of the user's own, not Sphere's choice with or without changes. */
    private static boolean own(Context c) {
        final String v = props().getProperty("select." + c.key);
        return v != null && !v.startsWith("+") && !v.startsWith("-");
    }

    /** The entries a place shows, in order. */
    public static List<Entry> selected(Context c) {
        final List<Entry> out = new ArrayList<>();
        for (String id : ids(c)) {
            out.add(Catalog.get(id));
        }
        return out;
    }

    public static boolean isSelected(Context c, String id) {
        return ids(c).contains(id);
    }

    /** Shows these entries in a place and no other, now and later. */
    public static synchronized void select(Context c, List<String> ids) {
        props().setProperty("select." + c.key, String.join(",", ids));
        save();
    }

    /** Shows entries in a place, or leaves them out; the rest of its list stays. */
    public static synchronized void change(Context c, List<Entry> entries, boolean shown) {
        final List<String> ids = ids(c);
        for (Entry e : entries) {
            if (!shown) {
                ids.remove(e.id);
            } else if (!ids.contains(e.id)) {
                ids.add(e.id);
            }
        }
        final List<String> changes = new ArrayList<>();
        for (String id : ids) {
            if (!DEFAULTS.get(c).contains(id)) {
                changes.add("+" + id);
            }
        }
        for (String id : DEFAULTS.get(c)) {
            if (!ids.contains(id)) {
                changes.add("-" + id);
            }
        }
        if (changes.isEmpty()) {
            reset(c);
        } else {
            select(c, own(c) || ids.isEmpty() ? ids : changes);
        }
    }

    /** Back to what Sphere shows by default. */
    public static synchronized void reset(Context c) {
        props().remove("select." + c.key);
        save();
    }

    public static List<String> defaults(Context c) {
        return DEFAULTS.get(c);
    }

    // ---- the parameters ------------------------------------------------------------------------------------------------

    /** The parameters chosen for an entry (those left at their defaults are absent). */
    public static synchronized Map<String, String> params(Entry e) {
        final Map<String, String> out = new LinkedHashMap<>();
        for (Catalog.Param p : e.params()) {
            final String v = props().getProperty("param." + e.id + "." + p.name);
            if (v != null) {
                out.put(p.name, v);
            }
        }
        return out;
    }

    /** Chooses a parameter's value; null or the default goes back to the default. */
    public static synchronized void setParam(Entry e, String name, String value) {
        final Catalog.Param p = e.param(name);
        if (p == null) {
            throw new IllegalArgumentException(e.id + " has no parameter " + name);
        }
        final String key = "param." + e.id + "." + name;
        if (value == null || value.trim().equals(p.value)) {
            props().remove(key);
        } else {
            props().setProperty(key, value.trim());
        }
        save();
    }

    /** The parameters chosen, entry by entry, as the code and the lists read them. */
    public static Function<Entry, Map<String, String>> given() {
        return HepstatsSettings::params;
    }

    // ---- the card under the mouse --------------------------------------------------------------------------------------

    /** Whether the card follows the mouse over plots and arrows (it does unless turned off). */
    public static synchronized boolean lens() {
        return !"off".equals(props().getProperty("lens"));
    }

    public static synchronized void setLens(boolean on) {
        if (on) {
            props().remove("lens");
        } else {
            props().setProperty("lens", "off");
        }
        save();
    }
}
