package com.sphere.core.sheaf;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Operations on text. A string is one element of an array and is counted, cut and padded in characters, whatever bytes they
 * take. The strings of an array lie end to end in one array of bytes: what can be done on the bytes themselves makes no
 * string at all, and of a column of categories only the dictionary is worked on.
 */
final class Strings {

    private Strings() {
    }

    /** Strings being written one after another. */
    static final class Out {
        byte[] data;
        int size;
        private final int[] offsets;
        private int count;

        Out(int strings, int bytes) {
            data = new byte[Math.max(16, bytes)];
            offsets = new int[strings + 1];
        }

        private void room(int more) {
            if (size + more > data.length) {
                if ((long) size + more > Integer.MAX_VALUE - 8) {
                    throw Spans.tooMany();
                }
                data = Arrays.copyOf(data, (int) Math.min(Integer.MAX_VALUE - 8L, Math.max((long) size + more, 2L * data.length)));
            }
        }

        Out add(int b) {
            room(1);
            data[size++] = (byte) b;
            return this;
        }

        Out add(byte[] from, int lo, int hi) {
            room(hi - lo);
            System.arraycopy(from, lo, data, size, hi - lo);
            size += hi - lo;
            return this;
        }

        Out add(byte[] all) {
            return add(all, 0, all.length);
        }

        Out add(String s) {
            return add(s.getBytes(StandardCharsets.UTF_8));
        }

        Out character(int c) {
            if (c < 0x80) {
                return add(c);
            }
            if (c < 0x800) {
                return add(0xC0 | c >> 6).add(0x80 | c & 0x3F);
            }
            if (c < 0x10000) {
                return add(0xE0 | c >> 12).add(0x80 | c >> 6 & 0x3F).add(0x80 | c & 0x3F);
            }
            return add(0xF0 | c >> 18).add(0x80 | c >> 12 & 0x3F).add(0x80 | c >> 6 & 0x3F).add(0x80 | c & 0x3F);
        }

        /** One string is over. */
        void end() {
            offsets[++count] = size;
        }

        Layout.Text text(Layout.Text like) {
            return new Layout.Text(Spans.offsets(offsets), Column.of(DType.UINT8, Arrays.copyOf(data, size)), like != null && like.raw,
                like == null ? Meta.NONE : like.meta);
        }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Going over the strings of an array
    // ------------------------------------------------------------------------------------------------------------------

    /** Something made of all the strings of an array, whatever they are in. */
    static Layout each(String name, Layout x, Function<Layout.Text, Layout> f) {
        final Layout y = x.now();
        return switch (y) {
            case Layout.Text t -> f.apply(t);
            case Layout.Coded c -> each(name, c.dictionary, f).take(c.codes);
            case Layout.Nothing _ -> f.apply(Layout.strings(List.of()));
            case Layout.Numbers n -> throw new IllegalArgumentException(name + " is of strings, not of " + n.type().text());
            default -> y.map(c -> each(name, c, f));
        };
    }

    /** What becomes of one string. */
    interface Change {
        void of(byte[] data, int lo, int hi, Out out);
    }

    interface Ask {
        boolean of(byte[] data, int lo, int hi);
    }

    interface Measure {
        long of(byte[] data, int lo, int hi);
    }

    private static Layout change(String name, Layout x, Change f) {
        return each(name, x, t -> {
            final byte[] d = t.data();
            final Out out = new Out(t.length, t.spans.total());
            for (int i = 0; i < t.length; i++) {
                f.of(d, t.spans.lo(i), t.spans.hi(i), out);
                out.end();
            }
            return out.text(t);
        });
    }

    private static Layout ask(String name, Layout x, Ask f) {
        return each(name, x, t -> {
            final byte[] d = t.data();
            final byte[] out = new byte[t.length];
            Par.loop(out.length, 1 << 12, (a, b) -> {
                for (int i = a; i < b; i++) {
                    out[i] = (byte) (f.of(d, t.spans.lo(i), t.spans.hi(i)) ? 1 : 0);
                }
            });
            return new Layout.Numbers(Column.of(DType.BOOL, out));
        });
    }

    private static Layout measure(String name, Layout x, Measure f) {
        return each(name, x, t -> {
            final byte[] d = t.data();
            final long[] out = new long[t.length];
            Par.loop(out.length, 1 << 12, (a, b) -> {
                for (int i = a; i < b; i++) {
                    out[i] = f.of(d, t.spans.lo(i), t.spans.hi(i));
                }
            });
            return new Layout.Numbers(Column.of(out));
        });
    }

    private static boolean ascii(byte[] d, int lo, int hi) {
        int all = 0;
        for (int i = lo; i < hi; i++) {
            all |= d[i];
        }
        return all >= 0;
    }

    private static String string(byte[] d, int lo, int hi) {
        return new String(d, lo, hi - lo, StandardCharsets.UTF_8);
    }

    /** The character at a place, and past it: its code in the low 32 bits, the next place in the high ones. */
    private static long next(byte[] d, int i) {
        final int c = d[i];
        final int more = c >= 0 ? 0 : (c & 0xE0) == 0xC0 ? 1 : (c & 0xF0) == 0xE0 ? 2 : (c & 0xF8) == 0xF0 ? 3 : 0;
        if (more == 0 || i + more >= d.length + 1) {
            return (long) (i + 1) << 32 | c & 0xFF;
        }
        int v = c & 0x3F >> more;
        for (int k = 1; k <= more && i + k < d.length; k++) {
            v = v << 6 | d[i + k] & 0x3F;
        }
        return (long) (i + more + 1) << 32 | v;
    }

