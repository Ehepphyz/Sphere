package com.sphere.core.commands.components.sedit;

import com.sphere.core.commands.components.sedit.TexCheck.Fix;
import com.sphere.core.commands.components.sedit.TexCheck.Level;
import com.sphere.core.commands.components.sedit.TexCheck.Problem;
import com.sphere.core.commands.components.sedit.TexModel.Edit;
import com.sphere.core.commands.components.sedit.TexModel.Source;
import com.sphere.core.commands.components.sedit.TexModel.Zone;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The notation of a document: every symbol its formulas use, where the text says what it is ("where σ is the cross
 * section", "the transverse momentum $p_T$", "the mass, denoted $m$", "$m_H \equiv \ldots$"), how many times it is
 * used and how it is written. From it the window shows a symbol under the mouse with its meaning, writes the list of
 * symbols of a thesis in one go, and says what a careful reader would: a symbol written two ways (p_T and
 * p_{\mathrm{T}}), one that is said to mean two things, one the text never explains, ε beside ϵ.
 */
final class TexNotation {

    private TexNotation() {
    }

    /** A place of a file. */
    record Place(Path file, int from, int to) {
    }

    /** One way a symbol is written: its text, how many times, where. */
    static final class Spelling {
        final String tex;
        final List<Place> places = new ArrayList<>();

        Spelling(String tex) {
            this.tex = tex;
        }
    }

    /** A symbol of the document. */
    static final class Symbol {
        final String name;
        int uses, display;
        Place first;
        /** What the text says it is, and where; the other things it is said to be, each with its place. */
        String meaning = "";
        Place said;
        final Map<String, Place> others = new LinkedHashMap<>();
        /** Its ways of being written, by their look: p_T and p_{T} look alike, p_{\mathrm{T}} does not. */
        final Map<String, Spelling> spellings = new LinkedHashMap<>();
        /** Written by a command of the document, \pT: how many times, and the look of what it writes. */
        int commands;
        String command = "", commandLook = "";

        Symbol(String name) {
            this.name = name;
        }

        /** The LaTeX it is written in most often, for drawing it and for the list of symbols. */
        String tex() {
            Spelling best = null;
            for (Spelling s : spellings.values()) {
                if (best == null || s.places.size() > best.places.size()) {
                    best = s;
                }
            }
            if (commands > (best == null ? 0 : best.places.size())) {
                return command;
            }
            return best == null ? command : best.tex;
        }

        /** Where to go for it: where it is said what it is, else where it is first used. */
        Place where() {
            return said != null ? said : first;
        }
    }

    private static final Map<TexModel, Map<String, Symbol>> READ = Collections.synchronizedMap(new WeakHashMap<>());

    /** The symbols of a document, in the order they first appear. */
    static Map<String, Symbol> of(TexModel m) {
        Map<String, Symbol> r = READ.get(m);
        if (r == null) {
            r = read(m);
            READ.put(m, r);
        }
        return r;
    }

    /** The symbol written at a place of a formula, or null. */
    static Symbol at(TexModel m, Path file, int offset) {
        final Zone z = m.zoneAt(file, offset);
        final Source s = z == null ? null : m.source(file);
        if (s == null || z.to() > s.text.length()) {
            return null;
        }
        for (TexAlgebra.Named n : TexAlgebra.names(m, s, z.from(), z.to())) {
            if (n.from() <= offset && offset <= n.to()) {
                return of(m).get(n.name());
            }
        }
        return null;
    }

    private static Map<String, Symbol> read(TexModel m) {
        final Map<String, Symbol> all = new LinkedHashMap<>();
        int count = 0;
        for (Zone z : m.zones) {
            final Source s = m.source(z.file());
            if (++count > 8000 || s == null || z.to() <= z.from() || z.to() > s.text.length() || z.to() - z.from() > 20_000) {
                continue;
            }
            final List<TexAlgebra.Named> names = TexAlgebra.names(m, s, z.from(), z.to());
            for (TexAlgebra.Named n : names) {
                final Symbol y = all.computeIfAbsent(n.name(), Symbol::new);
                y.uses++;
                y.display += z.display() ? 1 : 0;
                if (y.first == null) {
                    y.first = new Place(z.file(), n.from(), n.to());
                }
                final String tex = s.text.substring(n.from(), n.to()).strip();
                if (n.macro()) {
                    y.commands++;
                    y.command = tex;
                    final TexMath.Macro mac = m.macros.get(tex.substring(1).replaceAll("[^A-Za-z].*", ""));
                    if (mac != null && mac.args() == 0) {
                        y.commandLook = look(mac.body().strip());
                    }
                } else {
                    y.spellings.computeIfAbsent(look(tex), k -> new Spelling(tex)).places.add(new Place(z.file(), n.from(), n.to()));
                }
            }
            // a formula that is one symbol alone: the words around it may say what it is
            final String inside = s.text.substring(z.from(), z.to()).strip();
            if (names.size() == 1 && !z.display() && inside.equals(s.text.substring(names.get(0).from(), names.get(0).to()).strip())) {
                final String said = around(s, z);
                if (said != null) {
                    say(all.get(names.get(0).name()), said, new Place(z.file(), z.start(), z.end()));
                }
            }
            // "the cross section is" before a displayed σ = ...
            if (z.display() && !names.isEmpty()) {
                final String first = s.text.substring(names.get(0).from(), names.get(0).to()).strip();
                if (inside.startsWith(first) && inside.substring(first.length()).stripLeading().matches("(?s)(?:=|\\\\equiv|\\\\simeq|\\\\approx).*")) {
                    final Matcher b = LEADS.matcher(flat(s, Math.max(0, z.start() - 160), z.start()));
                    final String said = b.find() ? clean(b.group(1)) : null;
                    if (said != null) {
                        say(all.get(names.get(0).name()), said, new Place(z.file(), z.start(), z.end()));
                    }
                }
            }
            // m_H \equiv ..., x := ...
            final Matcher d = DEFINED.matcher(inside);
            if (!names.isEmpty() && d.matches() && d.group(1).strip().equals(s.text.substring(names.get(0).from(), names.get(0).to()).strip())) {
                say(all.get(names.get(0).name()), "defined as " + TexModel.shorten(d.group(2).strip(), 40), new Place(z.file(), z.start(), z.end()));
            }
        }
        return all;
    }

    private static void say(Symbol y, String meaning, Place where) {
        if (y.meaning.isEmpty()) {
            y.meaning = meaning;
            y.said = where;
        } else if (!alike(y.meaning, meaning) && y.others.keySet().stream().noneMatch(o -> alike(o, meaning))) {
            y.others.put(meaning, where);
        }
    }

    /** How a symbol looks: braces and spaces aside, \text and \rm as \mathrm. */
    static String look(String tex) {
        return tex.replaceAll("\\\\(?:text|textrm|textup|mathup|rm)\\b", "\\\\mathrm").replaceAll("[{}\\s]", "");
    }

    // ------------------------------------------------------------------
    // What the words around a symbol say of it
    // ------------------------------------------------------------------

    private static final Pattern DEFINED = Pattern.compile("(?s)\\s*([^=]{1,40}?)\\s*(?:\\\\equiv|:=|\\\\coloneqq|\\\\stackrel\\{[^}]*def[^}]*\\}\\{=\\}"
        + "|\\\\overset\\{[^}]*def[^}]*\\}\\{=\\})\\s*(.+)");

    /** $x$ denotes ..., $x$ stands for ...: the verbs that need no article after them. */
    private static final Pattern NAMES = Pattern.compile("(?is)^\\s*(?:\\)\\s*)?(?:,\\s*\\$[^$]{1,60}\\$\\s*)*(?:,?\\s*and\\s+\\$[^$]{1,60}\\$\\s*)?,?\\s*"
        + "(?:which\\s+)?(?:denotes?|denoting|stands? for|represents?|refers? to|corresponds? to|is defined as|are defined as|measures?)\\s+(.{3,200})");
    /** $x$ is the ..., where $a$ and $b$ are the ...: an article after the verb, so that "$x$ is small" is not taken. */
    private static final Pattern IS = Pattern.compile("(?is)^\\s*(?:\\)\\s*)?(?:,\\s*\\$[^$]{1,60}\\$\\s*)*(?:,?\\s*and\\s+\\$[^$]{1,60}\\$\\s*)?,?\\s*"
        + "(?:which\\s+)?(?:is|are|was|were|being|be|gives?)\\s+((?:the|an?|its|their|our)\\s+.{3,200})");
    /** $x$, the ...; $x$ (the ...) */
    private static final Pattern APPOSED = Pattern.compile("(?is)^\\s*(?:,\\s*|\\(\\s*)((?:the|an?)\\s+[^,;:.()$]{3,80})[,;:.)]");
    /** the transverse momentum $p_T$, the mass ($m$) */
    private static final Pattern BEFORE = Pattern.compile("(?is)(?:^|[\\s(])((?:the|its|their|our|an?)\\s+(?:[A-Za-z-]+\\s+){0,4}[A-Za-z-]+)\\s*[(~]?\\s*$");
    /** the mass, denoted $m$; the luminosity, hereafter called $L$ */
    private static final Pattern DENOTED = Pattern.compile("(?is)((?:the|an?)\\s+(?:[A-Za-z-]+\\s+){0,5}[A-Za-z-]+)\\s*,?\\s*(?:hereafter\\s+|henceforth\\s+"
        + "|in the following\\s+|from now on\\s+)?(?:denoted|written|called|labell?ed|noted|symbolized|symbolised)\\s+(?:by\\s+|as\\s+)?[(~]?\\s*$");

    /** The cross section is [σ = ...], the mass reads [m = ...]. */
    private static final Pattern LEADS = Pattern.compile("(?is)(?:^|\\s)((?:the|an?|its|their|our)\\s+(?:[A-Za-z-]+\\s+){0,5}[A-Za-z-]+)\\s+(?:is|reads|"
        + "is given by|is defined as|is defined by|is written|is written as|can be written as|becomes|is then|equals|amounts to)\\s*(?:by\\s*)?:?\\s*$");
    /** ..., and $x$ the trigger efficiency: the verb said once for two symbols. */
    private static final Pattern ELLIPTIC = Pattern.compile("(?is)^\\s*((?:the|an?)\\s+[^,;:.()$]{3,60}?)\\s*[,;:.]");
    private static final Set<String> VERBS = Set.of("is", "are", "was", "were", "has", "have", "be", "been", "becomes", "rises", "falls", "grows", "gives",
        "yields", "shows", "reads", "increases", "decreases", "depends", "remains", "takes", "reaches", "drops");

    private static final Set<String> SMALL = Set.of("of", "to", "in", "for", "at", "by", "with", "from", "on", "and", "or", "as", "than", "is", "are", "be",
        "that", "which", "where", "this", "these", "into", "over", "under", "between", "per", "via", "if", "when", "then");

    /** What the words around a formula of one symbol say it is, or null. */
    private static String around(Source s, Zone z) {
        final int a = Math.max(0, z.start() - 160), b = Math.min(s.text.length(), z.end() + 240);
        final String before = flat(s, a, z.start()), after = flat(s, z.end(), b);
        Matcher m = NAMES.matcher(after);
        if (m.find()) {
            return clean(m.group(1));
        }
        m = IS.matcher(after);
        if (m.find()) {
            return clean(m.group(1));
        }
        m = DENOTED.matcher(before);
        if (m.find()) {
            return clean(m.group(1));
        }
        m = APPOSED.matcher(after);
        if (m.find()) {
            return clean(m.group(1));
        }
        m = ELLIPTIC.matcher(after);
        if (before.matches("(?is).*\\band\\s*") && m.find() && java.util.Arrays.stream(m.group(1).toLowerCase(Locale.ROOT).split("\\s+")).noneMatch(
            VERBS::contains)) {
            return clean(m.group(1));
        }
        m = BEFORE.matcher(before);
        if (m.find()) {
            final String[] w = m.group(1).strip().split("\\s+");
            if (w.length >= 2 && !SMALL.contains(w[w.length - 1].toLowerCase(Locale.ROOT))) {
                return clean(m.group(1));
            }
        }
        return null;
    }

    /** The text between two places with its comments taken out, on one line. */
    private static String flat(Source s, int from, int to) {
        final StringBuilder b = new StringBuilder();
        for (int k = from; k < to; k++) {
            if (k < s.mode.length && s.mode[k] == TexModel.COMMENT) {
                continue;
            }
            final char c = s.text.charAt(k);
            b.append(c == '\n' || c == '\t' ? ' ' : c);
        }
        return b.toString();
    }

    /** A meaning in a few plain words: its clause only, its commands taken away, without its article. */
    static String clean(String phrase) {
        String p = phrase;
        for (String end : new String[] {". ", ".\n", "; ", ";", ": ", "$", "\\cite", "\\ref", "\\eqref", "\\label", "\\footnote", " (", ", where", ", which",
            ", and ", ", with", ", see", ", as ", "\\\\", "\\]", "\\["}) {
            final int k = p.indexOf(end);
            if (k >= 0) {
                p = p.substring(0, k);
            }
        }
        p = p.replaceAll("\\\\(?:emph|textit|textbf|text|mbox|textrm|textsc)\\{([^{}]*)\\}", "$1");
        p = p.replaceAll("\\\\[A-Za-z]+\\*?", " ").replace("~", " ").replaceAll("[{}]", "").replaceAll("\\s+", " ").strip();
        p = p.replaceAll("[,.)\\s]+$", "").replaceFirst("(?i)^(?:the|an?|its|their|our)\\s+", "");
        // "the cross section and" before the next symbol: the clause ends with its last word that says something
        final String[] w = p.split(" ");
        int n = w.length;
        while (n > 0 && SMALL.contains(w[n - 1].toLowerCase(Locale.ROOT))) {
            n--;
        }
        p = n > 9 ? String.join(" ", java.util.Arrays.copyOf(w, 9)) + "…" : String.join(" ", java.util.Arrays.copyOf(w, n));
        return p.length() < 3 || Character.isDigit(p.charAt(0)) ? null : p;
    }

    /** Two meanings that are one: the same words, or the one in the other. */
    private static boolean alike(String a, String b) {
        final Set<String> x = words(a), y = words(b);
        if (x.isEmpty() || y.isEmpty() || x.containsAll(y) || y.containsAll(x)) {
            return true;
        }
        final Set<String> both = new HashSet<>(x);
        both.retainAll(y);
        final Set<String> any = new HashSet<>(x);
        any.addAll(y);
        return both.size() * 3 >= any.size();
    }

    private static Set<String> words(String s) {
        final Set<String> out = new HashSet<>();
        for (String w : s.toLowerCase(Locale.ROOT).split("[^\\p{L}\\d]+")) {
            if (w.length() > 2 && !SMALL.contains(w) && !w.equals("the")) {
                out.add(w.endsWith("s") && w.length() > 3 ? w.substring(0, w.length() - 1) : w);
            }
        }
        return out;
    }

    // ------------------------------------------------------------------
    // What a careful reader would say
    // ------------------------------------------------------------------

    /** Constants every reader knows: they need no words. */
    private static final Set<String> KNOWN = Set.of("ℏ", "k_B", "ϵ_0", "ε_0", "μ_0", "N_A", "G_F", "G_N", "m_e", "m_p", "m_n", "c_0", "α_em");

    /** The Greek letters that have two shapes. */
    private static final String[][] TWINS = {{"ϵ", "ε", "epsilon", "varepsilon"}, {"ϕ", "φ", "phi", "varphi"}, {"θ", "ϑ", "theta", "vartheta"},
        {"ρ", "ϱ", "rho", "varrho"}};

    static void check(TexModel m, List<Problem> out) {
        final Map<String, Symbol> all = of(m);
        int explained = 0;
        for (Symbol y : all.values()) {
            explained += y.meaning.isEmpty() ? 0 : 1;
        }
        int unsaid = 0;
        for (Symbol y : all.values()) {
            spellings(m, y, out);
            if (!y.others.isEmpty() && y.said != null) {
                final Map.Entry<String, Place> o = y.others.entrySet().iterator().next();
                out.add(new Problem("meaning", Level.ADVICE, o.getValue().file(), o.getValue().from(), o.getValue().to(), y.name + " is said to be "
                    + y.meaning + " (line " + line(m, y.said) + ") and " + o.getKey() + " here: one symbol for two things confuses the reader.",
                    List.of()));
            }
            // only in a text that says what its symbols are: there, one left unsaid is an oversight
            if (y.meaning.isEmpty() && explained >= 3 && unsaid < 8 && y.uses >= 2 && y.display >= 1 && worth(y.name)) {
                unsaid++;
                out.add(new Problem("unsaid", Level.ADVICE, y.first.file(), y.first.from(), y.first.to(), y.name + " is used " + y.uses
                    + " times, and the text never says what it is: a few words after its first formula (\"where " + y.name + " is the …\") are enough.",
                    List.of()));
            }
        }
        twins(m, all, out);
    }

    /**
     * A symbol for the list and the page: one the text explains, or one worth explaining that is not p_T with an index
     * more (p_{T,1}) when p_T is there; x, f, n alone are letters of the moment.
     */
    static boolean listed(Symbol y, Map<String, Symbol> all) {
        if (!y.meaning.isEmpty()) {
            return true;
        }
        if (y.uses < 1 || !worth(y.name)) {
            return false;
        }
        return !(y.name.contains(",") && all.containsKey(y.name.substring(0, y.name.lastIndexOf(','))));
    }

    /** A symbol worth a word: written with an index, a mark or a Greek letter, and not a constant or an abbreviation. */
    private static boolean worth(String name) {
        if (KNOWN.contains(name) || name.matches("[A-Z]{2,}.*") || name.matches("[a-zA-Z]")) {
            return false;
        }
        return name.length() > 1 || !Character.isLetter(name.charAt(0)) || name.charAt(0) > 'z';
    }

    /**
     * p_T here, p_{\mathrm{T}} there: the way written most often everywhere. When the document has a command of its own
     * for the symbol (\pT), that command is the way: what does not look like what it writes is written with it.
     */
    private static void spellings(TexModel m, Symbol y, List<Problem> out) {
        if (y.commands > 0 && !y.commandLook.isEmpty()) {
            final List<Edit> edits = new ArrayList<>();
            final StringBuilder how = new StringBuilder(y.command + " (" + y.commands + (y.commands == 1 ? " time)" : " times)"));
            Place first = null;
            for (Map.Entry<String, Spelling> e : y.spellings.entrySet()) {
                if (e.getKey().equals(y.commandLook)) {
                    continue;
                }
                how.append(", ").append(e.getValue().tex).append(" (").append(e.getValue().places.size()).append(e.getValue().places.size() == 1 ? " time)"
                    : " times)");
                for (Place p : e.getValue().places) {
                    final Source s = m.source(p.file());
                    final boolean letter = s != null && p.to() < s.text.length() && Character.isLetter(s.text.charAt(p.to()));
                    edits.add(new Edit(p.file(), p.from(), p.to(), y.command + (letter ? " " : "")));
                    first = first == null || p.file().equals(first.file()) && p.from() < first.from() ? p : first;
                }
            }
            if (first != null) {
                out.add(new Problem("spelling", Level.ADVICE, first.file(), first.from(), first.to(), y.name + " has a command of its own, " + y.command
                    + ", and is written otherwise too: " + how + ".", List.of(new Fix("Write " + y.command + " everywhere", edits))));
            }
            return;
        }
        if (y.spellings.size() < 2) {
            return;
        }
        Spelling most = null;
        for (Spelling s : y.spellings.values()) {
            if (most == null || s.places.size() > most.places.size()) {
                most = s;
            }
        }
        final List<Edit> edits = new ArrayList<>();
        final StringBuilder how = new StringBuilder();
        Place first = null;
        for (Spelling s : y.spellings.values()) {
            how.append(how.isEmpty() ? "" : ", ").append(s.tex).append(" ").append(s.places.size() == 1 ? "once" : s.places.size() + " times");
            if (s != most) {
                for (Place p : s.places) {
                    edits.add(new Edit(p.file(), p.from(), p.to(), most.tex));
                    if (first == null || p.file().equals(first.file()) && p.from() < first.from()) {
                        first = p;
                    }
                }
            }
        }
        out.add(new Problem("spelling", Level.ADVICE, first.file(), first.from(), first.to(), y.name + " is written in " + y.spellings.size() + " ways: " + how
            + ". One symbol, one look.", List.of(new Fix("Write " + most.tex + " everywhere", edits))));
    }

    /** ε beside ϵ, φ beside ϕ: one letter written two ways, or two quantities that look too much alike. */
    private static void twins(TexModel m, Map<String, Symbol> all, List<Problem> out) {
        for (String[] t : TWINS) {
            int a = 0, b = 0;
            for (Symbol y : all.values()) {
                a += y.name.startsWith(t[0]) ? y.uses : 0;
                b += y.name.startsWith(t[1]) ? y.uses : 0;
            }
            if (a == 0 || b == 0) {
                continue;
            }
            // the fewer are written as the more
            final String from = a < b ? t[2] : t[3], to = a < b ? t[3] : t[2];
            final Pattern p = Pattern.compile("\\\\" + from + "(?![A-Za-z])");
            final List<Edit> edits = new ArrayList<>();
            for (Zone z : m.zones) {
                final Source s = m.source(z.file());
                if (s == null || z.to() > s.text.length()) {
                    continue;
                }
                final Matcher k = p.matcher(s.text).region(z.from(), z.to());
                while (k.find()) {
                    edits.add(new Edit(z.file(), k.start(), k.end(), "\\" + to));
                }
            }
            if (edits.isEmpty()) {
                continue;
            }
            final Edit e = edits.get(0);
            final Symbol x = all.get(t[0]), y = all.get(t[1]);
            if (x != null && y != null && !x.meaning.isEmpty() && !y.meaning.isEmpty() && !words(x.meaning).containsAll(words(y.meaning))
                && !words(y.meaning).containsAll(words(x.meaning))) {
                // two quantities, each explained: they are kept, but a reader takes the one for the other
                out.add(new Problem("letters", Level.ADVICE, e.file(), e.from(), e.to(), t[0] + " is " + x.meaning + " and " + t[1] + " " + y.meaning
                    + ": two shapes of one letter are read as one; another letter would keep them apart.", List.of()));
                continue;
            }
            out.add(new Problem("letters", Level.ADVICE, e.file(), e.from(), e.to(), t[0] + " and " + t[1] + " are both used (" + a + " and " + b
                + " times): one letter written two ways, or two quantities that look too much alike?", List.of(new Fix("Write \\" + to + " everywhere",
                edits))));
        }
    }

    static int line(TexModel m, Place p) {
        final Source s = p == null ? null : m.source(p.file());
        return s == null ? 0 : s.line(Math.min(p.from(), s.text.length())) + 1;
    }

    // ------------------------------------------------------------------
    // The list of symbols
    // ------------------------------------------------------------------

    /** The letter a symbol is sorted by: \mathcal{L} by L, ϵ as ε, Δη by Δ. */
    private static String key(Symbol y) {
        String n = y.name.replaceAll("^[a-z]+\\((.*?)\\)", "$1");
        n = n.replace('ϵ', 'ε').replace('ϕ', 'φ').replace('ϑ', 'θ').replace('ϱ', 'ρ').replace('ς', 'σ');
        return n.isEmpty() ? " " : n;
    }

    /** Latin letters first, then Greek, each in the order of its alphabet; then the rest. */
    static final Comparator<Symbol> ORDER = Comparator.comparingInt((Symbol y) -> {
        final char c = key(y).charAt(0);
        return c < 128 && Character.isLetter(c) ? 0 : c >= 'Α' && c <= 'ω' || "ℓ".indexOf(c) >= 0 ? 1 : 2;
    }).thenComparing(y -> key(y).toLowerCase(Locale.ROOT)).thenComparing(y -> y.name);

    /** The list of the document's symbols with their meanings, in LaTeX or Markdown; # where a meaning is to be written. */
    static String list(TexModel m, boolean markdown) {
        final Map<String, Symbol> every = of(m);
        final List<Symbol> all = new ArrayList<>(every.values());
        all.removeIf(y -> !listed(y, every));
        all.sort(ORDER);
        final StringBuilder b = new StringBuilder();
        if (markdown) {
            b.append("## List of symbols\n\n| Symbol | Meaning |\n|:--|:--|\n");
            for (Symbol y : all) {
                b.append("| $").append(y.tex()).append("$ | ").append(y.meaning.isEmpty() ? "#" : y.meaning.replace("#", "")).append(" |\n");
            }
        } else {
            b.append("\\section*{List of symbols}\n\\begin{tabular}{@{}ll@{}}\n");
            for (Symbol y : all) {
                // plain() writes a # that is meant as \#, which insert() keeps; a lone # is a place to fill
                b.append("  $").append(y.tex()).append("$ & ").append(y.meaning.isEmpty() ? "#" : SeditDoc.plain(y.meaning)).append(" \\\\\n");
            }
            b.append("\\end{tabular}");
        }
        return b.toString();
    }
}
