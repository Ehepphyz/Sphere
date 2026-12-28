package com.sphere.core.commands.components.rootview;

import com.sphere.core.hepstats.Hepstats;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The functions and the constants of TMath and ROOT::Math that a formula may name.
 *
 * <p>Each function is defined once, by a formula: what it is worth, its exact derivatives for a fit, and what a program in
 * C++, Python or Julia computes of it all come from that line. The definitions call one another, the functions any
 * formula has, and those of Hepstats under their own names. Only the Bessel functions, which have no formula, are
 * computed here.
 */
final class RootFunctions {

    /** A function: its arguments, what those left out are worth (NaN: they may not be), and its formula. */
    record Definition(String name, List<String> arguments, List<Double> otherwise, String body) {
    }

    /**
     * name(arguments, argument=value) = formula. "z := ...;" before the formula names a piece of it. A whole number over
     * another is a division of C++, so a half is written 0.5 here too.
     */
    private static final String DEFINITIONS = """
        trunc(x) = x < 0 ? ceil(x) : floor(x)
        int(x) = trunc(x)
        double(x) = x
        sign(a, b) = b >= 0 ? abs(a) : -abs(a)
        range(a, b, x) = x < a ? a : x > b ? b : x
        hypot(x, y) = sqrt(x^2 + y^2)
        log1p(x) = u := 1 + x; u == 1 ? x : log(u)*x/(u - 1)
        expm1(x) = 2*exp(0.5*x)*sinh(0.5*x)

        lgamma(z) = lgamma(z)
        lngamma(z) = lgamma(z)
        gamma(z) = z > 0 ? exp(lgamma(z)) : pi/(sin(pi*z)*exp(lgamma(1 - z)))
        tgamma(z) = gamma(z)
        gamma(a, x) = gamma_p(a, x)
        inc_gamma(a, x) = gamma_p(a, x)
        inc_gamma_c(a, x) = gamma_q(a, x)
        beta(p, q) = exp(lgamma(p) + lgamma(q) - lgamma(p + q))
        betaincomplete(x, a, b) = beta_i(a, b, x)
        inc_beta(x, a, b) = beta_i(a, b, x)
        factorial(n) = exp(lgamma(trunc(n) + 1))
        binomial(n, k) = exp(lgamma(trunc(n) + 1) - lgamma(trunc(k) + 1) - lgamma(trunc(n) - trunc(k) + 1))

        freq(x) = norm_cdf(x)
        normquantile(p) = norm_ppf(p)
        erfinverse(x) = norm_ppf(0.5*(1 + x))/sqrt(2)
        erfcinverse(x) = -norm_ppf(0.5*x)/sqrt(2)
        normal_cdf(x, s=1, m=0) = norm_cdf((x - m)/s)
        normal_cdf_c(x, s=1, m=0) = norm_cdf((m - x)/s)
        gaussian_cdf(x, s=1, m=0) = norm_cdf((x - m)/s)
        gaussian_cdf_c(x, s=1, m=0) = norm_cdf((m - x)/s)

        breitwignerrelativistic(x, m=0, g=1) = y := abs(m)*sqrt(m^2 + g^2); 2*sqrt(2)/pi*m*g*y/sqrt(m^2 + y)/((x^2 - m^2)^2 + (m*g)^2)
        breitwigner_cdf(x, g, m=0) = 0.5 + atan(2*(x - m)/g)/pi
        breitwigner_cdf_c(x, g, m=0) = 0.5 - atan(2*(x - m)/g)/pi
        cauchydist(x, m=0, b=1) = b/(pi*(b^2 + (x - m)^2))
        cauchy_pdf(x, b=1, m=0) = b/(pi*(b^2 + (x - m)^2))
        cauchy_cdf(x, b, m=0) = 0.5 + atan((x - m)/b)/pi
        cauchy_cdf_c(x, b, m=0) = 0.5 - atan((x - m)/b)/pi
        voigt(x, s, g, r=4) = voigt_pdf(x, s, g)
        landau_pdf(x, s=1, m=0) = landau(x, m, s, 1)
        crystalball_function(x, a, n, s, m=0) = z := (a < 0 ? m - x : x - m)/s; z > -abs(a) ? exp(-0.5*z^2) : exp(-0.5*a^2)*(n/abs(a)/(n/abs(a) - abs(a) - z))^n
        crystalball_pdf(x, a, n, s, m=0) = crystalball_function(x, a, n, s, m)/(s*(n/abs(a)/(n - 1)*exp(-0.5*a^2) + sqrt(0.5*pi)*(1 + erf(abs(a)/sqrt(2)))))
        crystalball(x, m, s, a, n) = crystalball_function(x, a, n, s, m)

        chisquared_pdf(x, r, m=0) = x < m ? 0 : x == m && r == 2 ? 0.5 : exp((0.5*r - 1)*log(0.5*(x - m)) - 0.5*(x - m) - lgamma(0.5*r))/2
        chisquared_cdf(x, r, m=0) = x <= m ? 0 : gamma_p(0.5*r, 0.5*(x - m))
        chisquared_cdf_c(x, r, m=0) = x <= m ? 1 : gamma_q(0.5*r, 0.5*(x - m))
        chisquarequantile(p, n) = 2*gamma_p_inv(0.5*n, p)
        prob(c, n) = c < 0 || n <= 0 ? 0 : chisquared_cdf_c(c, trunc(n))
        gamma_pdf(x, a, t, m=0) = x < m ? 0 : x == m ? (a == 1 ? 1/t : 0) : exp((a - 1)*log((x - m)/t) - (x - m)/t - lgamma(a))/t
        gamma_cdf(x, a, t, m=0) = x <= m ? 0 : gamma_p(a, (x - m)/t)
        gamma_cdf_c(x, a, t, m=0) = x <= m ? 1 : gamma_q(a, (x - m)/t)
        gammadist(x, a, m=0, t=1) = gamma_pdf(x, a, t, m)
        exponential_pdf(x, l, m=0) = x < m ? 0 : l*exp(-l*(x - m))
        exponential_cdf(x, l, m=0) = x < m ? 0 : 1 - exp(-l*(x - m))
        exponential_cdf_c(x, l, m=0) = x < m ? 1 : exp(-l*(x - m))
        laplacedist(x, a=0, b=1) = 0.5*exp(-abs((x - a)/b))/b
        laplacedisti(x, a=0, b=1) = x <= a ? 0.5*exp(-abs((x - a)/b)) : 1 - 0.5*exp(-abs((x - a)/b))
        lognormal_pdf(x, m, s, o=0) = x <= o ? 0 : exp(-0.5*((log(x - o) - m)/s)^2)/((x - o)*abs(s)*sqrt(2*pi))
        lognormal_cdf(x, m, s, o=0) = x <= o ? 0 : norm_cdf((log(x - o) - m)/s)
        lognormal_cdf_c(x, m, s, o=0) = x <= o ? 1 : norm_cdf((m - log(x - o))/s)
        lognormal(x, s, o=0, m=1) = lognormal_pdf(x, log(m), s, o)
        uniform_pdf(x, a, b, o=0) = x - o >= a && x - o < b ? 1/(b - a) : 0
        uniform_cdf(x, a, b, o=0) = x - o < a ? 0 : x - o >= b ? 1 : (x - o - a)/(b - a)
        uniform_cdf_c(x, a, b, o=0) = x - o < a ? 1 : x - o >= b ? 0 : (b - x + o)/(b - a)
        student(t, n) = exp(lgamma(0.5*(n + 1)) - lgamma(0.5*n))/sqrt(n*pi)*(1 + t^2/n)^(-0.5*(n + 1))
        studenti(t, n) = t_cdf(t, n)
        tdistribution_pdf(x, n, o=0) = student(x - o, n)
        tdistribution_cdf(x, n, o=0) = t_cdf(x - o, n)
        tdistribution_cdf_c(x, n, o=0) = t_cdf(o - x, n)
        fdistribution_pdf(x, n, m, o=0) = x <= o ? 0 : exp(0.5*n*log(n) + 0.5*m*log(m) + lgamma(0.5*(n + m)) - lgamma(0.5*n) - lgamma(0.5*m) + (0.5*n - 1)*log(x - o) - 0.5*(n + m)*log(m + n*(x - o)))
        fdistribution_cdf(x, n, m, o=0) = x <= o ? 0 : beta_i(0.5*n, 0.5*m, n*(x - o)/(m + n*(x - o)))
        fdistribution_cdf_c(x, n, m, o=0) = x <= o ? 1 : beta_i(0.5*m, 0.5*n, m/(m + n*(x - o)))
        fdist(x, n, m) = fdistribution_pdf(x, n, m)
        fdisti(x, n, m) = fdistribution_cdf(x, n, m)
        beta_pdf(x, a, b) = x < 0 || x > 1 ? 0 : exp(lgamma(a + b) - lgamma(a) - lgamma(b) + (a - 1)*log(x) + (b - 1)*log(1 - x))
        beta_cdf(x, a, b) = x <= 0 ? 0 : x >= 1 ? 1 : beta_i(a, b, x)
        beta_cdf_c(x, a, b) = x <= 0 ? 1 : x >= 1 ? 0 : beta_i(b, a, 1 - x)
        betadist(x, a, b) = beta_pdf(x, a, b)
        betadisti(x, a, b) = beta_cdf(x, a, b)
        poisson(x, m) = x < 0 ? 0 : x == 0 ? exp(-m) : exp(x*log(m) - lgamma(x + 1) - m)
        poissoni(x, m) = poisson(trunc(x), m)
        poisson_pdf(n, m) = poisson(trunc(n), m)
        poisson_cdf(n, m) = gamma_q(trunc(n) + 1, m)
        poisson_cdf_c(n, m) = gamma_p(trunc(n) + 1, m)
        binomial_pdf(k, p, n) = j := trunc(k); j > n ? 0 : exp(lgamma(n + 1) - lgamma(j + 1) - lgamma(n - j + 1) + j*log(p) + (n - j)*log(1 - p))
        binomial_cdf(k, p, n) = j := trunc(k); j >= n ? 1 : beta_i(n - j, j + 1, 1 - p)
        binomial_cdf_c(k, p, n) = j := trunc(k); j >= n ? 0 : beta_i(j + 1, n - j, p)
        negative_binomial_pdf(k, p, n) = j := trunc(k); exp(lgamma(j + n) - lgamma(j + 1) - lgamma(n) + n*log(p) + j*log(1 - p))
        kolmogorovprob(z) = kolmogorov_sf(z)
        """;

