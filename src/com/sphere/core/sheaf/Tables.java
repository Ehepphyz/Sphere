package com.sphere.core.sheaf;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;


/**
 * Nested arrays as flat tables, and back. A table is an array too, of records without lists: a row for each innermost element,
 * the places of the lists it is in first. Columns whose lists do not have the same lengths are joined level by level: since the
 * places in a list are always 0, 1, 2... two lists have in common as many elements as the shorter one, together as many as
 * the longer one, and no key is ever looked up. What came from where is noted, so that a table, whole or cut, can be made
 * nested again.
 */
final class Tables {

    private Tables() {
    }

    // ------------------------------------------------------------------------------------------------------------------
    // From lists to rows
    // ------------------------------------------------------------------------------------------------------------------

    /** Where the elements of a level are in the next one: lists, found through an index when they may be missing. */
    private record Step(Index where, Spans spans) {
        /** The list of an element, or -1. */
        int list(int p) {
            return p < 0 ? Index.NOWHERE : where == null ? p : where.at(p);
        }
    }

    /** A column, and the lists it is in. */
    private record Leaf(String name, Layout values, List<Step> chain) {
    }

    private static void leaves(Layout x, String path, List<Step> chain, String sep, List<Leaf> out) {
        final Type t = x.type();
        final Type r = t instanceof Type.Opt o ? o.of() : t;
        if (r instanceof Type.Rec k && !k.types().isEmpty()) {
            for (String f : r.fields()) {
                leaves(Slicer.field(x, f), path.isEmpty() ? f : path + sep + f, chain, sep, out);
            }
        } else if (r instanceof Type.ListOf) {
            final Layout y = x.now();
            final Layout.Lists l = (Layout.Lists) (y instanceof Layout.Options o ? o.content.now() : y);
            final List<Step> c = new ArrayList<>(chain);
            c.add(new Step(y instanceof Layout.Options o ? o.index : null, l.spans));
            leaves(l.content, path, c, sep, out);
        } else {
            out.add(new Leaf(path, x, chain));
        }
    }

    private static final List<String> HOWS = java.util.Arrays.asList("inner", "outer", "left", "right", null);

    /**
     * One table; or, when {@code how} is null, one for each way the lists of the columns nest. An inner one has the elements all
     * columns have; an outer one loses nothing, and even a list without elements has a row; a left one has every element of
     * the first column with what the others have at its places, and a right one does the same for the last.
     *
     * @param levels    names of the columns of places, from the outermost
     * @param anonymous the name of a column that has none
     */
    static List<Sheaf> flat(Sheaf array, String how, List<String> levels, String anonymous, String sep) {
        if (!HOWS.contains(how)) {
            throw new IllegalArgumentException("tables are joined as \"inner\", \"outer\", \"left\", \"right\", or not when it is None: not \"" + how + "\"");
        }
        final Layout x = array.layout();
        final List<Leaf> all = new ArrayList<>();
        leaves(x, "", List.of(), sep, all);
        if (all.isEmpty()) {
            return List.of(noted(new Layout.Fields(List.of(level(0, levels, Set.of())), List.of(places(identity(x.length), false)), x.length, Meta.NONE), 1,
                Map.of(), x.length, null, List.of()));
        }
        final List<List<Leaf>> groups = new ArrayList<>();
        if (how == null) {
            for (Leaf f : all) {
                List<Leaf> with = null;
                for (List<Leaf> g : groups) {
                    with = with == null && same(g.get(0).chain, f.chain, x.length) ? g : with;
                }
                if (with == null) {
                    with = new ArrayList<>();
                    groups.add(with);
                }
                with.add(f);
            }
        } else {
            groups.add(all);
        }
        final List<Sheaf> out = new ArrayList<>();
        final Layout y = x.now();
        final boolean inside = (y instanceof Layout.Options o ? o.content.now() : y) instanceof Layout.Lists;
        for (List<Leaf> g : groups) {
            final Sheaf t = joined(g, x.length, how == null ? "inner" : how, levels, anonymous);
            if (inside && t.notes().get("table") instanceof Map<?, ?> said) {
                // it was lists of records, not records of lists
                final Map<String, Object> m = new LinkedHashMap<>();
                said.forEach((k, v) -> m.put(k.toString(), v));
                m.put("inside", true);
                out.add(Sheaf.of(t.layout()).noting(Map.of("table", m)));
            } else {
                out.add(t);
            }
        }
        return out;
    }

