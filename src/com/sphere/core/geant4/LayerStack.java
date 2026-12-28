package com.sphere.core.geant4;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Layers one behind another written on one line, "Si:300um,air:1m,40x(Pb:5mm,scintillator:5mm)": read into the slabs
 * Fate sends particles through, and written as a design that G4editor opens and Geant4 runs. A material is NIST's name,
 * with or without its G4_, or a common one. A layer is called as it was typed, with a number when the same material comes
 * back, so that each keeps its own energy.
 */
public final class LayerStack {

    /** Layers at most, repeats included. */
    private static final int MOST = 5000;

    /** Common names, lower case without spaces, hyphens and underscores, and NIST's for them. */
    private static final Map<String, String> COMMON = new HashMap<>();

    static {
        final String[] names = {"vacuum", "Galactic", "lead", "Pb", "iron", "Fe", "steel", "STAINLESS-STEEL", "copper", "Cu",
            "tungsten", "W", "aluminium", "Al", "aluminum", "Al", "silicon", "Si", "germanium", "Ge", "gold", "Au", "silver",
            "Ag", "tin", "Sn", "titanium", "Ti", "tantalum", "Ta", "uranium", "U", "beryllium", "Be", "carbon", "C",
            "scintillator", "PLASTIC_SC_VINYLTOLUENE", "scint", "PLASTIC_SC_VINYLTOLUENE", "plastic",
            "PLASTIC_SC_VINYLTOLUENE", "pmma", "PLEXIGLASS", "plexiglas", "PLEXIGLASS", "glass", "GLASS_PLATE", "leadglass",
            "GLASS_LEAD", "pyrex", "Pyrex_Glass", "quartz", "SILICON_DIOXIDE", "silica", "SILICON_DIOXIDE", "sio2",
            "SILICON_DIOXIDE", "pwo", "PbWO4", "csi", "CESIUM_IODIDE", "nai", "SODIUM_IODIDE", "baf2", "BARIUM_FLUORIDE",
            "caf2", "CALCIUM_FLUORIDE", "lif", "LITHIUM_FLUORIDE", "cdte", "CADMIUM_TELLURIDE", "gaas", "GALLIUM_ARSENIDE",
            "liquidargon", "lAr", "liquidkrypton", "lKr", "liquidxenon", "lXe", "liquidhydrogen", "lH2", "tissue",
            "TISSUE_SOFT_ICRP", "bone", "BONE_COMPACT_ICRU", "lung", "LUNG_ICRP", "muscle", "MUSCLE_SKELETAL_ICRP",
            "h2o", "WATER"};
        for (int i = 0; i < names.length; i += 2) {
            COMMON.put(names[i], "G4_" + names[i + 1]);
        }
    }

    private final String text;
    private int at;
    private final Map<String, Integer> seen = new HashMap<>();

    private LayerStack(String text) {
        this.text = text;
    }

    /** Whether a word reads as layers rather than as a file: a material, a colon and a thickness. */
    public static boolean looksLike(String word) {
        return !word.matches("(?i).*\\.(gdml|root)")
            && word.matches("(?s)(\\d+\\s*[x*×]\\s*)?\\(*[^\\\\/:()]+:\\s*[0-9.].*");
    }

    /** The layers of a line; an IllegalArgumentException says what is not understood. */
    public static List<Fate.Layer> parse(String text) {
        final LayerStack s = new LayerStack(text.replaceAll("\\s+", " ").strip());
        final List<Fate.Layer> out = s.items();
        if (s.at < s.text.length()) {
            throw new IllegalArgumentException("Not understood in the layers: " + s.text.substring(s.at));
        }
        return out;
    }

    private List<Fate.Layer> items() {
        final List<Fate.Layer> out = new ArrayList<>();
        do {
            skip();
            final int times = repeat();
            final List<Fate.Layer> once;
            if (at < text.length() && text.charAt(at) == '(') {
                at++;
                once = items();
                skip();
                if (at >= text.length() || text.charAt(at) != ')') {
                    throw new IllegalArgumentException("A parenthesis is not closed in the layers " + text + ".");
                }
                at++;
            } else {
                once = List.of(layer());
            }
            if ((long) out.size() + (long) times * once.size() > MOST) {
                throw new IllegalArgumentException(String.format(Locale.ROOT, "More than %,d layers.", MOST));
            }
            for (int i = 0; i < times; i++) {
                out.addAll(once);
            }
            skip();
        } while (at < text.length() && text.charAt(at) == ',' && ++at > 0);
        return out;
    }

    private void skip() {
        while (at < text.length() && text.charAt(at) == ' ') {
            at++;
        }
    }

    /** "40x", "40*" or "40 ×" before a layer or a parenthesis; 1 without it. */
    private int repeat() {
        int i = at;
        while (i < text.length() && Character.isDigit(text.charAt(i))) {
            i++;
        }
        int j = i;
        while (j < text.length() && text.charAt(j) == ' ') {
            j++;
        }
        if (i == at || i - at > 6 || j >= text.length() || "x*×".indexOf(text.charAt(j)) < 0) {
            return 1;
        }
        final int n = Integer.parseInt(text.substring(at, i));
        if (n < 1) {
            throw new IllegalArgumentException("Layers repeated " + n + " times.");
        }
        at = j + 1;
        skip();
        return n;
    }

