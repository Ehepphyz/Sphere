package com.sphere.core.sheaf;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.DoubleBinaryOperator;
import java.util.function.DoublePredicate;
import java.util.function.DoubleUnaryOperator;
import java.util.function.LongBinaryOperator;
import java.util.function.LongUnaryOperator;

/**
 * An operation on numbers, one place at a time: its name and symbol, the type it computes in and the one it gives, and the
 * methods of {@link Arith} that do it.
 */
public final class Op {

    /** How the types of the operands decide the one it computes in, and the one it gives. */
    enum Rule {
        /** In the common type, which it gives. */
        SAME,
        /** In the common real (or complex) type, which it gives: an integer is made a float first. */
        FLOAT,
        /** As FLOAT, integers of any width as float64: a quotient. */
        QUOTIENT,
        /** In the common type, giving a boolean. */
        COMPARE,
        /** On whether each operand is not zero, giving a boolean. */
        LOGIC,
        /** In the common type, which must not be a real one, giving it. */
        BITS,
        /** In the real type, giving a boolean. */
        ASK,
        /** One of two values by a boolean. */
        CHOOSE,
        /** From a complex number to a real one. */
        PART
    }

    interface DoubleTest {
        boolean test(double a, double b);
    }

    interface LongTest {
        boolean test(long a, long b);
    }

    private static final Map<String, Op> ALL = new LinkedHashMap<>();
    private static final Map<String, Op> BY_SYMBOL = new LinkedHashMap<>();

    public final String name;
    /** What a program writes between two operands; empty when it has none. */
    public final String symbol;
    public final int arity;
    public final String help;
    final Rule rule;
    /** The method of Arith. */
    final String method;
    DoubleUnaryOperator d1;
    DoubleBinaryOperator d2;
    LongUnaryOperator l1;
    LongBinaryOperator l2;
    LongBinaryOperator u2;
    DoublePredicate ask;
    DoubleTest dt;
    LongTest lt;
    LongTest ut;
    /** Whether it works on complex numbers. */
    boolean complex;
    /** Roughly how many additions it costs. */
    final int cost;

    private Op(String name, String symbol, int arity, Rule rule, String method, int cost, String help) {
        this.name = name;
        this.symbol = symbol;
        this.arity = arity;
        this.rule = rule;
        this.method = method;
        this.cost = cost;
        this.help = help;
        ALL.put(name, this);
        if (!symbol.isEmpty()) {
            BY_SYMBOL.put(symbol + arity, this);
        }
    }

    private static Op unary(String name, String method, Rule rule, int cost, DoubleUnaryOperator d, LongUnaryOperator l, String help) {
        final Op o = new Op(name, "", 1, rule, method, cost, help);
        o.d1 = d;
        o.l1 = l;
        return o;
    }

    private static Op binary(String name, String symbol, String method, Rule rule, int cost, DoubleBinaryOperator d,
        LongBinaryOperator l, LongBinaryOperator u, String help) {
        final Op o = new Op(name, symbol, 2, rule, method, cost, help);
        o.d2 = d;
        o.l2 = l;
        o.u2 = u;
        return o;
    }

    private static Op compare(String name, String symbol, String method, DoubleTest d, LongTest l, LongTest u, String help) {
        final Op o = new Op(name, symbol, 2, Rule.COMPARE, method, 1, help);
        o.dt = d;
        o.lt = l;
        o.ut = u;
        return o;
    }

    private static Op ask(String name, String method, DoublePredicate p, String help) {
        final Op o = new Op(name, "", 1, Rule.ASK, method, 1, help);
        o.ask = p;
        return o;
    }

    private Op onComplex() {
        complex = true;
        return this;
    }

    // ------------------------------------------------------------------------------------------------------------------
    // The operations
    // ------------------------------------------------------------------------------------------------------------------

