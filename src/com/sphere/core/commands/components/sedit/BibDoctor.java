package com.sphere.core.commands.components.sedit;

import com.sphere.core.commands.components.sedit.TexCheck.Fix;
import com.sphere.core.commands.components.sedit.TexCheck.Level;
import com.sphere.core.commands.components.sedit.TexCheck.Problem;
import com.sphere.core.commands.components.sedit.TexModel.Edit;
import com.sphere.core.commands.components.sedit.TexModel.Entry;
import com.sphere.core.commands.components.sedit.TexModel.Source;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The doctor of the references. As one writes, it reads the files of references the way a careful editor does: one paper
 * under two keys (listed twice in the bibliography), a title or a year missing, the capitals a style lowers (LHC printed
 * lhc), articles without the DOI the others have, papers cited from arXiv long ago. When asked, it asks INSPIRE what it
 * knows of the papers cited: where those only on arXiv were published since, and their DOI; each answer is a remedy
 * that writes the fields into the file, the key and the rest left as they were.
 */
final class BibDoctor {

    private BibDoctor() {
    }

    /** What INSPIRE said of the papers asked about, by "arxiv:1207.7214" and "doi:10.1016/...". */
    private static final Map<String, Map<String, String>> KNOWN = new ConcurrentHashMap<>();

    // ------------------------------------------------------------------
    // As one writes
    // ------------------------------------------------------------------

    static void check(TexModel m, List<Problem> out) {
        final List<Entry> all = new ArrayList<>();
        for (Entry e : m.entries.values()) {
            final Source s = m.source(e.file());
            if (s != null && String.valueOf(e.file().getFileName()).toLowerCase(Locale.ROOT).endsWith(".bib") && e.at() < s.text.length()) {
                all.add(e);
            }
        }
        if (all.isEmpty()) {
            return;
        }
        twice(m, all, out);
        final String style = style(m);
        int articles = 0, dois = 0;
        for (Entry e : all) {
            if (e.type().equals("article") && !e.get("journal").isEmpty()) {
                articles++;
                dois += e.get("doi").isEmpty() ? 0 : 1;
            }
        }
        // a DOI missing is said only in a file whose articles mostly have theirs
        final boolean habit = articles >= 3 && dois * 10 >= articles * 6;
        final int year = java.time.Year.now().getValue();
        for (Entry e : all) {
            final Source s = m.source(e.file());
            final int[] key = key(s.text, e);
            fields(e, key, s, out);
            if (LOWERS.contains(style)) {
                capitals(e, s, style, out);
            }
            final String arxiv = arxiv(e.fields());
            final Map<String, String> known = arxiv != null ? KNOWN.get("arxiv:" + arxiv) : doi(e.fields()) != null ? KNOWN.get("doi:" + doi(e.fields())) : null;
            if (known != null && published(e, key, s, known, out)) {
                continue;
            }
            if (habit && e.type().equals("article") && !e.get("journal").isEmpty() && e.get("doi").isEmpty()) {
                out.add(new Problem("bibdoi", Level.ADVICE, e.file(), key[0], key[1], e.key() + " has no DOI, where the other articles have one: the"
                    + " reader cannot reach it in one click. Review, Check references asks INSPIRE for it.", List.of()));
            }
            final int y = number(e.get("year"));
            if (arxiv != null && e.get("journal").isEmpty() && y > 0 && y <= year - 2) {
                out.add(new Problem("bibold", Level.ADVICE, e.file(), key[0], key[1], e.key() + " is cited from arXiv, where it stands since " + y
                    + ": it may have been published since. Review, Check references asks INSPIRE.", List.of()));
            }
        }
    }

    /** The place of an entry's key in its file. */
    private static int[] key(String t, Entry e) {
        final int k = t.indexOf(e.key(), e.at());
        return k < 0 ? new int[] {e.at(), Math.min(t.length(), e.at() + 1)} : new int[] {k, k + e.key().length()};
    }

    private static int number(String s) {
        final Matcher m = Pattern.compile("\\d{4}").matcher(s);
        return m.find() ? Integer.parseInt(m.group()) : -1;
    }

    // ------------------------------------------------------------------
    // One paper, two keys
    // ------------------------------------------------------------------

