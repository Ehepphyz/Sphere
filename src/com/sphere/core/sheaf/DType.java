package com.sphere.core.sheaf;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * The type of the numbers of a column: what one holds, how it is stored, what it becomes beside another.
 *
 * <p>Numbers of up to 64 bits are kept in the Java array of their width, unsigned ones by their bits, a half-precision
 * number as its 16 bits, a complex number as two neighbors (real, imaginary), a date or a duration as a count of its unit.
 */
public final class DType {

    /** What a number is. */
    public enum Kind {
        BOOL("bool", 1, "?"), INT8("int8", 1, "i1"), INT16("int16", 2, "i2"), INT32("int32", 4, "i4"), INT64("int64", 8, "i8"),
        UINT8("uint8", 1, "u1"), UINT16("uint16", 2, "u2"), UINT32("uint32", 4, "u4"), UINT64("uint64", 8, "u8"),
        FLOAT16("float16", 2, "f2"), FLOAT32("float32", 4, "f4"), FLOAT64("float64", 8, "f8"),
        COMPLEX64("complex64", 8, "c8"), COMPLEX128("complex128", 16, "c16"),
        DATETIME("datetime64", 8, "M8"), TIMEDELTA("timedelta64", 8, "m8");

        final String label;
        final int bytes;
        final String code;

        Kind(String label, int bytes, String code) {
            this.label = label;
            this.bytes = bytes;
            this.code = code;
        }
    }

    public static final DType BOOL = new DType(Kind.BOOL, "");
    public static final DType INT8 = new DType(Kind.INT8, "");
    public static final DType INT16 = new DType(Kind.INT16, "");
    public static final DType INT32 = new DType(Kind.INT32, "");
    public static final DType INT64 = new DType(Kind.INT64, "");
    public static final DType UINT8 = new DType(Kind.UINT8, "");
    public static final DType UINT16 = new DType(Kind.UINT16, "");
    public static final DType UINT32 = new DType(Kind.UINT32, "");
    public static final DType UINT64 = new DType(Kind.UINT64, "");
    public static final DType FLOAT16 = new DType(Kind.FLOAT16, "");
    public static final DType FLOAT32 = new DType(Kind.FLOAT32, "");
    public static final DType FLOAT64 = new DType(Kind.FLOAT64, "");
    public static final DType COMPLEX64 = new DType(Kind.COMPLEX64, "");
    public static final DType COMPLEX128 = new DType(Kind.COMPLEX128, "");

    private static final Map<String, DType> BY_NAME = new HashMap<>();

    static {
        for (DType t : new DType[] {BOOL, INT8, INT16, INT32, INT64, UINT8, UINT16, UINT32, UINT64, FLOAT16, FLOAT32, FLOAT64,
            COMPLEX64, COMPLEX128}) {
            BY_NAME.put(t.kind.label, t);
            BY_NAME.put(t.kind.code, t);
        }
        BY_NAME.put("b1", BOOL);
        BY_NAME.put("int", INT64);
        BY_NAME.put("float", FLOAT64);
        BY_NAME.put("double", FLOAT64);
        BY_NAME.put("complex", COMPLEX128);
        BY_NAME.put("long", INT64);
    }

    /** The units of dates and durations, each with how many of the next one it holds (years and months have no fixed length). */
    static final String[] UNITS = {"Y", "M", "W", "D", "h", "m", "s", "ms", "us", "ns", "ps", "fs", "as"};
    private static final long[] PER = {12, 0, 7, 24, 60, 60, 1000, 1000, 1000, 1000, 1000, 1000};

    public final Kind kind;
    /** Of a date or a duration, "ns" or "25us"; empty for a number, or for a count without a unit. */
    public final String unit;

    private DType(Kind kind, String unit) {
        this.kind = kind;
        this.unit = unit;
    }

    public static DType datetime(String unit) {
        return new DType(Kind.DATETIME, unit);
    }

    public static DType timedelta(String unit) {
        return new DType(Kind.TIMEDELTA, unit);
    }

    /** From a name ("float32", "datetime64[ns]") or a NumPy code ("&lt;f4", "|b1", "&lt;M8[us]"); null when it is none. */
    public static DType find(String name) {
        String s = name.trim();
        if (!s.isEmpty() && "<>=|".indexOf(s.charAt(0)) >= 0) {
            s = s.substring(1);
        }
        final DType known = BY_NAME.get(s);
        if (known != null) {
            return known;
        }
        final int b = s.indexOf('[');
        final String head = b < 0 ? s : s.substring(0, b);
        final String unit = b < 0 ? "" : s.substring(b + 1, s.length() - 1);
        return switch (head) {
            case "datetime64", "M8" -> datetime(unit);
            case "timedelta64", "m8" -> timedelta(unit);
            default -> null;
        };
    }

