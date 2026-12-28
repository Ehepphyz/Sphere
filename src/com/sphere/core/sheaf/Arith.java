package com.sphere.core.sheaf;

import java.math.BigInteger;
import com.sphere.core.hepstats.Special;

/**
 * Every operation on one number or two, written once: the interpreter calls these methods, and the kernels compiled for a
 * fused expression call the same ones, so both give the same bits. A method exists for double and long, and for float and
 * int where doing it in the wider type would cost the processor its vectors without changing the answer (the sum, the
 * product, the quotient and the square root of two floats are the same computed in double and rounded once).
 *
 * <p>Integers wrap around, a division by zero gives 0 for an integer and an infinity or NaN for a real, as arrays of
 * numbers do everywhere.
 */
final class Arith {

    private Arith() {
    }

    private static final double LN2 = 0.6931471805599453;

    // ---- the four operations -----------------------------------------------------------------------------------------

    static double add(double a, double b) {
        return a + b;
    }

    static float add(float a, float b) {
        return a + b;
    }

    static long add(long a, long b) {
        return a + b;
    }

    static int add(int a, int b) {
        return a + b;
    }

    static double subtract(double a, double b) {
        return a - b;
    }

    static float subtract(float a, float b) {
        return a - b;
    }

    static long subtract(long a, long b) {
        return a - b;
    }

    static int subtract(int a, int b) {
        return a - b;
    }

    static double multiply(double a, double b) {
        return a * b;
    }

    static float multiply(float a, float b) {
        return a * b;
    }

    static long multiply(long a, long b) {
        return a * b;
    }

    static int multiply(int a, int b) {
        return a * b;
    }

    static double divide(double a, double b) {
        return a / b;
    }

    static float divide(float a, float b) {
        return a / b;
    }

    static double floorDivide(double a, double b) {
        if (b == 0) {
            return a / b;
        }
        final double m = a % b;
        double q = (a - m) / b;
        if (m != 0 && b < 0 != m < 0) {
            q -= 1;
        }
        if (q == 0) {
            return Math.copySign(0.0, a / b);
        }
        final double f = Math.floor(q);
        return q - f > 0.5 ? f + 1 : f;
    }

    static long floorDivide(long a, long b) {
        return b == 0 ? 0 : b == -1 ? -a : Math.floorDiv(a, b);
    }

    static long floorDivideU(long a, long b) {
        return b == 0 ? 0 : Long.divideUnsigned(a, b);
    }

    /** The remainder with the sign of the divisor. */
    static double remainder(double a, double b) {
        if (b == 0) {
            return Double.NaN;
        }
        final double m = a % b;
        return m == 0 ? Math.copySign(0.0, b) : b < 0 != m < 0 ? m + b : m;
    }

    static long remainder(long a, long b) {
        return b == 0 || b == -1 ? 0 : Math.floorMod(a, b);
    }

    static long remainderU(long a, long b) {
        return b == 0 ? 0 : Long.remainderUnsigned(a, b);
    }

    /** The remainder with the sign of the dividend. */
    static double fmod(double a, double b) {
        return a % b;
    }

    static long fmod(long a, long b) {
        return b == 0 || b == -1 ? 0 : a % b;
    }

    static long fmodU(long a, long b) {
        return remainderU(a, b);
    }

    static double power(double a, double b) {
        if (b == 2) {
            return a * a;
        }
        if (b == 0.5 && a >= 0) {
            return Math.sqrt(a);
        }
        return a == 1 ? 1 : Math.pow(a, b);
    }

    static long power(long a, long b) {
        if (b < 0) {
            throw new ArithmeticException("an integer to a negative integer power is not an integer: make the base a float");
        }
        long r = 1;
        long x = a;
        for (long n = b; n > 0; n >>= 1) {
            if ((n & 1) != 0) {
                r *= x;
            }
            x *= x;
        }
        return r;
    }

    // ---- signs, sizes ------------------------------------------------------------------------------------------------

    static double negative(double a) {
        return -a;
    }

    static float negative(float a) {
        return -a;
    }

    static long negative(long a) {
        return -a;
    }

    static int negative(int a) {
        return -a;
    }

    static double positive(double a) {
        return a;
    }

    static float positive(float a) {
        return a;
    }

    static long positive(long a) {
        return a;
    }

