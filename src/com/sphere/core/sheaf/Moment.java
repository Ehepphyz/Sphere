package com.sphere.core.sheaf;

import java.time.Duration;
import java.time.Instant;

/** A date, or a duration, as a column gives one out: a count of a unit. */
public record Moment(long count, DType type) {

    /** Of a text such as 2026-12-23T14:30:00, counted in the unit it goes down to when none is given. */
    public static Moment date(String text, String unit) {
        final String u = unit != null ? unit : Numerals.unitOf(text);
        try {
            return new Moment(Numerals.parseDate(text, u)[0], DType.datetime(u));
        } catch (java.time.DateTimeException | NumberFormatException e) {
            throw new IllegalArgumentException("not a date: " + text, e);
        }
    }

    public static Moment span(long count, String unit) {
        return new Moment(count, DType.timedelta(unit));
    }

    public boolean isNone() {
        return count == Numerals.NAT;
    }

    /** A date as Java's, to the nanosecond. */
    public Instant instant() {
        final long ns = Numerals.convertDate(count, type.unit.isEmpty() ? "s" : type.unit, "us");
        return Instant.EPOCH.plus(ns, java.time.temporal.ChronoUnit.MICROS)
            .plusNanos("ns".equals(type.unit) ? Math.floorMod(count, 1000L) : 0);
    }

    public Duration duration() {
        final long[] r = DType.ratio(type.unit.isEmpty() ? "s" : type.unit, "ns");
        return Duration.ofNanos(Math.floorDiv(Math.multiplyExact(count, r[0]), r[1]));
    }

    @Override
    public String toString() {
        return type.kind == DType.Kind.DATETIME ? Numerals.date(count, type.unit) : Numerals.duration(count, type.unit);
    }
}