    public static DType of(String name) {
        final DType t = find(name);
        if (t == null) {
            throw new IllegalArgumentException("no number type '" + name + "': bool, int8 to int64, uint8 to uint64, float16, float32,"
                + " float64, complex64, complex128, datetime64[unit] or timedelta64[unit]");
        }
        return t;
    }

    public String name() {
        return unit.isEmpty() ? kind.label : kind.label + "[" + unit + "]";
    }

    /** As NumPy writes it, little-endian. */
    public String code() {
        final String order = kind.bytes == 1 ? "|" : "<";
        return kind == Kind.BOOL ? "|b1" : order + kind.code + (unit.isEmpty() ? "" : "[" + unit + "]");
    }

    public int bytes() {
        return kind.bytes;
    }

    public boolean isBool() {
        return kind == Kind.BOOL;
    }

    /** An integer, a boolean not being one. */
    public boolean isInteger() {
        return kind.ordinal() >= Kind.INT8.ordinal() && kind.ordinal() <= Kind.UINT64.ordinal();
    }

    public boolean isUnsigned() {
        return kind.ordinal() >= Kind.UINT8.ordinal() && kind.ordinal() <= Kind.UINT64.ordinal();
    }

    public boolean isFloat() {
        return kind == Kind.FLOAT16 || kind == Kind.FLOAT32 || kind == Kind.FLOAT64;
    }

    public boolean isComplex() {
        return kind == Kind.COMPLEX64 || kind == Kind.COMPLEX128;
    }

    public boolean isTime() {
        return kind == Kind.DATETIME || kind == Kind.TIMEDELTA;
    }

    /** Whether a long holds it (integers, booleans, dates): the others are floating point. */
    public boolean isDiscrete() {
        return isInteger() || isBool() || isTime();
    }

    public boolean isNumeric() {
        return !isTime();
    }

    /** How many array cells one number takes. */
    int cells() {
        return isComplex() ? 2 : 1;
    }

    /** The array that holds n of them. */
    Object store(int n) {
        final int cells = Math.multiplyExact(n, cells());
        return switch (kind) {
            case BOOL, INT8, UINT8 -> new byte[cells];
            case INT16, UINT16, FLOAT16 -> new short[cells];
            case INT32, UINT32 -> new int[cells];
            case INT64, UINT64, DATETIME, TIMEDELTA -> new long[cells];
            case FLOAT32, COMPLEX64 -> new float[cells];
            case FLOAT64, COMPLEX128 -> new double[cells];
        };
    }

    /** The real type of a complex number's parts; a real type itself. */
    public DType real() {
        return switch (kind) {
            case COMPLEX64 -> FLOAT32;
            case COMPLEX128 -> FLOAT64;
            default -> this;
        };
    }

    public DType complex() {
        return switch (kind) {
            case COMPLEX64, FLOAT32, FLOAT16 -> COMPLEX64;
            default -> COMPLEX128;
        };
    }

    /** What an operation that has no integer answer (a square root, a quotient) gives. */
    public DType floating() {
        return switch (kind) {
            case FLOAT16, FLOAT32, FLOAT64, COMPLEX64, COMPLEX128, DATETIME, TIMEDELTA -> this;
            case BOOL, INT8, UINT8 -> FLOAT16;
            case INT16, UINT16 -> FLOAT32;
            default -> FLOAT64;
        };
    }

