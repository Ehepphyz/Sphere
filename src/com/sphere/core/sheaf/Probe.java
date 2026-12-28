package com.sphere.core.sheaf;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * What a computation reads: the columns brought in from files while it ran, and their bytes. A computation tried on no
 * events at all reads nothing, yet names every column it would read: {@link Sheaf#needs} is made of that.
 */
public final class Probe {

    private static final ThreadLocal<Map<String, Long>> READS = new ThreadLocal<>();

    private Probe() {
    }

    static void read(String name, long bytes) {
        final Map<String, Long> r = READS.get();
        if (r != null) {
            synchronized (r) {
                r.merge(name, bytes, Long::sum);
            }
        }
    }

    /** An answer, and the columns read to give it. */
    public record Watched<T>(T value, Map<String, Long> reads) {
    }

    /** Runs a computation and says which columns it read. */
    public static <T> Watched<T> watch(Supplier<T> work) {
        final Map<String, Long> was = READS.get();
        final Map<String, Long> mine = Collections.synchronizedMap(new LinkedHashMap<>());
        READS.set(mine);
        try {
            return new Watched<>(work.get(), new LinkedHashMap<>(mine));
        } finally {
            READS.set(was);
        }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Trying a computation on nothing
    // ------------------------------------------------------------------------------------------------------------------

    /** After the name of a column of which only the lists are looked at. */
    private static final char LISTS = '\0';

    private static final ThreadLocal<Trial> TRIAL = new ThreadLocal<>();

    /** What was looked at of one array: its columns, their types by their paths, and those that have other names in the file. */
    private static final class Tried {
        final Map<String, Type> types = new LinkedHashMap<>();
        final Map<String, String> columns = new LinkedHashMap<>();
        final Set<String> seen = Collections.synchronizedSet(new LinkedHashSet<>());

        List<String> needs() {
            final Set<String> reads = new LinkedHashSet<>(seen);
            final Set<String> out = new LinkedHashSet<>();
            for (String s : reads) {
                if (s.charAt(s.length() - 1) != LISTS) {
                    out.add(columns.getOrDefault(s, s));
                } else {
                    // the lists of a column come with any column in them: the first when none is read
                    final String name = s.substring(0, s.length() - 1);
                    if (reads.stream().noneMatch(r -> r.equals(name) || r.charAt(r.length() - 1) != LISTS && r.startsWith(Stored.below(name, "")))) {
                        final List<String> below = new ArrayList<>();
                        Stored.paths(types.get(name), name, below);
                        final String first = below.isEmpty() ? name : below.get(0);
                        out.add(columns.getOrDefault(first, first));
                    }
                }
            }
            return List.copyOf(out);
        }
    }

    /**
     * A computation that is only tried. The arrays of files have no element in it, whether they were given to it or it opens
     * the files itself, and nothing is written.
     */
    static final class Trial {
        /** The elements of an array, as many as there are when it is negative, and those of each list. */
        private final int n;
        private final int each;
        private final Map<String, Tried> of = new LinkedHashMap<>();
        /** The arrays made here, by the names they have. */
        private final Map<Layout, String> made = new java.util.IdentityHashMap<>();

        private Trial(int n, int each) {
            this.n = n;
            this.each = each;
        }

        /** An array of the same type that tells what is looked at of it. */
        Sheaf of(String name, Sheaf x) {
            final int length = x.layout().length;
            final Layout g = ghost(x.layout(), x.isSingle() ? 1 : n < 0 ? Math.min(length, 1 << 20) : n, each, of.computeIfAbsent(name, k -> new Tried()));
            made.put(g, name);
            return x.like(g);
        }

        /** One that a file gave: {@code read} are the columns that were wanted to open it, those of a condition on its rows. */
        Sheaf opened(String name, Sheaf x, Set<String> read) {
            final Sheaf g = of(name, x);
            of.get(name).seen.addAll(read);
            return g;
        }

        /** Everything in a value is looked at. */
        void looked(Object v) {
            switch (v) {
                case null -> {
                }
                case Sheaf s -> s.layout().force();
                case Map<?, ?> m -> m.values().forEach(this::looked);
                case java.util.Collection<?> c -> c.forEach(this::looked);
                default -> {
                }
            }
        }
    }

    /** The trial that is going on, null when what is done is meant. */
    static Trial trial() {
        return TRIAL.get();
    }

    /** What an array of a file is called from now on. */
    static void called(Object v, String name) {
        final Trial t = TRIAL.get();
        if (t != null && v instanceof Sheaf s && t.made.get(s.layout()) instanceof String was && !was.equals(name) && !t.of.containsKey(name)) {
            final Map<String, Tried> all = new LinkedHashMap<>(t.of);
            t.of.clear();
            all.forEach((k, x) -> t.of.put(k.equals(was) ? name : k, x));
            t.made.replaceAll((k, x) -> x.equals(was) ? name : x);
        }
    }

    /** Does something as a part of a trial, or something that is meant while one goes on. */
    static <T> T in(Trial t, java.util.concurrent.Callable<T> work) throws Exception {
        final Trial was = TRIAL.get();
        TRIAL.set(t);
        try {
            return work.call();
        } finally {
            TRIAL.set(was);
        }
    }

    /** Computes something of which only the type is wanted: nothing is written on the way. */
    static <T> T harmless(Supplier<T> work) {
        try {
            return in(new Trial(0, 0), work::get);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** Whether something of an array comes from a file, read already or not. */
    static boolean isStored(Layout x) {
        return switch (x) {
            case Layout.Later _ -> true;
            case Layout.Lists l -> isStored(l.content);
            case Layout.Fields r -> r.contents.stream().anyMatch(Probe::isStored);
            case Layout.Options o -> isStored(o.content);
            default -> false;
        };
    }

    static List<String> needs(Sheaf x, Function<Sheaf, ?> work) {
        return needs(Map.of("", x), m -> work.apply(m.get(""))).getOrDefault("", List.of());
    }

    /**
     * The columns a computation reads, by the names of the arrays they are in: those given, and by their files those it opens
     * itself. It is run on arrays of the same types in which every column tells when it is looked at. They have no element; a
     * computation that cannot do with none is given one, with one in every list, then as many as there are.
     */
    static Map<String, List<String>> needs(Map<String, Sheaf> from, Function<Map<String, Sheaf>, ?> work) {
        RuntimeException first = null;
        // some take an element of a place, which there has to be
        for (int[] size : new int[][] {{0, 0}, {1, 1}, {-1, 4}}) {
            final Trial t = new Trial(size[0], size[1]);
            final Map<String, Sheaf> tried = new LinkedHashMap<>();
            from.forEach((k, v) -> tried.put(k, t.of(k, v)));
            try {
                in(t, () -> {
                    t.looked(work.apply(tried));
                    return null;
                });
            } catch (IllegalArgumentException | IllegalStateException | ArithmeticException | IndexOutOfBoundsException e) {
                first = first == null ? e : first;
                continue;
            } catch (RuntimeException e) {
                throw e;
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
            final Map<String, List<String>> out = new LinkedHashMap<>();
            t.of.forEach((k, v) -> {
                final List<String> all = v.needs();
                if (!all.isEmpty()) {
                    out.put(k, all);
                }
            });
            return out;
        }
        throw first;
    }

    /** An array of the type with so many elements, those of its lists too. */
    private static Layout ghost(Layout x, int n, int each, Tried lists) {
        return switch (x) {
            case Layout.Later l -> {
                l.columns().forEach((k, v) -> lists.columns.put(k.isEmpty() ? l.name : Stored.below(l.name, k), v));
                yield ghost(l.type, l.name, n, each, lists);
            }
            case Layout.Lists l -> new Layout.Lists(spans(l.spans.size, n, each), ghost(l.content, l.spans.size >= 0 ? n * l.spans.size : n * each, each, lists), l.meta);
            case Layout.Fields r -> new Layout.Fields(r.names, r.contents.stream().map(c -> ghost(c, n, each, lists)).toList(), n, r.meta);
            case Layout.Options o -> Layout.options(Index.identity(n), ghost(o.content, n, each, lists), o.meta);
            default -> x.length >= n ? x.slice(0, n) : Shapes.blank(x.type(), n);
        };
    }

    private static Spans spans(int size, int n, int each) {
        return size >= 0 ? Spans.regular(n, size) : Spans.offsets(Index.run(0, each, n + 1).array());
    }

    private static Layout ghost(Type t, String name, int n, int each, Tried lists) {
        return switch (t) {
            case Type.Rec r -> {
                final List<Layout> c = new ArrayList<>();
                for (int i = 0; i < r.types().size(); i++) {
                    c.add(ghost(r.types().get(i), Stored.below(name, r.names() == null ? Integer.toString(i) : r.names().get(i)), n, each, lists));
                }
                yield new Layout.Fields(r.names(), c, n, r.meta());
            }
            case Type.ListOf l -> {
                lists.types.put(name, t);
                yield Layout.Later.ghost(t, n, name, () -> {
                    lists.seen.add(name + LISTS);
                    return new Layout.Lists(spans(l.size(), n, each), ghost(l.of(), name, l.size() >= 0 ? n * l.size() : n * each, each, lists), l.meta());
                });
            }
            case Type.Opt o when o.of() instanceof Type.ListOf || o.of() instanceof Type.Rec -> {
                lists.types.put(name, t);
                yield Layout.Later.ghost(t, n, name, () -> {
                    lists.seen.add(name + LISTS);
                    return Layout.options(Index.identity(n), ghost(o.of(), name, n, each, lists), o.meta());
                });
            }
            default -> Layout.Later.ghost(t, n, name, () -> {
                lists.seen.add(name);
                return Shapes.blank(t, n);
            });
        };
    }
}