    private static int count(byte[] d, int lo, int hi) {
        int n = 0;
        for (int i = lo; i < hi; i++) {
            n += (d[i] & 0xC0) != 0x80 ? 1 : 0;
        }
        return n;
    }

    /** The byte where character n starts, or the end. */
    private static int skip(byte[] d, int lo, int hi, int n) {
        int i = lo;
        for (int k = 0; k < n && i < hi; k++) {
            i++;
            while (i < hi && (d[i] & 0xC0) == 0x80) {
                i++;
            }
        }
        return i;
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Bytes
    // ------------------------------------------------------------------------------------------------------------------

    /**
     * Where the characters that stand for bytes start. In a byte string each byte is a character: an ASCII one is itself, any
     * other a private character, which is no letter, no space and nothing that prints. What is written for text then works on
     * bytes too, the patterns as well as the strings.
     */
    private static final int PRIVATE = 0xE000;

    static String characters(byte[] b) {
        final StringBuilder sb = new StringBuilder(b.length);
        for (byte c : b) {
            sb.append((char) (c >= 0 ? c : PRIVATE + (c & 0xFF)));
        }
        return sb.toString();
    }

    /** Whether the strings of an array are all of bytes. */
    static boolean areBytes(Layout x) {
        final Layout y = x.now();
        return switch (y) {
            case Layout.Text t -> t.raw;
            case Layout.Coded c -> areBytes(c.dictionary);
            case Layout.Lists l -> areBytes(l.content);
            case Layout.Options o -> areBytes(o.content);
            case Layout.Fields r -> !r.contents.isEmpty() && r.contents.stream().allMatch(Strings::areBytes);
            case Layout.Variants v -> v.contents.stream().allMatch(Strings::areBytes);
            default -> false;
        };
    }

    static Layout toCharacters(Layout x) {
        return each("characters", x, t -> {
            final byte[] d = t.data();
            if (ascii(d, 0, d.length)) {
                return new Layout.Text(t.spans, t.chars, false, t.meta);
            }
            final Out out = new Out(t.length, 2 * t.spans.total());
            for (int i = 0; i < t.length; i++) {
                for (int k = t.spans.lo(i), end = t.spans.hi(i); k < end; k++) {
                    out.character(d[k] >= 0 ? d[k] : PRIVATE + (d[k] & 0xFF));
                }
                out.end();
            }
            return new Layout.Text(Spans.offsets(out.offsets), Column.of(DType.UINT8, Arrays.copyOf(out.data, out.size)), false, t.meta);
        });
    }

    /** Back; numbers and booleans found from the strings stay as they are. */
    static Layout toBytes(Layout x) {
        final Layout y = x.now();
        return switch (y) {
            case Layout.Numbers n -> n;
            case Layout.Text t -> {
                final byte[] d = t.data();
                if (ascii(d, 0, d.length)) {
                    yield new Layout.Text(t.spans, t.chars, true, t.meta);
                }
                final Out out = new Out(t.length, t.spans.total());
                for (int i = 0; i < t.length; i++) {
                    for (int k = t.spans.lo(i), end = t.spans.hi(i); k < end;) {
                        final long n = next(d, k);
                        final int c = (int) n;
                        k = (int) (n >>> 32);
                        if (c < 0x80 || c >= PRIVATE + 0x80 && c < PRIVATE + 0x100) {
                            out.add(c);
                        } else {
                            out.character(c);
                        }
                    }
                    out.end();
                }
                yield new Layout.Text(Spans.offsets(out.offsets), Column.of(DType.UINT8, Arrays.copyOf(out.data, out.size)), true, t.meta);
            }
            case Layout.Coded c -> new Layout.Coded(c.codes, toBytes(c.dictionary), c.meta);
            case Layout.Nothing n -> n;
            default -> y.map(Strings::toBytes);
        };
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Letters
    // ------------------------------------------------------------------------------------------------------------------

    private static int upper(int b) {
        return b >= 'a' && b <= 'z' ? b - 32 : b;
    }

    private static int lower(int b) {
        return b >= 'A' && b <= 'Z' ? b + 32 : b;
    }

    /** Capital, by the full rules: one character may become several, as the sharp s does. */
    private static String capital(int c, boolean title) {
        final String s = Character.toString(c).toUpperCase(Locale.ROOT);
        final int first = s.codePointAt(0);
        final int n = Character.charCount(first);
        return n == s.length() ? Character.toString(title ? Character.toTitleCase(c) : first)
            : title ? s.substring(0, n) + s.substring(n).toLowerCase(Locale.ROOT) : s;
    }

    /** The characters of a string each in its case, given what becomes of the letters; the small sigma is the final one at the end of a word. */
    private static void cases(byte[] d, int lo, int hi, Out o, java.util.function.IntPredicate big, boolean title) {
        final int[] c = string(d, lo, hi).codePoints().toArray();
        for (int i = 0; i < c.length; i++) {
            if (big.test(i)) {
                o.add(capital(c[i], title));
            } else if (c[i] == 0x3A3) {
                o.character(isFinal(c, i) ? 0x3C2 : 0x3C3);
            } else {
                o.add(Character.toString(c[i]).toLowerCase(Locale.ROOT));
            }
        }
    }

    private static boolean isFinal(int[] c, int at) {
        int i = at - 1;
        while (i >= 0 && ignorable(c[i])) {
            i--;
        }
        int k = at + 1;
        while (k < c.length && ignorable(c[k])) {
            k++;
        }
        return i >= 0 && cased(c[i]) && !(k < c.length && cased(c[k]));
    }

    /** What does not end a word for the case of its letters: marks, and signs such as the apostrophe and the full stop. */
    private static boolean ignorable(int c) {
        return switch (Character.getType(c)) {
            case Character.NON_SPACING_MARK, Character.ENCLOSING_MARK, Character.FORMAT, Character.MODIFIER_LETTER, Character.MODIFIER_SYMBOL -> true;
            default -> "'.:\u00B7\u2018\u2019\u2024\u2027\uFE13\uFE52\uFE55\uFF07\uFF0E\uFF1A\u0387\u055F\u05F4".indexOf(c) >= 0;
        };
    }

    static Layout upper(Layout x) {
        return change("upper", x, (d, lo, hi, o) -> {
            if (ascii(d, lo, hi)) {
                for (int i = lo; i < hi; i++) {
                    o.add(upper(d[i]));
                }
            } else {
                o.add(string(d, lo, hi).toUpperCase(Locale.ROOT));
            }
        });
    }

    static Layout lower(Layout x) {
        return change("lower", x, (d, lo, hi, o) -> {
            if (ascii(d, lo, hi)) {
                for (int i = lo; i < hi; i++) {
                    o.add(lower(d[i]));
                }
            } else {
                cases(d, lo, hi, o, i -> false, false);
            }
        });
    }

    static Layout swapcase(Layout x) {
        return change("swapcase", x, (d, lo, hi, o) -> {
            final int[] c = string(d, lo, hi).codePoints().toArray();
            cases(d, lo, hi, o, i -> !Character.isUpperCase(c[i]), false);
        });
    }

    static Layout capitalize(Layout x) {
        return change("capitalize", x, (d, lo, hi, o) -> cases(d, lo, hi, o, i -> i == 0, true));
    }

    private static boolean cased(int c) {
        return Character.isUpperCase(c) || Character.isLowerCase(c) || Character.isTitleCase(c);
    }

    static Layout title(Layout x) {
        return change("title", x, (d, lo, hi, o) -> {
            final int[] c = string(d, lo, hi).codePoints().toArray();
            cases(d, lo, hi, o, i -> i == 0 || !cased(c[i - 1]), true);
        });
    }

    static Layout reverse(Layout x) {
        return change("reverse", x, (d, lo, hi, o) -> {
            for (int end = hi; end > lo;) {
                int s = end - 1;
                while (s > lo && (d[s] & 0xC0) == 0x80) {
                    s--;
                }
                o.add(d, s, end);
                end = s;
            }
        });
    }

    // ------------------------------------------------------------------------------------------------------------------
    // What the characters are
    // ------------------------------------------------------------------------------------------------------------------

    private interface Kind {
        boolean of(int c);
    }

    private static Layout all(String name, Layout x, boolean empty, Kind k) {
        return ask(name, x, (d, lo, hi) -> {
            if (lo == hi) {
                return empty;
            }
            for (int i = lo; i < hi;) {
                final long n = next(d, i);
                if (!k.of((int) n)) {
                    return false;
                }
                i = (int) (n >>> 32);
            }
            return true;
        });
    }

    /** The questions asked of every character, by name. */
    static Layout is(String what, Layout x) {
        return switch (what) {
            case "is_alnum" -> all(what, x, false, c -> Character.isLetter(c) || numeric(c));
            case "is_alpha" -> all(what, x, false, Character::isLetter);
            case "is_decimal" -> all(what, x, false, c -> Character.getType(c) == Character.DECIMAL_DIGIT_NUMBER);
            case "is_digit" -> all(what, x, false, c -> Character.getType(c) == Character.DECIMAL_DIGIT_NUMBER
                || Character.getType(c) == Character.OTHER_NUMBER && Character.getNumericValue(c) >= 0 && Character.getNumericValue(c) < 10
                    && c < 0x2150);
            case "is_numeric" -> all(what, x, false, Strings::numeric);
            case "is_space" -> all(what, x, false, Strings::space);
            case "is_printable" -> all(what, x, true, c -> c == ' ' || !space(c) && !Character.isISOControl(c)
                && Character.getType(c) != Character.UNASSIGNED && Character.getType(c) != Character.SURROGATE
                && Character.getType(c) != Character.PRIVATE_USE && Character.getType(c) != Character.FORMAT);
            case "is_ascii" -> ask(what, x, Strings::ascii);
            case "is_lower", "is_upper" -> ask(what, x, (d, lo, hi) -> {
                boolean some = false;
                for (int i = lo; i < hi;) {
                    final long n = next(d, i);
                    final int c = (int) n;
                    if (cased(c)) {
                        some = true;
                        if (what.equals("is_lower") ? !Character.isLowerCase(c) : !Character.isUpperCase(c)) {
                            return false;
                        }
                    }
                    i = (int) (n >>> 32);
                }
                return some;
            });
            case "is_title" -> ask(what, x, (d, lo, hi) -> {
                boolean some = false;
                boolean inside = false;
                for (int i = lo; i < hi;) {
                    final long n = next(d, i);
                    final int c = (int) n;
                    if (Character.isUpperCase(c) || Character.isTitleCase(c)) {
                        if (inside) {
                            return false;
                        }
                        inside = true;
                        some = true;
                    } else if (Character.isLowerCase(c)) {
                        if (!inside) {
                            return false;
                        }
                    } else {
                        inside = false;
                    }
                    i = (int) (n >>> 32);
                }
                return some;
            });
            default -> throw new IllegalArgumentException("no question '" + what + "' of strings");
        };
    }

    private static boolean numeric(int c) {
        final int t = Character.getType(c);
        return t == Character.DECIMAL_DIGIT_NUMBER || t == Character.LETTER_NUMBER || t == Character.OTHER_NUMBER;
    }

    private static boolean space(int c) {
        return Character.isWhitespace(c) || Character.isSpaceChar(c) || c == 0x85;
    }

    static Layout length(Layout x) {
        return each("length", x, t -> {
            final byte[] d = t.data();
            final long[] out = new long[t.length];
            Par.loop(out.length, 1 << 12, (a, b) -> {
                for (int i = a; i < b; i++) {
                    out[i] = t.raw ? t.spans.length(i) : count(d, t.spans.lo(i), t.spans.hi(i));
                }
            });
            return new Layout.Numbers(Column.of(out));
        });
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Around and inside
    // ------------------------------------------------------------------------------------------------------------------

    /** Made at least so many characters wide: {@code side} -1 pads on the left, 1 on the right, 0 on both. */
    static Layout pad(String name, Layout x, int width, String padding, int side) {
        final byte[] p = padding.getBytes(StandardCharsets.UTF_8);
        if (count(p, 0, p.length) != 1) {
            throw new IllegalArgumentException("one character to pad with, not '" + padding + "'");
        }
        return change(name, x, (d, lo, hi, o) -> {
            final int missing = Math.max(0, width - count(d, lo, hi));
            final int left = side < 0 ? missing : side > 0 ? 0 : missing / 2;
            for (int i = 0; i < left; i++) {
                o.add(p);
            }
            o.add(d, lo, hi);
            for (int i = left; i < missing; i++) {
                o.add(p);
            }
        });
    }

    /** Without the characters of a set at one end or both; without spaces when the set is null. */
    static Layout trim(String name, Layout x, String characters, int side) {
        final int[] set = characters == null ? null : characters.codePoints().sorted().toArray();
        final Kind drop = set == null ? Strings::space : c -> Arrays.binarySearch(set, c) >= 0;
        return each(name, x, t -> {
            // the bytes stay where they are: only the ends move
            final byte[] d = t.data();
            final int[] lo = new int[t.length];
            final int[] hi = new int[t.length];
            for (int i = 0; i < t.length; i++) {
                int a = t.spans.lo(i);
                int b = t.spans.hi(i);
                while (side <= 0 && a < b) {
                    final long n = next(d, a);
                    if (!drop.of((int) n)) {
                        break;
                    }
                    a = (int) (n >>> 32);
                }
                while (side >= 0 && a < b) {
                    int s = b - 1;
                    while (s > a && (d[s] & 0xC0) == 0x80) {
                        s--;
                    }
                    if (!drop.of((int) next(d, s))) {
                        break;
                    }
                    b = s;
                }
                lo[i] = a;
                hi[i] = b;
            }
            return new Layout.Text(Spans.ranges(lo, hi), t.chars, t.raw, t.meta);
        });
    }

    /** The characters of a range, as Python reads it. */
    static Layout slice(Layout x, Long start, Long stop, long step) {
        final Slicer.Item.Range r = new Slicer.Item.Range(start, stop, step);
        if (step == 0) {
            throw new IllegalArgumentException("a range of step 0 goes nowhere");
        }
        return change("slice", x, (d, lo, hi, o) -> {
            final int n = count(d, lo, hi);
            final int from = Slicer.first(r, step, n);
            final int many = Slicer.many(r, step, n);
            if (many == 0) {
                return;
            }
            if (step == 1) {
                final int a = skip(d, lo, hi, from);
                o.add(d, a, skip(d, a, hi, many));
                return;
            }
            final int[] c = string(d, lo, hi).codePoints().toArray();
            for (int k = 0, i = from; k < many; k++, i += (int) step) {
                o.character(c[i]);
            }
        });
    }

    static Layout replaceSlice(Layout x, long start, long stop, String by) {
        final Slicer.Item.Range r = new Slicer.Item.Range(start, stop, null);
        final byte[] b = by.getBytes(StandardCharsets.UTF_8);
        return change("replace_slice", x, (d, lo, hi, o) -> {
            final int n = count(d, lo, hi);
            final int from = Slicer.first(r, 1, n);
            final int a = skip(d, lo, hi, from);
            o.add(d, lo, a).add(b).add(d, skip(d, a, hi, Slicer.many(r, 1, n)), hi);
        });
    }

    /** Each string so many times over; the number may differ from string to string. */
    static Layout repeat(Layout x, Layout times, boolean single) {
        return Broadcast.run(List.of(x, times), new boolean[] {false, single}, Broadcast.Rules.ALL, (y, depth) -> {
            if (!(y[1] instanceof Layout.Numbers n) || !(y[0] instanceof Layout.Text) && !(y[0] instanceof Layout.Coded)) {
                return null;
            }
            final Layout.Text t = text(y[0]);
            final Out out = new Out(t.length, t.spans.total());
            for (int i = 0; i < t.length; i++) {
                for (long k = n.column.whole(i); k > 0; k--) {
                    out.add(t.data(), t.spans.lo(i), t.spans.hi(i));
                }
                out.end();
            }
            return new Layout[] {out.text(t)};
        }).layouts()[0];
    }

    private static Layout.Text text(Layout x) {
        final Layout y = x.now() instanceof Layout.Coded c ? c.decoded().now() : x.now();
        if (y instanceof Layout.Nothing) {
            return Layout.strings(List.of());
        }
        if (y instanceof Layout.Text t) {
            return t;
        }
        throw new IllegalArgumentException("strings needed, not " + y.type().text());
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Looking for something
    // ------------------------------------------------------------------------------------------------------------------

    /** The place of a pattern in bytes from one place on, -1 when it is not there. */
    private static int find(byte[] d, int lo, int hi, byte[] p) {
        outer:
        for (int i = lo; i <= hi - p.length; i++) {
            for (int k = 0; k < p.length; k++) {
                if (d[i + k] != p[k]) {
                    continue outer;
                }
            }
            return i;
        }
        return -1;
    }

    /** What is looked for: bytes as they are when that is enough, a regular expression otherwise. */
    private record Wanted(byte[] bytes, Pattern pattern) {
        static Wanted of(String what, boolean regex, boolean ignoreCase) {
            if (!regex && !ignoreCase) {
                return new Wanted(what.getBytes(StandardCharsets.UTF_8), null);
            }
            return new Wanted(null, Pattern.compile(regex ? names(what, new ArrayList<>()) : Pattern.quote(what),
                ignoreCase ? Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE : 0));
        }
    }

    static Layout contains(String name, Layout x, String what, boolean regex, boolean ignoreCase) {
        final Wanted w = Wanted.of(what, regex, ignoreCase);
        return ask(name, x, (d, lo, hi) -> w.bytes != null ? find(d, lo, hi, w.bytes) >= 0 : w.pattern.matcher(string(d, lo, hi)).find());
    }

    static Layout startsWith(Layout x, String what, boolean ignoreCase) {
        final byte[] p = what.getBytes(StandardCharsets.UTF_8);
        return ask("starts_with", x, (d, lo, hi) -> ignoreCase ? string(d, lo, hi).regionMatches(true, 0, what, 0, what.length())
            : hi - lo >= p.length && Arrays.equals(d, lo, lo + p.length, p, 0, p.length));
    }

    static Layout endsWith(Layout x, String what, boolean ignoreCase) {
        final byte[] p = what.getBytes(StandardCharsets.UTF_8);
        return ask("ends_with", x, (d, lo, hi) -> {
            if (ignoreCase) {
                final String s = string(d, lo, hi);
                return s.regionMatches(true, s.length() - what.length(), what, 0, what.length());
            }
            return hi - lo >= p.length && Arrays.equals(d, hi - p.length, hi, p, 0, p.length);
        });
    }

    /** How many times it is there, one after another. */
    static Layout countOf(String name, Layout x, String what, boolean regex, boolean ignoreCase) {
        final Wanted w = Wanted.of(what, regex, ignoreCase);
        return measure(name, x, (d, lo, hi) -> {
            long n = 0;
            if (w.bytes != null) {
                if (w.bytes.length == 0) {
                    return count(d, lo, hi) + 1L;
                }
                for (int i = find(d, lo, hi, w.bytes); i >= 0; i = find(d, i + w.bytes.length, hi, w.bytes)) {
                    n++;
                }
                return n;
            }
            final Matcher m = w.pattern.matcher(string(d, lo, hi));
            while (m.find()) {
                n++;
            }
            return n;
        });
    }

    /** The character where it starts first, -1 when it is not there. */
    static Layout find(String name, Layout x, String what, boolean regex, boolean ignoreCase) {
        final Wanted w = Wanted.of(what, regex, ignoreCase);
        return measure(name, x, (d, lo, hi) -> {
            if (w.bytes != null) {
                final int i = find(d, lo, hi, w.bytes);
                return i < 0 ? -1 : count(d, lo, i);
            }
            final String s = string(d, lo, hi);
            final Matcher m = w.pattern.matcher(s);
            return m.find() ? s.codePointCount(0, m.start()) : -1;
        });
    }

    /** Like SQL: % any characters, _ one. */
    static Layout like(Layout x, String pattern, boolean ignoreCase, String escape) {
        final StringBuilder sb = new StringBuilder();
        final int[] c = pattern.codePoints().toArray();
        final int e = escape.isEmpty() ? -1 : escape.codePointAt(0);
        for (int i = 0; i < c.length; i++) {
            if (c[i] == e && i + 1 < c.length) {
                sb.append(Pattern.quote(Character.toString(c[++i])));
            } else {
                sb.append(c[i] == '%' ? ".*" : c[i] == '_' ? "." : Pattern.quote(Character.toString(c[i])));
            }
        }
        final Pattern p = Pattern.compile(sb.toString(), Pattern.DOTALL | (ignoreCase ? Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE : 0));
        return ask("match_like", x, (d, lo, hi) -> p.matcher(string(d, lo, hi)).matches());
    }

    static Layout replace(String name, Layout x, String what, String by, boolean regex, Long most) {
        final byte[] r = by.getBytes(StandardCharsets.UTF_8);
        final long limit = most == null || most < 0 ? Long.MAX_VALUE : most;
        if (!regex) {
            final byte[] p = what.getBytes(StandardCharsets.UTF_8);
            if (p.length == 0) {
                throw new IllegalArgumentException("nothing to replace: the text looked for is empty");
            }
            return change(name, x, (d, lo, hi, o) -> {
                int from = lo;
                long n = 0;
                for (int i = find(d, lo, hi, p); i >= 0 && n < limit; i = find(d, from, hi, p), n++) {
                    o.add(d, from, i).add(r);
                    from = i + p.length;
                }
                o.add(d, from, hi);
            });
        }
        final Pattern p = Pattern.compile(names(what, new ArrayList<>()));
        // \1 as elsewhere, not $1
        final StringBuilder with = new StringBuilder();
        for (int i = 0; i < by.length(); i++) {
            final char c = by.charAt(i);
            if (c == '\\' && i + 1 < by.length() && Character.isDigit(by.charAt(i + 1))) {
                with.append('$').append(by.charAt(++i));
            } else if (c == '\\' && i + 1 < by.length()) {
                with.append("\\").append(by.charAt(++i));
            } else {
                with.append(c == '$' ? "\\$" : String.valueOf(c));
            }
        }
        return change(name, x, (d, lo, hi, o) -> {
            final Matcher m = p.matcher(string(d, lo, hi));
            final StringBuilder sb = new StringBuilder();
            for (long n = 0; n < limit && m.find(); n++) {
                m.appendReplacement(sb, with.toString());
            }
            o.add(m.appendTail(sb).toString());
        });
    }

    /** A pattern whose groups are named as in {@code (?P<name>...)}, made one Java reads; gives the name of each group. */
    private static String names(String pattern, List<String> names) {
        final StringBuilder sb = new StringBuilder();
        boolean set = false;
        for (int i = 0; i < pattern.length(); i++) {
            final char c = pattern.charAt(i);
            if (c == '\\' && i + 1 < pattern.length()) {
                sb.append(c).append(pattern.charAt(++i));
                continue;
            }
            if (c == '[') {
                set = true;
            } else if (c == ']') {
                set = false;
            }
            if (c != '(' || set) {
                sb.append(c);
                continue;
            }
            final boolean p = pattern.startsWith("(?P<", i);
            if (p || pattern.startsWith("(?<", i) && i + 3 < pattern.length() && Character.isLetter(pattern.charAt(i + 3))) {
                final int end = pattern.indexOf('>', i);
                names.add(pattern.substring(i + (p ? 4 : 3), end));
                sb.append('(');
                i = end;
            } else {
                if (!pattern.startsWith("(?", i)) {
                    names.add(null);
                }
                sb.append(c);
            }
        }
        return sb.toString();
    }

    /** A field for each named group of the pattern, missing where it is not found. */
    static Layout extract(Layout x, String pattern) {
        final List<String> all = new ArrayList<>();
        final Pattern p = Pattern.compile(names(pattern, all));
        final List<String> names = all.stream().filter(n -> n != null).toList();
        if (names.isEmpty()) {
            throw new IllegalArgumentException("the groups to extract need names: (?P<name>...)");
        }
        return each("extract_regex", x, t -> {
            final Out[] out = new Out[names.size()];
            final int[] index = new int[t.length];
            final boolean[] found = new boolean[t.length];
            final List<Matcher> m = new ArrayList<>();
            int n = 0;
            for (int i = 0; i < t.length; i++) {
                final Matcher k = p.matcher(t.string(i));
                found[i] = k.find();
                index[i] = found[i] ? n++ : Index.NOWHERE;
                if (found[i]) {
                    m.add(k);
                }
            }
            final List<Layout> c = new ArrayList<>();
            for (int g = 0, f = 0; g < all.size(); g++) {
                if (all.get(g) == null) {
                    continue;
                }
                out[f] = new Out(n, 0);
                for (Matcher k : m) {
                    out[f].add(k.group(g + 1) == null ? "" : k.group(g + 1)).end();
                }
                c.add(out[f++].text(t));
            }
            return Layout.options(Index.of(index), new Layout.Fields(names, c, n, Meta.NONE));
        });
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Taking apart, putting together
    // ------------------------------------------------------------------------------------------------------------------

    /** Cut where the pattern is; at most so many times, from the end with {@code backwards}. A null pattern is white space. */
    static Layout split(String name, Layout x, String pattern, boolean regex, Long most, boolean backwards) {
        final long limit = most == null || most < 0 ? Long.MAX_VALUE : most;
        if (regex && backwards) {
            throw new IllegalArgumentException("a regular expression is not looked for from the end");
        }
        final byte[] p = pattern == null || regex ? null : pattern.getBytes(StandardCharsets.UTF_8);
        if (p != null && p.length == 0) {
            throw new IllegalArgumentException("nothing to split at: the pattern is empty");
        }
        final Pattern re = regex ? Pattern.compile(names(pattern, new ArrayList<>())) : pattern == null ? Pattern.compile("[\\s\\u0085\\p{Z}]+") : null;
        return each(name, x, t -> {
            final byte[] d = t.data();
            final int[] offsets = new int[t.length + 1];
            int[] lo = new int[t.length + 16];
            int[] hi = new int[t.length + 16];
            int n = 0;
            for (int i = 0; i < t.length; i++) {
                final List<int[]> cuts = cuts(d, t.spans.lo(i), t.spans.hi(i), p, re);
                // the cuts kept: the first ones, or the last
                final int keep = (int) Math.min(limit, cuts.size());
                final List<int[]> at = backwards ? cuts.subList(cuts.size() - keep, cuts.size()) : cuts.subList(0, keep);
                if (n + at.size() + 1 > lo.length) {
                    lo = Arrays.copyOf(lo, 2 * (n + at.size() + 1));
                    hi = Arrays.copyOf(hi, lo.length);
                }
                int from = t.spans.lo(i);
                for (int[] c : at) {
                    lo[n] = from;
                    hi[n++] = c[0];
                    from = c[1];
                }
                lo[n] = from;
                hi[n++] = t.spans.hi(i);
                offsets[i + 1] = n;
            }
            return new Layout.Lists(Spans.offsets(offsets), new Layout.Text(Spans.ranges(Arrays.copyOf(lo, n), Arrays.copyOf(hi, n)),
                t.chars, t.raw, Meta.NONE));
        });
    }

    private static List<int[]> cuts(byte[] d, int lo, int hi, byte[] p, Pattern re) {
        final List<int[]> out = new ArrayList<>();
        if (p != null) {
            for (int i = find(d, lo, hi, p); i >= 0; i = find(d, i + p.length, hi, p)) {
                out.add(new int[] {i, i + p.length});
            }
            return out;
        }
        final String s = string(d, lo, hi);
        final Matcher m = re.matcher(s);
        final boolean ascii = ascii(d, lo, hi);
        while (m.find()) {
            if (m.end() > m.start()) {
                out.add(new int[] {lo + (ascii ? m.start() : bytes(s, m.start())), lo + (ascii ? m.end() : bytes(s, m.end()))});
            }
        }
        return out;
    }

    private static int bytes(String s, int upTo) {
        return s.substring(0, upTo).getBytes(StandardCharsets.UTF_8).length;
    }

    /** The strings of each innermost list in one, something between them; missing when one of them is. */
    static Layout join(Layout x, Layout between, boolean single) {
        return Broadcast.run(List.of(x, between), new boolean[] {false, single}, Broadcast.Rules.ALL, (y, depth) -> {
            if (!(y[0] instanceof Layout.Lists l) || !Broadcast.isLeaf(l.content)) {
                if (y[0] instanceof Layout.Text) {
                    throw new IllegalArgumentException("join is of lists of strings");
                }
                return null;
            }
            if (!(y[1] instanceof Layout.Text) && !(y[1] instanceof Layout.Coded)) {
                return null;
            }
            final Layout.Text b = text(y[1]);
            final Layout.Lists p = l.packed();
            final Layout in = p.content.now();
            final Index known = in instanceof Layout.Options o ? o.index : null;
            final Layout.Text t = text(in instanceof Layout.Options o ? o.content : in);
            final int[] index = new int[p.length];
            int n = 0;
            for (int i = 0; i < p.length; i++) {
                boolean all = true;
                for (int e = p.spans.lo(i), end = p.spans.hi(i); e < end && all; e++) {
                    all = known == null || known.at(e) >= 0;
                }
                index[i] = all ? n++ : Index.NOWHERE;
            }
            final Out out = new Out(n, t.spans.total());
            for (int i = 0; i < p.length; i++) {
                if (index[i] < 0) {
                    continue;
                }
                for (int e = p.spans.lo(i), end = p.spans.hi(i); e < end; e++) {
                    if (e > p.spans.lo(i)) {
                        out.add(b.data(), b.spans.lo(i), b.spans.hi(i));
                    }
                    final int k = known == null ? e : known.at(e);
                    out.add(t.data(), t.spans.lo(k), t.spans.hi(k));
                }
                out.end();
            }
            final Layout r = out.text(t);
            return new Layout[] {known == null ? r : Layout.options(Index.of(index), r)};
        }).layouts()[0];
    }

    /** The strings at the same place of several arrays in one, the last array saying what goes between. */
    static Broadcast.Action joinElements() {
        return (x, depth) -> {
            for (Layout y : x) {
                if (!(y instanceof Layout.Text) && !(y instanceof Layout.Coded) && !(y instanceof Layout.Nothing)) {
                    return null;
                }
            }
            final Layout.Text[] t = new Layout.Text[x.length];
            for (int i = 0; i < t.length; i++) {
                t[i] = text(x[i]);
            }
            final Layout.Text between = t[t.length - 1];
            final Out out = new Out(x[0].length, 0);
            for (int i = 0; i < x[0].length; i++) {
                for (int k = 0; k < t.length - 1; k++) {
                    if (k > 0) {
                        out.add(between.data(), between.spans.lo(i), between.spans.hi(i));
                    }
                    out.add(t[k].data(), t[k].spans.lo(i), t[k].spans.hi(i));
                }
                out.end();
            }
            return new Layout[] {out.text(t[0])};
        };
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Between two strings
    // ------------------------------------------------------------------------------------------------------------------

    /** Comparisons, and + to put them together; null for what has no meaning, an error when only one is text. */
    static Layout operator(Op op, Layout x, Layout y) {
        final boolean both = isText(x) && isText(y);
        if (!both) {
            if (op == Op.EQUAL || op == Op.NOT_EQUAL) {
                if (x instanceof Layout.Lists || y instanceof Layout.Lists || x instanceof Layout.Options || y instanceof Layout.Options
                    || x instanceof Layout.Variants || y instanceof Layout.Variants || x instanceof Layout.Fields || y instanceof Layout.Fields) {
                    return null;
                }
                if (isNumbers(x) || isNumbers(y)) {
                    // text is never a number
                    return new Layout.Numbers(Column.fill(DType.BOOL, op == Op.NOT_EQUAL, x.length));
                }
            }
            if (isNumbers(x) || isNumbers(y)) {
                throw new IllegalArgumentException(op.name + " of " + x.type().text() + " and " + y.type().text() + " has no meaning");
            }
            return null;
        }
        final Layout.Text a = text(x);
        final Layout.Text b = text(y);
        if (op == Op.ADD) {
            final Out out = new Out(a.length, a.spans.total() + b.spans.total());
            for (int i = 0; i < a.length; i++) {
                out.add(a.data(), a.spans.lo(i), a.spans.hi(i)).add(b.data(), b.spans.lo(i), b.spans.hi(i)).end();
            }
            return out.text(a);
        }
        if (op.rule != Op.Rule.COMPARE) {
            throw new IllegalArgumentException(op.name + " has no meaning for strings");
        }
        final byte[] p = a.data();
        final byte[] q = b.data();
        final byte[] out = new byte[a.length];
        Par.loop(out.length, 1 << 12, (from, to) -> {
            for (int i = from; i < to; i++) {
                final boolean r;
                if (op == Op.EQUAL || op == Op.NOT_EQUAL) {
                    r = Arrays.equals(p, a.spans.lo(i), a.spans.hi(i), q, b.spans.lo(i), b.spans.hi(i)) == (op == Op.EQUAL);
                } else {
                    r = op.lt.test(Order.compare(p, a.spans.lo(i), a.spans.hi(i), q, b.spans.lo(i), b.spans.hi(i)), 0L);
                }
                out[i] = (byte) (r ? 1 : 0);
            }
        });
        return new Layout.Numbers(Column.of(DType.BOOL, out));
    }

    private static boolean isText(Layout x) {
        return x instanceof Layout.Text || x instanceof Layout.Coded c && c.dictionary.now() instanceof Layout.Text;
    }

    private static boolean isNumbers(Layout x) {
        return x instanceof Layout.Numbers || x instanceof Layout.Coded c && c.dictionary.now() instanceof Layout.Numbers;
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Text and numbers
    // ------------------------------------------------------------------------------------------------------------------

    /** Strings read as numbers of a type. */
    static Layout toNumbers(Layout x, DType type) {
        return each("strings_astype", x, t -> {
            final Object out = type.store(t.length);
            for (int i = 0; i < t.length; i++) {
                final String s = t.string(i).trim();
                try {
                    if (type.isTime()) {
                        ((long[]) out)[i] = type.kind == DType.Kind.DATETIME ? Numerals.parseDate(s, type.unit)[0] : Long.parseLong(s);
                    } else if (type.isBool()) {
                        ((byte[]) out)[i] = (byte) (s.equalsIgnoreCase("true") || s.equals("1") ? 1 : s.equalsIgnoreCase("false")
                            || s.equals("0") ? 0 : Integer.parseInt(s) != 0 ? 1 : 0);
                    } else if (type.isInteger()) {
                        store(type, out, i, type.kind == DType.Kind.UINT64 ? Long.parseUnsignedLong(s) : Long.parseLong(s));
                    } else if (type.isComplex()) {
                        final Complex c = complex(s);
                        store(type, out, 2 * i, c.re());
                        store(type, out, 2 * i + 1, c.im());
                    } else {
                        store(type, out, i, real(s));
                    }
                } catch (NumberFormatException e) {
                    throw new IllegalArgumentException("string " + i + ", '" + s + "', is not a " + type.name());
                }
            }
            return new Layout.Numbers(Column.of(type, out));
        });
    }

    static double real(String s) {
        return switch (s.toLowerCase(Locale.ROOT)) {
            case "nan", "+nan", "-nan" -> Double.NaN;
            case "inf", "+inf", "infinity", "+infinity" -> Double.POSITIVE_INFINITY;
            case "-inf", "-infinity" -> Double.NEGATIVE_INFINITY;
            default -> Double.parseDouble(s);
        };
    }

    private static Complex complex(String s) {
        final String t = s.replace("(", "").replace(")", "").replace("i", "j");
        if (!t.endsWith("j")) {
            return new Complex(real(t), 0);
        }
        final String u = t.substring(0, t.length() - 1);
        for (int i = u.length() - 1; i > 0; i--) {
            if ((u.charAt(i) == '+' || u.charAt(i) == '-') && Character.toLowerCase(u.charAt(i - 1)) != 'e') {
                return new Complex(real(u.substring(0, i)), real(u.substring(i)));
            }
        }
        return new Complex(0, real(u));
    }

    private static void store(DType t, Object out, int i, double v) {
        switch (out) {
            case double[] d -> d[i] = v;
            case float[] f -> f[i] = (float) v;
            case short[] h -> h[i] = Float.floatToFloat16((float) v);
            default -> store(t, out, i, (long) v);
        }
    }

    private static void store(DType t, Object out, int i, long v) {
        if (Arith.wrap(t.kind, v) != v) {
            throw new NumberFormatException();
        }
        switch (out) {
            case byte[] b -> b[i] = (byte) v;
            case short[] s -> s[i] = (short) v;
            case int[] n -> n[i] = (int) v;
            default -> ((long[]) out)[i] = v;
        }
    }

    /** Numbers written as text. */
    static Layout fromNumbers(Layout x) {
        final Layout y = x.now();
        if (y instanceof Layout.Numbers n) {
            final Out out = new Out(n.length, n.length * 8);
            final Column c = n.column;
            for (int i = 0; i < n.length; i++) {
                out.add(Show.number(c, i)).end();
            }
            return out.text(null);
        }
        return y instanceof Layout.Text ? y : y.map(Strings::fromNumbers);
    }
}