    /** "Pb:5mm". */
    private Fate.Layer layer() {
        int end = at;
        while (end < text.length() && ",()".indexOf(text.charAt(end)) < 0) {
            end++;
        }
        final String item = text.substring(at, end).strip();
        final int colon = item.indexOf(':');
        if (colon < 1 || colon == item.length() - 1) {
            throw new IllegalArgumentException("A layer is a material and a thickness, Pb:5mm, not "
                + (item.isEmpty() ? "an empty one" : item) + ".");
        }
        at = end;
        final String typed = item.substring(0, colon).strip();
        final Material m = material(typed);
        final double mm;
        try {
            mm = Expr.eval(Inputs.normalize(item.substring(colon + 1).replace('µ', 'u').replace('μ', 'u'),
                Units.Category.LENGTH, "mm"), null);
        } catch (GeometryException | RuntimeException e) {
            throw new IllegalArgumentException("Not a thickness: " + item.substring(colon + 1).strip() + ".");
        }
        if (!(mm > 0) || mm > 1e7) {
            throw new IllegalArgumentException("A thickness between 0 and 10 km, not " + item.substring(colon + 1).strip()
                + ".");
        }
        final int n = seen.merge(typed, 1, Integer::sum);
        return new Fate.Layer(n == 1 ? typed : typed + "_" + n, m, mm);
    }

    /** NIST's material of a name: its own, without its G4_, a common one, or the only one that differs by its case. */
    public static Material material(String word) {
        final NistDB nist = NistDB.get();
        Material m = nist.material(word);
        m = m != null ? m : nist.material("G4_" + word);
        final String plain = word.toLowerCase(Locale.ROOT).replaceAll("[\\s_-]", "");
        m = m != null ? m : nist.material(COMMON.getOrDefault(plain, ""));
        if (m != null) {
            return m;
        }
        final List<String> close = new ArrayList<>();
        for (Material x : nist.materials()) {
            final String name = x.name().substring(3);
            if (name.equalsIgnoreCase(word) || x.name().equalsIgnoreCase(word)) {
                return x;
            }
            if (plain.length() > 1 && name.toLowerCase(Locale.ROOT).replaceAll("[_-]", "").contains(plain)) {
                close.add(name);
            }
        }
        throw new IllegalArgumentException("No material called " + word + (close.isEmpty()
            ? ": NIST's names go without their G4_, as Pb, WATER or PLASTIC_SC_VINYLTOLUENE."
            : ": " + String.join(", ", close.subList(0, Math.min(8, close.size()))) + "?"));
    }

    /** The layers' thickness, mm. */
    public static double depth(List<Fate.Layer> layers) {
        return layers.stream().mapToDouble(Fate.Layer::thickness).sum();
    }

    /** The width they are given as a design unless one is asked, mm: as wide as deep, between 1 and 5 m. */
    public static double width(List<Fate.Layer> layers) {
        return Math.max(1000, Math.min(5000, depth(layers)));
    }

    /**
     * The layers as a design: square plates of this side from z = 0 along z, in a vacuum world just larger, whose back
     * :g4 run shoots from. Layers of one name share a volume.
     */
    public static Geometry geometry(List<Fate.Layer> layers, double side, String particle, double kinetic)
        throws GeometryException {
        final Geometry g = Geometry.blank();
        final Map<String, LogicalVolume> volumes = new HashMap<>();
        double z = 0;
        for (Fate.Layer l : layers) {
            LogicalVolume lv = volumes.get(l.name());
            if (lv == null) {
                final String name = g.uniqueName(l.name().replaceAll("[^A-Za-z0-9_-]", "_"));
                final Solid s = Solids.create("box", g.uniqueName(name + "_s"));
                s.set("x", Units.num(side) + "*mm");
                s.set("y", Units.num(side) + "*mm");
                s.set("z", exact(l.thickness()));
                g.addSolid(s);
                lv = new LogicalVolume(name, s, l.material().name());
                lv.setColor(MaterialColors.colorFor(l.material().name()));
                g.addVolume(lv);
                volumes.put(l.name(), lv);
            }
            g.place(lv, g.world(), g.uniqueName(lv.name() + "_p")).setPosition("0*mm", "0*mm",
                exact(z + l.thickness() / 2));
            z += l.thickness();
        }
        final Solid w = g.world().solid();
        w.set("x", Units.num(1.2 * side) + "*mm");
        w.set("y", Units.num(1.2 * side) + "*mm");
        w.set("z", Units.num(2.4 * z) + "*mm");
        g.world().setMaterial("G4_Galactic");
        g.setTitle(layers.size() + (layers.size() == 1 ? " layer" : " layers") + " from " + layers.get(0).name());
        final Map<String, String> gun = g.settings();
        gun.put("gun.particle", particle);
        gun.put("gun.energy", Units.num(kinetic) + "*MeV");
        gun.remove("gun.position");
        gun.put("gun.direction", "0 0 1");
        g.rebuild();
        return g;
    }

    /** A length to a femtometre: rounded any sooner, a deep stack's thin layers would overlap. */
    private static String exact(double mm) {
        return BigDecimal.valueOf(mm).setScale(12, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString() + "*mm";
    }
}
