package com.sphere.core.sheaf;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Names that hold arrays, and expressions with them: what the console, the window and the programs in other languages talk to.
 *
 * <pre>
 * x = open("events.root")
 * good = x.muon[x.muon.pt > 20]
 * sum(good.pt, axis=1)
 * </pre>
 *
 * <p>Nothing is read or computed for a name until something of it is shown, so that names cost nothing.
 */
public final class Session {

    private static final Session SHARED = new Session();
    private static final Pattern KIND = Pattern.compile("[ \\t]*(?:class\\s+)?([A-Z]\\w*)[ \\t]*(\\(\\s*\\w*\\s*\\))?[ \\t]*:(?!=)(.*)", Pattern.DOTALL);

    /** More statements than this are not remembered. */
    private static final int MEMORY = 20_000;

    private final Map<String, Object> names = new LinkedHashMap<>();
    private final Lang lang = new Lang(names);
    private final List<Lang.Statement> done = new ArrayList<>();
    /** The names that statements made. */
    private final Set<String> made = new java.util.HashSet<>();
    private final Map<String, String> kinds = new LinkedHashMap<>();
    private final List<Runnable> told = new CopyOnWriteArrayList<>();

    /** The one of the console and the windows of Sphere. */
    public static Session shared() {
        return SHARED;
    }