    private static void twice(TexModel m, List<Entry> all, List<Problem> out) {
        final Map<String, Entry> seen = new HashMap<>();
        final Map<String, Integer> cited = new HashMap<>();
        for (TexModel.Ref r : m.cites) {
            cited.merge(r.name(), 1, Integer::sum);
        }
        for (Entry e : all) {
            for (String id : ids(e)) {
                final Entry first = seen.putIfAbsent(id, e);
                if (first == null || first.key().equals(e.key())) {
                    continue;
                }
                // the key kept is the one cited most, else the first written
                final Entry keep = cited.getOrDefault(e.key(), 0) > cited.getOrDefault(first.key(), 0) ? e : first, drop = keep == e ? first : e;
                final Source s = m.source(drop.file());
                final List<Edit> edits = new ArrayList<>();
                for (TexModel.Ref r : m.cites) {
                    if (r.name().equals(drop.key())) {
                        edits.add(new Edit(r.file(), r.from(), r.to(), keep.key()));
                    }
                }
                final int[] range = entry(s.text, drop.at());
                if (range != null) {
                    edits.add(new Edit(drop.file(), range[0], range[1], ""));
                }
                final int[] k = key(s.text, drop);
                out.add(new Problem("bibtwice", Level.WARNING, drop.file(), k[0], k[1], keep.key() + " and " + drop.key() + " are one paper (" + said(id)
                    + "): cited both ways, it is listed twice in the bibliography.", List.of(new Fix("Cite it as " + keep.key() + " everywhere", edits))));
                break;
            }
        }
    }