    static int positive(int a) {
        return a;
    }

    static double absolute(double a) {
        return Math.abs(a);
    }

    static float absolute(float a) {
        return Math.abs(a);
    }

    static long absolute(long a) {
        return Math.abs(a);
    }

    static int absolute(int a) {
        return Math.abs(a);
    }

    static double sign(double a) {
        return a > 0 ? 1 : a < 0 ? -1 : a == 0 ? 0 : a;
    }

    static long sign(long a) {
        return Long.signum(a);
    }

    static double square(double a) {
        return a * a;
    }

    static float square(float a) {
        return a * a;
    }

    static long square(long a) {
        return a * a;
    }

    static int square(int a) {
        return a * a;
    }

    static double reciprocal(double a) {
        return 1 / a;
    }

    static long reciprocal(long a) {
        return a == 1 || a == -1 ? a : 0;
    }

    static double sqrt(double a) {
        return Math.sqrt(a);
    }

    static float sqrt(float a) {
        return (float) Math.sqrt(a);
    }

    static double cbrt(double a) {
        return Math.cbrt(a);
    }

    static double hypot(double a, double b) {
        // sqrt(a^2 + b^2) where neither square leaves the range, and within an ulp of Math.hypot, which is fifty times slower
        final double s = a * a + b * b;
        return s > 1e-290 && s < 1e290 ? Math.sqrt(s) : Math.hypot(a, b);
    }

    // ---- exponentials ------------------------------------------------------------------------------------------------

    static double exp(double a) {
        return Math.exp(a);
    }

    static double exp2(double a) {
        return Math.pow(2, a);
    }

    static double expm1(double a) {
        return Math.expm1(a);
    }

    static double log(double a) {
        return Math.log(a);
    }

    static double log2(double a) {
        if (!(a > 0) || Double.isInfinite(a)) {
            return Math.log(a);
        }
        double x = a;
        int e = 0;
        if (x < Double.MIN_NORMAL) {
            x *= 0x1p54;
            e = -54;
        }
        final int k = Math.getExponent(x);
        double m = x * Math.scalb(1.0, -k);
        e += k;
        if (m > 1.4142135623730951) {
            m *= 0.5;
            e++;
        }
        return e + Math.log(m) / LN2;
    }

    static double log10(double a) {
        return Math.log10(a);
    }

    static double log1p(double a) {
        return Math.log1p(a);
    }

    static double logaddexp(double a, double b) {
        if (a == b) {
            return a + LN2;
        }
        final double d = a - b;
        return d > 0 ? a + Math.log1p(Math.exp(-d)) : d <= 0 ? b + Math.log1p(Math.exp(d)) : d;
    }

    static double logaddexp2(double a, double b) {
        if (a == b) {
            return a + 1;
        }
        final double d = a - b;
        return d > 0 ? a + Math.log1p(Math.pow(2, -d)) / LN2 : d <= 0 ? b + Math.log1p(Math.pow(2, d)) / LN2 : d;
    }

    // ---- angles ------------------------------------------------------------------------------------------------------

    static double sin(double a) {
        return Math.sin(a);
    }

    static double cos(double a) {
        return Math.cos(a);
    }

    static double tan(double a) {
        return Math.tan(a);
    }

    static double arcsin(double a) {
        return Math.asin(a);
    }

    static double arccos(double a) {
        return Math.acos(a);
    }

    static double arctan(double a) {
        return Math.atan(a);
    }

    static double arctan2(double a, double b) {
        return Math.atan2(a, b);
    }

    static double sinh(double a) {
        return Math.sinh(a);
    }

    static double cosh(double a) {
        return Math.cosh(a);
    }

    static double tanh(double a) {
        return Math.tanh(a);
    }

    static double arcsinh(double a) {
        final double x = Math.abs(a);
        final double r = x > 0x1p28 ? Math.log(x) + LN2 : Math.log1p(x + x * x / (1 + Math.sqrt(1 + x * x)));
        return Math.copySign(r, a);
    }

    static double arccosh(double a) {
        if (a > 0x1p28) {
            return Math.log(a) + LN2;
        }
        final double t = a - 1;
        return Math.log1p(t + Math.sqrt(2 * t + t * t));
    }

