// sphere_hepstats.hpp -- Hepstats for C++: the statistics and the error analyses of high-energy physics. Header only,
// C++11 or newer, nothing to link.
//
//   #include "sphere_hepstats.hpp"
//   namespace hs = sphere::hepstats;
//
//   hs::Interval i = hs::poisson_interval(3, 0.9);           // i.lo = 0.8177, i.hi = 7.754
//   auto d = hs::derivative(f, x);                          // d.value, d.error: the matrix of derivatives, its errors
//   auto p = hs::propagate(f, x, cov);                      // p.y = f(x), p.cov its covariance
//   auto l = hs::upper_limit_cls(n, s, b, sigma_b, 0.95);   // l.observed, l.expected[0..4] (-2 .. +2 sigma)
//   std::cout << hs::mean(values) << "\n";                  // every result prints itself
//
// The same functions, under the same names, with their arguments in the same order and the same results, are in Python
// (sphere_hepstats.py), Julia (SphereHepstats.jl) and Sphere itself (com.sphere.core.hepstats.Hepstats, in camelCase):
// the four are written with the same algorithms in the same order of operations, and ':hepstats check' holds them to
// one another. Here a vector is std::vector<double> (hs::Vector), a matrix a vector of rows (hs::Matrix,
// value[i][j] = df_i/dx_j), an empty vector stands for "none" (no weights, no errors, no sigma_b) and indices count
// from 0. Every program Sphere starts finds this header on CPLUS_INCLUDE_PATH and ROOT_INCLUDE_PATH (SPHERE_BRIDGE_LIB);
// elsewhere, copy it next to the program. Its results are the other languages' to the last bit for nearly all of them,
// and otherwise within about 1e-11 of their scale (the last bits of exp, log or sin differ between mathematical
// libraries); contracting a * b + c into one instruction (FMA, -ffp-contract=fast with a -march that has it) may move
// the last bits too.
#ifndef SPHERE_HEPSTATS_HPP
#define SPHERE_HEPSTATS_HPP

// The standard this header needs (MSVC says its own in _MSVC_LANG); Sphere reads the number to give a compiler older
// than that by default the -std it lacks.
#if (defined(_MSVC_LANG) && _MSVC_LANG < 201103L) || (!defined(_MSVC_LANG) && __cplusplus < 201103L)
#error "sphere_hepstats.hpp needs C++11 or newer: give this compiler -std=c++11 (or a later standard)"
#endif

#include <algorithm>
#include <cmath>
#include <cstddef>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <exception>
#include <fstream>
#include <functional>
#include <iostream>
#include <limits>
#include <map>
#include <memory>
#include <ostream>
#include <sstream>
#include <stdexcept>
#include <string>
#include <unordered_map>
#include <unordered_set>
#include <utility>
#include <vector>

namespace sphere {
namespace hepstats {

typedef std::vector<double> Vector;
typedef std::vector<Vector> Matrix;

constexpr double EPS = 2.220446049250313e-16;
constexpr double ONE_SIGMA = 0.6826894921370859;
enum { BACKWARD = -1, CENTRAL = 0, FORWARD = 1, AUTO = 2 };

// ====================================================================================================================
// Results
// ====================================================================================================================

struct Value { double value, error; };
struct Interval { double lo, hi; };
struct Estimate { double value, lo, hi; };
struct Asymmetric { double plus, minus; };
struct Test { double statistic, ndf, pvalue; };
struct Significance { double z, pvalue; };
struct Width { double width, lo, hi; };
struct Limit { double observed; Vector expected; };
struct Cls { double cls, clsb, clb; Vector expected; };
struct Average { double mean, error, chi2; int ndf; double pvalue, scale; };
struct Blue { double mean, error; Vector weights; double chi2; int ndf; double pvalue; };
struct Correlation { double r, error, lo, hi, pvalue; };
struct Spread { double mean, std, lo, hi; };
struct Bootstrap { double estimate, error, lo, hi, bias; };
struct Jackknife { double estimate, bias, error; };
struct Runs { int runs; double expected, z, pvalue; };
struct Pulls { double mean, mean_error, std, std_error; int n; };
struct SWeights { Matrix weights, cov; };
struct PolyFit {
    Vector params; Matrix cov; double chi2; int ndf; double pvalue;
    Vector errors() const {
        Vector e(params.size());
        for (std::size_t i = 0; i < e.size(); i++) e[i] = std::sqrt(cov[i][i]);
        return e;
    }
};
struct Resolution { double a, a_error, b, b_error, c, c_error, chi2; int ndf; };
struct Ellipse { double a, b, angle; };
struct Description {
    long n; double sum_w, n_eff; Value mean, std; double rms; Value skewness, kurtosis; double min, max; Value median;
    double q16, q84, iqr, mad; Width sigma_eff;
};
struct Band { Vector y, error; };
struct Fit { Vector params, errors; Matrix cov; double fval, edm; long calls; bool valid; double chi2; int ndf; double pvalue; };
struct Derivative { double value, error; long calls; };
struct DerivativeVector { Vector value, error; long calls; };
struct DerivativeMatrix { Matrix value, error; long calls; };
struct Propagated { Vector y; Matrix cov; };
struct ScalarPropagated { double y, cov; };
struct MonteCarlo { Vector mean; Matrix cov; Matrix quantiles; long samples; };

/** How a derivative is computed. method: AUTO (central differences where f is defined around x, one-sided where it is
 * not), CENTRAL, FORWARD, BACKWARD; rtol the relative precision wanted (0: the best f allows); maxiter the most steps of an
 * extrapolation (0: as many as it takes); step the first step relative to |x| and factor its shrink factor; diagonal when
 * f_i depends on x_i alone; mask the inputs to differentiate along (empty: all); explore whether to look for inputs that
 * act on different outputs (moved together) or do not interact (a zero of the Hessian). */
struct Options {
    int method; double rtol; int maxiter; int maxorder; double step; double factor; bool diagonal; std::vector<bool> mask;
    bool explore;
    int deepest, highest;                      // how many times the first step may shrink, and grow: set by check()
    Options() : method(AUTO), rtol(0), maxiter(0), maxorder(3), step(0.25), factor(0.5), diagonal(false), explore(true),
                deepest(0), highest(0) {}
    void check() {
        if (maxiter < 0) throw std::invalid_argument("maxiter must be >= 0");
        if (maxorder < 0) throw std::invalid_argument("maxorder must be >= 0");
        if (!(step > 0 && step < 0.5)) throw std::invalid_argument("the first step must be between 0 and 0.5");
        if (!(factor > 0 && factor < 1)) throw std::invalid_argument("the step factor must be between 0 and 1");
        if (method != AUTO && method != CENTRAL && method != FORWARD && method != BACKWARD)
            throw std::invalid_argument("method must be AUTO, CENTRAL, FORWARD or BACKWARD");
        deepest = highest = 0;
        // the smallest step is 64 of the last digits of x
        for (double s = step * factor; s >= 1.4210854715202004e-14; s *= factor) deepest++;
        for (double s = 1 / factor; s <= 1e36; s /= factor) highest++;
    }
};

namespace detail {

constexpr double kNaN = std::numeric_limits<double>::quiet_NaN();
constexpr double kInf = std::numeric_limits<double>::infinity();
constexpr double kTiny = 1e-300;
constexpr double kSqrt2 = 1.4142135623730951;
constexpr double kSqrt2Pi = 2.5066282746310002;
constexpr double kLnSqrt2Pi = 0.9189385332046728;
constexpr double kPi = 3.141592653589793;

// Java's Math.max and Math.min, which every language of Hepstats follows: a NaN goes through.
inline double max_(double a, double b) { return (std::isnan(a) || std::isnan(b)) ? kNaN : (a >= b ? a : b); }
inline double min_(double a, double b) { return (std::isnan(a) || std::isnan(b)) ? kNaN : (a <= b ? a : b); }
inline long lmax(long a, long b) { return a >= b ? a : b; }
inline long lmin(long a, long b) { return a <= b ? a : b; }

// The cube root by Newton's method in [1, 8): the four operations only, the same bits in every language.
inline double cbrt_(double v) {
    if (std::isnan(v) || v == 0 || std::isinf(v)) return v;
    if (v < 0) return -cbrt_(-v);
    double scale = 1;
    while (v >= 8) { v /= 8; scale *= 2; }
    while (v < 1) { v *= 8; scale /= 2; }
    double r = 1.5;
    for (int i = 0; i < 8; i++) r = r - (r * r * r - v) / (3 * r * r);
    return r * scale;
}

inline double sum(const Vector& v) {
    double s = 0;
    for (std::size_t i = 0; i < v.size(); i++) s += v[i];
    return s;
}

inline std::string lower(const std::string& s) {
    std::string t = s;
    for (std::size_t i = 0; i < t.size(); i++) if (t[i] >= 'A' && t[i] <= 'Z') t[i] = (char) (t[i] - 'A' + 'a');
    return t;
}

inline Vector sorted(Vector v) {
    std::stable_sort(v.begin(), v.end());
    return v;
}

inline std::vector<std::size_t> order(const Vector& x) {
    std::vector<std::size_t> idx(x.size());
    for (std::size_t i = 0; i < idx.size(); i++) idx[i] = i;
    std::stable_sort(idx.begin(), idx.end(), [&x](std::size_t a, std::size_t b) { return x[a] < x[b]; });
    return idx;
}

inline Matrix zeros(std::size_t n, std::size_t m) { return Matrix(n, Vector(m, 0.0)); }

}  // namespace detail

// ====================================================================================================================
// Special functions and distributions
// ====================================================================================================================

/** ln|Gamma(x)|. */
inline double lgamma(double x) {
    using namespace detail;
    static const double kLanczos[9] = {0.99999999999980993, 676.5203681218851, -1259.1392167224028, 771.32342877765313,
                                       -176.61502916214059, 12.507343278686905, -0.13857109526572012,
                                       9.9843695780195716e-6, 1.5056327351493116e-7};
    if (std::isnan(x)) return kNaN;
    if (std::isinf(x)) return kInf;
    if (x <= 0 && x == std::floor(x)) return kInf;
    if (x < 0.5) return std::log(kPi / std::fabs(std::sin(kPi * x))) - lgamma(1 - x);
    if (x == 1 || x == 2) return 0.0;
    const double z = x - 1;
    double a = kLanczos[0];
    const double t = z + 7.5;
    for (int i = 1; i < 9; i++) a += kLanczos[i] / (z + i);
    return kLnSqrt2Pi + (z + 0.5) * std::log(t) - t + std::log(a);
}

inline double norm_isf(double q);

namespace detail {

inline double lbeta(double a, double b) { return lgamma(a) + lgamma(b) - lgamma(a + b); }

inline long max_iterations(double a) { return (long) min_(1.0e7, 1000 + 50 * std::sqrt(std::fabs(a))); }

inline double gamma_series(double a, double x) {
    double ap = a, dl = 1 / a, s = dl;
    const long mx = max_iterations(a);
    for (long i = 0; i < mx; i++) {
        ap += 1;
        dl *= x / ap;
        s += dl;
        if (std::fabs(dl) < std::fabs(s) * EPS) break;
    }
    return s * std::exp(-x + a * std::log(x) - lgamma(a));
}

inline double gamma_fraction(double a, double x) {
    double b = x + 1 - a, c = 1 / kTiny, d = 1 / b, h = d;
    const long mx = max_iterations(a);
    for (long i = 1; i <= mx; i++) {
        const double an = -i * (i - a);
        b += 2;
        d = an * d + b;
        if (std::fabs(d) < kTiny) d = kTiny;
        c = b + an / c;
        if (std::fabs(c) < kTiny) c = kTiny;
        d = 1 / d;
        const double de = d * c;
        h *= de;
        if (std::fabs(de - 1) < EPS) break;
    }
    return std::exp(-x + a * std::log(x) - lgamma(a)) * h;
}

}  // namespace detail

/** The regularized lower incomplete gamma function P(a, x). */
inline double gamma_p(double a, double x) {
    using namespace detail;
    if (std::isnan(a) || std::isnan(x) || a <= 0 || x < 0) return kNaN;
    if (x == 0) return 0.0;
    if (std::isinf(x)) return 1.0;
    if (x < a + 1) return gamma_series(a, x);
    return 1 - gamma_fraction(a, x);
}

/** The regularized upper incomplete gamma function Q(a, x) = 1 - P(a, x). */
inline double gamma_q(double a, double x) {
    using namespace detail;
    if (std::isnan(a) || std::isnan(x) || a <= 0 || x < 0) return kNaN;
    if (x == 0) return 1.0;
    if (std::isinf(x)) return 0.0;
    if (x < a + 1) return 1 - gamma_series(a, x);
    return gamma_fraction(a, x);
}

namespace detail {

inline double gamma_inverse(double a, double p, double q, bool lower) {
    double x;
    if (a > 1) {
        const double z = lower ? -norm_isf(p) : norm_isf(q);
        const double t = 1 / (9 * a);
        const double w = 1 - t + z * std::sqrt(t);
        x = a * w * w * w;
        if (x <= 0) x = std::exp((std::log(max_(p, kTiny)) + lgamma(a + 1)) / a);
    } else {
        const double t = 1 - a * (0.253 + a * 0.12);
        x = p < t ? std::pow(p / t, 1 / a) : 1 - std::log1p(-(p - t) / (1 - t));
        if (!(x > 0) || std::isinf(x)) x = lower ? std::pow(p * std::exp(lgamma(a + 1)), 1 / a) : 1.0;
    }
    if (!(x > 0) || std::isinf(x)) x = a;
    double lo = 0, hi = kInf;
    const double lg = lgamma(a);
    for (int it = 0; it < 400; it++) {
        const double f = lower ? gamma_p(a, x) - p : q - gamma_q(a, x);
        if (f == 0) return x;
        if (f < 0) lo = x;
        else hi = x;
        const double dens = std::exp((a - 1) * std::log(x) - x - lg);
        double nxt = (dens > 0 && std::isfinite(dens)) ? x - f / dens : kNaN;
        if (!(lo < nxt && nxt < hi) || std::isnan(nxt)) {
            nxt = std::isinf(hi) ? max_(2 * x, x + 1) : (lo > 0 ? std::sqrt(lo * hi) : 0.5 * hi);
            if (lo > 0 && hi / lo < 4) nxt = 0.5 * (lo + hi);
        }
        if (std::fabs(nxt - x) <= 4 * EPS * std::fabs(nxt)) return nxt;
        if (std::isfinite(hi) && hi - lo <= 4 * EPS * hi) return 0.5 * (lo + hi);
        x = nxt;
    }
    return x;
}

}  // namespace detail

/** The x with P(a, x) = p. */
inline double gamma_p_inv(double a, double p) {
    using namespace detail;
    if (std::isnan(a) || std::isnan(p) || a <= 0 || p < 0 || p > 1) return kNaN;
    if (p == 0) return 0.0;
    if (p == 1) return kInf;
    return gamma_inverse(a, p, 1 - p, p <= 0.5);
}

/** The x with Q(a, x) = q. */
inline double gamma_q_inv(double a, double q) {
    using namespace detail;
    if (std::isnan(a) || std::isnan(q) || a <= 0 || q < 0 || q > 1) return kNaN;
    if (q == 1) return 0.0;
    if (q == 0) return kInf;
    return gamma_inverse(a, 1 - q, q, q > 0.5);
}

namespace detail {

inline double beta_front(double a, double b, double x) {
    return std::exp(a * std::log(x) + b * std::log1p(-x) - lbeta(a, b));
}

inline double beta_fraction(double a, double b, double x) {
    const double qab = a + b, qap = a + 1, qam = a - 1;
    double c = 1, d = 1 - qab * x / qap;
    if (std::fabs(d) < kTiny) d = kTiny;
    d = 1 / d;
    double h = d;
    const long mx = max_iterations(max_(a, b));
    for (long m = 1; m <= mx; m++) {
        const long m2 = 2 * m;
        double aa = m * (b - m) * x / ((qam + m2) * (a + m2));
        d = 1 + aa * d;
        if (std::fabs(d) < kTiny) d = kTiny;
        c = 1 + aa / c;
        if (std::fabs(c) < kTiny) c = kTiny;
        d = 1 / d;
        h *= d * c;
        aa = -(a + m) * (qab + m) * x / ((a + m2) * (qap + m2));
        d = 1 + aa * d;
        if (std::fabs(d) < kTiny) d = kTiny;
        c = 1 + aa / c;
        if (std::fabs(c) < kTiny) c = kTiny;
        d = 1 / d;
        const double de = d * c;
        h *= de;
        if (std::fabs(de - 1) < EPS) break;
    }
    return h;
}

inline double beta_ic(double a, double b, double x) {
    if (std::isnan(a) || std::isnan(b) || std::isnan(x) || a <= 0 || b <= 0) return kNaN;
    if (x <= 0) return 1.0;
    if (x >= 1) return 0.0;
    if (x < (a + 1) / (a + b + 2)) return 1 - beta_front(a, b, x) * beta_fraction(a, b, x) / a;
    return beta_front(b, a, 1 - x) * beta_fraction(b, a, 1 - x) / b;
}

}  // namespace detail

/** The regularized incomplete beta function I_x(a, b). */
inline double beta_i(double a, double b, double x) {
    using namespace detail;
    if (std::isnan(a) || std::isnan(b) || std::isnan(x) || a <= 0 || b <= 0) return kNaN;
    if (x <= 0) return 0.0;
    if (x >= 1) return 1.0;
    if (x < (a + 1) / (a + b + 2)) return beta_front(a, b, x) * beta_fraction(a, b, x) / a;
    return 1 - beta_front(b, a, 1 - x) * beta_fraction(b, a, 1 - x) / b;
}

namespace detail {

inline double beta_inverse_lower(double a, double b, double p) {
    double x;
    if (a >= 1 && b >= 1) {
        const double z = norm_isf(p);
        const double r = (z * z - 3) / 6;
        const double s = 1 / (2 * a - 1);
        const double t = 1 / (2 * b - 1);
        const double h = 2 / (s + t);
        const double w = z * std::sqrt(h + r) / h - (t - s) * (r + 5.0 / 6 - 2 / (3 * h));
        x = a / (a + b * std::exp(2 * w));
    } else {
        const double lna = std::log(a / (a + b));
        const double lnb = std::log(b / (a + b));
        const double t = std::exp(a * lna) / a;
        const double u = std::exp(b * lnb) / b;
        const double w = t + u;
        x = p < t / w ? std::pow(a * w * p, 1 / a) : 1 - std::pow(b * w * (1 - p), 1 / b);
    }
    if (!(x > 0 && x < 1)) x = 0.5;
    double lo = 0, hi = 1;
    const double lb = lbeta(a, b);
    for (int it = 0; it < 400; it++) {
        const double f = beta_i(a, b, x) - p;
        if (f == 0) return x;
        if (f < 0) lo = x;
        else hi = x;
        const double dens = std::exp((a - 1) * std::log(x) + (b - 1) * std::log1p(-x) - lb);
        double nxt = (dens > 0 && std::isfinite(dens)) ? x - f / dens : kNaN;
        if (std::isnan(nxt) || !(lo < nxt && nxt < hi)) nxt = (lo > 0 && hi / lo > 16) ? std::sqrt(lo * hi) : 0.5 * (lo + hi);
        if (std::fabs(nxt - x) <= 4 * EPS * std::fabs(nxt)) return nxt;
        if (hi - lo <= 4 * EPS * hi) return 0.5 * (lo + hi);
        x = nxt;
    }
    return x;
}

}  // namespace detail

/** The x with I_x(a, b) = p. */
inline double beta_i_inv(double a, double b, double p) {
    using namespace detail;
    if (std::isnan(a) || std::isnan(b) || std::isnan(p) || a <= 0 || b <= 0 || p < 0 || p > 1) return kNaN;
    if (p == 0) return 0.0;
    if (p == 1) return 1.0;
    if (p > 0.5) return 1 - beta_inverse_lower(b, a, 1 - p);
    return beta_inverse_lower(a, b, p);
}

/** The error function. */
inline double erf(double x) {
    using namespace detail;
    if (std::isnan(x)) return kNaN;
    const double xx = x * x;
    if (xx < 1.5) {
        const double v = xx == 0 ? 0.0 : gamma_series(0.5, xx);
        return x < 0 ? -v : v;
    }
    const double v = 1 - gamma_fraction(0.5, xx);
    return x < 0 ? -v : v;
}

/** The complementary error function 1 - erf(x), accurate in its tail. */
inline double erfc(double x) {
    using namespace detail;
    if (std::isnan(x)) return kNaN;
    if (x == kInf) return 0.0;
    if (x == -kInf) return 2.0;
    const double xx = x * x;
    if (xx < 1.5) {
        const double v = xx == 0 ? 0.0 : gamma_series(0.5, xx);
        return x < 0 ? 1 + v : 1 - v;
    }
    if (xx > 1e6) return x > 0 ? 0.0 : 2.0;
    const double v = gamma_fraction(0.5, xx);
    return x < 0 ? 2 - v : v;
}

/** The standard normal density. */
inline double norm_pdf(double x) { return std::exp(-0.5 * x * x) / detail::kSqrt2Pi; }
/** Phi(x). */
inline double norm_cdf(double x) { return 0.5 * erfc(-x / detail::kSqrt2); }
/** 1 - Phi(x), accurate far in the upper tail. */
inline double norm_sf(double x) { return 0.5 * erfc(x / detail::kSqrt2); }

namespace detail {

inline double norm_lower_quantile(double p) {
    static const double kQA[6] = {-3.969683028665376e+01, 2.209460984245205e+02, -2.759285104469687e+02,
                                  1.383577518672690e+02, -3.066479806614716e+01, 2.506628277459239e+00};
    static const double kQB[5] = {-5.447609879822406e+01, 1.615858368580409e+02, -1.556989798598866e+02,
                                  6.680131188771972e+01, -1.328068155288572e+01};
    static const double kQC[6] = {-7.784894002430293e-03, -3.223964580411365e-01, -2.400758277161838e+00,
                                  -2.549732539343734e+00, 4.374664141464968e+00, 2.938163982698783e+00};
    static const double kQD[4] = {7.784695709041462e-03, 3.224671290700398e-01, 2.445134137142996e+00,
                                  3.754408661907416e+00};
    double x;
    if (p < 0.02425) {
        const double q = std::sqrt(-2 * std::log(p));
        x = (((((kQC[0] * q + kQC[1]) * q + kQC[2]) * q + kQC[3]) * q + kQC[4]) * q + kQC[5])
            / ((((kQD[0] * q + kQD[1]) * q + kQD[2]) * q + kQD[3]) * q + 1);
    } else {
        const double q = p - 0.5;
        const double r = q * q;
        x = (((((kQA[0] * r + kQA[1]) * r + kQA[2]) * r + kQA[3]) * r + kQA[4]) * r + kQA[5]) * q
            / (((((kQB[0] * r + kQB[1]) * r + kQB[2]) * r + kQB[3]) * r + kQB[4]) * r + 1);
    }
    for (int i = 0; i < 2; i++) {
        const double e = norm_cdf(x) - p;
        const double u = e * kSqrt2Pi * std::exp(0.5 * x * x);
        const double nxt = x - u / (1 + 0.5 * x * u);
        if (!std::isfinite(nxt)) break;
        x = nxt;
    }
    return x;
}

}  // namespace detail

/** The quantile Phi^-1(p). */
inline double norm_ppf(double p) {
    using namespace detail;
    if (std::isnan(p) || p < 0 || p > 1) return kNaN;
    if (p == 0) return -kInf;
    if (p == 1) return kInf;
    if (p > 0.5) return -norm_lower_quantile(1 - p);
    return norm_lower_quantile(p);
}

/** The x with 1 - Phi(x) = q, accurate for the smallest p-values. */
inline double norm_isf(double q) {
    using namespace detail;
    if (std::isnan(q) || q < 0 || q > 1) return kNaN;
    if (q == 0) return kInf;
    if (q == 1) return -kInf;
    if (q > 0.5) return norm_lower_quantile(1 - q);
    return -norm_lower_quantile(q);
}

/** The chi2 density of k degrees of freedom. */
inline double chi2_pdf(double x, double k) {
    if (x < 0) return 0.0;
    if (x == 0) return k == 2 ? 0.5 : (k < 2 ? detail::kInf : 0.0);
    return std::exp((0.5 * k - 1) * std::log(x) - 0.5 * x - 0.5 * k * std::log(2.0) - lgamma(0.5 * k));
}
inline double chi2_cdf(double x, double k) { return x <= 0 ? 0.0 : gamma_p(0.5 * k, 0.5 * x); }
/** The p-value of a chi2: P(X >= x). */
inline double chi2_sf(double x, double k) { return x <= 0 ? 1.0 : gamma_q(0.5 * k, 0.5 * x); }
inline double chi2_ppf(double p, double k) { return 2 * gamma_p_inv(0.5 * k, p); }
inline double chi2_isf(double q, double k) { return 2 * gamma_q_inv(0.5 * k, q); }

/** Student's t distribution of nu degrees of freedom. */
inline double t_cdf(double t, double nu) {
    using namespace detail;
    if (std::isnan(t) || std::isnan(nu) || nu <= 0) return kNaN;
    if (std::isinf(t)) return t > 0 ? 1.0 : 0.0;
    const double t2 = t * t;
    const double tail = nu < t2 ? 0.5 * beta_i(0.5 * nu, 0.5, nu / (nu + t2)) : 0.5 * beta_ic(0.5, 0.5 * nu, t2 / (nu + t2));
    return t > 0 ? 1 - tail : tail;
}

inline double t_ppf(double p, double nu) {
    using namespace detail;
    if (std::isnan(p) || std::isnan(nu) || nu <= 0 || p < 0 || p > 1) return kNaN;
    if (p == 0) return -kInf;
    if (p == 1) return kInf;
    if (p == 0.5) return 0.0;
    const double tail = p < 0.5 ? p : 1 - p;
    const double y = 2 * tail;
    double t2;
    if (y < 0.5) {
        const double x = beta_i_inv(0.5 * nu, 0.5, y);
        t2 = nu * (1 - x) / x;
    } else {
        const double z = beta_i_inv(0.5, 0.5 * nu, 1 - y);
        t2 = nu * z / (1 - z);
    }
    const double t = std::sqrt(t2);
    return p < 0.5 ? -t : t;
}

inline double poisson_pmf(double k, double mu) {
    if (k < 0 || k != std::floor(k) || mu < 0) return mu < 0 ? detail::kNaN : 0.0;
    if (mu == 0) return k == 0 ? 1.0 : 0.0;
    return std::exp(k * std::log(mu) - mu - lgamma(k + 1));
}

/** P(N <= k | mu). */
inline double poisson_cdf(double k, double mu) {
    if (std::isnan(k) || std::isnan(mu) || mu < 0) return detail::kNaN;
    if (k < 0) return 0.0;
    const double kk = std::floor(k);
    if (mu == 0) return 1.0;
    return gamma_q(kk + 1, mu);
}

/** P(N > k | mu). */
inline double poisson_sf(double k, double mu) {
    if (std::isnan(k) || std::isnan(mu) || mu < 0) return detail::kNaN;
    if (k < 0) return 1.0;
    const double kk = std::floor(k);
    if (mu == 0) return 0.0;
    return gamma_p(kk + 1, mu);
}

/** The smallest n with P(N <= n | mu) >= p. */
inline double poisson_ppf(double p, double mu) {
    using namespace detail;
    if (std::isnan(p) || p < 0 || p > 1 || mu < 0) return kNaN;
    if (mu == 0) return 0.0;
    if (p == 1) return kInf;
    double n = max_(0.0, std::floor(mu + std::sqrt(mu) * norm_ppf(p) - 1));
    while (n > 0 && poisson_cdf(n - 1, mu) >= p) n -= 1;
    while (poisson_cdf(n, mu) < p) n += 1;
    return n;
}

inline double binom_pmf(double k, double n, double p) {
    if (k < 0 || k > n || k != std::floor(k)) return 0.0;
    if (p == 0) return k == 0 ? 1.0 : 0.0;
    if (p == 1) return k == n ? 1.0 : 0.0;
    return std::exp(lgamma(n + 1) - lgamma(k + 1) - lgamma(n - k + 1) + k * std::log(p) + (n - k) * std::log1p(-p));
}

/** P(K <= k | n, p). */
inline double binom_cdf(double k, double n, double p) {
    if (k < 0) return 0.0;
    const double kk = std::floor(k);
    if (kk >= n) return 1.0;
    if (p <= 0) return 1.0;
    if (p >= 1) return 0.0;
    return beta_i(n - kk, kk + 1, 1 - p);
}

/** P(K > k | n, p). */
inline double binom_sf(double k, double n, double p) {
    if (k < 0) return 1.0;
    const double kk = std::floor(k);
    if (kk >= n) return 0.0;
    if (p <= 0) return 0.0;
    if (p >= 1) return 1.0;
    return beta_i(kk + 1, n - kk, p);
}

/** The Breit-Wigner density of a mean and a full width at half maximum gamma. */
inline double breit_wigner_pdf(double x, double mean = 0, double gamma = 1) {
    const double d = x - mean;
    return 0.5 * gamma / (detail::kPi * (d * d + 0.25 * gamma * gamma));
}

/**
 * The Landau density, highest at loc - 0.22278 scale. It is the inverse Laplace transform of s^s: summed along a parabola
 * through the saddle point of the integrand, and far above, where that would subtract nearly equal numbers, along the cut.
 * Equal steps converge exponentially on both: a few dozen of them give fourteen digits.
 */
inline double landau_pdf(double x, double loc = 0, double scale = 1) {
    using namespace detail;
    const double v = (x - loc) / scale;
    if (!(scale > 0) || std::isnan(v)) return kNaN;
    double s;
    if (v < 1) {
        const double m = max_(std::exp(-1 - v), 0.5);
        if (m > 740) return 0.0;
        const double q = m > 0.5 ? -1 : std::log(0.5) + v;
        const double h = min_(0.14, 0.3 / std::sqrt(m));
        s = 0.5;
        for (int k = 1; k <= 100; k++) {
            const double t = k * h, a = std::atan(t), l = std::log1p(t * t);
            const double size = m * ((1 - t * t) * l - q * t * t - 4 * t * a);
            if (size < -38) break;
            const double turn = 2 * m * ((1 - t * t) * a + t * (q + l));
            s += std::exp(size) * (std::cos(turn) - t * std::sin(turn));
        }
        return 2 * m * std::exp(q * m) * h * s / (kPi * scale);
    }
    if (std::isinf(v)) return 0.0;
    s = 0;
    for (int k = -30; k <= 38; k++) {
        const double w = 0.1 * k, e = std::exp(-w), t = std::exp(w - e) / v;
        if (t > 0) s += std::exp(-t * (std::log(t) + v)) * std::sin(kPi * t) * t * (1 + e);
    }
    return 0.1 * s / (kPi * scale);
}

namespace detail {

/** The real part of exp(-z^2) erfc(-iz) at z = a + ib, a and b positive: a Gaussian seen through a Breit-Wigner. The
 * integral by equal steps, whose nodes are taken halfway when they fall too near the pole, plus what the pole adds. */
inline double blurred(double a, double b) {
    const double h = 0.49159024944872637;              // what thirteen nodes of a Gaussian want: the square root of pi/13
    const double f = a / h - std::floor(a / h);
    const bool half = b >= a || f < 0.25 || f > 0.75;
    double s = 0;
    for (int k = 0; k <= 12; k++) {
        const double t = (half ? k + 0.5 : k) * h;
        const double d = a * a - b * b - t * t;
        const double term = std::exp(-t * t) * (a * a + b * b + t * t) / (d * d + 4 * a * a * b * b);
        s += half || k > 0 ? term : 0.5 * term;
    }
    s = 2 * h * b / kPi * s;
    if (b < kPi / h) {
        const double e = std::exp(2 * kPi * b / h), g = half ? e : -e, c = 2 * kPi * a / h, u = 2 * a * b;
        s += 2 * std::exp(b * b - a * a) * (std::cos(u) + g * std::cos(c - u)) / (1 + 2 * g * std::cos(c) + e * e);
    }
    return s;
}

}  // namespace detail

/** The Voigt density at a distance x from its centre: a Breit-Wigner of full width gamma seen with a Gaussian resolution
 * sigma (either may be 0). */
inline double voigt_pdf(double x, double sigma, double gamma) {
    using namespace detail;
    if (!(sigma >= 0 && gamma >= 0 && sigma + gamma > 0) || std::isnan(x)) return kNaN;
    if (sigma == 0) return breit_wigner_pdf(x, 0, gamma);
    if (std::isinf(x)) return 0.0;
    return blurred(std::fabs(x) / (sigma * kSqrt2), 0.5 * gamma / (sigma * kSqrt2)) / (sigma * kSqrt2Pi);
}

/** The Crystal Ball density: a Gaussian whose tail, beyond alpha standard deviations below the mean (above it when alpha
 * is negative), goes down as the power n > 1. */
inline double crystalball_pdf(double x, double mean, double sigma, double alpha, double n) {
    using namespace detail;
    if (!(sigma > 0 && n > 1 && alpha != 0)) return kNaN;
    const double a = std::fabs(alpha);
    const double t = (alpha < 0 ? mean - x : x - mean) / sigma;
    const double tail = n / a / (n - 1) * std::exp(-0.5 * a * a);
    const double core = 0.5 * kSqrt2Pi * (1 + erf(a / kSqrt2));
    const double v = t > -a ? std::exp(-0.5 * t * t) : std::exp(-0.5 * a * a) * std::pow(n / a / (n / a - a - t), n);
    return v / (sigma * (tail + core));
}

/** The Kolmogorov distribution's survival function P(K > lambda). */
inline double kolmogorov_sf(double lam) {
    using namespace detail;
    if (std::isnan(lam)) return kNaN;
    if (lam <= 0) return 1.0;
    if (lam < 1.18) {
        const double y = std::exp(-kPi * kPi / (8 * lam * lam));
        double s = 0;
        long j = 1;
        while (true) {
            const double term = std::pow(y, (double) ((2 * j - 1) * (2 * j - 1)));
            s += term;
            j += 1;
            if (!(term > EPS * s && j < 100)) break;
        }
        return 1 - kSqrt2Pi / lam * s;
    }
    double s = 0, sign = 1;
    for (long j = 1; j < 100; j++) {
        const double term = std::exp(-2.0 * j * j * lam * lam);
        s += sign * term;
        sign = -sign;
        if (term < EPS * std::fabs(s)) break;
    }
    return max_(0.0, min_(1.0, 2 * s));
}

/** The one-sided significance of a p-value: Z = Phi^-1(1 - p). */
inline double p_to_z(double p) { return norm_isf(p); }
/** The one-sided p-value of a significance: p = 1 - Phi(Z). */
inline double z_to_p(double z) { return norm_sf(z); }
inline double p_to_z_two_sided(double p) { return norm_isf(0.5 * p); }
inline double z_to_p_two_sided(double z) { return 2 * norm_sf(std::fabs(z)); }

namespace detail {

inline double z_of(double cl) { return norm_isf(0.5 * (1 - cl)); }

// ---- linear algebra

inline Matrix matmul(const Matrix& a, const Matrix& b) {
    const std::size_t n = a.size(), k = b.size(), m = k ? b[0].size() : 0;
    Matrix c = zeros(n, m);
    for (std::size_t i = 0; i < n; i++)
        for (std::size_t j = 0; j < m; j++) {
            double s = 0;
            for (std::size_t l = 0; l < k; l++) s += a[i][l] * b[l][j];
            c[i][j] = s;
        }
    return c;
}

inline Vector matvec(const Matrix& a, const Vector& x) {
    Vector y(a.size(), 0.0);
    for (std::size_t i = 0; i < a.size(); i++) {
        double s = 0;
        for (std::size_t j = 0; j < x.size(); j++) s += a[i][j] * x[j];
        y[i] = s;
    }
    return y;
}

inline double dot(const Vector& a, const Vector& b) {
    double s = 0;
    for (std::size_t i = 0; i < a.size(); i++) s += a[i] * b[i];
    return s;
}

inline double quadratic(const Matrix& a, const Vector& x) {
    double s = 0;
    for (std::size_t i = 0; i < x.size(); i++) {
        double r = 0;
        for (std::size_t j = 0; j < x.size(); j++) r += a[i][j] * x[j];
        s += x[i] * r;
    }
    return s;
}

/** The lower Cholesky factor, empty when c is not positive definite. */
inline Matrix cholesky(const Matrix& c) {
    const std::size_t n = c.size();
    Matrix l = zeros(n, n);
    for (std::size_t i = 0; i < n; i++)
        for (std::size_t j = 0; j <= i; j++) {
            double s = c[i][j];
            for (std::size_t k = 0; k < j; k++) s -= l[i][k] * l[j][k];
            if (i == j) {
                if (!(s > 0)) return Matrix();
                l[i][i] = std::sqrt(s);
            } else {
                l[i][j] = s / l[j][j];
            }
        }
    return l;
}

/** The inverse by Gauss-Jordan with partial pivoting, empty when singular. */
inline Matrix inverse(const Matrix& a) {
    const std::size_t n = a.size();
    Matrix m = a, inv = zeros(n, n);
    for (std::size_t i = 0; i < n; i++) inv[i][i] = 1;
    for (std::size_t col = 0; col < n; col++) {
        std::size_t pivot = col;
        for (std::size_t r = col + 1; r < n; r++) if (std::fabs(m[r][col]) > std::fabs(m[pivot][col])) pivot = r;
        if (m[pivot][col] == 0 || !std::isfinite(m[pivot][col])) return Matrix();
        if (pivot != col) {
            std::swap(m[pivot], m[col]);
            std::swap(inv[pivot], inv[col]);
        }
        const double d = m[col][col];
        for (std::size_t c = 0; c < n; c++) {
            m[col][c] /= d;
            inv[col][c] /= d;
        }
        for (std::size_t r = 0; r < n; r++) {
            if (r == col) continue;
            const double f = m[r][col];
            if (f == 0) continue;
            for (std::size_t c = 0; c < n; c++) {
                m[r][c] -= f * m[col][c];
                inv[r][c] -= f * inv[col][c];
            }
        }
    }
    return inv;
}

inline void symmetrize(Matrix& a) {
    for (std::size_t i = 0; i < a.size(); i++)
        for (std::size_t j = i + 1; j < a.size(); j++) {
            const double s = 0.5 * (a[i][j] + a[j][i]);
            a[i][j] = s;
            a[j][i] = s;
        }
}

}  // namespace detail

/** A diagonal matrix of the values (variances to a covariance). */
inline Matrix diagonal_matrix(const Vector& d) {
    Matrix c = detail::zeros(d.size(), d.size());
    for (std::size_t i = 0; i < d.size(); i++) c[i][i] = d[i];
    return c;
}

// ====================================================================================================================
// Random numbers: xoshiro256** seeded by splitmix64, the same in Java, C++, Python and Julia
// ====================================================================================================================

class Rng {
public:
    explicit Rng(std::uint64_t seed = 1) : spare_(0), has_spare_(false) {
        std::uint64_t x = seed;
        for (int i = 0; i < 4; i++) {
            x += 0x9E3779B97F4A7C15ULL;
            s_[i] = mix(x);
        }
    }