    private static final List<Definition> ALL = read();

    /** Those a definition may call that Hepstats computes, under the same name in every language. */
    static final Set<String> HEPSTATS = Set.of("lgamma", "gamma_p", "gamma_q", "gamma_p_inv", "beta_i", "norm_cdf", "norm_ppf",
        "t_cdf", "kolmogorov_sf", "voigt_pdf");

    private RootFunctions() {
    }

    private static List<Definition> read() {
        final List<Definition> all = new ArrayList<>();
        for (String line : DEFINITIONS.split("\n")) {
            if (line.isBlank()) {
                continue;
            }
            final int open = line.indexOf('(');
            final int close = line.indexOf(')');
            final List<String> arguments = new ArrayList<>();
            final List<Double> otherwise = new ArrayList<>();
            for (String a : line.substring(open + 1, close).split(",")) {
                final String[] parts = a.split("=");
                arguments.add(parts[0].strip());
                otherwise.add(parts.length > 1 ? Double.parseDouble(parts[1].strip()) : Double.NaN);
            }
            all.add(new Definition(line.substring(0, open).strip(), List.copyOf(arguments), List.copyOf(otherwise),
                line.substring(line.indexOf('=', close) + 1).strip()));
        }
        return List.copyOf(all);
    }

    /** The definition of a function (its name in lower case, without TMath:: or ROOT::Math::) taking so many arguments, or null. */
    static Definition of(String name, int given) {
        for (Definition d : ALL) {
            if (d.name().equals(name) && given <= d.arguments().size()
                && (given == d.arguments().size() || !Double.isNaN(d.otherwise().get(given)))) {
                return d;
            }
        }
        return null;
    }