    /** Says from which folder files are taken whose names do not say one: that of a console may change. */
    public static void folder(java.util.function.Supplier<Path> from) {
        Formats.folder = from;
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Running
    // ------------------------------------------------------------------------------------------------------------------

    /**
     * Runs statements, on lines or between semicolons, and gives the value of the last: {@code name = value} keeps a value,
     * {@code f(x) = value} a function, and {@code Jet(Momentum4D): tight = pt > 30} says what records of a name know.
     */
    public Object run(String text) {
        final Set<String> before = names().keySet();
        try {
            synchronized (this) {
                // what cannot be read is found before anything is done
                final List<Object> all = new ArrayList<>();
                for (String s : pieces(text)) {
                    all.add(isKind(s) ? s : Lang.statements(s));
                }
                Object last = null;
                for (Object o : all) {
                    last = o instanceof String s ? kind(s) : statements((List<?>) o);
                }
                return last;
            }
        } finally {
            // the statements before one that fails have made their names
            if (!before.equals(names().keySet()) || text.contains("=")) {
                changed();
            }
        }
    }

    /** The same, some values being known to it under names of their own, which mean again after it what they did before. */
    Object run(String text, Map<String, Object> lent) {
        final Map<String, Object> was = new LinkedHashMap<>();
        synchronized (this) {
            lent.forEach((k, v) -> {
                was.put(k, names.containsKey(k) ? names.get(k) : lent);
                names.put(k, v);
            });
        }
        try {
            return run(text);
        } finally {
            synchronized (this) {
                was.forEach((k, v) -> {
                    if (names.get(k) != lent.get(k)) {
                        // it was given another value on the way: that one stays
                    } else if (v == lent) {
                        names.remove(k);
                    } else {
                        names.put(k, v);
                    }
                });
            }
        }
    }

    /** Whether a text says what records of a name know: Jet(Momentum4D): tight = pt > 30. */
    static boolean isKind(String text) {
        return KIND.matcher(text).matches();
    }

    private String kind(String text) {
        final Matcher m = KIND.matcher(text);
        if (!m.matches()) {
            throw new IllegalStateException(text);
        }
        final String name = Behaviors.define(m.group(1) + (m.group(2) == null ? "" : m.group(2)) + ":" + m.group(3));
        kinds.put(name, text.strip());
        return name;
    }

    /** A text cut where a kind of record begins and where it ends: at the first line after it that is not set in. */
    private static List<String> pieces(String text) {
        final List<String> out = new ArrayList<>();
        final StringBuilder now = new StringBuilder();
        boolean kind = false;
        int depth = 0;
        for (String line : text.split("\\R", -1)) {
            final boolean begins = depth == 0 && isKind(line);
            if (begins || kind && !line.isBlank() && !Character.isWhitespace(line.charAt(0))) {
                if (!now.toString().isBlank()) {
                    out.add(now.toString());
                }
                now.setLength(0);
                kind = begins;
            }
            now.append(line).append('\n');
            if (!kind) {
                depth = Math.max(0, depth + depth(line));
            }
        }
        if (!now.toString().isBlank()) {
            out.add(now.toString());
        }
        return out;
    }

    /** How many more brackets a line opens than it closes, those in texts and remarks left out. */
    private static int depth(String line) {
        int d = 0;
        char quote = 0;
        for (int i = 0; i < line.length(); i++) {
            final char c = line.charAt(i);
            if (quote != 0) {
                if (c == '\\') {
                    i++;
                } else if (c == quote) {
                    quote = 0;
                }
            } else if (c == '"' || c == '\'') {
                quote = c;
            } else if (c == '#') {
                break;
            } else {
                d += "([{".indexOf(c) >= 0 ? 1 : ")]}".indexOf(c) >= 0 ? -1 : 0;
            }
        }
        return d;
    }

    private Object statements(List<?> all) {
        Object v = null;
        for (Object o : all) {
            final Lang.Statement s = (Lang.Statement) o;
            v = lang.evaluate(s.node());
            if (!s.makes().isEmpty()) {
                if (done.size() >= MEMORY) {
                    done.subList(0, MEMORY / 4).clear();
                }
                done.add(s);
                made.addAll(s.makes());
            }
        }
        return v;
    }

    /** A name means something from now on that no statement says. */
    private void unsaid(String name) {
        if (made.remove(name)) {
            done.add(new Lang.Statement("", List.of(name), Set.of(), null));
        }
    }

    /** The statements of a text, without the kinds of records in it. */
    private static List<Lang.Statement> parsed(String text) {
        final List<Lang.Statement> out = new ArrayList<>();
        for (String s : pieces(text)) {
            if (!isKind(s)) {
                out.addAll(Lang.statements(s));
            }
        }
        return out;
    }

    /**
     * The statements an expression stands on, those that made the names it uses and the names these use, in the order they were
     * run: with them it means the same anywhere else. The kinds of records they speak of come first.
     */
    public synchronized List<String> recipe(String expression) {
        final List<String> out = new ArrayList<>(behind(parsed(expression), Set.of()).stream().map(Lang.Statement::source).toList());
        final String all = String.join("\n", out) + "\n" + expression;
        kinds.forEach((k, v) -> {
            if (count(all, k) > 0) {
                out.add(0, v);
            }
        });
        return out;
    }

    /** The statements that others stand on, in the order they were run. */
    private List<Lang.Statement> behind(List<Lang.Statement> expression, Set<String> given) {
        final Set<String> wanted = new LinkedHashSet<>();
        final Set<String> own = new LinkedHashSet<>();
        int last = done.size();
        for (Lang.Statement s : expression) {
            for (String u : s.uses()) {
                if (!own.contains(u) && !(s.makes().contains(u) && count(s.source(), u) < 2)) {
                    wanted.add(u);
                }
            }
            own.addAll(s.makes());
        }
        if (!own.isEmpty()) {
            // when it is what was run last, what it made is not what it began with
            final List<Lang.Statement> mine = expression.stream().filter(s -> !s.makes().isEmpty()).toList();
            final int from = done.size() - mine.size();
            boolean same = from >= 0;
            for (int i = 0; same && i < mine.size(); i++) {
                same = done.get(from + i).source().equals(mine.get(i).source());
            }
            last = same ? from : last;
        }
        wanted.removeAll(given);
        final List<Lang.Statement> out = new ArrayList<>();
        for (int i = last - 1; i >= 0 && !wanted.isEmpty(); i--) {
            final Lang.Statement s = done.get(i);
            if (s.makes().stream().anyMatch(wanted::contains)) {
                // what it makes is not looked for before it, unless it uses it itself
                wanted.removeAll(s.makes());
                if (s.node() == null) {
                    continue;
                }
                final Set<String> uses = new LinkedHashSet<>(s.uses());
                if (s.makes().stream().allMatch(m -> count(s.source(), m) < 2)) {
                    uses.removeAll(s.makes());
                }
                wanted.addAll(uses);
                out.add(0, s);
            }
        }
        return out;
    }

    private static int count(String text, String word) {
        int n = 0;
        for (Matcher m = Pattern.compile("(?<![\\w.])" + Pattern.quote(word) + "(?!\\w)").matcher(text); m.find();) {
            n++;
        }
        return n;
    }

    /** The names and what they hold, in the order they were made. */
    public synchronized Map<String, Object> names() {
        return new LinkedHashMap<>(names);
    }

    public synchronized Object get(String name) {
        if (!names.containsKey(name)) {
            throw new IllegalArgumentException("nothing is named '" + name + "'");
        }
        return names.get(name);
    }

    public void put(String name, Object value) {
        if (!name.matches("[A-Za-z_]\\w*")) {
            throw new IllegalArgumentException("'" + name + "' is no name: letters, digits and _");
        }
        synchronized (this) {
            names.put(name, value);
            unsaid(name);
        }
        changed();
    }

    public void forget(Collection<String> some) {
        synchronized (this) {
            names.keySet().removeAll(new ArrayList<>(some));
            some.forEach(this::unsaid);
        }
        changed();
    }

    /** Called after a name is made, changed or forgotten. */
    public void listen(Runnable r) {
        told.add(r);
    }

    private void changed() {
        told.forEach(Runnable::run);
    }

    /** Runs a file of statements; # and // begin a remark. */
    public Object runFile(Path p) throws IOException {
        return run(Files.readString(p));
    }

    /** A name for something that has none: the first of x, x2, x3... that is free, or that of a file. */
    public synchronized String free(String like) {
        String s = like.replaceAll("\\W+", "_").replaceFirst("^(?=\\d)", "_");
        s = s.isEmpty() || s.equals("_") || Catalog.has(s) || Op.find(s) != null ? "x" : s;
        String n = s;
        for (int i = 2; names.containsKey(n); i++) {
            n = s + i;
        }
        return n;
    }

    // ------------------------------------------------------------------------------------------------------------------
    // What a value looks like
    // ------------------------------------------------------------------------------------------------------------------

    /** What a name holds, in a few words. */
    public static String kind(Object v) {
        return v instanceof Sheaf s ? s.typeText() : v == null ? "None" : v instanceof Lang.Function ? "function" : v instanceof List<?> l ? "list of " + l.size()
            : v instanceof Map<?, ?> m ? "record of " + m.size() : Lang.text(v);
    }

    /** The type of what a name holds, cut to so many characters: as {@link #kind}, but of a number or a text its type rather than itself. */
    public static String type(Object v, int cols) {
        if (v == null || v instanceof Sheaf || v instanceof Lang.Function || v instanceof List<?> || v instanceof Map<?, ?>) {
            return cut(kind(v), cols);
        }
        try {
            return Sheaf.of(v).typeText();
        } catch (IllegalArgumentException e) {
            // it is no element of an array
            return v.getClass().getSimpleName();
        }
    }

    /** What {@link #glimpse} says of an array that is still in a file, all of it or a part. */
    public static final String UNREAD = Show.UNREAD;

    /**
     * A value in one line of about so many characters, for those who list the names there are. It costs what naming the value
     * did, next to nothing: no file is read for it, and no more is computed than the numbers in that line.
     */
    public static String glimpse(Object v, int cols) {
        return switch (v) {
            case Sheaf s -> Show.glimpse(s.layout(), s.isSingle(), cols);
            case Layout.Tuple t -> several(t, "(", t.size() == 1 ? ",)" : ")", cols);
            case List<?> l -> several(l, "[", "]", cols);
            case Map<?, ?> m -> several(m.entrySet(), "{", "}", cols);
            case String s when s.length() > cols -> cut(Lang.text(s.substring(0, cols)), cols);
            case null, default -> cut(Lang.text(v), cols);
        };
    }

    private static String several(Collection<?> all, String open, String close, int cols) {
        final StringBuilder sb = new StringBuilder(open);
        for (Object o : all) {
            sb.append(sb.length() == 1 ? "" : ", ");
            if (sb.length() > cols - 8) {
                sb.append("...");
                break;
            }
            sb.append(o instanceof Map.Entry<?, ?> e ? e.getKey() + ": " + glimpse(e.getValue(), cols - sb.length() - 4) : glimpse(o, cols - sb.length() - 4));
        }
        return sb.append(close).toString();
    }

    /** A value in some lines: arrays as tables, texts as they are. */
    public static String shown(Object v, int rows, int cols, int digits) {
        return switch (v) {
            case Sheaf s -> s.show(rows, cols, digits) + (s.isSingle() ? "" : "\n" + cut(s.typeText(), cols * 3));
            case String s -> s;
            case List<?> l when !l.isEmpty() && l.stream().allMatch(e -> e instanceof Number || e instanceof Boolean || e instanceof List<?> || e instanceof Map<?, ?> || e instanceof Sheaf) && whole(l) != null
                -> shown(whole(l), rows, cols, digits);
            case Map<?, ?> m when m.size() > 1 || m.size() == 1 && Lang.text(m).length() > cols -> {
                final StringBuilder sb = new StringBuilder();
                final StringBuilder below = new StringBuilder();
                final int wide = m.keySet().stream().mapToInt(k -> String.valueOf(k).length()).max().orElse(0);
                m.forEach((k, x) -> {
                    final List<?> l = x instanceof List<?> a ? a : x instanceof Map<?, ?> a ? table(a) : null;
                    if (l != null && l.size() > 1 && l.stream().allMatch(e -> e instanceof Map<?, ?>) && whole(l) != null) {
                        // records are read better under one another
                        below.append("\n\n").append(k).append('\n').append(whole(l).show(rows, cols, digits));
                    } else if (x instanceof Map<?, ?> a && Lang.text(a).length() > cols) {
                        below.append("\n\n").append(k).append("\n  ").append(shown(a, rows, cols - 2, digits).replace("\n", "\n  ").replace("\n  \n", "\n\n"));
                    } else {
                        sb.append(sb.isEmpty() ? "" : "\n").append(String.valueOf(k)).append(" ".repeat(wide - String.valueOf(k).length() + 2))
                            .append(cut(x instanceof String s ? s : Lang.text(x), cols * 2));
                    }
                });
                yield sb.append(below).toString().strip();
            }
            case null -> "";
            default -> Lang.text(v);
        };
    }

    /** Records under names of their own, all with the same fields, as rows that begin with their names; null when they are no such thing. */
    private static List<?> table(Map<?, ?> m) {
        final Set<?> fields = m.values().stream().findFirst().orElse(null) instanceof Map<?, ?> first ? first.keySet() : Set.of();
        if (m.size() < 2 || fields.isEmpty() || fields.contains("name") || !m.values().stream().allMatch(v -> v instanceof Map<?, ?> r && r.keySet().equals(fields))) {
            return null;
        }
        final List<Object> out = new ArrayList<>();
        m.forEach((k, v) -> {
            final Map<String, Object> row = new LinkedHashMap<>();
            row.put("name", String.valueOf(k));
            ((Map<?, ?>) v).forEach((f, x) -> row.put(String.valueOf(f), x instanceof List<?> || x instanceof Map<?, ?> ? Lang.text(x) : x));
            out.add(row);
        });
        return out;
    }

    /** The names that the last statement of a text makes; that of a kind of record it ends with. */
    public static List<String> makes(String text) {
        final List<String> all = pieces(text);
        if (all.isEmpty()) {
            return List.of();
        }
        final String last = all.get(all.size() - 1);
        if (isKind(last)) {
            final Matcher m = KIND.matcher(last);
            return m.matches() ? List.of(m.group(1)) : List.of();
        }
        final List<Lang.Statement> s = Lang.statements(last);
        return s.isEmpty() ? List.of() : s.get(s.size() - 1).makes();
    }

    private static Sheaf whole(List<?> l) {
        try {
            return Sheaf.of(l);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static String cut(String s, int n) {
        return s.length() <= n ? s : s.substring(0, n - 3) + "...";
    }

    // ------------------------------------------------------------------------------------------------------------------
    // What could come next
    // ------------------------------------------------------------------------------------------------------------------

    /** Something that can be written at a place: what is put there, in place of how many characters before, and a few words on it. */
    public record Suggestion(String text, int instead, String about) {
    }

    /** What can be written at a place of a text: names, functions, the fields of what is before a dot. */
    public List<Suggestion> complete(String text, int caret) {
        final String before = text.substring(0, Math.min(caret, text.length()));
        final Matcher column = Pattern.compile("([\\w.]+(?:\\[[^\\[\\]]*])*)\\[\\s*[\"']([^\"']*)$").matcher(before);
        if (column.find()) {
            final Map<String, String> of = fields(column.group(1));
            return of == null ? List.of() : some(column.group(2), of, column.group(2).length());
        }
        final Matcher part = Pattern.compile("((?:[A-Za-z_]\\w*)(?:\\.\\w+|\\[[^\\[\\]]*])*)\\.(\\w*)$").matcher(before);
        if (part.find()) {
            final Map<String, String> of = fields(part.group(1));
            final Map<String, String> all = of == null ? new LinkedHashMap<>() : new LinkedHashMap<>(of);
            final String family = part.group(1) + ".";
            for (Catalog.Entry e : Catalog.all()) {
                if (e.name.startsWith(family)) {
                    all.put(e.name.substring(family.length()) + "(", e.help);
                }
            }
            if (of != null) {
                for (Catalog.Entry e : Catalog.all()) {
                    if (e.signature.startsWith("array") && !e.name.contains(".")) {
                        all.putIfAbsent(e.name + "(", e.help);
                    }
                }
            }
            return some(part.group(2), all, part.group(2).length());
        }
        final Matcher word = Pattern.compile("([A-Za-z_]\\w*)$").matcher(before);
        if (!word.find()) {
            return List.of();
        }
        final Map<String, String> all = new LinkedHashMap<>();
        names().forEach((k, v) -> all.put(k, kind(v)));
        for (Catalog.Entry e : Catalog.all()) {
            all.putIfAbsent(e.name + "(", e.help);
        }
        Op.all().forEach(o -> {
            if (o.name.matches("[A-Za-z_]\\w*")) {
                all.putIfAbsent(o.name + "(", "number by number");
            }
        });
        Behaviors.all().forEach((k, v) -> all.putIfAbsent(k + "(", "a kind of record"));
        return some(word.group(1), all, word.group(1).length());
    }

    /** The fields of an expression that only names things, found through its type; null when it is no array. */
    private Map<String, String> fields(String expression) {
        final Map<String, String> out = new LinkedHashMap<>();
        try {
            Object v;
            synchronized (this) {
                v = Probe.harmless(() -> lang.run(expression.replaceAll("\\[[^\\[\\]\"']*]", "[:0]")));
            }
            if (v instanceof List<?> l) {
                v = Sheaf.of(l);
            }
            if (v instanceof Sheaf s) {
                final Type t = inner(s.type());
                if (t instanceof Type.Rec r) {
                    for (int i = 0; i < r.types().size(); i++) {
                        out.put(r.names() == null ? Integer.toString(i) : r.names().get(i), cut(r.types().get(i).text(), 90));
                    }
                    Behaviors.names(r).forEach((n, what) -> out.putIfAbsent(n.replace("()", "("), what));
                }
            } else if (v instanceof Map<?, ?> m) {
                m.forEach((k, x) -> out.put(String.valueOf(k), kind(x)));
            } else {
                return null;
            }
            return out;
        } catch (RuntimeException e) {
            // nothing is known of it: nothing is suggested
            return null;
        }
    }

    private static Type inner(Type t) {
        Type x = t;
        while (true) {
            switch (x) {
                case Type.ListOf l -> x = l.of();
                case Type.Opt o -> x = o.of();
                default -> {
                    return x;
                }
            }
        }
    }

    private static List<Suggestion> some(String begun, Map<String, String> all, int instead) {
        final List<Suggestion> first = new ArrayList<>();
        final List<Suggestion> then = new ArrayList<>();
        final String b = begun.toLowerCase(Locale.ROOT);
        all.forEach((k, v) -> {
            final String s = k.toLowerCase(Locale.ROOT);
            if (s.startsWith(b)) {
                first.add(new Suggestion(k, instead, v));
            } else if (b.length() > 1 && s.contains(b)) {
                then.add(new Suggestion(k, instead, v));
            }
        });
        first.addAll(then);
        return first;
    }

    // ------------------------------------------------------------------------------------------------------------------
    // What there is to know
    // ------------------------------------------------------------------------------------------------------------------

    /**
     * The columns of files that an expression stands on, by the names of the arrays that hold these files, or by the files that
     * it opens itself; whether they were read already does not matter. Nothing is read for this and nothing is written: the
     * statements that made what it uses are done again on arrays without elements, from where the files were opened.
     */
    public Map<String, List<String>> needs(String expression) {
        return needs(expression, Map.of());
    }

    /** The same, some values being known to the expression under names of their own. */
    Map<String, List<String>> needs(String expression, Map<String, Object> lent) {
        for (String s : pieces(expression)) {
            if (isKind(s)) {
                synchronized (this) {
                    if (!kinds.containsValue(s.strip())) {
                        kind(s);
                    }
                }
            }
        }
        final List<Lang.Statement> last = parsed(expression);
        final List<Lang.Statement> before;
        final Map<String, Object> now;
        synchronized (this) {
            before = behind(last, lent.keySet());
            now = names();
        }
        now.putAll(lent);
        final Map<String, Integer> times = new java.util.HashMap<>();
        java.util.stream.Stream.concat(before.stream(), last.stream()).forEach(s -> s.makes().forEach(m -> times.merge(m, 1, Integer::sum)));
        // the names whose values come from files
        final Set<String> stored = new java.util.HashSet<>();
        now.forEach((k, v) -> {
            if (!times.containsKey(k) && v instanceof Sheaf s && Probe.isStored(s.layout())) {
                stored.add(k);
            }
        });
        final Map<String, Sheaf> files = new LinkedHashMap<>();
        final List<Lang.Statement> again = new ArrayList<>();
        for (Lang.Statement s : before) {
            // what was made once is there still
            final boolean there = s.makes().stream().allMatch(m -> times.get(m) == 1 && now.containsKey(m));
            final boolean from = s.uses().stream().anyMatch(u -> stored.contains(u) || Catalog.reads(u) && !now.containsKey(u));
            if (from) {
                stored.addAll(s.makes());
            }
            if (there && from && s.opens() && now.get(s.makes().get(0)) instanceof Sheaf x) {
                files.put(s.makes().get(0), x);
            } else if (from || !there) {
                again.add(s);
            }
        }
        again.addAll(last);
        final Set<String> uses = new java.util.HashSet<>();
        final Set<String> anew = new java.util.HashSet<>();
        again.forEach(s -> {
            uses.addAll(s.uses());
            anew.addAll(s.makes());
        });
        now.forEach((k, v) -> {
            if (v instanceof Sheaf s && stored.contains(k) && uses.contains(k) && !anew.contains(k)) {
                files.put(k, s);
            }
        });
        // arrays in memory that are as long go with these
        final Set<Integer> lengths = new java.util.HashSet<>();
        files.values().stream().filter(s -> !s.isSingle()).forEach(s -> lengths.add(s.length()));
        now.forEach((k, v) -> {
            if (v instanceof Sheaf s && !stored.contains(k) && uses.contains(k) && !anew.contains(k) && !s.isSingle() && lengths.contains(s.length())) {
                files.put(k, s);
            }
        });
        return Probe.needs(files, x -> {
            final Map<String, Object> m = new LinkedHashMap<>(now);
            m.putAll(x);
            final Lang in = new Lang(m);
            Object v = null;
            for (Lang.Statement s : again) {
                v = in.evaluate(s.node());
                if (s.opens()) {
                    Probe.called(v, s.makes().get(0));
                }
            }
            return v;
        });
    }

    /** How a function is written and what it does; a kind of record with what it knows. */
    public static String about(String name) {
        final Catalog.Entry e = Catalog.find(name);
        if (e != null) {
            return e.written() + "\n    " + e.help;
        }
        if (Behaviors.has(name)) {
            final String text = Behaviors.all().get(name);
            return name + ", a kind of record" + (text.isEmpty() ? "" : ": " + text) + "\n    knows " + String.join(", ", Behaviors.names(name));
        }
        final Op o = Op.find(name);
        if (o != null) {
            return o.name + (o.arity == 1 ? "(x)" : o.arity == 2 ? "(x, y)" : "(x, y, z)") + "\n    number by number, with lists and records brought together";
        }
        throw new IllegalArgumentException("nothing is named '" + name + "'" + Catalog.near(name));
    }
}