    /** The next 64 random bits. */
    std::uint64_t next() {
        const std::uint64_t result = rotl(s_[1] * 5, 7) * 9;
        const std::uint64_t t = s_[1] << 17;
        s_[2] ^= s_[0];
        s_[3] ^= s_[1];
        s_[1] ^= s_[2];
        s_[0] ^= s_[3];
        s_[2] ^= t;
        s_[3] = rotl(s_[3], 45);
        return result;
    }

    /** A uniform number in [0, 1), 53 random bits. */
    double uniform() { return (double) (next() >> 11) * 1.1102230246251565e-16; }

    /** A standard normal number (polar method). */
    double normal() {
        if (has_spare_) {
            has_spare_ = false;
            return spare_;
        }
        double u, v, s;
        do {
            u = 2 * uniform() - 1;
            v = 2 * uniform() - 1;
            s = u * u + v * v;
        } while (s >= 1 || s == 0);
        const double f = std::sqrt(-2 * std::log(s) / s);
        spare_ = v * f;
        has_spare_ = true;
        return u * f;
    }

    /** A Poisson number of mean mu. */
    long poisson(double mu) {
        if (!(mu > 0)) return 0;
        if (mu < 10) {
            const double u = uniform();
            double p = std::exp(-mu), f = p;
            long k = 0;
            while (u > f && k < 1000) {
                k += 1;
                p *= mu / k;
                f += p;
            }
            return k;
        }
        const double slam = std::sqrt(mu), loglam = std::log(mu);
        const double b = 0.931 + 2.53 * slam;
        const double a = -0.059 + 0.02483 * b;
        const double invalpha = 1.1239 + 1.1328 / (b - 3.4);
        const double vr = 0.9277 - 3.6224 / (b - 2);
        while (true) {
            const double u = uniform() - 0.5;
            const double v = uniform();
            const double us = 0.5 - std::fabs(u);
            const long k = (long) std::floor((2 * a / us + b) * u + mu + 0.43);
            if (us >= 0.07 && v <= vr) return k;
            if (k < 0 || (us < 0.013 && v > us)) continue;
            if (std::log(v) + std::log(invalpha) - std::log(a / (us * us) + b) <= -mu + k * loglam - lgamma(k + 1.0)) return k;
        }
    }

    /** A uniform integer in [0, n). */
    long below(long n) { return (long) std::floor(uniform() * n); }

private:
    static std::uint64_t rotl(std::uint64_t x, int k) { return (x << k) | (x >> (64 - k)); }
    static std::uint64_t mix(std::uint64_t z) {
        z = (z ^ (z >> 30)) * 0xBF58476D1CE4E5B9ULL;
        z = (z ^ (z >> 27)) * 0x94D049BB133111EBULL;
        return z ^ (z >> 31);
    }
    std::uint64_t s_[4];
    double spare_;
    bool has_spare_;
};

// ====================================================================================================================
// Derivatives with their errors
// ====================================================================================================================
//
// One engine for derivatives, gradients, Hessians and tables of points. A derivative is the limit of a quotient at a zero
// step: quotients at shrinking steps are extrapolated, and the number found is held to a witness, the function at a step
// the extrapolation never used. The witness stops it as soon as the error is down to round-off, and refutes a number
// found with steps larger than the function's own scale (a narrow peak stepped over): those are forgotten and smaller
// ones tried. A number limited by round-off climbs to larger steps. The points all the derivatives need next are asked
// for together, each is evaluated once, and all at once when the function takes a table of points.

inline double quantile_sorted(const Vector& s, double q);

namespace detail {

typedef std::function<Vector(const Vector&)> VectorFunction;
typedef std::function<Matrix(const Matrix&)> TableFunction;

constexpr double kPhi = 0.6180339887498949;    // the witness stands at this fraction of a step: on no grid of steps
constexpr double kTrust = 4;                   // how many times its estimate an error may be before it is disbelieved
constexpr std::size_t kChunk = 1024;           // the points of a table worked on at once

/** r^n by multiplications: the same bits in every language. */
inline double ipow(double r, int n) {
    if (n < 0) return 1.0 / ipow(r, -n);
    double y = 1;
    for (int i = 0; i < n; i++) y *= r;
    return y;
}

/** The step of a level, in units of the first step; that of its witness. */
inline double grid(const Options& opt, int level, bool witness) {
    const double u = ipow(opt.factor, level);
    return witness ? kPhi * u : u;
}

inline bool all_finite(const Vector& v) {
    for (std::size_t i = 0; i < v.size(); i++) if (!std::isfinite(v[i])) return false;
    return true;
}

/** A quotient at a level: its round-off, its grain, its size if nothing cancelled, and the even part beside it. */
struct Quotient { double q, noise, grain, vary, even; };

/** A row of the table: its number, truncation and round-off, and the levels a..b it rests on. */
struct Row { double value, trunc, round; int a, b; };

/** The quotients known, by level: a few, the last ones asked for most. */
class Levels {
public:
    const Quotient* find(int level) const {
        for (std::size_t i = known_.size(); i-- > 0;) if (known_[i].first == level) return &known_[i].second;
        return NULL;
    }
    const Quotient& at(int level) const { return *find(level); }
    void add(int level, const Quotient& q) { known_.push_back(std::make_pair(level, q)); }

private:
    std::vector<std::pair<int, Quotient> > known_;
};

/**
 * One number: the limit at t = 0 of a quotient q(t) whose error is a series in t^power, from q at the steps r^level.
 *
 * It says in ask what it needs, LEVEL (q at level) or WITNESS (q at the witness of level a, against the polynomial through
 * the levels a..b), and is told; DONE when it has value, error, and top, the level of the largest step it rests on. q
 * comes with its round-off, as the function's size says, its grain, what the rounding of x does through the function's
 * slope, and vary, the size q would have if the function's changes did not cancel.
 */
class Seq {
public:
    enum Ask { DONE, LEVEL, WITNESS };
    Ask ask;
    int level, a, b, top;
    double value, error;

    Seq(int power, int order, const Options& opt, double natural, int first)
        : ask(LEVEL), level(first), a(first), b(first), top(first), value(kNaN), error(kInf), power_(power), order_(order),
          units_(power + order), opt_(&opt), maxorder_(power == 2 ? opt.maxorder : 2 * opt.maxorder),
          coef_(maxorder_ + 1, 0.0), amp_(maxorder_ + 1, 0.0), origin_(first), natural_(natural), sure_(false),
          limited_(false), part_(kInf), climbing_(false), anchored_(false), anchor_value_(0), anchor_error_(0), good_(first),
          bad_(-opt.highest - 1), refuted_(0), missed_(0), spare_value_(kNaN), spare_error_(kInf), spare_part_(kInf) {
        amp_[0] = 1;
        for (int l = 1; l <= maxorder_; l++) {
            const double rp = 1.0 / ipow(opt.factor, power * l);
            coef_[l] = 1 / (rp - 1);
            amp_[l] = amp_[l - 1] * (rp + 1) / (rp - 1);
        }
        start(first);
    }

    void tell_level(const Quotient& q) {
        at_.add(level, q);
        if (climbing_) climbed(level);
        else run(level);
    }

    /** The polynomial through q (or the even parts) at the levels a..b at the witness, in (t / t_a)^power. */
    double interpolate(bool even) const {
        const double v = ipow(kPhi, power_);
        const int m = b - a + 1;
        Vector &node = node_, &p = other_;
        node.resize(m);
        p.resize(m);
        for (int j = 0; j < m; j++) {
            node[j] = ipow(opt_->factor, power_ * j);
            const Quotient& q = at_.at(a + j);
            p[j] = even ? q.even : q.q;
        }
        for (int w = 1; w < m; w++)
            for (int i = 0; i < m - w; i++)
                p[i] = ((v - node[i + w]) * p[i] + (node[i] - v) * p[i + 1]) / (node[i] - node[i + w]);
        return p[0];
    }

    /** How far the function is, at the witness, from what the table says it is there. */
    void tell_witness(double off, double noise) {
        const Row c0 = claim_;
        const double miss = std::isfinite(off) ? std::fabs(off) : kInf;
        const Quotient qb = at_.at(c0.b);
        const double v = ipow(kPhi, power_);
        double c = 1;                          // what a miss there says of the miss at zero
        for (int j = c0.a; j <= c0.b; j++) {
            const double z = ipow(opt_->factor, power_ * (j - c0.a));
            c *= z / std::fabs(v - z);
        }
        const double w = c * max_(0.0, miss - noise - 3 * qb.noise);
        // the truncation of a last row may be small by chance: that of the row before counts too
        if (w > kTrust * ((measured_ ? max_(c0.trunc, slack_) : c0.trunc) + c0.round) ||
            (doubted_ && !(max_(miss, c0.trunc) <= proof_ * max_(std::fabs(c0.value), 0.1 * qb.vary)))) {
            missed_ = w;
            if (sure_) {
                settle();
                return;
            }
            const double e = c0.trunc + c0.round + kTrust * w;
            const double share = proportion(c0.value, e, qb);
            if (share < spare_part_) {
                spare_value_ = c0.value;
                spare_error_ = e;
                spare_part_ = share;
            }
            refute();
            return;
        }
        // the round-off the function's size says, that of x when the witness does not rule it out, what is left of the
        // truncation, and a miss neither explains: the function's own noise
        double e = c0.round + c * miss + kTrust * w + min_(amp_[c0.b - c0.a] * qb.grain, 3 * miss);
        if (miss > noise + 3 * qb.noise + kTrust * guess_ / c) e += 2 * miss;
        if (!measured_) e = max_(e, max_(c0.trunc, scatter_) + c0.round);
        if ((!sure_ || e < error) && (!anchored_ || std::fabs(c0.value - anchor_value_) <= kTrust * (e + anchor_error_))) {
            value = c0.value;
            error = e;
            top = c0.a;
            limited_ = c0.trunc <= kTrust * c0.round;
            part_ = proportion(c0.value, e, qb);
        }
        sure_ = true;
        if (ended_ || doubted_ || c0.trunc <= c0.round || kTrust * w <= c0.round ||
            (opt_->rtol > 0 && error <= opt_->rtol * std::fabs(value)))
            settle();
        else
            run(k_ + 1);
    }

private:
    int power_, order_, units_;
    const Options* opt_;
    int maxorder_;
    Vector coef_, amp_;
    Levels at_;
    int origin_;
    double natural_;                           // the size of the number if every scale were 1
    bool sure_, limited_;                      // backed by a witness; by round-off
    double part_;                              // the error in proportion
    bool climbing_, anchored_;
    double anchor_value_, anchor_error_;       // what was found before climbing
    int good_, bad_;                           // the largest step known to be fit, the smallest known to be too large
    int refuted_;
    double missed_, spare_value_, spare_error_, spare_part_;      // the best of the numbers refuted
    // the table being filled
    int s_, k_;
    Vector row_;
    mutable Vector node_, other_;              // room to work in
    int stall_;
    double scatter_, last_, slack_, guess_;
    bool ended_, measured_, doubted_;
    int doubt_;
    double proof_;
    int patience_;
    Row best_, claim_;

    /** A table from level s on. */
    void start(int s) {
        s_ = k_ = s;
        row_.clear();
        stall_ = 0;
        scatter_ = 0;                          // what the rows after the best say of its round-off
        last_ = kInf;                          // the truncation of the last row, and of the one before
        slack_ = 0;
        guess_ = kInf;
        ended_ = measured_ = doubted_ = false;
        doubt_ = s;                            // the level to start again from if the witness does not back the best number
        proof_ = 0.02;                         // how close, in proportion, the witness must then come
        patience_ = 2;                         // the rows without progress after which the table ends
        best_ = claim_ = Row{kNaN, kInf, 0, s, s};
    }

    /** The table from a level on, as far as the levels known go. */
    void run(int j) {
        for (;; j++) {
            if (j > opt_->deepest) {
                give_up();
                return;
            }
            const Quotient* q = at_.find(j);
            if (q == NULL) {
                ask = LEVEL;
                level = j;
                return;
            }
            if (!std::isfinite(q->q)) start(j + 1);
            else if (add(j, *q)) return;
        }
    }

    /** The row of a level; true when the run is over, with something to ask or nothing more to do. */
    bool add(int j, const Quotient& q) {
        const int n = j - s_;
        k_ = j;
        if (n == 0) {
            row_.assign(1, q.q);
            if (!sure_) value = q.q;
            if (opt_->maxiter == 1) {
                ask = DONE;
                return true;
            }
            return false;
        }
        double rb = kNaN, re = kInf, rt = kInf, rn = 0;
        int rl = 0;
        const int most = n < maxorder_ ? n : maxorder_;
        Vector& now = other_;
        now.resize(most + 1);
        now[0] = q.q;
        for (int l = 1; l <= most; l++) {
            now[l] = now[l - 1] + (now[l - 1] - row_[l - 1]) * coef_[l];
            const double trunc = max_(std::fabs(now[l] - now[l - 1]), std::fabs(now[l] - row_[l - 1]));
            const double noise = amp_[l] * q.noise;
            if (trunc + noise < re) {
                rb = now[l];
                re = trunc + noise;
                rt = trunc;
                rn = noise;
                rl = l;
            }
        }
        if (maxorder_ == 0) {                  // nothing to extrapolate with
            rb = now[0];
            rt = std::fabs(now[0] - row_[0]);
            rn = q.noise;
            re = rt + rn;
        }
        row_.swap(now);
        const Row here = {rb, rt, rn, j - rl, j};
        doubted_ = false;
        if (re < best_.trunc + best_.round) {
            best_ = here;
            stall_ = 0;
            scatter_ = 0;
        } else {
            stall_++;
            scatter_ = max_(scatter_, rt * ipow(opt_->factor, order_ * stall_));
            const double gap = std::fabs(best_.value - rb);
            if (gap > kTrust * (best_.trunc + best_.round) && gap > 100 * q.noise) {
                // smaller steps see something else: a structure the best number missed, or the function's own noise; a
                // structure closes in on its number, or leaps, and noise does neither: a few more steps tell
                if (rt < 0.5 * last_ && 0.5 * last_ < 0.25 * slack_) {
                    doubted_ = true;
                    doubt_ = j - rl > s_ + 1 ? j - rl : s_ + 1;
                    proof_ = 1e-4;
                } else if (leaps(j)) {
                    doubted_ = true;
                    doubt_ = j + 2 * refuted_;
                    proof_ = 0.02;
                } else {
                    patience_ = 6;
                }
            }
        }
        const double pace = n >= 2 && last_ > 0 ? min_(1.0, rt / last_) : 1.0;
        slack_ = last_ < kInf ? last_ : 0.0;
        last_ = rt;
        ended_ = (0 < opt_->maxiter && opt_->maxiter <= n + 1) || (n > maxorder_ && stall_ >= patience_);
        guess_ = rt * pace;                    // what is really left of the truncation, the rows closing in at this pace
        const double left = kTrust * guess_;
        if (doubted_ && opt_->maxiter == 0) {
            claim_ = best_;
            measured_ = false;
        } else if (rt <= rn || (n >= 2 && left <= rn) || (opt_->rtol > 0 && left + rn <= opt_->rtol * std::fabs(rb))) {
            claim_ = here;
            measured_ = true;
            doubted_ = false;
        } else if (ended_) {
            if (opt_->maxiter == 0 && best_.trunc > 100 * best_.round && best_.trunc > 1e-3 * at_.at(best_.b).vary) {
                doubted_ = true;               // it still changes by more than round-off could
                doubt_ = j + 2 * refuted_;
                proof_ = 0.02;
            }
            claim_ = best_;
            measured_ = false;
        } else {
            return false;
        }
        ask = WITNESS;
        a = claim_.a;
        b = claim_.b;
        return true;
    }

    /** True when q has been growing as 1/t^order: the function leaps between x and the smallest step. */
    bool leaps(int j) const {
        const Quotient* q2 = at_.find(j - 2);
        if (q2 == NULL) return false;
        const double d1 = at_.at(j).q - at_.at(j - 1).q, d0 = at_.at(j - 1).q - q2->q;
        const double full = d0 / ipow(opt_->factor, order_);
        return std::fabs(d1) > 100 * at_.at(j).noise && std::fabs(d1 - full) <= 0.25 * std::fabs(full);
    }

    static double proportion(double v, double e, const Quotient& q) {
        const double size = max_(std::fabs(v), 0.1 * q.vary);
        return size > 0 ? e / size : (e > 0 ? kInf : 0.0);
    }

    /** A number refuted at a large step, yet better than what smaller ones give: the function is noisy. */
    bool fall_back() {
        if (spare_part_ < 0.5 && spare_part_ < part_) {
            value = spare_value_;
            error = spare_error_;
            return true;
        }
        return false;
    }

    /** Steps this large say nothing of the function at x: they are forgotten, and smaller ones tried. */
    void refute() {
        const int next = doubted_ ? doubt_ : k_ + 2 * refuted_;
        refuted_++;
        if (best_.a > bad_) bad_ = best_.a;
        if (next > opt_->deepest) {
            give_up();
            return;
        }
        start(next);
        run(next);
    }

    /** No step agrees with its witness: the last number if it settled all the same, else no error holds. */
    void give_up() {
        ask = DONE;
        if (fall_back() || sure_) return;
        value = best_.value;
        error = kTrust * max_(best_.trunc + best_.round, missed_);
        const Quotient* q = at_.find(origin_);
        if (!(error <= 1e-3 * (q == NULL ? 0.0 : q->vary))) error = kInf;
    }

    /** Done, unless larger steps could bring the round-off down. */
    void settle() {
        ask = DONE;
        if (fall_back()) return;
        if (anchored_ || opt_->rtol > 0 || top > s_ + 1 || !limited_) return;
        if (error > 64 * EPS * max_(natural_, std::fabs(value))) {
            anchored_ = true;
            anchor_value_ = value;
            anchor_error_ = error;
            climbing_ = true;
            good_ = s_;
            climb(0.0, at_.at(s_).noise);
        }
    }

    /** The larger step to try next: where the truncation should be a thousandth of the function. */
    void climb(double dev, double noise) {
        if (noise <= 16 * EPS * max_(natural_, std::fabs(anchor_value_))) {
            resettle(good_);
            return;
        }
        const double size = noise / (2 * EPS);
        double seen = size > 0 ? max_(dev, noise) / size : 1.0;
        const double grow = 1.0 / ipow(opt_->factor, units_);
        int up = 0;
        while (seen * grow <= 1e-3 && up < 24) {
            seen *= grow;
            up++;
        }
        int j = good_ - up;
        if (j <= bad_) j = good_ - (good_ - bad_) / 2;
        if (j >= good_ || j < -opt_->highest) {
            resettle(good_);
        } else if (at_.find(j) != NULL) {
            climbed(j);
        } else {
            ask = LEVEL;
            level = j;
        }
    }

    void climbed(int j) {
        const Quotient q = at_.at(j);
        const double size = q.noise / (2 * EPS);
        const double dev = std::fabs(q.q - anchor_value_);
        if (!std::isfinite(q.q) || !(dev <= 0.1 * size + kTrust * (anchor_error_ + q.noise))) {
            bad_ = j;
            climb(0.0, at_.at(good_).noise);
        } else if (!(q.noise < 0.5 * at_.at(good_).noise)) {
            resettle(good_);                   // larger steps bring nothing more
        } else {
            good_ = j;
            if (dev > 1e-3 * size) resettle(j);
            else climb(max_(0.0, dev - kTrust * (anchor_error_ + q.noise)), q.noise);
        }
    }

    void resettle(int s) {
        climbing_ = false;
        ask = DONE;
        if (s < s_) {
            start(s);
            run(s);
        }
    }
};

/** A coordinate of a point and where it is moved to. */
typedef std::pair<int, double> Move;

/** Some coordinates moved, in order; none for the point itself. One or two need no allocation. */
class Moves {
public:
    Moves() : size_(0) {}
    Moves(int j, double v) : size_(1) { few_[0] = Move(j, v); }

    std::size_t size() const { return size_; }
    bool empty() const { return size_ == 0; }
    const Move& operator[](std::size_t i) const { return i < 2 ? few_[i] : more_[i - 2]; }

    void push_back(const Move& m) {
        if (size_ < 2) few_[size_] = m;
        else more_.push_back(m);
        size_++;
    }

    void clear() {
        size_ = 0;
        more_.clear();
    }

    bool operator==(const Moves& o) const {
        if (size_ != o.size_) return false;
        for (std::size_t i = 0; i < size_; i++) if ((*this)[i] != o[i]) return false;
        return true;
    }