    public static final Op ADD = binary("add", "+", "add", Rule.SAME, 1, Arith::add, Arith::add, null, "a + b").onComplex();
    public static final Op SUBTRACT = binary("subtract", "-", "subtract", Rule.SAME, 1, Arith::subtract, Arith::subtract, null,
        "a - b").onComplex();
    public static final Op MULTIPLY = binary("multiply", "*", "multiply", Rule.SAME, 1, Arith::multiply, Arith::multiply, null,
        "a * b").onComplex();
    public static final Op DIVIDE = binary("divide", "/", "divide", Rule.QUOTIENT, 8, Arith::divide, null, null,
        "a / b, a real number even between integers").onComplex();
    public static final Op FLOOR_DIVIDE = binary("floor_divide", "//", "floorDivide", Rule.SAME, 16, Arith::floorDivide,
        Arith::floorDivide, Arith::floorDivideU, "the integer below a / b");
    public static final Op REMAINDER = binary("remainder", "%", "remainder", Rule.SAME, 16, Arith::remainder, Arith::remainder,
        Arith::remainderU, "what is left of a by b, with the sign of b");
    public static final Op FMOD = binary("fmod", "", "fmod", Rule.SAME, 16, Arith::fmod, Arith::fmod, Arith::fmodU,
        "what is left of a by b, with the sign of a");
    public static final Op POWER = binary("power", "**", "power", Rule.SAME, 40, Arith::power, Arith::power, null,
        "a to the power b").onComplex();
    public static final Op FLOAT_POWER = binary("float_power", "", "power", Rule.QUOTIENT, 40, Arith::power, null, null,
        "a to the power b, in real numbers").onComplex();

    public static final Op NEGATIVE = unary("negative", "negative", Rule.SAME, 1, Arith::negative, Arith::negative, "-a").onComplex();
    public static final Op POSITIVE = unary("positive", "positive", Rule.SAME, 1, Arith::positive, Arith::positive, "a").onComplex();
    public static final Op ABSOLUTE = unary("absolute", "absolute", Rule.SAME, 1, Arith::absolute, Arith::absolute,
        "the magnitude of a");
    public static final Op SIGN = unary("sign", "sign", Rule.SAME, 2, Arith::sign, Arith::sign,
        "-1, 0 or 1; for a complex number, its direction").onComplex();
    public static final Op SQUARE = unary("square", "square", Rule.SAME, 1, Arith::square, Arith::square, "a * a").onComplex();
    public static final Op RECIPROCAL = unary("reciprocal", "reciprocal", Rule.SAME, 8, Arith::reciprocal, Arith::reciprocal,
        "1 / a").onComplex();
    public static final Op CONJUGATE = unary("conjugate", "positive", Rule.SAME, 1, Arith::positive, Arith::positive,
        "the complex conjugate of a").onComplex();
    public static final Op SQRT = unary("sqrt", "sqrt", Rule.FLOAT, 10, Arith::sqrt, null, "the square root of a").onComplex();
    public static final Op CBRT = unary("cbrt", "cbrt", Rule.FLOAT, 30, Arith::cbrt, null, "the cube root of a");
    public static final Op HYPOT = binary("hypot", "", "hypot", Rule.FLOAT, 14, Arith::hypot, null, null, "sqrt(a**2 + b**2)");

    public static final Op EXP = unary("exp", "exp", Rule.FLOAT, 30, Arith::exp, null, "e to the power a").onComplex();
    public static final Op EXP2 = unary("exp2", "exp2", Rule.FLOAT, 40, Arith::exp2, null, "2 to the power a");
    public static final Op EXPM1 = unary("expm1", "expm1", Rule.FLOAT, 40, Arith::expm1, null, "exp(a) - 1, exact for a small a");
    public static final Op LOG = unary("log", "log", Rule.FLOAT, 30, Arith::log, null, "the natural logarithm of a").onComplex();
    public static final Op LOG2 = unary("log2", "log2", Rule.FLOAT, 35, Arith::log2, null, "the base-2 logarithm of a").onComplex();
    public static final Op LOG10 = unary("log10", "log10", Rule.FLOAT, 35, Arith::log10, null, "the base-10 logarithm of a")
        .onComplex();
    public static final Op LOG1P = unary("log1p", "log1p", Rule.FLOAT, 40, Arith::log1p, null, "log(1 + a), exact for a small a");
    public static final Op LOGADDEXP = binary("logaddexp", "", "logaddexp", Rule.FLOAT, 80, Arith::logaddexp, null, null,
        "log(exp(a) + exp(b)) without overflow");
    public static final Op LOGADDEXP2 = binary("logaddexp2", "", "logaddexp2", Rule.FLOAT, 80, Arith::logaddexp2, null, null,
        "log2(2**a + 2**b) without overflow");