    static double arctanh(double a) {
        final double x = Math.abs(a);
        return Math.copySign(0.5 * (x < 0.5 ? Math.log1p(2 * x + 2 * x * x / (1 - x)) : Math.log1p(2 * x / (1 - x))), a);
    }

    static double degrees(double a) {
        return a * (180 / Math.PI);
    }

    static double radians(double a) {
        return a * (Math.PI / 180);
    }

    /** The difference of two azimuths, the short way round: in [-pi, pi). */
    static double deltaPhi(double a, double b) {
        double d = a - b;
        if (d >= -Math.PI && d < Math.PI) {
            return d;
        }
        d = remainder(d + Math.PI, 2 * Math.PI);
        return d - Math.PI;
    }

    // ---- rounding ----------------------------------------------------------------------------------------------------

    static double floor(double a) {
        return Math.floor(a);
    }

    static double ceil(double a) {
        return Math.ceil(a);
    }

    static double trunc(double a) {
        return a < 0 ? Math.ceil(a) : Math.floor(a);
    }

    static double rint(double a) {
        return Math.rint(a);
    }

    static double heaviside(double a, double b) {
        return Double.isNaN(a) ? a : a < 0 ? 0 : a > 0 ? 1 : b;
    }

    static double copysign(double a, double b) {
        return Math.copySign(a, b);
    }

    static double nextafter(double a, double b) {
        return Math.nextAfter(a, b);
    }

    static double spacing(double a) {
        return Double.isInfinite(a) ? Double.NaN : Math.copySign(Math.ulp(a), a);
    }

    static double ldexp(double a, double b) {
        return Math.scalb(a, (int) b);
    }

    static double mantissa(double a) {
        if (a == 0 || Double.isNaN(a) || Double.isInfinite(a)) {
            return a;
        }
        final double x = Math.abs(a) < Double.MIN_NORMAL ? a * 0x1p54 : a;
        return Math.scalb(x, -Math.getExponent(x) - 1);
    }

    static double exponent(double a) {
        if (a == 0 || Double.isNaN(a) || Double.isInfinite(a)) {
            return 0;
        }
        return Math.abs(a) < Double.MIN_NORMAL ? Math.getExponent(a * 0x1p54) - 53 : Math.getExponent(a) + 1;
    }

    static double fraction(double a) {
        return Double.isInfinite(a) ? Math.copySign(0.0, a) : Math.copySign(a - trunc(a), a);
    }

    // ---- special functions -------------------------------------------------------------------------------------------

    static double erf(double a) {
        return Special.erf(a);
    }

    static double erfc(double a) {
        return Special.erfc(a);
    }

    static double lgamma(double a) {
        return Special.lgamma(a);
    }

    static double gamma(double a) {
        return Special.gamma(a);
    }

    static double digamma(double a) {
        if (a <= 0) {
            final double r = a - Math.rint(a);
            return r == 0 ? Double.NaN : digamma(1 - a) - Math.PI / Math.tan(Math.PI * r);
        }
        double x = a;
        double r = 0;
        for (; x < 10; x++) {
            r -= 1 / x;
        }
        final double y = 1 / (x * x);
        return r + Math.log(x) - 0.5 / x - y * (1.0 / 12 - y * (1.0 / 120 - y * (1.0 / 252 - y * (1.0 / 240 - y * (1.0 / 132
            - y * (691.0 / 32760 - y / 12))))));
    }

    static double trigamma(double a) {
        if (a <= 0) {
            final double r = a - Math.rint(a);
            final double s = Math.sin(Math.PI * r);
            return r == 0 ? Double.NaN : Math.PI * Math.PI / (s * s) - trigamma(1 - a);
        }
        double x = a;
        double r = 0;
        for (; x < 10; x++) {
            r += 1 / (x * x);
        }
        final double y = 1 / (x * x);
        return r + 1 / x + y / 2 + y / x * (1.0 / 6 - y * (1.0 / 30 - y * (1.0 / 42 - y * (1.0 / 30 - y * (5.0 / 66
            - y * (691.0 / 2730 - y * 7 / 6))))));
    }

    /** The numbers of Bernoulli with an even place, from the second on. */
    private static final double[] BERNOULLI = {1.0 / 6, -1.0 / 30, 1.0 / 42, -1.0 / 30, 5.0 / 66, -691.0 / 2730, 7.0 / 6, -3617.0 / 510,
        43867.0 / 798, -174611.0 / 330, 854513.0 / 138, -236364091.0 / 2730};