    struct Hash {
        std::size_t operator()(const Moves& m) const {
            std::size_t h = m.size();
            for (std::size_t i = 0; i < m.size(); i++)
                h = 1000003 * h ^ (std::hash<double>()(m[i].second) + (std::size_t) m[i].first);
            return h;
        }
    };

private:
    std::size_t size_;
    Move few_[2];
    std::vector<Move> more_;
};

/** The outputs at the points known, by what was moved. */
typedef std::unordered_map<Moves, Vector, Moves::Hash> Known;

/** The points a quotient needs: at most three on each side. */
struct Needs {
    Moves at[6];
    std::size_t size;
    Needs() : size(0) {}
    void add(const Moves& m) { at[size++] = m; }
};

/** The user's function behind one face: a batch of points to the outputs of each, or to the error it threw there. */
class Asker {
public:
    virtual ~Asker() {}
    virtual bool whole() const { return false; }
    virtual void many(const Matrix& batch, Matrix& out, std::vector<std::exception_ptr>& failed) const = 0;
};

/** A function of one point, asked point by point. */
class OneByOne : public Asker {
public:
    explicit OneByOne(const VectorFunction& f) : f_(f) {}
    virtual void many(const Matrix& batch, Matrix& out, std::vector<std::exception_ptr>& failed) const {
        for (std::size_t p = 0; p < batch.size(); p++) {
            try {
                out[p] = f_(batch[p]);
            } catch (const std::domain_error&) {
                failed[p] = std::current_exception();
            } catch (const std::range_error&) {
                failed[p] = std::current_exception();
            } catch (const std::overflow_error&) {
                failed[p] = std::current_exception();
            }
        }
    }

private:
    VectorFunction f_;
};

/** A function of a table of points, N x P to M x P, asked for a whole batch at once. */
class Whole : public Asker {
public:
    explicit Whole(const TableFunction& f) : f_(f) {}
    virtual bool whole() const { return true; }
    virtual void many(const Matrix& batch, Matrix& out, std::vector<std::exception_ptr>&) const {
        const std::size_t count = batch.size(), n = batch[0].size();
        Matrix table(n, Vector(count));
        for (std::size_t p = 0; p < count; p++) for (std::size_t j = 0; j < n; j++) table[j][p] = batch[p][j];
        const Matrix y = f_(table);
        for (std::size_t p = 0; p < count; p++) out[p].assign(y.size(), 0.0);
        for (std::size_t i = 0; i < y.size(); i++) {
            if (y[i].size() != count)
                throw std::invalid_argument("a function of a table of " + std::to_string(count)
                                            + " points must return that many columns");
            for (std::size_t p = 0; p < count; p++) out[p][i] = y[i][p];
        }
    }

private:
    TableFunction f_;
};

/**
 * The points the derivatives ask for, each evaluated once, all those of a round together. A point is one of the K points
 * of the table with some coordinates moved. Coordinates found to act on different outputs (or all of them, when each
 * output depends on its own input alone) are moved together: they share evaluations.
 */
class Points {
public:
    const Asker& ask;
    const Matrix points;
    const bool diagonal;
    std::vector<Known> known;
    std::vector<std::vector<int> > together;   // the group each coordinate is moved with (empty: each on its own)
    std::vector<long> spent;

    Points(const Asker& asker, const Matrix& pts, bool diag)
        : ask(asker), points(pts), diagonal(diag), known(pts.size()), together(pts.size()), spent(pts.size(), 0),
          asked_(pts.size()), order_(pts.size()) {}

    void want(std::size_t c, const Moves& m) {
        if (!known[c].count(m) && asked_[c].insert(m).second) order_[c].push_back(m);
    }

    void run() {
        Matrix batch;
        std::vector<std::size_t> column;
        std::vector<std::vector<Moves> > names;
        for (std::size_t c = 0; c < points.size(); c++) {
            if (order_[c].empty()) continue;
            const std::vector<int>& group = together[c];
            const std::size_t from = names.size();
            std::map<std::pair<int, int>, std::size_t> slots;
            std::map<int, int> used;
            for (std::size_t w = 0; w < order_[c].size(); w++) {
                const Moves& m = order_[c][w];
                if (group.empty() || m.size() != 1) {
                    names.push_back(std::vector<Moves>(1, m));
                    continue;
                }
                const std::pair<int, int> key(group[(std::size_t) m[0].first], used[m[0].first]++);
                const std::map<std::pair<int, int>, std::size_t>::const_iterator slot = slots.find(key);
                if (slot == slots.end()) {
                    slots[key] = names.size();
                    names.push_back(std::vector<Moves>(1, m));
                } else {
                    names[slot->second].push_back(m);
                }
            }
            for (std::size_t s = from; s < names.size(); s++) {
                Vector p = points[c];
                for (std::size_t i = 0; i < names[s].size(); i++)
                    for (std::size_t j = 0; j < names[s][i].size(); j++) p[(std::size_t) names[s][i][j].first] = names[s][i][j].second;
                batch.push_back(Vector());
                batch.back().swap(p);
                column.push_back(c);
            }
            spent[c] += (long) (names.size() - from);
            order_[c].clear();
            asked_[c].clear();
        }
        if (batch.empty()) return;
        Matrix ys(batch.size());
        std::vector<std::exception_ptr> failed(batch.size());
        ask.many(batch, ys, failed);
        for (std::size_t p = 0; p < ys.size(); p++) {
            Known& here = known[column[p]];
            if (failed[p]) {                   // not defined there (it must be at the point itself)
                if (names[p][0].empty()) std::rethrow_exception(failed[p]);
                ys[p].assign(here.at(Moves()).size(), kNaN);
            }
            for (std::size_t i = 1; i < names[p].size(); i++) here[names[p][i]] = ys[p];
            here[names[p][0]].swap(ys[p]);
        }
    }

private:
    std::vector<std::unordered_set<Moves, Moves::Hash> > asked_;
    std::vector<std::vector<Moves> > order_;
};

/** The outputs' derivatives of an order (1 or 2) along one input j at one point c. */
class Line {
public:
    int j;
    double x, h;
    int method;
    std::vector<int> outputs;
    std::vector<Seq> seqs;
    Vector steep;

    Line(Points& points, std::size_t c, int j_, const Options& opt, int order)
        : j(j_), x(points.points[c][(std::size_t) j_]), h(opt.step * std::fabs(x)), method(opt.method), points_(&points), c_(c),
          opt_(&opt), order_(order), side_(0), probing_(0) {
        if (h == 0) h = opt.step;
    }

    Moves place(int way, int level, bool witness) const {
        return Moves(j, x + way * h * grid(*opt_, level, witness));
    }

    /** The side it moves to when moved with others. */
    int way() const { return method == CENTRAL ? 1 : method; }

    void request_sides() {
        points_->want(c_, Moves());
        if (method != BACKWARD) points_->want(c_, place(1, probing_, false));
        if (method != FORWARD) points_->want(c_, place(-1, probing_, false));
    }

    /** Central where the function is defined on both sides, at a smaller step if need be, else the side it has. */
    bool decide() {
        if (opt_->method != AUTO) return true;
        if (!defined(Moves())) {
            method = CENTRAL;
            return true;
        }
        const bool p = defined(place(1, probing_, false)), m = defined(place(-1, probing_, false));
        if (p && m) {
            method = CENTRAL;
            return true;
        }
        if (side_ == 0) side_ = p ? FORWARD : (m ? BACKWARD : 0);
        if (probing_ < 3 || (side_ == 0 && probing_ < 20)) {
            probing_++;
            return false;
        }
        method = side_ != 0 ? side_ : CENTRAL;
        if (side_ != 0) probing_ = 0;
        return true;
    }

    void begin(const std::vector<int>& on) {
        outputs = on;
        const double scale = ipow(max_(std::fabs(x), 1.0), order_);
        seqs.clear();
        for (std::size_t n = 0; n < on.size(); n++) {
            const double f0 = out(Moves(), on[n]);
            seqs.push_back(Seq(method == CENTRAL ? 2 : 1, order_, *opt_, std::fabs(f0) / scale, probing_));
            if (!std::isfinite(f0)) seqs.back().ask = Seq::DONE;
        }
        steep.assign(on.size(), 0.0);
    }

    void request() {
        for (std::size_t n = 0; n < seqs.size(); n++) {
            const Seq& s = seqs[n];
            if (s.ask == Seq::DONE) continue;
            const bool witness = s.ask == Seq::WITNESS;
            const Needs all = needs(witness ? s.a : s.level, witness);
            for (std::size_t i = 0; i < all.size; i++) points_->want(c_, all.at[i]);
        }
    }

    /** Tells the extrapolations all that is known; true when they are done. */
    bool advance() {
        bool done = true;
        for (std::size_t n = 0; n < seqs.size(); n++) {
            Seq& s = seqs[n];
            while (s.ask != Seq::DONE) {
                const bool witness = s.ask == Seq::WITNESS;
                const int level = witness ? s.a : s.level;
                const Needs all = needs(level, witness);
                bool missing = false;
                for (std::size_t i = 0; i < all.size; i++) missing = missing || !points_->known[c_].count(all.at[i]);
                if (missing) {
                    done = false;
                    break;
                }
                if (!witness) {
                    s.tell_level(quotient(level, false, n));
                } else if (order_ == 1 && method == CENTRAL) {
                    // one point is enough: the odd and the even part of the table are both held to it
                    const double f0 = out(Moves(), outputs[n]), ft = out(all.at[0], outputs[n]), t = all.at[0][0].second - x;
                    s.tell_witness((ft - f0) / t - s.interpolate(false) - 0.5 * t * s.interpolate(true),
                                   2 * EPS * (std::fabs(ft) + std::fabs(f0)) / t);
                } else {
                    const Quotient q = quotient(level, true, n);
                    s.tell_witness(q.q - s.interpolate(false), q.noise);
                }
            }
        }
        return done;
    }

private:
    Points* points_;
    std::size_t c_;
    const Options* opt_;
    int order_, side_, probing_;

    /** An output at a point. */
    double out(const Moves& m, int i) const {
        const Vector& y = points_->known[c_].at(m);
        return y[(std::size_t) (points_->diagonal ? j : i)];
    }

    bool defined(const Moves& m) const {
        const Vector& y = points_->known[c_].at(m);
        return points_->diagonal ? std::isfinite(y[(std::size_t) j]) : all_finite(y);
    }

    Needs needs(int level, bool witness) const {
        Needs all;
        if (method == CENTRAL) {
            all.add(place(1, level, witness));
            if (!witness || order_ != 1) all.add(place(-1, level, witness));
        } else {
            all.add(place(method, level, witness));
            if (order_ != 1) all.add(place(method, level - 1, witness));
        }
        return all;
    }

    Quotient quotient(int level, bool witness, std::size_t n) {
        const int i = outputs[n];
        const double f0 = out(Moves(), i);
        if (method == CENTRAL) {
            const Moves up = place(1, level, witness), down = place(-1, level, witness);
            const double hp = up[0].second - x, hm = x - down[0].second;
            const double fp = out(up, i), fm = out(down, i);
            const double second = 2 * ((fp - f0) / hp - (f0 - fm) / hm) / (hp + hm);
            const double slope = 0.5 * (std::fabs(fp - f0) / hp + std::fabs(f0 - fm) / hm);
            if (slope > steep[n]) steep[n] = slope;
            const double grain = 2 * EPS * std::fabs(x) * steep[n];
            if (order_ == 1) {
                const double span = hp + hm;
                return Quotient{(fp - fm) / span, 2 * EPS * (std::fabs(fp) + std::fabs(fm)) / span, grain / span, slope, second};
            }
            return Quotient{second,
                            4 * EPS * (std::fabs(fp) / hp + std::fabs(f0) * (1 / hp + 1 / hm) + std::fabs(fm) / hm) / (hp + hm),
                            2 * grain / (hp * hm), 4 * slope / (hp + hm), 0};
        }
        const Moves near = place(method, level, witness);
        const double h1 = near[0].second - x, f1 = out(near, i);
        const double g1 = (f1 - f0) / h1;
        const double n1 = 2 * EPS * (std::fabs(f1) + std::fabs(f0)) / std::fabs(h1);
        const double s1 = 2 * EPS * std::fabs(x) * std::fabs(g1) / std::fabs(h1);
        if (order_ == 1) return Quotient{g1, n1, s1, std::fabs(g1), 0};
        const Moves far = place(method, level - 1, witness);
        const double h2 = far[0].second - x, f2 = out(far, i);
        const double g2 = (f2 - f0) / h2;
        const double n2 = 2 * EPS * (std::fabs(f2) + std::fabs(f0)) / std::fabs(h2);
        return Quotient{2 * (g2 - g1) / (h2 - h1), 2 * (n1 + n2) / std::fabs(h2 - h1), 4 * s1 / std::fabs(h2 - h1),
                        2 * (std::fabs(g1) + std::fabs(g2)) / std::fabs(h2 - h1), 0};
    }
};

inline std::vector<int> count_to(std::size_t n) {
    std::vector<int> out(n);
    for (std::size_t i = 0; i < n; i++) out[i] = (int) i;
    return out;
}

/** What is found at one point. */
class Solved {
public:
    virtual ~Solved() {}
    virtual void request() = 0;
    virtual bool advance() = 0;
    virtual void result(Matrix& value, Matrix& error) const = 0;

protected:
    Solved(Points& points, std::size_t c, const Options& opt, int order) : points_(&points), c_(c), opt_(&opt), order_(order) {
        n_ = points.points[c].size();
        make_lines();
    }
    Points* points_;
    std::size_t c_;
    const Options* opt_;
    int order_;
    std::size_t n_;
    std::vector<Line> lines_;
    std::vector<int> open_;                    // the lines not done

    void make_lines() {
        lines_.clear();
        for (std::size_t j = 0; j < n_; j++)
            if (opt_->mask.empty() || opt_->mask[j]) lines_.push_back(Line(*points_, c_, (int) j, *opt_, order_));
        open_ = count_to(lines_.size());
    }

    const Vector& f0() const { return points_->known[c_].at(Moves()); }

    /** True when every line has decided on which sides of x the function is defined. */
    bool decided() {
        std::vector<int> left;
        for (std::size_t a = 0; a < open_.size(); a++) if (!lines_[(std::size_t) open_[a]].decide()) left.push_back(open_[a]);
        open_ = left;
        return left.empty();
    }

    bool lines_done() {
        std::vector<int> left;
        for (std::size_t a = 0; a < open_.size(); a++) if (!lines_[(std::size_t) open_[a]].advance()) left.push_back(open_[a]);
        open_ = left;
        return left.empty();
    }
};

/**
 * The derivatives of every output along every input at one point (or, when each output depends on its own input alone,
 * the diagonal of an order). The first steps tell which outputs each input acts on; inputs that share none are moved
 * together from then on, and the result is held to the function along a direction that moves them all.
 */
class Slopes : public Solved {
public:
    Slopes(Points& points, std::size_t c, const Options& opt, int order)
        : Solved(points, c, opt, order), explore_(opt.explore && order == 1 && !points.diagonal && lines_.size() > 2) {
        begin();
    }

    virtual void request() {
        points_->want(c_, Moves());
        if (phase_ == SIDES) {
            for (std::size_t a = 0; a < open_.size(); a++) lines_[(std::size_t) open_[a]].request_sides();
        } else if (phase_ == STEPS) {
            for (std::size_t a = 0; a < open_.size(); a++) lines_[(std::size_t) open_[a]].request();
        } else {
            points_->want(c_, up_);
            points_->want(c_, down_);
        }
    }

    virtual bool advance() {
        const Vector f = f0();
        if (phase_ == SIDES) {
            if (!decided()) return false;
            std::vector<std::vector<int> > on(lines_.size(), points_->diagonal ? std::vector<int>(1, 0) : count_to(f.size()));
            if (explore_ && f.size() > 1 && !points_->ask.whole()) pack(f, on);
            for (std::size_t a = 0; a < lines_.size(); a++) lines_[a].begin(on[a]);
            phase_ = STEPS;
            open_ = count_to(lines_.size());
        }
        if (phase_ == STEPS) {
            if (!lines_done()) return false;
            if (!packed_) return true;
            // a small move of every input at once, and the opposite one
            phase_ = AUDIT;
            up_.clear();
            down_.clear();
            for (std::size_t a = 0; a < lines_.size(); a++) {
                const Line& l = lines_[a];
                const double v = l.x + l.h * grid(*opt_, l.seqs.empty() ? 0 : l.seqs[0].top, false) / 1024;
                up_.push_back(Move(l.j, v));
                down_.push_back(Move(l.j, l.x - (v - l.x)));
            }
            return false;
        }
        if (agrees(f)) return true;
        // the inputs are not as independent as their first steps said: again, each on its own
        points_->together[c_].clear();
        points_->known[c_].clear();
        points_->known[c_][Moves()] = f;
        explore_ = false;
        make_lines();
        begin();
        return false;
    }

    virtual void result(Matrix& value, Matrix& error) const {
        const Vector& f = f0();
        value = zeros(f.size(), points_->diagonal ? 1 : n_);
        error = value;
        for (std::size_t a = 0; a < lines_.size(); a++) {
            const Line& l = lines_[a];
            const std::size_t j = (std::size_t) l.j;
            if (points_->diagonal) {
                value[j][0] = l.seqs[0].value;
                error[j][0] = l.seqs[0].error;
                continue;
            }
            // an output no step moved: zero, to its round-off
            if (packed_) for (std::size_t i = 0; i < f.size(); i++) error[i][j] = 2 * EPS * std::fabs(f[i]) / l.h;
            for (std::size_t s = 0; s < l.seqs.size(); s++) {
                value[(std::size_t) l.outputs[s]][j] = l.seqs[s].value;
                error[(std::size_t) l.outputs[s]][j] = l.seqs[s].error;
            }
        }
    }

private:
    enum Phase { SIDES, STEPS, AUDIT };
    bool explore_;
    Phase phase_;
    bool packed_;
    Moves up_, down_;

    void begin() {
        phase_ = SIDES;
        packed_ = false;
        if (points_->diagonal) points_->together[c_].assign(n_, 0);
    }

    /** Inputs acting on no common output put in one group, the first that takes them; on: the outputs each then gives. */
    void pack(const Vector& f, std::vector<std::vector<int> >& on) {
        const Known& known = points_->known[c_];
        std::vector<std::vector<int> > acts(lines_.size());
        std::vector<std::vector<bool> > groups;
        std::vector<int> group(n_, 0);
        for (std::size_t a = 0; a < lines_.size(); a++) {
            const Known::const_iterator yp = known.find(lines_[a].place(1, 0, false)),
                                        ym = known.find(lines_[a].place(-1, 0, false));
            for (std::size_t i = 0; i < f.size(); i++)
                if ((yp != known.end() && yp->second[i] != f[i]) || (ym != known.end() && ym->second[i] != f[i]))
                    acts[a].push_back((int) i);
            std::size_t g = 0;
            while (g < groups.size() && shares(groups[g], acts[a])) g++;
            if (g == groups.size()) groups.push_back(std::vector<bool>(f.size(), false));
            for (std::size_t i = 0; i < acts[a].size(); i++) groups[g][(std::size_t) acts[a][i]] = true;
            group[(std::size_t) lines_[a].j] = (int) g;
        }
        if (groups.size() == lines_.size()) return;
        packed_ = true;
        points_->together[c_] = group;
        on = acts;
    }

    static bool shares(const std::vector<bool>& taken, const std::vector<int>& some) {
        for (std::size_t i = 0; i < some.size(); i++) if (taken[(std::size_t) some[i]]) return true;
        return false;
    }

    bool agrees(const Vector& f) const {
        const Vector &yp = points_->known[c_].at(up_), &ym = points_->known[c_].at(down_);
        Vector seen(f.size(), 0.0), size(f.size(), 0.0);
        for (std::size_t a = 0; a < lines_.size(); a++)
            for (std::size_t s = 0; s < lines_[a].seqs.size(); s++) {
                const double move = lines_[a].seqs[s].value * 2 * (up_[a].second - lines_[a].x);
                seen[(std::size_t) lines_[a].outputs[s]] += move;
                size[(std::size_t) lines_[a].outputs[s]] += std::fabs(move);
            }
        for (std::size_t i = 0; i < f.size(); i++)
            if (std::isfinite(yp[i]) && std::isfinite(ym[i]) && std::isfinite(seen[i]) &&
                std::fabs(yp[i] - ym[i] - seen[i]) > 1e-4 * size[i] + 64 * EPS * (std::fabs(yp[i]) + std::fabs(ym[i])))
                return false;
        return true;
    }
};

/** A mixed second derivative, from the points where two inputs move together and those where each moves alone. */
class Pair {
public:
    Seq seq;

    Pair(Points& points, std::size_t c, const Line& one, const Line& two, const Options& opt)
        : seq(one.method == CENTRAL && two.method == CENTRAL ? 2 : 1, 2, opt,
              std::fabs(points.known[c].at(Moves())[0]) / (max_(std::fabs(one.x), 1.0) * max_(std::fabs(two.x), 1.0)), 0),
          points_(&points), c_(c), one_(&one), two_(&two), f0_(points.known[c].at(Moves())[0]),
          sides_(one.method == CENTRAL && two.method == CENTRAL ? 2 : 1) {}

    void request() {
        const Needs all = needs();
        for (std::size_t i = 0; i < all.size; i++) points_->want(c_, all.at[i]);
    }

    bool advance() {
        const Known& known = points_->known[c_];
        while (seq.ask != Seq::DONE) {
            const Needs all = needs();
            for (std::size_t i = 0; i < all.size; i++) if (!known.count(all.at[i])) return false;
            double q = 0, noise = 0, grain = 0, vary = 0;
            for (std::size_t s = 0; s < all.size; s += 3) {
                const double hh = (all.at[s + 1][0].second - one_->x) * (all.at[s + 2][0].second - two_->x);
                const double fb = known.at(all.at[s])[0], fi = known.at(all.at[s + 1])[0], fj = known.at(all.at[s + 2])[0];
                const double part = (fb - fi - fj + f0_) / hh;
                q += part;
                vary += std::fabs(part);
                noise += 2 * EPS * (std::fabs(fb) + std::fabs(fi) + std::fabs(fj) + std::fabs(f0_)) / std::fabs(hh);
                grain += 4 * EPS * (std::fabs(one_->x) * one_->steep[0] + std::fabs(two_->x) * two_->steep[0]) / std::fabs(hh);
            }
            const int m = sides_;
            if (seq.ask == Seq::WITNESS) seq.tell_witness(q / m - seq.interpolate(false), noise / m);
            else seq.tell_level(Quotient{q / m, noise / m, grain / m, vary / m, 0});
        }
        return true;
    }

private:
    Points* points_;
    std::size_t c_;
    const Line *one_, *two_;
    double f0_;
    int sides_;

    /** What is asked: both moved, the one alone, the other alone, on each side. */
    Needs needs() const {
        const bool witness = seq.ask == Seq::WITNESS;
        const int level = witness ? seq.a : seq.level;
        Needs all;
        for (int s = 0; s < sides_; s++) {
            const Moves mi = one_->place(sides_ == 2 ? 1 - 2 * s : one_->way(), one_->seqs[0].top + level, witness);
            const Moves mj = two_->place(sides_ == 2 ? 1 - 2 * s : two_->way(), two_->seqs[0].top + level, witness);
            Moves both = mi;
            both.push_back(mj[0]);
            all.add(both);
            all.add(mi);
            all.add(mj);
        }
        return all;
    }
};

/**
 * The second derivatives of a function to one number at one point. Each input first, on its own, which gives its scale;
 * then which inputs interact at all: f(A and B moved) - f(A moved) - f(B moved) + f is zero when no input of A interacts
 * with one of B, so halves are tested against halves and only those that do interact are split further. Pairs that
 * interact get their own extrapolation; the others are zero, which one more point, all inputs moved, confirms.
 */
class Curves : public Solved {
public:
    Curves(Points& points, std::size_t c, const Options& opt) : Solved(points, c, opt, 2), phase_(SIDES) {}

    virtual void request() {
        points_->want(c_, Moves());
        if (phase_ == SIDES) {
            for (std::size_t a = 0; a < open_.size(); a++) lines_[(std::size_t) open_[a]].request_sides();
        } else if (phase_ == STEPS) {
            for (std::size_t a = 0; a < open_.size(); a++) lines_[(std::size_t) open_[a]].request();
        } else if (phase_ == TESTS) {
            for (std::size_t t = 0; t < tests_.size(); t++) {
                points_->want(c_, moved(join(tests_[t].first, tests_[t].second), false));
                points_->want(c_, moved(tests_[t].first, false));
                points_->want(c_, moved(tests_[t].second, false));
            }
        } else if (phase_ == AUDIT) {
            for (std::size_t i = 0; i < audit_.size(); i++) points_->want(c_, moved(audit_[i], true));
        } else {
            for (std::size_t p = 0; p < found_.size(); p++) if (!done_[p]) found_[p].request();
        }
    }

    virtual bool advance() {
        if (phase_ == SIDES) {
            if (!decided()) return false;
            if (f0().size() != 1) throw std::invalid_argument("a Hessian needs a function to one number");
            for (std::size_t a = 0; a < lines_.size(); a++) lines_[a].begin(std::vector<int>(1, 0));
            phase_ = STEPS;
            open_ = count_to(lines_.size());
        }
        if (phase_ == STEPS) {
            if (!lines_done()) return false;
            if (opt_->explore) {
                halves(count_to(lines_.size()));
                phase_ = TESTS;
            } else {
                couple(every());
            }
        }
        if (phase_ == TESTS && !explored()) return false;
        if (phase_ == AUDIT) {
            Vector parts;
            for (std::size_t i = 0; i < audit_.size(); i++) {
                const Known::const_iterator y = points_->known[c_].find(moved(audit_[i], true));
                if (y == points_->known[c_].end()) return false;
                parts.push_back(y->second[0]);
            }
            const double total = parts[0];
            parts.erase(parts.begin());
            couple(apart(total, parts) ? coupled_ : every());
        }
        bool all = true;
        for (std::size_t p = 0; p < found_.size(); p++) {
            if (!done_[p]) done_[p] = found_[p].advance();
            all = all && done_[p];
        }
        return all;
    }

    virtual void result(Matrix& value, Matrix& error) const {
        value = zeros(n_, n_);
        error = value;
        const double f = std::fabs(f0()[0]);
        for (std::size_t a = 0; a < lines_.size(); a++) {
            const Line& one = lines_[a];
            const std::size_t i = (std::size_t) one.j;
            value[i][i] = one.seqs[0].value;
            error[i][i] = one.seqs[0].error;
            for (std::size_t b = a + 1; b < lines_.size(); b++) {
                const Line& two = lines_[b];
                const std::size_t j = (std::size_t) two.j;
                const double hh = one.h * grid(*opt_, one.seqs[0].top, false) * two.h * grid(*opt_, two.seqs[0].top, false);
                error[i][j] = error[j][i] = 64 * EPS * f / hh;
            }
        }
        for (std::size_t p = 0; p < found_.size(); p++) {
            const std::size_t i = (std::size_t) lines_[(std::size_t) pairs_[p].first].j,
                              j = (std::size_t) lines_[(std::size_t) pairs_[p].second].j;
            value[i][j] = value[j][i] = found_[p].seq.value;
            error[i][j] = error[j][i] = found_[p].seq.error;
        }
    }

private:
    typedef std::vector<int> Some;
    enum Phase { SIDES, STEPS, TESTS, AUDIT, PAIRS };
    Phase phase_;
    std::vector<std::pair<Some, Some> > tests_;
    std::vector<std::pair<int, int> > coupled_, pairs_;
    std::vector<Pair> found_;
    std::vector<bool> done_;
    std::vector<Some> audit_;

    static Some join(const Some& one, const Some& two) {
        Some out = one;
        out.insert(out.end(), two.begin(), two.end());
        return out;
    }

    /** Some of the inputs moved together, each by its own scale. */
    Moves moved(Some some, bool witness) const {
        std::sort(some.begin(), some.end());
        Moves m;
        for (std::size_t i = 0; i < some.size(); i++) {
            const Line& l = lines_[(std::size_t) some[i]];
            m.push_back(l.place(l.way(), l.seqs[0].top, witness)[0]);
        }
        return m;
    }

    /** True when f moved by all the parts at once is the sum of what each does, to round-off. */
    bool apart(double total, const Vector& parts) const {
        const double f = f0()[0];
        double rest = total - f, size = std::fabs(total) + std::fabs(f);
        for (std::size_t i = 0; i < parts.size(); i++) {
            rest -= parts[i] - f;
            size += std::fabs(parts[i]) + std::fabs(f);
        }
        return std::fabs(rest) <= 16 * EPS * size;
    }

    void halves(const Some& some) {
        if (some.size() > 1) {
            const std::pair<Some, Some> t = split(some);
            tests_.push_back(t);
            halves(t.first);
            halves(t.second);
        }
    }

    static std::pair<Some, Some> split(const Some& some) {
        const std::ptrdiff_t h = (std::ptrdiff_t) (some.size() / 2);
        return std::make_pair(Some(some.begin(), some.begin() + h), Some(some.begin() + h, some.end()));
    }

    std::vector<std::pair<int, int> > every() const {
        std::vector<std::pair<int, int> > out;
        for (int a = 0; a < (int) lines_.size(); a++)
            for (int b = a + 1; b < (int) lines_.size(); b++) out.push_back(std::make_pair(a, b));
        return out;
    }

    /** The tests whose points are known, the halves that interact split; true when none is left. */
    bool explored() {
        const Known& known = points_->known[c_];
        for (;;) {
            std::vector<std::pair<Some, Some> > later, now;
            for (std::size_t t = 0; t < tests_.size(); t++) {
                const Some &one = tests_[t].first, &two = tests_[t].second;
                const Known::const_iterator both = known.find(moved(join(one, two), false)),
                                            f1 = known.find(moved(one, false)), f2 = known.find(moved(two, false));
                if (both == known.end() || f1 == known.end() || f2 == known.end()) {
                    later.push_back(tests_[t]);
                } else if (!apart(both->second[0], Vector{f1->second[0], f2->second[0]})) {
                    if (one.size() == 1 && two.size() == 1) {
                        coupled_.push_back(std::make_pair(one[0], two[0]));
                    } else if (one.size() >= two.size()) {
                        const std::pair<Some, Some> h = split(one);
                        now.push_back(std::make_pair(h.first, two));
                        now.push_back(std::make_pair(h.second, two));
                    } else {
                        const std::pair<Some, Some> h = split(two);
                        now.push_back(std::make_pair(one, h.first));
                        now.push_back(std::make_pair(one, h.second));
                    }
                }
            }
            tests_ = later;
            tests_.insert(tests_.end(), now.begin(), now.end());
            if (now.empty()) break;
        }
        if (!tests_.empty()) return false;
        // inputs that interact, directly or through others, go together
        std::sort(coupled_.begin(), coupled_.end());
        Some family = count_to(lines_.size());
        for (std::size_t p = 0; p < coupled_.size(); p++) {
            const int fa = family[(std::size_t) coupled_[p].first], fb = family[(std::size_t) coupled_[p].second];
            const int low = fa < fb ? fa : fb, high = fa < fb ? fb : fa;
            for (std::size_t a = 0; a < family.size(); a++) if (family[a] == high) family[a] = low;
        }
        std::vector<Some> families;
        for (int f = 0; f < (int) family.size(); f++) {
            Some some;
            for (std::size_t a = 0; a < family.size(); a++) if (family[a] == f) some.push_back((int) a);
            if (!some.empty()) families.push_back(some);
        }
        if (families.size() > 1) {
            audit_.assign(1, count_to(family.size()));
            audit_.insert(audit_.end(), families.begin(), families.end());
            phase_ = AUDIT;
        } else {
            couple(coupled_);
        }
        return true;
    }