    /* ------------------------------------------------------------------ */
    /* Constants                                                           */
    /* ------------------------------------------------------------------ */

    /** As TFormula names them in a formula, upper and lower case apart. */
    private static final Map<String, Double> WORDS = Map.ofEntries(Map.entry("pi", Math.PI), Map.entry("e", Math.E),
        Map.entry("sqrt2", Math.sqrt(2)), Map.entry("ln10", Math.log(10)), Map.entry("loge", Math.log10(Math.E)),
        Map.entry("infinity", Double.POSITIVE_INFINITY), Map.entry("eg", 0.5772156649015329), Map.entry("c", 2.99792458e8),
        Map.entry("g", 6.67430e-11), Map.entry("h", 6.62607015e-34), Map.entry("k", 1.380649e-23), Map.entry("r", 8.31446261815324),
        Map.entry("sigma", 5.670373e-8));

    /** As TMath::Pi() and the others give them, in lower case. */
    private static final Map<String, Double> CALLS = Map.ofEntries(Map.entry("pi", Math.PI), Map.entry("twopi", 2 * Math.PI),
        Map.entry("piover2", Math.PI / 2), Map.entry("piover4", Math.PI / 4), Map.entry("invpi", 1 / Math.PI),
        Map.entry("radtodeg", 180 / Math.PI), Map.entry("degtorad", Math.PI / 180), Map.entry("sqrt2", Math.sqrt(2)),
        Map.entry("e", Math.E), Map.entry("ln10", Math.log(10)), Map.entry("loge", Math.log10(Math.E)),
        Map.entry("eulergamma", 0.5772156649015329), Map.entry("infinity", Double.POSITIVE_INFINITY),
        Map.entry("quietnan", Double.NaN), Map.entry("c", 2.99792458e8), Map.entry("g", 6.67430e-11), Map.entry("h", 6.62607015e-34),
        Map.entry("hbar", 1.054571817e-34), Map.entry("k", 1.380649e-23), Map.entry("na", 6.02214076e23),
        Map.entry("qe", 1.602176634e-19), Map.entry("r", 8.31446261815324), Map.entry("sigma", 5.670373e-8));