    /** The derivative of digamma of an order: digamma itself for 0, trigamma for 1. */
    static double polygamma(double order, double a) {
        if (!(order >= 0 && order <= Factorial.MOST) || order != Math.rint(order) || Double.isNaN(a) || a == Double.NEGATIVE_INFINITY) {
            return Double.NaN;
        }
        final int n = (int) order;
        if (n < 2) {
            return n == 0 ? digamma(a) : trigamma(a);
        }
        final int sign = (n & 1) == 0 ? -1 : 1;
        if (a <= 0) {
            // what is on the other side of 1/2, and the derivative of a cotangent
            final double r = a - Math.rint(a);
            return r == 0 ? Double.NaN : -sign * polygamma(order, 1 - a) - cotangent(n, r);
        }
        if (a == Double.POSITIVE_INFINITY) {
            return sign * 0.0;
        }
        // terms of the series until the others do not count, or are known to all digits together
        double x = a;
        double sum = 0;
        for (; x < n + 20; x++) {
            final double t = share(n, x);
            sum += t;
            if (t == Double.POSITIVE_INFINITY || t * (1 + x / n) <= sum * 1e-18) {
                return sign * sum;
            }
        }
        final double y = 1 / (x * x);
        double rest = 0;
        for (int k = BERNOULLI.length; k > 0; k--) {
            // each is the next one's factor times what comes after it: B(2k) (2k+n-1)! / ((2k)! (n-1)!)
            rest = rest * y * (2.0 * k + n) * (2.0 * k + n + 1) / ((2.0 * k + 1) * (2.0 * k + 2)) + BERNOULLI[k - 1];
        }
        return sign * (sum + share(n - 1, x) * (1 + 0.5 * n / x + rest * y * n * (n + 1.0) / 2));
    }

    /** The factorials, each as a number from 1 to 2 and the power of two it is times. */
    private static final class Factorial {
        static final int MOST = 1 << 16;
        static final double[] SIZE = new double[MOST + 1];
        static final int[] POWER = new int[MOST + 1];

        static {
            BigInteger v = BigInteger.ONE;
            int cut = 0;
            SIZE[0] = 1;
            for (int k = 1; k <= MOST; k++) {
                v = v.multiply(BigInteger.valueOf(k));
                final int more = Math.max(0, v.bitLength() - 128);
                v = v.shiftRight(more);
                cut += more;
                SIZE[k] = Math.scalb(v.doubleValue(), 1 - v.bitLength());
                POWER[k] = cut + v.bitLength() - 1;
            }
        }
    }

    /** n! / x^(n+1), also where one of the two is too large to be said. */
    private static double share(int n, double x) {
        if (x < 1e-300) {
            return Double.POSITIVE_INFINITY;
        }
        final int e = Math.getExponent(x);
        final double f = Math.scalb(x, -e);
        double m = Factorial.SIZE[n];
        long p = Factorial.POWER[n] - (n + 1L) * e;
        for (int left = n + 1; left > 0; left -= 1000) {
            m *= Math.pow(f, -Math.min(left, 1000));
            final int q = Math.getExponent(m);
            m = Math.scalb(m, -q);
            p += q;
        }
        return p > 1100 ? Double.POSITIVE_INFINITY : p < -1200 ? 0 : Math.scalb(m, (int) p);
    }

    /** The derivative of an order of pi cot(pi a), a being r from a whole number: a polynomial of it, or what its nearest poles make. */
    private static double cotangent(int n, double r) {
        if (n >= 20) {
            final int turn = (n & 1) == 0 ? -1 : 1;
            if (Math.abs(r) == 0.5 && turn < 0) {
                return 0;
            }
            double v = share(n, Math.abs(r));
            for (int k = 1; k < 5 && v < Double.POSITIVE_INFINITY; k++) {
                v += turn * share(n, k - Math.abs(r)) + share(n, k + Math.abs(r));
            }
            return turn > 0 ? -v : Math.signum(r) * v;
        }
        // the first is -(pi^2 + c^2)
        double[] p = {0, 1};
        for (int k = 0; k < n; k++) {
            final double[] q = new double[p.length + 1];
            for (int i = 1; i < p.length; i++) {
                q[i - 1] -= i * p[i] * Math.PI * Math.PI;
                q[i + 1] -= i * p[i];
            }
            p = q;
        }
        final double c = Math.PI / Math.tan(Math.PI * r);
        double v = 0;
        for (int i = p.length - 1; i >= 0; i--) {
            v = v * c + p[i];
        }
        return v;
    }

