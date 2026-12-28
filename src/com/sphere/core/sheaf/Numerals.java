package com.sphere.core.sheaf;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/** Numbers, dates and durations written for a reader, and read back. */
final class Numerals {

    private Numerals() {
    }

    /** The shortest decimal that reads back as the same double, without a needless ".0". */
    static String text(double v) {
        if (Double.isNaN(v)) {
            return "nan";
        }
        if (Double.isInfinite(v)) {
            return v > 0 ? "inf" : "-inf";
        }
        if (v == Math.rint(v) && Math.abs(v) < 1e16) {
            return v == 0 && 1 / v < 0 ? "-0" : Long.toString((long) v);
        }
        return tidy(Double.toString(v));
    }

    static String text(float v) {
        if (Float.isNaN(v) || Float.isInfinite(v) || (v == Math.rint(v) && Math.abs(v) < 1e16)) {
            return text((double) v);
        }
        return tidy(Float.toString(v));
    }

    private static String tidy(String s) {
        final int e = s.indexOf('E');
        if (e < 0) {
            return s;
        }
        final String mantissa = s.substring(0, e).replaceFirst("\\.0$", "");
        final int power = Integer.parseInt(s.substring(e + 1));
        if (power < 0 && power >= -4) {
            final String sign = mantissa.startsWith("-") ? "-" : "";
            return sign + "0." + "0".repeat(-power - 1) + mantissa.replace("-", "").replace(".", "");
        }
        if (power > 0 && power < 16) {
            return new java.math.BigDecimal(s).toPlainString();
        }
        return mantissa + "e" + (power < 0 ? "-" : "+") + (Math.abs(power) < 10 ? "0" : "") + Math.abs(power);
    }