    public static final Op SIN = unary("sin", "sin", Rule.FLOAT, 30, Arith::sin, null, "the sine of a").onComplex();
    public static final Op COS = unary("cos", "cos", Rule.FLOAT, 30, Arith::cos, null, "the cosine of a").onComplex();
    public static final Op TAN = unary("tan", "tan", Rule.FLOAT, 40, Arith::tan, null, "the tangent of a").onComplex();
    public static final Op ARCSIN = unary("arcsin", "arcsin", Rule.FLOAT, 50, Arith::arcsin, null, "the angle whose sine is a");
    public static final Op ARCCOS = unary("arccos", "arccos", Rule.FLOAT, 50, Arith::arccos, null, "the angle whose cosine is a");
    public static final Op ARCTAN = unary("arctan", "arctan", Rule.FLOAT, 50, Arith::arctan, null, "the angle whose tangent is a");
    public static final Op ARCTAN2 = binary("arctan2", "", "arctan2", Rule.FLOAT, 70, Arith::arctan2, null, null,
        "the angle of the point (b, a), in (-pi, pi]");
    public static final Op SINH = unary("sinh", "sinh", Rule.FLOAT, 50, Arith::sinh, null, "the hyperbolic sine of a").onComplex();
    public static final Op COSH = unary("cosh", "cosh", Rule.FLOAT, 50, Arith::cosh, null, "the hyperbolic cosine of a").onComplex();
    public static final Op TANH = unary("tanh", "tanh", Rule.FLOAT, 50, Arith::tanh, null, "the hyperbolic tangent of a").onComplex();
    public static final Op ARCSINH = unary("arcsinh", "arcsinh", Rule.FLOAT, 60, Arith::arcsinh, null, "the number whose sinh is a");
    public static final Op ARCCOSH = unary("arccosh", "arccosh", Rule.FLOAT, 60, Arith::arccosh, null, "the number whose cosh is a");
    public static final Op ARCTANH = unary("arctanh", "arctanh", Rule.FLOAT, 60, Arith::arctanh, null, "the number whose tanh is a");
    public static final Op DEGREES = unary("degrees", "degrees", Rule.FLOAT, 1, Arith::degrees, null, "radians made degrees");
    public static final Op RADIANS = unary("radians", "radians", Rule.FLOAT, 1, Arith::radians, null, "degrees made radians");
    public static final Op DELTA_PHI = binary("delta_phi", "", "deltaPhi", Rule.FLOAT, 6, Arith::deltaPhi, null, null,
        "the difference of two azimuths, the short way round");

    public static final Op FLOOR = unary("floor", "floor", Rule.SAME, 2, Arith::floor, Arith::positive, "the integer below a");
    public static final Op CEIL = unary("ceil", "ceil", Rule.SAME, 2, Arith::ceil, Arith::positive, "the integer above a");
    public static final Op TRUNC = unary("trunc", "trunc", Rule.SAME, 2, Arith::trunc, Arith::positive, "a without its fraction");
    public static final Op RINT = unary("rint", "rint", Rule.SAME, 2, Arith::rint, Arith::positive,
        "the nearest integer, the even one of two as near");
    public static final Op FRACTION = unary("fraction", "fraction", Rule.FLOAT, 3, Arith::fraction, null, "a less its integer part");
    public static final Op MANTISSA = unary("mantissa", "mantissa", Rule.FLOAT, 8, Arith::mantissa, null,
        "m of a = m * 2**e, 0.5 <= |m| < 1");
    public static final Op EXPONENT = unary("exponent", "exponent", Rule.FLOAT, 8, Arith::exponent, null,
        "e of a = m * 2**e, 0.5 <= |m| < 1");
    public static final Op LDEXP = binary("ldexp", "", "ldexp", Rule.FLOAT, 8, Arith::ldexp, null, null, "a * 2**b");
    public static final Op HEAVISIDE = binary("heaviside", "", "heaviside", Rule.FLOAT, 3, Arith::heaviside, null, null,
        "0 below zero, 1 above, b at zero");
    public static final Op COPYSIGN = binary("copysign", "", "copysign", Rule.FLOAT, 1, Arith::copysign, null, null,
        "a with the sign of b");
    public static final Op NEXTAFTER = binary("nextafter", "", "nextafter", Rule.FLOAT, 4, Arith::nextafter, null, null,
        "the number next to a on the way to b");
    public static final Op SPACING = unary("spacing", "spacing", Rule.FLOAT, 4, Arith::spacing, null,
        "how far the next number after a is");