    // ---- the larger, the smaller -------------------------------------------------------------------------------------

    /** NaN when either is. */
    static double maximum(double a, double b) {
        return a >= b || Double.isNaN(a) ? a : b;
    }

    static float maximum(float a, float b) {
        return a >= b || Float.isNaN(a) ? a : b;
    }

    static long maximum(long a, long b) {
        return Math.max(a, b);
    }

    static int maximum(int a, int b) {
        return Math.max(a, b);
    }

    static long maximumU(long a, long b) {
        return Long.compareUnsigned(a, b) >= 0 ? a : b;
    }

    static double minimum(double a, double b) {
        return a <= b || Double.isNaN(a) ? a : b;
    }

    static float minimum(float a, float b) {
        return a <= b || Float.isNaN(a) ? a : b;
    }

    static long minimum(long a, long b) {
        return Math.min(a, b);
    }

    static int minimum(int a, int b) {
        return Math.min(a, b);
    }

    static long minimumU(long a, long b) {
        return Long.compareUnsigned(a, b) <= 0 ? a : b;
    }

    /** The one that is not NaN when only one is. */
    static double fmax(double a, double b) {
        return a >= b || Double.isNaN(b) ? a : b;
    }

    static double fmin(double a, double b) {
        return a <= b || Double.isNaN(b) ? a : b;
    }

    // ---- comparisons -------------------------------------------------------------------------------------------------

    static boolean equal(double a, double b) {
        return a == b;
    }

    static boolean equal(float a, float b) {
        return a == b;
    }

    static boolean equal(long a, long b) {
        return a == b;
    }

    static boolean equal(int a, int b) {
        return a == b;
    }

    static boolean notEqual(double a, double b) {
        return a != b;
    }

    static boolean notEqual(float a, float b) {
        return a != b;
    }

    static boolean notEqual(long a, long b) {
        return a != b;
    }

    static boolean notEqual(int a, int b) {
        return a != b;
    }

    static boolean less(double a, double b) {
        return a < b;
    }

    static boolean less(float a, float b) {
        return a < b;
    }

    static boolean less(long a, long b) {
        return a < b;
    }

    static boolean less(int a, int b) {
        return a < b;
    }

    static boolean lessU(long a, long b) {
        return Long.compareUnsigned(a, b) < 0;
    }

    static boolean lessEqual(double a, double b) {
        return a <= b;
    }

    static boolean lessEqual(float a, float b) {
        return a <= b;
    }

    static boolean lessEqual(long a, long b) {
        return a <= b;
    }

    static boolean lessEqual(int a, int b) {
        return a <= b;
    }

    static boolean lessEqualU(long a, long b) {
        return Long.compareUnsigned(a, b) <= 0;
    }

    static boolean greater(double a, double b) {
        return a > b;
    }

    static boolean greater(float a, float b) {
        return a > b;
    }

    static boolean greater(long a, long b) {
        return a > b;
    }

    static boolean greater(int a, int b) {
        return a > b;
    }

    static boolean greaterU(long a, long b) {
        return Long.compareUnsigned(a, b) > 0;
    }

    static boolean greaterEqual(double a, double b) {
        return a >= b;
    }

    static boolean greaterEqual(float a, float b) {
        return a >= b;
    }

    static boolean greaterEqual(long a, long b) {
        return a >= b;
    }

    static boolean greaterEqual(int a, int b) {
        return a >= b;
    }

    static boolean greaterEqualU(long a, long b) {
        return Long.compareUnsigned(a, b) >= 0;
    }

    // ---- logic, bits -------------------------------------------------------------------------------------------------

    static long logicalAnd(long a, long b) {
        return a & b;
    }

    static int logicalAnd(int a, int b) {
        return a & b;
    }

    static long logicalOr(long a, long b) {
        return a | b;
    }

    static int logicalOr(int a, int b) {
        return a | b;
    }

    static long logicalXor(long a, long b) {
        return a ^ b;
    }

    static int logicalXor(int a, int b) {
        return a ^ b;
    }