    void couple(const std::vector<std::pair<int, int> >& some) {
        pairs_ = some;
        for (std::size_t p = 0; p < some.size(); p++)
            found_.push_back(Pair(*points_, c_, lines_[(std::size_t) some[p].first], lines_[(std::size_t) some[p].second], *opt_));
        done_.assign(some.size(), false);
        phase_ = PAIRS;
    }
};

/** What was found at a point: the derivatives with their errors, the function there, and its evaluations. */
struct Found { Matrix value, error; Vector y; long calls; };

/** Every point's derivatives; points has one row per point. */
inline std::vector<Found> solve(const Asker& ask, const Matrix& points, const Options& given, int order) {
    Options opt = given;
    opt.check();
    for (std::size_t c = 0; c < points.size(); c++)
        if (!opt.mask.empty() && opt.mask.size() != points[c].size())
            throw std::invalid_argument("the mask must have one entry per input");
    std::vector<Found> out;
    for (std::size_t first = 0; first < points.size(); first += kChunk) {
        const std::size_t last = first + kChunk < points.size() ? first + kChunk : points.size();
        Points pool(ask, Matrix(points.begin() + (std::ptrdiff_t) first, points.begin() + (std::ptrdiff_t) last), opt.diagonal);
        std::vector<std::unique_ptr<Solved> > tasks;
        for (std::size_t c = 0; c < pool.points.size(); c++) {
            if (order == 2 && !opt.diagonal) tasks.push_back(std::unique_ptr<Solved>(new Curves(pool, c, opt)));
            else tasks.push_back(std::unique_ptr<Solved>(new Slopes(pool, c, opt, order)));
        }
        std::vector<int> active = count_to(tasks.size());
        while (!active.empty()) {
            for (std::size_t a = 0; a < active.size(); a++) tasks[(std::size_t) active[a]]->request();
            pool.run();
            if (opt.diagonal)
                for (std::size_t c = 0; c < pool.points.size(); c++)
                    if (pool.known[c].at(Moves()).size() != pool.points[c].size())
                        throw std::invalid_argument("a diagonal derivative needs as many outputs as inputs");
            std::vector<int> left;
            for (std::size_t a = 0; a < active.size(); a++) if (!tasks[(std::size_t) active[a]]->advance()) left.push_back(active[a]);
            active = left;
        }
        for (std::size_t c = 0; c < tasks.size(); c++) {
            Found f;
            tasks[c]->result(f.value, f.error);
            f.y = pool.known[c].at(Moves());
            f.calls = pool.spent[c];
            out.push_back(f);
        }
    }
    return out;
}

/** The K points of an N x K table, each a vector of N numbers. */
inline Matrix columns(const Matrix& xs) {
    const std::size_t n = xs.size(), k = n == 0 ? 0 : xs[0].size();
    for (std::size_t r = 1; r < n; r++)
        if (xs[r].size() != k) throw std::invalid_argument("the rows of a table must have the same length: N rows of K numbers");
    Matrix out(k, Vector(n));
    for (std::size_t c = 0; c < k; c++) for (std::size_t r = 0; r < n; r++) out[c][r] = xs[r][c];
    return out;
}

inline VectorFunction one_output(const std::function<double(const Vector&)>& f) {
    return [f](const Vector& v) -> Vector { return Vector(1, f(v)); };
}

inline TableFunction one_row(const std::function<Vector(const Matrix&)>& f) {
    return [f](const Matrix& t) -> Matrix { return Matrix(1, f(t)); };
}

/** The options of a Hessian, whose function gives one number: never a diagonal. */
inline Options whole(const Options& given) {
    Options o = given;
    o.diagonal = false;
    return o;
}

inline std::vector<DerivativeMatrix> matrices(const std::vector<Found>& found) {
    std::vector<DerivativeMatrix> out;
    for (std::size_t i = 0; i < found.size(); i++) out.push_back(DerivativeMatrix{found[i].value, found[i].error, found[i].calls});
    return out;
}

/** The derivatives of the one output of each point. */
inline std::vector<DerivativeVector> vectors(const std::vector<Found>& found) {
    std::vector<DerivativeVector> out;
    for (std::size_t i = 0; i < found.size(); i++) out.push_back(DerivativeVector{found[i].value[0], found[i].error[0], found[i].calls});
    return out;
}

/** value[i][j] = df_i/dx_j, its error, and the calls. */
inline void derivative_matrix(const VectorFunction& f, const Vector& x, const Options& opt, Matrix& value, Matrix& error,
                              long& calls) {
    const Found r = solve(OneByOne(f), Matrix(1, x), opt, 1)[0];
    value = r.value;
    error = r.error;
    calls = r.calls;
}

inline void hessian(const std::function<double(const Vector&)>& f, const Vector& x, const Options& opt, Matrix& value,
                    Matrix& error, long& calls) {
    const Found r = solve(OneByOne(one_output(f)), Matrix(1, x), whole(opt), 2)[0];
    value = r.value;
    error = r.error;
    calls = r.calls;
}

/** J C J^T, a zero of C keeping a NaN of J out. */
inline Matrix carry(const Matrix& j, const Matrix& c) {
    const std::size_t m = j.size(), n = c.size();
    Matrix out = zeros(m, m);
    for (std::size_t a = 0; a < m; a++)
        for (std::size_t b = a; b < m; b++) {
            double s = 0;
            for (std::size_t p = 0; p < n; p++)
                for (std::size_t q = 0; q < n; q++) {
                    if (c[p][q] == 0) continue;
                    s += j[a][p] * c[p][q] * j[b][q];
                }
            out[a][b] = s;
            out[b][a] = s;
        }
    return out;
}

inline Matrix diag_matrix(const Matrix& value, std::size_t n) {
    Matrix jm = zeros(value.size(), n);
    for (std::size_t i = 0; i < value.size(); i++) jm[i][i] = value[i][0];
    return jm;
}

inline void check_square(const Matrix& c, std::size_t n) {
    bool ok = c.size() == n;
    for (std::size_t i = 0; ok && i < c.size(); i++) ok = c[i].size() == n;
    if (!ok)
        throw std::invalid_argument("the covariance must be " + std::to_string(n) + " x " + std::to_string(n)
                                    + " (cov_from_corr makes it from errors)");
}

inline Matrix factor(const Matrix& cov) {
    Matrix l = cholesky(cov);
    if (!l.empty() || cov.empty()) return l;
    double top = 0;
    for (std::size_t i = 0; i < cov.size(); i++) top = max_(top, std::fabs(cov[i][i]));
    double jitter = top > 0 ? top * 1e-14 : 1e-300;
    for (int t = 0; t < 20 && l.empty(); t++) {
        Matrix c = cov;
        for (std::size_t i = 0; i < c.size(); i++) c[i][i] += jitter;
        l = cholesky(c);
        jitter *= 10;
    }
    if (l.empty()) throw std::invalid_argument("the covariance is not positive semi-definite");
    return l;
}

}  // namespace detail

/** The derivative of f at x and its error. */
inline Derivative derivative(const std::function<double(double)>& f, double x, const Options& opt = Options()) {
    Matrix value, error;
    long calls = 0;
    detail::derivative_matrix([&f](const Vector& v) { return Vector(1, f(v[0])); }, Vector(1, x), opt, value, error, calls);
    return Derivative{value[0][0], error[0][0], calls};
}

/** The derivatives df_i/dx of a function of one variable to a vector, and their errors. */
inline DerivativeVector derivative(const std::function<Vector(double)>& f, double x, const Options& opt = Options()) {
    Matrix value, error;
    long calls = 0;
    detail::derivative_matrix([&f](const Vector& v) { return f(v[0]); }, Vector(1, x), opt, value, error, calls);
    DerivativeVector r{Vector(value.size()), Vector(value.size()), calls};
    for (std::size_t i = 0; i < value.size(); i++) {
        r.value[i] = value[i][0];
        r.error[i] = error[i][0];
    }
    return r;
}

/** The derivatives df/dx_j of a function of a vector to one number (its gradient), and their errors. */
inline DerivativeVector derivative(const std::function<double(const Vector&)>& f, const Vector& x, const Options& opt = Options()) {
    Matrix value, error;
    long calls = 0;
    detail::derivative_matrix([&f](const Vector& v) { return Vector(1, f(v)); }, x, opt, value, error, calls);
    if (opt.diagonal) {
        DerivativeVector r{Vector(value.size()), Vector(value.size()), calls};
        for (std::size_t i = 0; i < value.size(); i++) {
            r.value[i] = value[i][0];
            r.error[i] = error[i][0];
        }
        return r;
    }
    return DerivativeVector{value[0], error[0], calls};
}

/** The matrix value[i][j] = df_i/dx_j and its errors (with opt.diagonal, the n x 1 column of the df_i/dx_i). */
inline DerivativeMatrix derivative(const std::function<Vector(const Vector&)>& f, const Vector& x, const Options& opt = Options()) {
    Matrix value, error;
    long calls = 0;
    detail::derivative_matrix(f, x, opt, value, error, calls);
    return DerivativeMatrix{value, error, calls};
}

/** The derivative matrix at each of the K points of xs, an N x K table (N rows of K numbers). */
inline std::vector<DerivativeMatrix> derivative(const std::function<Vector(const Vector&)>& f, const Matrix& xs,
                                                const Options& opt = Options()) {
    return detail::matrices(detail::solve(detail::OneByOne(f), detail::columns(xs), opt, 1));
}

/** The derivatives df/dx_j, a function to one number, at each of the K points of xs, an N x K table. */
inline std::vector<DerivativeVector> derivative(const std::function<double(const Vector&)>& f, const Matrix& xs,
                                                const Options& opt = Options()) {
    return detail::vectors(detail::solve(detail::OneByOne(detail::one_output(f)), detail::columns(xs), opt, 1));
}

/** The same for a function that takes tables: it receives N x P numbers, P points at once, and returns M x P. It is called
 * a few times, whatever K. */
inline std::vector<DerivativeMatrix> derivative(const std::function<Matrix(const Matrix&)>& f, const Matrix& xs,
                                                const Options& opt = Options()) {
    return detail::matrices(detail::solve(detail::Whole(f), detail::columns(xs), opt, 1));
}

/** The same for a function of tables that gives one number per point: N x P numbers to P numbers. */
inline std::vector<DerivativeVector> derivative(const std::function<Vector(const Matrix&)>& f, const Matrix& xs,
                                                const Options& opt = Options()) {
    return detail::vectors(detail::solve(detail::Whole(detail::one_row(f)), detail::columns(xs), opt, 1));
}

/** The derivative matrix at each of the K points of xs, an N x K table: what derivative gives of it. */
inline std::vector<DerivativeMatrix> derivative_each(const std::function<Vector(const Vector&)>& f, const Matrix& xs,
                                                      const Options& opt = Options()) {
    return derivative(f, xs, opt);
}

/** The gradient of a function to one number, and its errors. */
inline DerivativeVector gradient(const std::function<double(const Vector&)>& f, const Vector& x, const Options& opt = Options()) {
    Matrix value, error;
    long calls = 0;
    detail::derivative_matrix([&f](const Vector& v) { return Vector(1, f(v)); }, x, opt, value, error, calls);
    return DerivativeVector{value[0], error[0], calls};
}

/** The gradient at each of the K points of xs, an N x K table. */
inline std::vector<DerivativeVector> gradient(const std::function<double(const Vector&)>& f, const Matrix& xs,
                                              const Options& opt = Options()) {
    return derivative(f, xs, opt);
}

/** The gradient at each point of a table, of a function that takes tables: N x P numbers to P numbers. */
inline std::vector<DerivativeVector> gradient(const std::function<Vector(const Matrix&)>& f, const Matrix& xs,
                                              const Options& opt = Options()) {
    return derivative(f, xs, opt);
}

/** The gradient at each of the K points of xs, an N x K table: what gradient gives of it. */
inline std::vector<DerivativeVector> gradient_each(const std::function<double(const Vector&)>& f, const Matrix& xs,
                                                   const Options& opt = Options()) {
    return derivative(f, xs, opt);
}

/** The Hessian matrix H[i][j] = d2f/dx_i dx_j of a function to one number, with its errors. It is found as first
 * derivatives are: at the function's own scale, checked, central or one-sided. Which inputs interact is found first, with
 * few evaluations: only those get a mixed derivative. */
inline DerivativeMatrix hessian(const std::function<double(const Vector&)>& f, const Vector& x, const Options& opt = Options()) {
    Matrix value, error;
    long calls = 0;
    detail::hessian(f, x, opt, value, error, calls);
    return DerivativeMatrix{value, error, calls};
}

/** The Hessian at each of the K points of xs, an N x K table. */
inline std::vector<DerivativeMatrix> hessian(const std::function<double(const Vector&)>& f, const Matrix& xs,
                                             const Options& opt = Options()) {
    return detail::matrices(detail::solve(detail::OneByOne(detail::one_output(f)), detail::columns(xs), detail::whole(opt), 2));
}

/** The Hessian at each point of a table, of a function that takes tables: N x P numbers to P numbers. It is called a few
 * times, whatever K. */
inline std::vector<DerivativeMatrix> hessian(const std::function<Vector(const Matrix&)>& f, const Matrix& xs,
                                             const Options& opt = Options()) {
    return detail::matrices(detail::solve(detail::Whole(detail::one_row(f)), detail::columns(xs), detail::whole(opt), 2));
}

/** The Hessian at each of the K points of xs, an N x K table: what hessian gives of it. */
inline std::vector<DerivativeMatrix> hessian_each(const std::function<double(const Vector&)>& f, const Matrix& xs,
                                                  const Options& opt = Options()) {
    return hessian(f, xs, opt);
}

/** The second derivative of every f_i along its own x_i, f working element by element, in one sweep. */
inline DerivativeVector second_derivatives(const std::function<Vector(const Vector&)>& f, const Vector& x,
                                           const Options& opt = Options()) {
    Options o = opt;
    o.diagonal = true;
    const detail::Found r = detail::solve(detail::OneByOne(f), Matrix(1, x), o, 2)[0];
    DerivativeVector out{Vector(x.size()), Vector(x.size()), r.calls};
    for (std::size_t i = 0; i < x.size(); i++) {
        out.value[i] = r.value[i][0];
        out.error[i] = r.error[i][0];
    }
    return out;
}

/** The second derivative of a function of one variable, with its error. */
inline Derivative hessian(const std::function<double(double)>& f, double x, const Options& opt = Options()) {
    Matrix value, error;
    long calls = 0;
    detail::hessian([&f](const Vector& v) { return f(v[0]); }, Vector(1, x), opt, value, error, calls);
    return Derivative{value[0][0], error[0][0], calls};
}

/** The second derivative of a function of one number, with its error, as hessian finds it. */
inline Derivative second_derivative(const std::function<double(double)>& f, double x, const Options& opt = Options()) {
    return hessian(f, x, opt);
}

/** First order: y = f(x) and cov(y) = J cov(x) J^T, J the matrix of derivatives computed numerically. */
inline Propagated propagate(const std::function<Vector(const Vector&)>& f, const Vector& x, const Matrix& cov,
                            const Options& opt = Options()) {
    detail::check_square(cov, x.size());
    const detail::Found r = detail::solve(detail::OneByOne(f), Matrix(1, x), opt, 1)[0];
    const Matrix jm = opt.diagonal ? detail::diag_matrix(r.value, x.size()) : r.value;
    return Propagated{r.y, detail::carry(jm, cov)};
}

/**
 * First order at each of the K points of xs, an N x K table, with one covariance for all or one for each
 * (cov_from_corr_each makes them from a table of errors).
 */
inline std::vector<Propagated> propagate_each(const std::function<Vector(const Vector&)>& f, const Matrix& xs,
                                              const std::vector<Matrix>& covs, const Options& opt = Options()) {
    const Matrix points = detail::columns(xs);
    if (covs.size() != 1 && covs.size() != points.size())
        throw std::invalid_argument(std::to_string(covs.size()) + " covariances for " + std::to_string(points.size()) + " points");
    for (std::size_t k = 0; k < covs.size(); k++) detail::check_square(covs[k], xs.size());
    const std::vector<detail::Found> found = detail::solve(detail::OneByOne(f), points, opt, 1);
    std::vector<Propagated> out;
    for (std::size_t k = 0; k < found.size(); k++) {
        const Matrix jm = opt.diagonal ? detail::diag_matrix(found[k].value, xs.size()) : found[k].value;
        out.push_back(Propagated{found[k].y, detail::carry(jm, covs[covs.size() == 1 ? 0 : k])});
    }
    return out;
}

/** First order at each of the K points of xs, an N x K table, cov being the covariance of each. */
inline std::vector<Propagated> propagate_each(const std::function<Vector(const Vector&)>& f, const Matrix& xs, const Matrix& cov,
                                              const Options& opt = Options()) {
    return propagate_each(f, xs, std::vector<Matrix>(1, cov), opt);
}

/** First order, for a function to one number: y and its variance. */
inline ScalarPropagated propagate(const std::function<double(const Vector&)>& f, const Vector& x, const Matrix& cov,
                                  const Options& opt = Options()) {
    const Propagated p = propagate(detail::VectorFunction([&f](const Vector& v) { return Vector(1, f(v)); }), x, cov, opt);
    return ScalarPropagated{p.y[0], p.cov[0][0]};
}

/** First order, for a function of one variable to one number: y and its variance. */
inline ScalarPropagated propagate(const std::function<double(double)>& f, double x, double variance, const Options& opt = Options()) {
    const Propagated p = propagate(detail::VectorFunction([&f](const Vector& v) { return Vector(1, f(v[0])); }), Vector(1, x),
                                   Matrix(1, Vector(1, variance)), opt);
    return ScalarPropagated{p.y[0], p.cov[0][0]};
}

/** Second order, for normal inputs: the mean of f moves by tr(H_a C)/2 and the covariance gains tr(H_a C H_b C)/2. */
inline Propagated propagate_second_order(const std::function<Vector(const Vector&)>& f, const Vector& x, const Matrix& cov,
                                         const Options& opt = Options()) {
    const std::size_t n = x.size();
    detail::check_square(cov, n);
    const Vector y = f(x);
    Matrix value, error;
    long calls = 0;
    detail::derivative_matrix(f, x, opt, value, error, calls);
    const Matrix jm = opt.diagonal ? detail::diag_matrix(value, n) : value;
    const Matrix first = detail::carry(jm, cov);
    const std::size_t m = y.size();
    Vector y2 = y;
    std::vector<Matrix> hc;
    for (std::size_t a = 0; a < m; a++) {
        Matrix h, he;
        long hcalls = 0;
        detail::hessian([&f, a](const Vector& v) { return f(v)[a]; }, x, opt, h, he, hcalls);
        const Matrix hca = detail::matmul(h, cov);
        hc.push_back(hca);
        double tr = 0;
        for (std::size_t i = 0; i < n; i++) tr += hca[i][i];
        y2[a] += 0.5 * tr;
    }
    Matrix cc = first;
    for (std::size_t a = 0; a < m; a++)
        for (std::size_t b = a; b < m; b++) {
            double tr = 0;
            for (std::size_t i = 0; i < n; i++)
                for (std::size_t k = 0; k < n; k++) tr += hc[a][i][k] * hc[b][k][i];
            cc[a][b] += 0.5 * tr;
            cc[b][a] = cc[a][b];
        }
    return Propagated{y2, cc};
}

/** Second order, for a function to one number. */
inline ScalarPropagated propagate_second_order(const std::function<double(const Vector&)>& f, const Vector& x,
                                               const Matrix& cov, const Options& opt = Options()) {
    const Propagated p = propagate_second_order(detail::VectorFunction([&f](const Vector& v) { return Vector(1, f(v)); }), x,
                                                cov, opt);
    return ScalarPropagated{p.y[0], p.cov[0][0]};
}

/** Second order, for a function of one variable to one number. */
inline ScalarPropagated propagate_second_order(const std::function<double(double)>& f, double x, double variance,
                                               const Options& opt = Options()) {
    const Propagated p = propagate_second_order(detail::VectorFunction([&f](const Vector& v) { return Vector(1, f(v[0])); }),
                                                Vector(1, x), Matrix(1, Vector(1, variance)), opt);
    return ScalarPropagated{p.y[0], p.cov[0][0]};
}

/** By sampling: x drawn n times from the normal distribution of mean x and covariance cov (seeded); the mean,
 * covariance and quantiles [15.87 %, 50 %, 84.13 %] of each output. */
inline MonteCarlo propagate_mc(const std::function<Vector(const Vector&)>& f, const Vector& x, const Matrix& cov,
                               long n = 100000, std::uint64_t seed = 1) {
    if (n < 2) throw std::invalid_argument("at least 2 samples");
    const std::size_t d = x.size();
    detail::check_square(cov, d);
    const Matrix l = detail::factor(cov);
    Rng rng(seed);
    Matrix ys;
    for (long s = 0; s < n; s++) {
        Vector z(d);
        for (std::size_t i = 0; i < d; i++) z[i] = rng.normal();
        Vector xs = x;
        for (std::size_t i = 0; i < d; i++) {
            double v = 0;
            for (std::size_t k = 0; k <= i; k++) v += l[i][k] * z[k];
            xs[i] += v;
        }
        const Vector y = f(xs);
        if (s == 0) ys = detail::zeros(y.size(), (std::size_t) n);
        for (std::size_t a = 0; a < y.size(); a++) ys[a][s] = y[a];
    }
    const std::size_t m = ys.size();
    Vector mean(m, 0.0);
    for (std::size_t a = 0; a < m; a++) {
        double s = 0;
        for (long k = 0; k < n; k++) s += ys[a][k];
        mean[a] = s / n;
    }
    Matrix c = detail::zeros(m, m);
    for (std::size_t a = 0; a < m; a++)
        for (std::size_t b = a; b < m; b++) {
            double s = 0;
            for (long k = 0; k < n; k++) s += (ys[a][k] - mean[a]) * (ys[b][k] - mean[b]);
            c[a][b] = s / (n - 1);
            c[b][a] = c[a][b];
        }
    Matrix q = detail::zeros(m, 3);
    for (std::size_t a = 0; a < m; a++) {
        const Vector srt = detail::sorted(ys[a]);
        q[a][0] = quantile_sorted(srt, 0.15865525393145707);
        q[a][1] = quantile_sorted(srt, 0.5);
        q[a][2] = quantile_sorted(srt, 0.8413447460685429);
    }
    return MonteCarlo{mean, c, q, n};
}

// ====================================================================================================================
// Descriptive statistics
// ====================================================================================================================

namespace detail {

inline void check(const Vector& x, const Vector& w) {
    if (x.empty()) throw std::invalid_argument("no values");
    if (!w.empty() && w.size() != x.size()) throw std::invalid_argument("one weight per value");
}

inline double wmean(const Vector& x, const Vector& w) {
    double sw = 0, swx = 0;
    for (std::size_t i = 0; i < x.size(); i++) {
        sw += w[i];
        swx += w[i] * x[i];
    }
    return swx / sw;
}

inline double moment(const Vector& x, const Vector& w, double m, int k) {
    double sw = 0, s = 0;
    for (std::size_t i = 0; i < x.size(); i++) {
        const double d = x[i] - m;
        double p = 1;
        for (int j = 0; j < k; j++) p *= d;
        sw += w[i];
        s += w[i] * p;
    }
    return s / sw;
}

inline Vector weights_or_ones(const Vector& x, const Vector& w) { return w.empty() ? Vector(x.size(), 1.0) : w; }

}  // namespace detail

/** The effective number of entries of weights: (sum w)^2 / sum w^2. */
inline double n_eff(const Vector& w) {
    double s = 0, s2 = 0;
    for (std::size_t i = 0; i < w.size(); i++) {
        s += w[i];
        s2 += w[i] * w[i];
    }
    return s2 > 0 ? s * s / s2 : 0.0;
}

/** The mean and its error (the standard deviation over the root of the effective entries). */
inline Value mean(const Vector& x, const Vector& w = Vector()) {
    using namespace detail;
    check(x, w);
    const Vector ww = weights_or_ones(x, w);
    const double ne = n_eff(ww);
    const double m = wmean(x, ww);
    const double var = moment(x, ww, m, 2) * (ne > 1 ? ne / (ne - 1) : kNaN);
    return Value{m, std::sqrt(var / ne)};
}

/** The unbiased variance and its error (from the fourth moment, for any distribution). */
inline Value variance(const Vector& x, const Vector& w = Vector()) {
    using namespace detail;
    check(x, w);
    const Vector ww = weights_or_ones(x, w);
    const double ne = n_eff(ww);
    const double m = wmean(x, ww);
    const double m2 = moment(x, ww, m, 2);
    const double m4 = moment(x, ww, m, 4);
    if (!(ne > 1)) return Value{kNaN, kNaN};
    const double var = m2 * ne / (ne - 1);
    double v2 = m4 / ne - var * var * (ne - 3) / (ne * (ne - 1));
    if (!(v2 > 0)) v2 = 2 * var * var / (ne - 1);
    return Value{var, std::sqrt(v2)};
}

/** The standard deviation and its error. */
inline Value std(const Vector& x, const Vector& w = Vector()) {
    const Value v = variance(x, w);
    const double s = std::sqrt(v.value);
    return Value{s, s > 0 ? v.error / (2 * s) : 0.0};
}

/** The root mean square sqrt(sum w x^2 / sum w) and its error. */
inline Value rms(const Vector& x, const Vector& w = Vector()) {
    using namespace detail;
    check(x, w);
    const Vector ww = weights_or_ones(x, w);
    const double ne = n_eff(ww);
    Vector x2(x.size());
    for (std::size_t i = 0; i < x.size(); i++) x2[i] = x[i] * x[i];
    const double m2 = wmean(x2, ww);
    const double r = std::sqrt(m2);
    const double v = moment(x2, ww, m2, 2) * (ne > 1 ? ne / (ne - 1) : kNaN);
    return Value{r, r > 0 ? std::sqrt(v / ne) / (2 * r) : 0.0};
}

/** The skewness, corrected for the sample's size, and its standard error. */
inline Value skewness(const Vector& x, const Vector& w = Vector()) {
    using namespace detail;
    check(x, w);
    const Vector ww = weights_or_ones(x, w);
    const double n = n_eff(ww);
    const double m = wmean(x, ww);
    const double m2 = moment(x, ww, m, 2);
    const double m3 = moment(x, ww, m, 3);
    const double g1 = m3 / std::pow(m2, 1.5);
    const double value = n > 2 ? g1 * std::sqrt(n * (n - 1)) / (n - 2) : kNaN;
    const double se = n > 2 ? std::sqrt(6 * n * (n - 1) / ((n - 2) * (n + 1) * (n + 3))) : kNaN;
    return Value{value, se};
}

/** The excess kurtosis, corrected for the sample's size, and its standard error. */
inline Value kurtosis(const Vector& x, const Vector& w = Vector()) {
    using namespace detail;
    check(x, w);
    const Vector ww = weights_or_ones(x, w);
    const double n = n_eff(ww);
    const double m = wmean(x, ww);
    const double m2 = moment(x, ww, m, 2);
    const double m4 = moment(x, ww, m, 4);
    const double g2 = m4 / (m2 * m2) - 3;
    const double value = n > 3 ? ((n + 1) * g2 + 6) * (n - 1) / ((n - 2) * (n - 3)) : kNaN;
    const double ses = n > 2 ? std::sqrt(6 * n * (n - 1) / ((n - 2) * (n + 1) * (n + 3))) : kNaN;
    const double se = n > 3 ? 2 * ses * std::sqrt((n * n - 1) / ((n - 3) * (n + 5))) : kNaN;
    return Value{value, se};
}

/** The q-quantile of sorted values, interpolated between order statistics (h = (n - 1) q). */
inline double quantile_sorted(const Vector& s, double q) {
    using namespace detail;
    const std::size_t n = s.size();
    if (n == 0) return kNaN;
    if (n == 1) return s[0];
    const double h = (n - 1) * min_(1.0, max_(0.0, q));
    if (std::isnan(h)) return kNaN;
    const std::size_t lo = (std::size_t) std::floor(h);
    if (lo + 1 >= n) return s[n - 1];
    return s[lo] + (h - lo) * (s[lo + 1] - s[lo]);
}

/** The q-quantile; with weights, the weighted distribution interpolated at the middle of each weight. */
inline double quantile(const Vector& x, double q, const Vector& w = Vector()) {
    using namespace detail;
    check(x, w);
    if (w.empty()) return quantile_sorted(sorted(x), q);
    const std::vector<std::size_t> idx = order(x);
    const double total = sum(w);
    double c = 0, prev_p = kNaN, prev_x = kNaN;
    for (std::size_t k = 0; k < idx.size(); k++) {
        const std::size_t i = idx[k];
        const double p = (c + 0.5 * w[i]) / total;
        c += w[i];
        if (p >= q) {
            if (std::isnan(prev_p)) return x[i];
            return prev_x + (q - prev_p) / (p - prev_p) * (x[i] - prev_x);
        }
        prev_p = p;
        prev_x = x[i];
    }
    return prev_x;
}

/** The median and its error (sqrt(pi/2) sigma / sqrt(n), the median's spread for a normal sample). */
inline Value median(const Vector& x, const Vector& w = Vector()) {
    const double m = quantile(x, 0.5, w);
    const Value s = std(x, w);
    const double ne = w.empty() ? (double) x.size() : n_eff(w);
    return Value{m, 1.2533141373155003 * s.value / std::sqrt(ne)};
}

/** A distribution-free interval of the q-quantile: two order statistics that hold it with probability cl. */
inline Interval quantile_interval(const Vector& x, double q = 0.5, double cl = ONE_SIGMA) {
    using namespace detail;
    const Vector s = sorted(x);
    const long n = (long) s.size();
    const double a = 0.5 * (1 - cl);
    long guess = (long) std::floor(n * q - norm_isf(a) * std::sqrt(n * q * (1 - q)));
    long l = lmax(1, lmin(n, guess));
    while (l > 1 && binom_cdf(l - 1, n, q) > a) l -= 1;
    while (l < n && binom_cdf(l, n, q) <= a) l += 1;
    guess = (long) std::ceil(n * q + norm_isf(a) * std::sqrt(n * q * (1 - q)));
    long u = lmax(1, lmin(n, guess));
    while (u < n && binom_cdf(u - 1, n, q) < 1 - a) u += 1;
    while (u > 1 && binom_cdf(u - 2, n, q) >= 1 - a) u -= 1;
    const double lo = binom_cdf(l - 1, n, q) <= a ? s[l - 1] : -kInf;
    const double hi = binom_cdf(u - 1, n, q) >= 1 - a ? s[u - 1] : kInf;
    return Interval{lo, hi};
}

/** The interquartile range. */
inline double iqr(const Vector& x) {
    const Vector s = detail::sorted(x);
    return quantile_sorted(s, 0.75) - quantile_sorted(s, 0.25);
}

/** The median absolute deviation, scaled to estimate sigma for a normal sample. */
inline double mad(const Vector& x) {
    const Vector s = detail::sorted(x);
    const double m = quantile_sorted(s, 0.5);
    Vector d(s.size());
    for (std::size_t i = 0; i < s.size(); i++) d[i] = std::fabs(s[i] - m);
    return 1.482602218505602 * quantile_sorted(detail::sorted(d), 0.5);
}

/** The mean once a fraction is cut from each end, and its error (winsorized variance). */
inline Value trimmed_mean(const Vector& x, double fraction = 0.1) {
    if (!(fraction >= 0 && fraction < 0.5)) throw std::invalid_argument("the fraction cut from each end is in [0, 0.5)");
    const Vector s = detail::sorted(x);
    const long n = (long) s.size();
    const long g = (long) std::floor(fraction * n);
    double tot = 0;
    for (long i = g; i < n - g; i++) tot += s[i];
    const double m = tot / (n - 2 * g);
    Vector wz = s;
    for (long i = 0; i < g; i++) {
        wz[i] = s[g];
        wz[n - 1 - i] = s[n - 1 - g];
    }
    double mw = 0;
    for (std::size_t i = 0; i < wz.size(); i++) mw += wz[i];
    mw /= n;
    double ss = 0;
    for (std::size_t i = 0; i < wz.size(); i++) ss += (wz[i] - mw) * (wz[i] - mw);
    const double sw = std::sqrt(ss / (n - 1));
    const double gm = (double) g / n;
    return Value{m, sw / ((1 - 2 * gm) * std::sqrt((double) n))};
}

/** Half the width of the smallest interval holding a fraction of the values. */
inline Width sigma_eff(const Vector& x, double fraction = ONE_SIGMA) {
    const Vector s = detail::sorted(x);
    const long n = (long) s.size();
    const long k = detail::lmax(1, (long) std::ceil(fraction * n));
    if (k >= n) return Width{0.5 * (s[n - 1] - s[0]), s[0], s[n - 1]};
    long best = 0;
    double w = detail::kInf;
    for (long i = 0; i <= n - k; i++) {
        const double d = s[i + k - 1] - s[i];
        if (d < w) {
            w = d;
            best = i;
        }
    }
    return Width{0.5 * w, s[best], s[best + k - 1]};
}

/** The standard deviation of the values in the smallest interval holding a fraction of them. */
inline double rms_central(const Vector& x, double fraction = 0.9) {
    const Width w = sigma_eff(x, fraction);
    Vector a;
    for (std::size_t i = 0; i < x.size(); i++) if (w.lo <= x[i] && x[i] <= w.hi) a.push_back(x[i]);
    if (a.size() < 2) return 0.0;
    const Vector ones(a.size(), 1.0);
    const double m = detail::wmean(a, ones);
    return std::sqrt(detail::moment(a, ones, m, 2));
}

/** The unbiased covariance of two samples. */
inline double covariance(const Vector& x, const Vector& y) {
    if (x.size() != y.size() || x.size() < 2) throw std::invalid_argument("two samples of the same size, at least 2");
    const double mx = detail::wmean(x, Vector(x.size(), 1.0));
    const double my = detail::wmean(y, Vector(y.size(), 1.0));
    double s = 0;
    for (std::size_t i = 0; i < x.size(); i++) s += (x[i] - mx) * (y[i] - my);
    return s / (double) (x.size() - 1);
}

namespace detail {

inline Correlation correlation_of(double r, double n, double cl, double se_scale) {
    const double err = n > 2 ? std::sqrt(max_(0.0, 1 - r * r) / (n - 2)) : kNaN;
    double lo = kNaN, hi = kNaN;
    if (n > 3 && std::fabs(r) < 1) {
        const double z = 0.5 * std::log((1 + r) / (1 - r));
        const double se = se_scale / std::sqrt(n - 3);
        const double k = z_of(cl);
        lo = std::tanh(z - k * se);
        hi = std::tanh(z + k * se);
    } else if (std::fabs(r) == 1) {
        lo = r;
        hi = r;
    }
    double p = kNaN;
    if (n > 2) {
        if (std::fabs(r) >= 1) {
            p = 0.0;
        } else {
            const double t = r * std::sqrt((n - 2) / (1 - r * r));
            p = 2 * t_cdf(-std::fabs(t), n - 2);
        }
    }
    return Correlation{r, err, lo, hi, p};
}

inline Vector ranks(const Vector& x) {
    const std::vector<std::size_t> idx = order(x);
    const std::size_t n = x.size();
    Vector r(n, 0.0);
    std::size_t i = 0;
    while (i < n) {
        std::size_t j = i;
        while (j + 1 < n && x[idx[j + 1]] == x[idx[i]]) j += 1;
        const double rank = 0.5 * (double) (i + j) + 1;
        for (std::size_t k = i; k <= j; k++) r[idx[k]] = rank;
        i = j + 1;
    }
    return r;
}

}  // namespace detail

/** Pearson's correlation, its error, its interval at cl (Fisher's z) and the p-value of no correlation. */
inline Correlation correlation(const Vector& x, const Vector& y, double cl = ONE_SIGMA) {
    using namespace detail;
    if (x.size() != y.size() || x.size() < 3) throw std::invalid_argument("two samples of the same size, at least 3");
    const std::size_t n = x.size();
    const double mx = wmean(x, Vector(n, 1.0));
    const double my = wmean(y, Vector(n, 1.0));
    double sxy = 0, sxx = 0, syy = 0;
    for (std::size_t i = 0; i < n; i++) {
        sxy += (x[i] - mx) * (y[i] - my);
        sxx += (x[i] - mx) * (x[i] - mx);
        syy += (y[i] - my) * (y[i] - my);
    }
    const double r = (sxx > 0 && syy > 0) ? sxy / std::sqrt(sxx * syy) : kNaN;
    return correlation_of(r, (double) n, cl, 1.0);
}

/** Spearman's rank correlation, its interval and p-value. */
inline Correlation spearman(const Vector& x, const Vector& y, double cl = ONE_SIGMA) {
    if (x.size() != y.size() || x.size() < 3) throw std::invalid_argument("two samples of the same size, at least 3");
    const Correlation c = correlation(detail::ranks(x), detail::ranks(y), cl);
    return detail::correlation_of(c.r, (double) x.size(), cl, 1.0300487);
}

/** All the descriptive statistics of a sample at once. */
inline Description describe(const Vector& x, const Vector& w = Vector()) {
    detail::check(x, w);
    const Vector ww = detail::weights_or_ones(x, w);
    const Vector s = detail::sorted(x);
    return Description{(long) x.size(), detail::sum(ww), n_eff(ww), mean(x, w), std(x, w), rms(x, w).value, skewness(x, w),
                       kurtosis(x, w), s[0], s[s.size() - 1], median(x, w), quantile(x, 0.15865525393145707, w),
                       quantile(x, 0.8413447460685429, w), iqr(x), mad(x), sigma_eff(x, ONE_SIGMA)};
}

// ====================================================================================================================
// Histograms and binning
// ====================================================================================================================

inline Interval poisson_interval(double n, double cl, const std::string& method);
inline Estimate efficiency(double k, double n, double cl, const std::string& method);

namespace detail {

inline void check_hist(const Vector& edges, const Vector& counts) {
    if (edges.size() != counts.size() + 1) throw std::invalid_argument("n bins need n + 1 edges");
}

inline double centre(const Vector& edges, std::size_t i) { return 0.5 * (edges[i] + edges[i + 1]); }

inline double hist_n_eff(const Vector& counts, const Vector& errors) {
    double s = 0, s2 = 0;
    for (std::size_t i = 0; i < counts.size(); i++) {
        s += counts[i];
        s2 += errors.empty() ? std::fabs(counts[i]) : errors[i] * errors[i];
    }
    return s2 > 0 ? s * s / s2 : 0.0;
}

inline double inverse_cdf(const Vector& edges, const Vector& cdf, double p) {
    const std::size_t n = cdf.size() - 1;
    for (std::size_t i = 0; i < n; i++) {
        if (cdf[i + 1] >= p && cdf[i + 1] > cdf[i]) {
            if (p <= cdf[i]) return edges[i];
            return edges[i] + (edges[i + 1] - edges[i]) * (p - cdf[i]) / (cdf[i + 1] - cdf[i]);
        }
    }
    return edges[n];
}

inline double skewness_biased(const Vector& x) {
    const Vector w(x.size(), 1.0);
    const double m = wmean(x, w);
    return moment(x, w, m, 3) / std::pow(moment(x, w, m, 2), 1.5);
}

inline Vector backtrack(const Vector& edges, const std::vector<long>& last, long n) {
    std::vector<long> cps;
    long ind = n;
    while (ind > 0) {
        cps.push_back(ind);
        ind = last[ind - 1];
    }
    cps.push_back(0);
    Vector out;
    for (std::size_t k = cps.size(); k-- > 0;) out.push_back(edges[cps[k]]);
    return out;
}

}  // namespace detail

/** A histogram's mean and its error, from the bin centres. */
inline Value hist_mean(const Vector& edges, const Vector& counts, const Vector& errors = Vector()) {
    using namespace detail;
    check_hist(edges, counts);
    double s = 0, sx = 0;
    for (std::size_t i = 0; i < counts.size(); i++) {
        s += counts[i];
        sx += counts[i] * centre(edges, i);
    }
    const double m = sx / s;
    double v = 0;
    for (std::size_t i = 0; i < counts.size(); i++) {
        const double d = centre(edges, i) - m;
        v += counts[i] * d * d;
    }
    v /= s;
    return Value{m, std::sqrt(v / hist_n_eff(counts, errors))};
}

/** A histogram's standard deviation and its error. */
inline Value hist_std(const Vector& edges, const Vector& counts, const Vector& errors = Vector()) {
    using namespace detail;
    check_hist(edges, counts);
    const Value m = hist_mean(edges, counts, errors);
    double s = 0, v = 0;
    for (std::size_t i = 0; i < counts.size(); i++) {
        const double d = centre(edges, i) - m.value;
        s += counts[i];
        v += counts[i] * d * d;
    }
    const double sd = std::sqrt(v / s);
    return Value{sd, sd / std::sqrt(2 * hist_n_eff(counts, errors))};
}

/** The sum of the contents and its error. */
inline Value hist_integral(const Vector& counts, const Vector& errors = Vector()) {
    double s = 0, e2 = 0;
    for (std::size_t i = 0; i < counts.size(); i++) {
        s += counts[i];
        e2 += errors.empty() ? std::fabs(counts[i]) : errors[i] * errors[i];
    }
    return Value{s, std::sqrt(e2)};
}

/** The q-quantile of a histogram, the contents spread evenly in each bin. */
inline double hist_quantile(const Vector& edges, const Vector& counts, double q) {
    using namespace detail;
    check_hist(edges, counts);
    double total = 0;
    for (std::size_t i = 0; i < counts.size(); i++) total += max_(0.0, counts[i]);
    if (!(total > 0)) return kNaN;
    const double target = q * total;
    double cum = 0;
    for (std::size_t i = 0; i < counts.size(); i++) {
        const double c = max_(0.0, counts[i]);
        if (c > 0 && cum + c >= target) return edges[i] + (edges[i + 1] - edges[i]) * (target - cum) / c;
        cum += c;
    }
    return edges[edges.size() - 1];
}

inline double hist_median(const Vector& edges, const Vector& counts) { return hist_quantile(edges, counts, 0.5); }

/** The most probable value: the fullest bin's centre, moved by the parabola through it and its neighbours. */
inline double hist_mode(const Vector& edges, const Vector& counts) {
    using namespace detail;
    check_hist(edges, counts);
    std::size_t k = 0;
    for (std::size_t i = 1; i < counts.size(); i++) if (counts[i] > counts[k]) k = i;
    const double c = centre(edges, k);
    if (k == 0 || k == counts.size() - 1) return c;
    const double a = counts[k - 1], b = counts[k], d = counts[k + 1];
    const double den = a - 2 * b + d;
    if (!(den < 0)) return c;
    const double shift = 0.5 * (a - d) / den;
    return c + shift * (edges[k + 1] - edges[k]);
}

/** The full width at half maximum. */
inline Width hist_fwhm(const Vector& edges, const Vector& counts) {
    using namespace detail;
    check_hist(edges, counts);
    std::size_t k = 0;
    for (std::size_t i = 1; i < counts.size(); i++) if (counts[i] > counts[k]) k = i;
    const double half = 0.5 * counts[k];
    double lo = edges[0];
    for (std::size_t i = k; i > 0; i--) {
        if (counts[i - 1] < half) {
            const double x0 = centre(edges, i - 1), x1 = centre(edges, i);
            lo = x0 + (half - counts[i - 1]) / (counts[i] - counts[i - 1]) * (x1 - x0);
            break;
        }
    }
    double hi = edges[edges.size() - 1];
    for (std::size_t i = k; i + 1 < counts.size(); i++) {
        if (counts[i + 1] < half) {
            const double x0 = centre(edges, i), x1 = centre(edges, i + 1);
            hi = x0 + (counts[i] - half) / (counts[i] - counts[i + 1]) * (x1 - x0);
            break;
        }
    }
    return Width{hi - lo, lo, hi};
}

/** Half the width of the smallest interval holding a fraction of a histogram's contents. */
inline Width hist_sigma_eff(const Vector& edges, const Vector& counts, double fraction = ONE_SIGMA) {
    using namespace detail;
    check_hist(edges, counts);
    const std::size_t n = counts.size();
    Vector cdf(n + 1, 0.0);
    for (std::size_t i = 0; i < n; i++) cdf[i + 1] = cdf[i] + max_(0.0, counts[i]);
    const double total = cdf[n];
    if (!(total > 0)) return Width{kNaN, kNaN, kNaN};
    for (std::size_t i = 0; i <= n; i++) cdf[i] /= total;
    Vector starts;
    for (std::size_t i = 0; i <= n; i++) {
        if (cdf[i] <= 1 - fraction) starts.push_back(cdf[i]);
        const double p = cdf[i] - fraction;
        if (p >= 0) starts.push_back(p);
    }
    double best = kInf, blo = kNaN, bhi = kNaN;
    for (std::size_t k = 0; k < starts.size(); k++) {
        const double p = starts[k];
        const double a = inverse_cdf(edges, cdf, p);
        const double b = inverse_cdf(edges, cdf, min_(1.0, p + fraction));
        if (b - a < best) {
            best = b - a;
            blo = a;
            bhi = b;
        }
    }
    return Width{0.5 * best, blo, bhi};
}

/** The errors of each bin below and above its content: {below, above}. "sqrt", "garwood" (exact central Poisson
 * interval) or "bayes". */
inline Matrix bin_errors(const Vector& counts, const std::string& method = "garwood", double cl = ONE_SIGMA) {
    const std::string md = detail::lower(method);
    Vector lo(counts.size(), 0.0), hi(counts.size(), 0.0);
    for (std::size_t i = 0; i < counts.size(); i++) {
        const double n = counts[i];
        if (md == "sqrt") {
            lo[i] = std::sqrt(std::fabs(n));
            hi[i] = lo[i];
        } else {
            const Interval iv = poisson_interval(detail::max_(0.0, std::nearbyint(n)), cl, md);
            lo[i] = n - iv.lo;
            hi[i] = iv.hi - n;
        }
    }
    return Matrix{lo, hi};
}

/** The width of a bin by a rule: "sturges", "sqrt", "rice", "scott", "fd" (Freedman-Diaconis) or "doane". */
inline double bin_width(const Vector& x, const std::string& rule = "fd") {
    using namespace detail;
    const Vector s = sorted(x);
    const long n = (long) s.size();
    const double range = s[n - 1] - s[0];
    const std::string r = lower(rule);
    if (r == "sturges") return range / (std::log((double) n) / std::log(2.0) + 1);
    if (r == "sqrt") return range / std::sqrt((double) n);
    if (r == "rice") return range / (2 * cbrt_((double) n));
    if (r == "scott") return cbrt_(24 * std::sqrt(kPi) / n) * std(x).value;
    if (r == "doane") {
        if (n <= 2) return range;
        const double g1 = std::fabs(skewness_biased(x));
        const double sg1 = std::sqrt(6.0 * (n - 2) / ((n + 1.0) * (n + 3)));
        return range / (1 + std::log((double) n) / std::log(2.0) + std::log(1 + g1 / sg1) / std::log(2.0));
    }
    if (r == "fd" || r == "freedman-diaconis" || r == "freedman_diaconis")
        return 2 * (quantile_sorted(s, 0.75) - quantile_sorted(s, 0.25)) / cbrt_((double) n);
    throw std::invalid_argument("unknown rule " + rule + " (sturges, sqrt, rice, scott, fd, doane)");
}

/** How many bins a rule gives the range of the values. */
inline long bin_count(const Vector& x, const std::string& rule = "fd") {
    using namespace detail;
    const double w = bin_width(x, rule);
    double lo = x[0], hi = x[0];
    for (std::size_t i = 0; i < x.size(); i++) {
        lo = min_(lo, x[i]);
        hi = max_(hi, x[i]);
    }
    return w > 0 ? lmax(1, (long) std::ceil((hi - lo) / w)) : 1;
}

/** Bayesian blocks of events: the edges of the optimal piecewise-constant histogram (p0 the false-alarm probability
 * of a change point). */
inline Vector bayesian_blocks(const Vector& t, const Vector& weights = Vector(), double p0 = 0.05) {
    using namespace detail;
    check(t, weights);
    const std::vector<std::size_t> idx = order(t);
    Vector xs, ws;
    for (std::size_t k = 0; k < idx.size(); k++) {
        const std::size_t i = idx[k];
        const double v = t[i], w = weights.empty() ? 1.0 : weights[i];
        if (!xs.empty() && xs.back() == v) ws.back() += w;
        else {
            xs.push_back(v);
            ws.push_back(w);
        }
    }
    const long n = (long) xs.size();
    if (n == 1) return Vector{xs[0], xs[0]};
    Vector edges(n + 1, 0.0);
    edges[0] = xs[0];
    for (long i = 1; i < n; i++) edges[i] = 0.5 * (xs[i - 1] + xs[i]);
    edges[n] = xs[n - 1];
    Vector block_length(n + 1);
    for (long i = 0; i <= n; i++) block_length[i] = edges[n] - edges[i];
    const double ncp = 4 - std::log(73.53 * p0 * std::pow((double) n, -0.478));
    Vector best(n, 0.0);
    std::vector<long> last(n, 0);
    for (long r = 0; r < n; r++) {
        double count = 0, top = -kInf;
        long arg = 0;
        for (long i = r; i >= 0; i--) {
            count += ws[i];
            const double width = block_length[i] - block_length[r + 1];
            double fit;
            if (width > 0 && count > 0) fit = count * (std::log(count) - std::log(width));
            else fit = count > 0 ? kInf : 0.0;
            const double a = fit - ncp + (i > 0 ? best[i - 1] : 0.0);
            if (a >= top) {
                top = a;
                arg = i;
            }
        }
        best[r] = top;
        last[r] = arg;
    }
    return backtrack(edges, last, n);
}

/** Bayesian blocks of point measurements y(x) +- sigma: the edges in x of the piecewise-constant fit. */
inline Vector bayesian_blocks_measures(const Vector& x, const Vector& y, const Vector& sigma) {
    using namespace detail;
    const long n = (long) x.size();
    if ((long) y.size() != n || (long) sigma.size() != n) throw std::invalid_argument("x, y and sigma of the same length");
    const std::vector<std::size_t> idx = order(x);
    Vector edges(n + 1, 0.0);
    edges[0] = x[idx[0]];
    for (long i = 1; i < n; i++) edges[i] = 0.5 * (x[idx[i - 1]] + x[idx[i]]);
    edges[n] = x[idx[n - 1]];
    const double ncp = 1.32 + 0.577 * std::log10((double) n);
    Vector best(n, 0.0);
    std::vector<long> last(n, 0);
    for (long r = 0; r < n; r++) {
        double a = 0, b = 0, top = -kInf;
        long arg = 0;
        for (long i = r; i >= 0; i--) {
            const std::size_t k = idx[i];
            const double w = 1 / (sigma[k] * sigma[k]);
            a += 0.5 * w;
            b -= y[k] * w;
            const double v = b * b / (4 * a) - ncp + (i > 0 ? best[i - 1] : 0.0);
            if (v >= top) {
                top = v;
                arg = i;
            }
        }
        best[r] = top;
        last[r] = arg;
    }
    return backtrack(edges, last, n);
}

/** A Gaussian kernel's bandwidth: "scott" (1.06 sigma n^-1/5) or "silverman" (0.9 min(sigma, IQR/1.34) n^-1/5). */
inline double kde_bandwidth(const Vector& x, const std::string& rule = "scott") {
    const double s = std(x).value;
    const double n = (double) x.size();
    if (detail::lower(rule) == "silverman") {
        const double spread = detail::min_(s, iqr(x) / 1.349);
        return 0.9 * (spread > 0 ? spread : s) * std::pow(n, -0.2);
    }
    return 1.0592238410488122 * s * std::pow(n, -0.2);
}

/** The Gaussian kernel density estimate of the values at the points (bandwidth NaN: Scott's rule). */
inline Vector kde(const Vector& x, const Vector& points, double bandwidth = std::numeric_limits<double>::quiet_NaN()) {
    const double bw = std::isnan(bandwidth) ? kde_bandwidth(x, "scott") : bandwidth;
    Vector out(points.size(), 0.0);
    const double norm = 1 / (x.size() * bw * detail::kSqrt2Pi);
    for (std::size_t p = 0; p < points.size(); p++) {
        double s = 0;
        for (std::size_t i = 0; i < x.size(); i++) {
            const double u = (points[p] - x[i]) / bw;
            s += std::exp(-0.5 * u * u);
        }
        out[p] = s * norm;
    }
    return out;
}

/** a / b with uncorrelated errors. */
inline Value ratio(double a, double ea, double b, double eb) {
    const double r = a / b;
    const double e = std::sqrt(ea * ea / (b * b) + a * a * eb * eb / (b * b * b * b));
    return Value{r, e};
}

/** (a - b) / (a + b) with uncorrelated errors. */
inline Value asymmetry(double a, double ea, double b, double eb) {
    const double s = a + b;
    const double v = (a - b) / s;
    const double e = 2 / (s * s) * std::sqrt(b * b * ea * ea + a * a * eb * eb);
    return Value{v, e};
}

/** (a - b) / (a + b) of two Poisson counts. */
inline Value asymmetry_counts(double a, double b) { return asymmetry(a, std::sqrt(a), b, std::sqrt(b)); }

/** The ratio of two Poisson means from their counts n1 / n2, with its exact interval at cl. */
inline Estimate ratio_counts(double n1, double n2, double cl = ONE_SIGMA) {
    const Estimate p = efficiency(n1, n1 + n2, cl, "clopper_pearson");
    const double lo = p.lo / (1 - p.lo);
    const double hi = p.hi >= 1 ? detail::kInf : p.hi / (1 - p.hi);
    return Estimate{n1 / n2, lo, hi};
}

// ====================================================================================================================
// Counting: intervals and limits
// ====================================================================================================================

inline Interval feldman_cousins(double n, double b, double cl);

namespace detail {

inline Interval hpd(const std::function<double(double)>& cdf, const std::function<double(double)>& icdf,
                    const std::function<double(double)>& log_pdf, double lower, double mode, double cl) {
    double lo = lower;
    double hi = icdf(1 - cl);
    hi = min_(hi, mode);
    for (int it = 0; it < 200; it++) {
        const double l = 0.5 * (lo + hi);
        const double u = icdf(min_(1.0, cdf(l) + cl));
        const double g = log_pdf(u) - log_pdf(l);
        if (g > 0) lo = l;
        else hi = l;
        if (hi - lo <= 1e-15 * max_(1.0, std::fabs(hi))) break;
    }
    const double l = 0.5 * (lo + hi);
    return Interval{l, icdf(min_(1.0, cdf(l) + cl))};
}

inline double fc_rank(long n, double lam, double b) {
    const double best = max_((double) n, b);
    if (n == 0) return -lam + best;
    if (best == 0) return -kInf;
    return n * std::log(lam / best) - lam + best;
}

inline void fc_acceptance(double mu, double b, double cl, long& lo, long& hi) {
    const double lam = mu + b;
    long peak = (long) std::floor(max_(lam, b));
    while (peak > 0 && fc_rank(peak - 1, lam, b) >= fc_rank(peak, lam, b)) peak -= 1;
    while (fc_rank(peak + 1, lam, b) > fc_rank(peak, lam, b)) peak += 1;
    lo = peak;
    hi = peak;
    double s = poisson_pmf((double) peak, lam);
    long guard = 0;
    while (s < cl && guard < 10000000) {
        guard += 1;
        const double rl = lo > 0 ? fc_rank(lo - 1, lam, b) : -kInf;
        const double rr = fc_rank(hi + 1, lam, b);
        if (rl >= rr) {
            lo -= 1;
            s += poisson_pmf((double) lo, lam);
        } else {
            hi += 1;
            s += poisson_pmf((double) hi, lam);
        }
    }
}

inline Interval belt_interval(const std::function<bool(double)>& accepted, double frm, double to, long steps,
                              double floor_, double ceiling) {
    long first = -1, last = -1;
    double step = (to - frm) / steps;
    for (int pass = 0; pass < 8; pass++) {
        first = -1;
        last = -1;
        for (long i = 0; i <= steps; i++) {
            const double mu = frm + i * step;
            if (accepted(mu)) {
                if (first < 0) first = i;
                last = i;
            }
        }
        if (first < 0) return Interval{kNaN, kNaN};
        bool again = false;
        if (last == steps && to < ceiling) {
            to = min_(ceiling, frm + 2 * (to - frm));
            again = true;
        }
        if (first == 0 && frm > floor_) {
            frm = max_(floor_, frm - (to - frm));
            again = true;
        }
        if (!again) break;
        step = (to - frm) / steps;
    }
    double lo, hi;
    if (first == 0) {
        lo = frm;
    } else {
        double a = frm + (first - 1) * step, c = frm + first * step;
        for (int it = 0; it < 60; it++) {
            const double m = 0.5 * (a + c);
            if (accepted(m)) c = m;
            else a = m;
        }
        lo = c;
    }
    if (last == steps) {
        hi = frm + last * step;
    } else {
        double a = frm + last * step, c = frm + (last + 1) * step;
        for (int it = 0; it < 60; it++) {
            const double m = 0.5 * (a + c);
            if (accepted(m)) a = m;
            else c = m;
        }
        hi = a;
    }
    return Interval{lo, hi};
}

}  // namespace detail

/** The interval of a Poisson mean from a count n at cl: "garwood" (exact central), "sqrt", "score", "bayes" (central,
 * flat prior), "bayes_hpd" (shortest, flat prior) or "feldman_cousins". */
inline Interval poisson_interval(double n, double cl = ONE_SIGMA, const std::string& method = "garwood") {
    using namespace detail;
    if (n < 0) throw std::invalid_argument("a count is >= 0");
    const double a = 1 - cl;
    const std::string m = lower(method);
    if (m == "garwood" || m == "exact" || m == "neyman")
        return Interval{n == 0 ? 0.0 : 0.5 * chi2_ppf(0.5 * a, 2 * n), 0.5 * chi2_isf(0.5 * a, 2 * n + 2)};
    if (m == "sqrt" || m == "normal") {
        const double e = z_of(cl) * std::sqrt(n);
        return Interval{max_(0.0, n - e), n + e};
    }
    if (m == "score" || m == "pearson") {
        const double z = z_of(cl);
        const double c = n + 0.5 * z * z;
        const double d = z * std::sqrt(n + 0.25 * z * z);
        return Interval{max_(0.0, c - d), c + d};
    }
    if (m == "bayes") return Interval{gamma_p_inv(n + 1, 0.5 * a), gamma_q_inv(n + 1, 0.5 * a)};
    if (m == "bayes_hpd" || m == "hpd") {
        if (n == 0) return Interval{0.0, -std::log(a)};
        return hpd([n](double v) { return gamma_p(n + 1, v); }, [n](double p) { return gamma_p_inv(n + 1, p); },
                   [n](double v) { return n * std::log(v) - v; }, 0.0, n, cl);
    }
    if (m == "feldman_cousins" || m == "fc") return feldman_cousins(n, 0.0, cl);
    throw std::invalid_argument("unknown method " + method + " (garwood, sqrt, score, bayes, bayes_hpd, feldman_cousins)");
}

/** The Feldman-Cousins unified interval of a signal mean s >= 0 from a count n over a known background b. */
inline Interval feldman_cousins(double n, double b = 0, double cl = 0.9) {
    using namespace detail;
    const double root = std::sqrt(n + 1);
    const double frm = max_(0.0, n - b - 8 * root - 5);
    const double to = max_(n - b, 0.0) + 8 * root + 10;
    return belt_interval([n, b, cl](double mu) -> bool {
        long lo, hi;
        fc_acceptance(mu, b, cl, lo, hi);
        return lo <= n && n <= hi;
    }, frm, to, 2000, 0.0, kInf);
}

/** The upper limit on a signal mean from a count n over a known background b: "classical", "bayes" (flat prior on
 * s >= 0), "cls" (the same for one count) or "feldman_cousins". */
inline double upper_limit(double n, double b = 0, double cl = 0.95, const std::string& method = "cls") {
    const std::string m = detail::lower(method);
    if (m == "classical" || m == "neyman") return 0.5 * chi2_isf(1 - cl, 2 * n + 2) - b;
    if (m == "bayes" || m == "cls") return gamma_q_inv(n + 1, (1 - cl) * gamma_q(n + 1, b)) - b;
    if (m == "feldman_cousins" || m == "fc") return feldman_cousins(n, b, cl).hi;
    throw std::invalid_argument("unknown method " + method + " (classical, bayes, cls, feldman_cousins)");
}

/** CLs of a signal s for a count n over a background b (no expected band). */
inline Cls cls_counting(double n, double s, double b) {
    const double clsb = poisson_cdf(n, s + b), clb = poisson_cdf(n, b);
    return Cls{clsb / clb, clsb, clb, Vector()};
}

/** The expected upper limit with a background b alone, at -2 .. +2 standard deviations. */
inline Limit expected_upper_limit(double b, double cl = 0.95, const std::string& method = "cls") {
    Vector e;
    for (int k = -2; k <= 2; k++) {
        const double n = poisson_ppf(norm_cdf(k), b);
        e.push_back(upper_limit(n, b, cl, method));
    }
    return Limit{e[2], e};
}

/** The signal of a count over a background: n - b, with sqrt(n + sigma_b^2). */
inline Value signal_yield(double n, double b, double sigma_b = 0) { return Value{n - b, std::sqrt(n + sigma_b * sigma_b)}; }

/** n_on - alpha n_off, the background of the signal region scaled from a sideband. */
inline Value sideband_subtraction(double n_on, double n_off, double alpha, double sigma_alpha = 0) {
    return Value{n_on - alpha * n_off, std::sqrt(n_on + alpha * alpha * n_off + n_off * n_off * sigma_alpha * sigma_alpha)};
}

/** The figure of merit of a selection for a search at a sigmas: epsilon / (a/2 + sqrt(B)). */
inline double punzi(double eff, double b, double a = 5) { return eff / (0.5 * a + std::sqrt(b)); }

// ====================================================================================================================
// Significance
// ====================================================================================================================

inline double z_sqrt_b(double s, double b) { return s / std::sqrt(b); }
inline double z_sqrt_sb(double s, double b) { return s / std::sqrt(s + b); }

/** The median discovery significance of a signal s over a background b (known, or +- sigma_b). */
inline double z_asimov(double s, double b, double sigma_b = 0) {
    if (!(b > 0)) return detail::kNaN;
    double q;
    if (!(sigma_b > 0)) {
        q = 2 * ((s + b) * std::log1p(s / b) - s);
    } else {
        const double v = sigma_b * sigma_b;
        q = 2 * ((s + b) * std::log((s + b) * (b + v) / (b * b + (s + b) * v)) - b * b / v * std::log1p(v * s / (b * (b + v))));
    }
    return std::copysign(std::sqrt(detail::max_(0.0, q)), s);
}

/** The observed significance of n counts over a known background b: P(N >= n | b). */
inline Significance z_poisson(double n, double b) {
    const double p = n <= 0 ? 1.0 : gamma_p(std::floor(n), b);
    return Significance{norm_isf(p), p};
}

/** The significance of an on/off measurement, the control region tau times larger. */
inline Significance z_bi(double n_on, double n_off, double tau) {
    const double p = n_on <= 0 ? 1.0 : beta_i(n_on, n_off + 1, 1 / (1 + tau));
    return Significance{norm_isf(p), p};
}

/** Z_Bi of n_on counts over a background b known to +- sigma_b. */
inline Significance z_bi_uncertain(double n_on, double b, double sigma_b) {
    const double tau = b / (sigma_b * sigma_b);
    return z_bi(n_on, tau * b, tau);
}

/** The on/off significance of n_on and n_off counts, alpha the ratio of on to off exposures. */
inline double z_li_ma(double n_on, double n_off, double alpha) {
    const double t = n_on + n_off;
    double s = 0;
    if (n_on > 0) s += n_on * std::log((1 + alpha) / alpha * n_on / t);
    if (n_off > 0) s += n_off * std::log((1 + alpha) * n_off / t);
    return std::copysign(std::sqrt(detail::max_(0.0, 2 * s)), n_on - alpha * n_off);
}

/** The significance of a likelihood ratio Delta(-2 ln L) with dof degrees of freedom. */
inline Significance z_from_llr(double delta2nll, double dof = 1) {
    const double p = chi2_sf(delta2nll, dof);
    return Significance{norm_isf(0.5 * p), p};
}

/** The global p-value of the smallest local one among independent trials: "sidak" or "bonferroni". */
inline double global_p_trials(double p, double trials, const std::string& method = "sidak") {
    if (detail::lower(method) == "bonferroni") return detail::min_(1.0, trials * p);
    return -std::expm1(trials * std::log1p(-p));
}

/** The global significance of a local one in a scan, from the upcrossings counted at a lower level. */
inline Significance global_p_upcrossings(double z_local, double n_ref, double z_ref) {
    const double p = detail::min_(1.0, norm_sf(z_local) + n_ref * std::exp(-0.5 * (z_local * z_local - z_ref * z_ref)));
    return Significance{norm_isf(p), p};
}

/** Independent p-values combined by Fisher's method. */
inline Significance combine_p_fisher(const Vector& ps) {
    double x = 0;
    for (std::size_t i = 0; i < ps.size(); i++) x += -2 * std::log(ps[i]);
    const double p = chi2_sf(x, 2.0 * ps.size());
    return Significance{norm_isf(p), p};
}

/** Independent significances combined by Stouffer's method, weights optional. */
inline Significance combine_z_stouffer(const Vector& zs, const Vector& w = Vector()) {
    double s = 0, s2 = 0;
    for (std::size_t i = 0; i < zs.size(); i++) {
        const double wi = w.empty() ? 1.0 : w[i];
        s += wi * zs[i];
        s2 += wi * wi;
    }
    const double z = s / std::sqrt(s2);
    return Significance{z, norm_sf(z)};
}

/** The signal that gives a median significance z over a background b (+- sigma_b). */
inline double signal_for_significance(double b, double z = 5, double sigma_b = 0) {
    double lo = 0, hi = detail::max_(1.0, z * std::sqrt(b));
    while (z_asimov(hi, b, sigma_b) < z && hi < 1e300) hi *= 2;
    for (int it = 0; it < 200; it++) {
        const double m = 0.5 * (lo + hi);
        if (z_asimov(m, b, sigma_b) < z) lo = m;
        else hi = m;
        if (hi - lo <= 1e-14 * hi) break;
    }
    return 0.5 * (lo + hi);
}

// ====================================================================================================================
// Efficiencies
// ====================================================================================================================

inline Interval feldman_cousins_binomial(double k, double n, double cl);

/** An efficiency k / n and its interval at cl. Methods: "wald", "wilson", "clopper_pearson" (exact), "agresti_coull",
 * "jeffreys", "bayes", "bayes_hpd", "feldman_cousins", "mid_p". */
inline Estimate efficiency(double k, double n, double cl = ONE_SIGMA, const std::string& method = "clopper_pearson") {
    using namespace detail;
    if (k < 0 || n < 0 || k > n) throw std::invalid_argument("an efficiency needs 0 <= k <= n");
    if (n == 0) return Estimate{kNaN, 0.0, 1.0};
    const double p = k / n, a = 1 - cl, z = z_of(cl);
    const std::string m = lower(method);
    if (m == "wald" || m == "normal") {
        const double e = z * std::sqrt(p * (1 - p) / n);
        return Estimate{p, max_(0.0, p - e), min_(1.0, p + e)};
    }
    if (m == "wilson") {
        const double z2 = z * z;
        const double d = 1 + z2 / n;
        const double c = (p + z2 / (2 * n)) / d;
        const double h = z * std::sqrt(p * (1 - p) / n + z2 / (4 * n * n)) / d;
        return Estimate{p, max_(0.0, c - h), min_(1.0, c + h)};
    }
    if (m == "clopper_pearson" || m == "exact")
        return Estimate{p, k == 0 ? 0.0 : beta_i_inv(k, n - k + 1, 0.5 * a), k == n ? 1.0 : beta_i_inv(k + 1, n - k, 1 - 0.5 * a)};
    if (m == "agresti_coull") {
        const double nt = n + z * z;
        const double pt = (k + 0.5 * z * z) / nt;
        const double e = z * std::sqrt(pt * (1 - pt) / nt);
        return Estimate{p, max_(0.0, pt - e), min_(1.0, pt + e)};
    }
    if (m == "jeffreys")
        return Estimate{p, k == 0 ? 0.0 : beta_i_inv(k + 0.5, n - k + 0.5, 0.5 * a),
                        k == n ? 1.0 : beta_i_inv(k + 0.5, n - k + 0.5, 1 - 0.5 * a)};
    if (m == "bayes") return Estimate{p, beta_i_inv(k + 1, n - k + 1, 0.5 * a), beta_i_inv(k + 1, n - k + 1, 1 - 0.5 * a)};
    if (m == "bayes_hpd" || m == "hpd") {
        if (k == 0) return Estimate{p, 0.0, 1 - std::pow(a, 1 / (n + 1))};
        if (k == n) return Estimate{p, std::pow(a, 1 / (n + 1)), 1.0};
        const Interval iv = hpd([k, n](double v) { return beta_i(k + 1, n - k + 1, v); },
                                [k, n](double q) { return beta_i_inv(k + 1, n - k + 1, q); },
                                [k, n](double v) { return k * std::log(v) + (n - k) * std::log1p(-v); }, 0.0, p, cl);
        return Estimate{p, iv.lo, iv.hi};
    }
    if (m == "feldman_cousins" || m == "fc") {
        const Interval iv = feldman_cousins_binomial(k, n, cl);
        return Estimate{p, iv.lo, iv.hi};
    }
    if (m == "mid_p") {
        double lo = 0;
        if (k > 0) {
            double x0 = 0, x1 = p;
            for (int it = 0; it < 200; it++) {
                const double mm = 0.5 * (x0 + x1);
                const double f = binom_sf(k, n, mm) + 0.5 * binom_pmf(k, n, mm);
                if (f < 0.5 * a) x0 = mm;
                else x1 = mm;
            }
            lo = 0.5 * (x0 + x1);
        }
        double hi = 1;
        if (k < n) {
            double x0 = p, x1 = 1;
            for (int it = 0; it < 200; it++) {
                const double mm = 0.5 * (x0 + x1);
                const double f = binom_cdf(k - 1, n, mm) + 0.5 * binom_pmf(k, n, mm);
                if (f > 0.5 * a) x0 = mm;
                else x1 = mm;
            }
            hi = 0.5 * (x0 + x1);
        }
        return Estimate{p, lo, hi};
    }
    throw std::invalid_argument("unknown method " + method + " (wald, wilson, clopper_pearson, agresti_coull, jeffreys, bayes,"
                                " bayes_hpd, feldman_cousins, mid_p)");
}

namespace detail {

inline double binom_log_pmf(double k, double n, double p) {
    if (p <= 0) return k == 0 ? 0.0 : -kInf;
    if (p >= 1) return k == n ? 0.0 : -kInf;
    return lgamma(n + 1) - lgamma(k + 1) - lgamma(n - k + 1) + k * std::log(p) + (n - k) * std::log1p(-p);
}

}  // namespace detail

/** The Feldman-Cousins unified interval of an efficiency. */
inline Interval feldman_cousins_binomial(double k, double n, double cl = ONE_SIGMA) {
    using namespace detail;
    const long nn = (long) std::floor(n + 0.5);
    return belt_interval([k, n, nn, cl](double ef) -> bool {
        Vector rank(nn + 1);
        for (long j = 0; j <= nn; j++) rank[j] = binom_log_pmf((double) j, n, ef) - binom_log_pmf((double) j, n, j / n);
        long peak = 0;
        for (long j = 0; j <= nn; j++) if (rank[j] > rank[peak]) peak = j;
        long lo = peak, hi = peak;
        double s = std::exp(binom_log_pmf((double) peak, n, ef));
        while (s < cl && (lo > 0 || hi < nn)) {
            const double rl = lo > 0 ? rank[lo - 1] : -kInf;
            const double rr = hi < nn ? rank[hi + 1] : -kInf;
            if (rl >= rr) {
                lo -= 1;
                s += std::exp(binom_log_pmf((double) lo, n, ef));
            } else {
                hi += 1;
                s += std::exp(binom_log_pmf((double) hi, n, ef));
            }
        }
        return lo <= k && k <= hi;
    }, 0.0, 1.0, 2000, 0.0, 1.0);
}

/** An efficiency of weighted events: sum w passing / sum w in all, with its error. */
inline Value efficiency_weighted(double sw_pass, double sw2_pass, double sw_total, double sw2_total) {
    const double e = sw_pass / sw_total;
    const double v = ((1 - 2 * e) * sw2_pass + e * e * sw2_total) / (sw_total * sw_total);
    return Value{e, std::sqrt(detail::max_(0.0, v))};
}

// ====================================================================================================================
// Combination and systematics
// ====================================================================================================================

/** The weighted average of measurements x +- sigma, its chi2, p-value and scale factor S = sqrt(chi2/(N-1)). */
inline Average weighted_average(const Vector& x, const Vector& sigma) {
    double sw = 0, swx = 0;
    for (std::size_t i = 0; i < x.size(); i++) {
        const double w = 1 / (sigma[i] * sigma[i]);
        sw += w;
        swx += w * x[i];
    }
    const double m = swx / sw;
    double chi2 = 0;
    for (std::size_t i = 0; i < x.size(); i++) chi2 += (x[i] - m) * (x[i] - m) / (sigma[i] * sigma[i]);
    const int ndf = (int) x.size() - 1;
    const double scale = ndf > 0 ? std::sqrt(chi2 / ndf) : detail::kNaN;
    return Average{m, 1 / std::sqrt(sw), chi2, ndf, ndf > 0 ? chi2_sf(chi2, ndf) : detail::kNaN, scale};
}

/** The weighted average with its error scaled by S when S > 1. */
inline Average scaled_average(const Vector& x, const Vector& sigma) {
    Average a = weighted_average(x, sigma);
    a.error *= a.scale > 1 ? a.scale : 1.0;
    return a;
}

/** Correlated measurements of one quantity combined by the best linear unbiased estimate. */
inline Blue blue(const Vector& x, const Matrix& cov) {
    const std::size_t n = x.size();
    const Matrix inv = detail::inverse(cov);
    if (inv.empty()) throw std::invalid_argument("the covariance is singular");
    Vector u(n, 0.0);
    double total = 0;
    for (std::size_t i = 0; i < n; i++) {
        double s = 0;
        for (std::size_t j = 0; j < n; j++) s += inv[i][j];
        u[i] = s;
        total += s;
    }
    Vector w(n, 0.0);
    double m = 0;
    for (std::size_t i = 0; i < n; i++) {
        w[i] = u[i] / total;
        m += w[i] * x[i];
    }
    Vector r(n);
    for (std::size_t i = 0; i < n; i++) r[i] = x[i] - m;
    const double chi2 = detail::quadratic(inv, r);
    const int ndf = (int) n - 1;
    return Blue{m, std::sqrt(1 / total), w, chi2, ndf, ndf > 0 ? chi2_sf(chi2, ndf) : detail::kNaN};
}

/** Uncorrelated errors added in quadrature. */
inline double quadrature(const Vector& errors) {
    double s = 0;
    for (std::size_t i = 0; i < errors.size(); i++) s += errors[i] * errors[i];
    return std::sqrt(s);
}

/** An asymmetric error made symmetric: the shift of the centre and the error. */
inline Value symmetrize(double plus, double minus) { return Value{0.5 * (plus - minus), 0.5 * (plus + minus)}; }

/** The total systematic error of up and down variations: each source's largest shifts in quadrature. */
inline Asymmetric systematic_from_variations(double nominal, const Vector& ups, const Vector& downs) {
    using namespace detail;
    double p = 0, m = 0;
    for (std::size_t i = 0; i < ups.size(); i++) {
        const double d1 = ups[i] - nominal, d2 = downs[i] - nominal;
        const double plus = max_(0.0, max_(d1, d2));
        const double minus = min_(0.0, min_(d1, d2));
        p += plus * plus;
        m += minus * minus;
    }
    return Asymmetric{std::sqrt(p), std::sqrt(m)};
}

/** The envelope of variations around a nominal value. */
inline Asymmetric envelope(double nominal, const Vector& variations) {
    double hi = nominal, lo = nominal;
    for (std::size_t i = 0; i < variations.size(); i++) {
        hi = detail::max_(hi, variations[i]);
        lo = detail::min_(lo, variations[i]);
    }
    return Asymmetric{hi - nominal, nominal - lo};
}

/** Asymmetric errors of independent sources, each side added in quadrature. */
inline Asymmetric combine_asymmetric(const Vector& plus, const Vector& minus) {
    return Asymmetric{quadrature(plus), quadrature(minus)};
}

/** (x - x0) / sigma. */
inline double pull(double x, double x0, double sigma) { return (x - x0) / sigma; }

/** The chi2 of data against a prediction with their covariance. */
inline Test chi2_cov(const Vector& data, const Vector& prediction, const Matrix& cov) {
    Vector r(data.size());
    for (std::size_t i = 0; i < data.size(); i++) r[i] = data[i] - prediction[i];
    const Matrix inv = detail::inverse(cov);
    if (inv.empty()) throw std::invalid_argument("the covariance is singular");
    const double chi2 = detail::quadratic(inv, r);
    return Test{chi2, (double) data.size(), chi2_sf(chi2, (double) data.size())};
}

/** A covariance from errors and their correlations (none: a diagonal one). */
inline Matrix cov_from_corr(const Vector& errors, const Matrix& corr = Matrix()) {
    const std::size_t n = errors.size();
    Matrix c = detail::zeros(n, n);
    if (corr.empty()) {
        for (std::size_t i = 0; i < n; i++) c[i][i] = errors[i] * errors[i];
        return c;
    }
    bool square = corr.size() == n;
    for (std::size_t i = 0; square && i < n; i++) square = corr[i].size() == n;
    if (!square) throw std::invalid_argument("the correlations must be " + std::to_string(n) + " x " + std::to_string(n));
    for (std::size_t i = 0; i < n; i++)
        for (std::size_t j = 0; j < n; j++) c[i][j] = corr[i][j] * errors[i] * errors[j];
    return c;
}

/** The covariance at each of K points from their errors, an N x K table: what propagate_each takes. */
inline std::vector<Matrix> cov_from_corr_each(const Matrix& errors, const Matrix& corr = Matrix()) {
    std::vector<Matrix> out;
    for (const Vector& e : detail::columns(errors)) out.push_back(cov_from_corr(e, corr));
    return out;
}

/** The correlations of a covariance. */
inline Matrix corr_from_cov(const Matrix& cov) {
    const std::size_t n = cov.size();
    Matrix c = detail::zeros(n, n);
    for (std::size_t i = 0; i < n; i++)
        for (std::size_t j = 0; j < n; j++) c[i][j] = cov[i][j] / std::sqrt(cov[i][i] * cov[j][j]);
    return c;
}

// ====================================================================================================================
// Goodness of fit
// ====================================================================================================================

/** The chi2 of observed counts against expected ones: "pearson", "neyman", "poisson" (likelihood ratio) or "errors";
 * nfit fitted parameters are taken from the degrees of freedom. */
inline Test chi2_test(const Vector& observed, const Vector& expected, const Vector& errors = Vector(),
                      const std::string& method = "pearson", int nfit = 0) {
    const std::string m = detail::lower(method);
    if (m != "pearson" && m != "neyman" && m != "poisson" && m != "likelihood" && m != "errors")
        throw std::invalid_argument("unknown method " + method + " (pearson, neyman, poisson, errors)");
    double chi2 = 0;
    int used = 0;
    for (std::size_t i = 0; i < observed.size(); i++) {
        const double o = observed[i], e = expected[i];
        if (m == "pearson") {
            if (e > 0) {
                chi2 += (o - e) * (o - e) / e;
                used += 1;
            }
        } else if (m == "neyman") {
            if (o > 0) {
                chi2 += (o - e) * (o - e) / o;
                used += 1;
            }
        } else if (m == "poisson" || m == "likelihood") {
            chi2 += 2 * (e - o + (o > 0 ? o * std::log(o / e) : 0.0));
            used += 1;
        } else {
            if (errors[i] > 0) {
                chi2 += (o - e) * (o - e) / (errors[i] * errors[i]);
                used += 1;
            }
        }
    }
    const int ndf = used - nfit;
    return Test{chi2, (double) ndf, ndf > 0 ? chi2_sf(chi2, ndf) : detail::kNaN};
}

/** The chi2 of two histograms of counts having the same parent distribution. */
inline Test chi2_two_hist(const Vector& h1, const Vector& h2) {
    double n1 = 0, n2 = 0;
    for (std::size_t i = 0; i < h1.size(); i++) {
        n1 += h1[i];
        n2 += h2[i];
    }
    double chi2 = 0;
    int used = 0;
    for (std::size_t i = 0; i < h1.size(); i++) {
        const double s = h1[i] + h2[i];
        if (s <= 0) continue;
        const double d = n2 * h1[i] - n1 * h2[i];
        chi2 += d * d / s;
        used += 1;
    }
    chi2 /= n1 * n2;
    const int ndf = used - 1;
    return Test{chi2, (double) ndf, ndf > 0 ? chi2_sf(chi2, ndf) : detail::kNaN};
}

/** The chi2 of two histograms with errors, compared as shapes. */
inline Test chi2_two_hist_weighted(const Vector& h1, const Vector& e1, const Vector& h2, const Vector& e2) {
    double n1 = 0, n2 = 0;
    for (std::size_t i = 0; i < h1.size(); i++) {
        n1 += h1[i];
        n2 += h2[i];
    }
    double chi2 = 0;
    int used = 0;
    for (std::size_t i = 0; i < h1.size(); i++) {
        const double v = e1[i] * e1[i] / (n1 * n1) + e2[i] * e2[i] / (n2 * n2);
        if (!(v > 0)) continue;
        const double d = h1[i] / n1 - h2[i] / n2;
        chi2 += d * d / v;
        used += 1;
    }
    const int ndf = used - 1;
    return Test{chi2, (double) ndf, ndf > 0 ? chi2_sf(chi2, ndf) : detail::kNaN};
}

/** Kolmogorov and Smirnov's test of values against a distribution function. */
inline Test ks_test(const Vector& x, const std::function<double(double)>& cdf) {
    using namespace detail;
    const Vector s = sorted(x);
    const std::size_t n = s.size();
    double d = 0;
    for (std::size_t i = 0; i < n; i++) {
        const double f = cdf(s[i]);
        d = max_(d, max_((i + 1.0) / n - f, f - (double) i / n));
    }
    const double rn = std::sqrt((double) n);
    return Test{d, kNaN, kolmogorov_sf((rn + 0.12 + 0.11 / rn) * d)};
}

/** Kolmogorov and Smirnov's test of two samples. */
inline Test ks_2samp(const Vector& x, const Vector& y) {
    using namespace detail;
    const Vector a = sorted(x), b = sorted(y);
    const std::size_t na = a.size(), nb = b.size();
    std::size_t i = 0, j = 0;
    double d = 0;
    while (i < na && j < nb) {
        const double v = min_(a[i], b[j]);
        while (i < na && a[i] <= v) i += 1;
        while (j < nb && b[j] <= v) j += 1;
        d = max_(d, std::fabs((double) i / na - (double) j / nb));
    }
    const double ne = (double) na * nb / (double) (na + nb);
    const double rn = std::sqrt(ne);
    return Test{d, kNaN, kolmogorov_sf((rn + 0.12 + 0.11 / rn) * d)};
}

namespace detail {

inline double ad_inf(double z) {
    if (z <= 0) return 0.0;
    if (z < 2)
        return std::exp(-1.2337141 / z) / std::sqrt(z)
               * (2.00012 + (0.247105 - (0.0649821 - (0.0347962 - (0.011672 - 0.00168691 * z) * z) * z) * z) * z);
    return std::exp(-std::exp(1.0776 - (2.30695 - (0.43424 - (0.082433 - (0.008056 - 0.0003146 * z) * z) * z) * z) * z));
}

}  // namespace detail

/** Anderson and Darling's test of values against a distribution function (asymptotic p-value). */
inline Test ad_test(const Vector& x, const std::function<double(double)>& cdf) {
    using namespace detail;
    const Vector s = sorted(x);
    const std::size_t n = s.size();
    double tot = 0;
    for (std::size_t i = 0; i < n; i++) {
        const double f1 = min_(1 - 1e-16, max_(1e-300, cdf(s[i])));
        const double f2 = min_(1 - 1e-16, max_(1e-300, cdf(s[n - 1 - i])));
        tot += (double) (2 * i + 1) * (std::log(f1) + std::log1p(-f2));
    }
    const double a2 = -(double) n - tot / n;
    return Test{a2, kNaN, 1 - ad_inf(a2)};
}

/** The runs test of the signs of residuals: too few runs say the model misses a trend. */
inline Runs runs_test(const Vector& residuals) {
    int plus = 0, minus = 0, runs = 0, last = 0;
    for (std::size_t i = 0; i < residuals.size(); i++) {
        const double r = residuals[i];
        const int s = r > 0 ? 1 : (r < 0 ? -1 : 0);
        if (s == 0) continue;
        if (s > 0) plus += 1;
        else minus += 1;
        if (s != last) runs += 1;
        last = s;
    }
    const double n = (double) (plus + minus);
    const double e = 2.0 * plus * minus / n + 1;
    const double v = (e - 1) * (e - 2) / (n - 1);
    const double z = v > 0 ? (runs - e) / std::sqrt(v) : detail::kNaN;
    return Runs{runs, e, z, norm_cdf(z)};
}

/** The pulls (o - e) / sigma: their mean and width, 0 and 1 for a good model. */
inline Pulls pull_summary(const Vector& observed, const Vector& expected, const Vector& errors = Vector()) {
    Vector p;
    for (std::size_t i = 0; i < observed.size(); i++) {
        const double e = errors.empty() ? std::sqrt(expected[i]) : errors[i];
        if (e > 0) p.push_back((observed[i] - expected[i]) / e);
    }
    const Value m = mean(p), s = std(p);
    return Pulls{m.value, m.error, s.value, s.error, (int) p.size()};
}

// ====================================================================================================================
// Resampling
// ====================================================================================================================

/** The bootstrap of a statistic: n resamples, seeded; its error, percentile interval at cl and bias. */
inline Bootstrap bootstrap(const Vector& x, const std::function<double(const Vector&)>& statistic, long n = 1000,
                           std::uint64_t seed = 1, double cl = ONE_SIGMA) {
    const double est = statistic(x);
    Rng rng(seed);
    Vector reps(n, 0.0);
    const long nx = (long) x.size();
    for (long r = 0; r < n; r++) {
        Vector sample(nx);
        for (long k = 0; k < nx; k++) sample[k] = x[rng.below(nx)];
        reps[r] = statistic(sample);
    }
    const Value m = mean(reps), s = std(reps);
    const Vector sr = detail::sorted(reps);
    return Bootstrap{est, s.value, quantile_sorted(sr, 0.5 * (1 - cl)), quantile_sorted(sr, 1 - 0.5 * (1 - cl)), m.value - est};
}

/** The jackknife of a statistic: its bias and error from the samples that leave one value out. */
inline Jackknife jackknife(const Vector& x, const std::function<double(const Vector&)>& statistic) {
    const long n = (long) x.size();
    const double est = statistic(x);
    Vector t(n);
    for (long i = 0; i < n; i++) {
        Vector rest;
        for (long k = 0; k < n; k++) if (k != i) rest.push_back(x[k]);
        t[i] = statistic(rest);
    }
    double mt = 0;
    for (long i = 0; i < n; i++) mt += t[i];
    mt /= n;
    double ss = 0;
    for (long i = 0; i < n; i++) ss += (t[i] - mt) * (t[i] - mt);
    return Jackknife{est, (n - 1) * (mt - est), std::sqrt((n - 1.0) / n * ss)};
}

// ====================================================================================================================
// PDF uncertainties
// ====================================================================================================================

/** Symmetric Hessian PDF uncertainty, values as X1+, X1-, X2+, X2-... */
inline double pdf_hessian_symmetric(const Vector& values) {
    double s = 0;
    for (std::size_t i = 0; i + 1 < values.size(); i += 2) {
        const double d = values[i] - values[i + 1];
        s += d * d;
    }
    return 0.5 * std::sqrt(s);
}

/** Asymmetric Hessian PDF uncertainty around the central member's value. */
inline Asymmetric pdf_hessian_asymmetric(double central, const Vector& values) {
    using namespace detail;
    double p = 0, m = 0;
    for (std::size_t i = 0; i + 1 < values.size(); i += 2) {
        const double a = values[i] - central, b = values[i + 1] - central;
        const double up = max_(0.0, max_(a, b)), dn = max_(0.0, max_(-a, -b));
        p += up * up;
        m += dn * dn;
    }
    return Asymmetric{std::sqrt(p), std::sqrt(m)};
}

/** Monte Carlo replicas: their mean, standard deviation and the central interval holding cl of them. */
inline Spread pdf_replicas(const Vector& values, double cl = ONE_SIGMA) {
    const Vector s = detail::sorted(values);
    return Spread{mean(values).value, std(values).value, quantile_sorted(s, 0.5 * (1 - cl)), quantile_sorted(s, 1 - 0.5 * (1 - cl))};
}

// ====================================================================================================================
// sWeights
// ====================================================================================================================

/** sWeights: pdf[e][k] the normalized density of species k at event e, yields[k] the fitted yields. */
inline SWeights sweights(const Matrix& pdf, const Vector& yields) {
    const std::size_t ne = pdf.size(), ns = yields.size();
    Matrix vinv = detail::zeros(ns, ns);
    Vector den(ne, 0.0);
    for (std::size_t e = 0; e < ne; e++) {
        double d = 0;
        for (std::size_t k = 0; k < ns; k++) d += yields[k] * pdf[e][k];
        den[e] = d;
        for (std::size_t i = 0; i < ns; i++)
            for (std::size_t j = 0; j < ns; j++) vinv[i][j] += pdf[e][i] * pdf[e][j] / (d * d);
    }
    const Matrix v = detail::inverse(vinv);
    if (v.empty()) throw std::invalid_argument("the species cannot be told apart: their densities are proportional");
    Matrix w = detail::zeros(ne, ns);
    for (std::size_t e = 0; e < ne; e++)
        for (std::size_t i = 0; i < ns; i++) {
            double s = 0;
            for (std::size_t j = 0; j < ns; j++) s += v[i][j] * pdf[e][j];
            w[e][i] = s / den[e];
        }
    return SWeights{w, v};
}

// ====================================================================================================================
// Fits
// ====================================================================================================================

typedef std::function<double(const Vector&)> Objective;
typedef std::function<double(double, const Vector&)> Model;

/** The Delta chi2 of a coverage cl in dof dimensions: 1 for 68.27 % in one, 2.30 in two (Delta ln L is half). */
inline double delta_chi2(double cl = ONE_SIGMA, double dof = 1) { return chi2_ppf(cl, dof); }

/** The ellipse of coverage cl of parameters i and j: its half axes and angle (0.3935 gives the one-sigma ellipse). */
inline Ellipse error_ellipse(const Matrix& cov, int i = 0, int j = 1, double cl = 0.3934693402873666) {
    const double k = std::sqrt(chi2_ppf(cl, 2));
    const double a = cov[i][i], b = cov[j][j], c = cov[i][j];
    const double mid = 0.5 * (a + b);
    const double d = std::sqrt(0.25 * (a - b) * (a - b) + c * c);
    const double l1 = mid + d, l2 = detail::max_(0.0, mid - d);
    return Ellipse{k * std::sqrt(l1), k * std::sqrt(l2), 0.5 * std::atan2(2 * c, a - b)};
}

/** A polynomial fitted to y(x) +- ey by least squares (ey empty: unit errors, the covariance scaled by chi2/ndf);
 * params with the constant first. */
inline PolyFit polyfit(const Vector& x, const Vector& y, const Vector& ey = Vector(), int degree = 1) {
    const std::size_t n = x.size(), p = (std::size_t) degree + 1;
    Matrix ata = detail::zeros(p, p);
    Vector aty(p, 0.0);
    for (std::size_t i = 0; i < n; i++) {
        const double w = ey.empty() ? 1.0 : 1 / (ey[i] * ey[i]);
        Vector row(p);
        double v = 1;
        for (std::size_t k = 0; k < p; k++) {
            row[k] = v;
            v *= x[i];
        }
        for (std::size_t a = 0; a < p; a++) {
            aty[a] += w * row[a] * y[i];
            for (std::size_t b = 0; b < p; b++) ata[a][b] += w * row[a] * row[b];
        }
    }
    Matrix cov = detail::inverse(ata);
    if (cov.empty()) throw std::invalid_argument("the fit is singular (too few distinct x)");
    const Vector params = detail::matvec(cov, aty);
    double chi2 = 0;
    for (std::size_t i = 0; i < n; i++) {
        double f = 0, v = 1;
        for (std::size_t k = 0; k < p; k++) {
            f += params[k] * v;
            v *= x[i];
        }
        const double w = ey.empty() ? 1.0 : 1 / (ey[i] * ey[i]);
        chi2 += w * (y[i] - f) * (y[i] - f);
    }
    const int ndf = (int) n - (int) p;
    if (ey.empty() && ndf > 0) {
        const double s2 = chi2 / ndf;
        for (std::size_t a = 0; a < p; a++)
            for (std::size_t b = 0; b < p; b++) cov[a][b] *= s2;
    }
    return PolyFit{params, cov, chi2, ndf, (!ey.empty() && ndf > 0) ? chi2_sf(chi2, ndf) : detail::kNaN};
}

/** A calorimeter's resolution sigma/E = a/sqrt(E) (+) b/E (+) c fitted to measurements. */
inline Resolution calorimeter_resolution(const Vector& energy, const Vector& rel_sigma, const Vector& rel_sigma_error) {
    const std::size_t n = energy.size();
    Matrix ata = detail::zeros(3, 3);
    Vector aty(3, 0.0);
    for (std::size_t i = 0; i < n; i++) {
        const double yv = rel_sigma[i] * rel_sigma[i];
        const double e = 2 * rel_sigma[i] * rel_sigma_error[i];
        const double w = 1 / (e * e);
        const double row[3] = {1 / energy[i], 1 / (energy[i] * energy[i]), 1.0};
        for (int a = 0; a < 3; a++) {
            aty[a] += w * row[a] * yv;
            for (int b = 0; b < 3; b++) ata[a][b] += w * row[a] * row[b];
        }
    }
    const Matrix cov = detail::inverse(ata);
    if (cov.empty()) throw std::invalid_argument("the resolution fit is singular (three energies at least)");
    const Vector q = detail::matvec(cov, aty);
    double chi2 = 0;
    for (std::size_t i = 0; i < n; i++) {
        const double yv = rel_sigma[i] * rel_sigma[i];
        const double e = 2 * rel_sigma[i] * rel_sigma_error[i];
        const double f = q[0] / energy[i] + q[1] / (energy[i] * energy[i]) + q[2];
        chi2 += (yv - f) * (yv - f) / (e * e);
    }
    double t[3], er[3];
    for (int k = 0; k < 3; k++) {
        t[k] = std::sqrt(detail::max_(0.0, q[k]));
        er[k] = t[k] > 0 ? std::sqrt(cov[k][k]) / (2 * t[k]) : std::sqrt(std::sqrt(cov[k][k]));
    }
    return Resolution{t[0], er[0], t[1], er[1], t[2], er[2], chi2, (int) n - 3};
}

namespace detail {

inline double default_step(double v) { return v != 0 ? 0.1 * std::fabs(v) : 0.1; }

inline Vector fit_gradient(const Objective& g, const Vector& u, const Vector& d, double fu, double errordef) {
    const std::size_t m = u.size();
    Vector grad(m, 0.0);
    const double rel = cbrt_(3 * EPS * (1 + std::fabs(fu) / errordef));
    for (std::size_t k = 0; k < m; k++) {
        const double h = max_(rel * d[k], 1e-13 * max_(1.0, std::fabs(u[k])));
        Vector p = u, q = u;
        p[k] = u[k] + h;
        q[k] = u[k] - h;
        grad[k] = (g(p) - g(q)) / (p[k] - q[k]);
    }
    return grad;
}

inline Matrix fit_metric(const Vector& d, double errordef) {
    const std::size_t m = d.size();
    Matrix h = zeros(m, m);
    for (std::size_t k = 0; k < m; k++) h[k][k] = d[k] * d[k] / (2 * errordef);
    return h;
}

inline double edm(const Vector& grad, const Matrix& v) { return 0.5 * quadratic(v, grad); }

/** 2 errordef H^-1 in the free parameters, H by the derivative's own algorithm in error-scaled coordinates; empty
 * when H is not positive definite. */
inline Matrix hesse_free(const Objective& g, const Vector& u, const Vector& d, double errordef) {
    const std::size_t m = u.size();
    Matrix value, error;
    long calls = 0;
    hessian([&g, &u, &d, m](const Vector& v) -> double {
        Vector w(m);
        for (std::size_t a = 0; a < m; a++) w[a] = u[a] + d[a] * v[a];
        return g(w);
    }, Vector(m, 0.0), Options(), value, error, calls);
    Matrix h = zeros(m, m);
    for (std::size_t a = 0; a < m; a++)
        for (std::size_t b = 0; b < m; b++) h[a][b] = value[a][b] / (d[a] * d[b]);
    if (cholesky(h).empty()) return Matrix();
    Matrix inv = inverse(h);
    if (inv.empty()) return Matrix();
    for (std::size_t a = 0; a < m; a++)
        for (std::size_t b = 0; b < m; b++) inv[a][b] *= 2 * errordef;
    symmetrize(inv);
    return inv;
}

inline Fit minimize(const Objective& f, const Vector& x0, const Vector& steps, double errordef, const std::vector<bool>& fixed,
                    bool hesse_wanted) {
    if (!(errordef > 0)) throw std::invalid_argument("errordef must be > 0 (1 for a chi2, 0.5 for a negative log-likelihood)");
    const std::size_t n = x0.size();
    std::vector<std::size_t> index;
    for (std::size_t i = 0; i < n; i++) if (fixed.empty() || !fixed[i]) index.push_back(i);
    long calls = 0;
    const Objective g = [&f, &x0, &index, &calls](const Vector& u) -> double {
        Vector x = x0;
        for (std::size_t k = 0; k < index.size(); k++) x[index[k]] = u[k];
        calls += 1;
        return f(x);
    };
    const std::size_t m = index.size();
    Vector d(m), u(m);
    for (std::size_t k = 0; k < m; k++) {
        const std::size_t i = index[k];
        u[k] = x0[i];
        d[k] = (!steps.empty() && steps[i] > 0) ? steps[i] : default_step(x0[i]);
    }
    double fu = g(u);
    if (!std::isfinite(fu)) throw std::invalid_argument("the function is not finite at the starting point");
    if (m == 0) return Fit{x0, Vector(n, 0.0), zeros(n, n), fu, 0.0, calls, true, kNaN, 0, kNaN};
    Matrix hinv = fit_metric(d, errordef);
    Vector grad = fit_gradient(g, u, d, fu, errordef);
    double e_dm = edm(grad, hinv);
    bool converged = false;
    int resets = 0, flatcount = 0;
    const long iterations = 200 + 100 * (long) m;
    for (long it = 0; it < iterations; it++) {
        if (e_dm < 1e-14 * errordef) {
            converged = true;
            break;
        }
        Vector p(m, 0.0);
        for (std::size_t a = 0; a < m; a++) {
            double s = 0;
            for (std::size_t b = 0; b < m; b++) s -= hinv[a][b] * grad[b];
            p[a] = s;
        }
        double slope = dot(grad, p);
        if (!(slope < 0)) {
            hinv = fit_metric(d, errordef);
            for (std::size_t a = 0; a < m; a++) p[a] = -hinv[a][a] * grad[a];
            slope = dot(grad, p);
            if (!(slope < 0)) break;
        }
        double alpha = 1, fnew = kNaN;
        Vector unew = u;
        bool ok = false;
        for (int ls = 0; ls < 60; ls++) {
            for (std::size_t a = 0; a < m; a++) unew[a] = u[a] + alpha * p[a];
            fnew = g(unew);
            if (std::isfinite(fnew) && fnew <= fu + 1e-4 * alpha * slope) {
                ok = true;
                break;
            }
            double nxt = 0.1 * alpha;
            if (std::isfinite(fnew)) {
                const double den = 2 * (fnew - fu - slope * alpha);
                if (den > 0) nxt = -slope * alpha * alpha / den;
            }
            alpha = max_(0.1 * alpha, min_(0.5 * alpha, nxt));
        }
        if (!ok) {
            if (resets < 2) {
                resets += 1;
                hinv = fit_metric(d, errordef);
                e_dm = edm(grad, hinv);
                continue;
            }
            break;
        }
        const Vector gnew = fit_gradient(g, unew, d, fnew, errordef);
        Vector s(m), y(m);
        for (std::size_t a = 0; a < m; a++) {
            s[a] = unew[a] - u[a];
            y[a] = gnew[a] - grad[a];
        }
        const double sy = dot(s, y);
        if (sy > 0) {
            const double rho = 1 / sy;
            const Vector hy = matvec(hinv, y);
            const double yhy = dot(y, hy);
            Matrix nxt = zeros(m, m);
            for (std::size_t a = 0; a < m; a++)
                for (std::size_t b = 0; b < m; b++)
                    nxt[a][b] = hinv[a][b] - rho * (s[a] * hy[b] + hy[a] * s[b]) + (rho * rho * yhy + rho) * s[a] * s[b];
            hinv = nxt;
        }
        const double drop = fu - fnew;
        u = unew;
        fu = fnew;
        grad = gnew;
        e_dm = edm(grad, hinv);
        for (std::size_t a = 0; a < m; a++) {
            const double e = std::sqrt(std::fabs(2 * errordef * hinv[a][a]));
            if (e > 0 && std::isfinite(e)) d[a] = e;
        }
        flatcount = drop <= 1e-15 * max_(1.0, std::fabs(fu)) ? flatcount + 1 : 0;
        if (flatcount >= 3) {
            converged = e_dm < 1e-4 * errordef;
            break;
        }
    }
    if (!converged && e_dm < 1e-4 * errordef) converged = true;
    Vector params = x0;
    for (std::size_t k = 0; k < m; k++) params[index[k]] = u[k];
    Matrix cov = zeros(n, n);
    bool valid = converged;
    Matrix cov_free;
    if (hesse_wanted) {
        cov_free = hesse_free(g, u, d, errordef);
        if (cov_free.empty()) valid = false;
    }
    if (cov_free.empty()) {
        cov_free = zeros(m, m);
        for (std::size_t a = 0; a < m; a++)
            for (std::size_t b = 0; b < m; b++) cov_free[a][b] = 2 * errordef * hinv[a][b];
    } else if (!inverse(cov_free).empty()) {
        Matrix v = zeros(m, m);
        for (std::size_t a = 0; a < m; a++)
            for (std::size_t b = 0; b < m; b++) v[a][b] = cov_free[a][b] / (2 * errordef);
        e_dm = edm(grad, v);
    }
    for (std::size_t a = 0; a < m; a++)
        for (std::size_t b = 0; b < m; b++) cov[index[a]][index[b]] = cov_free[a][b];
    Vector errors(n);
    for (std::size_t i = 0; i < n; i++) errors[i] = std::sqrt(max_(0.0, cov[i][i]));
    return Fit{params, errors, cov, fu, e_dm, calls, valid, kNaN, 0, kNaN};
}

inline Fit profile_fit(const Objective& f, const Fit& fit, int i, double v, const Vector& start, double errordef) {
    Vector x = start;
    x[i] = v;
    std::vector<bool> fixed(x.size(), false);
    fixed[i] = true;
    return minimize(f, x, fit.errors, errordef, fixed, false);
}

inline double minos_side(const Objective& f, const Fit& fit, int i, double errordef, int direction) {
    const double sigma = fit.errors[i] > 0 ? fit.errors[i] : default_step(fit.params[i]);
    const double target = std::sqrt(errordef);
    double t_a = 0, h_a = 0, t_lo = 0, h_lo = 0, t_hi = kNaN, h_hi = kNaN, t = sigma;
    Vector start = fit.params;
    for (int it = 0; it < 60; it++) {
        const Fit p = profile_fit(f, fit, i, fit.params[i] + direction * t, start, errordef);
        const double rise = p.fval - fit.fval;
        if (!std::isfinite(rise)) {
            t_hi = t;
            h_hi = kInf;
            t = 0.5 * (t_lo + t);
            continue;
        }
        start = p.params;
        if (std::fabs(rise - errordef) <= 1e-9 * errordef) return t;
        const double h = std::sqrt(max_(0.0, rise));
        if (h < target) {
            t_lo = t;
            h_lo = h;
        } else {
            t_hi = t;
            h_hi = h;
        }
        double nxt = h != h_a ? t + (target - h) * (t - t_a) / (h - h_a) : kNaN;
        if (std::isnan(t_hi)) {
            if (!(nxt > t)) nxt = 2 * t;
            nxt = min_(nxt, t + 10 * max_(sigma, t));
        } else if (!(t_lo < nxt && nxt < t_hi)) {
            nxt = std::isinf(h_hi) ? kNaN : t_lo + (target - h_lo) * (t_hi - t_lo) / (h_hi - h_lo);
            if (!(t_lo < nxt && nxt < t_hi)) nxt = 0.5 * (t_lo + t_hi);
        }
        t_a = t;
        h_a = h;
        if (std::fabs(nxt - t) <= 1e-10 * max_(sigma, t)) return nxt;
        t = nxt;
    }
    return t;
}

inline double bin_integral(const Model& model, double a, double b, const Vector& p) {
    return (model(a, p) + 4 * model(0.5 * (a + b), p) + model(b, p)) / 6 * (b - a);
}

}  // namespace detail

/** The minimum of f(params) from x0 and the covariance of its parameters. errordef: 1 for a chi2, 0.5 for a negative
 * log-likelihood; steps: the parameters' starting errors (empty: a tenth of their values). */
inline Fit minimize(const Objective& f, const Vector& x0, double errordef = 1, const Vector& steps = Vector()) {
    return detail::minimize(f, x0, steps, errordef, std::vector<bool>(), true);
}

/** The covariance at a minimum x: 2 errordef H^-1 (empty when H is not positive definite). */
inline Matrix hesse(const Objective& f, const Vector& x, double errordef = 1, const Vector& steps = Vector()) {
    Vector d(x.size());
    for (std::size_t i = 0; i < x.size(); i++) d[i] = (!steps.empty() && steps[i] > 0) ? steps[i] : detail::default_step(x[i]);
    return detail::hesse_free(f, x, d, errordef);
}

/** f minimized over the other parameters at each value of parameter i. */
inline Vector profile(const Objective& f, const Fit& fit, int i, const Vector& values, double errordef = 1) {
    Vector out;
    Vector start = fit.params;
    for (std::size_t k = 0; k < values.size(); k++) {
        const Fit p = detail::profile_fit(f, fit, i, values[k], start, errordef);
        out.push_back(p.fval);
        start = p.params;
    }
    return out;
}

/** The asymmetric errors of parameter i: where f, minimized over the others, rises by errordef. */
inline Asymmetric minos(const Objective& f, const Fit& fit, int i, double errordef = 1) {
    return Asymmetric{detail::minos_side(f, fit, i, errordef, 1), detail::minos_side(f, fit, i, errordef, -1)};
}

/** A least-squares fit of model(x, p) to y +- ey (ey empty: unit errors, the covariance scaled by chi2/ndf). */
inline Fit curve_fit(const Model& model, const Vector& x, const Vector& y, const Vector& ey, const Vector& p0) {
    const std::size_t n = x.size();
    const Objective chi2 = [&model, &x, &y, &ey, n](const Vector& p) -> double {
        double s = 0;
        for (std::size_t k = 0; k < n; k++) {
            const double r = y[k] - model(x[k], p);
            s += ey.empty() ? r * r : r * r / (ey[k] * ey[k]);
        }
        return s;
    };
    Fit fit = detail::minimize(chi2, p0, Vector(), 1.0, std::vector<bool>(), true);
    const int ndf = (int) n - (int) p0.size();
    if (ey.empty() && ndf > 0) {
        const double scale = fit.fval / ndf;
        for (std::size_t a = 0; a < fit.cov.size(); a++)
            for (std::size_t b = 0; b < fit.cov.size(); b++) fit.cov[a][b] *= scale;
        for (std::size_t a = 0; a < p0.size(); a++) fit.errors[a] = std::sqrt(detail::max_(0.0, fit.cov[a][a]));
        fit.chi2 = fit.fval;
        fit.ndf = ndf;
        fit.pvalue = detail::kNaN;
        return fit;
    }
    fit.chi2 = fit.fval;
    fit.ndf = ndf;
    fit.pvalue = ndf > 0 ? chi2_sf(fit.fval, ndf) : detail::kNaN;
    return fit;
}

/** An unbinned maximum-likelihood fit of a normalized density pdf(x, p) to the values. */
inline Fit nll_fit(const Model& pdf, const Vector& data, const Vector& p0) {
    const Objective nll = [&pdf, &data](const Vector& p) -> double {
        double s = 0;
        for (std::size_t i = 0; i < data.size(); i++) {
            const double d = pdf(data[i], p);
            if (!(d > 0)) return detail::kInf;
            s -= std::log(d);
        }
        return s;
    };
    return detail::minimize(nll, p0, Vector(), 0.5, std::vector<bool>(), true);
}

/** A binned Poisson likelihood fit of a density model(x, p) (events per unit of x) to a histogram, its chi2 twice the
 * negative log-likelihood ratio to the saturated model. */
inline Fit poisson_fit(const Model& model, const Vector& edges, const Vector& counts, const Vector& p0) {
    if (edges.size() != counts.size() + 1) throw std::invalid_argument("n bins need n + 1 edges");
    const Objective nll = [&model, &edges, &counts](const Vector& p) -> double {
        double s = 0;
        for (std::size_t k = 0; k < counts.size(); k++) {
            const double e = detail::bin_integral(model, edges[k], edges[k + 1], p);
            const double c = counts[k];
            if (c > 0) {
                if (!(e > 0)) return detail::kInf;
                s += e - c + c * std::log(c / e);
            } else {
                s += e;
            }
        }
        return s;
    };
    Fit fit = detail::minimize(nll, p0, Vector(), 0.5, std::vector<bool>(), true);
    const int dof = (int) counts.size() - (int) p0.size();
    fit.chi2 = 2 * fit.fval;
    fit.ndf = dof;
    fit.pvalue = dof > 0 ? chi2_sf(fit.chi2, dof) : detail::kNaN;
    return fit;
}

/** A fitted curve at the points xs and its error band. */
inline Band fit_band(const Model& model, const Vector& xs, const Vector& p, const Matrix& cov) {
    const std::size_t np = p.size();
    Vector d(np);
    for (std::size_t a = 0; a < np; a++) d[a] = cov[a][a] > 0 ? std::sqrt(cov[a][a]) : 0.0;
    Matrix corr = detail::zeros(np, np);
    for (std::size_t a = 0; a < np; a++)
        for (std::size_t b = 0; b < np; b++) corr[a][b] = (d[a] > 0 && d[b] > 0) ? cov[a][b] / (d[a] * d[b]) : 0.0;
    const detail::VectorFunction g = [&model, &xs, &p, &d, np](const Vector& u) -> Vector {
        Vector q(np);
        for (std::size_t a = 0; a < np; a++) q[a] = p[a] + d[a] * u[a];
        Vector out(xs.size());
        for (std::size_t i = 0; i < xs.size(); i++) out[i] = model(xs[i], q);
        return out;
    };
    const Vector u0(np, 0.0);
    const Vector y = g(u0);
    Matrix value, error;
    long calls = 0;
    detail::derivative_matrix(g, u0, Options(), value, error, calls);
    const Matrix c = detail::carry(value, corr);
    Vector e(y.size());
    for (std::size_t i = 0; i < y.size(); i++) e[i] = std::sqrt(c[i][i]);
    return Band{y, e};
}

// ====================================================================================================================
// Roots and minima of one variable
// ====================================================================================================================

namespace detail {

inline double zero(const std::function<double(double)>& f, double a, double b, double tol) {
    double fa = f(a), fb = f(b);
    if (fa == 0) return a;
    if (fb == 0) return b;
    if (std::isnan(fa) || std::isnan(fb) || (fa > 0) == (fb > 0)) return kNaN;
    double c = b, fc = fb, d = b - a, e = d;
    for (int it = 0; it < 300; it++) {
        if ((fb > 0 && fc > 0) || (fb < 0 && fc < 0)) {
            c = a;
            fc = fa;
            d = b - a;
            e = d;
        }
        if (std::fabs(fc) < std::fabs(fb)) {
            a = b;
            b = c;
            c = a;
            fa = fb;
            fb = fc;
            fc = fa;
        }
        const double tol1 = 2 * EPS * std::fabs(b) + 0.5 * tol;
        const double xm = 0.5 * (c - b);
        if (std::fabs(xm) <= tol1 || fb == 0) return b;
        if (std::fabs(e) >= tol1 && std::fabs(fa) > std::fabs(fb)) {
            const double s = fb / fa;
            double p, q;
            if (a == c) {
                p = 2 * xm * s;
                q = 1 - s;
            } else {
                const double qq = fa / fc, r = fb / fc;
                p = s * (2 * xm * qq * (qq - r) - (b - a) * (r - 1));
                q = (qq - 1) * (r - 1) * (s - 1);
            }
            if (p > 0) q = -q;
            p = std::fabs(p);
            const double min1 = 3 * xm * q - std::fabs(tol1 * q);
            const double min2 = std::fabs(e * q);
            if (2 * p < min_(min1, min2)) {
                e = d;
                d = p / q;
            } else {
                d = xm;
                e = d;
            }
        } else {
            d = xm;
            e = d;
        }
        a = b;
        fa = fb;
        b += std::fabs(d) > tol1 ? d : (xm >= 0 ? tol1 : -tol1);
        fb = f(b);
        if (std::isnan(fb)) return kNaN;
    }
    return b;
}

constexpr double kGold = 0.3819660112501051;

inline double minimum(const std::function<double(double)>& f, double a, double b, double tol) {
    const double sqrt_eps = 1.4901161193847656e-8;
    double x = a + kGold * (b - a), w = x, v = x;
    double fx = f(x), fw = fx, fv = fx;
    double d = 0, e = 0;
    for (int it = 0; it < 500; it++) {
        const double xm = 0.5 * (a + b);
        const double tol1 = sqrt_eps * std::fabs(x) + tol / 3;
        const double tol2 = 2 * tol1;
        if (std::fabs(x - xm) <= tol2 - 0.5 * (b - a)) break;
        bool golden = true;
        if (std::fabs(e) > tol1) {
            const double r = (x - w) * (fx - fv);
            double q = (x - v) * (fx - fw);
            double p = (x - v) * q - (x - w) * r;
            q = 2 * (q - r);
            if (q > 0) p = -p;
            else q = -q;
            const double etemp = e;
            e = d;
            if (std::fabs(p) < std::fabs(0.5 * q * etemp) && p > q * (a - x) && p < q * (b - x)) {
                d = p / q;
                const double u = x + d;
                if (u - a < tol2 || b - u < tol2) d = xm >= x ? tol1 : -tol1;
                golden = false;
            }
        }
        if (golden) {
            e = x >= xm ? a - x : b - x;
            d = kGold * e;
        }
        const double u = std::fabs(d) >= tol1 ? x + d : x + (d >= 0 ? tol1 : -tol1);
        const double fu = f(u);
        if (fu <= fx) {
            if (u >= x) a = x;
            else b = x;
            v = w;
            fv = fw;
            w = x;
            fw = fx;
            x = u;
            fx = fu;
        } else {
            if (u < x) a = u;
            else b = u;
            if (fu <= fw || w == x) {
                v = w;
                fv = fw;
                w = u;
                fw = fu;
            } else if (fu <= fv || v == x || v == w) {
                v = u;
                fv = fu;
            }
        }
    }
    return x;
}

inline double term(double k, double lam) {
    if (k > 0) return lam > 0 ? lam - k + k * std::log(k / lam) : kInf;
    return lam;
}

inline double fraction_above(const Vector& srt, double q) {
    std::size_t lo = 0, hi = srt.size();
    while (lo < hi) {
        const std::size_t mid = (lo + hi) / 2;
        if (srt[mid] < q) lo = mid + 1;
        else hi = mid;
    }
    return (double) (srt.size() - lo) / (double) srt.size();
}

inline double crossing(const Vector& x, const Vector& y, double alpha) {
    for (std::size_t k = 0; k + 1 < x.size(); k++) {
        if (y[k] >= alpha && y[k + 1] < alpha) {
            if (!(y[k + 1] > 0)) return x[k] + (x[k + 1] - x[k]) * (y[k] - alpha) / (y[k] - y[k + 1]);
            const double a = std::log(y[k]), c = std::log(y[k + 1]);
            return x[k] + (x[k + 1] - x[k]) * (a - std::log(alpha)) / (a - c);
        }
    }
    return kNaN;
}

}  // namespace detail

// ====================================================================================================================
// Hypothesis tests of a counting experiment in bins
// ====================================================================================================================

/** The p-value and significance of a discovery test statistic q0. */
inline Significance discovery_from_q0(double q) {
    const double z = std::sqrt(detail::max_(0.0, q));
    return Significance{z, norm_sf(z)};
}

/** CLs from q~_mu of the data and q_mu,A of the background-only Asimov data, with the expected band. */
inline Cls cls_asymptotic(double qtilde, double q_a) {
    const double sq = std::sqrt(detail::max_(0.0, qtilde)), sa = std::sqrt(detail::max_(0.0, q_a));
    double clsb, clb;
    if (qtilde <= q_a) {
        clsb = norm_sf(sq);
        clb = norm_cdf(sa - sq);
    } else {
        clsb = norm_sf((qtilde + q_a) / (2 * sa));
        clb = norm_sf((qtilde - q_a) / (2 * sa));
    }
    Vector e;
    for (int k = -2; k <= 2; k++) e.push_back(norm_sf(sa - k) / norm_cdf(k));
    return Cls{clsb / clb, clsb, clb, e};
}

/** n_i ~ Poisson(mu s_i + beta_i); a background known to +- sigma_i constrained by an auxiliary measurement
 * m_i = tau_i b_i ~ Poisson(tau_i beta_i), tau_i = b_i / sigma_i^2 (sigma_i = 0: beta_i = b_i). The backgrounds are
 * profiled in closed form. */
class CountingModel {
public:
    CountingModel(const Vector& n, const Vector& s, const Vector& b, const Vector& sigma_b = Vector())
        : n_(n), s_(s), b_(b), tau_(s.size(), 0.0), m_(s.size(), 0.0), aux_(s.size(), false), fitted_(false), mu_hat_(0),
          nll_hat_(0) {
        const std::size_t k = s.size();
        if (n.size() != k || b.size() != k || (!sigma_b.empty() && sigma_b.size() != k))
            throw std::invalid_argument("n, s, b and sigma_b need one entry per bin");
        double lo = -detail::kInf, sum_s = 0, sum_n = 0;
        for (std::size_t i = 0; i < k; i++) {
            if (n[i] < 0 || s[i] < 0 || b[i] < 0) throw std::invalid_argument("counts, signals and backgrounds are >= 0");
            const double sig = sigma_b.empty() ? 0.0 : sigma_b[i];
            if (sig > 0 && b[i] > 0) {
                aux_[i] = true;
                tau_[i] = b[i] / (sig * sig);
                m_[i] = tau_[i] * b[i];
            } else if (s[i] > 0) {
                lo = detail::max_(lo, -b[i] / s[i]);
            }
            sum_s += s[i];
            sum_n += n[i];
        }
        if (!(sum_s > 0)) throw std::invalid_argument("the signal is zero in every bin");
        mu_min_ = lo;
        scale_ = std::sqrt(sum_n + 1) / sum_s;
    }