    public static final Op ERF = unary("erf", "erf", Rule.FLOAT, 80, Arith::erf, null, "the error function");
    public static final Op ERFC = unary("erfc", "erfc", Rule.FLOAT, 80, Arith::erfc, null, "1 - erf(a), exact for a large a");
    public static final Op LGAMMA = unary("lgamma", "lgamma", Rule.FLOAT, 80, Arith::lgamma, null, "log |gamma(a)|");
    public static final Op GAMMA = unary("gamma", "gamma", Rule.FLOAT, 80, Arith::gamma, null, "the gamma function");

    public static final Op DIGAMMA = unary("digamma", "digamma", Rule.FLOAT, 60, Arith::digamma, null, "the derivative of lgamma");
    public static final Op TRIGAMMA = unary("trigamma", "trigamma", Rule.FLOAT, 60, Arith::trigamma, null,
        "the derivative of digamma");
    public static final Op POLYGAMMA = binary("polygamma", "", "polygamma", Rule.FLOAT, 300, Arith::polygamma, null, null,
        "the derivative of digamma(b) of the order a: digamma itself for 0, trigamma for 1");

    public static final Op MAXIMUM = binary("maximum", "", "maximum", Rule.SAME, 1, Arith::maximum, Arith::maximum, Arith::maximumU,
        "the larger of the two, NaN if either is");
    public static final Op MINIMUM = binary("minimum", "", "minimum", Rule.SAME, 1, Arith::minimum, Arith::minimum, Arith::minimumU,
        "the smaller of the two, NaN if either is");
    public static final Op FMAX = binary("fmax", "", "fmax", Rule.SAME, 2, Arith::fmax, Arith::maximum, Arith::maximumU,
        "the larger of the two, a NaN set aside");
    public static final Op FMIN = binary("fmin", "", "fmin", Rule.SAME, 2, Arith::fmin, Arith::minimum, Arith::minimumU,
        "the smaller of the two, a NaN set aside");

    public static final Op EQUAL = compare("equal", "==", "equal", Arith::equal, Arith::equal, null, "a == b").onComplex();
    public static final Op NOT_EQUAL = compare("not_equal", "!=", "notEqual", Arith::notEqual, Arith::notEqual, null, "a != b")
        .onComplex();
    public static final Op LESS = compare("less", "<", "less", Arith::less, Arith::less, Arith::lessU, "a < b");
    public static final Op LESS_EQUAL = compare("less_equal", "<=", "lessEqual", Arith::lessEqual, Arith::lessEqual,
        Arith::lessEqualU, "a <= b");
    public static final Op GREATER = compare("greater", ">", "greater", Arith::greater, Arith::greater, Arith::greaterU, "a > b");
    public static final Op GREATER_EQUAL = compare("greater_equal", ">=", "greaterEqual", Arith::greaterEqual, Arith::greaterEqual,
        Arith::greaterEqualU, "a >= b");

    public static final Op LOGICAL_AND = binary("logical_and", "", "logicalAnd", Rule.LOGIC, 1, null, Arith::logicalAnd, null,
        "both are true (not zero)");
    public static final Op LOGICAL_OR = binary("logical_or", "", "logicalOr", Rule.LOGIC, 1, null, Arith::logicalOr, null,
        "one at least is true");
    public static final Op LOGICAL_XOR = binary("logical_xor", "", "logicalXor", Rule.LOGIC, 1, null, Arith::logicalXor, null,
        "one only is true");
    public static final Op LOGICAL_NOT = unary("logical_not", "logicalNot", Rule.LOGIC, 1, null, Arith::logicalNot, "a is false");

    public static final Op BITWISE_AND = binary("bitwise_and", "&", "bitwiseAnd", Rule.BITS, 1, null, Arith::bitwiseAnd, null,
        "the bits set in both; both true");
    public static final Op BITWISE_OR = binary("bitwise_or", "|", "bitwiseOr", Rule.BITS, 1, null, Arith::bitwiseOr, null,
        "the bits set in either; either true");
    public static final Op BITWISE_XOR = binary("bitwise_xor", "^", "bitwiseXor", Rule.BITS, 1, null, Arith::bitwiseXor, null,
        "the bits set in one only; one only true");
    public static final Op INVERT = unary("invert", "invert", Rule.BITS, 1, null, Arith::invert, "every bit the other way; not a");
    public static final Op LEFT_SHIFT = binary("left_shift", "<<", "leftShift", Rule.BITS, 1, null, Arith::leftShift, null,
        "a times 2**b, by moving its bits");
    public static final Op RIGHT_SHIFT = binary("right_shift", ">>", "rightShift", Rule.BITS, 1, null, Arith::rightShift,
        Arith::rightShiftU, "a by 2**b, by moving its bits");
    public static final Op BIT_COUNT = unary("bit_count", "bitCount", Rule.BITS, 1, null, Arith::bitCount, "how many bits of |a| are set");
    public static final Op GCD = binary("gcd", "", "gcd", Rule.BITS, 60, null, Arith::gcd, null, "the greatest common divisor");
    public static final Op LCM = binary("lcm", "", "lcm", Rule.BITS, 60, null, Arith::lcm, null, "the least common multiple");