    static long logicalNot(long a) {
        return a ^ 1;
    }

    static int logicalNot(int a) {
        return a ^ 1;
    }

    static long bitwiseAnd(long a, long b) {
        return a & b;
    }

    static int bitwiseAnd(int a, int b) {
        return a & b;
    }

    static long bitwiseOr(long a, long b) {
        return a | b;
    }

    static int bitwiseOr(int a, int b) {
        return a | b;
    }

    static long bitwiseXor(long a, long b) {
        return a ^ b;
    }

    static int bitwiseXor(int a, int b) {
        return a ^ b;
    }

    static long invert(long a) {
        return ~a;
    }

    static int invert(int a) {
        return ~a;
    }

    static long leftShift(long a, long b) {
        return b >= 64 || b < 0 ? 0 : a << b;
    }

    static long rightShift(long a, long b) {
        return b >= 64 || b < 0 ? a >> 63 : a >> b;
    }

    static long rightShiftU(long a, long b) {
        return b >= 64 || b < 0 ? 0 : a >>> b;
    }

    static long bitCount(long a) {
        return Long.bitCount(Math.abs(a));
    }

    static long bitCountU(long a) {
        return Long.bitCount(a);
    }

    static long gcd(long a, long b) {
        long x = Math.abs(a);
        long y = Math.abs(b);
        while (y != 0) {
            final long t = x % y;
            x = y;
            y = t;
        }
        return x;
    }

    static long lcm(long a, long b) {
        final long g = gcd(a, b);
        return g == 0 ? 0 : Math.abs(a / g * b);
    }

    // ---- questions ---------------------------------------------------------------------------------------------------

    static boolean isnan(double a) {
        return a != a;
    }

    static boolean isnan(float a) {
        return a != a;
    }

    static boolean isinf(double a) {
        return Double.isInfinite(a);
    }

    static boolean isfinite(double a) {
        return Math.abs(a) <= Double.MAX_VALUE;
    }

    static boolean signbit(double a) {
        return Double.doubleToRawLongBits(a) < 0;
    }

    static boolean isnat(long a) {
        return a == Numerals.NAT;
    }

    // ---- one of two --------------------------------------------------------------------------------------------------

    static double where(int c, double a, double b) {
        return c != 0 ? a : b;
    }

    static float where(int c, float a, float b) {
        return c != 0 ? a : b;
    }

    static long where(int c, long a, long b) {
        return c != 0 ? a : b;
    }

    static int where(int c, int a, int b) {
        return c != 0 ? a : b;
    }

    // ---- from one type to another ------------------------------------------------------------------------------------

    static double unsignedToDouble(long a) {
        if (a >= 0) {
            return a;
        }
        return ((a >>> 1) | (a & 1)) * 2.0;
    }

    static long doubleToUnsigned(double a) {
        return a < 0x1p63 ? (long) a : (long) (a - 0x1p63) ^ Long.MIN_VALUE;
    }

    static int half(float a) {
        return Float.floatToFloat16(a);
    }

    static float half(int a) {
        return Float.float16ToFloat((short) a);
    }

    static float roundHalf(float a) {
        return Float.float16ToFloat(Float.floatToFloat16(a));
    }

    /** A long as the discrete type keeps it: its low bits, read with their sign or without. */
    static long wrap(DType.Kind k, long v) {
        return switch (k) {
            case BOOL -> v != 0 ? 1 : 0;
            case INT8 -> (byte) v;
            case INT16 -> (short) v;
            case INT32 -> (int) v;
            case UINT8 -> v & 0xFF;
            case UINT16 -> v & 0xFFFF;
            case UINT32 -> v & 0xFFFFFFFFL;
            default -> v;
        };
    }

    /** A double as the real type keeps it. */
    static double wrap(DType.Kind k, double v) {
        return switch (k) {
            case FLOAT32, COMPLEX64 -> (float) v;
            case FLOAT16 -> roundHalf((float) v);
            default -> v;
        };
    }

    // ---- complex numbers: (re, im) in o[k], o[k + 1] -------------------------------------------------------------------