    /** Whether lists nest in the same way. */
    private static boolean same(List<Step> a, List<Step> b, int n) {
        if (a.size() != b.size()) {
            return false;
        }
        int[] p = identity(n);
        int[] q = p;
        for (int k = 0; k < a.size(); k++) {
            final Step s = a.get(k);
            final Step t = b.get(k);
            if (s == t) {
                p = next(s, p);
                q = p == q ? p : next(t, q);
                continue;
            }
            for (int i = 0; i < p.length; i++) {
                final int l = s.list(p[i]);
                final int m = t.list(q[i]);
                if (l < 0 != m < 0 || l >= 0 && s.spans.length(l) != t.spans.length(m)) {
                    return false;
                }
            }
            p = next(s, p);
            q = next(t, q);
        }
        return true;
    }

    private static int[] next(Step s, int[] at) {
        int n = 0;
        for (int p : at) {
            final int l = s.list(p);
            n = Math.addExact(n, l < 0 ? 0 : s.spans.length(l));
        }
        final int[] out = new int[n];
        int k = 0;
        for (int p : at) {
            final int l = s.list(p);
            for (int e = l < 0 ? 0 : s.spans.lo(l), end = l < 0 ? 0 : s.spans.hi(l); e < end; e++) {
                out[k++] = e;
            }
        }
        return out;
    }

    private static int[] identity(int n) {
        final int[] a = new int[n];
        for (int i = 0; i < n; i++) {
            a[i] = i;
        }
        return a;
    }

    private static String level(int k, List<String> levels, Set<String> taken) {
        String s = levels != null && k < levels.size() ? levels.get(k) : "sub".repeat(k) + "entry";
        while (taken.contains(s)) {
            s = "_" + s;
        }
        return s;
    }

    private static Layout places(int[] at, boolean some) {
        final long[] v = new long[at.length];
        for (int i = 0; i < v.length; i++) {
            v[i] = at[i];
        }
        final Layout x = new Layout.Numbers(Column.of(v));
        return some ? Layout.options(Index.fill(at.length, i -> at[i] < 0 ? Index.NOWHERE : i), x) : x;
    }

    /**
     * What a table says of itself: which columns are places, how deep each of the others is, and which are missing in some rows
     * only because of the join.
     */
    private static Sheaf noted(Layout.Fields x, int levels, Map<String, Object> depth, int length, String anonymous, List<Object> whole) {
        final Map<String, Object> m = new LinkedHashMap<>();
        m.put("index", new ArrayList<>(x.names.subList(0, levels)));
        m.put("levels", depth);
        m.put("length", (long) length);
        if (!whole.isEmpty()) {
            m.put("whole", whole);
        }
        if (anonymous != null) {
            m.put("anonymous", anonymous);
        }
        return Sheaf.of(x).noting(Map.of("table", m));
    }