    /** The value of a constant written alone, or as a call without arguments; null when it is not one. */
    static Double constant(String word, boolean called) {
        return called ? CALLS.get(word.toLowerCase(Locale.ROOT)) : WORDS.get(word);
    }

    /* ------------------------------------------------------------------ */
    /* Computed                                                            */
    /* ------------------------------------------------------------------ */

    /** A function of Hepstats or a Bessel function; an IllegalArgumentException when the name is neither. */
    static double call(String name, double[] a) {
        return switch (name) {
            case "lgamma" -> Hepstats.lgamma(a[0]);
            case "gamma_p" -> Hepstats.gammaP(a[0], a[1]);
            case "gamma_q" -> Hepstats.gammaQ(a[0], a[1]);
            case "gamma_p_inv" -> Hepstats.gammaPInv(a[0], a[1]);
            case "beta_i" -> Hepstats.betaI(a[0], a[1], a[2]);
            case "norm_cdf" -> Hepstats.normCdf(a[0]);
            case "norm_ppf" -> Hepstats.normPpf(a[0]);
            case "t_cdf" -> Hepstats.tCdf(a[0], a[1]);
            case "kolmogorov_sf" -> Hepstats.kolmogorovSf(a[0]);
            case "voigt_pdf" -> Hepstats.voigtPdf(a[0], a[1], a[2]);
            case "besselj0" -> j(0, a[0]);
            case "besselj1" -> j(1, a[0]);
            case "bessely0" -> y(0, a[0]);
            case "bessely1" -> y(1, a[0]);
            case "besseli0" -> i(0, a[0]);
            case "besseli1" -> i(1, a[0]);
            case "besselk0" -> k(0, a[0]);
            case "besselk1" -> k(1, a[0]);
            case "besseli" -> i((int) a[0], a[1]);
            case "besselk" -> k((int) a[0], a[1]);
            default -> throw new IllegalArgumentException("unknown function " + name);
        };
    }

