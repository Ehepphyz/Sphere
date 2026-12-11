package com.sphere.core.snn.feynman;

import com.sphere.core.hepmc3.Compression;
import com.sphere.core.hepmc3.FourVector;
import com.sphere.core.hepmc3.GenEvent;
import com.sphere.core.hepmc3.GenParticle;
import com.sphere.core.hepmc3.GenVertex;
import com.sphere.core.hepmc3.Reader;
import com.sphere.core.hepmc3.ReaderAscii;
import com.sphere.core.hepmc3.ReaderAsciiHepMC2;
import com.sphere.core.hepmc3.ReaderFactory;
import com.sphere.core.hepmc3.ReaderHEPEVT;
import com.sphere.core.hepmc3.ReaderLHEF;
import com.sphere.core.hepmc3.Setup;
import com.sphere.core.hepmc3.Units;
import com.sphere.core.snn.feynman.FeynDiagram.Line;
import com.sphere.core.snn.feynman.FeynDiagram.Style;
import com.sphere.core.snn.feynman.FeynDiagram.Vertex;
import com.sphere.core.snn.feynman.FeynSM.Particle;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Events drawn as Feynman diagrams. A file of events (HepMC3, HepMC2's IO_GenEvent, Les Houches, HEPEVT, compressed or
 * not, read through Sphere's HepMC3) gives each event's hard process, found the way its generator marks it: a Les
 * Houches record is the hard process; Pythia 8 gives its hardest subprocess statuses 21 to 23; Pythia 6, Herwig 6 and
 * Sherpa write it as documentation lines, status 3. An event that marks nothing is drawn from its collision of largest
 * invariant mass, with the decays of the heavy particles it makes (t, W, Z, H, new particles). The copies a shower makes
 * of a particle are seen through, so a resonance still joins its production to its decay. A vertex the Standard Model
 * has no rule for, as the four lines a Les Houches record gives e+ e- > mu+ mu-, is a blob: the sum of the diagrams of
 * its process, which the studio can generate.
 */
public final class FeynEvents {

    private FeynEvents() {
    }

    /** The extensions of files of events; each may also end in .gz, .bz2, .xz, .zst or .lz4. */
    public static final List<String> EXTENSIONS = List.of("hepmc", "hepmc3", "hepmc2", "hepevt", "lhe", "lhef");
    private static final List<String> PACKED = List.of("gz", "bz2", "xz", "zst", "zstd", "lz4", "lzma");
    /** The extensions that say nothing of what a file holds: its first lines are looked at. */
    private static final List<String> VAGUE = List.of("", "dat", "txt", "evt", "events", "out", "hep");

    /**
     * An event drawn: its number in the file (from 1), the diagram, its process in MadGraph's words ("" when a particle
     * is outside the Standard Model), the process of its production alone ("" when there is none to tell), how its
     * hard process was found, the size of its record, √ŝ in GeV, its first weight (NaN when it has none).
     */
    public record Drawn(int number, FeynDiagram diagram, String process, String production, String rule, int particles,
                        double sqrtS, double weight) {

        /** The process to generate every diagram of: the whole process up to four final particles, else its production. */
        public String toGenerate() {
            if (process.isEmpty()) {
                return production;
            }
            final int finals = process.substring(process.indexOf('>') + 1).trim().split("\\s+").length;
            return finals <= 4 || production.isEmpty() ? process : production;
        }

        /** One line for a status bar. */
        public String summary() {
            final StringBuilder b = new StringBuilder("event ").append(number).append(": ")
                .append(diagram.info.getOrDefault("reaction", process));
            if (sqrtS > 0) {
                b.append(" · √ŝ = ").append(num(sqrtS)).append(" GeV");
            }
            if (!Double.isNaN(weight)) {
                b.append(" · weight ").append(num(weight));
            }
            return b.toString();
        }
    }

    /** A process met in a file: how many events have it, and the first of them. */
    public record Kind(String process, int count, int first) {
    }

    /** What a file holds: its format, the events read, whether there are more, and its processes, most frequent first. */
    /**
     * The processes of events: 'events' read (the first of the file when 'more'), 'total' the file holds (-1 when that is
     * not known), the processes the most frequent first.
     */
    public record Survey(String format, int events, boolean more, int total, List<Kind> kinds) {
        /** "the first 20000 of 120000 events", "5000 events". */
        public String counted() {
            final boolean of = more && total > events;
            return (more ? "the first " + events + (of ? " of " + total : "") : Integer.toString(events))
                + ((of ? total : events) == 1 ? " event" : " events");
        }

        public String text() {
            final StringBuilder b = new StringBuilder();
            b.append(format).append(", ").append(counted()).append(":");
            for (Kind k : kinds) {
                b.append("\n  ").append(String.format(Locale.ROOT, "%6d", k.count())).append("  ").append(k.process())
                    .append("   (first: event ").append(k.first()).append(')');
            }
            return b.toString();
        }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // The events ':hepmc' holds
    // ------------------------------------------------------------------------------------------------------------------

    /** Events another part of Sphere holds: the events, the current one (counted from 0, as ':hepmc' counts), their source. */
    public record Held(List<GenEvent> events, int current, String source) {
    }

    private static volatile java.util.function.Supplier<Held> holder = () -> null;

    /** Where the studio finds the events ':hepmc' holds: set by ':hepmc' when it registers. */
    public static void holder(java.util.function.Supplier<Held> h) {
        holder = h == null ? () -> null : h;
    }

    /** The events held now; null when there are none. */
    public static Held held() {
        try {
            final Held h = holder.get();
            return h == null || h.events() == null || h.events().isEmpty() ? null : h;
        } catch (RuntimeException e) {
            return null;
        }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Files
    // ------------------------------------------------------------------------------------------------------------------

    /** Whether a file holds events: by its extension, or when that says nothing, by its first lines. */
    public static boolean isEventFile(Path p) {
        if (p == null || p.getFileName() == null) {
            return false;
        }
        final String ext = extension(p);
        if (EXTENSIONS.contains(ext)) {
            return true;
        }
        if (!VAGUE.contains(ext) || !Files.isRegularFile(p)) {
            return false;
        }
        try {
            final String head = ReaderFactory.peek(p, 800);
            return head.contains("HepMC::Version") || head.contains("HepMC::Asciiv3") || head.contains("HepMC::IO_GenEvent")
                || head.contains("<LesHouchesEvents") || head.contains("<LesHouches");
        } catch (IOException e) {
            return false;
        }
    }

    /** A file's extension in lower case, its compression's left out: run.lhe.gz is lhe. */
    static String extension(Path p) {
        String name = p.getFileName().toString().toLowerCase(Locale.ROOT);
        for (String z : PACKED) {
            if (name.endsWith("." + z)) {
                name = name.substring(0, name.length() - z.length() - 1);
                break;
            }
        }
        final int dot = name.lastIndexOf('.');
        return dot < 0 ? "" : name.substring(dot + 1);
    }

    static Reader open(Path file) throws IOException {
        if (!Files.isRegularFile(file)) {
            throw new IOException("no such file: " + file);
        }
        // a Les Houches file without reweighting says so when it opens: nothing the studio's user needs to read
        final Reader r;
        synchronized (FeynEvents.class) {       // two files opened at once must not leave the warnings off
            final boolean warn = Setup.printWarnings();
            Setup.setPrintWarnings(false);
            try {
                r = ReaderFactory.deduceReader(file);
            } finally {
                Setup.setPrintWarnings(warn);
            }
        }
        if (r == null || r.failed()) {
            if (r != null) {
                r.close();
            }
            throw new IOException(file.getFileName() + " is not a file of events Sphere reads (HepMC3, HepMC2, Les Houches, "
                + "HEPEVT, compressed or not)");
        }
        return r;
    }

    /** The format a reader reads, in words. */
    static String format(Reader r) {
        if (r instanceof ReaderAsciiHepMC2) {
            return "HepMC2 (IO_GenEvent)";
        }
        if (r instanceof ReaderAscii) {
            return "HepMC3";
        }
        if (r instanceof ReaderLHEF) {
            return "Les Houches (LHEF)";
        }
        if (r instanceof ReaderHEPEVT) {
            return "HEPEVT";
        }
        final String n = r.getClass().getSimpleName();
        return n.startsWith("Reader") ? "HepMC3 " + n.substring(6) : n;
    }

    /** The next event of a reader, or null at the end of its file. */
    private static GenEvent next(Reader r) {
        for (int tries = 0; tries < 3 && !r.failed(); tries++) {
            final GenEvent e = new GenEvent();
            final boolean read = r.readEvent(e);
            if (r.failed()) {
                return null;
            }
            if (read || !e.particles().isEmpty()) {
                return e;
            }
        }
        return null;
    }

    /** The event of this number (from 1) of a file, drawn. */
    public static Drawn read(Path file, int number) throws IOException {
        try (Cursor c = new Cursor(file)) {
            return c.go(number);
        }
    }

    /**
     * A file of events kept open at an event: the next is read on, one before it opens the file again. Its number of
     * events is known once its end was met.
     */
    public static final class Cursor implements AutoCloseable {
        public final Path file;
        private Reader reader;
        private volatile String format = "";
        private int read;
        /** Read without the cursor's lock: a window asks it while an event is being read. */
        private volatile int total = -1;

        public Cursor(Path file) throws IOException {
            this.file = file;
            reopen();
        }

        private void reopen() throws IOException {
            close();
            reader = open(file);
            format = FeynEvents.format(reader);
            read = 0;
        }

        public String format() {
            return format;
        }

        /** How many events the file holds; -1 until its end was met. */
        public int total() {
            return total;
        }

        /**
         * Reads to the end, to count the events (at least 'at' of them, then for at most 'millis'); returns their number,
         * -1 when the time ran out first. It reads the file on its own, so the cursor goes on meanwhile.
         */
        public int count(int at, long millis) throws IOException {
            if (total >= 0) {
                return total;
            }
            final String f = format;
            if (countable(f)) {
                // a text format: the lines that begin the events counted, the events not read (5000 of Les Houches: 0.1 s)
                final int n = lines(file, f.startsWith("Les Houches"), System.currentTimeMillis() + millis);
                if (n >= 0 && total < 0) {
                    total = n;
                }
                return total;
            }
            final Reader other = open(file);
            try {
                final long until = System.currentTimeMillis() + millis;
                int n = 0;
                while (n < at || System.currentTimeMillis() < until) {
                    if (total >= 0) {
                        return total;            // met by the cursor meanwhile
                    }
                    if (next(other) == null) {
                        total = n;
                        return n;
                    }
                    n++;
                }
                return -1;
            } finally {
                other.close();
            }
        }

        public synchronized GenEvent event(int number) throws IOException {
            if (number < 1) {
                throw new IOException("events are counted from 1");
            }
            if (total >= 0 && number > total) {
                throw new IOException(file.getFileName() + " holds " + total + (total == 1 ? " event" : " events"));
            }
            if (reader == null || number <= read) {
                reopen();
            }
            while (true) {
                final GenEvent e = next(reader);
                if (e == null) {
                    total = read;
                    throw new IOException(file.getFileName() + " holds " + read + (read == 1 ? " event" : " events"));
                }
                read++;
                if (read == number) {
                    return e;
                }
            }
        }

        /** The event of this number (from 1), drawn. */
        public synchronized Drawn go(int number) throws IOException {
            return draw(event(number), number, file.getFileName().toString(), format);
        }

        @Override
        public synchronized void close() {
            if (reader != null) {
                reader.close();
                reader = null;
            }
        }
    }

    /** Whether the events of a file of this format (format(Reader)'s words) can be counted by their lines. */
    static boolean countable(String format) {
        return format.startsWith("Les Houches") || format.startsWith("HepMC2") || format.equals("HepMC3");
    }

    /**
     * The events of a text file counted by the lines that begin them, without reading them: a Les Houches file's
     * {@code <event>} tags (those of an {@code <eventgroup>} too, each an event as HepMC3 reads them, not the group's own),
     * a HepMC file's E lines. Spaces before a tag are allowed. -1 when the time ran out first.
     */
    static int lines(Path file, boolean lhef, long until) throws IOException {
        final byte[] mark = (lhef ? "<event" : "E ").getBytes(StandardCharsets.US_ASCII);
        try (InputStream in = Compression.open(file)) {
            final byte[] buf = new byte[1 << 16];
            int n = 0;
            int matched = 0;                   // bytes of the mark met at the start of this line; -1: the line is not one
            long chunks = 0;
            for (int len; (len = in.read(buf)) > 0; ) {
                if ((++chunks & 63) == 0 && System.currentTimeMillis() > until) {
                    return -1;
                }
                for (int i = 0; i < len; i++) {
                    final byte b = buf[i];
                    if (b == '\n') {
                        if (lhef && matched == mark.length) {
                            n++;                                // "<event" alone on its line
                        }
                        matched = 0;
                    } else if (matched < 0) {
                        continue;
                    } else if (matched == mark.length) {
                        // after "<event" (the E of HepMC counted when met): '>' or a space, not "<eventgroup"
                        if (b == '>' || b == ' ' || b == '\t' || b == '\r') {
                            n++;
                        }
                        matched = -1;
                    } else if (b == mark[matched]) {
                        matched++;
                        if (!lhef && matched == mark.length) {
                            n++;
                            matched = -1;
                        }
                    } else if (lhef && matched == 0 && (b == ' ' || b == '\t' || b == '\r')) {
                        continue;                       // spaces before the tag
                    } else {
                        matched = -1;
                    }
                }
            }
            return n;
        }
    }

    /** The processes of the first events of a file (at most 'max', for at most 'millis'), and how many have each. */
    public static Survey survey(Path file, int max, long millis) throws IOException {
        final Reader r = open(file);
        try {
            final Map<String, int[]> kinds = new LinkedHashMap<>();
            final long until = System.currentTimeMillis() + millis;
            int n = 0;
            boolean more = false;
            while (true) {
                if (n >= max || System.currentTimeMillis() > until) {
                    more = next(r) != null;
                    break;
                }
                final GenEvent e = next(r);
                if (e == null) {
                    break;
                }
                n++;
                tally(kinds, e, n);
            }
            final String f = format(r);
            // read in part: how many the file holds, from the lines that begin them (a text format)
            final int total = !more ? n
                : countable(f) ? lines(file, f.startsWith("Les Houches"), System.currentTimeMillis() + 5000) : -1;
            return new Survey(f, n, more, total, kinds(kinds));
        } finally {
            r.close();
        }
    }

    /** The processes of events held (':hepmc'), and how many have each; 'first' counts from 1 among them. */
    public static Survey survey(List<GenEvent> events, String format) {
        final Map<String, int[]> kinds = new LinkedHashMap<>();
        int n = 0;
        for (GenEvent e : events) {
            n++;
            tally(kinds, e, n);
        }
        return new Survey(format, n, false, n, kinds(kinds));
    }

    private static void tally(Map<String, int[]> kinds, GenEvent e, int n) {
        final String process = canonical(words(hard(e), true));
        kinds.computeIfAbsent(process.isEmpty() ? "(outside the Standard Model)" : process, k -> new int[]{0, n})[0]++;
    }

    private static List<Kind> kinds(Map<String, int[]> kinds) {
        final List<Kind> out = new ArrayList<>();
        for (Map.Entry<String, int[]> k : kinds.entrySet()) {
            out.add(new Kind(k.getKey(), k.getValue()[0], k.getValue()[1]));
        }
        out.sort(Comparator.comparingInt(Kind::count).reversed().thenComparingInt(Kind::first));
        return out;
    }

    // ------------------------------------------------------------------------------------------------------------------
    // The hard process
    // ------------------------------------------------------------------------------------------------------------------

    /** A line of the hard process: its particle, the vertex it comes from and the one it goes to (null: a free end). */
    private record Edge(GenParticle p, GenVertex from, GenVertex to) {
    }

    /** An event's hard process: its lines, how it was found, and the particles left out for want of a vertex. */
    private record Hard(List<Edge> edges, String rule, int isolated) {
        List<Edge> incoming() {
            final List<Edge> in = new ArrayList<>();
            for (Edge e : edges) {
                if (e.from() == null) {
                    in.add(e);
                }
            }
            // the first beam, along +z, on top
            in.sort((a, b) -> Double.compare(b.p().momentum().pz(), a.p().momentum().pz()));
            return in;
        }

        List<Edge> outgoing() {
            final List<Edge> out = new ArrayList<>();
            for (Edge e : edges) {
                if (e.to() == null) {
                    out.add(e);
                }
            }
            return out;
        }

        boolean drawable() {
            int internal = 0;
            for (Edge e : edges) {
                if (e.from() != null && e.to() != null) {
                    internal++;
                }
            }
            final boolean vertex = edges.stream().anyMatch(e -> e.from() != null || e.to() != null);
            return vertex && edges.size() >= 3 && !incoming().isEmpty() && (!outgoing().isEmpty() || internal > 0);
        }
    }

    /** The hard process of an event, found the way its generator marks it. */
    static Hard hard(GenEvent evt) {
        final List<GenParticle> all = evt.particles();
        boolean lhe = false;
        boolean pythia8 = false;
        boolean documentation = false;
        for (GenParticle p : all) {
            final int s = p.status();
            if (s == -1) {
                lhe = true;
            } else if (s >= 21 && s <= 29) {
                pythia8 = true;
            } else if (s == 3) {
                documentation = true;
            }
        }
        final List<Hard> tries = new ArrayList<>();
        if (lhe) {
            tries.add(graph(select(all, p -> p.status() != 4), "the Les Houches record of the hard process"));
        }
        if (pythia8) {
            tries.add(graph(complete(select(all, p -> p.status() >= 21 && p.status() <= 23)),
                "Pythia 8's hardest subprocess (statuses 21–23)"));
        }
        if (documentation) {
            tries.add(graph(select(all, p -> p.status() == 3), "the documentation lines of the hard process (status 3)"));
        }
        final Hard largest = largest(evt);
        if (largest != null) {
            tries.add(largest);
        }
        if (all.size() <= 30) {
            tries.add(graph(select(all, p -> p.status() != 4 || all.size() <= 12), "the whole record"));
        }
        for (Hard h : tries) {
            if (h.drawable()) {
                return h;
            }
        }
        return tries.isEmpty() ? new Hard(List.of(), "nothing to draw", all.size()) : tries.get(0);
    }

    private static List<GenParticle> select(List<GenParticle> all, Predicate<GenParticle> keep) {
        final List<GenParticle> out = new ArrayList<>();
        for (GenParticle p : all) {
            if (keep.test(p)) {
                out.add(p);
            }
        }
        return out;
    }

    /**
     * Pythia 8 leaves an outgoing particle of the hard process status 1 when nothing happened to it after: the
     * particles leaving the vertex its incoming partons meet at are taken then.
     */
    private static List<GenParticle> complete(List<GenParticle> chosen) {
        final Set<GenParticle> set = identity(chosen);
        final List<GenParticle> out = new ArrayList<>(chosen);
        for (GenParticle p : chosen) {
            final GenVertex v = p.status() == 21 ? p.endVertex() : null;
            if (v == null || v.particlesOut().stream().anyMatch(set::contains)) {
                continue;
            }
            if (v.particlesIn().size() == 1 && v.particlesOut().size() == 1 && v.particlesOut().get(0).pid() == p.pid()) {
                continue;       // a copy, not the hard vertex
            }
            for (GenParticle q : v.particlesOut()) {
                if (set.add(q)) {
                    out.add(q);
                }
            }
        }
        return out;
    }

    /**
     * The collision of largest invariant mass between two particles of the Standard Model, with the decays of the
     * heavy particles it makes; in a record of decays alone, the decay of its heaviest particle. Null when the event
     * has neither.
     */
    private static Hard largest(GenEvent evt) {
        GenVertex best = null;
        double mass = -1;
        for (GenVertex v : evt.vertices()) {
            if (v.particlesIn().size() != 2 || v.particlesOut().isEmpty()) {
                continue;
            }
            boolean elementary = true;
            for (GenParticle p : v.particlesIn()) {
                elementary &= FeynSM.byPdg(p.pid()) != null;
            }
            final double m = invariant(v.particlesIn());
            if (elementary && m > mass) {
                mass = m;
                best = v;
            }
        }
        String rule = "the collision of largest invariant mass";
        if (best == null) {
            for (GenVertex v : evt.vertices()) {
                if (v.particlesIn().size() != 1 || v.particlesOut().size() < 2) {
                    continue;
                }
                final GenParticle p = v.particlesIn().get(0);
                final double m = p.isGeneratedMassSet() ? p.generatedMass() : p.momentum().m();
                if (heavy(p.pid()) && m > mass) {
                    mass = m;
                    best = v;
                }
            }
            rule = "the decay of the heaviest particle";
        }
        if (best == null) {
            return null;
        }
        final List<GenParticle> chosen = new ArrayList<>(best.particlesIn());
        chosen.addAll(best.particlesOut());
        final Set<GenParticle> set = identity(chosen);
        for (GenParticle p : List.copyOf(chosen)) {
            decays(p, chosen, set, 3);
        }
        return graph(chosen, rule + " (" + num(mass * unit(evt)) + " GeV)");
    }

    /** t, W, Z, H and the particles beyond the Standard Model: what decays within the diagram. */
    private static boolean heavy(int pid) {
        final int a = Math.abs(pid);
        return a == 6 || a == 23 || a == 24 || a == 25 || (a >= 32 && a <= 37) || (a > 1000000 && a < 9000000);
    }

    /** Adds the decay of a heavy particle, through its copies and what it radiates. */
    private static void decays(GenParticle p, List<GenParticle> chosen, Set<GenParticle> set, int depth) {
        if (depth == 0 || !heavy(p.pid())) {
            return;
        }
        GenParticle last = p;
        for (int guard = 0; guard < 500; guard++) {
            final GenVertex v = last.endVertex();
            if (v == null) {
                return;
            }
            GenParticle copy = null;
            for (GenParticle q : v.particlesOut()) {
                if (q.pid() == last.pid()) {
                    copy = q;
                    break;
                }
            }
            if (copy == null) {
                break;
            }
            last = copy;
        }
        final GenVertex v = last.endVertex();
        if (v == null || v.particlesIn().size() != 1) {
            return;
        }
        for (GenParticle q : v.particlesOut()) {
            if (set.add(q)) {
                chosen.add(q);
                decays(q, chosen, set, depth - 1);
            }
        }
    }

    /** The lines of the chosen particles, each tied at both ends to the vertices it shares with another. */
    private static Hard graph(List<GenParticle> chosen, String rule) {
        final Set<GenParticle> set = identity(chosen);
        final Map<GenVertex, Integer> touches = new IdentityHashMap<>();
        final List<GenVertex[]> ends = new ArrayList<>();
        for (GenParticle p : chosen) {
            final GenVertex a = start(p, set);
            final GenVertex b = end(p, set);
            if (a != null) {
                touches.merge(a, 1, Integer::sum);
            }
            if (b != null && b != a) {
                touches.merge(b, 1, Integer::sum);
            }
            ends.add(new GenVertex[]{a, b});
        }
        final List<Edge> edges = new ArrayList<>();
        int isolated = 0;
        for (int i = 0; i < chosen.size(); i++) {
            GenVertex a = ends.get(i)[0];
            GenVertex b = ends.get(i)[1];
            if (a != null && touches.get(a) < 2) {
                a = null;
            }
            if (b != null && touches.get(b) < 2) {
                b = null;
            }
            if (a == null && b == null || a != null && a == b) {
                isolated++;
                continue;
            }
            edges.add(new Edge(chosen.get(i), a, b));
        }
        return new Hard(edges, rule, isolated);
    }

    /**
     * Where a particle comes from: its production vertex, or, when that is a copy a shower made, the vertex the first
     * copy comes from, if a chosen particle is there.
     */
    private static GenVertex start(GenParticle p, Set<GenParticle> chosen) {
        GenParticle cur = p;
        GenVertex v = made(p);
        for (int guard = 0; v != null && guard < 500; guard++) {
            if (v.particlesIn().stream().anyMatch(chosen::contains) || others(v.particlesOut(), chosen, cur)) {
                return v;
            }
            if (v.particlesOut().size() != 1) {
                break;
            }
            GenParticle before = null;
            for (GenParticle q : v.particlesIn()) {
                if (q.pid() == cur.pid() && !chosen.contains(q)) {
                    before = q;
                    break;
                }
            }
            if (before == null) {
                break;
            }
            cur = before;
            v = made(cur);
        }
        return made(p);
    }

    /**
     * The vertex a particle comes from; null for a beam, which HepMC3 says comes from the event's root vertex, where
     * nothing comes in: two beams are not drawn as made together.
     */
    private static GenVertex made(GenParticle p) {
        final GenVertex v = p.productionVertex();
        return v == null || v.particlesIn().isEmpty() ? null : v;
    }

    /**
     * Where a particle goes: its end vertex, or, through the copies a shower makes of it (and what it radiates on the
     * way), the vertex where a chosen particle is, as the decay of a resonance the shower moved.
     */
    private static GenVertex end(GenParticle p, Set<GenParticle> chosen) {
        GenParticle cur = p;
        GenVertex v = p.endVertex();
        for (int guard = 0; v != null && guard < 500; guard++) {
            if (v.particlesOut().stream().anyMatch(chosen::contains) || others(v.particlesIn(), chosen, cur)) {
                return v;
            }
            if (v.particlesIn().size() != 1) {
                break;
            }
            GenParticle after = null;
            for (GenParticle q : v.particlesOut()) {
                if (q.pid() == cur.pid() && !chosen.contains(q)) {
                    after = q;
                    break;
                }
            }
            if (after == null) {
                break;
            }
            cur = after;
            v = cur.endVertex();
        }
        return p.endVertex();
    }

    private static boolean others(List<GenParticle> ps, Set<GenParticle> chosen, GenParticle self) {
        for (GenParticle q : ps) {
            if (q != self && chosen.contains(q)) {
                return true;
            }
        }
        return false;
    }

    private static Set<GenParticle> identity(List<GenParticle> ps) {
        final Set<GenParticle> s = Collections.newSetFromMap(new IdentityHashMap<>());
        s.addAll(ps);
        return s;
    }

    private static double invariant(List<GenParticle> ps) {
        double e = 0;
        double x = 0;
        double y = 0;
        double z = 0;
        for (GenParticle p : ps) {
            final FourVector m = p.momentum();
            e += m.e();
            x += m.px();
            y += m.py();
            z += m.pz();
        }
        return Math.sqrt(Math.max(0, e * e - x * x - y * y - z * z));
    }

    private static double unit(GenEvent evt) {
        return evt.momentumUnit() == Units.MomentumUnit.MEV ? 0.001 : 1;
    }

    /** The process in MadGraph's words (u u~ > e+ e-), or its production alone; "" when a particle is not in the model. */
    private static String words(Hard h, boolean whole) {
        final List<Edge> in = h.incoming();
        final List<Edge> out = whole ? h.outgoing() : production(h);
        if (in.isEmpty() || out.isEmpty()) {
            return "";
        }
        final StringBuilder b = new StringBuilder();
        for (Edge e : in) {
            final Particle p = FeynSM.byPdg(e.p().pid());
            if (p == null) {
                return "";
            }
            b.append(p.name()).append(' ');
        }
        b.append('>');
        for (Edge e : out) {
            final Particle p = FeynSM.byPdg(e.p().pid());
            if (p == null) {
                return "";
            }
            b.append(' ').append(p.name());
        }
        return b.toString();
    }

    /** The order a process is written in when events are counted: quarks, gluon, bosons, leptons. */
    private static final List<String> ORDER = List.of("u", "u~", "c", "c~", "t", "t~", "d", "d~", "s", "s~", "b", "b~", "g",
        "a", "z", "w+", "w-", "h", "e-", "e+", "mu-", "mu+", "ta-", "ta+", "ve", "ve~", "vm", "vm~", "vt", "vt~");

    /** A process with each side in one order, so u g > d e+ ve and g u > e+ ve d are counted as one. */
    static String canonical(String process) {
        final int arrow = process.indexOf('>');
        if (arrow < 0) {
            return process;
        }
        return sorted(process.substring(0, arrow)) + " > " + sorted(process.substring(arrow + 1));
    }

    private static String sorted(String side) {
        final List<String> ps = new ArrayList<>(List.of(side.trim().split("\\s+")));
        ps.sort(Comparator.comparingInt(p -> ORDER.indexOf(p) < 0 ? ORDER.size() : ORDER.indexOf(p)));
        return String.join(" ", ps);
    }

    /** The lines leaving the vertex the incoming particles meet at; empty when they meet at none. */
    private static List<Edge> production(Hard h) {
        final List<Edge> in = h.incoming();
        if (in.isEmpty()) {
            return List.of();
        }
        final GenVertex v = in.get(0).to();
        for (Edge e : in) {
            if (e.to() != v) {
                return List.of();
            }
        }
        final List<Edge> out = new ArrayList<>();
        for (Edge e : h.edges()) {
            if (e.from() == v) {
                out.add(e);
            }
        }
        return out;
    }

    // ------------------------------------------------------------------------------------------------------------------
    // The diagram
    // ------------------------------------------------------------------------------------------------------------------

    /** An event drawn: its number (from 1), the file it comes from and its format, for the diagram's words. */
    public static Drawn draw(GenEvent evt, int number, String source, String format) {
        final Hard h = hard(evt);
        final FeynDiagram d = new FeynDiagram();
        final List<Edge> in = h.incoming();
        final List<Edge> out = h.outgoing();
        final Map<GenVertex, String> ids = new IdentityHashMap<>();
        final List<String> left = new ArrayList<>();
        final List<String> right = new ArrayList<>();
        // incoming lines first, then the lines between vertices, then the outgoing, so the vertices are numbered as
        // the process runs
        final List<Edge> order = new ArrayList<>(in);
        for (Edge e : h.edges()) {
            if (e.from() != null && e.to() != null) {
                order.add(e);
            }
        }
        order.addAll(out);
        final Map<Edge, Line> lines = new IdentityHashMap<>();
        for (Edge e : order) {
            final String from;
            if (e.from() == null) {
                from = "i" + (left.size() + 1);
                left.add(from);
                d.vertices.add(new Vertex(from, 0, 0));
            } else {
                from = id(d, ids, e.from());
            }
            final String to;
            if (e.to() == null) {
                to = "o" + (right.size() + 1);
                right.add(to);
                d.vertices.add(new Vertex(to, 0, 0));
            } else {
                to = id(d, ids, e.to());
            }
            lines.put(e, line(d, from, to, e.p().pid()));
        }
        // the momenta of the free lines: p_1, p_2 coming in, p_3... going out; their values in the diagram's words
        final double unit = unit(evt);
        int k = 0;
        final Map<String, String> momenta = new LinkedHashMap<>();
        for (List<Edge> side : List.of(in, out)) {
            for (Edge e : side) {
                k++;
                final Line l = lines.get(e);
                l.momentum = "p_" + k;
                momenta.put("p_" + k, momentum(e.p(), unit, side == in));
            }
        }
        // a generator writes the resonances of an event, never the lines exchanged in t: a vertex of four lines or more
        // is its matrix element, the sum of the diagrams of its process (even g g > h g, whose four gluon-Higgs vertex
        // the heavy-top limit has): a blob. A vertex of three the model has no rule for is a dot
        final FeynSM.Model model = FeynSM.model(new FeynSM.Options(true, true, true));
        boolean blob = false;
        for (Map.Entry<GenVertex, String> v : ids.entrySet()) {
            final List<String> legs = new ArrayList<>();
            for (Line l : d.lines) {
                if (l.to.equals(v.getValue())) {
                    legs.add(l.particle);
                } else if (l.from.equals(v.getValue())) {
                    legs.add(l.particle.isEmpty() ? "" : FeynSM.anti(l.particle));
                }
            }
            if (legs.size() >= 4) {
                d.vertex(v.getValue()).marker = "blob";
                blob = true;
            } else if (legs.size() == 3 && (legs.contains("") || model.vertex(legs) == null)) {
                d.vertex(v.getValue()).marker = "dot";
            }
        }
        final String process = words(h, true);
        final String made = words(h, false);
        final String production = made.equals(process) ? "" : made;
        final String reaction = reaction(in, out);
        final double sqrtS = invariant(in.stream().map(Edge::p).toList()) * unit;
        final double weight = evt.weights().isEmpty() ? Double.NaN : evt.weights().get(0);
        d.process = process;
        d.title = "Event " + number + " · " + reaction + (source == null || source.isBlank() ? "" : " · " + source);
        d.note = h.rule() + (blob ? "; a blob is the sum of the diagrams of its process" : "");
        d.info.put("event", number + (evt.eventNumber() != number ? " (number " + evt.eventNumber() + " in its record)" : ""));
        if (source != null && !source.isBlank()) {
            d.info.put("file", source);
        }
        d.info.put("format", format);
        d.info.put("reaction", reaction);
        d.info.put("found", h.rule());
        d.info.put("record", evt.particles().size() + " particles, " + evt.vertices().size() + " vertices"
            + (h.isolated() > 0 ? "; " + h.isolated() + " left out (no vertex to tie them to)" : ""));
        if (!process.isEmpty()) {
            d.info.put("process", process);
        }
        if (!production.isEmpty()) {
            d.info.put("production", production);
        }
        if (sqrtS > 0) {
            d.info.put("√ŝ", num(sqrtS) + " GeV");
        }
        if (!Double.isNaN(weight)) {
            d.info.put("weight", num(weight));
        }
        d.info.putAll(momenta);
        if (!left.isEmpty() || !right.isEmpty()) {
            FeynLayout.arrange(d, left, right);
        } else {
            FeynLayout.arrange(d);
        }
        return new Drawn(number, d, process, production, h.rule(), evt.particles().size(), sqrtS, weight);
    }

    private static String id(FeynDiagram d, Map<GenVertex, String> ids, GenVertex v) {
        return ids.computeIfAbsent(v, k -> {
            final String id = "v" + (ids.size() + 1);
            d.vertices.add(new Vertex(id, 0, 0));
            return id;
        });
    }

    /** A line of a particle: as the model draws it, or by what the PDG code tells of it. */
    private static Line line(FeynDiagram d, String from, String to, int pid) {
        final Particle p = FeynSM.byPdg(pid);
        if (p != null) {
            return d.addParticle(from, to, p.name());
        }
        final Line l = d.addLine(from, to, style(pid), "", label(pid));
        l.arrow = l.style.defaultArrow() * (pid < 0 ? -1 : 1);
        return l;
    }

    private static Style style(int pid) {
        final int a = Math.abs(pid);
        if (a > 1000000000) {
            return Style.DOUBLE;                                            // a nucleus
        }
        if (a >= 1000001 && a <= 1000016 || a >= 2000001 && a <= 2000016) {
            return a % 1000 == 12 || a % 1000 == 14 || a % 1000 == 16 ? Style.SCALAR : Style.CHARGED_SCALAR;   // sfermions
        }
        if (a == 1000024 || a == 1000037) {
            return Style.FERMION;                                           // charginos
        }
        if (a >= 1000021 && a <= 1000039) {
            return Style.MAJORANA;                                          // gluino, neutralinos, gravitino
        }
        return switch (a) {
            case 32, 33, 34 -> Style.BOSON;
            case 35, 36 -> Style.SCALAR;
            case 37 -> Style.CHARGED_SCALAR;
            case 39 -> Style.DOUBLE;
            default -> a >= 100 ? Style.DOUBLE : Style.PLAIN;                // hadrons as double lines
        };
    }

    private static final Map<Integer, String> NAMES = new LinkedHashMap<>();

    static {
        final Object[][] names = {
            {2212, "p"}, {-2212, "\\bar{p}"}, {2112, "n"}, {-2112, "\\bar{n}"}, {211, "\\pi^+"}, {-211, "\\pi^-"}, {111, "\\pi^0"},
            {321, "K^+"}, {-321, "K^-"}, {311, "K^0"}, {-311, "\\bar{K}^0"}, {130, "K^0_L"}, {310, "K^0_S"}, {221, "\\eta"},
            {331, "\\eta'"}, {113, "\\rho^0"}, {213, "\\rho^+"}, {-213, "\\rho^-"}, {223, "\\omega"}, {333, "\\phi"},
            {443, "J/\\psi"}, {100443, "\\psi(2S)"}, {553, "\\Upsilon"}, {411, "D^+"}, {-411, "D^-"}, {421, "D^0"},
            {-421, "\\bar{D}^0"}, {431, "D_s^+"}, {-431, "D_s^-"}, {511, "B^0"}, {-511, "\\bar{B}^0"}, {521, "B^+"}, {-521, "B^-"},
            {531, "B_s^0"}, {-531, "\\bar{B}_s^0"}, {3122, "\\Lambda"}, {-3122, "\\bar{\\Lambda}"}, {4122, "\\Lambda_c^+"},
            {5122, "\\Lambda_b"}, {32, "Z'"}, {34, "W'^+"}, {-34, "W'^-"}, {35, "H^0"}, {36, "A^0"}, {37, "H^+"}, {-37, "H^-"},
            {39, "G"}, {1000021, "\\tilde{g}"}, {1000022, "\\tilde{\\chi}^0_1"}, {1000023, "\\tilde{\\chi}^0_2"},
            {1000025, "\\tilde{\\chi}^0_3"}, {1000035, "\\tilde{\\chi}^0_4"}, {1000024, "\\tilde{\\chi}^+_1"},
            {-1000024, "\\tilde{\\chi}^-_1"}, {1000037, "\\tilde{\\chi}^+_2"}, {-1000037, "\\tilde{\\chi}^-_2"},
            {1000039, "\\tilde{G}"}, {1000006, "\\tilde{t}_1"}, {-1000006, "\\tilde{t}_1^*"}, {2000006, "\\tilde{t}_2"},
            {-2000006, "\\tilde{t}_2^*"}, {1000005, "\\tilde{b}_1"}, {-1000005, "\\tilde{b}_1^*"}, {1000011, "\\tilde{e}_L^-"},
            {-1000011, "\\tilde{e}_L^+"}, {1000013, "\\tilde{\\mu}_L^-"}, {-1000013, "\\tilde{\\mu}_L^+"},
            {1000015, "\\tilde{\\tau}_1^-"}, {-1000015, "\\tilde{\\tau}_1^+"}, {1000012, "\\tilde{\\nu}_e"},
            {1000014, "\\tilde{\\nu}_\\mu"}, {1000016, "\\tilde{\\nu}_\\tau"}};
        for (Object[] n : names) {
            NAMES.put((Integer) n[0], (String) n[1]);
        }
    }

    private static final String[] ELEMENTS = {"n", "H", "He", "Li", "Be", "B", "C", "N", "O", "F", "Ne", "Na", "Mg", "Al",
        "Si", "P", "S", "Cl", "Ar", "K", "Ca", "Sc", "Ti", "V", "Cr", "Mn", "Fe", "Co", "Ni", "Cu", "Zn"};

    /** A particle's label from its PDG code: p, π⁺, χ̃⁰₁, ²⁰⁸Pb, or the code itself. */
    static String label(int pid) {
        final String known = NAMES.get(pid);
        if (known != null) {
            return known;
        }
        final int a = Math.abs(pid);
        if (a > 1000000000) {
            final int z = a / 10000 % 1000;
            final int mass = a / 10 % 1000;
            final String symbol = z < ELEMENTS.length ? ELEMENTS[z] : switch (z) {
                case 54 -> "Xe";
                case 79 -> "Au";
                case 82 -> "Pb";
                case 92 -> "U";
                default -> "Z" + z;
            };
            return "^{" + mass + "}\\mathrm{" + symbol + "}";
        }
        return "X_{" + pid + "}";
    }

    /** The process as one says it: u ū → e⁺ e⁻. */
    private static String reaction(List<Edge> in, List<Edge> out) {
        final StringBuilder b = new StringBuilder();
        for (Edge e : in) {
            b.append(plain(e.p().pid())).append(' ');
        }
        b.append('→');
        for (Edge e : out) {
            b.append(' ').append(plain(e.p().pid()));
        }
        return b.toString();
    }

    private static String plain(int pid) {
        final Particle p = FeynSM.byPdg(pid);
        return FeynMarkup.toPlain(p != null ? p.tex() : label(pid));
    }

    private static String momentum(GenParticle p, double unit, boolean incoming) {
        final FourVector m = p.momentum();
        final StringBuilder b = new StringBuilder(plain(p.pid())).append(" · E ").append(num(m.e() * unit)).append(" GeV");
        if (incoming && m.pt() * unit < 1e-6) {
            b.append(" · pz ").append(m.pz() >= 0 ? "+" : "").append(num(m.pz() * unit)).append(" GeV");
        } else {
            b.append(" · pT ").append(num(m.pt() * unit)).append(" GeV · η ")
                .append(m.pt() > 0 ? num(m.eta()) : m.pz() >= 0 ? "+∞" : "−∞").append(" · φ ").append(num(m.phi()));
        }
        return b.toString();
    }

    static String num(double x) {
        if (x == 0) {
            return "0";
        }
        final double a = Math.abs(x);
        if (a >= 1e-3 && a < 1e5) {
            final String s = String.format(Locale.ROOT, a >= 100 ? "%.1f" : a >= 1 ? "%.3f" : "%.4f", x);
            return s.contains(".") ? s.replaceAll("0+$", "").replaceAll("\\.$", "") : s;
        }
        return String.format(Locale.ROOT, "%.4g", x);
    }
}