    private static Sheaf joined(List<Leaf> columns, int n, String how, List<String> levels, String anonymous) {
        final List<List<Step>> chains = new ArrayList<>();
        int depth = 0;
        for (Leaf f : columns) {
            if (chains.stream().noneMatch(c -> alike(c, f.chain))) {
                chains.add(f.chain);
            }
            depth = Math.max(depth, f.chain.size());
        }
        final int k = chains.size();
        final int[][] at = new int[k][];
        java.util.Arrays.fill(at, identity(n));
        final List<int[]> place = new ArrayList<>();
        place.add(at[0]);
        int rows = n;
        final int only = how.equals("left") ? 0 : how.equals("right") ? columns.size() - 1 : -1;
        int first = -1;
        for (int c = 0; c < k && only >= 0; c++) {
            first = alike(chains.get(c), columns.get(only).chain) ? c : first;
        }
        final int main = first;
        for (int d = 0; d < depth; d++) {
            final int level = d;
            final int before = rows;
            // below the elements of the one column all of whose are kept, only what leads to a value is
            final boolean below = main >= 0 && chains.get(main).size() <= level;
            final int[] end = new int[before + 1];
            final boolean[] bare = new boolean[before];
            Par.loop(before, 1 << 14, (lo, hi) -> {
                for (int r = lo; r < hi; r++) {
                    end[r + 1] = many(chains, at, level, r, how, main, below, bare);
                }
            });
            long total = 0;
            for (int r = 0; r < before; r++) {
                total += end[r + 1];
                if (total > Integer.MAX_VALUE - 8) {
                    throw Spans.tooMany();
                }
                end[r + 1] = (int) total;
            }
            rows = (int) total;
            final int[] parent = new int[rows];
            final int[] local = new int[rows];
            Par.loop(before, 1 << 12, (lo, hi) -> {
                for (int r = lo; r < hi; r++) {
                    int p = 0;
                    for (int e = end[r]; e < end[r + 1]; e++, p++) {
                        while (below && !bare[r] && !leads(chains, at, level, r, p)) {
                            p++;
                        }
                        parent[e] = r;
                        local[e] = bare[r] ? Index.NOWHERE : p;
                    }
                }
            });
            for (int i = 0; i < place.size(); i++) {
                place.set(i, taken(place.get(i), parent));
            }
            place.add(local);
            for (int c = 0; c < k; c++) {
                final int[] old = at[c];
                if (chains.get(c).size() <= level) {
                    at[c] = taken(old, parent);
                    continue;
                }
                final Step s = chains.get(c).get(level);
                final int[] now = new int[rows];
                Par.loop(rows, 1 << 14, (lo, hi) -> {
                    for (int e = lo; e < hi; e++) {
                        final int l = s.list(old[parent[e]]);
                        now[e] = l >= 0 && local[e] >= 0 && local[e] < s.spans.length(l) ? s.spans.lo(l) + local[e] : Index.NOWHERE;
                    }
                });
                at[c] = now;
            }
        }
        final boolean some = k > 1 && !how.equals("inner");
        final Set<String> taken = new HashSet<>();
        columns.forEach(f -> taken.add(f.name.isEmpty() ? anonymous : f.name));
        final List<String> names = new ArrayList<>();
        final List<Layout> out = new ArrayList<>();
        for (int i = 0; i < place.size(); i++) {
            final int l = i;
            names.add(level(i, levels, taken));
            out.add(places(place.get(i), i > 0 && some && chains.stream().anyMatch(c -> c.size() < l)));
        }
        final Map<String, Object> deep = new LinkedHashMap<>();
        final List<Object> whole = new ArrayList<>();
        for (Leaf f : columns) {
            int c = 0;
            while (!alike(chains.get(c), f.chain)) {
                c++;
            }
            final Index where = Index.of(at[c]);
            names.add(f.name.isEmpty() ? anonymous : f.name);
            out.add(some ? Layout.options(where, f.values) : f.values.take(where));
            deep.put(names.get(names.size() - 1), (long) f.chain.size() + 1);
            if (some && !(f.values.type() instanceof Type.Opt)) {
                whole.add(names.get(names.size() - 1));
            }
        }
        return noted(new Layout.Fields(names, out, rows, Meta.NONE), place.size(), deep, n, columns.size() == 1 && columns.get(0).name.isEmpty() ? anonymous : null, whole);
    }