    public static final Op ISNAN = ask("isnan", "isnan", Arith::isnan, "a is not a number");
    public static final Op ISINF = ask("isinf", "isinf", Arith::isinf, "a is an infinity");
    public static final Op ISFINITE = ask("isfinite", "isfinite", Arith::isfinite, "a is neither NaN nor an infinity");
    public static final Op SIGNBIT = ask("signbit", "signbit", Arith::signbit, "the sign of a is minus, -0.0 included");

    /** c, a, b: a where c is true, b elsewhere. */
    static final Op CHOOSE = new Op("choose", "", 3, Rule.CHOOSE, "where", 1, "a where c is true, b elsewhere");
    static final Op REAL = new Op("real", "", 1, Rule.PART, "", 1, "the real part of a");
    static final Op IMAG = new Op("imag", "", 1, Rule.PART, "", 1, "the imaginary part of a");
    static final Op MODULUS = new Op("modulus", "", 1, Rule.PART, "", 14, "the magnitude of a complex number");
    static final Op ANGLE = new Op("angle", "", 1, Rule.PART, "", 70, "the angle of a complex number");
    /** A number in another type. */
    static final Op CAST = new Op("cast", "", 1, Rule.SAME, "", 1, "a in another type");

    /** Names NumPy also gives some of them. */
    private static final Map<String, String> ALSO = Map.ofEntries(Map.entry("abs", "absolute"), Map.entry("fabs", "absolute"),
        Map.entry("true_divide", "divide"), Map.entry("mod", "remainder"), Map.entry("conj", "conjugate"), Map.entry("pow", "power"),
        Map.entry("deg2rad", "radians"), Map.entry("rad2deg", "degrees"), Map.entry("asin", "arcsin"), Map.entry("acos", "arccos"),
        Map.entry("atan", "arctan"), Map.entry("atan2", "arctan2"), Map.entry("asinh", "arcsinh"), Map.entry("acosh", "arccosh"),
        Map.entry("atanh", "arctanh"), Map.entry("bitwise_not", "invert"), Map.entry("deltaphi", "delta_phi"));

    /** By its name, or one of the names it also goes by; null when there is none. */
    public static Op find(String name) {
        final Op o = ALL.get(ALSO.getOrDefault(name, name));
        return o == CHOOSE || o == CAST || o == MODULUS || o == REAL || o == IMAG || o == ANGLE ? null : o;
    }

    public static Op symbol(String symbol, int arity) {
        return BY_SYMBOL.get(symbol + arity);
    }

    public static Collection<Op> all() {
        final List<Op> out = new ArrayList<>();
        for (Op o : ALL.values()) {
            if (find(o.name) != null) {
                out.add(o);
            }
        }
        return Collections.unmodifiableList(out);
    }

    /** The type it computes in for operands of these types, literals taking the type of the columns beside them. */
    DType computesIn(DType common) {
        return switch (rule) {
            case SAME, COMPARE -> common;
            case FLOAT -> common.floating();
            case QUOTIENT -> common.isInteger() || common.isBool() ? DType.FLOAT64 : common;
            case ASK -> common.isComplex() ? common : common.floating();
            case LOGIC -> DType.BOOL;
            case BITS -> {
                if (common.isFloat() || common.isComplex()) {
                    throw new IllegalArgumentException(name + " works on integers and booleans, not on " + common.name());
                }
                yield common;
            }
            case CHOOSE, PART -> common;
        };
    }

    /** The type it gives, from the one it computes in. */
    DType gives(DType in) {
        return switch (rule) {
            case COMPARE, LOGIC, ASK -> DType.BOOL;
            case PART -> in.real();
            default -> in;
        };
    }

    @Override
    public String toString() {
        return name;
    }
}