    /** The profile negative log-likelihood of the data at mu. */
    double nll(double mu) const { return nll(mu, n_, m_); }

    /** The fitted signal strength. */
    double mu_hat() {
        if (!fitted_) {
            mu_hat_ = mu_hat(n_, m_);
            nll_hat_ = nll(mu_hat_);
            fitted_ = true;
        }
        return mu_hat_;
    }

    double q0() {
        const double mh = mu_hat();
        if (mh <= 0) return 0.0;
        return detail::max_(0.0, 2 * (nll(0.0) - nll_hat_));
    }

    double qmu(double mu) {
        const double mh = mu_hat();
        if (mh > mu) return 0.0;
        return detail::max_(0.0, 2 * (nll(mu) - nll_hat_));
    }

    double qmu_tilde(double mu) {
        const double mh = mu_hat();
        if (mh > mu) return 0.0;
        if (mh < 0) return detail::max_(0.0, 2 * (nll(mu) - nll(0.0)));
        return detail::max_(0.0, 2 * (nll(mu) - nll_hat_));
    }

    Vector asimov(double mu) const {
        Vector a(s_.size());
        for (std::size_t i = 0; i < s_.size(); i++) a[i] = mu * s_[i] + b_[i];
        return a;
    }

    Significance discovery() { return discovery_from_q0(q0()); }
    Significance discovery_expected() const { return discovery_from_q0(q0(asimov(1.0), m_)); }
    Cls cls(double mu) { return cls_asymptotic(qmu_tilde(mu), qmu_asimov(mu)); }