    /** What many of them add up to: 64 bits, so that no narrow type overflows. */
    public DType summed() {
        return switch (kind) {
            case BOOL, INT8, INT16, INT32, INT64 -> INT64;
            case UINT8, UINT16, UINT32, UINT64 -> UINT64;
            default -> this;
        };
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Two types side by side
    // ------------------------------------------------------------------------------------------------------------------

    /** The smallest type that holds the values of both. */
    public static DType common(DType a, DType b) {
        if (a.equals(b)) {
            return a;
        }
        if (a.isTime() || b.isTime()) {
            return commonTime(a, b);
        }
        if (a.isBool()) {
            return b;
        }
        if (b.isBool()) {
            return a;
        }
        if (a.isComplex() || b.isComplex()) {
            final DType r = common(a.real(), b.real());
            return r.kind == Kind.FLOAT64 || (!r.isFloat() && r.floating().kind == Kind.FLOAT64) ? COMPLEX128 : COMPLEX64;
        }
        if (a.isFloat() || b.isFloat()) {
            final DType x = a.isFloat() ? a : a.floating();
            final DType y = b.isFloat() ? b : b.floating();
            return x.bytes() >= y.bytes() ? x : y;
        }
        if (a.isUnsigned() == b.isUnsigned()) {
            return a.bytes() >= b.bytes() ? a : b;
        }
        final DType u = a.isUnsigned() ? a : b;
        final DType s = a.isUnsigned() ? b : a;
        if (s.bytes() > u.bytes()) {
            return s;
        }
        return switch (u.kind) {
            case UINT8 -> INT16;
            case UINT16 -> INT32;
            case UINT32 -> INT64;
            default -> FLOAT64;
        };
    }

    private static DType commonTime(DType a, DType b) {
        if (a.isTime() && b.isTime()) {
            final Kind k = a.kind == Kind.DATETIME || b.kind == Kind.DATETIME ? Kind.DATETIME : Kind.TIMEDELTA;
            return new DType(k, finer(a.unit, b.unit));
        }
        final DType t = a.isTime() ? a : b;
        final DType n = a.isTime() ? b : a;
        if (n.isInteger() || n.isBool()) {
            return t;
        }
        throw new IllegalArgumentException("a " + t.name() + " and a " + n.name() + " have no common type");
    }

    /**
     * Beside a number written in a program (2, 0.5), which takes the type of the column it meets: only its family counts
     * (an integer beside floats is a float of theirs, a real beside integers makes them float64).
     */
    public static DType commonWithLiteral(DType column, DType literal) {
        if (column.isTime()) {
            return common(column, literal);
        }
        if (literal.isComplex()) {
            return column.isComplex() ? column : column.isFloat() ? column.complex() : COMPLEX128;
        }
        if (literal.isFloat()) {
            return column.isFloat() || column.isComplex() ? column : FLOAT64;
        }
        if (literal.isInteger()) {
            return column.isBool() ? INT64 : column;
        }
        return column;
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Units of time
    // ------------------------------------------------------------------------------------------------------------------

    private static int unitAt(String unit) {
        final String u = unit.replaceFirst("^\\d+", "");
        for (int i = 0; i < UNITS.length; i++) {
            if (UNITS[i].equals(u)) {
                return i;
            }
        }
        throw new IllegalArgumentException("no unit of time '" + unit + "': " + String.join(", ", UNITS));
    }

    private static long multiple(String unit) {
        final String digits = unit.replaceFirst("\\D+$", "");
        return digits.isEmpty() ? 1 : Long.parseLong(digits);
    }

    static String finer(String a, String b) {
        if (a.isEmpty()) {
            return b;
        }
        if (b.isEmpty() || a.equals(b)) {
            return a;
        }
        final int i = unitAt(a);
        final int j = unitAt(b);
        if (i == j) {
            final long g = java.math.BigInteger.valueOf(multiple(a)).gcd(java.math.BigInteger.valueOf(multiple(b))).longValue();
            return (g == 1 ? "" : Long.toString(g)) + UNITS[i];
        }
        return UNITS[Math.max(i, j)];
    }

    /** How many {@code to} one {@code from} holds, as numerator and denominator; null between a calendar unit and a fixed one. */
    static long[] ratio(String from, String to) {
        if (from.isEmpty() || to.isEmpty() || from.equals(to)) {
            return new long[] {1, 1};
        }
        final int i = unitAt(from);
        final int j = unitAt(to);
        if (i < 2 != j < 2) {
            return null;
        }
        long up = multiple(from);
        long down = multiple(to);
        for (int k = i; k < j; k++) {
            up = Math.multiplyExact(up, PER[k]);
        }
        for (int k = j; k < i; k++) {
            down = Math.multiplyExact(down, PER[k]);
        }
        final long g = java.math.BigInteger.valueOf(up).gcd(java.math.BigInteger.valueOf(down)).longValue();
        return new long[] {up / g, down / g};
    }

    /** Seconds in one unit; NaN for months and years. */
    static double seconds(String unit) {
        final long[] r = ratio(unit.isEmpty() ? "s" : unit, "s");
        return r == null ? Double.NaN : (double) r[0] / r[1];
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof DType t && t.kind == kind && t.unit.equals(unit);
    }

    @Override
    public int hashCode() {
        return kind.hashCode() * 31 + unit.hashCode();
    }

    @Override
    public String toString() {
        return name();
    }

    /** The type of a Java number as a column would hold it. */
    static DType ofValue(Object v) {
        return switch (v) {
            case Boolean _ -> BOOL;
            case Byte _ -> INT8;
            case Short _ -> INT16;
            case Integer _ -> INT32;
            case Long _ -> INT64;
            case java.math.BigInteger b -> b.signum() >= 0 && b.bitLength() > 63 ? UINT64 : INT64;
            case Float _ -> FLOAT32;
            case Double _ -> FLOAT64;
            case Complex _ -> COMPLEX128;
            case Moment m -> m.type();
            case java.time.Instant _ -> datetime("ns");
            case java.time.LocalDateTime _ -> datetime("ns");
            case java.time.LocalDate _ -> datetime("D");
            case java.time.Duration _ -> timedelta("ns");
            default -> throw new IllegalArgumentException("a " + v.getClass().getSimpleName().toLowerCase(Locale.ROOT)
                + " is not a number");
        };
    }
}