    // All but I are integrals whose integrand dies, or comes back, so fast that equal steps give them to the last digits.

    /** J_n(x): the mean of cos(n t - x sin t) over a turn; far out, the real part of {@link #hankel}. */
    private static double j(int n, double x) {
        if (Math.abs(x) > 25) return (x < 0 && n % 2 != 0 ? -1 : 1) * hankel(n, Math.abs(x))[0];
        final int steps = 40 + n + (int) Math.abs(x);
        double s = 0;
        for (int m = 0; m < steps; m++) {
            final double t = 2 * Math.PI * m / steps;
            s += Math.cos(n * t - x * Math.sin(t));
        }
        return s / steps;
    }

    /** I_n(x), by its series, whose terms all have the same sign. */
    private static double i(int n, double x) {
        double term = 1;
        for (int m = 1; m <= n; m++) term *= 0.5 * x / m;
        double s = term;
        for (int m = 1; Math.abs(term) > 1e-17 * Math.abs(s); m++) {
            term *= 0.25 * x * x / (m * (m + (double) n));
            s += term;
        }
        return s;
    }

    /** K_n(x), x &gt; 0: the integral of exp(-x cosh t) cosh(n t). */
    private static double k(int n, double x) {
        if (!(x > 0)) return x == 0 ? Double.POSITIVE_INFINITY : Double.NaN;
        final double h = Math.min(0.125, 0.5 / Math.sqrt(x));
        double s = 0.5;
        for (int m = 1; m < 5000; m++) {
            final double t = m * h;
            final double term = Math.exp(-2 * x * Math.pow(Math.sinh(0.5 * t), 2)) * Math.cosh(n * t);
            s += term;
            if (term < 1e-18 * s) break;
        }
        return h * s * Math.exp(-x);
    }

    /** Y_0 and Y_1 at x &gt; 0: the series of the J near 0, then the imaginary part of {@link #hankel}. */
    private static double y(int n, double x) {
        if (!(x > 0)) return x == 0 ? Double.NEGATIVE_INFINITY : Double.NaN;
        if (x > 3) return hankel(n, x)[1];
        final double l = Math.log(0.5 * x) + 0.5772156649015329;
        double s = 0;
        for (int m = 1; m < 20; m++) {
            s += (m % 2 == 0 ? -1 : 1) * (n == 0 ? j(2 * m, x) / m : (2 * m + 1) * j(2 * m + 1, x) / (m * (m + 1.0)));
        }
        return 2 / Math.PI * (n == 0 ? l * j(0, x) + 2 * s : (l - 1) * j(1, x) - j(0, x) / x + s);
    }

    /** J_n(x) + i Y_n(x) for n = 0 or 1, by an integral whose pole moves away as x grows. */
    private static double[] hankel(int n, double x) {
        double re = 0;
        double im = 0;
        for (int m = -25; m <= 25; m++) {
            final double s = 0.25 * m;
            // exp(-s^2) (1 + i s^2/2x)^(n - 1/2), and s^2 more for n = 1
            final double b = 0.5 * s * s / x;
            final double size = Math.exp(-s * s) * Math.pow(1 + b * b, 0.5 * (n - 0.5)) * (n == 0 ? 1 : 2 * s * s);
            final double turn = (n - 0.5) * Math.atan(b);
            re += size * Math.cos(turn);
            im += size * Math.sin(turn);
        }
        final double size = 0.25 * Math.sqrt(2 / x) / Math.PI;
        final double phase = x - (2 * n + 1) * Math.PI / 4;
        return new double[] {size * (re * Math.cos(phase) - im * Math.sin(phase)), size * (re * Math.sin(phase) + im * Math.cos(phase))};
    }
}