    Estimate mu_interval(double cl) {
        const double mh = mu_hat();
        const double cut = chi2_ppf(cl, 1);
        const double nh = nll_hat_;
        const std::function<double(double)> t = [this, nh, cut](double mu) { return 2 * (nll(mu) - nh) - cut; };
        double w = scale_, hi = mh + w;
        for (int guard = 0; t(hi) < 0 && guard < 200; guard++) {
            w *= 2;
            hi = mh + w;
        }
        const double upper = detail::zero(t, mh, hi, 1e-12 * scale_);
        w = scale_;
        double lo = detail::max_(mu_min_, mh - w);
        for (int guard = 0; t(lo) < 0 && lo > mu_min_ && guard < 200; guard++) {
            w *= 2;
            lo = detail::max_(mu_min_, mh - w);
        }
        const double lower = t(lo) < 0 ? lo : detail::zero(t, lo, mh, 1e-12 * scale_);
        return Estimate{mh, lower, upper};
    }

    Limit upper_limit(double cl) {
        const double alpha = 1 - cl;
        const double obs = limit_of([this, alpha](double mu) { return cls(mu).cls - alpha; });
        Vector expected;
        for (int k = -2; k <= 2; k++)
            expected.push_back(limit_of([this, k, alpha](double mu) {
                return norm_sf(std::sqrt(qmu_asimov(mu)) - k) / norm_cdf(k) - alpha;
            }));
        return Limit{obs, expected};
    }