    /** With a given number of significant digits, for tables. */
    static String brief(double v, int digits) {
        if (Double.isNaN(v) || Double.isInfinite(v) || (v == Math.rint(v) && Math.abs(v) < Math.pow(10, digits))) {
            return text(v);
        }
        return text(new java.math.BigDecimal(v).round(new java.math.MathContext(digits)).doubleValue());
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Dates and durations
    // ------------------------------------------------------------------------------------------------------------------

    /** The number of dates and durations that says there is none (NumPy's NaT). */
    static final long NAT = Long.MIN_VALUE;

    private static String base(String unit) {
        return unit.replaceFirst("^\\d+", "");
    }

    private static long times(String unit) {
        final String d = unit.replaceFirst("\\D+$", "");
        return d.isEmpty() ? 1 : Long.parseLong(d);
    }

    /** ISO 8601, to the precision of the unit. */
    static String date(long count, String unit) {
        if (count == NAT) {
            return "NaT";
        }
        final long v = count * times(unit);
        return switch (base(unit)) {
            case "" -> Long.toString(v);
            case "Y" -> Long.toString(1970 + v);
            case "M" -> YearMonth.of(1970, 1).plusMonths(v).toString();
            case "W" -> LocalDate.ofEpochDay(v * 7).toString();
            case "D" -> LocalDate.ofEpochDay(v).toString();
            case "h" -> at(v * 3600, 0).format(DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH"));
            case "m" -> at(v * 60, 0).format(DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm"));
            case "s" -> at(v, 0).format(DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss"));
            case "ms" -> fraction(v, 1000L, 3);
            case "us" -> fraction(v, 1_000_000L, 6);
            case "ns" -> fraction(v, 1_000_000_000L, 9);
            case "ps" -> fraction(v, 1_000_000_000_000L, 12);
            case "fs" -> fraction(v, 1_000_000_000_000_000L, 15);
            case "as" -> fraction(v, 1_000_000_000_000_000_000L, 18);
            default -> v + unit;
        };
    }

    private static LocalDateTime at(long seconds, int nanos) {
        return LocalDateTime.ofEpochSecond(seconds, nanos, ZoneOffset.UTC);
    }

    private static String fraction(long v, long per, int digits) {
        final long s = Math.floorDiv(v, per);
        final long f = Math.floorMod(v, per);
        return at(s, 0).format(DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss"))
            + "." + String.format(Locale.ROOT, "%0" + digits + "d", f);
    }

    static String duration(long count, String unit) {
        if (count == NAT) {
            return "NaT";
        }
        final String name = switch (base(unit)) {
            case "Y" -> "years";
            case "M" -> "months";
            case "W" -> "weeks";
            case "D" -> "days";
            case "h" -> "hours";
            case "m" -> "minutes";
            case "s" -> "seconds";
            case "ms" -> "milliseconds";
            case "us" -> "microseconds";
            case "ns" -> "nanoseconds";
            case "ps" -> "picoseconds";
            case "fs" -> "femtoseconds";
            case "as" -> "attoseconds";
            default -> "";
        };
        return (count * times(unit) + " " + name).trim();
    }

    /** A count of a unit since 1970 from ISO 8601 text; the unit is the one the text is precise to when none is given. */
    static long[] parseDate(String text, String unit) {
        final String s = text.trim().replace(' ', 'T').replaceFirst("Z$", "");
        if (s.equalsIgnoreCase("NaT") || s.isEmpty()) {
            return new long[] {NAT, 0};
        }
        final int t = s.indexOf('T');
        final String day = t < 0 ? s : s.substring(0, t);
        final LocalDate d = day.length() <= 4 ? LocalDate.of(Integer.parseInt(day), 1, 1)
            : day.length() == 7 ? YearMonth.parse(day).atDay(1) : LocalDate.parse(day);
        long seconds = d.toEpochDay() * 86400;
        long nanos = 0;
        if (t >= 0) {
            final String clock = s.substring(t + 1);
            final LocalTime lt = clock.length() == 2 ? LocalTime.of(Integer.parseInt(clock), 0) : LocalTime.parse(clock);
            seconds += lt.toSecondOfDay();
            nanos = lt.getNano();
        }
        return new long[] {fromSeconds(seconds, nanos, unit), 1};
    }

    /** The unit an ISO 8601 text is precise to. */
    static String unitOf(String text) {
        final String s = text.trim().replaceFirst("Z$", "");
        final int dot = s.indexOf('.');
        if (dot >= 0) {
            final int digits = s.length() - dot - 1;
            return digits <= 3 ? "ms" : digits <= 6 ? "us" : "ns";
        }
        return switch (s.length()) {
            case 4 -> "Y";
            case 7 -> "M";
            case 10 -> "D";
            case 13 -> "h";
            case 16 -> "m";
            default -> "s";
        };
    }

    private static long fromSeconds(long seconds, long nanos, String unit) {
        final long n = times(unit);
        final long v = switch (base(unit)) {
            case "Y" -> LocalDate.ofEpochDay(Math.floorDiv(seconds, 86400L)).getYear() - 1970L;
            case "M" -> {
                final LocalDate d = LocalDate.ofEpochDay(Math.floorDiv(seconds, 86400L));
                yield (d.getYear() - 1970L) * 12 + d.getMonthValue() - 1;
            }
            case "W" -> Math.floorDiv(seconds, 7 * 86400L);
            case "D" -> Math.floorDiv(seconds, 86400L);
            case "h" -> Math.floorDiv(seconds, 3600L);
            case "m" -> Math.floorDiv(seconds, 60L);
            case "s", "" -> seconds;
            case "ms" -> Math.addExact(Math.multiplyExact(seconds, 1000L), nanos / 1_000_000);
            case "us" -> Math.addExact(Math.multiplyExact(seconds, 1_000_000L), nanos / 1000);
            case "ns" -> Math.addExact(Math.multiplyExact(seconds, 1_000_000_000L), nanos);
            case "ps" -> Math.addExact(Math.multiplyExact(seconds, 1_000_000_000_000L), nanos * 1000);
            default -> throw new IllegalArgumentException("no date in units of " + unit);
        };
        return Math.floorDiv(v, n);
    }

    static long count(Object time, String unit) {
        return switch (time) {
            case Instant i -> fromSeconds(i.getEpochSecond(), i.getNano(), unit);
            case LocalDateTime d -> fromSeconds(d.toEpochSecond(ZoneOffset.UTC), d.getNano(), unit);
            case LocalDate d -> fromSeconds(d.toEpochDay() * 86400, 0, unit);
            case Duration d -> {
                final long[] r = DType.ratio("ns", unit);
                yield Math.floorDiv(Math.multiplyExact(d.toNanos(), r[0]), r[1]);
            }
            default -> throw new IllegalArgumentException("not a time: " + time);
        };
    }

    /** A date of one unit in another, calendar units included. */
    static long convertDate(long v, String from, String to) {
        if (v == NAT || from.equals(to)) {
            return v;
        }
        final long[] r = DType.ratio(from, to);
        if (r != null) {
            return r[1] == 1 ? v * r[0] : Math.floorDiv(v * r[0], r[1]);
        }
        if ("Y".equals(base(from)) || "M".equals(base(from))) {
            final long months = v * times(from) * ("Y".equals(base(from)) ? 12 : 1);
            return fromSeconds(YearMonth.of(1970, 1).plusMonths(months).atDay(1).toEpochDay() * 86400, 0, to);
        }
        final long[] s = DType.ratio(from, "s");
        return fromSeconds(Math.floorDiv(v * s[0], s[1]), 0, to);
    }
}