    private static boolean alike(List<Step> a, List<Step> b) {
        if (a.size() != b.size()) {
            return false;
        }
        for (int i = 0; i < a.size(); i++) {
            if (a.get(i) != b.get(i)) {
                return false;
            }
        }
        return true;
    }

    private static int[] taken(int[] a, int[] at) {
        final int[] out = new int[at.length];
        Par.loop(at.length, 1 << 15, (lo, hi) -> {
            for (int i = lo; i < hi; i++) {
                out[i] = a[at[i]];
            }
        });
        return out;
    }

    /** How many rows a row becomes one level deeper; one with nothing at that level is marked. */
    private static int many(List<List<Step>> chains, int[][] at, int level, int r, String how, int main, boolean below, boolean[] bare) {
        int least = Integer.MAX_VALUE;
        int most = 0;
        boolean above = false;
        for (int c = 0; c < chains.size(); c++) {
            if (main >= 0 && c != main && !below) {
                continue;
            }
            if (chains.get(c).size() > level) {
                final Step s = chains.get(c).get(level);
                final int l = s.list(at[c][r]);
                final int n = l < 0 ? 0 : s.spans.length(l);
                least = Math.min(least, n);
                most = Math.max(most, n);
            } else if (main < 0 || c == main) {
                above |= at[c][r] >= 0;
            }
        }
        if (how.equals("inner")) {
            return least == Integer.MAX_VALUE ? 0 : least;
        }
        if (below) {
            int n = 0;
            for (int p = 0; p < most; p++) {
                n += leads(chains, at, level, r, p) ? 1 : 0;
            }
            most = n;
        }
        if (most == 0 && above) {
            bare[r] = true;
            return 1;
        }
        return most;
    }