    Cls cls_toys(double mu, long ntoys, std::uint64_t seed) {
        if (ntoys < 1) throw std::invalid_argument("at least one toy");
        Rng rng(seed);
        const std::vector<std::pair<Vector, Vector> > sb = toys(mu, ntoys, rng);
        const std::vector<std::pair<Vector, Vector> > bo = toys(0.0, ntoys, rng);
        Vector qsb, qb;
        for (std::size_t t = 0; t < sb.size(); t++) qsb.push_back(qmu_tilde(mu, sb[t].first, sb[t].second));
        for (std::size_t t = 0; t < bo.size(); t++) qb.push_back(qmu_tilde(mu, bo[t].first, bo[t].second));
        qsb = detail::sorted(qsb);
        qb = detail::sorted(qb);
        const double qobs = qmu_tilde(mu);
        const double clsb = detail::fraction_above(qsb, qobs), clb = detail::fraction_above(qb, qobs);
        Vector e;
        for (int k = -2; k <= 2; k++) {
            const double q = quantile_sorted(qb, norm_cdf(-k));
            const double pb = detail::fraction_above(qb, q);
            e.push_back(pb > 0 ? detail::fraction_above(qsb, q) / pb : detail::kNaN);
        }
        return Cls{clb > 0 ? clsb / clb : detail::kNaN, clsb, clb, e};
    }