    /** Computes op on z = a + bi (and w = c + di), its answer in out[at] and out[at + 1]. */
    static void complex(String op, double a, double b, double c, double d, double[] out, int at) {
        double re;
        double im;
        switch (op) {
            case "add" -> {
                re = a + c;
                im = b + d;
            }
            case "subtract" -> {
                re = a - c;
                im = b - d;
            }
            case "multiply" -> {
                re = a * c - b * d;
                im = a * d + b * c;
            }
            case "divide" -> {
                if (Math.abs(c) >= Math.abs(d)) {
                    if (c == 0 && d == 0) {
                        re = a / Math.abs(c);
                        im = b / Math.abs(c);
                    } else {
                        final double r = d / c;
                        final double s = 1 / (c + d * r);
                        re = (a + b * r) * s;
                        im = (b - a * r) * s;
                    }
                } else {
                    final double r = c / d;
                    final double s = 1 / (c * r + d);
                    re = (a * r + b) * s;
                    im = (b * r - a) * s;
                }
            }
            case "power" -> {
                if (a == 0 && b == 0) {
                    re = c == 0 && d == 0 ? 1 : 0;
                    im = 0;
                } else if (d == 0 && c == Math.rint(c) && Math.abs(c) <= 64) {
                    double x = 1;
                    double y = 0;
                    for (int i = 0; i < (int) Math.abs(c); i++) {
                        final double t = x * a - y * b;
                        y = x * b + y * a;
                        x = t;
                    }
                    if (c < 0) {
                        final double n = x * x + y * y;
                        x /= n;
                        y = -y / n;
                    }
                    re = x;
                    im = y;
                } else {
                    final double lr = Math.log(Math.hypot(a, b));
                    final double th = Math.atan2(b, a);
                    final double e = Math.exp(c * lr - d * th);
                    re = e * Math.cos(d * lr + c * th);
                    im = e * Math.sin(d * lr + c * th);
                }
            }
            case "negative" -> {
                re = -a;
                im = -b;
            }
            case "positive" -> {
                re = a;
                im = b;
            }
            case "conjugate" -> {
                re = a;
                im = -b;
            }
            case "square" -> {
                re = a * a - b * b;
                im = 2 * a * b;
            }
            case "reciprocal" -> {
                complex("divide", 1, 0, a, b, out, at);
                return;
            }
            case "sign" -> {
                final double n = Math.hypot(a, b);
                re = n == 0 ? 0 : a / n;
                im = n == 0 ? 0 : b / n;
            }
            case "exp" -> {
                final double e = Math.exp(a);
                re = e * Math.cos(b);
                im = b == 0 ? b : e * Math.sin(b);
            }
            case "log" -> {
                re = Math.log(Math.hypot(a, b));
                im = Math.atan2(b, a);
            }
            case "log10", "log2" -> {
                final double u = "log2".equals(op) ? LN2 : Math.log(10);
                re = Math.log(Math.hypot(a, b)) / u;
                im = Math.atan2(b, a) / u;
            }
            case "sqrt" -> {
                final double n = Math.hypot(a, b);
                if (n == 0) {
                    re = 0;
                    im = b;
                } else {
                    final double t = Math.sqrt((Math.abs(a) + n) / 2);
                    re = a >= 0 ? t : Math.abs(b) / (2 * t);
                    im = a >= 0 ? b / (2 * t) : Math.copySign(t, b);
                }
            }
            case "sin" -> {
                re = Math.sin(a) * Math.cosh(b);
                im = Math.cos(a) * Math.sinh(b);
            }
            case "cos" -> {
                re = Math.cos(a) * Math.cosh(b);
                im = -Math.sin(a) * Math.sinh(b);
            }
            case "tan" -> {
                final double n = Math.cos(2 * a) + Math.cosh(2 * b);
                re = Math.sin(2 * a) / n;
                im = Math.sinh(2 * b) / n;
            }
            case "sinh" -> {
                re = Math.sinh(a) * Math.cos(b);
                im = Math.cosh(a) * Math.sin(b);
            }
            case "cosh" -> {
                re = Math.cosh(a) * Math.cos(b);
                im = Math.sinh(a) * Math.sin(b);
            }
            case "tanh" -> {
                final double n = Math.cosh(2 * a) + Math.cos(2 * b);
                re = Math.sinh(2 * a) / n;
                im = Math.sin(2 * b) / n;
            }
            default -> throw new IllegalArgumentException(op + " is not defined for complex numbers");
        }
        out[at] = re;
        out[at + 1] = im;
    }
}