    /** Whether a column has a value at or below the place p in the lists of a row. */
    private static boolean leads(List<List<Step>> chains, int[][] at, int level, int r, int p) {
        for (int c = 0; c < chains.size(); c++) {
            if (chains.get(c).size() > level) {
                final Step s = chains.get(c).get(level);
                final int l = s.list(at[c][r]);
                if (l >= 0 && p < s.spans.length(l) && any(chains.get(c), level + 1, s.spans.lo(l) + p)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean any(List<Step> chain, int level, int p) {
        if (level == chain.size()) {
            return true;
        }
        final Step s = chain.get(level);
        final int l = s.list(p);
        for (int e = l < 0 ? 0 : s.spans.lo(l), end = l < 0 ? 0 : s.spans.hi(l); e < end; e++) {
            if (any(chain, level + 1, e)) {
                return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------------------------------------------------------------
    // From rows to lists
    // ------------------------------------------------------------------------------------------------------------------

    /** Columns by the names their own are made of, each with how deep it is. */
    private static final class Tree {
        final Map<String, Tree> in = new LinkedHashMap<>();
        Layout values;
        int level;

        int least() {
            int m = values == null ? Integer.MAX_VALUE : level;
            for (Tree t : in.values()) {
                m = Math.min(m, t.least());
            }
            return m;
        }

        void put(String name, String sep, Layout x, int depth) {
            Tree t = this;
            final List<String> path = new ArrayList<>();
            int from = 0;
            for (int p; !sep.isEmpty() && (p = name.indexOf(sep, from)) > from && p + sep.length() < name.length(); from = p + sep.length()) {
                path.add(name.substring(from, p));
            }
            path.add(name.substring(from));
            for (int i = 0; i < path.size(); i++) {
                if (t.values != null) {
                    // a value has no parts: the name stays whole
                    in.computeIfAbsent(name, q -> new Tree()).set(x, depth);
                    return;
                }
                t = t.in.computeIfAbsent(path.get(i), q -> new Tree());
            }
            if (t.values != null || !t.in.isEmpty()) {
                t = in.computeIfAbsent(name, q -> new Tree());
            }
            t.set(x, depth);
        }

        private void set(Layout x, int depth) {
            values = x;
            level = depth;
        }
    }

    /** Columns named {@code a.b} as records in records. */
    static Layout.Fields folded(List<String> names, List<Layout> columns, int n, String sep) {
        final Tree t = new Tree();
        for (int i = 0; i < names.size(); i++) {
            t.put(names.get(i), sep, columns.get(i), 1);
        }
        return (Layout.Fields) folded(t, n);
    }

    private static Layout folded(Tree t, int n) {
        if (t.values != null) {
            return t.values;
        }
        final Map<String, Layout> m = new LinkedHashMap<>();
        t.in.forEach((k, v) -> m.put(k, folded(v, n)));
        return new Layout.Fields(List.copyOf(m.keySet()), List.copyOf(m.values()), n, Meta.NONE);
    }

    /**
     * The nested array of a table: rows of the same places are in the same list. A list stays at its place: one that no row is
     * in is empty, and what is there once for each list is missing for it. Innermost elements that no row has were cut, and
     * leave no gap.
     */
    static Sheaf nested(Sheaf table, List<String> index, Map<?, ?> levels, Integer length, String sep) {
        final Map<?, ?> said = table.notes().get("table") instanceof Map<?, ?> m ? m : Map.of();
        final List<String> all = table.type() instanceof Type.Rec r && r.names() != null ? r.names() : null;
        if (all == null) {
            throw new IllegalArgumentException("a table is an array of records, not " + table.typeText());
        }
        List<String> keys = index;
        if (keys == null && said.get("index") instanceof List<?> l) {
            keys = l.stream().map(Object::toString).filter(all::contains).toList();
        }
        if (keys == null) {
            keys = new ArrayList<>();
            for (String s = "entry"; all.contains(s); s = "sub" + s) {
                keys.add(s);
            }
        }
        if (keys.isEmpty()) {
            throw new IllegalArgumentException("which columns say where each row goes? index=[\"entry\", ...] names them, from the outermost");
        }
        final Map<String, Integer> deep = new LinkedHashMap<>();
        for (String s : all) {
            if (!keys.contains(s)) {
                final Object d = levels != null && levels.containsKey(s) ? levels.get(s) : said.get("levels") instanceof Map<?, ?> m ? m.get(s) : null;
                deep.put(s, d instanceof Number k ? Math.max(1, Math.min(k.intValue(), keys.size())) : keys.size());
            }
        }
        // rows in the order of their places; missing ones say that a list has no element
        Layout x = table.layout();
        final List<long[]> key = new ArrayList<>();
        for (String s : keys) {
            key.add(key(Slicer.field(x, s), s));
        }
        final int n = x.length;
        if (!sorted(key, n)) {
            // by the last place first: each order keeps the one before among equals
            Index by = Index.identity(n);
            for (int k = key.size() - 1; k >= 0; k--) {
                by = by.take(Order.order(new Layout.Numbers(Column.of(key.get(k)).take(by)), false));
            }
            x = x.take(by);
            for (int k = 0; k < key.size(); k++) {
                key.set(k, Column.of(key.get(k)).take(by).longs());
            }
        }
        final long[] first = key.get(0);
        final long most = n == 0 ? 0 : first[n - 1] + 1;
        if (n > 0 && first[0] < 0) {
            throw new IllegalArgumentException("a row has no entry (column '" + keys.get(0) + "')");
        }
        final long entries = length != null ? length : said.get("length") instanceof Number l ? Math.max(l.longValue(), most) : most;
        if (entries < most) {
            throw new IllegalArgumentException("there are rows of entry " + (most - 1) + ", and " + entries + " entries");
        }
        if (entries > Integer.MAX_VALUE - 8) {
            throw Spans.tooMany();
        }
        // for each level the first row that each of its elements has, or none, and the lists they are in; the element of a row
        final List<int[]> starts = new ArrayList<>();
        final List<Spans> spans = new ArrayList<>();
        int[] of = new int[n];
        int[] at = new int[(int) entries];
        java.util.Arrays.fill(at, Index.NOWHERE);
        for (int r = n - 1; r >= 0; r--) {
            of[r] = (int) first[r];
            at[of[r]] = r;
        }
        starts.add(at);
        for (int k = 1; k < key.size(); k++) {
            final boolean last = k == key.size() - 1;
            final long[] local = key.get(k);
            final int[] o = new int[at.length + 1];
            for (int r = 0; r < n; r++) {
                if (of[r] >= 0 && local[r] >= 0) {
                    final long many = last ? o[of[r] + 1] + 1L : local[r] + 1;
                    if (many > Integer.MAX_VALUE - 8) {
                        throw Spans.tooMany();
                    }
                    o[of[r] + 1] = Math.max(o[of[r] + 1], (int) many);
                }
            }
            for (int i = 0; i < at.length; i++) {
                o[i + 1] = Math.addExact(o[i + 1], o[i]);
            }
            final int[] next = new int[o[at.length]];
            java.util.Arrays.fill(next, Index.NOWHERE);
            final int[] now = new int[n];
            for (int r = 0, before = Index.NOWHERE, place = 0; r < n; r++) {
                now[r] = Index.NOWHERE;
                if (of[r] >= 0 && local[r] >= 0) {
                    place = of[r] == before ? place + 1 : 0;
                    before = of[r];
                    now[r] = o[of[r]] + (last ? place : (int) local[r]);
                    next[now[r]] = next[now[r]] < 0 ? r : next[now[r]];
                }
            }
            spans.add(Spans.offsets(o));
            starts.add(next);
            of = now;
            at = next;
        }
        final Tree tree = new Tree();
        for (Map.Entry<String, Integer> e : deep.entrySet()) {
            final Layout c = Slicer.field(x, e.getKey());
            final Index rows = Index.of(starts.get(e.getValue() - 1));
            Layout v = !rows.isTotal() ? Layout.options(rows, c) : rows.isIdentity(n) ? c : c.take(rows);
            if (said.get("whole") instanceof List<?> w && w.contains(e.getKey()) && v.now() instanceof Layout.Options o && o.index.isTotal()) {
                v = o.present();
            }
            tree.put(e.getKey(), sep, v, e.getValue());
        }
        if (tree.in.isEmpty()) {
            return Sheaf.of(new Layout.Fields(List.of(), List.of(), (int) entries, Meta.NONE));
        }
        final Object anonymous = said.get("anonymous");
        final boolean one = anonymous != null && tree.in.size() == 1 && tree.in.containsKey(anonymous.toString());
        if (keys.size() > 1 && !one && (levels == null && said.isEmpty() || Boolean.TRUE.equals(said.get("inside")))) {
            // rows are all that is known of a table of others: a list of them for each entry
            return Sheaf.of(lists(tree, 1, spans, (int) entries, starts));
        }
        // at the top each has its own lists
        final Map<String, Layout> m = new LinkedHashMap<>();
        tree.in.forEach((s, t) -> m.put(s, lists(t, 1, spans, (int) entries, starts)));
        return Sheaf.of(one ? m.get(anonymous.toString())
            : new Layout.Fields(List.copyOf(m.keySet()), List.copyOf(m.values()), (int) entries, Meta.NONE));
    }

    /** What is in a name, in the lists it is in below a level; several of the same depth are one list of records. */
    private static Layout lists(Tree t, int level, List<Spans> spans, int n, List<int[]> starts) {
        final int least = t.least();
        if (least > level && level <= spans.size()) {
            final Spans s = spans.get(level - 1);
            return new Layout.Lists(s, lists(t, level + 1, spans, starts.get(level).length, starts));
        }
        if (t.values != null) {
            return t.values;
        }
        final Map<String, Layout> m = new LinkedHashMap<>();
        t.in.forEach((k, v) -> m.put(k, lists(v, level, spans, n, starts)));
        return new Layout.Fields(List.copyOf(m.keySet()), List.copyOf(m.values()), n, Meta.NONE);
    }

    private static long[] key(Layout x, String name) {
        final Layout y = x.now();
        final Layout c = y instanceof Layout.Options o ? o.content.now() : y;
        if (!(c instanceof Layout.Numbers v) || !v.column.type.isInteger()) {
            throw new IllegalArgumentException("the column '" + name + "' says where rows go: it is of integers, not " + x.type().text());
        }
        final long[] all = v.column.longs();
        if (!(y instanceof Layout.Options o)) {
            return all;
        }
        final long[] out = new long[y.length];
        for (int i = 0; i < out.length; i++) {
            out[i] = o.index.at(i) < 0 ? -1 : all[o.index.at(i)];
        }
        return out;
    }

    private static boolean sorted(List<long[]> key, int n) {
        for (int r = 1; r < n; r++) {
            for (long[] k : key) {
                if (k[r] != k[r - 1]) {
                    if (k[r] < k[r - 1]) {
                        return false;
                    }
                    break;
                }
            }
        }
        return true;
    }


    // ------------------------------------------------------------------------------------------------------------------
    // Values and row splits
    // ------------------------------------------------------------------------------------------------------------------

    /** The innermost values and where each level of lists is cut, from the outermost, as libraries of tensors keep them. */
    static Map<String, Object> splits(Layout x) {
        final List<Object> splits = new ArrayList<>();
        Layout y = x.now();
        while (y instanceof Layout.Lists l && !y.type().isDense()) {
            final Layout.Lists p = l.packed();
            splits.add(Sheaf.of(new Layout.Numbers(Column.of(DType.INT32, p.spans.packedOffsets()).cast(DType.INT64))));
            y = p.content.now();
        }
        if (!y.type().isDense()) {
            throw new IllegalArgumentException("a ragged tensor is of numbers in lists: " + x.type().text() + " has "
                + (y instanceof Layout.Options ? "missing values (fill_none gives them one)" : y.type().text() + " in it"));
        }
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put("values", Sheaf.of(y));
        out.put("row_splits", splits);
        return out;
    }

    static Layout unsplit(Layout values, List<Sheaf> splits) {
        Layout x = values;
        for (int k = splits.size() - 1; k >= 0; k--) {
            final Layout s = splits.get(k).layout().now();
            if (!(s instanceof Layout.Numbers v) || !v.column.type.isInteger() || s.length == 0) {
                throw new IllegalArgumentException("row splits are integers, the first of them 0: not " + splits.get(k).typeText());
            }
            final int[] o = v.column.cast(DType.INT32).ints();
            for (int i = 1; i < o.length; i++) {
                if (o[i] < o[i - 1]) {
                    throw new IllegalArgumentException("row splits do not go down: " + o[i - 1] + ", " + o[i]);
                }
            }
            if (o[0] != 0 || o[o.length - 1] > x.length) {
                throw new IllegalArgumentException("row splits go from " + o[0] + " to " + o[o.length - 1] + ", and there are " + x.length + " values");
            }
            x = new Layout.Lists(Spans.offsets(o), x);
        }
        return x;
    }

    // ------------------------------------------------------------------------------------------------------------------
    // For papers and pages
    // ------------------------------------------------------------------------------------------------------------------

    /** Rows as text in columns, or in the words of Markdown, LaTeX or HTML. */
    static String written(Sheaf x, String style, Integer rows, int digits) {
        final Layout y = x.layout();
        final List<Show.Header> h = Show.isTable(y) ? Show.headers(y) : List.of(new Show.Header("values", y));
        final int[] at = rows == null || rows >= y.length ? identity(y.length) : Show.rows(y.length, rows);
        final String[][] cell = new String[at.length + 1][h.size()];
        final boolean[] right = new boolean[h.size()];
        for (int f = 0; f < h.size(); f++) {
            final Layout c = h.get(f).column();
            final Type t = c.type() instanceof Type.Opt o ? o.of() : c.type();
            right[f] = t instanceof Type.Num;
            cell[0][f] = h.get(f).name();
            for (int r = 0; r < at.length; r++) {
                final Object v = t instanceof Type.Str s && !s.raw() && at[r] >= 0 ? c.get(at[r]) : null;
                cell[r + 1][f] = at[r] < 0 ? "..." : v instanceof String s ? s : isMissing(c, at[r]) ? "" : Show.element(c, at[r], 1 << 20, digits);
            }
        }
        final StringBuilder sb = new StringBuilder();
        switch (style) {
            case "text" -> {
                return Show.grid(cell, right, Integer.MAX_VALUE);
            }
            case "markdown" -> {
                for (int r = 0; r < cell.length; r++) {
                    for (String s : cell[r]) {
                        sb.append("| ").append(s.replace("|", "\\|").replace("\n", "<br>")).append(' ');
                    }
                    sb.append("|\n");
                    if (r == 0) {
                        for (boolean n : right) {
                            sb.append(n ? "|---:" : "|:---");
                        }
                        sb.append("|\n");
                    }
                }
            }
            case "latex" -> {
                sb.append("\\begin{tabular}{");
                for (boolean n : right) {
                    sb.append(n ? 'r' : 'l');
                }
                sb.append("}\n\\hline\n");
                for (int r = 0; r < cell.length; r++) {
                    for (int f = 0; f < cell[r].length; f++) {
                        sb.append(f == 0 ? "" : " & ").append(latex(cell[r][f], right[f] && r > 0));
                    }
                    sb.append(" \\\\\n").append(r == 0 || r == cell.length - 1 ? "\\hline\n" : "");
                }
                sb.append("\\end{tabular}\n");
            }
            case "html" -> {
                sb.append("<table>\n<thead>\n");
                for (int r = 0; r < cell.length; r++) {
                    sb.append("<tr>");
                    for (int f = 0; f < cell[r].length; f++) {
                        final String tag = r == 0 ? "th" : "td";
                        sb.append('<').append(tag).append(right[f] ? " style=\"text-align:right\">" : ">").append(html(cell[r][f])).append("</").append(tag).append('>');
                    }
                    sb.append("</tr>\n").append(r == 0 ? "</thead>\n<tbody>\n" : "");
                }
                sb.append("</tbody>\n</table>\n");
            }
            default -> throw new IllegalArgumentException("a table is written as \"text\", \"markdown\", \"latex\" or \"html\", not \"" + style + "\"");
        }
        return sb.toString();
    }

    private static boolean isMissing(Layout x, int i) {
        return x.now() instanceof Layout.Options o && o.index.at(i) < 0;
    }

    private static String latex(String s, boolean number) {
        if (number) {
            final int e = s.indexOf('e');
            if (e > 0) {
                return "$" + s.substring(0, e) + " \\times 10^{" + Integer.parseInt(s.substring(e + 1)) + "}$";
            }
            return s.startsWith("-") ? "$" + s + "$" : s.equals("inf") ? "$\\infty$" : s;
        }
        final StringBuilder sb = new StringBuilder();
        for (char c : s.toCharArray()) {
            switch (c) {
                case '&', '%', '$', '#', '_', '{', '}' -> sb.append('\\').append(c);
                case '~' -> sb.append("\\textasciitilde{}");
                case '^' -> sb.append("\\textasciicircum{}");
                case '\\' -> sb.append("\\textbackslash{}");
                default -> sb.append(c);
            }
        }
        return sb.toString();
    }

    private static String html(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\n", "<br>");
    }

    /** Names that are there twice get a number. */
    static List<String> free(List<String> names) {
        final Set<String> had = new HashSet<>();
        final List<String> out = new ArrayList<>();
        for (String s : names) {
            String f = s;
            for (int k = 2; !had.add(f); k++) {
                f = s + "_" + k;
            }
            out.add(f);
        }
        return Collections.unmodifiableList(out);
    }
}