    Significance discovery_toys(long ntoys, std::uint64_t seed) {
        if (ntoys < 1) throw std::invalid_argument("at least one toy");
        Rng rng(seed);
        const std::vector<std::pair<Vector, Vector> > bo = toys(0.0, ntoys, rng);
        Vector q;
        for (std::size_t t = 0; t < bo.size(); t++) q.push_back(q0(bo[t].first, bo[t].second));
        q = detail::sorted(q);
        const double p = detail::fraction_above(q, q0());
        return Significance{norm_isf(p), p};
    }

    Limit upper_limit_toys(double cl, long ntoys, std::uint64_t seed) {
        const double alpha = 1 - cl;
        const Limit asym = upper_limit(cl);
        const double centre = asym.observed > 0 ? asym.observed : asym.expected[2];
        const int points = 12;
        Vector mus(points);
        for (int k = 0; k < points; k++) mus[k] = centre * (0.2 + 2.8 * k / (points - 1.0));
        Matrix curves = detail::zeros(6, points);
        for (int k = 0; k < points; k++) {
            const Cls c = cls_toys(mus[k], ntoys, seed);
            curves[0][k] = c.cls;
            for (int e = 0; e < 5; e++) curves[e + 1][k] = c.expected[e];
        }
        const double obs = detail::crossing(mus, curves[0], alpha);
        Vector expected;
        for (int e = 0; e < 5; e++) expected.push_back(detail::crossing(mus, curves[e + 1], alpha));
        return Limit{obs, expected};
    }

private:
    double beta_hat(std::size_t i, double mu, const Vector& nn, const Vector& mm) const {
        if (!aux_[i]) return b_[i];
        const double t = tau_[i];
        const double ms = mu * s_[i];
        const double a = nn[i] + mm[i] - (1 + t) * ms;
        const double d = std::sqrt(detail::max_(0.0, a * a + 4 * (1 + t) * mm[i] * ms));
        return a >= 0 ? (a + d) / (2 * (1 + t)) : 2 * mm[i] * ms / (d - a);
    }

    double nll(double mu, const Vector& nn, const Vector& mm) const {
        double total = 0;
        for (std::size_t i = 0; i < s_.size(); i++) {
            const double beta = beta_hat(i, mu, nn, mm);
            total += detail::term(nn[i], mu * s_[i] + beta);
            if (aux_[i]) total += detail::term(mm[i], tau_[i] * beta);
        }
        return total;
    }

    double mu_hat(const Vector& nn, const Vector& mm) const {
        const std::function<double(double)> f = [this, &nn, &mm](double mu) { return nll(mu, nn, mm); };
        double sum_n = 0, sum_b = 0, sum_s = 0;
        for (std::size_t i = 0; i < s_.size(); i++) {
            sum_n += nn[i];
            sum_b += b_[i];
            sum_s += s_[i];
        }
        double w = scale_;
        double x = (sum_n - sum_b) / sum_s;
        if (x <= mu_min_) x = mu_min_ + 0.5 * w;
        double fx = f(x);
        double left = detail::max_(mu_min_, x - w), right = x + w;
        double fl = f(left), fr = f(right);
        for (int guard = 0; fl < fx && left > mu_min_ && guard < 200; guard++) {
            right = x;
            x = left;
            fx = fl;
            w *= 2;
            left = detail::max_(mu_min_, x - w);
            fl = f(left);
        }
        for (int guard = 0; fr < fx && guard < 200; guard++) {
            left = x;
            x = right;
            fx = fr;
            w *= 2;
            right = x + w;
            fr = f(right);
        }
        return detail::minimum(f, left, right, 1e-10 * scale_);
    }

    double q0(const Vector& nn, const Vector& mm) const {
        const double mh = mu_hat(nn, mm);
        if (mh <= 0) return 0.0;
        return detail::max_(0.0, 2 * (nll(0.0, nn, mm) - nll(mh, nn, mm)));
    }

    double qmu_tilde(double mu, const Vector& nn, const Vector& mm) const {
        const double mh = mu_hat(nn, mm);
        if (mh > mu) return 0.0;
        if (mh < 0) return detail::max_(0.0, 2 * (nll(mu, nn, mm) - nll(0.0, nn, mm)));
        return detail::max_(0.0, 2 * (nll(mu, nn, mm) - nll(mh, nn, mm)));
    }

    double qmu_asimov(double mu) const {
        const Vector na = asimov(0.0);
        return detail::max_(0.0, 2 * (nll(mu, na, m_) - nll(0.0, na, m_)));
    }

    double limit_of(const std::function<double(double)>& g) {
        double lo = 0, hi = detail::max_(mu_hat(), 0.0) + 2 * scale_;
        for (int guard = 0; g(hi) > 0 && guard < 300; guard++) {
            lo = hi;
            hi *= 2;
        }
        return detail::zero(g, lo, hi, 1e-10 * scale_);
    }

    std::vector<std::pair<Vector, Vector> > toys(double mu, long ntoys, Rng& rng) const {
        const std::size_t k = s_.size();
        Vector beta(k);
        for (std::size_t i = 0; i < k; i++) beta[i] = beta_hat(i, mu, n_, m_);
        std::vector<std::pair<Vector, Vector> > out;
        for (long t = 0; t < ntoys; t++) {
            Vector nn(k, 0.0), mm(k, 0.0);
            for (std::size_t i = 0; i < k; i++) {
                nn[i] = (double) rng.poisson(mu * s_[i] + beta[i]);
                mm[i] = aux_[i] ? (double) rng.poisson(tau_[i] * beta[i]) : m_[i];
            }
            out.push_back(std::make_pair(nn, mm));
        }
        return out;
    }

    Vector n_, s_, b_, tau_, m_;
    std::vector<bool> aux_;
    double mu_min_, scale_;
    bool fitted_;
    double mu_hat_, nll_hat_;
};

/** The profile negative log-likelihood at strength mu (n counts, s signal, b background +- sigma_b per bin). */
inline double profile_nll(double mu, const Vector& n, const Vector& s, const Vector& b, const Vector& sigma_b = Vector()) {
    return CountingModel(n, s, b, sigma_b).nll(mu);
}

/** The fitted signal strength and half the width of its 68.27 % profile-likelihood interval. */
inline Value fit_mu(const Vector& n, const Vector& s, const Vector& b, const Vector& sigma_b = Vector()) {
    const Estimate e = CountingModel(n, s, b, sigma_b).mu_interval(ONE_SIGMA);
    return Value{e.value, 0.5 * (e.hi - e.lo)};
}

inline double q0(const Vector& n, const Vector& s, const Vector& b, const Vector& sigma_b = Vector()) {
    return CountingModel(n, s, b, sigma_b).q0();
}

inline double qmu(double mu, const Vector& n, const Vector& s, const Vector& b, const Vector& sigma_b = Vector()) {
    return CountingModel(n, s, b, sigma_b).qmu(mu);
}

inline double qmu_tilde(double mu, const Vector& n, const Vector& s, const Vector& b, const Vector& sigma_b = Vector()) {
    return CountingModel(n, s, b, sigma_b).qmu_tilde(mu);
}

/** The observed discovery significance, asymptotic. */
inline Significance discovery(const Vector& n, const Vector& s, const Vector& b, const Vector& sigma_b = Vector()) {
    return CountingModel(n, s, b, sigma_b).discovery();
}

/** The median discovery significance expected for the signal s. */
inline Significance discovery_expected(const Vector& s, const Vector& b, const Vector& sigma_b = Vector()) {
    return CountingModel(b, s, b, sigma_b).discovery_expected();
}

/** CLs at strength mu, asymptotic, with the expected band. */
inline Cls cls(double mu, const Vector& n, const Vector& s, const Vector& b, const Vector& sigma_b = Vector()) {
    return CountingModel(n, s, b, sigma_b).cls(mu);
}

/** The upper limit on the signal strength at cl, asymptotic CLs: observed and expected (-2 .. +2 sigma). */
inline Limit upper_limit_cls(const Vector& n, const Vector& s, const Vector& b, const Vector& sigma_b = Vector(), double cl = 0.95) {
    return CountingModel(n, s, b, sigma_b).upper_limit(cl);
}

/** The profile-likelihood interval of the signal strength at cl. */
inline Estimate mu_interval(const Vector& n, const Vector& s, const Vector& b, const Vector& sigma_b = Vector(),
                            double cl = ONE_SIGMA) {
    return CountingModel(n, s, b, sigma_b).mu_interval(cl);
}

/** CLs at strength mu from pseudo-experiments. */
inline Cls cls_toys(double mu, const Vector& n, const Vector& s, const Vector& b, const Vector& sigma_b = Vector(),
                    long ntoys = 1000, std::uint64_t seed = 1) {
    return CountingModel(n, s, b, sigma_b).cls_toys(mu, ntoys, seed);
}

/** The discovery significance from pseudo-experiments of the background alone. */
inline Significance discovery_toys(const Vector& n, const Vector& s, const Vector& b, const Vector& sigma_b = Vector(),
                                   long ntoys = 1000, std::uint64_t seed = 1) {
    return CountingModel(n, s, b, sigma_b).discovery_toys(ntoys, seed);
}

/** The upper limit at cl from CLs computed with pseudo-experiments. */
inline Limit upper_limit_toys(const Vector& n, const Vector& s, const Vector& b, const Vector& sigma_b = Vector(),
                              double cl = 0.95, long ntoys = 1000, std::uint64_t seed = 1) {
    return CountingModel(n, s, b, sigma_b).upper_limit_toys(cl, ntoys, seed);
}

/** The Asimov counts mu s + b. */
inline Vector asimov(const Vector& s, const Vector& b, double mu = 0) {
    Vector a(s.size());
    for (std::size_t i = 0; i < s.size(); i++) a[i] = mu * s[i] + b[i];
    return a;
}

// ====================================================================================================================
// Flattening (Sphere's checks) and printing
// ====================================================================================================================

inline void flat_into(Vector& out, double v) { out.push_back(v); }
inline void flat_into(Vector& out, int v) { out.push_back((double) v); }
inline void flat_into(Vector& out, long v) { out.push_back((double) v); }
inline void flat_into(Vector& out, long long v) { out.push_back((double) v); }
inline void flat_into(Vector& out, unsigned long v) { out.push_back((double) v); }
inline void flat_into(Vector& out, unsigned long long v) { out.push_back((double) v); }
inline void flat_into(Vector& out, bool v) { out.push_back(v ? 1.0 : 0.0); }
template <class T> inline void flat_into(Vector& out, const std::vector<T>& v) {
    for (std::size_t i = 0; i < v.size(); i++) flat_into(out, v[i]);
}
inline void flat_into(Vector& out, const Value& r) { flat_into(out, r.value); flat_into(out, r.error); }
inline void flat_into(Vector& out, const Interval& r) { flat_into(out, r.lo); flat_into(out, r.hi); }
inline void flat_into(Vector& out, const Estimate& r) { flat_into(out, r.value); flat_into(out, r.lo); flat_into(out, r.hi); }
inline void flat_into(Vector& out, const Asymmetric& r) { flat_into(out, r.plus); flat_into(out, r.minus); }
inline void flat_into(Vector& out, const Test& r) { flat_into(out, r.statistic); flat_into(out, r.ndf); flat_into(out, r.pvalue); }
inline void flat_into(Vector& out, const Significance& r) { flat_into(out, r.z); flat_into(out, r.pvalue); }
inline void flat_into(Vector& out, const Width& r) { flat_into(out, r.width); flat_into(out, r.lo); flat_into(out, r.hi); }
inline void flat_into(Vector& out, const Limit& r) { flat_into(out, r.observed); flat_into(out, r.expected); }
inline void flat_into(Vector& out, const Cls& r) {
    flat_into(out, r.cls); flat_into(out, r.clsb); flat_into(out, r.clb);
    if (r.expected.empty()) flat_into(out, detail::kNaN);
    else flat_into(out, r.expected);
}
inline void flat_into(Vector& out, const Average& r) {
    flat_into(out, r.mean); flat_into(out, r.error); flat_into(out, r.chi2); flat_into(out, r.ndf); flat_into(out, r.pvalue);
    flat_into(out, r.scale);
}
inline void flat_into(Vector& out, const Blue& r) {
    flat_into(out, r.mean); flat_into(out, r.error); flat_into(out, r.weights); flat_into(out, r.chi2); flat_into(out, r.ndf);
    flat_into(out, r.pvalue);
}
inline void flat_into(Vector& out, const Correlation& r) {
    flat_into(out, r.r); flat_into(out, r.error); flat_into(out, r.lo); flat_into(out, r.hi); flat_into(out, r.pvalue);
}
inline void flat_into(Vector& out, const Spread& r) { flat_into(out, r.mean); flat_into(out, r.std); flat_into(out, r.lo); flat_into(out, r.hi); }
inline void flat_into(Vector& out, const Bootstrap& r) {
    flat_into(out, r.estimate); flat_into(out, r.error); flat_into(out, r.lo); flat_into(out, r.hi); flat_into(out, r.bias);
}
inline void flat_into(Vector& out, const Jackknife& r) { flat_into(out, r.estimate); flat_into(out, r.bias); flat_into(out, r.error); }
inline void flat_into(Vector& out, const Runs& r) { flat_into(out, r.runs); flat_into(out, r.expected); flat_into(out, r.z); flat_into(out, r.pvalue); }
inline void flat_into(Vector& out, const Pulls& r) {
    flat_into(out, r.mean); flat_into(out, r.mean_error); flat_into(out, r.std); flat_into(out, r.std_error); flat_into(out, r.n);
}
inline void flat_into(Vector& out, const SWeights& r) { flat_into(out, r.weights); flat_into(out, r.cov); }
inline void flat_into(Vector& out, const PolyFit& r) {
    flat_into(out, r.params); flat_into(out, r.cov); flat_into(out, r.chi2); flat_into(out, r.ndf); flat_into(out, r.pvalue);
}
inline void flat_into(Vector& out, const Resolution& r) {
    flat_into(out, r.a); flat_into(out, r.a_error); flat_into(out, r.b); flat_into(out, r.b_error); flat_into(out, r.c);
    flat_into(out, r.c_error); flat_into(out, r.chi2); flat_into(out, r.ndf);
}
inline void flat_into(Vector& out, const Ellipse& r) { flat_into(out, r.a); flat_into(out, r.b); flat_into(out, r.angle); }
inline void flat_into(Vector& out, const Description& r) {
    flat_into(out, r.n); flat_into(out, r.sum_w); flat_into(out, r.n_eff); flat_into(out, r.mean); flat_into(out, r.std);
    flat_into(out, r.rms); flat_into(out, r.skewness); flat_into(out, r.kurtosis); flat_into(out, r.min); flat_into(out, r.max);
    flat_into(out, r.median); flat_into(out, r.q16); flat_into(out, r.q84); flat_into(out, r.iqr); flat_into(out, r.mad);
    flat_into(out, r.sigma_eff);
}
inline void flat_into(Vector& out, const Band& r) { flat_into(out, r.y); flat_into(out, r.error); }
inline void flat_into(Vector& out, const Fit& r) {
    flat_into(out, r.params); flat_into(out, r.errors); flat_into(out, r.cov); flat_into(out, r.fval); flat_into(out, r.edm);
    flat_into(out, r.calls); flat_into(out, r.valid); flat_into(out, r.chi2); flat_into(out, r.ndf); flat_into(out, r.pvalue);
}
inline void flat_into(Vector& out, const Derivative& r) { flat_into(out, r.value); flat_into(out, r.error); flat_into(out, r.calls); }
inline void flat_into(Vector& out, const DerivativeVector& r) { flat_into(out, r.value); flat_into(out, r.error); flat_into(out, r.calls); }
inline void flat_into(Vector& out, const DerivativeMatrix& r) { flat_into(out, r.value); flat_into(out, r.error); flat_into(out, r.calls); }
inline void flat_into(Vector& out, const Propagated& r) { flat_into(out, r.y); flat_into(out, r.cov); }
inline void flat_into(Vector& out, const ScalarPropagated& r) { flat_into(out, r.y); flat_into(out, r.cov); }
inline void flat_into(Vector& out, const MonteCarlo& r) {
    flat_into(out, r.mean); flat_into(out, r.cov); flat_into(out, r.quantiles); flat_into(out, r.samples);
}

/** Every number of the results given, in order: structures field by field, vectors and matrices row by row. */
template <class... T> inline Vector flat(const T&... v) {
    Vector out;
    const int expand[] = {0, (flat_into(out, v), 0)...};
    (void) expand;
    return out;
}

/** The rows of numbers of a text file, one row per line; empty lines and lines starting with # are skipped. */
inline Matrix read_rows(const std::string& path) {
    std::ifstream in(path.c_str());
    if (!in) throw std::runtime_error("hepstats: cannot read " + path);
    Matrix rows;
    std::string line;
    while (std::getline(in, line)) {
        const std::size_t a = line.find_first_not_of(" \t\r");
        if (a == std::string::npos || line[a] == '#') continue;
        std::istringstream words(line);
        Vector row;
        std::string w;
        while (words >> w) row.push_back(std::strtod(w.c_str(), 0));
        rows.push_back(row);
    }
    return rows;
}

namespace detail {

inline std::string fmt(double v) {
    if (std::isnan(v)) return "NaN";
    if (std::isinf(v)) return v > 0 ? "inf" : "-inf";
    if (v == std::floor(v) && std::fabs(v) < 1e15) {
        char b[32];
        std::snprintf(b, sizeof b, "%.0f", v);
        return b;
    }
    char b[32];
    std::snprintf(b, sizeof b, "%.6g", v);
    return b;
}

inline std::string fmt(const Vector& v) {
    std::string s = "[";
    for (std::size_t i = 0; i < v.size(); i++) s += (i ? ", " : "") + fmt(v[i]);
    return s + "]";
}

}  // namespace detail

inline std::ostream& operator<<(std::ostream& o, const Value& r) { return o << detail::fmt(r.value) << " +- " << detail::fmt(r.error); }
inline std::ostream& operator<<(std::ostream& o, const Interval& r) { return o << "[" << detail::fmt(r.lo) << ", " << detail::fmt(r.hi) << "]"; }
inline std::ostream& operator<<(std::ostream& o, const Estimate& r) {
    return o << detail::fmt(r.value) << " [" << detail::fmt(r.lo) << ", " << detail::fmt(r.hi) << "]";
}
inline std::ostream& operator<<(std::ostream& o, const Asymmetric& r) { return o << "+" << detail::fmt(r.plus) << " -" << detail::fmt(r.minus); }
inline std::ostream& operator<<(std::ostream& o, const Test& r) {
    o << detail::fmt(r.statistic);
    if (!std::isnan(r.ndf)) o << " / " << detail::fmt(r.ndf);
    return o << ", p = " << detail::fmt(r.pvalue);
}
inline std::ostream& operator<<(std::ostream& o, const Significance& r) {
    return o << "Z = " << detail::fmt(r.z) << " (p = " << detail::fmt(r.pvalue) << ")";
}
inline std::ostream& operator<<(std::ostream& o, const Width& r) {
    return o << detail::fmt(r.width) << " [" << detail::fmt(r.lo) << ", " << detail::fmt(r.hi) << "]";
}
inline std::ostream& operator<<(std::ostream& o, const Limit& r) {
    o << detail::fmt(r.observed);
    if (r.expected.size() == 5)
        o << " (expected " << detail::fmt(r.expected[2]) << " [" << detail::fmt(r.expected[1]) << ", " << detail::fmt(r.expected[3]) << "])";
    return o;
}
inline std::ostream& operator<<(std::ostream& o, const Cls& r) {
    return o << "CLs = " << detail::fmt(r.cls) << " (CLs+b " << detail::fmt(r.clsb) << ", CLb " << detail::fmt(r.clb) << ")";
}
inline std::ostream& operator<<(std::ostream& o, const Average& r) {
    return o << detail::fmt(r.mean) << " +- " << detail::fmt(r.error) << "  (chi2/ndf " << detail::fmt(r.chi2) << "/" << r.ndf
             << ", S = " << detail::fmt(r.scale) << ")";
}
inline std::ostream& operator<<(std::ostream& o, const Blue& r) {
    return o << detail::fmt(r.mean) << " +- " << detail::fmt(r.error) << "  (chi2/ndf " << detail::fmt(r.chi2) << "/" << r.ndf
             << ", weights " << detail::fmt(r.weights) << ")";
}
inline std::ostream& operator<<(std::ostream& o, const Correlation& r) {
    return o << detail::fmt(r.r) << " +- " << detail::fmt(r.error) << " [" << detail::fmt(r.lo) << ", " << detail::fmt(r.hi)
             << "], p = " << detail::fmt(r.pvalue);
}
inline std::ostream& operator<<(std::ostream& o, const Spread& r) {
    return o << detail::fmt(r.mean) << " +- " << detail::fmt(r.std) << " [" << detail::fmt(r.lo) << ", " << detail::fmt(r.hi) << "]";
}
inline std::ostream& operator<<(std::ostream& o, const Bootstrap& r) {
    return o << detail::fmt(r.estimate) << " +- " << detail::fmt(r.error) << " [" << detail::fmt(r.lo) << ", " << detail::fmt(r.hi)
             << "], bias " << detail::fmt(r.bias);
}
inline std::ostream& operator<<(std::ostream& o, const Jackknife& r) {
    return o << detail::fmt(r.estimate) << " +- " << detail::fmt(r.error) << ", bias " << detail::fmt(r.bias);
}
inline std::ostream& operator<<(std::ostream& o, const Runs& r) {
    return o << r.runs << " runs (expected " << detail::fmt(r.expected) << "), Z = " << detail::fmt(r.z) << ", p = " << detail::fmt(r.pvalue);
}
inline std::ostream& operator<<(std::ostream& o, const Pulls& r) {
    return o << "pulls: mean " << detail::fmt(r.mean) << " +- " << detail::fmt(r.mean_error) << ", width " << detail::fmt(r.std)
             << " +- " << detail::fmt(r.std_error) << " (" << r.n << ")";
}
inline std::ostream& operator<<(std::ostream& o, const PolyFit& r) {
    const Vector e = r.errors();
    for (std::size_t i = 0; i < r.params.size(); i++) o << (i ? ", " : "") << "p" << i << " = " << detail::fmt(r.params[i]) << " +- " << detail::fmt(e[i]);
    return o << "  (chi2/ndf " << detail::fmt(r.chi2) << "/" << r.ndf << ")";
}
inline std::ostream& operator<<(std::ostream& o, const Resolution& r) {
    return o << "a = " << detail::fmt(r.a) << " +- " << detail::fmt(r.a_error) << ", b = " << detail::fmt(r.b) << " +- "
             << detail::fmt(r.b_error) << ", c = " << detail::fmt(r.c) << " +- " << detail::fmt(r.c_error) << "  (chi2/ndf "
             << detail::fmt(r.chi2) << "/" << r.ndf << ")";
}
inline std::ostream& operator<<(std::ostream& o, const Ellipse& r) {
    return o << "half axes " << detail::fmt(r.a) << ", " << detail::fmt(r.b) << ", angle " << detail::fmt(r.angle);
}
inline std::ostream& operator<<(std::ostream& o, const Fit& r) {
    for (std::size_t i = 0; i < r.params.size(); i++)
        o << (i ? ", " : "") << "p" << i << " = " << detail::fmt(r.params[i]) << " +- " << detail::fmt(r.errors[i]);
    o << "  (f = " << detail::fmt(r.fval);
    if (!std::isnan(r.chi2)) o << ", chi2/ndf = " << detail::fmt(r.chi2) << "/" << r.ndf;
    return o << (r.valid ? ")" : ", NOT VALID)");
}
inline std::ostream& operator<<(std::ostream& o, const Derivative& r) { return o << detail::fmt(r.value) << " +- " << detail::fmt(r.error); }
inline std::ostream& operator<<(std::ostream& o, const DerivativeVector& r) { return o << detail::fmt(r.value) << " +- " << detail::fmt(r.error); }
inline std::ostream& operator<<(std::ostream& o, const DerivativeMatrix& r) {
    for (std::size_t i = 0; i < r.value.size(); i++) o << (i ? "\n" : "") << detail::fmt(r.value[i]) << " +- " << detail::fmt(r.error[i]);
    return o;
}
inline std::ostream& operator<<(std::ostream& o, const Propagated& r) {
    o << "y = " << detail::fmt(r.y) << ", errors [";
    for (std::size_t i = 0; i < r.y.size(); i++) o << (i ? ", " : "") << detail::fmt(std::sqrt(r.cov[i][i]));
    return o << "]";
}
inline std::ostream& operator<<(std::ostream& o, const ScalarPropagated& r) {
    return o << detail::fmt(r.y) << " +- " << detail::fmt(std::sqrt(r.cov));
}
inline std::ostream& operator<<(std::ostream& o, const Description& r) {
    return o << "n " << r.n << ", mean " << r.mean << ", std " << r.std << ", median " << r.median << ", skewness " << r.skewness
             << ", kurtosis " << r.kurtosis << ", range [" << detail::fmt(r.min) << ", " << detail::fmt(r.max) << "]";
}

inline std::ostream& operator<<(std::ostream& o, const Band& r) { return o << "y " << detail::fmt(r.y) << " +- " << detail::fmt(r.error); }
inline std::ostream& operator<<(std::ostream& o, const MonteCarlo& r) {
    o << "mean " << detail::fmt(r.mean) << ", errors [";
    for (std::size_t i = 0; i < r.mean.size(); i++) o << (i ? ", " : "") << detail::fmt(std::sqrt(r.cov[i][i]));
    return o << "] (" << r.samples << " samples)";
}
inline std::ostream& operator<<(std::ostream& o, const SWeights& r) {
    return o << r.weights.size() << " events, the sWeights of " << (r.weights.empty() ? 0 : r.weights[0].size()) << " species";
}

namespace detail {
inline void put(std::ostream& o, double v) { o << fmt(v); }
inline void put(std::ostream& o, bool v) { o << (v ? "true" : "false"); }
inline void put(std::ostream& o, const Vector& v) { o << fmt(v); }
inline void put(std::ostream& o, const Matrix& m) {
    o << "[";
    for (std::size_t i = 0; i < m.size(); i++) o << (i ? ", " : "") << fmt(m[i]);
    o << "]";
}
template <class T> void put(std::ostream& o, const T& v) { o << v; }
template <class T> void put(std::ostream& o, const std::vector<T>& v) {
    for (std::size_t i = 0; i < v.size(); i++) {
        if (i) o << "\n  ";
        put(o, v[i]);
    }
}
}  // namespace detail

/** Prints "label: value" on a line of its own: a number, a vector, a matrix or any result of Hepstats. */
template <class T> void print(const std::string& label, const T& value) {
    std::ostringstream s;
    detail::put(s, value);
    std::cout << label << ": " << s.str() << std::endl;
}

}  // namespace hepstats
}  // namespace sphere

#endif  // SPHERE_HEPSTATS_HPP