    /** What makes a paper itself: its DOI, its arXiv number, its title and year. */
    private static List<String> ids(Entry e) {
        final List<String> out = new ArrayList<>();
        final String d = doi(e.fields()), a = arxiv(e.fields());
        if (d != null) {
            out.add("doi:" + d);
        }
        if (a != null) {
            out.add("arxiv:" + a);
        }
        final String title = TexModel.clean(e.get("title")).toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\d]+", "");
        if (title.length() >= 24) {
            out.add("title:" + title + ":" + e.get("year"));
        }
        return out;
    }

    private static String said(String id) {
        return id.startsWith("doi:") ? "the same DOI" : id.startsWith("arxiv:") ? "the same arXiv number" : "the same title and year";
    }

    static String doi(Map<String, String> f) {
        final String d = f.getOrDefault("doi", "").strip().replaceFirst("(?i)^(?:https?://(?:dx\\.)?doi\\.org/|doi:\\s*)", "");
        return d.matches("10\\.\\S+") ? d.toLowerCase(Locale.ROOT) : null;
    }

    static String arxiv(Map<String, String> f) {
        String a = f.getOrDefault("eprint", "").strip().replaceFirst("(?i)^arxiv:\\s*", "").replaceFirst("v\\d+$", "");
        if (a.isEmpty()) {
            final Matcher m = Pattern.compile("(?i)arxiv[:\\s]*(\\d{4}\\.\\d{4,5}|[a-z-]+/\\d{7})").matcher(f.getOrDefault("journal", "") + " " + f.getOrDefault(
                "note", ""));
            a = m.find() ? m.group(1) : "";
        }
        return a.matches("\\d{4}\\.\\d{4,5}|[a-z-]+(?:\\.[A-Z]{2})?/\\d{7}") ? a : null;
    }

    /** The whole of an entry in its file, with the line it ends: from its @ to after its last brace. */
    private static int[] entry(String t, int at) {
        final int open = t.indexOf('{', at), open2 = t.indexOf('(', at);
        final int o = open < 0 ? open2 : open2 < 0 ? open : Math.min(open, open2);
        if (o < 0) {
            return null;
        }
        int depth = 0, k = o;
        final char a = t.charAt(o), b = a == '{' ? '}' : ')';
        for (; k < t.length(); k++) {
            final char c = t.charAt(k);
            if (c == '\\') {
                k++;
            } else if (c == '{' || c == a) {
                depth++;
            } else if ((c == '}' || c == b) && --depth == 0) {
                break;
            }
        }
        if (k >= t.length()) {
            return null;
        }
        int end = k + 1;
        while (end < t.length() && (t.charAt(end) == ' ' || t.charAt(end) == '\t')) {
            end++;
        }
        if (end < t.length() && t.charAt(end) == '\r') {
            end++;
        }
        if (end < t.length() && t.charAt(end) == '\n') {
            end++;
        }
        return new int[] {at, end, o, k};
    }

    // ------------------------------------------------------------------
    // What an entry lacks
    // ------------------------------------------------------------------

    private static void fields(Entry e, int[] key, Source s, List<Problem> out) {
        final List<String> missing = new ArrayList<>();
        if (e.get("title").isEmpty() && !e.type().equals("misc")) {
            missing.add("title");
        }
        if (e.get("author").isEmpty() && e.get("collaboration").isEmpty() && e.get("editor").isEmpty() && e.get("organization").isEmpty()) {
            missing.add("author");
        }
        if (e.get("year").isEmpty() && e.get("date").isEmpty()) {
            missing.add("year");
        }
        if (e.type().equals("article") && e.get("journal").isEmpty() && e.get("journaltitle").isEmpty() && arxiv(e.fields()) == null) {
            missing.add("journal");
        }
        if (!missing.isEmpty()) {
            out.add(new Problem("bibfields", Level.ADVICE, e.file(), key[0], key[1], e.key() + " has no " + String.join(", ", missing)
                + ": the bibliography prints it without " + (missing.size() == 1 ? "it." : "them."), List.of()));
        }
    }

    // ------------------------------------------------------------------
    // Capitals a style lowers
    // ------------------------------------------------------------------

    /** The styles of BibTeX that write titles in lower case but for their first letter. */
    private static final Set<String> LOWERS = Set.of("plain", "unsrt", "alpha", "abbrv", "ieeetr", "plainnat", "unsrtnat", "abbrvnat", "acm", "siam",
        "apalike", "plainurl", "unsrturl", "alphaurl", "abbrvurl");

    /** Names a title keeps with a capital. */
    private static final Set<String> PROPER = Set.of("Higgs", "Feynman", "Dirac", "Yukawa", "Lorentz", "Planck", "Fermi", "Bose", "Einstein", "Majorana",
        "Weinberg", "Cabibbo", "Kobayashi", "Maskawa", "Breit", "Wigner", "Gaussian", "Poisson", "Bayesian", "Neyman", "Pearson", "Wilks", "Lagrangian",
        "Hamiltonian", "Jacobian", "Hermitian", "Abelian", "Schwarzschild", "Minkowski", "Riemann", "Euclidean", "Monte", "Carlo", "Drell", "Yan",
        "Mellin", "Wilson", "Lund", "Pythia", "Herwig", "Sherpa", "Geant", "Cherenkov", "Coulomb", "Compton", "Thomson", "Rutherford", "Bethe",
        "Bloch", "Mott", "Bhabha", "Moller", "Møller", "Glauber", "Regge", "Pomeron", "Sudakov", "Altarelli", "Parisi", "Dokshitzer", "Gribov", "Lipatov",
        "Balitsky", "Fadin", "Kuraev", "Kaluza", "Klein", "Randall", "Sundrum", "Kerr", "Newton", "Maxwell", "Boltzmann", "Schrödinger", "Heisenberg",
        "Pauli", "Wick", "Noether", "Goldstone", "Nambu", "Jona", "Lasinio", "Peccei", "Quinn", "Hubble", "Friedmann");

    private static final Pattern WORD = Pattern.compile("[A-Za-zÀ-ÿ][A-Za-zÀ-ÿ0-9]*(?:-[A-Za-zÀ-ÿ0-9]+)*");

    private static void capitals(Entry e, Source s, String style, List<Problem> out) {
        final int[] v = value(s.text, e.at(), "title");
        if (v == null) {
            return;
        }
        final String t = s.text.substring(v[0], v[1]);
        final List<Edit> edits = new ArrayList<>();
        final List<String> words = new ArrayList<>();
        int depth = 0, first = -1;
        for (int k = 0; k < t.length(); k++) {
            final char c = t.charAt(k);
            if (c == '\\') {
                // a command and its name: \textit, \LaTeX
                k++;
                while (k + 1 < t.length() && Character.isLetter(t.charAt(k + 1))) {
                    k++;
                }
            } else if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth = Math.max(0, depth - 1);
            } else if (c == '$') {
                final int e2 = t.indexOf('$', k + 1);
                k = e2 < 0 ? t.length() : e2;
            } else if (depth == 0 && Character.isLetter(c)) {
                final Matcher m = WORD.matcher(t).region(k, t.length());
                if (m.lookingAt()) {
                    final String w = m.group();
                    first = first < 0 ? k : first;
                    final long upper = w.chars().filter(Character::isUpperCase).count();
                    final boolean acronym = upper >= 2 || upper == 1 && !Character.isUpperCase(w.charAt(0)), letter = w.length() == 1 && Character.isUpperCase(
                        w.charAt(0)) && !w.equals("A") && !w.equals("I");
                    // the first word keeps its capital: sentence case; Drell-Yan is two names
                    if (acronym || letter || k != first && java.util.Arrays.stream(w.split("-")).anyMatch(PROPER::contains)) {
                        edits.add(new Edit(e.file(), v[0] + k, v[0] + k + w.length(), "{" + w + "}"));
                        words.add(w);
                    }
                    k += w.length() - 1;
                }
            }
        }
        if (edits.isEmpty()) {
            return;
        }
        final int[] key = key(s.text, e);
        final String list = words.size() > 4 ? String.join(", ", words.subList(0, 4)) + "…" : String.join(", ", words);
        out.add(new Problem("bibcaps", Level.ADVICE, e.file(), key[0], key[1], "The style " + style + " writes titles in lower case: in " + e.key() + ", "
            + list + " would print as " + list.toLowerCase(Locale.ROOT) + ". In braces they keep their capitals.", List.of(new Fix("Write "
            + (words.size() == 1 ? "{" + words.get(0) + "}" : "them in braces"), edits))));
    }

    /** The bibliography style the document asks for, or "". */
    private static String style(TexModel m) {
        for (Source s : m.sources.values()) {
            final Matcher k = Pattern.compile("(?<!%)\\\\bibliographystyle\\s*\\{([^}]+)\\}").matcher(s.text);
            if (k.find()) {
                return k.group(1).strip();
            }
        }
        return "";
    }

    /** Where a field's value stands in an entry: inside its braces or quotes. Null when the entry has no such field. */
    private static int[] value(String t, int at, String field) {
        final int[] r = entry(t, at);
        if (r == null) {
            return null;
        }
        final Matcher m = Pattern.compile("(?i)[,{(\\s]" + Pattern.quote(field) + "\\s*=\\s*").matcher(t).region(r[2], r[3]);
        while (m.find()) {
            if (depth(t, r[2], m.start()) != 1) {
                continue;
            }
            final int v = m.end();
            final char c = t.charAt(v);
            if (c == '{') {
                final int e = SeditDoc.closing(t, v);
                return e < 0 ? null : new int[] {v + 1, e};
            }
            if (c == '"') {
                final int e = t.indexOf('"', v + 1);
                return e < 0 ? null : new int[] {v + 1, e};
            }
            int e = v;
            while (e < r[3] && t.charAt(e) != ',' && t.charAt(e) != '\n' && t.charAt(e) != '}') {
                e++;
            }
            return new int[] {v, e};
        }
        return null;
    }

    private static int depth(String t, int from, int to) {
        int d = 0;
        for (int k = from; k < to; k++) {
            final char c = t.charAt(k);
            if (c == '\\') {
                k++;
            } else if (c == '{' || c == '(' && k == from) {
                d++;
            } else if (c == '}') {
                d--;
            }
        }
        return d;
    }

    // ------------------------------------------------------------------
    // What INSPIRE knows
    // ------------------------------------------------------------------

    /** An entry INSPIRE knows better: where it was published, its DOI. True when something was said of it. */
    private static boolean published(Entry e, int[] key, Source s, Map<String, String> known, List<Problem> out) {
        final Map<String, String> add = new LinkedHashMap<>();
        final boolean journal = e.get("journal").isEmpty() && !known.getOrDefault("journal", "").isEmpty();
        if (journal) {
            for (String f : new String[] {"journal", "volume", "number", "pages", "year"}) {
                final String v = known.getOrDefault(f, "");
                if (!v.isEmpty() && !v.equals(e.get(f))) {
                    add.put(f, v);
                }
            }
        }
        if (e.get("doi").isEmpty() && !known.getOrDefault("doi", "").isEmpty()) {
            add.put("doi", known.get("doi"));
        }
        if (add.isEmpty()) {
            return false;
        }
        final List<Edit> edits = write(e, s.text, add);
        if (edits.isEmpty()) {
            return false;
        }
        final String where = known.getOrDefault("journal", "") + (known.getOrDefault("volume", "").isEmpty() ? "" : " " + known.get("volume")) + (known
            .getOrDefault("year", "").isEmpty() ? "" : " (" + known.get("year") + ")") + (known.getOrDefault("pages", "").isEmpty() ? "" : " " + known.get(
            "pages").replace("--", "–"));
        out.add(new Problem("bibpublished", Level.ADVICE, e.file(), key[0], key[1], journal ? e.key() + " was published since it was put on arXiv: "
            + where.strip() + "." : e.key() + " has a DOI INSPIRE knows: " + known.get("doi") + ".", List.of(new Fix(journal ? "Write where it was published"
            : "Write its DOI", edits))));
        return true;
    }

    /** The edits that give fields their values in an entry: a field there is written again, the others added after the last. */
    private static List<Edit> write(Entry e, String t, Map<String, String> add) {
        final int[] r = entry(t, e.at());
        if (r == null) {
            return List.of();
        }
        final List<Edit> out = new ArrayList<>();
        final StringBuilder more = new StringBuilder();
        // the indent of the entry's fields
        final Matcher in = Pattern.compile("\\n([ \\t]+)[A-Za-z]").matcher(t).region(r[2], r[3]);
        final String indent = in.find() ? in.group(1) : "  ";
        for (Map.Entry<String, String> f : add.entrySet()) {
            final int[] v = value(t, e.at(), f.getKey());
            if (v != null) {
                out.add(new Edit(e.file(), v[0], v[1], f.getValue()));
            } else {
                more.append(",\n").append(indent).append(f.getKey()).append(" = {").append(f.getValue()).append('}');
            }
        }
        if (!more.isEmpty()) {
            // after the last field, before the brace that closes the entry
            int k = r[3];
            while (k > r[2] && Character.isWhitespace(t.charAt(k - 1))) {
                k--;
            }
            final boolean comma = t.charAt(k - 1) == ',';
            // before a last comma there is one: the new fields go in front of it, and it ends them
            out.add(new Edit(e.file(), comma ? k - 1 : k, comma ? k - 1 : k, more.toString()));
        }
        return out;
    }

    /**
     * Asks INSPIRE about the papers a document cites, by their arXiv number or their DOI, twenty at a time. What it
     * knows is kept: the next reading of the document shows each remedy. Gives what is to be said of it.
     */
    static CompletableFuture<String> ask(TexModel m) {
        // a paper written under two keys is asked about once
        final java.util.Set<String> one = new java.util.LinkedHashSet<>();
        for (Entry e : m.entries.values()) {
            final String a = arxiv(e.fields()), d = doi(e.fields());
            if (a != null) {
                one.add("arxiv:" + a);
            } else if (d != null) {
                one.add("doi:" + d);
            }
        }
        final List<String> ids = new ArrayList<>(one);
        if (ids.isEmpty()) {
            return CompletableFuture.completedFuture("None of the references has an arXiv number or a DOI that INSPIRE could be asked about.");
        }
        return CompletableFuture.supplyAsync(() -> {
            int found = 0;
            for (int k = 0; k < ids.size(); k += 20) {
                final List<String> part = ids.subList(k, Math.min(ids.size(), k + 20));
                for (Entry x : TexModel.parseBib(Path.of("inspire.bib"), inspire(String.join(" or ", part), part.size()))) {
                    final String a = arxiv(x.fields()), d = doi(x.fields());
                    if (a != null) {
                        KNOWN.put("arxiv:" + a, x.fields());
                    }
                    if (d != null) {
                        KNOWN.put("doi:" + d, x.fields());
                    }
                    found++;
                }
                if (k + 20 < ids.size()) {
                    try {
                        // INSPIRE asks for a few seconds between many questions
                        Thread.sleep(400);
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
            }
            final List<Problem> news = new ArrayList<>();
            for (Entry e : m.entries.values()) {
                final Source s = m.source(e.file());
                final String a = arxiv(e.fields()), d = doi(e.fields());
                final Map<String, String> known = a != null ? KNOWN.get("arxiv:" + a) : d != null ? KNOWN.get("doi:" + d) : null;
                if (s != null && known != null) {
                    published(e, key(s.text, e), s, known, news);
                }
            }
            final long out = news.stream().filter(p -> p.message().contains("published")).count(), doi = news.size() - out;
            return "INSPIRE knows " + found + " of the " + ids.size() + " papers asked about: " + (news.isEmpty() ? "every one is written as it knows it."
                : (out > 0 ? out + (out == 1 ? " was" : " were") + " published since" : "") + (out > 0 && doi > 0 ? ", " : "") + (doi > 0 ? doi + " lack"
                + (doi == 1 ? "s" : "") + " a DOI" : "") + ": the problems below write it in.");
        });
    }

    private static String inspire(String q, int size) {
        final HttpRequest r = HttpRequest.newBuilder(URI.create("https://inspirehep.net/api/literature?format=bibtex&size=" + Math.max(size, 10) + "&q="
            + URLEncoder.encode(q, StandardCharsets.UTF_8))).timeout(Duration.ofSeconds(25)).header("Accept", "application/x-bibtex").build();
        try (HttpClient c = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).followRedirects(HttpClient.Redirect.NORMAL).build()) {
            final HttpResponse<String> a = c.send(r, HttpResponse.BodyHandlers.ofString());
            if (a.statusCode() != 200) {
                throw new IllegalStateException("it answered " + a.statusCode());
            }
            return a.body();
        } catch (IOException e) {
            throw new IllegalStateException(e.getMessage() == null ? "no connection" : e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("stopped");
        }
    }
}
