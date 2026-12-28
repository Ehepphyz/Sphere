# -*- coding: utf-8 -*-
# sphere_hepstats.py -- Hepstats for Python: the statistics and the error analyses of high-energy physics.
#
#   import sphere_hepstats as hs
#   hs.poisson_interval(3, 0.9)                  # Interval(lo=0.8177, hi=7.754)
#   d = hs.derivative(f, x)                      # d.value, d.error: the matrix of derivatives and its errors
#   hs.propagate(f, x, cov)                      # Propagated(y, cov): f(x) and its covariance
#   hs.upper_limit_cls(n, s, b, sigma_b, 0.95)   # Limit(observed, expected[-2..+2 sigma])
#
# The same functions, under the same names and with the same results, are in C++ (sphere_hepstats.hpp, namespace
# sphere::hepstats), Julia (SphereHepstats.jl) and Sphere itself (com.sphere.core.hepstats.Hepstats, in camelCase):
# the four are written with the same algorithms in the same order of operations, and ':hepstats check' holds them to
# one another. Every program Sphere starts finds this file on PYTHONPATH (SPHERE_BRIDGE_LIB); elsewhere, copy it next
# to the program or add its folder to PYTHONPATH.
#
# Plain Python 3, nothing to install. numpy is optional: numpy arrays given to derivative, gradient, hessian and
# propagate come back as numpy arrays; everything else answers floats, lists and named tuples. ':hepstats' in Sphere
# lists every function by branch; help(hs.<function>) tells the same.
from __future__ import division

import math
from collections import namedtuple

__all__ = []


def _public(f):
    __all__.append(f.__name__)
    return f


EPS = 2.220446049250313e-16
ONE_SIGMA = 0.6826894921370859
_TINY = 1e-300
_SQRT2 = 1.4142135623730951
_SQRT2PI = 2.5066282746310002
_LN_SQRT2PI = 0.9189385332046728
_INF = float("inf")
_NAN = float("nan")
__all__ += ["EPS", "ONE_SIGMA"]


def _log(v):
    if v > 0:
        return math.log(v)
    if v == 0:
        return -_INF
    return _NAN


def _log1p(v):
    if v > -1:
        return math.log1p(v)
    if v == -1:
        return -_INF
    return _NAN


def _sqrt(v):
    return math.sqrt(v) if v >= 0 else _NAN


def _exp(v):
    try:
        return math.exp(v)
    except OverflowError:
        return _INF


def _pow(a, b):
    try:
        return math.pow(a, b)
    except OverflowError:
        return _INF
    except ValueError:
        return _INF if (a == 0 and b < 0) else _NAN


def _div(a, b):
    """a / b as IEEE arithmetic does it: a zero b gives an infinity or NaN rather than an exception."""
    try:
        return a / b
    except ZeroDivisionError:
        if a != a or a == 0:
            return _NAN
        return math.copysign(_INF, a) * math.copysign(1.0, b)


def _isfinite(v):
    return not (math.isnan(v) or math.isinf(v))


def _floor(v):
    return float(math.floor(v)) if _isfinite(v) else v


def _ceil(v):
    return float(math.ceil(v)) if _isfinite(v) else v


def _sum(v):
    s = 0.0
    for t in v:
        s += t
    return s


def _max(a, b):
    if a != a or b != b:
        return _NAN
    return a if a >= b else b


def _min(a, b):
    if a != a or b != b:
        return _NAN
    return a if a <= b else b


def _cbrt(v):
    """The cube root by Newton's method in [1, 8): the four operations only, the same bits in every language."""
    v = float(v)
    if v != v or v == 0 or math.isinf(v):
        return v
    if v < 0:
        return -_cbrt(-v)
    scale = 1.0
    while v >= 8:
        v /= 8
        scale *= 2
    while v < 1:
        v *= 8
        scale /= 2
    r = 1.5
    for _ in range(8):
        r = r - (r * r * r - v) / (3 * r * r)
    return r * scale


def _vec(v):
    """A list of floats from a number, a sequence or a numpy array."""
    if v is None:
        return None
    if hasattr(v, "tolist"):
        v = v.tolist()
    if isinstance(v, (int, float)):
        return [float(v)]
    return [float(t) for t in v]


def _mat(m):
    if m is None:
        return None
    if hasattr(m, "tolist"):
        m = m.tolist()
    return [[float(t) for t in row] for row in m]


def _fmt(v):
    if v != v:
        return "NaN"
    if math.isinf(v):
        return "inf" if v > 0 else "-inf"
    if v == math.floor(v) and abs(v) < 1e15:
        return str(int(v))
    return "%.6g" % v


# ====================================================================================================================
# Results
# ====================================================================================================================

def _result(name, fields, text=None):
    base = namedtuple(name, fields)
    if text is not None:
        base.__str__ = text
    return base


Value = _result("Value", "value error", lambda r: _fmt(r.value) + " ± " + _fmt(r.error))
Interval = _result("Interval", "lo hi", lambda r: "[" + _fmt(r.lo) + ", " + _fmt(r.hi) + "]")
Estimate = _result("Estimate", "value lo hi", lambda r: _fmt(r.value) + " [" + _fmt(r.lo) + ", " + _fmt(r.hi) + "]")
Asymmetric = _result("Asymmetric", "plus minus", lambda r: "+" + _fmt(r.plus) + " -" + _fmt(r.minus))
Test = _result("Test", "statistic ndf pvalue",
               lambda r: _fmt(r.statistic) + ("" if r.ndf != r.ndf else " / " + _fmt(r.ndf)) + ", p = " + _fmt(r.pvalue))
Significance = _result("Significance", "z pvalue", lambda r: "Z = " + _fmt(r.z) + " (p = " + _fmt(r.pvalue) + ")")
Width = _result("Width", "width lo hi", lambda r: _fmt(r.width) + " [" + _fmt(r.lo) + ", " + _fmt(r.hi) + "]")
Limit = _result("Limit", "observed expected",
                lambda r: _fmt(r.observed) + " (expected " + _fmt(r.expected[2]) + " [" + _fmt(r.expected[1]) + ", "
                + _fmt(r.expected[3]) + "])")
Cls = _result("Cls", "cls clsb clb expected",
              lambda r: "CLs = " + _fmt(r.cls) + " (CLs+b " + _fmt(r.clsb) + ", CLb " + _fmt(r.clb) + ")")
Average = _result("Average", "mean error chi2 ndf pvalue scale",
                  lambda r: _fmt(r.mean) + " ± " + _fmt(r.error) + "  (chi2/ndf " + _fmt(r.chi2) + "/" + str(r.ndf)
                  + ", S = " + _fmt(r.scale) + ")")
Blue = _result("Blue", "mean error weights chi2 ndf pvalue",
               lambda r: _fmt(r.mean) + " ± " + _fmt(r.error) + "  (chi2/ndf " + _fmt(r.chi2) + "/" + str(r.ndf) + ")")
Correlation = _result("Correlation", "r error lo hi pvalue",
                      lambda r: _fmt(r.r) + " ± " + _fmt(r.error) + " [" + _fmt(r.lo) + ", " + _fmt(r.hi) + "], p = "
                      + _fmt(r.pvalue))
Spread = _result("Spread", "mean std lo hi")
Bootstrap = _result("Bootstrap", "estimate error lo hi bias")
Jackknife = _result("Jackknife", "estimate bias error")
Runs = _result("Runs", "runs expected z pvalue")
Pulls = _result("Pulls", "mean mean_error std std_error n")
SWeights = _result("SWeights", "weights cov")
Resolution = _result("Resolution", "a a_error b b_error c c_error chi2 ndf")
Ellipse = _result("Ellipse", "a b angle")
Description = _result("Description", "n sum_w n_eff mean std rms skewness kurtosis min max median q16 q84 iqr mad "
                                     "sigma_eff")
Band = _result("Band", "y error")
Propagated = _result("Propagated", "y cov")
MonteCarlo = _result("MonteCarlo", "mean cov quantiles samples")


class PolyFit(namedtuple("PolyFit", "params cov chi2 ndf pvalue")):
    __slots__ = ()

    @property
    def errors(self):
        return [_sqrt(self.cov[i][i]) for i in range(len(self.params))]


class Fit(namedtuple("Fit", "params errors cov fval edm calls valid chi2 ndf pvalue")):
    __slots__ = ()

    def __str__(self):
        s = ", ".join("p%d = %s ± %s" % (i, _fmt(self.params[i]), _fmt(self.errors[i])) for i in range(len(self.params)))
        s += "  (f = " + _fmt(self.fval)
        if self.chi2 == self.chi2:
            s += ", chi2/ndf = " + _fmt(self.chi2) + "/" + str(self.ndf)
        return s + (")" if self.valid else ", NOT VALID)")


class Derivative(tuple):
    """(value, error) of a derivative; .calls is how many times the function was called."""

    def __new__(cls, value, error, calls):
        t = tuple.__new__(cls, (value, error))
        t.calls = calls
        return t

    value = property(lambda self: self[0])
    error = property(lambda self: self[1])

    def __repr__(self):
        return "Derivative(value=%r, error=%r)" % (self[0], self[1])


__all__ += ["Value", "Interval", "Estimate", "Asymmetric", "Test", "Significance", "Width", "Limit", "Cls", "Average",
            "Blue", "Correlation", "Spread", "Bootstrap", "Jackknife", "Runs", "Pulls", "SWeights", "Resolution",
            "Ellipse", "Description", "Band", "Propagated", "MonteCarlo", "PolyFit", "Fit", "Derivative"]


# ====================================================================================================================
# Special functions and distributions
# ====================================================================================================================

_LANCZOS = (0.99999999999980993, 676.5203681218851, -1259.1392167224028, 771.32342877765313, -176.61502916214059,
            12.507343278686905, -0.13857109526572012, 9.9843695780195716e-6, 1.5056327351493116e-7)


@_public
def lgamma(x):
    """ln|Γ(x)|."""
    x = float(x)
    if x != x:
        return _NAN
    if math.isinf(x):
        return _INF
    if x <= 0 and x == math.floor(x):
        return _INF
    if x < 0.5:
        return _log(math.pi / abs(math.sin(math.pi * x))) - lgamma(1 - x)
    if x == 1 or x == 2:
        return 0.0
    z = x - 1
    a = _LANCZOS[0]
    t = z + 7.5
    for i in range(1, 9):
        a += _LANCZOS[i] / (z + i)
    return _LN_SQRT2PI + (z + 0.5) * _log(t) - t + _log(a)


def _lbeta(a, b):
    return lgamma(a) + lgamma(b) - lgamma(a + b)


def _max_iterations(a):
    return int(_min(10000000, 1000 + 50 * _sqrt(abs(a))))


@_public
def gamma_p(a, x):
    """The regularized lower incomplete gamma function P(a, x)."""
    a = float(a)
    x = float(x)
    if a != a or x != x or a <= 0 or x < 0:
        return _NAN
    if x == 0:
        return 0.0
    if math.isinf(x):
        return 1.0
    if x < a + 1:
        return _gamma_series(a, x)
    return 1 - _gamma_fraction(a, x)


@_public
def gamma_q(a, x):
    """The regularized upper incomplete gamma function Q(a, x) = 1 - P(a, x)."""
    a = float(a)
    x = float(x)
    if a != a or x != x or a <= 0 or x < 0:
        return _NAN
    if x == 0:
        return 1.0
    if math.isinf(x):
        return 0.0
    if x < a + 1:
        return 1 - _gamma_series(a, x)
    return _gamma_fraction(a, x)


def _gamma_series(a, x):
    ap = a
    dl = 1 / a
    s = dl
    mx = _max_iterations(a)
    for _ in range(mx):
        ap += 1
        dl *= x / ap
        s += dl
        if abs(dl) < abs(s) * EPS:
            break
    return s * _exp(-x + a * _log(x) - lgamma(a))


def _gamma_fraction(a, x):
    b = x + 1 - a
    c = 1 / _TINY
    d = 1 / b
    h = d
    mx = _max_iterations(a)
    for i in range(1, mx + 1):
        an = -i * (i - a)
        b += 2
        d = an * d + b
        if abs(d) < _TINY:
            d = _TINY
        c = b + an / c
        if abs(c) < _TINY:
            c = _TINY
        d = 1 / d
        de = d * c
        h *= de
        if abs(de - 1) < EPS:
            break
    return _exp(-x + a * _log(x) - lgamma(a)) * h


@_public
def gamma_p_inv(a, p):
    """The x with P(a, x) = p."""
    a = float(a)
    p = float(p)
    if a != a or p != p or a <= 0 or p < 0 or p > 1:
        return _NAN
    if p == 0:
        return 0.0
    if p == 1:
        return _INF
    return _gamma_inverse(a, p, 1 - p, p <= 0.5)


@_public
def gamma_q_inv(a, q):
    """The x with Q(a, x) = q."""
    a = float(a)
    q = float(q)
    if a != a or q != q or a <= 0 or q < 0 or q > 1:
        return _NAN
    if q == 1:
        return 0.0
    if q == 0:
        return _INF
    return _gamma_inverse(a, 1 - q, q, q > 0.5)


def _gamma_inverse(a, p, q, lower):
    if a > 1:
        z = -norm_isf(p) if lower else norm_isf(q)
        t = 1 / (9 * a)
        w = 1 - t + z * _sqrt(t)
        x = a * w * w * w
        if x <= 0:
            x = _exp((_log(_max(p, _TINY)) + lgamma(a + 1)) / a)
    else:
        t = 1 - a * (0.253 + a * 0.12)
        x = _pow(p / t, 1 / a) if p < t else 1 - _log1p(-(p - t) / (1 - t))
        if not (x > 0) or math.isinf(x):
            x = _pow(p * _exp(lgamma(a + 1)), 1 / a) if lower else 1.0
    if not (x > 0) or math.isinf(x):
        x = a
    lo = 0.0
    hi = _INF
    lg = lgamma(a)
    for _ in range(400):
        f = gamma_p(a, x) - p if lower else q - gamma_q(a, x)
        if f == 0:
            return x
        if f < 0:
            lo = x
        else:
            hi = x
        dens = _exp((a - 1) * _log(x) - x - lg)
        nxt = x - f / dens if (dens > 0 and _isfinite(dens)) else _NAN
        if not (lo < nxt < hi) or nxt != nxt:
            nxt = _max(2 * x, x + 1) if math.isinf(hi) else (_sqrt(lo * hi) if lo > 0 else 0.5 * hi)
            if lo > 0 and hi / lo < 4:
                nxt = 0.5 * (lo + hi)
        if abs(nxt - x) <= 4 * EPS * abs(nxt):
            return nxt
        if _isfinite(hi) and hi - lo <= 4 * EPS * hi:
            return 0.5 * (lo + hi)
        x = nxt
    return x


@_public
def beta_i(a, b, x):
    """The regularized incomplete beta function I_x(a, b)."""
    a = float(a)
    b = float(b)
    x = float(x)
    if a != a or b != b or x != x or a <= 0 or b <= 0:
        return _NAN
    if x <= 0:
        return 0.0
    if x >= 1:
        return 1.0
    if x < (a + 1) / (a + b + 2):
        return _beta_front(a, b, x) * _beta_fraction(a, b, x) / a
    return 1 - _beta_front(b, a, 1 - x) * _beta_fraction(b, a, 1 - x) / b


def _beta_ic(a, b, x):
    if a != a or b != b or x != x or a <= 0 or b <= 0:
        return _NAN
    if x <= 0:
        return 1.0
    if x >= 1:
        return 0.0
    if x < (a + 1) / (a + b + 2):
        return 1 - _beta_front(a, b, x) * _beta_fraction(a, b, x) / a
    return _beta_front(b, a, 1 - x) * _beta_fraction(b, a, 1 - x) / b


def _beta_front(a, b, x):
    return _exp(a * _log(x) + b * _log1p(-x) - _lbeta(a, b))


def _beta_fraction(a, b, x):
    qab = a + b
    qap = a + 1
    qam = a - 1
    c = 1.0
    d = 1 - qab * x / qap
    if abs(d) < _TINY:
        d = _TINY
    d = 1 / d
    h = d
    mx = _max_iterations(_max(a, b))
    for m in range(1, mx + 1):
        m2 = 2 * m
        aa = m * (b - m) * x / ((qam + m2) * (a + m2))
        d = 1 + aa * d
        if abs(d) < _TINY:
            d = _TINY
        c = 1 + aa / c
        if abs(c) < _TINY:
            c = _TINY
        d = 1 / d
        h *= d * c
        aa = -(a + m) * (qab + m) * x / ((a + m2) * (qap + m2))
        d = 1 + aa * d
        if abs(d) < _TINY:
            d = _TINY
        c = 1 + aa / c
        if abs(c) < _TINY:
            c = _TINY
        d = 1 / d
        de = d * c
        h *= de
        if abs(de - 1) < EPS:
            break
    return h


@_public
def beta_i_inv(a, b, p):
    """The x with I_x(a, b) = p."""
    a = float(a)
    b = float(b)
    p = float(p)
    if a != a or b != b or p != p or a <= 0 or b <= 0 or p < 0 or p > 1:
        return _NAN
    if p == 0:
        return 0.0
    if p == 1:
        return 1.0
    if p > 0.5:
        return 1 - _beta_inverse_lower(b, a, 1 - p)
    return _beta_inverse_lower(a, b, p)


def _beta_inverse_lower(a, b, p):
    if a >= 1 and b >= 1:
        z = norm_isf(p)
        r = (z * z - 3) / 6
        s = 1 / (2 * a - 1)
        t = 1 / (2 * b - 1)
        h = 2 / (s + t)
        w = z * _sqrt(h + r) / h - (t - s) * (r + 5.0 / 6 - 2 / (3 * h))
        x = a / (a + b * _exp(2 * w))
    else:
        lna = _log(a / (a + b))
        lnb = _log(b / (a + b))
        t = _exp(a * lna) / a
        u = _exp(b * lnb) / b
        w = t + u
        x = _pow(a * w * p, 1 / a) if p < t / w else 1 - _pow(b * w * (1 - p), 1 / b)
    if not (0 < x < 1):
        x = 0.5
    lo = 0.0
    hi = 1.0
    lb = _lbeta(a, b)
    for _ in range(400):
        f = beta_i(a, b, x) - p
        if f == 0:
            return x
        if f < 0:
            lo = x
        else:
            hi = x
        dens = _exp((a - 1) * _log(x) + (b - 1) * _log1p(-x) - lb)
        nxt = x - f / dens if (dens > 0 and _isfinite(dens)) else _NAN
        if nxt != nxt or not (lo < nxt < hi):
            nxt = _sqrt(lo * hi) if (lo > 0 and hi / lo > 16) else 0.5 * (lo + hi)
        if abs(nxt - x) <= 4 * EPS * abs(nxt):
            return nxt
        if hi - lo <= 4 * EPS * hi:
            return 0.5 * (lo + hi)
        x = nxt
    return x


@_public
def erf(x):
    """The error function."""
    x = float(x)
    if x != x:
        return _NAN
    xx = x * x
    if xx < 1.5:
        v = 0.0 if xx == 0 else _gamma_series(0.5, xx)
        return -v if x < 0 else v
    v = 1 - _gamma_fraction(0.5, xx)
    return -v if x < 0 else v


@_public
def erfc(x):
    """The complementary error function 1 - erf(x), accurate in its tail."""
    x = float(x)
    if x != x:
        return _NAN
    if x == _INF:
        return 0.0
    if x == -_INF:
        return 2.0
    xx = x * x
    if xx < 1.5:
        v = 0.0 if xx == 0 else _gamma_series(0.5, xx)
        return 1 + v if x < 0 else 1 - v
    if xx > 1e6:
        return 0.0 if x > 0 else 2.0
    v = _gamma_fraction(0.5, xx)
    return 2 - v if x < 0 else v


@_public
def norm_pdf(x):
    """The standard normal density."""
    x = float(x)
    return _exp(-0.5 * x * x) / _SQRT2PI


@_public
def norm_cdf(x):
    """Φ(x)."""
    return 0.5 * erfc(-float(x) / _SQRT2)


@_public
def norm_sf(x):
    """1 - Φ(x), accurate far in the upper tail."""
    return 0.5 * erfc(float(x) / _SQRT2)


_QA = (-3.969683028665376e+01, 2.209460984245205e+02, -2.759285104469687e+02, 1.383577518672690e+02,
       -3.066479806614716e+01, 2.506628277459239e+00)
_QB = (-5.447609879822406e+01, 1.615858368580409e+02, -1.556989798598866e+02, 6.680131188771972e+01,
       -1.328068155288572e+01)
_QC = (-7.784894002430293e-03, -3.223964580411365e-01, -2.400758277161838e+00, -2.549732539343734e+00,
       4.374664141464968e+00, 2.938163982698783e+00)
_QD = (7.784695709041462e-03, 3.224671290700398e-01, 2.445134137142996e+00, 3.754408661907416e+00)


def _norm_lower_quantile(p):
    if p < 0.02425:
        q = _sqrt(-2 * _log(p))
        x = ((((((_QC[0] * q + _QC[1]) * q + _QC[2]) * q + _QC[3]) * q + _QC[4]) * q + _QC[5])
             / ((((_QD[0] * q + _QD[1]) * q + _QD[2]) * q + _QD[3]) * q + 1))
    else:
        q = p - 0.5
        r = q * q
        x = ((((((_QA[0] * r + _QA[1]) * r + _QA[2]) * r + _QA[3]) * r + _QA[4]) * r + _QA[5]) * q
             / (((((_QB[0] * r + _QB[1]) * r + _QB[2]) * r + _QB[3]) * r + _QB[4]) * r + 1))
    for _ in range(2):
        e = norm_cdf(x) - p
        u = e * _SQRT2PI * _exp(0.5 * x * x)
        nxt = x - u / (1 + 0.5 * x * u)
        if not _isfinite(nxt):
            break
        x = nxt
    return x


@_public
def norm_ppf(p):
    """The quantile Φ^-1(p)."""
    p = float(p)
    if p != p or p < 0 or p > 1:
        return _NAN
    if p == 0:
        return -_INF
    if p == 1:
        return _INF
    if p > 0.5:
        return -_norm_lower_quantile(1 - p)
    return _norm_lower_quantile(p)


@_public
def norm_isf(q):
    """The x with 1 - Φ(x) = q, accurate for the smallest p-values."""
    q = float(q)
    if q != q or q < 0 or q > 1:
        return _NAN
    if q == 0:
        return _INF
    if q == 1:
        return -_INF
    if q > 0.5:
        return _norm_lower_quantile(1 - q)
    return -_norm_lower_quantile(q)


@_public
def chi2_pdf(x, k):
    """The χ² density of k degrees of freedom."""
    x = float(x)
    k = float(k)
    if x < 0:
        return 0.0
    if x == 0:
        return 0.5 if k == 2 else (_INF if k < 2 else 0.0)
    return _exp((0.5 * k - 1) * _log(x) - 0.5 * x - 0.5 * k * _log(2) - lgamma(0.5 * k))


@_public
def chi2_cdf(x, k):
    return 0.0 if x <= 0 else gamma_p(0.5 * k, 0.5 * x)


@_public
def chi2_sf(x, k):
    """The p-value of a χ²: P(X >= x)."""
    return 1.0 if x <= 0 else gamma_q(0.5 * k, 0.5 * x)


@_public
def chi2_ppf(p, k):
    return 2 * gamma_p_inv(0.5 * k, p)


@_public
def chi2_isf(q, k):
    return 2 * gamma_q_inv(0.5 * k, q)


@_public
def t_cdf(t, nu):
    """Student's t distribution of nu degrees of freedom."""
    t = float(t)
    nu = float(nu)
    if t != t or nu != nu or nu <= 0:
        return _NAN
    if math.isinf(t):
        return 1.0 if t > 0 else 0.0
    t2 = t * t
    if nu < t2:
        tail = 0.5 * beta_i(0.5 * nu, 0.5, nu / (nu + t2))
    else:
        tail = 0.5 * _beta_ic(0.5, 0.5 * nu, t2 / (nu + t2))
    return 1 - tail if t > 0 else tail


@_public
def t_ppf(p, nu):
    p = float(p)
    nu = float(nu)
    if p != p or nu != nu or nu <= 0 or p < 0 or p > 1:
        return _NAN
    if p == 0:
        return -_INF
    if p == 1:
        return _INF
    if p == 0.5:
        return 0.0
    tail = p if p < 0.5 else 1 - p
    y = 2 * tail
    if y < 0.5:
        x = beta_i_inv(0.5 * nu, 0.5, y)
        t2 = nu * (1 - x) / x
    else:
        z = beta_i_inv(0.5, 0.5 * nu, 1 - y)
        t2 = nu * z / (1 - z)
    t = _sqrt(t2)
    return -t if p < 0.5 else t


@_public
def poisson_pmf(k, mu):
    k = float(k)
    mu = float(mu)
    if k < 0 or k != _floor(k) or mu < 0:
        return _NAN if mu < 0 else 0.0
    if mu == 0:
        return 1.0 if k == 0 else 0.0
    return _exp(k * _log(mu) - mu - lgamma(k + 1))


@_public
def poisson_cdf(k, mu):
    """P(N <= k | mu)."""
    k = float(k)
    mu = float(mu)
    if k != k or mu != mu or mu < 0:
        return _NAN
    if k < 0:
        return 0.0
    kk = _floor(k)
    if mu == 0:
        return 1.0
    return gamma_q(kk + 1, mu)


@_public
def poisson_sf(k, mu):
    """P(N > k | mu)."""
    k = float(k)
    mu = float(mu)
    if k != k or mu != mu or mu < 0:
        return _NAN
    if k < 0:
        return 1.0
    kk = _floor(k)
    if mu == 0:
        return 0.0
    return gamma_p(kk + 1, mu)


@_public
def poisson_ppf(p, mu):
    """The smallest n with P(N <= n | mu) >= p."""
    p = float(p)
    mu = float(mu)
    if p != p or p < 0 or p > 1 or mu < 0:
        return _NAN
    if mu == 0:
        return 0.0
    if p == 1:
        return _INF
    n = _max(0.0, _floor(mu + _sqrt(mu) * norm_ppf(p) - 1))
    while n > 0 and poisson_cdf(n - 1, mu) >= p:
        n -= 1
    while poisson_cdf(n, mu) < p:
        n += 1
    return n


@_public
def binom_pmf(k, n, p):
    k = float(k)
    n = float(n)
    p = float(p)
    if k < 0 or k > n or k != _floor(k):
        return 0.0
    if p == 0:
        return 1.0 if k == 0 else 0.0
    if p == 1:
        return 1.0 if k == n else 0.0
    return _exp(lgamma(n + 1) - lgamma(k + 1) - lgamma(n - k + 1) + k * _log(p) + (n - k) * _log1p(-p))


@_public
def binom_cdf(k, n, p):
    """P(K <= k | n, p)."""
    k = float(k)
    n = float(n)
    p = float(p)
    if k < 0:
        return 0.0
    kk = _floor(k)
    if kk >= n:
        return 1.0
    if p <= 0:
        return 1.0
    if p >= 1:
        return 0.0
    return beta_i(n - kk, kk + 1, 1 - p)


@_public
def binom_sf(k, n, p):
    """P(K > k | n, p)."""
    k = float(k)
    n = float(n)
    p = float(p)
    if k < 0:
        return 1.0
    kk = _floor(k)
    if kk >= n:
        return 0.0
    if p <= 0:
        return 0.0
    if p >= 1:
        return 1.0
    return beta_i(kk + 1, n - kk, p)


@_public
def breit_wigner_pdf(x, mean=0.0, gamma=1.0):
    """The Breit-Wigner density of a mean and a full width at half maximum gamma."""
    d = float(x) - mean
    return 0.5 * gamma / (math.pi * (d * d + 0.25 * gamma * gamma))


@_public
def landau_pdf(x, loc=0.0, scale=1.0):
    """The Landau density, highest at loc - 0.22278 scale. It is the inverse Laplace transform of s^s: summed along a
    parabola through the saddle point of the integrand, and far above, where that would subtract nearly equal numbers,
    along the cut. Equal steps converge exponentially on both: a few dozen of them give fourteen digits."""
    scale = float(scale)
    if not scale > 0:
        return _NAN
    v = (float(x) - loc) / scale
    if v != v:
        return _NAN
    if v < 1:
        m = max(_exp(-1 - v), 0.5)
        if m > 740:
            return 0.0
        q = -1.0 if m > 0.5 else math.log(0.5) + v
        h = min(0.14, 0.3 / math.sqrt(m))
        s = 0.5
        for k in range(1, 101):
            t = k * h
            a = math.atan(t)
            l = math.log1p(t * t)
            size = m * ((1 - t * t) * l - q * t * t - 4 * t * a)
            if size < -38:
                break
            turn = 2 * m * ((1 - t * t) * a + t * (q + l))
            s += math.exp(size) * (math.cos(turn) - t * math.sin(turn))
        return 2 * m * math.exp(q * m) * h * s / (math.pi * scale)
    if v == _INF:
        return 0.0
    s = 0.0
    for k in range(-30, 39):
        w = 0.1 * k
        e = math.exp(-w)
        t = math.exp(w - e) / v
        s += math.exp(-t * (_log(t) + v)) * math.sin(math.pi * t) * t * (1 + e) if t > 0 else 0.0
    return 0.1 * s / (math.pi * scale)


_NODES = 0.49159024944872637  # the step that thirteen nodes of a Gaussian want: the square root of pi/13


def _blurred(a, b):
    """The real part of exp(-z^2) erfc(-iz) at z = a + ib, a and b positive: a Gaussian seen through a Breit-Wigner. The
    integral by equal steps, whose nodes are taken halfway when they fall too near the pole, plus what the pole adds."""
    h = _NODES
    f = a / h - _floor(a / h)
    half = b >= a or f < 0.25 or f > 0.75
    s = 0.0
    for k in range(13):
        t = (k + 0.5 if half else k) * h
        d = a * a - b * b - t * t
        term = math.exp(-t * t) * (a * a + b * b + t * t) / (d * d + 4 * a * a * b * b)
        s += term if half or k > 0 else 0.5 * term
    s = 2 * h * b / math.pi * s
    if b < math.pi / h:
        e = math.exp(2 * math.pi * b / h)
        g = e if half else -e
        c = 2 * math.pi * a / h
        u = 2 * a * b
        s += 2 * _exp(b * b - a * a) * (math.cos(u) + g * math.cos(c - u)) / (1 + 2 * g * math.cos(c) + e * e)
    return s


@_public
def voigt_pdf(x, sigma, gamma):
    """The Voigt density at a distance x from its centre: a Breit-Wigner of full width gamma seen with a Gaussian
    resolution sigma (either may be 0)."""
    x, sigma, gamma = float(x), float(sigma), float(gamma)
    if not (sigma >= 0 and gamma >= 0 and sigma + gamma > 0) or x != x:
        return _NAN
    if sigma == 0:
        return breit_wigner_pdf(x, 0.0, gamma)
    if not _isfinite(x):
        return 0.0
    return _blurred(abs(x) / (sigma * _SQRT2), 0.5 * gamma / (sigma * _SQRT2)) / (sigma * _SQRT2PI)


@_public
def crystalball_pdf(x, mean, sigma, alpha, n):
    """The Crystal Ball density: a Gaussian whose tail, beyond alpha standard deviations below the mean (above it when
    alpha is negative), goes down as the power n > 1."""
    x, sigma, alpha, n = float(x), float(sigma), float(alpha), float(n)
    if not (sigma > 0 and n > 1 and alpha != 0):
        return _NAN
    a = abs(alpha)
    t = (mean - x if alpha < 0 else x - mean) / sigma
    tail = n / a / (n - 1) * _exp(-0.5 * a * a)
    core = 0.5 * _SQRT2PI * (1 + erf(a / _SQRT2))
    v = _exp(-0.5 * t * t) if t > -a else _exp(-0.5 * a * a) * _pow(n / a / (n / a - a - t), n)
    return v / (sigma * (tail + core))


@_public
def kolmogorov_sf(lam):
    """The Kolmogorov distribution's survival function P(K > lambda)."""
    lam = float(lam)
    if lam != lam:
        return _NAN
    if lam <= 0:
        return 1.0
    if lam < 1.18:
        y = _exp(-math.pi * math.pi / (8 * lam * lam))
        s = 0.0
        j = 1
        while True:
            term = _pow(y, (2 * j - 1) * (2 * j - 1))
            s += term
            j += 1
            if not (term > EPS * s and j < 100):
                break
        return 1 - _SQRT2PI / lam * s
    s = 0.0
    sign = 1.0
    for j in range(1, 100):
        term = _exp(-2.0 * j * j * lam * lam)
        s += sign * term
        sign = -sign
        if term < EPS * abs(s):
            break
    return _max(0.0, _min(1.0, 2 * s))


@_public
def p_to_z(p):
    """The one-sided significance of a p-value: Z = Φ^-1(1 - p)."""
    return norm_isf(p)


@_public
def z_to_p(z):
    """The one-sided p-value of a significance: p = 1 - Φ(Z)."""
    return norm_sf(z)


@_public
def p_to_z_two_sided(p):
    return norm_isf(0.5 * p)


@_public
def z_to_p_two_sided(z):
    return 2 * norm_sf(abs(z))


def _z_of(cl):
    return norm_isf(0.5 * (1 - cl))


# ====================================================================================================================
# Linear algebra
# ====================================================================================================================

def _copy(a):
    return [list(r) for r in a]


def _identity(n):
    return [[1.0 if i == j else 0.0 for j in range(n)] for i in range(n)]


def _diag(d):
    n = len(d)
    return [[d[i] if i == j else 0.0 for j in range(n)] for i in range(n)]


def _transpose(a):
    if not a:
        return []
    return [[a[i][j] for i in range(len(a))] for j in range(len(a[0]))]


def _matmul(a, b):
    n = len(a)
    k = len(b)
    m = len(b[0]) if k else 0
    c = [[0.0] * m for _ in range(n)]
    for i in range(n):
        for j in range(m):
            s = 0.0
            for l in range(k):
                s += a[i][l] * b[l][j]
            c[i][j] = s
    return c


def _matvec(a, x):
    y = [0.0] * len(a)
    for i in range(len(a)):
        s = 0.0
        for j in range(len(x)):
            s += a[i][j] * x[j]
        y[i] = s
    return y


def _dot(a, b):
    s = 0.0
    for i in range(len(a)):
        s += a[i] * b[i]
    return s


def _quadratic(a, x):
    s = 0.0
    for i in range(len(x)):
        r = 0.0
        for j in range(len(x)):
            r += a[i][j] * x[j]
        s += x[i] * r
    return s


def _cholesky(c):
    n = len(c)
    l = [[0.0] * n for _ in range(n)]
    for i in range(n):
        for j in range(i + 1):
            s = c[i][j]
            for k in range(j):
                s -= l[i][k] * l[j][k]
            if i == j:
                if not (s > 0):
                    return None
                l[i][i] = _sqrt(s)
            else:
                l[i][j] = s / l[j][j]
    return l


def _inverse(a):
    n = len(a)
    m = _copy(a)
    inv = _identity(n)
    for col in range(n):
        pivot = col
        for r in range(col + 1, n):
            if abs(m[r][col]) > abs(m[pivot][col]):
                pivot = r
        if m[pivot][col] == 0 or not _isfinite(m[pivot][col]):
            return None
        if pivot != col:
            m[pivot], m[col] = m[col], m[pivot]
            inv[pivot], inv[col] = inv[col], inv[pivot]
        d = m[col][col]
        for c in range(n):
            m[col][c] /= d
            inv[col][c] /= d
        for r in range(n):
            if r == col:
                continue
            f = m[r][col]
            if f == 0:
                continue
            for c in range(n):
                m[r][c] -= f * m[col][c]
                inv[r][c] -= f * inv[col][c]
    return inv


def _symmetrize(a):
    for i in range(len(a)):
        for j in range(i + 1, len(a)):
            s = 0.5 * (a[i][j] + a[j][i])
            a[i][j] = s
            a[j][i] = s
    return a


# ====================================================================================================================
# Random numbers: xoshiro256** seeded by splitmix64, the same in Java, C++, Python and Julia
# ====================================================================================================================

_M64 = 0xFFFFFFFFFFFFFFFF


def _rotl(x, k):
    return ((x << k) | (x >> (64 - k))) & _M64


def _mix(z):
    z = ((z ^ (z >> 30)) * 0xBF58476D1CE4E5B9) & _M64
    z = ((z ^ (z >> 27)) * 0x94D049BB133111EB) & _M64
    return z ^ (z >> 31)


class Rng(object):
    """Random numbers that are the same in Java, C++, Python and Julia for the same seed."""

    def __init__(self, seed=1):
        x = int(seed) & _M64
        s = []
        for _ in range(4):
            x = (x + 0x9E3779B97F4A7C15) & _M64
            s.append(_mix(x))
        self._s = s
        self._spare = None

    def next(self):
        """The next 64 random bits, as an integer in [0, 2^64)."""
        s0, s1, s2, s3 = self._s
        result = (_rotl((s1 * 5) & _M64, 7) * 9) & _M64
        t = (s1 << 17) & _M64
        s2 ^= s0
        s3 ^= s1
        s1 ^= s2
        s0 ^= s3
        s2 ^= t
        s3 = _rotl(s3, 45)
        self._s = [s0, s1, s2, s3]
        return result

    def uniform(self):
        """A uniform number in [0, 1), 53 random bits."""
        return (self.next() >> 11) * 1.1102230246251565e-16

    def normal(self):
        """A standard normal number (polar method)."""
        if self._spare is not None:
            v = self._spare
            self._spare = None
            return v
        while True:
            u = 2 * self.uniform() - 1
            v = 2 * self.uniform() - 1
            s = u * u + v * v
            if not (s >= 1 or s == 0):
                break
        f = _sqrt(-2 * _log(s) / s)
        self._spare = v * f
        return u * f

    def poisson(self, mu):
        """A Poisson number of mean mu."""
        mu = float(mu)
        if not (mu > 0):
            return 0
        if mu < 10:
            u = self.uniform()
            p = _exp(-mu)
            f = p
            k = 0
            while u > f and k < 1000:
                k += 1
                p *= mu / k
                f += p
            return k
        slam = _sqrt(mu)
        loglam = _log(mu)
        b = 0.931 + 2.53 * slam
        a = -0.059 + 0.02483 * b
        invalpha = 1.1239 + 1.1328 / (b - 3.4)
        vr = 0.9277 - 3.6224 / (b - 2)
        while True:
            u = self.uniform() - 0.5
            v = self.uniform()
            us = 0.5 - abs(u)
            k = int(math.floor((2 * a / us + b) * u + mu + 0.43))
            if us >= 0.07 and v <= vr:
                return k
            if k < 0 or (us < 0.013 and v > us):
                continue
            if _log(v) + _log(invalpha) - _log(a / (us * us) + b) <= -mu + k * loglam - lgamma(k + 1.0):
                return k

    def below(self, n):
        """A uniform integer in [0, n)."""
        return int(math.floor(self.uniform() * n))


__all__.append("Rng")


# ====================================================================================================================
# Derivatives with their errors
# ====================================================================================================================
#
# One engine for derivatives, gradients, Hessians and tables of points. A derivative is the limit of a quotient at a zero
# step: quotients at shrinking steps are extrapolated, and the number found is held to a witness, the function at a step
# the extrapolation never used. The witness stops it as soon as the error is down to round-off, and refutes a number
# found with steps larger than the function's own scale (a narrow peak stepped over): those are forgotten and smaller
# ones tried. A number limited by round-off climbs to larger steps. The points all the derivatives need next are asked for
# together, each is evaluated once, and all at once when the function takes a table of points.

AUTO, CENTRAL, FORWARD, BACKWARD = 2, 0, 1, -1
__all__ += ["AUTO", "CENTRAL", "FORWARD", "BACKWARD"]
_METHODS = {"auto": AUTO, "central": CENTRAL, "forward": FORWARD, "backward": BACKWARD}

_PHI = 0.6180339887498949      # the witness stands at this fraction of a step: on no grid of steps
_SMALLEST = 1.4210854715202004e-14    # the smallest step, relative to x (64 of its last digits)
_LARGEST = 1e36                # how many times the first step a step may be
_TRUST = 4.0                   # how many times its estimate an error may be before it is disbelieved
_CHUNK = 1024                  # points of a table worked on at once


def _ipow(r, n):
    """r^n by multiplications: the same bits in every language."""
    if n < 0:
        return 1.0 / _ipow(r, -n)
    y = 1.0
    for _ in range(n):
        y *= r
    return y


class _Options(object):
    def __init__(self, method="auto", rtol=0.0, maxiter=0, maxorder=3, step=(0.25, 0.5), diagonal=False, mask=None,
                 vectorized=None, explore=True):
        self.method = _METHODS[method.lower()] if isinstance(method, str) else (AUTO if method is None else int(method))
        self.rtol = float(rtol)
        self.maxiter = int(maxiter)
        self.maxorder = int(maxorder)
        if isinstance(step, (int, float)):
            step = (float(step), 0.5)
        self.step = float(step[0])
        self.factor = float(step[1])
        self.diagonal = bool(diagonal)
        self.mask = None if mask is None else [bool(m) for m in (mask.tolist() if hasattr(mask, "tolist") else mask)]
        self.vectorized = vectorized
        self.explore = bool(explore)
        self._grid = {}
        if self.maxiter < 0:
            raise ValueError("maxiter must be >= 0")
        if self.maxorder < 0:
            raise ValueError("maxorder must be >= 0")
        if not (0 < self.step < 0.5):
            raise ValueError("the first step must be between 0 and 0.5")
        if not (0 < self.factor < 1):
            raise ValueError("the step factor must be between 0 and 1")
        if self.method not in (AUTO, CENTRAL, FORWARD, BACKWARD):
            raise ValueError("method must be auto, central, forward or backward")
        self.deepest = self.highest = 0      # how many times the first step may shrink, and grow
        s = self.step * self.factor
        while s >= _SMALLEST:
            self.deepest += 1
            s *= self.factor
        s = 1 / self.factor
        while s <= _LARGEST:
            self.highest += 1
            s /= self.factor

    def grid(self, level, witness):
        """The step of a level, in units of the first step; that of its witness."""
        u = self._grid.get(level)
        if u is None:
            u = _ipow(self.factor, level)
            self._grid[level] = u
        return _PHI * u if witness else u


class _Seq(object):
    """
    One number: the limit at t = 0 of a quotient q(t) whose error is a series in t^power, from q at the steps r^level.

    It says in ask what it needs, "level" (q at self.level) or "witness" (q at the witness of level a, against the
    polynomial through the levels a..b), and is told; None when it is done: value, error, sure, and top, the level of
    the largest step it rests on. q comes with its round-off, as the function's size says, its grain, what the rounding
    of x does through the function's slope, and vary, the size q would have if the function's changes did not cancel.
    """

    def __init__(self, power, order, opt, natural, first):
        self.power, self.opt = power, opt
        self.order = order
        self.units = power + order           # in units of the function, the truncation goes as t^units
        self.maxorder = opt.maxorder if power == 2 else 2 * opt.maxorder
        self.coef, self.amp = [0.0], [1.0]
        for l in range(1, self.maxorder + 1):
            rp = 1.0 / _ipow(opt.factor, power * l)
            self.coef.append(1 / (rp - 1))
            self.amp.append(self.amp[l - 1] * (rp + 1) / (rp - 1))
        self.q, self.noise, self.grain, self.vary, self.even = {}, {}, {}, {}, {}
        self.origin = first
        self.natural = natural               # the size of the number if every scale were 1
        self.value, self.error, self.sure, self.top = _NAN, _INF, False, first
        self.limited, self.part = False, _INF            # by round-off; the error in proportion
        self.climbing, self.anchor, self.good = False, None, first
        self.bad = -opt.highest - 1             # the smallest step known to be too large
        self.refuted, self.missed = 0, 0.0
        self.spare = (_NAN, _INF, _INF)      # the best of the numbers refuted, its error, and that in proportion
        self.start(first)
        self.ask, self.level = "level", first
        self.a = self.b = first

    def start(self, s):
        """A table from level s on."""
        self.s, self.k, self.row, self.stall = s, s, None, 0
        self.scatter = 0.0                   # what the rows after the best say of its round-off
        self.last = _INF                     # the truncation of the last row, and of the one before
        self.slack = 0.0
        self.guess = _INF
        self.ended = self.measured = False
        self.doubt = None                    # the level to start again from if the witness does not back the best number
        self.proof = 0.02                    # how close, in proportion, the witness must then come
        self.patience = 2                    # the rows without progress after which the table ends
        self.best = (_NAN, _INF, 0.0, s, s)  # value, truncation, round-off, levels a..b
        self.claim = self.best

    def run(self, k):
        """The table from level k on, as far as the levels known go."""
        while True:
            if k > self.opt.deepest:
                self.give_up()
                return
            if k not in self.q:
                self.ask, self.level = "level", k
                return
            if not _isfinite(self.q[k]):
                self.start(k + 1)
            elif self.add(k):
                return
            k += 1

    def add(self, k):
        """The row of level k; True when the run is over, with something to ask or nothing more to do."""
        n = k - self.s
        self.k = k
        row = [self.q[k]]
        if n == 0:
            self.row = row
            if not self.sure:
                self.value = row[0]
            if self.opt.maxiter == 1:
                self.ask = None
                return True
            return False
        rb, re, rt, rn, rl = _NAN, _INF, _INF, 0.0, 0
        for l in range(1, min(n, self.maxorder) + 1):
            row.append(row[l - 1] + (row[l - 1] - self.row[l - 1]) * self.coef[l])
            trunc = _max(abs(row[l] - row[l - 1]), abs(row[l] - self.row[l - 1]))
            noise = self.amp[l] * self.noise[k]
            if trunc + noise < re:
                rb, re, rt, rn, rl = row[l], trunc + noise, trunc, noise, l
        if self.maxorder == 0:               # nothing to extrapolate with
            rb, rt, rn = row[0], abs(row[0] - self.row[0]), self.noise[k]
            re = rt + rn
        self.row = row
        here = (rb, rt, rn, k - rl, k)
        self.doubt = None
        if re < self.best[1] + self.best[2]:
            self.best, self.stall, self.scatter = here, 0, 0.0
        else:
            self.stall += 1
            self.scatter = _max(self.scatter, rt * _ipow(self.opt.factor, self.order * self.stall))
            gap = abs(self.best[0] - rb)
            if gap > _TRUST * (self.best[1] + self.best[2]) and gap > 100 * self.noise[k]:
                # smaller steps see something else: a structure the best number missed, or the function's own noise; a
                # structure closes in on its number, or leaps, and noise does neither: a few more steps tell
                if rt < 0.5 * self.last < 0.25 * self.slack:
                    self.doubt, self.proof = max(k - rl, self.s + 1), 1e-4
                elif self.leaps(k):
                    self.doubt, self.proof = k + 2 * self.refuted, 0.02
                else:
                    self.patience = 6
        pace = _min(1.0, rt / self.last) if n >= 2 and self.last > 0 else 1.0
        self.slack = self.last if self.last < _INF else 0.0
        self.last = rt
        self.ended = 0 < self.opt.maxiter <= n + 1 or (n > self.maxorder and self.stall >= self.patience)
        rtol = self.opt.rtol
        self.guess = rt * pace               # what is really left of the truncation, the rows closing in at this pace
        left = _TRUST * self.guess
        if self.doubt is not None and self.opt.maxiter == 0:
            self.claim, self.measured = self.best, False
        elif rt <= rn or (n >= 2 and left <= rn) or (rtol > 0 and left + rn <= rtol * abs(rb)):
            self.claim, self.measured, self.doubt = here, True, None
        elif self.ended:
            if self.opt.maxiter == 0 and self.best[1] > 100 * self.best[2] and (
                    self.best[1] > 1e-3 * self.vary[self.best[4]]):
                self.doubt, self.proof = k + 2 * self.refuted, 0.02      # it still changes by more than round-off could
            self.claim, self.measured = self.best, False
        else:
            return False
        self.ask = "witness"
        self.a, self.b = self.claim[3], self.claim[4]
        return True

    def leaps(self, k):
        """True when q has been growing as 1/t^order: the function leaps between x and the smallest step."""
        if k - 2 not in self.q:
            return False
        d1, d0 = self.q[k] - self.q[k - 1], self.q[k - 1] - self.q[k - 2]
        full = d0 / _ipow(self.opt.factor, self.order)
        return abs(d1) > 100 * self.noise[k] and abs(d1 - full) <= 0.25 * abs(full)

    def tell_level(self, q, noise, grain, vary, even):
        k = self.level
        self.q[k], self.noise[k], self.grain[k], self.vary[k], self.even[k] = q, noise, grain, vary, even
        if self.climbing:
            self.climbed(k)
        else:
            self.run(k)

    def interpolate(self, q):
        """The polynomial through q at the levels a..b at the witness, in the variable (t / t_a)^power."""
        a, b = self.a, self.b
        v = _ipow(_PHI, self.power)
        node = [_ipow(self.opt.factor, self.power * (j - a)) for j in range(a, b + 1)]
        p = [q[j] for j in range(a, b + 1)]
        m = len(p)
        for w in range(1, m):
            for i in range(m - w):
                p[i] = ((v - node[i + w]) * p[i] + (node[i] - v) * p[i + 1]) / (node[i] - node[i + w])
        return p[0]

    def tell_witness(self, miss, noise):
        """How far the function is, at the witness, from what the table says it is there."""
        value, trunc, rnd, a, b = self.claim
        miss = abs(miss) if _isfinite(miss) else _INF
        v = _ipow(_PHI, self.power)
        c = 1.0                              # what a miss there says of the miss at zero
        for j in range(a, b + 1):
            z = _ipow(self.opt.factor, self.power * (j - a))
            c *= z / abs(v - z)
        w = c * _max(0.0, miss - noise - 3 * self.noise[b])
        # the truncation of a last row may be small by chance: that of the row before counts too
        if w > _TRUST * ((_max(trunc, self.slack) if self.measured else trunc) + rnd) or (
                self.doubt is not None and not _max(miss, trunc) <= self.proof * _max(abs(value), 0.1 * self.vary[b])):
            self.missed = w
            if self.sure:
                self.settle()
                return
            error = trunc + rnd + _TRUST * w
            part = self.proportion(value, error, b)
            if part < self.spare[2]:
                self.spare = (value, error, part)
            self.refute()
            return
        # the round-off the function's size says, that of x when the witness does not rule it out, what is left of the
        # truncation, and a miss neither explains: the function's own noise
        error = rnd + c * miss + _TRUST * w + _min(self.amp[b - a] * self.grain[b], 3 * miss)
        if miss > noise + 3 * self.noise[b] + _TRUST * self.guess / c:
            error += 2 * miss
        if not self.measured:
            error = _max(error, _max(trunc, self.scatter) + rnd)
        if (not self.sure or error < self.error) and (
                self.anchor is None or abs(value - self.anchor[0]) <= _TRUST * (error + self.anchor[1])):
            self.value, self.error, self.top, self.limited = value, error, a, trunc <= _TRUST * rnd
            self.part = self.proportion(value, error, b)
        self.sure = True
        rtol = self.opt.rtol
        if self.ended or self.doubt is not None or trunc <= rnd or _TRUST * w <= rnd or (rtol > 0 and self.error <= rtol * abs(self.value)):
            self.settle()
        else:
            self.run(self.k + 1)

    def proportion(self, value, error, b):
        size = _max(abs(value), 0.1 * self.vary[b])
        return error / size if size > 0 else _INF if error > 0 else 0.0

    def fall_back(self):
        """A number refuted at a large step, yet far better than what smaller ones give: the function is noisy."""
        if self.spare[2] < 0.5 and self.spare[2] < self.part:
            self.value, self.error = self.spare[0], self.spare[1]
            return True
        return False

    def refute(self):
        """Steps this large say nothing of the function at x: they are forgotten, and smaller ones tried."""
        s = self.k + 2 * self.refuted if self.doubt is None else self.doubt
        self.refuted += 1
        self.bad = max(self.bad, self.best[3])
        if s > self.opt.deepest:
            self.give_up()
            return
        self.start(s)
        self.run(s)

    def give_up(self):
        """No step agrees with its witness: the last number if it settled all the same, else no error holds."""
        self.ask = None
        if self.fall_back() or self.sure:
            return
        self.value, self.error = self.best[0], _TRUST * _max(self.best[1] + self.best[2], self.missed)
        if not self.error <= 1e-3 * self.vary.get(self.origin, 0.0):
            self.error = _INF

    def settle(self):
        """Done, unless larger steps could bring the round-off down."""
        self.ask = None
        if self.fall_back():
            return
        if self.anchor is not None or self.opt.rtol > 0 or self.top > self.s + 1 or not self.limited:
            return
        if self.error > 64 * EPS * _max(self.natural, abs(self.value)):
            self.anchor = (self.value, self.error)
            self.climbing = True
            self.good = self.s
            self.climb(0.0, self.noise[self.s])

    def climb(self, dev, noise):
        """The larger step to try next: where the truncation should be a thousandth of the function."""
        if noise <= 16 * EPS * _max(self.natural, abs(self.anchor[0])):
            self.resettle(self.good)
            return
        size = noise / (2 * EPS)             # the function, in units of q
        seen = _max(dev, noise) / size if size > 0 else 1.0
        grow = 1.0 / _ipow(self.opt.factor, self.units)
        up = 0
        while seen * grow <= 1e-3 and up < 24:
            seen *= grow
            up += 1
        k = self.good - up
        if k <= self.bad:
            k = self.good - (self.good - self.bad) // 2
        if k >= self.good or k < -self.opt.highest:
            self.resettle(self.good)
        elif k in self.q:
            self.climbed(k)
        else:
            self.ask, self.level = "level", k

    def climbed(self, k):
        q, noise = self.q[k], self.noise[k]
        v0, e0 = self.anchor
        size = noise / (2 * EPS)
        dev = abs(q - v0)
        if not _isfinite(q) or not dev <= 0.1 * size + _TRUST * (e0 + noise):
            self.bad = k
            self.climb(0.0, self.noise[self.good])
        elif not noise < 0.5 * self.noise[self.good]:
            self.resettle(self.good)         # larger steps bring nothing more
        else:
            self.good = k
            if dev > 1e-3 * size:
                self.resettle(k)
            else:
                self.climb(_max(0.0, dev - _TRUST * (e0 + noise)), noise)

    def resettle(self, s):
        self.climbing = False
        self.ask = None
        if s < self.s:
            self.start(s)
            self.run(s)


class _Points(object):
    """
    The points the derivatives ask for, each evaluated once, all those of a round together. A point is one of the K
    points of the table with some coordinates moved. Coordinates found to act on different outputs (or all of them, when
    each output depends on its own input alone) are moved together: they share evaluations.
    """

    def __init__(self, ask, points, diagonal):
        self.ask, self.points, self.diagonal = ask, points, diagonal
        self.known = [{} for _ in points]
        self.asked = [{} for _ in points]
        self.together = [None for _ in points]           # the group each coordinate is moved with
        self.spent = [0 for _ in points]

    def want(self, c, moves):
        if moves not in self.known[c]:
            self.asked[c][moves] = None

    def run(self):
        where, batch = [], []
        for c, asked in enumerate(self.asked):
            if not asked:
                continue
            group = self.together[c]
            merged = []
            if group is None:
                merged = [(moves, (moves,)) for moves in asked]
            else:
                slots, used = {}, {}
                for moves in asked:
                    if len(moves) != 1:
                        merged.append((moves, (moves,)))
                        continue
                    j = moves[0][0]
                    s = used.get(j, 0)
                    used[j] = s + 1
                    key = (group[j], s)
                    if key not in slots:
                        slots[key] = ([], [])
                        merged.append(slots[key])
                    slots[key][0].append(moves[0])
                    slots[key][1].append(moves)
            for moves, names in merged:
                p = list(self.points[c])
                for j, v in moves:
                    p[j] = v
                batch.append(p)
                where.append((c, names))
            self.spent[c] += len(merged)
            self.asked[c] = {}
        if batch:
            for (c, names), y in zip(where, self.ask.many(batch)):
                if not isinstance(y, list):              # the function is not defined there (it must be at the point)
                    if names == ((),):
                        raise y
                    y = [_NAN] * len(self.known[c][()])
                for moves in names:
                    self.known[c][moves] = y


class _Line(object):
    """The outputs' derivatives of an order (1 or 2) along one input j at one point c."""

    def __init__(self, points, c, j, opt, order):
        self.points, self.c, self.j, self.opt, self.order = points, c, j, opt, order
        self.known = points.known[c]
        self.x = points.points[c][j]
        h = opt.step * abs(self.x)
        self.h = opt.step if h == 0 else h
        self.method = opt.method
        self.side = 0
        self.probing = 0
        self.seqs = []
        self.outputs = []
        self.steep = []

    def place(self, side, level, witness):
        return ((self.j, self.x + side * self.h * self.opt.grid(level, witness)),)

    def out(self, moves):
        """The outputs at a point."""
        y = self.known[moves]
        return [y[self.j]] if self.points.diagonal else y

    # -- the sides of x the function is defined on ---------------------------------------------------------------------

    def request_sides(self):
        self.points.want(self.c, ())
        if self.method != BACKWARD:
            self.points.want(self.c, self.place(1, self.probing, False))
        if self.method != FORWARD:
            self.points.want(self.c, self.place(-1, self.probing, False))

    def decide(self):
        """Central where the function is defined on both sides, at a smaller step if need be, else the side it has."""
        if self.opt.method != AUTO:
            return True
        if not _all_finite(self.out(())):
            self.method = CENTRAL
            return True
        p = _all_finite(self.out(self.place(1, self.probing, False)))
        m = _all_finite(self.out(self.place(-1, self.probing, False)))
        if p and m:
            self.method = CENTRAL
            return True
        if self.side == 0:
            self.side = FORWARD if p else BACKWARD if m else 0
        if self.probing < 3 or (self.side == 0 and self.probing < 20):
            self.probing += 1
            return False
        self.method = self.side if self.side else CENTRAL
        if self.side:
            self.probing = 0
        return True

    def begin(self, outputs):
        self.outputs = outputs
        f0 = self.out(())
        power = 2 if self.method == CENTRAL else 1
        scale = _ipow(_max(abs(self.x), 1.0), self.order)
        for i in outputs:
            s = _Seq(power, self.order, self.opt, abs(f0[i]) / scale, self.probing)
            if not _isfinite(f0[i]):
                s.ask = None
            self.seqs.append(s)
            self.steep.append(0.0)

    # -- what the extrapolations ask -----------------------------------------------------------------------------------

    def needs(self, level, witness):
        if self.method == CENTRAL:
            if witness and self.order == 1:
                return (self.place(1, level, True),)
            return (self.place(1, level, witness), self.place(-1, level, witness))
        if self.order == 1:
            return (self.place(self.method, level, witness),)
        return (self.place(self.method, level, witness), self.place(self.method, level - 1, witness))

    def request(self):
        for s in self.seqs:
            if s.ask is not None:
                witness = s.ask == "witness"
                for moves in self.needs(s.a if witness else s.level, witness):
                    self.points.want(self.c, moves)

    def advance(self):
        """Tells the extrapolations all that is known; True when they are done."""
        done = True
        for n, s in enumerate(self.seqs):
            while s.ask is not None:
                witness = s.ask == "witness"
                level = s.a if witness else s.level
                missing = False
                for moves in self.needs(level, witness):
                    if moves not in self.known:
                        missing = True
                if missing:
                    done = False
                    break
                if not witness:
                    s.tell_level(*self.quotient(level, False, n))
                elif self.order == 1 and self.method == CENTRAL:
                    # one point is enough: the odd and the even part of the table are both held to it
                    moves = self.place(1, level, True)
                    f0, ft = self.out(())[self.outputs[n]], self.out(moves)[self.outputs[n]]
                    t = moves[0][1] - self.x
                    s.tell_witness((ft - f0) / t - s.interpolate(s.q) - 0.5 * t * s.interpolate(s.even),
                                   2 * EPS * (abs(ft) + abs(f0)) / t)
                else:
                    q, noise, _, _, _ = self.quotient(level, True, n)
                    s.tell_witness(q - s.interpolate(s.q), noise)
        return done

    def quotient(self, level, witness, n):
        """The quotient of an output, its round-off, grain and vary, and the even part a first derivative is checked with."""
        i, x = self.outputs[n], self.x
        f0 = self.out(())[i]
        if self.method == CENTRAL:
            up, down = self.place(1, level, witness), self.place(-1, level, witness)
            hp, hm = up[0][1] - x, x - down[0][1]
            fp, fm = self.out(up)[i], self.out(down)[i]
            second = 2 * ((fp - f0) / hp - (f0 - fm) / hm) / (hp + hm)
            slope = 0.5 * (abs(fp - f0) / hp + abs(f0 - fm) / hm)
            if slope > self.steep[n]:
                self.steep[n] = slope
            grain = 2 * EPS * abs(x) * self.steep[n]
            if self.order == 1:
                span = hp + hm
                return (fp - fm) / span, 2 * EPS * (abs(fp) + abs(fm)) / span, grain / span, slope, second
            return (second, 4 * EPS * (abs(fp) / hp + abs(f0) * (1 / hp + 1 / hm) + abs(fm) / hm) / (hp + hm),
                    2 * grain / (hp * hm), 4 * slope / (hp + hm), 0.0)
        at = self.place(self.method, level, witness)
        h1, f1 = at[0][1] - x, self.out(at)[i]
        g1 = (f1 - f0) / h1
        n1 = 2 * EPS * (abs(f1) + abs(f0)) / abs(h1)
        s1 = 2 * EPS * abs(x) * abs(g1) / abs(h1)
        if self.order == 1:
            return g1, n1, s1, abs(g1), 0.0
        at = self.place(self.method, level - 1, witness)
        h2, f2 = at[0][1] - x, self.out(at)[i]
        g2 = (f2 - f0) / h2
        n2 = 2 * EPS * (abs(f2) + abs(f0)) / abs(h2)
        return (2 * (g2 - g1) / (h2 - h1), 2 * (n1 + n2) / abs(h2 - h1), 4 * s1 / abs(h2 - h1),
                2 * (abs(g1) + abs(g2)) / abs(h2 - h1), 0.0)


class _Slopes(object):
    """
    The derivatives of every output along every input at one point (or, when each output depends on its own input alone,
    the diagonal of an order). The first steps tell which outputs each input acts on; inputs that share none are moved
    together from then on, and the result is held to the function along a direction that moves them all.
    """

    def __init__(self, points, c, opt, order):
        self.points, self.c, self.opt, self.order = points, c, opt, order
        self.n = len(points.points[c])
        self.inputs = [j for j in range(self.n) if opt.mask is None or opt.mask[j]]
        self.explore = opt.explore and order == 1 and not points.diagonal and len(self.inputs) > 2
        self.begin()

    def begin(self):
        self.lines = [_Line(self.points, self.c, j, self.opt, self.order) for j in self.inputs]
        self.phase = "sides"
        self.open = list(self.lines)
        self.packed = False
        self.audit = []
        if self.points.diagonal:
            self.points.together[self.c] = [0] * self.n

    def request(self):
        self.points.want(self.c, ())
        if self.phase == "sides":
            for line in self.open:
                line.request_sides()
        elif self.phase == "steps":
            for line in self.open:
                line.request()
        else:
            for moves in self.audit:
                self.points.want(self.c, moves)

    def advance(self):
        f0 = self.points.known[self.c][()]
        if self.phase == "sides":
            self.open = [line for line in self.open if not line.decide()]
            if self.open:
                return False
            acts = [[0] if self.points.diagonal else list(range(len(f0))) for _ in self.lines]
            if self.explore and len(f0) > 1 and not self.points.ask.whole:
                acts = self.pack([self.acts(line, f0) for line in self.lines], acts)
            for line, outputs in zip(self.lines, acts):
                line.begin(outputs)
            self.phase = "steps"
            self.open = list(self.lines)
        if self.phase == "steps":
            self.open = [line for line in self.open if not line.advance()]
            if self.open:
                return False
            if not self.packed:
                return True
            # a small move of every input at once, and the opposite one
            self.phase = "audit"
            up, down = [], []
            for line in self.lines:
                v = line.x + line.h * self.opt.grid(line.seqs[0].top if line.seqs else 0, False) / 1024
                up.append((line.j, v))
                down.append((line.j, line.x - (v - line.x)))
            self.audit = [tuple(up), tuple(down)]
            return False
        if self.agrees(f0):
            return True
        # the inputs are not as independent as their first steps said: again, each on its own
        self.points.together[self.c] = None
        self.points.known[self.c].clear()
        self.points.known[self.c][()] = f0
        self.explore = False
        self.begin()
        return False

    def acts(self, line, f0):
        """The outputs an input acts on, from its first steps."""
        known = self.points.known[self.c]
        ys = [known[moves] for moves in (line.place(1, 0, False), line.place(-1, 0, False)) if moves in known]
        out = []
        for i in range(len(f0)):
            for y in ys:
                if y[i] != f0[i]:
                    out.append(i)
                    break
        return out

    def pack(self, acts, every):
        """Inputs acting on no common output put in one group, the first that takes them; the outputs each then gives."""
        groups, group = [], [0] * self.n
        for line, on in zip(self.lines, acts):
            g = 0
            while g < len(groups) and groups[g].intersection(on):
                g += 1
            if g == len(groups):
                groups.append(set())
            groups[g].update(on)
            group[line.j] = g
        if len(groups) == len(self.lines):
            return every
        self.packed = True
        self.points.together[self.c] = group
        return acts

    def agrees(self, f0):
        known = self.points.known[self.c]
        yp, ym = known[self.audit[0]], known[self.audit[1]]
        seen, size = [0.0] * len(f0), [0.0] * len(f0)
        for line, (_, v) in zip(self.lines, self.audit[0]):
            for s, i in zip(line.seqs, line.outputs):
                move = s.value * 2 * (v - line.x)
                seen[i] += move
                size[i] += abs(move)
        for i in range(len(f0)):
            if _isfinite(yp[i]) and _isfinite(ym[i]) and _isfinite(seen[i]):
                if abs(yp[i] - ym[i] - seen[i]) > 1e-4 * size[i] + 64 * EPS * (abs(yp[i]) + abs(ym[i])):
                    return False
        return True

    def result(self):
        f0 = self.points.known[self.c][()]
        width = 1 if self.points.diagonal else self.n
        value = [[0.0] * width for _ in f0]
        error = [[0.0] * width for _ in f0]
        for line in self.lines:
            if self.points.diagonal:
                value[line.j][0], error[line.j][0] = line.seqs[0].value, line.seqs[0].error
                continue
            if self.packed:                  # an output no step moved: zero, to its round-off
                for i in range(len(f0)):
                    error[i][line.j] = 2 * EPS * abs(f0[i]) / line.h
            for s, i in zip(line.seqs, line.outputs):
                value[i][line.j], error[i][line.j] = s.value, s.error
        return value, error


class _Pair(object):
    """A mixed second derivative, from the points where two inputs move together and those where each moves alone."""

    def __init__(self, points, c, one, two, opt):
        self.points, self.c, self.one, self.two = points, c, one, two
        self.known = points.known[c]
        self.f0 = self.known[()][0]
        self.central = one.method == CENTRAL and two.method == CENTRAL
        natural = abs(self.f0) / (_max(abs(one.x), 1.0) * _max(abs(two.x), 1.0))
        self.seq = _Seq(2 if self.central else 1, 2, opt, natural, 0)

    def needs(self):
        """What is asked: both moved, the one alone, the other alone, on each side."""
        s = self.seq
        witness = s.ask == "witness"
        level = s.a if witness else s.level
        i, j = self.one, self.two
        sides = ((1, 1), (-1, -1)) if self.central else ((i.method if i.method else 1, j.method if j.method else 1),)
        out = []
        for si, sj in sides:
            mi = i.place(si, i.seqs[0].top + level, witness)
            mj = j.place(sj, j.seqs[0].top + level, witness)
            out.append((mi + mj, mi, mj))
        return out

    def request(self):
        for triple in self.needs():
            for moves in triple:
                self.points.want(self.c, moves)

    def advance(self):
        s = self.seq
        while s.ask is not None:
            triples = self.needs()
            for triple in triples:
                for moves in triple:
                    if moves not in self.known:
                        return False
            q = noise = grain = vary = 0.0
            for both, one, two in triples:
                hh = (one[0][1] - self.one.x) * (two[0][1] - self.two.x)
                fb, fi, fj = self.known[both][0], self.known[one][0], self.known[two][0]
                part = (fb - fi - fj + self.f0) / hh
                q += part
                vary += abs(part)
                noise += 2 * EPS * (abs(fb) + abs(fi) + abs(fj) + abs(self.f0)) / abs(hh)
                grain += 4 * EPS * (abs(self.one.x) * self.one.steep[0] + abs(self.two.x) * self.two.steep[0]) / abs(hh)
            m = len(triples)
            if s.ask == "witness":
                s.tell_witness(q / m - s.interpolate(s.q), noise / m)
            else:
                s.tell_level(q / m, noise / m, grain / m, vary / m, 0.0)
        return True


class _Curves(object):
    """
    The second derivatives of a function to one number at one point. Each input first, on its own, which gives its scale;
    then which inputs interact at all: f(A and B moved) - f(A moved) - f(B moved) + f is zero when no input of A
    interacts with one of B, so halves are tested against halves and only those that do interact are split further. Pairs
    that interact get their own extrapolation; the others are zero, which one more point, all inputs moved, confirms.
    """

    def __init__(self, points, c, opt):
        self.points, self.c, self.opt = points, c, opt
        self.known = points.known[c]
        self.n = len(points.points[c])
        self.lines = [_Line(points, c, j, opt, 2) for j in range(self.n) if opt.mask is None or opt.mask[j]]
        self.phase = "sides"
        self.open = list(self.lines)
        self.tests, self.coupled, self.pairs, self.audit = [], [], [], []

    def moved(self, some, witness):
        """Some of the inputs moved together, each by its own scale."""
        moves = ()
        for a in sorted(some):
            line = self.lines[a]
            moves += line.place(line.method if line.method else 1, line.seqs[0].top, witness)
        return moves

    def request(self):
        self.points.want(self.c, ())
        if self.phase == "sides":
            for line in self.open:
                line.request_sides()
        elif self.phase == "tests":
            for one, two in self.tests:
                self.points.want(self.c, self.moved(one + two, False))
                self.points.want(self.c, self.moved(one, False))
                self.points.want(self.c, self.moved(two, False))
        elif self.phase == "audit":
            for some in self.audit:
                self.points.want(self.c, self.moved(some, True))
        else:
            for task in self.open:
                task.request()

    def apart(self, total, parts):
        """True when f moved by all the parts at once is the sum of what each does, to round-off."""
        f0 = self.known[()][0]
        left, size = total - f0, abs(total) + abs(f0)
        for p in parts:
            left -= p - f0
            size += abs(p) + abs(f0)
        return abs(left) <= 16 * EPS * size

    def halves(self, some):
        if len(some) > 1:
            h = len(some) // 2
            self.tests.append((some[:h], some[h:]))
            self.halves(some[:h])
            self.halves(some[h:])

    def advance(self):
        if self.phase == "sides":
            self.open = [line for line in self.open if not line.decide()]
            if self.open:
                return False
            if len(self.known[()]) != 1:
                raise ValueError("a Hessian needs a function to one number")
            for line in self.lines:
                line.begin([0])
            self.phase, self.open = "steps", list(self.lines)
        if self.phase == "steps":
            self.open = [line for line in self.open if not line.advance()]
            if self.open:
                return False
            if self.opt.explore:
                self.halves(list(range(len(self.lines))))
                self.phase = "tests"
            else:
                self.couple(self.every())
        if self.phase == "tests" and not self.explored():
            return False
        if self.phase == "audit":
            at = []
            for some in self.audit:
                y = self.known.get(self.moved(some, True))
                if y is None:
                    return False
                at.append(y[0])
            self.couple(self.coupled if self.apart(at[0], at[1:]) else self.every())
        self.open = [pair for pair in self.open if not pair.advance()]
        return not self.open

    def every(self):
        n = len(self.lines)
        return [(a, b) for a in range(n) for b in range(a + 1, n)]

    def explored(self):
        """The tests whose points are known, the halves that interact split; True when none is left."""
        while True:
            later, now = [], []
            for one, two in self.tests:
                both, f1, f2 = (self.known.get(self.moved(some, False)) for some in (one + two, one, two))
                if both is None or f1 is None or f2 is None:
                    later.append((one, two))
                elif not self.apart(both[0], [f1[0], f2[0]]):
                    if len(one) == 1 and len(two) == 1:
                        self.coupled.append((one[0], two[0]))
                    elif len(one) >= len(two):
                        h = len(one) // 2
                        now += [(one[:h], two), (one[h:], two)]
                    else:
                        h = len(two) // 2
                        now += [(one, two[:h]), (one, two[h:])]
            self.tests = later + now
            if not now:
                break
        if self.tests:
            return False
        # inputs that interact, directly or through others, go together
        self.coupled.sort()
        family = list(range(len(self.lines)))
        for a, b in self.coupled:
            fa, fb = min(family[a], family[b]), max(family[a], family[b])
            family = [fa if f == fb else f for f in family]
        families = [[a for a in range(len(family)) if family[a] == f] for f in range(len(family)) if f in family]
        if len(families) > 1:
            self.audit = [list(range(len(family)))] + families
            self.phase = "audit"
        else:
            self.couple(self.coupled)
        return True

    def couple(self, pairs):
        self.pairs = [(a, b, _Pair(self.points, self.c, self.lines[a], self.lines[b], self.opt)) for a, b in pairs]
        self.open = [p for _, _, p in self.pairs]
        self.phase = "pairs"

    def result(self):
        value = [[0.0] * self.n for _ in range(self.n)]
        error = [[0.0] * self.n for _ in range(self.n)]
        f0 = abs(self.known[()][0])
        for a, one in enumerate(self.lines):
            s = one.seqs[0]
            value[one.j][one.j], error[one.j][one.j] = s.value, s.error
            for two in self.lines[a + 1:]:
                hh = one.h * self.opt.grid(s.top, False) * two.h * self.opt.grid(two.seqs[0].top, False)
                error[one.j][two.j] = error[two.j][one.j] = 64 * EPS * f0 / hh
        for a, b, p in self.pairs:
            i, j = self.lines[a].j, self.lines[b].j
            value[i][j] = value[j][i] = p.seq.value
            error[i][j] = error[j][i] = p.seq.error
        return value, error


def _all_finite(v):
    for t in v:
        if not _isfinite(t):
            return False
    return True


def _solve(ask, points, opt, order):
    """Every point's derivatives: (value, error, outputs at the point, evaluations) of each."""
    if opt.mask is not None and any(len(opt.mask) != len(p) for p in points):
        raise ValueError("the mask must have one entry per input")
    out = []
    for first in range(0, len(points), _CHUNK):
        pool = _Points(ask, points[first:first + _CHUNK], opt.diagonal)
        if order == 2 and not opt.diagonal:
            tasks = [_Curves(pool, c, opt) for c in range(len(pool.points))]
        else:
            tasks = [_Slopes(pool, c, opt, order) for c in range(len(pool.points))]
        active = tasks
        while active:
            for t in active:
                t.request()
            pool.run()
            if opt.diagonal:
                for c, known in enumerate(pool.known):
                    if len(known[()]) != len(pool.points[c]):
                        raise ValueError("a diagonal derivative needs as many outputs as inputs")
            active = [t for t in active if not t.advance()]
        for c, t in enumerate(tasks):
            value, error = t.result()
            out.append((value, error, pool.known[c][()], pool.spent[c]))
    return out


class _Plain(object):
    """A function of a list of floats to a list of floats, asked one point at a time."""
    whole = False

    def __init__(self, f):
        self.f = f

    def many(self, batch):
        return [self.alone(p) for p in batch]

    def alone(self, p):
        try:
            return self.f(list(p))
        except (ArithmeticError, ValueError) as e:
            return e


def _derivative_matrix(f, x, opt):
    """value[i][j] = ∂f_i/∂x_j (a diagonal result has one column), its error and the calls, f on lists of floats."""
    value, error, _, calls = _solve(_Plain(f), [list(x)], opt, 1)[0]
    return value, error, calls


def _hessian(f, x, opt):
    """The second derivatives of a function of a list of floats to one float, their errors and the calls."""
    if opt.diagonal:
        opt = _Options(opt.method, opt.rtol, opt.maxiter, opt.maxorder, (opt.step, opt.factor), False, opt.mask,
                       opt.vectorized, opt.explore)
    value, error, _, calls = _solve(_Plain(lambda v: [f(v)]), [list(x)], opt, 2)[0]
    return value, error, calls


def _is_scalar(x):
    if isinstance(x, (int, float)):
        return True
    return getattr(x, "ndim", None) == 0


def _is_numpy(x):
    return type(x).__module__.split(".")[0] == "numpy"


def _is_table(x):
    """True for a table of points, N numbers by K points: a list of rows or a two-dimensional array."""
    if _is_scalar(x):
        return False
    if getattr(x, "ndim", None) is not None:
        return x.ndim == 2
    return len(x) > 0 and (isinstance(x[0], (list, tuple)) or getattr(x[0], "ndim", 0) == 1)


def _columns(table):
    """The K points of an N x K table, each a list of N numbers."""
    rows = table.tolist() if hasattr(table, "tolist") else table
    if any(len(row) != len(rows[0]) for row in rows):
        raise ValueError("the rows of a table must have the same length: N rows of K numbers")
    return [[float(row[c]) for row in rows] for c in range(len(rows[0]))]


def _as_numpy(v):
    import numpy
    return numpy.asarray(v, dtype=float)


def _flatten_output(y):
    if hasattr(y, "tolist"):
        y = y.tolist()
    if isinstance(y, (int, float, complex)):
        return [_real(y)], True
    out = []

    def walk(v):
        if hasattr(v, "tolist"):
            v = v.tolist()
        if isinstance(v, (list, tuple)):
            for t in v:
                walk(t)
        else:
            out.append(_real(v))

    walk(y)
    return out, False


def _real(v):
    """A number; NaN for one that is not real (the power of a negative number)."""
    if isinstance(v, complex):
        return v.real if v.imag == 0 else _NAN
    return float(v)


class _Asker(object):
    """
    The user's function behind one face: a batch of points to the outputs of each, or to the error it raised there. Given
    a table as a numpy array, it tries the function on the whole batch at once, the points as columns: kept when that
    gives, for two points, what the function gives of them alone.
    """

    def __init__(self, f, x, args, whole):
        self.f, self.args = f, args
        self.scalar_in, self.numpy_in = _is_scalar(x), _is_numpy(x)
        self.whole = bool(whole) if whole is not None else (None if self.numpy_in and _is_table(x) else False)
        self.scalar_out = None
        self.calls = 0

    def one(self, p):
        self.calls += 1
        y = self.f(p[0] if self.scalar_in else _as_numpy(p) if self.numpy_in else list(p), *self.args)
        if y is None:
            raise ValueError("the function returned nothing")
        y, scalar_out = _flatten_output(y)
        if self.scalar_out is None:
            self.scalar_out = scalar_out
        return y

    def alone(self, p):
        """The outputs at one point; the error raised where the function is not defined."""
        try:
            if not self.numpy_in:
                return self.one(p)
            import numpy
            with numpy.errstate(all="ignore"):
                return self.one(p)
        except (ArithmeticError, ValueError) as e:
            return e

    def every(self, batch):
        """The whole batch in one call, and whether each point gives a number."""
        import numpy
        table = numpy.array(batch, dtype=float).T
        self.calls += 1
        with numpy.errstate(all="ignore"):
            y = self.f(table[0] if self.scalar_in else table, *self.args)
        y = numpy.asarray(y, dtype=float)
        if y.ndim == 0 or y.shape[-1] != len(batch):
            raise ValueError("a function of a table of %d points must return that many columns" % len(batch))
        return y.reshape(-1, len(batch)).T.tolist(), y.ndim == 1

    def many(self, batch):
        if self.whole is None:
            self.whole = False
            if len(batch) > 2:
                first, last = self.alone(batch[0]), self.alone(batch[-1])
                if isinstance(first, list) and isinstance(last, list):
                    try:
                        ys, scalar_out = self.every(batch)
                        self.whole = scalar_out == self.scalar_out and _alike(ys[0], first) and _alike(ys[-1], last)
                    except Exception:        # it takes one point at a time
                        pass
                return ys if self.whole else [first] + [self.alone(p) for p in batch[1:-1]] + [last]
        if not self.whole:
            return [self.alone(p) for p in batch]
        ys, scalar_out = self.every(batch)
        if self.scalar_out is None:
            self.scalar_out = scalar_out
        return ys


def _alike(a, b):
    if len(a) != len(b):
        return False
    for s, t in zip(a, b):
        if not (s == t or (s != s and t != t) or abs(s - t) <= 1e-12 * max(abs(s), abs(t))):
            return False
    return True


def _differentiate(f, x, args, options, order):
    """(value, error, f(x), evaluations) at x, or at each point of the table x; the function as it was asked."""
    opt = _Options(**options)
    if _is_table(x):
        points = _columns(x)
    else:
        points = [[float(x)] if _is_scalar(x) else _vec(x)]
    ask = _Asker(f, x, args, opt.vectorized)
    return _solve(ask, points, opt, order), ask, opt


def _wrap(f, x, args):
    """f of a list of floats to a list of floats, and what the shapes were."""
    ask = _Asker(f, x, args, False)
    state = {"scalar_out": None}

    def g(xl):
        y = ask.one(xl)
        state["scalar_out"] = ask.scalar_out
        return y

    return g, [float(x)] if ask.scalar_in else _vec(x), ask.scalar_in, ask.numpy_in, state


def _shape(value, scalar_in, scalar_out, diagonal, numpy_in):
    if diagonal:
        v = [row[0] for row in value]
        if scalar_in:
            v = v[0]
    elif scalar_in and scalar_out:
        v = value[0][0]
    elif scalar_in:
        v = [row[0] for row in value]
    elif scalar_out:
        v = list(value[0])
    else:
        v = value
    if numpy_in and not isinstance(v, float):
        return _as_numpy(v)
    return v


class Derivatives(list):
    """The Derivative at each of the K points of a table. value and error stack them, the points first; calls is how many
    times the function was called in all (a function of tables is called a few times, whatever K)."""

    calls = 0

    def _stack(self, part):
        v = [getattr(d, part) for d in self]
        return _as_numpy(v) if v and _is_numpy(v[0]) else v

    value = property(lambda self: self._stack("value"))
    error = property(lambda self: self._stack("error"))


__all__.append("Derivatives")


def _shaped(found, ask, shape):
    """What was found at one point, or at each point of a table."""
    solved, asked, _ = found
    if not _is_table(ask):
        value, error, _, _ = solved[0]
        return Derivative(shape(value), shape(error), asked.calls)
    out = Derivatives(Derivative(shape(value), shape(error), spent) for value, error, _, spent in solved)
    out.calls = asked.calls
    return out


@_public
def derivative(f, x, *args, **options):
    """The derivatives of f at x and their errors: Derivative(value, error).

    f(x, *args) maps a number or a vector to a number or a vector; value is a number, a vector or the matrix
    value[i][j] = ∂f_i/∂x_j, by the shapes of x and f(x). An x of shape (N, K) is a table of K points: the matrix of each,
    as Derivatives, a list whose value and error stack them. When such an x is a numpy array and f works on it as a
    whole (as numpy expressions do), f is called with whole tables, a few times whatever K; else point by point.

    The steps look for the function's own scale, and every result is checked against the function at a point the
    extrapolation did not use: an error of inf says no step agreed with it (a kink, an infinite slope).
    Options: method ("auto": central differences where f is defined around x, one-sided where it is not; "central",
    "forward", "backward"), rtol (the relative precision wanted, 0 for the best f allows), maxiter (the most steps of an
    extrapolation, 0: as many as it takes), maxorder (3), step ((first step relative to |x|, shrink factor), (0.25,
    0.5)), diagonal (f_i depends on x_i alone: the diagonal in one sweep), mask (the inputs to differentiate along),
    vectorized (True: f takes tables of points; False: it does not; None: found out), explore (False: do not look for
    inputs that act on different outputs, which are otherwise moved together).
    """
    found = _differentiate(f, x, args, options, 1)
    ask, opt = found[1], found[2]
    return _shaped(found, x, lambda v: _shape(v, ask.scalar_in, bool(ask.scalar_out), opt.diagonal, ask.numpy_in))


@_public
def derivative_each(f, xs, *args, **options):
    """The derivative matrix at each of the K columns of xs, an N x K table: Derivatives (what derivative gives of xs)."""
    if not _is_table(xs):
        raise ValueError("xs must be a table: N rows of K numbers")
    return derivative(f, xs, *args, **options)


@_public
def gradient(f, x, *args, **options):
    """The gradient of a function to one number: Derivative(value[n], error[n]); at each point of an x of shape (N, K)."""
    found = _differentiate(f, x, args, options, 1)
    numpy_in = found[1].numpy_in
    return _shaped(found, x, lambda v: _as_numpy(v[0]) if numpy_in else list(v[0]))


@_public
def gradient_each(f, xs, *args, **options):
    """The gradient at each of the K columns of xs, an N x K table: Derivatives (what gradient gives of xs)."""
    if not _is_table(xs):
        raise ValueError("xs must be a table: N rows of K numbers")
    return gradient(f, xs, *args, **options)


@_public
def hessian(f, x, *args, **options):
    """The Hessian matrix H[i][j] = ∂²f/∂x_i∂x_j of a function to one number, with errors: Derivative(H, error).

    It is found as first derivatives are, with the options of derivative: at the function's own scale, checked, central
    or one-sided. Which variables interact is found first, with few evaluations: only those get a mixed derivative. An x
    of shape (N, K) gives the Hessian at each of its K points, as Derivatives; with diagonal, f works element by element
    and its second derivative at every element is found in one sweep.
    """
    found = _differentiate(f, x, args, options, 2)
    ask, opt = found[1], found[2]

    def shape(v):
        if ask.scalar_in:
            return v[0][0]
        if opt.diagonal:
            v = [row[0] for row in v]
        return _as_numpy(v) if ask.numpy_in else v

    return _shaped(found, x, shape)


@_public
def hessian_each(f, xs, *args, **options):
    """The Hessian at each of the K columns of xs, an N x K table: Derivatives (what hessian gives of xs)."""
    if not _is_table(xs):
        raise ValueError("xs must be a table: N rows of K numbers")
    return hessian(f, xs, *args, **options)


@_public
def second_derivative(f, x, *args, **options):
    """The second derivative of a function of one number, and its error: Derivative(value, error), as hessian finds it."""
    return hessian(f, x, *args, **options)


@_public
def second_derivatives(f, x, *args, **options):
    """The second derivative of every f_i along its own x_i, f working element by element, in one sweep: Derivative."""
    options["diagonal"] = True
    return hessian(f, x, *args, **options)


def _carry(j, c):
    """J C J^T, a zero of C keeping a NaN of J out."""
    m = len(j)
    n = len(c)
    out = [[0.0] * m for _ in range(m)]
    for a in range(m):
        for b in range(a, m):
            s = 0.0
            for p in range(n):
                for q in range(n):
                    if c[p][q] == 0:
                        continue
                    s += j[a][p] * c[p][q] * j[b][q]
            out[a][b] = s
            out[b][a] = s
    return out


def _cov_of(cov, n):
    """A covariance from a number (n = 1), a vector of variances or a matrix."""
    if hasattr(cov, "tolist"):
        cov = cov.tolist()
    if isinstance(cov, (int, float)):
        return [[float(cov)]]
    if len(cov) and not isinstance(cov[0], (list, tuple)):
        return _diag([float(v) for v in cov])
    c = _mat(cov)
    if len(c) != n or any(len(r) != n for r in c):
        raise ValueError("the covariance must be %d x %d (cov_from_corr makes it from errors)" % (n, n))
    return c


def _propagated(y, c, scalar_out, numpy_in):
    if scalar_out:
        return Propagated(y[0], c[0][0])
    if numpy_in:
        return Propagated(_as_numpy(y), _as_numpy(c))
    return Propagated(y, c)


@_public
def propagate(f, x, cov, *args, **options):
    """First order: y = f(x) and cov(y) = J cov(x) J^T, J computed numerically. cov is a matrix, a vector of
    variances, or a number for a number x. Propagated(y, cov): numbers when f(x) is a number. An x of shape (N, K) is a
    table of K points: a list of K results, cov being that of every point or a list of K covariance matrices
    (cov_from_corr makes them from a table of errors)."""
    solved, ask, opt = _differentiate(f, x, args, options, 1)
    covs = cov.tolist() if hasattr(cov, "tolist") else cov
    each = _is_table(x) and not _is_scalar(covs) and len(covs) > 0 and _is_table(covs[0])
    if each and len(covs) not in (1, len(solved)):
        raise ValueError("%d covariances for %d points" % (len(covs), len(solved)))
    out = []
    for k, (value, error, y, _) in enumerate(solved):
        n = len(opt.mask) if opt.mask is not None else (len(y) if opt.diagonal else len(value[0]))
        c = _cov_of(covs[k if len(covs) > 1 else 0] if each else cov, n)
        if opt.diagonal:
            value = [[value[i][0] if i == j else 0.0 for j in range(n)] for i in range(len(value))]
        out.append(_propagated(y, _carry(value, c), bool(ask.scalar_out), ask.numpy_in))
    return out if _is_table(x) else out[0]


@_public
def propagate_each(f, xs, cov, *args, **options):
    """First order at each of the K columns of xs, an N x K table: the list propagate gives of xs."""
    if not _is_table(xs):
        raise ValueError("xs must be a table: N rows of K numbers")
    return propagate(f, xs, cov, *args, **options)


@_public
def propagate_second_order(f, x, cov, *args, **options):
    """Second order, for normal inputs: the mean of f moves by tr(H_a C)/2 and the covariance gains
    tr(H_a C H_b C)/2."""
    g, xv, scalar_in, numpy_in, state = _wrap(f, x, args)
    n = len(xv)
    c = _cov_of(cov, n)
    opt = _Options(**options)
    y = g(list(xv))
    value, error, calls = _derivative_matrix(g, xv, opt)
    if opt.diagonal:
        jm = [[value[i][0] if i == k else 0.0 for k in range(n)] for i in range(len(value))]
    else:
        jm = value
    first = _carry(jm, c)
    m = len(y)
    y2 = list(y)
    hc = []
    for a in range(m):
        h = _hessian(lambda v, a=a: g(v)[a], xv, opt)[0]
        hca = _matmul(h, c)
        hc.append(hca)
        tr = 0.0
        for i in range(n):
            tr += hca[i][i]
        y2[a] += 0.5 * tr
    cc = _copy(first)
    for a in range(m):
        for b in range(a, m):
            tr = 0.0
            for i in range(n):
                for k in range(n):
                    tr += hc[a][i][k] * hc[b][k][i]
            cc[a][b] += 0.5 * tr
            cc[b][a] = cc[a][b]
    return _propagated(y2, cc, bool(state["scalar_out"]), numpy_in)


def _factor(cov):
    l = _cholesky(cov)
    if l is not None:
        return l
    top = 0.0
    for i in range(len(cov)):
        top = _max(top, abs(cov[i][i]))
    jitter = top * 1e-14 if top > 0 else 1e-300
    t = 0
    while t < 20 and l is None:
        c = _copy(cov)
        for i in range(len(c)):
            c[i][i] += jitter
        l = _cholesky(c)
        t += 1
        jitter *= 10
    if l is None:
        raise ValueError("the covariance is not positive semi-definite")
    return l


@_public
def propagate_mc(f, x, cov, n=100000, seed=1, args=()):
    """By sampling: x drawn n times from the normal distribution of mean x and covariance cov (seeded).
    MonteCarlo(mean, cov, quantiles [15.87 %, 50 %, 84.13 %] of each output, samples)."""
    if n < 2:
        raise ValueError("at least 2 samples")
    g, xv, scalar_in, numpy_in, state = _wrap(f, x, tuple(args))
    d = len(xv)
    l = _factor(_cov_of(cov, d))
    rng = Rng(seed)
    ys = None
    for s in range(n):
        z = [rng.normal() for _ in range(d)]
        xs = list(xv)
        for i in range(d):
            v = 0.0
            for k in range(i + 1):
                v += l[i][k] * z[k]
            xs[i] += v
        y = g(xs)
        if ys is None:
            ys = [[0.0] * n for _ in range(len(y))]
        for a in range(len(y)):
            ys[a][s] = y[a]
    m = len(ys)
    mean = [0.0] * m
    for a in range(m):
        s = 0.0
        for k in range(n):
            s += ys[a][k]
        mean[a] = s / n
    c = [[0.0] * m for _ in range(m)]
    for a in range(m):
        for b in range(a, m):
            s = 0.0
            for k in range(n):
                s += (ys[a][k] - mean[a]) * (ys[b][k] - mean[b])
            c[a][b] = s / (n - 1)
            c[b][a] = c[a][b]
    q = []
    for a in range(m):
        srt = sorted(ys[a])
        q.append([quantile_sorted(srt, 0.15865525393145707), quantile_sorted(srt, 0.5),
                  quantile_sorted(srt, 0.8413447460685429)])
    if state["scalar_out"]:
        return MonteCarlo(mean[0], c[0][0], q[0], n)
    return MonteCarlo(mean, c, q, n)


# ====================================================================================================================
# Descriptive statistics
# ====================================================================================================================

def _check(x, w):
    if x is None or len(x) == 0:
        raise ValueError("no values")
    if w is not None and len(w) != len(x):
        raise ValueError("one weight per value")


def _ones(n):
    return [1.0] * n


@_public
def n_eff(w):
    """The effective number of entries of weights: (Σw)² / Σw²."""
    w = _vec(w)
    s = 0.0
    s2 = 0.0
    for v in w:
        s += v
        s2 += v * v
    return s * s / s2 if s2 > 0 else 0.0


def _wmean(x, w):
    sw = 0.0
    swx = 0.0
    for i in range(len(x)):
        sw += w[i]
        swx += w[i] * x[i]
    return swx / sw


def _moment(x, w, m, k):
    sw = 0.0
    s = 0.0
    for i in range(len(x)):
        d = x[i] - m
        p = 1.0
        for _ in range(k):
            p *= d
        sw += w[i]
        s += w[i] * p
    return s / sw


def _prep(x, w):
    x = _vec(x)
    w = _vec(w)
    _check(x, w)
    return x, (_ones(len(x)) if w is None else w), w


@_public
def mean(x, w=None):
    """The mean and its error (the standard deviation over the root of the effective entries)."""
    x, ww, w = _prep(x, w)
    ne = n_eff(ww)
    m = _wmean(x, ww)
    var = _moment(x, ww, m, 2) * (ne / (ne - 1) if ne > 1 else _NAN)
    return Value(m, _sqrt(var / ne))


@_public
def variance(x, w=None):
    """The unbiased variance and its error (from the fourth moment, for any distribution)."""
    x, ww, w = _prep(x, w)
    ne = n_eff(ww)
    m = _wmean(x, ww)
    m2 = _moment(x, ww, m, 2)
    m4 = _moment(x, ww, m, 4)
    if not (ne > 1):
        return Value(_NAN, _NAN)
    var = m2 * ne / (ne - 1)
    v2 = m4 / ne - var * var * (ne - 3) / (ne * (ne - 1))
    if not (v2 > 0):
        v2 = 2 * var * var / (ne - 1)
    return Value(var, _sqrt(v2))


@_public
def std(x, w=None):
    """The standard deviation and its error."""
    v = variance(x, w)
    s = _sqrt(v.value)
    return Value(s, v.error / (2 * s) if s > 0 else 0.0)


@_public
def rms(x, w=None):
    """The root mean square sqrt(Σw x² / Σw) and its error."""
    x, ww, w = _prep(x, w)
    ne = n_eff(ww)
    x2 = [v * v for v in x]
    m2 = _wmean(x2, ww)
    r = _sqrt(m2)
    v = _moment(x2, ww, m2, 2) * (ne / (ne - 1) if ne > 1 else _NAN)
    return Value(r, _sqrt(v / ne) / (2 * r) if r > 0 else 0.0)


@_public
def skewness(x, w=None):
    """The skewness, corrected for the sample's size, and its standard error."""
    x, ww, w = _prep(x, w)
    n = n_eff(ww)
    m = _wmean(x, ww)
    m2 = _moment(x, ww, m, 2)
    m3 = _moment(x, ww, m, 3)
    g1 = _div(m3, _pow(m2, 1.5))
    value = g1 * _sqrt(n * (n - 1)) / (n - 2) if n > 2 else _NAN
    se = _sqrt(6 * n * (n - 1) / ((n - 2) * (n + 1) * (n + 3))) if n > 2 else _NAN
    return Value(value, se)


@_public
def kurtosis(x, w=None):
    """The excess kurtosis, corrected for the sample's size, and its standard error."""
    x, ww, w = _prep(x, w)
    n = n_eff(ww)
    m = _wmean(x, ww)
    m2 = _moment(x, ww, m, 2)
    m4 = _moment(x, ww, m, 4)
    g2 = _div(m4, m2 * m2) - 3
    value = ((n + 1) * g2 + 6) * (n - 1) / ((n - 2) * (n - 3)) if n > 3 else _NAN
    ses = _sqrt(6 * n * (n - 1) / ((n - 2) * (n + 1) * (n + 3))) if n > 2 else _NAN
    se = 2 * ses * _sqrt((n * n - 1) / ((n - 3) * (n + 5))) if n > 3 else _NAN
    return Value(value, se)


@_public
def quantile_sorted(s, q):
    """The q-quantile of sorted values, interpolated between order statistics (h = (n - 1) q)."""
    n = len(s)
    if n == 0:
        return _NAN
    if n == 1:
        return float(s[0])
    h = (n - 1) * _min(1.0, _max(0.0, float(q)))
    if h != h:
        return _NAN
    lo = int(math.floor(h))
    if lo + 1 >= n:
        return float(s[n - 1])
    return s[lo] + (h - lo) * (s[lo + 1] - s[lo])


@_public
def quantile(x, q, w=None):
    """The q-quantile; with weights, the weighted distribution interpolated at the middle of each weight."""
    x = _vec(x)
    w = _vec(w)
    _check(x, w)
    q = float(q)
    if w is None:
        return quantile_sorted(sorted(x), q)
    idx = sorted(range(len(x)), key=lambda i: x[i])
    total = _sum(w)
    c = 0.0
    prev_p = _NAN
    prev_x = _NAN
    for i in idx:
        p = (c + 0.5 * w[i]) / total
        c += w[i]
        if p >= q:
            if prev_p != prev_p:
                return x[i]
            return prev_x + _div(q - prev_p, p - prev_p) * (x[i] - prev_x)
        prev_p = p
        prev_x = x[i]
    return prev_x


@_public
def median(x, w=None):
    """The median and its error (sqrt(π/2) σ / sqrt(n), the median's spread for a normal sample)."""
    m = quantile(x, 0.5, w)
    s = std(x, w)
    ne = len(_vec(x)) if w is None else n_eff(w)
    return Value(m, 1.2533141373155003 * s.value / _sqrt(ne))


@_public
def quantile_interval(x, q=0.5, cl=ONE_SIGMA):
    """A distribution-free interval of the q-quantile: two order statistics that hold it with probability cl."""
    s = sorted(_vec(x))
    n = len(s)
    a = 0.5 * (1 - cl)
    guess = int(math.floor(n * q - norm_isf(a) * _sqrt(n * q * (1 - q))))
    l = _max(1, _min(n, guess))
    while l > 1 and binom_cdf(l - 1, n, q) > a:
        l -= 1
    while l < n and binom_cdf(l, n, q) <= a:
        l += 1
    guess = int(math.ceil(n * q + norm_isf(a) * _sqrt(n * q * (1 - q))))
    u = _max(1, _min(n, guess))
    while u < n and binom_cdf(u - 1, n, q) < 1 - a:
        u += 1
    while u > 1 and binom_cdf(u - 2, n, q) >= 1 - a:
        u -= 1
    lo = s[l - 1] if binom_cdf(l - 1, n, q) <= a else -_INF
    hi = s[u - 1] if binom_cdf(u - 1, n, q) >= 1 - a else _INF
    return Interval(lo, hi)


@_public
def iqr(x):
    """The interquartile range."""
    s = sorted(_vec(x))
    return quantile_sorted(s, 0.75) - quantile_sorted(s, 0.25)


@_public
def mad(x):
    """The median absolute deviation, scaled to estimate σ for a normal sample."""
    s = sorted(_vec(x))
    m = quantile_sorted(s, 0.5)
    d = sorted(abs(v - m) for v in s)
    return 1.482602218505602 * quantile_sorted(d, 0.5)


@_public
def trimmed_mean(x, fraction=0.1):
    """The mean once a fraction is cut from each end, and its error (winsorized variance)."""
    if not (0 <= fraction < 0.5):
        raise ValueError("the fraction cut from each end is in [0, 0.5)")
    s = sorted(_vec(x))
    n = len(s)
    g = int(math.floor(fraction * n))
    tot = 0.0
    for i in range(g, n - g):
        tot += s[i]
    m = tot / (n - 2 * g)
    wz = list(s)
    for i in range(g):
        wz[i] = s[g]
        wz[n - 1 - i] = s[n - 1 - g]
    mw = 0.0
    for v in wz:
        mw += v
    mw /= n
    ss = 0.0
    for v in wz:
        ss += (v - mw) * (v - mw)
    sw = _sqrt(ss / (n - 1))
    gm = g / n
    return Value(m, sw / ((1 - 2 * gm) * _sqrt(n)))


@_public
def sigma_eff(x, fraction=ONE_SIGMA):
    """Half the width of the smallest interval holding a fraction of the values: Width(width, lo, hi)."""
    s = sorted(_vec(x))
    n = len(s)
    k = _max(1, int(math.ceil(fraction * n)))
    if k >= n:
        return Width(0.5 * (s[n - 1] - s[0]), s[0], s[n - 1])
    best = 0
    w = _INF
    for i in range(0, n - k + 1):
        d = s[i + k - 1] - s[i]
        if d < w:
            w = d
            best = i
    return Width(0.5 * w, s[best], s[best + k - 1])


@_public
def rms_central(x, fraction=0.9):
    """The standard deviation of the values in the smallest interval holding a fraction of them."""
    x = _vec(x)
    w = sigma_eff(x, fraction)
    a = [v for v in x if w.lo <= v <= w.hi]
    if len(a) < 2:
        return 0.0
    ones = _ones(len(a))
    m = _wmean(a, ones)
    return _sqrt(_moment(a, ones, m, 2))


@_public
def covariance(x, y):
    """The unbiased covariance of two samples."""
    x = _vec(x)
    y = _vec(y)
    if len(x) != len(y) or len(x) < 2:
        raise ValueError("two samples of the same size, at least 2")
    mx = _wmean(x, _ones(len(x)))
    my = _wmean(y, _ones(len(y)))
    s = 0.0
    for i in range(len(x)):
        s += (x[i] - mx) * (y[i] - my)
    return s / (len(x) - 1)


def _correlation_of(r, n, cl, se_scale):
    err = _sqrt(_max(0.0, 1 - r * r) / (n - 2)) if n > 2 else _NAN
    lo = _NAN
    hi = _NAN
    if n > 3 and abs(r) < 1:
        z = 0.5 * _log((1 + r) / (1 - r))
        se = se_scale / _sqrt(n - 3)
        k = _z_of(cl)
        lo = math.tanh(z - k * se)
        hi = math.tanh(z + k * se)
    elif abs(r) == 1:
        lo = r
        hi = r
    p = _NAN
    if n > 2:
        if abs(r) >= 1:
            p = 0.0
        else:
            t = r * _sqrt((n - 2) / (1 - r * r))
            p = 2 * t_cdf(-abs(t), n - 2)
    return Correlation(r, err, lo, hi, p)


@_public
def correlation(x, y, cl=ONE_SIGMA):
    """Pearson's correlation, its error, its interval at cl (Fisher's z) and the p-value of no correlation."""
    x = _vec(x)
    y = _vec(y)
    if len(x) != len(y) or len(x) < 3:
        raise ValueError("two samples of the same size, at least 3")
    n = len(x)
    mx = _wmean(x, _ones(n))
    my = _wmean(y, _ones(n))
    sxy = sxx = syy = 0.0
    for i in range(n):
        sxy += (x[i] - mx) * (y[i] - my)
        sxx += (x[i] - mx) * (x[i] - mx)
        syy += (y[i] - my) * (y[i] - my)
    r = sxy / _sqrt(sxx * syy) if (sxx > 0 and syy > 0) else _NAN
    return _correlation_of(r, n, cl, 1.0)


def _ranks(x):
    idx = sorted(range(len(x)), key=lambda i: x[i])
    r = [0.0] * len(x)
    i = 0
    while i < len(idx):
        j = i
        while j + 1 < len(idx) and x[idx[j + 1]] == x[idx[i]]:
            j += 1
        rank = 0.5 * (i + j) + 1
        for k in range(i, j + 1):
            r[idx[k]] = rank
        i = j + 1
    return r


@_public
def spearman(x, y, cl=ONE_SIGMA):
    """Spearman's rank correlation, its interval and p-value."""
    x = _vec(x)
    y = _vec(y)
    if len(x) != len(y) or len(x) < 3:
        raise ValueError("two samples of the same size, at least 3")
    c = correlation(_ranks(x), _ranks(y), cl)
    return _correlation_of(c.r, len(x), cl, 1.0300487)


@_public
def describe(x, w=None):
    """All the descriptive statistics of a sample at once."""
    x = _vec(x)
    w = _vec(w)
    _check(x, w)
    ww = _ones(len(x)) if w is None else w
    s = sorted(x)
    return Description(len(x), _sum(ww), n_eff(ww), mean(x, w), std(x, w), rms(x, w).value, skewness(x, w),
                       kurtosis(x, w), s[0], s[-1], median(x, w), quantile(x, 0.15865525393145707, w),
                       quantile(x, 0.8413447460685429, w), iqr(x), mad(x), sigma_eff(x, ONE_SIGMA))


# ====================================================================================================================
# Histograms and binning
# ====================================================================================================================

def _check_hist(edges, counts):
    if len(edges) != len(counts) + 1:
        raise ValueError("n bins need n + 1 edges")


def _centre(edges, i):
    return 0.5 * (edges[i] + edges[i + 1])


def _hist_n_eff(counts, errors):
    s = 0.0
    s2 = 0.0
    for i in range(len(counts)):
        s += counts[i]
        s2 += abs(counts[i]) if errors is None else errors[i] * errors[i]
    return s * s / s2 if s2 > 0 else 0.0


@_public
def hist_mean(edges, counts, errors=None):
    """A histogram's mean and its error, from the bin centres."""
    edges, counts, errors = _vec(edges), _vec(counts), _vec(errors)
    _check_hist(edges, counts)
    s = 0.0
    sx = 0.0
    for i in range(len(counts)):
        s += counts[i]
        sx += counts[i] * _centre(edges, i)
    m = sx / s
    v = 0.0
    for i in range(len(counts)):
        d = _centre(edges, i) - m
        v += counts[i] * d * d
    v /= s
    return Value(m, _sqrt(v / _hist_n_eff(counts, errors)))


@_public
def hist_std(edges, counts, errors=None):
    """A histogram's standard deviation and its error."""
    edges, counts, errors = _vec(edges), _vec(counts), _vec(errors)
    _check_hist(edges, counts)
    m = hist_mean(edges, counts, errors)
    s = 0.0
    v = 0.0
    for i in range(len(counts)):
        d = _centre(edges, i) - m.value
        s += counts[i]
        v += counts[i] * d * d
    sd = _sqrt(v / s)
    return Value(sd, sd / _sqrt(2 * _hist_n_eff(counts, errors)))


@_public
def hist_integral(counts, errors=None):
    """The sum of the contents and its error."""
    counts, errors = _vec(counts), _vec(errors)
    s = 0.0
    e2 = 0.0
    for i in range(len(counts)):
        s += counts[i]
        e2 += abs(counts[i]) if errors is None else errors[i] * errors[i]
    return Value(s, _sqrt(e2))


@_public
def hist_quantile(edges, counts, q):
    """The q-quantile of a histogram, the contents spread evenly in each bin."""
    edges, counts = _vec(edges), _vec(counts)
    _check_hist(edges, counts)
    total = 0.0
    for c in counts:
        total += _max(0.0, c)
    if not (total > 0):
        return _NAN
    target = q * total
    cum = 0.0
    for i in range(len(counts)):
        c = _max(0.0, counts[i])
        if c > 0 and cum + c >= target:
            return edges[i] + (edges[i + 1] - edges[i]) * (target - cum) / c
        cum += c
    return edges[-1]


@_public
def hist_median(edges, counts):
    return hist_quantile(edges, counts, 0.5)


@_public
def hist_mode(edges, counts):
    """The most probable value: the fullest bin's centre, moved by the parabola through it and its neighbours."""
    edges, counts = _vec(edges), _vec(counts)
    _check_hist(edges, counts)
    k = 0
    for i in range(1, len(counts)):
        if counts[i] > counts[k]:
            k = i
    c = _centre(edges, k)
    if k == 0 or k == len(counts) - 1:
        return c
    a = counts[k - 1]
    b = counts[k]
    d = counts[k + 1]
    den = a - 2 * b + d
    if not (den < 0):
        return c
    shift = 0.5 * (a - d) / den
    return c + shift * (edges[k + 1] - edges[k])


@_public
def hist_fwhm(edges, counts):
    """The full width at half maximum: Width(width, lo, hi)."""
    edges, counts = _vec(edges), _vec(counts)
    _check_hist(edges, counts)
    k = 0
    for i in range(1, len(counts)):
        if counts[i] > counts[k]:
            k = i
    half = 0.5 * counts[k]
    lo = edges[0]
    for i in range(k, 0, -1):
        if counts[i - 1] < half:
            x0 = _centre(edges, i - 1)
            x1 = _centre(edges, i)
            lo = x0 + (half - counts[i - 1]) / (counts[i] - counts[i - 1]) * (x1 - x0)
            break
    hi = edges[-1]
    for i in range(k, len(counts) - 1):
        if counts[i + 1] < half:
            x0 = _centre(edges, i)
            x1 = _centre(edges, i + 1)
            hi = x0 + (counts[i] - half) / (counts[i] - counts[i + 1]) * (x1 - x0)
            break
    return Width(hi - lo, lo, hi)


def _inverse_cdf(edges, cdf, p):
    n = len(cdf) - 1
    for i in range(n):
        if cdf[i + 1] >= p and cdf[i + 1] > cdf[i]:
            if p <= cdf[i]:
                return edges[i]
            return edges[i] + (edges[i + 1] - edges[i]) * (p - cdf[i]) / (cdf[i + 1] - cdf[i])
    return edges[n]


@_public
def hist_sigma_eff(edges, counts, fraction=ONE_SIGMA):
    """Half the width of the smallest interval holding a fraction of a histogram's contents."""
    edges, counts = _vec(edges), _vec(counts)
    _check_hist(edges, counts)
    n = len(counts)
    cdf = [0.0] * (n + 1)
    for i in range(n):
        cdf[i + 1] = cdf[i] + _max(0.0, counts[i])
    total = cdf[n]
    if not (total > 0):
        return Width(_NAN, _NAN, _NAN)
    for i in range(n + 1):
        cdf[i] /= total
    starts = []
    for i in range(n + 1):
        if cdf[i] <= 1 - fraction:
            starts.append(cdf[i])
        p = cdf[i] - fraction
        if p >= 0:
            starts.append(p)
    best = _INF
    blo = bhi = _NAN
    for p in starts:
        a = _inverse_cdf(edges, cdf, p)
        b = _inverse_cdf(edges, cdf, _min(1.0, p + fraction))
        if b - a < best:
            best = b - a
            blo = a
            bhi = b
    return Width(0.5 * best, blo, bhi)


@_public
def bin_errors(counts, method="garwood", cl=ONE_SIGMA):
    """The errors of each bin below and above its content: [[below...], [above...]]. "sqrt", "garwood" (exact
    central Poisson interval) or "bayes"."""
    counts = _vec(counts)
    method = (method or "garwood").lower()
    lo = [0.0] * len(counts)
    hi = [0.0] * len(counts)
    for i in range(len(counts)):
        n = counts[i]
        if method == "sqrt":
            lo[i] = _sqrt(abs(n))
            hi[i] = lo[i]
        else:
            iv = poisson_interval(_max(0.0, float(round(n))), cl, method)
            lo[i] = n - iv.lo
            hi[i] = iv.hi - n
    return [lo, hi]


def _skewness_biased(x):
    w = _ones(len(x))
    m = _wmean(x, w)
    return _moment(x, w, m, 3) / _pow(_moment(x, w, m, 2), 1.5)


@_public
def bin_width(x, rule="fd"):
    """The width of a bin by a rule: "sturges", "sqrt", "rice", "scott", "fd" (Freedman-Diaconis) or "doane"."""
    xv = _vec(x)
    s = sorted(xv)
    n = len(s)
    rng = s[n - 1] - s[0]
    r = (rule or "fd").lower()
    if r == "sturges":
        return rng / (_log(n) / _log(2) + 1)
    if r == "sqrt":
        return rng / _sqrt(n)
    if r == "rice":
        return rng / (2 * _cbrt(n))
    if r == "scott":
        return _cbrt(24 * _sqrt(math.pi) / n) * std(xv).value
    if r == "doane":
        if n <= 2:
            return rng
        g1 = abs(_skewness_biased(xv))
        sg1 = _sqrt(6.0 * (n - 2) / ((n + 1.0) * (n + 3)))
        return rng / (1 + _log(n) / _log(2) + _log(1 + g1 / sg1) / _log(2))
    if r in ("fd", "freedman-diaconis", "freedman_diaconis"):
        return 2 * (quantile_sorted(s, 0.75) - quantile_sorted(s, 0.25)) / _cbrt(n)
    raise ValueError("unknown rule %s (sturges, sqrt, rice, scott, fd, doane)" % rule)


@_public
def bin_count(x, rule="fd"):
    """How many bins a rule gives the range of the values."""
    x = _vec(x)
    w = bin_width(x, rule)
    lo = x[0]
    hi = x[0]
    for v in x:
        lo = _min(lo, v)
        hi = _max(hi, v)
    return _max(1, int(math.ceil((hi - lo) / w))) if w > 0 else 1


def _backtrack(edges, last, n):
    cps = []
    ind = n
    while ind > 0:
        cps.append(ind)
        ind = last[ind - 1]
    cps.append(0)
    return [edges[i] for i in reversed(cps)]


@_public
def bayesian_blocks(t, weights=None, p0=0.05):
    """Bayesian blocks of events: the edges of the optimal piecewise-constant histogram (p0 the false-alarm
    probability of a change point)."""
    t = _vec(t)
    weights = _vec(weights)
    _check(t, weights)
    idx = sorted(range(len(t)), key=lambda i: t[i])
    xs = []
    ws = []
    for i in idx:
        v = t[i]
        w = 1.0 if weights is None else weights[i]
        if xs and xs[-1] == v:
            ws[-1] += w
        else:
            xs.append(v)
            ws.append(w)
    n = len(xs)
    if n == 1:
        return [xs[0], xs[0]]
    edges = [0.0] * (n + 1)
    edges[0] = xs[0]
    for i in range(1, n):
        edges[i] = 0.5 * (xs[i - 1] + xs[i])
    edges[n] = xs[n - 1]
    block_length = [edges[n] - edges[i] for i in range(n + 1)]
    ncp = 4 - _log(73.53 * p0 * _pow(n, -0.478))
    best = [0.0] * n
    last = [0] * n
    for r in range(n):
        count = 0.0
        top = -_INF
        arg = 0
        for i in range(r, -1, -1):
            count += ws[i]
            width = block_length[i] - block_length[r + 1]
            if width > 0 and count > 0:
                fit = count * (_log(count) - _log(width))
            else:
                fit = _INF if count > 0 else 0.0
            a = fit - ncp + (best[i - 1] if i > 0 else 0.0)
            if a >= top:
                top = a
                arg = i
        best[r] = top
        last[r] = arg
    return _backtrack(edges, last, n)


@_public
def bayesian_blocks_measures(x, y, sigma):
    """Bayesian blocks of point measurements y(x) ± sigma: the edges in x of the piecewise-constant fit."""
    x, y, sigma = _vec(x), _vec(y), _vec(sigma)
    n = len(x)
    if len(y) != n or len(sigma) != n:
        raise ValueError("x, y and sigma of the same length")
    idx = sorted(range(n), key=lambda i: x[i])
    edges = [0.0] * (n + 1)
    edges[0] = x[idx[0]]
    for i in range(1, n):
        edges[i] = 0.5 * (x[idx[i - 1]] + x[idx[i]])
    edges[n] = x[idx[n - 1]]
    ncp = 1.32 + 0.577 * math.log10(n)
    best = [0.0] * n
    last = [0] * n
    for r in range(n):
        a = 0.0
        b = 0.0
        top = -_INF
        arg = 0
        for i in range(r, -1, -1):
            k = idx[i]
            w = 1 / (sigma[k] * sigma[k])
            a += 0.5 * w
            b -= y[k] * w
            v = b * b / (4 * a) - ncp + (best[i - 1] if i > 0 else 0.0)
            if v >= top:
                top = v
                arg = i
        best[r] = top
        last[r] = arg
    return _backtrack(edges, last, n)


@_public
def kde_bandwidth(x, rule="scott"):
    """A Gaussian kernel's bandwidth: "scott" (1.06 σ n^-1/5) or "silverman" (0.9 _min(σ, IQR/1.34) n^-1/5)."""
    x = _vec(x)
    s = std(x).value
    n = float(len(x))
    if (rule or "").lower() == "silverman":
        spread = _min(s, iqr(x) / 1.349)
        return 0.9 * (spread if spread > 0 else s) * _pow(n, -0.2)
    return 1.0592238410488122 * s * _pow(n, -0.2)


@_public
def kde(x, points, bandwidth=None):
    """The Gaussian kernel density estimate of the values at the points (bandwidth None: Scott's rule)."""
    x = _vec(x)
    points = _vec(points)
    bw = kde_bandwidth(x, "scott") if bandwidth is None else float(bandwidth)
    out = [0.0] * len(points)
    norm = 1 / (len(x) * bw * _SQRT2PI)
    for p in range(len(points)):
        s = 0.0
        for v in x:
            u = (points[p] - v) / bw
            s += _exp(-0.5 * u * u)
        out[p] = s * norm
    return out


@_public
def ratio(a, ea, b, eb):
    """a / b with uncorrelated errors."""
    r = _div(a, b)
    e = _sqrt(_div(ea * ea, b * b) + _div(a * a * eb * eb, b * b * b * b))
    return Value(r, e)


@_public
def asymmetry(a, ea, b, eb):
    """(a - b) / (a + b) with uncorrelated errors."""
    s = a + b
    v = _div(a - b, s)
    e = _div(2, s * s) * _sqrt(b * b * ea * ea + a * a * eb * eb)
    return Value(v, e)


@_public
def asymmetry_counts(a, b):
    """(a - b) / (a + b) of two Poisson counts."""
    return asymmetry(a, _sqrt(a), b, _sqrt(b))


@_public
def ratio_counts(n1, n2, cl=ONE_SIGMA):
    """The ratio of two Poisson means from their counts n1 / n2, with its exact interval at cl."""
    p = efficiency(n1, n1 + n2, cl, "clopper_pearson")
    lo = p.lo / (1 - p.lo)
    hi = _INF if p.hi >= 1 else p.hi / (1 - p.hi)
    return Estimate(_div(n1, n2), lo, hi)


# ====================================================================================================================
# Counting: intervals and limits
# ====================================================================================================================

@_public
def poisson_interval(n, cl=ONE_SIGMA, method="garwood"):
    """The interval of a Poisson mean from a count n at cl: "garwood" (exact central), "sqrt", "score", "bayes"
    (central, flat prior), "bayes_hpd" (shortest, flat prior) or "feldman_cousins"."""
    n = float(n)
    if n < 0:
        raise ValueError("a count is >= 0")
    a = 1 - cl
    m = (method or "garwood").lower()
    if m in ("garwood", "exact", "neyman"):
        return Interval(0.0 if n == 0 else 0.5 * chi2_ppf(0.5 * a, 2 * n), 0.5 * chi2_isf(0.5 * a, 2 * n + 2))
    if m in ("sqrt", "normal"):
        e = _z_of(cl) * _sqrt(n)
        return Interval(_max(0.0, n - e), n + e)
    if m in ("score", "pearson"):
        z = _z_of(cl)
        c = n + 0.5 * z * z
        d = z * _sqrt(n + 0.25 * z * z)
        return Interval(_max(0.0, c - d), c + d)
    if m == "bayes":
        return Interval(gamma_p_inv(n + 1, 0.5 * a), gamma_q_inv(n + 1, 0.5 * a))
    if m in ("bayes_hpd", "hpd"):
        if n == 0:
            return Interval(0.0, -_log(a))
        return _hpd(lambda v: gamma_p(n + 1, v), lambda p: gamma_p_inv(n + 1, p), lambda v: n * _log(v) - v,
                    0.0, n, cl)
    if m in ("feldman_cousins", "fc"):
        return feldman_cousins(n, 0.0, cl)
    raise ValueError("unknown method %s (garwood, sqrt, score, bayes, bayes_hpd, feldman_cousins)" % method)


def _hpd(cdf, icdf, log_pdf, lower, mode, cl):
    lo = lower
    hi = icdf(1 - cl)
    hi = _min(hi, mode)
    for _ in range(200):
        l = 0.5 * (lo + hi)
        u = icdf(_min(1.0, cdf(l) + cl))
        g = log_pdf(u) - log_pdf(l)
        if g > 0:
            lo = l
        else:
            hi = l
        if hi - lo <= 1e-15 * _max(1.0, abs(hi)):
            break
    l = 0.5 * (lo + hi)
    return Interval(l, icdf(_min(1.0, cdf(l) + cl)))


def _fc_rank(n, lam, b):
    best = _max(n, b)
    if n == 0:
        return -lam + best
    if best == 0:
        return -_INF
    return n * _log(lam / best) - lam + best


def _fc_acceptance(mu, b, cl):
    lam = mu + b
    peak = int(math.floor(_max(lam, b)))
    while peak > 0 and _fc_rank(peak - 1, lam, b) >= _fc_rank(peak, lam, b):
        peak -= 1
    while _fc_rank(peak + 1, lam, b) > _fc_rank(peak, lam, b):
        peak += 1
    lo = peak
    hi = peak
    s = poisson_pmf(peak, lam)
    guard = 0
    while s < cl and guard < 10000000:
        guard += 1
        rl = _fc_rank(lo - 1, lam, b) if lo > 0 else -_INF
        rr = _fc_rank(hi + 1, lam, b)
        if rl >= rr:
            lo -= 1
            s += poisson_pmf(lo, lam)
        else:
            hi += 1
            s += poisson_pmf(hi, lam)
    return lo, hi


def _belt_interval(accepted, frm, to, steps, floor, ceiling):
    first = -1
    last = -1
    step = (to - frm) / steps
    for _ in range(8):
        first = -1
        last = -1
        for i in range(steps + 1):
            mu = frm + i * step
            if accepted(mu):
                if first < 0:
                    first = i
                last = i
        if first < 0:
            return Interval(_NAN, _NAN)
        again = False
        if last == steps and to < ceiling:
            to = _min(ceiling, frm + 2 * (to - frm))
            again = True
        if first == 0 and frm > floor:
            frm = _max(floor, frm - (to - frm))
            again = True
        if not again:
            break
        step = (to - frm) / steps
    if first == 0:
        lo = frm
    else:
        a = frm + (first - 1) * step
        c = frm + first * step
        for _ in range(60):
            m = 0.5 * (a + c)
            if accepted(m):
                c = m
            else:
                a = m
        lo = c
    if last == steps:
        hi = frm + last * step
    else:
        a = frm + last * step
        c = frm + (last + 1) * step
        for _ in range(60):
            m = 0.5 * (a + c)
            if accepted(m):
                a = m
            else:
                c = m
        hi = a
    return Interval(lo, hi)


@_public
def feldman_cousins(n, b=0.0, cl=0.9):
    """The Feldman-Cousins unified interval of a signal mean s >= 0 from a count n over a known background b."""
    n = float(n)
    b = float(b)
    root = _sqrt(n + 1)
    frm = _max(0.0, n - b - 8 * root - 5)
    to = _max(n - b, 0.0) + 8 * root + 10

    def accepted(mu):
        lo, hi = _fc_acceptance(mu, b, cl)
        return lo <= n <= hi

    return _belt_interval(accepted, frm, to, 2000, 0.0, _INF)


@_public
def upper_limit(n, b=0.0, cl=0.95, method="cls"):
    """The upper limit on a signal mean from a count n over a known background b: "classical", "bayes" (flat
    prior on s >= 0), "cls" (the same for one count) or "feldman_cousins"."""
    n = float(n)
    b = float(b)
    m = (method or "cls").lower()
    if m in ("classical", "neyman"):
        return 0.5 * chi2_isf(1 - cl, 2 * n + 2) - b
    if m in ("bayes", "cls"):
        return gamma_q_inv(n + 1, (1 - cl) * gamma_q(n + 1, b)) - b
    if m in ("feldman_cousins", "fc"):
        return feldman_cousins(n, b, cl).hi
    raise ValueError("unknown method %s (classical, bayes, cls, feldman_cousins)" % method)


@_public
def cls_counting(n, s, b):
    """CLs of a signal s for a count n over a background b: Cls(cls, clsb, clb, None)."""
    clsb = poisson_cdf(n, s + b)
    clb = poisson_cdf(n, b)
    return Cls(clsb / clb, clsb, clb, None)


@_public
def expected_upper_limit(b, cl=0.95, method="cls"):
    """The expected upper limit with a background b alone, at -2 .. +2 standard deviations: Limit."""
    e = []
    for k in range(-2, 3):
        n = poisson_ppf(norm_cdf(k), b)
        e.append(upper_limit(n, b, cl, method))
    return Limit(e[2], e)


@_public
def signal_yield(n, b, sigma_b=0.0):
    """The signal of a count over a background: n - b, with sqrt(n + σ_b²)."""
    return Value(n - b, _sqrt(n + sigma_b * sigma_b))


@_public
def sideband_subtraction(n_on, n_off, alpha, sigma_alpha=0.0):
    """n_on - α n_off, the background of the signal region scaled from a sideband."""
    return Value(n_on - alpha * n_off, _sqrt(n_on + alpha * alpha * n_off + n_off * n_off * sigma_alpha * sigma_alpha))


@_public
def punzi(efficiency, b, a=5.0):
    """The figure of merit of a selection for a search at a sigmas: ε / (a/2 + sqrt(B))."""
    return efficiency / (0.5 * a + _sqrt(b))


# ====================================================================================================================
# Significance
# ====================================================================================================================

@_public
def z_sqrt_b(s, b):
    return _div(s, _sqrt(b))


@_public
def z_sqrt_sb(s, b):
    return _div(s, _sqrt(s + b))


@_public
def z_asimov(s, b, sigma_b=0.0):
    """The median discovery significance of a signal s over a background b (known, or ± σ_b)."""
    s = float(s)
    b = float(b)
    if not (b > 0):
        return _NAN
    if not (sigma_b > 0):
        q = 2 * ((s + b) * _log1p(s / b) - s)
    else:
        v = sigma_b * sigma_b
        q = 2 * ((s + b) * _log((s + b) * (b + v) / (b * b + (s + b) * v)) - b * b / v * _log1p(v * s / (b * (b + v))))
    return math.copysign(_sqrt(_max(0.0, q)), s)


@_public
def z_poisson(n, b):
    """The observed significance of n counts over a known background b: P(N >= n | b)."""
    p = 1.0 if n <= 0 else gamma_p(_floor(float(n)), b)
    return Significance(norm_isf(p), p)


@_public
def z_bi(n_on, n_off, tau):
    """The significance of an on/off measurement, the control region tau times larger."""
    p = 1.0 if n_on <= 0 else beta_i(n_on, n_off + 1, 1 / (1 + tau))
    return Significance(norm_isf(p), p)


@_public
def z_bi_uncertain(n_on, b, sigma_b):
    """Z_Bi of n_on counts over a background b known to ± σ_b."""
    tau = b / (sigma_b * sigma_b)
    return z_bi(n_on, tau * b, tau)


@_public
def z_li_ma(n_on, n_off, alpha):
    """The on/off significance of n_on and n_off counts, alpha the ratio of on to off exposures."""
    t = n_on + n_off
    s = 0.0
    if n_on > 0:
        s += n_on * _log((1 + alpha) / alpha * n_on / t)
    if n_off > 0:
        s += n_off * _log((1 + alpha) * n_off / t)
    return math.copysign(_sqrt(_max(0.0, 2 * s)), n_on - alpha * n_off)


@_public
def z_from_llr(delta2nll, dof=1):
    """The significance of a likelihood ratio Δ(-2 ln L) with dof degrees of freedom."""
    p = chi2_sf(delta2nll, dof)
    return Significance(norm_isf(0.5 * p), p)


@_public
def global_p_trials(p, trials, method="sidak"):
    """The global p-value of the smallest local one among independent trials: "sidak" or "bonferroni"."""
    if (method or "").lower() == "bonferroni":
        return _min(1.0, trials * p)
    return -math.expm1(trials * _log1p(-p))


@_public
def global_p_upcrossings(z_local, n_ref, z_ref):
    """The global significance of a local one in a scan, from the upcrossings counted at a lower level."""
    p = _min(1.0, norm_sf(z_local) + n_ref * _exp(-0.5 * (z_local * z_local - z_ref * z_ref)))
    return Significance(norm_isf(p), p)


@_public
def combine_p_fisher(ps):
    """Independent p-values combined by Fisher's method."""
    ps = _vec(ps)
    x = 0.0
    for p in ps:
        x += -2 * _log(p)
    p = chi2_sf(x, 2.0 * len(ps))
    return Significance(norm_isf(p), p)


@_public
def combine_z_stouffer(zs, w=None):
    """Independent significances combined by Stouffer's method, weights optional."""
    zs = _vec(zs)
    w = _vec(w)
    s = 0.0
    s2 = 0.0
    for i in range(len(zs)):
        wi = 1.0 if w is None else w[i]
        s += wi * zs[i]
        s2 += wi * wi
    z = s / _sqrt(s2)
    return Significance(z, norm_sf(z))


@_public
def signal_for_significance(b, z=5.0, sigma_b=0.0):
    """The signal that gives a median significance z over a background b (± σ_b)."""
    lo = 0.0
    hi = _max(1.0, z * _sqrt(b))
    while z_asimov(hi, b, sigma_b) < z and hi < 1e300:
        hi *= 2
    for _ in range(200):
        m = 0.5 * (lo + hi)
        if z_asimov(m, b, sigma_b) < z:
            lo = m
        else:
            hi = m
        if hi - lo <= 1e-14 * hi:
            break
    return 0.5 * (lo + hi)


# ====================================================================================================================
# Efficiencies
# ====================================================================================================================

@_public
def efficiency(k, n, cl=ONE_SIGMA, method="clopper_pearson"):
    """An efficiency k / n and its interval at cl: Estimate(value, lo, hi). Methods: "wald", "wilson",
    "clopper_pearson" (exact), "agresti_coull", "jeffreys", "bayes", "bayes_hpd", "feldman_cousins", "mid_p"."""
    k = float(k)
    n = float(n)
    if k < 0 or n < 0 or k > n:
        raise ValueError("an efficiency needs 0 <= k <= n")
    if n == 0:
        return Estimate(_NAN, 0.0, 1.0)
    p = k / n
    a = 1 - cl
    z = _z_of(cl)
    m = (method or "clopper_pearson").lower()
    if m in ("wald", "normal"):
        e = z * _sqrt(p * (1 - p) / n)
        return Estimate(p, _max(0.0, p - e), _min(1.0, p + e))
    if m == "wilson":
        z2 = z * z
        d = 1 + z2 / n
        c = (p + z2 / (2 * n)) / d
        h = z * _sqrt(p * (1 - p) / n + z2 / (4 * n * n)) / d
        return Estimate(p, _max(0.0, c - h), _min(1.0, c + h))
    if m in ("clopper_pearson", "exact"):
        return Estimate(p, 0.0 if k == 0 else beta_i_inv(k, n - k + 1, 0.5 * a),
                        1.0 if k == n else beta_i_inv(k + 1, n - k, 1 - 0.5 * a))
    if m == "agresti_coull":
        nt = n + z * z
        pt = (k + 0.5 * z * z) / nt
        e = z * _sqrt(pt * (1 - pt) / nt)
        return Estimate(p, _max(0.0, pt - e), _min(1.0, pt + e))
    if m == "jeffreys":
        return Estimate(p, 0.0 if k == 0 else beta_i_inv(k + 0.5, n - k + 0.5, 0.5 * a),
                        1.0 if k == n else beta_i_inv(k + 0.5, n - k + 0.5, 1 - 0.5 * a))
    if m == "bayes":
        return Estimate(p, beta_i_inv(k + 1, n - k + 1, 0.5 * a), beta_i_inv(k + 1, n - k + 1, 1 - 0.5 * a))
    if m in ("bayes_hpd", "hpd"):
        if k == 0:
            return Estimate(p, 0.0, 1 - _pow(a, 1 / (n + 1)))
        if k == n:
            return Estimate(p, _pow(a, 1 / (n + 1)), 1.0)
        iv = _hpd(lambda v: beta_i(k + 1, n - k + 1, v), lambda q: beta_i_inv(k + 1, n - k + 1, q),
                  lambda v: k * _log(v) + (n - k) * _log1p(-v), 0.0, p, cl)
        return Estimate(p, iv.lo, iv.hi)
    if m in ("feldman_cousins", "fc"):
        iv = feldman_cousins_binomial(k, n, cl)
        return Estimate(p, iv.lo, iv.hi)
    if m == "mid_p":
        lo = 0.0
        if k > 0:
            x0 = 0.0
            x1 = p
            for _ in range(200):
                mm = 0.5 * (x0 + x1)
                f = binom_sf(k, n, mm) + 0.5 * binom_pmf(k, n, mm)
                if f < 0.5 * a:
                    x0 = mm
                else:
                    x1 = mm
            lo = 0.5 * (x0 + x1)
        hi = 1.0
        if k < n:
            x0 = p
            x1 = 1.0
            for _ in range(200):
                mm = 0.5 * (x0 + x1)
                f = binom_cdf(k - 1, n, mm) + 0.5 * binom_pmf(k, n, mm)
                if f > 0.5 * a:
                    x0 = mm
                else:
                    x1 = mm
            hi = 0.5 * (x0 + x1)
        return Estimate(p, lo, hi)
    raise ValueError("unknown method %s (wald, wilson, clopper_pearson, agresti_coull, jeffreys, bayes, bayes_hpd, "
                     "feldman_cousins, mid_p)" % method)


def _binom_log_pmf(k, n, p):
    if p <= 0:
        return 0.0 if k == 0 else -_INF
    if p >= 1:
        return 0.0 if k == n else -_INF
    return lgamma(n + 1) - lgamma(k + 1) - lgamma(n - k + 1) + k * _log(p) + (n - k) * _log1p(-p)


@_public
def feldman_cousins_binomial(k, n, cl=ONE_SIGMA):
    """The Feldman-Cousins unified interval of an efficiency."""
    k = float(k)
    n = float(n)
    nn = int(math.floor(n + 0.5))

    def accepted(eps):
        rank = [_binom_log_pmf(j, n, eps) - _binom_log_pmf(j, n, j / n) for j in range(nn + 1)]
        peak = 0
        for j in range(nn + 1):
            if rank[j] > rank[peak]:
                peak = j
        lo = peak
        hi = peak
        s = _exp(_binom_log_pmf(peak, n, eps))
        while s < cl and (lo > 0 or hi < nn):
            rl = rank[lo - 1] if lo > 0 else -_INF
            rr = rank[hi + 1] if hi < nn else -_INF
            if rl >= rr:
                lo -= 1
                s += _exp(_binom_log_pmf(lo, n, eps))
            else:
                hi += 1
                s += _exp(_binom_log_pmf(hi, n, eps))
        return lo <= k <= hi

    return _belt_interval(accepted, 0.0, 1.0, 2000, 0.0, 1.0)


@_public
def efficiency_weighted(sw_pass, sw2_pass, sw_total, sw2_total):
    """An efficiency of weighted events: Σw passing / Σw in all, with its error."""
    e = sw_pass / sw_total
    v = ((1 - 2 * e) * sw2_pass + e * e * sw2_total) / (sw_total * sw_total)
    return Value(e, _sqrt(_max(0.0, v)))


# ====================================================================================================================
# Combination and systematics
# ====================================================================================================================

@_public
def weighted_average(x, sigma):
    """The weighted average of measurements x ± σ, its χ², p-value and scale factor S = sqrt(χ²/(N-1))."""
    x, sigma = _vec(x), _vec(sigma)
    sw = 0.0
    swx = 0.0
    for i in range(len(x)):
        w = 1 / (sigma[i] * sigma[i])
        sw += w
        swx += w * x[i]
    m = swx / sw
    chi2 = 0.0
    for i in range(len(x)):
        chi2 += (x[i] - m) * (x[i] - m) / (sigma[i] * sigma[i])
    ndf = len(x) - 1
    scale = _sqrt(chi2 / ndf) if ndf > 0 else _NAN
    return Average(m, 1 / _sqrt(sw), chi2, ndf, chi2_sf(chi2, ndf) if ndf > 0 else _NAN, scale)


@_public
def scaled_average(x, sigma):
    """The weighted average with its error scaled by S when S > 1."""
    a = weighted_average(x, sigma)
    f = a.scale if a.scale > 1 else 1.0
    return Average(a.mean, a.error * f, a.chi2, a.ndf, a.pvalue, a.scale)


@_public
def blue(x, cov):
    """Correlated measurements of one quantity combined by the best linear unbiased estimate."""
    x = _vec(x)
    n = len(x)
    inv = _inverse(_mat(cov))
    if inv is None:
        raise ValueError("the covariance is singular")
    u = [0.0] * n
    total = 0.0
    for i in range(n):
        s = 0.0
        for j in range(n):
            s += inv[i][j]
        u[i] = s
        total += s
    w = [0.0] * n
    m = 0.0
    for i in range(n):
        w[i] = u[i] / total
        m += w[i] * x[i]
    r = [x[i] - m for i in range(n)]
    chi2 = _quadratic(inv, r)
    ndf = n - 1
    return Blue(m, _sqrt(1 / total), w, chi2, ndf, chi2_sf(chi2, ndf) if ndf > 0 else _NAN)


@_public
def quadrature(*errors):
    """Uncorrelated errors added in quadrature: quadrature(a, b, c) or quadrature([a, b, c])."""
    if len(errors) == 1 and not isinstance(errors[0], (int, float)):
        errors = _vec(errors[0])
    s = 0.0
    for e in errors:
        s += e * e
    return _sqrt(s)


@_public
def symmetrize(plus, minus):
    """An asymmetric error made symmetric: Value(the shift of the centre, the error)."""
    return Value(0.5 * (plus - minus), 0.5 * (plus + minus))


@_public
def systematic_from_variations(nominal, ups, downs):
    """The total systematic error of up and down variations: each source's largest shifts in quadrature."""
    ups, downs = _vec(ups), _vec(downs)
    p = 0.0
    m = 0.0
    for i in range(len(ups)):
        d1 = ups[i] - nominal
        d2 = downs[i] - nominal
        plus = _max(0.0, _max(d1, d2))
        minus = _min(0.0, _min(d1, d2))
        p += plus * plus
        m += minus * minus
    return Asymmetric(_sqrt(p), _sqrt(m))


@_public
def envelope(nominal, variations):
    """The envelope of variations around a nominal value."""
    hi = nominal
    lo = nominal
    for v in _vec(variations):
        hi = _max(hi, v)
        lo = _min(lo, v)
    return Asymmetric(hi - nominal, nominal - lo)


@_public
def combine_asymmetric(plus, minus):
    """Asymmetric errors of independent sources, each side added in quadrature."""
    return Asymmetric(quadrature(_vec(plus)), quadrature(_vec(minus)))


@_public
def pull(x, x0, sigma):
    """(x - x0) / σ."""
    return _div(x - x0, sigma)


@_public
def chi2_cov(data, prediction, cov):
    """The χ² of data against a prediction with their covariance."""
    data, prediction = _vec(data), _vec(prediction)
    r = [data[i] - prediction[i] for i in range(len(data))]
    inv = _inverse(_mat(cov))
    if inv is None:
        raise ValueError("the covariance is singular")
    chi2 = _quadratic(inv, r)
    return Test(chi2, float(len(data)), chi2_sf(chi2, len(data)))


@_public
def cov_from_corr(errors, corr=None):
    """A covariance from errors and their correlations (none: a diagonal one). Errors of shape (N, K) are those of K
    points: the list of their K matrices, as propagate takes them."""
    if _is_table(errors):
        return [cov_from_corr(e, corr) for e in _columns(errors)]
    errors, corr = _vec(errors), _mat(corr)
    n = len(errors)
    if corr is None:
        return _diag([e * e for e in errors])
    if len(corr) != n or any(len(row) != n for row in corr):
        raise ValueError("the correlations must be %d x %d" % (n, n))
    return [[corr[i][j] * errors[i] * errors[j] for j in range(n)] for i in range(n)]


@_public
def cov_from_corr_each(errors, corr=None):
    """The covariance at each of K points from their errors, an N x K table: the list cov_from_corr gives of it."""
    if not _is_table(errors):
        raise ValueError("errors must be a table: N rows of K numbers")
    return cov_from_corr(errors, corr)


@_public
def corr_from_cov(cov):
    """The correlations of a covariance."""
    cov = _mat(cov)
    n = len(cov)
    return [[cov[i][j] / _sqrt(cov[i][i] * cov[j][j]) for j in range(n)] for i in range(n)]


# ====================================================================================================================
# Goodness of fit
# ====================================================================================================================

@_public
def chi2_test(observed, expected, errors=None, method="pearson", nfit=0):
    """The χ² of observed counts against expected ones: "pearson", "neyman", "poisson" (likelihood ratio) or
    "errors"; nfit fitted parameters are taken from the degrees of freedom."""
    observed, expected, errors = _vec(observed), _vec(expected), _vec(errors)
    chi2 = 0.0
    used = 0
    m = (method or "pearson").lower()
    if m not in ("pearson", "neyman", "poisson", "likelihood", "errors"):
        raise ValueError("unknown method %s (pearson, neyman, poisson, errors)" % method)
    for i in range(len(observed)):
        o = observed[i]
        e = expected[i]
        if m == "pearson":
            if e > 0:
                chi2 += (o - e) * (o - e) / e
                used += 1
        elif m == "neyman":
            if o > 0:
                chi2 += (o - e) * (o - e) / o
                used += 1
        elif m in ("poisson", "likelihood"):
            chi2 += 2 * (e - o + (o * _log(o / e) if o > 0 else 0.0))
            used += 1
        else:
            if errors[i] > 0:
                chi2 += (o - e) * (o - e) / (errors[i] * errors[i])
                used += 1
    ndf = used - nfit
    return Test(chi2, float(ndf), chi2_sf(chi2, ndf) if ndf > 0 else _NAN)


@_public
def chi2_two_hist(h1, h2):
    """The χ² of two histograms of counts having the same parent distribution."""
    h1, h2 = _vec(h1), _vec(h2)
    n1 = 0.0
    n2 = 0.0
    for i in range(len(h1)):
        n1 += h1[i]
        n2 += h2[i]
    chi2 = 0.0
    used = 0
    for i in range(len(h1)):
        s = h1[i] + h2[i]
        if s <= 0:
            continue
        d = n2 * h1[i] - n1 * h2[i]
        chi2 += d * d / s
        used += 1
    chi2 /= n1 * n2
    ndf = used - 1
    return Test(chi2, float(ndf), chi2_sf(chi2, ndf) if ndf > 0 else _NAN)


@_public
def chi2_two_hist_weighted(h1, e1, h2, e2):
    """The χ² of two histograms with errors, compared as shapes."""
    h1, e1, h2, e2 = _vec(h1), _vec(e1), _vec(h2), _vec(e2)
    n1 = 0.0
    n2 = 0.0
    for i in range(len(h1)):
        n1 += h1[i]
        n2 += h2[i]
    chi2 = 0.0
    used = 0
    for i in range(len(h1)):
        v = e1[i] * e1[i] / (n1 * n1) + e2[i] * e2[i] / (n2 * n2)
        if not (v > 0):
            continue
        d = h1[i] / n1 - h2[i] / n2
        chi2 += d * d / v
        used += 1
    ndf = used - 1
    return Test(chi2, float(ndf), chi2_sf(chi2, ndf) if ndf > 0 else _NAN)


@_public
def ks_test(x, cdf):
    """Kolmogorov and Smirnov's test of values against a distribution function."""
    s = sorted(_vec(x))
    n = len(s)
    d = 0.0
    for i in range(n):
        f = float(cdf(s[i]))
        d = _max(d, _max((i + 1.0) / n - f, f - i / n))
    rn = _sqrt(n)
    return Test(d, _NAN, kolmogorov_sf((rn + 0.12 + 0.11 / rn) * d))


@_public
def ks_2samp(x, y):
    """Kolmogorov and Smirnov's test of two samples."""
    a = sorted(_vec(x))
    b = sorted(_vec(y))
    i = 0
    j = 0
    d = 0.0
    while i < len(a) and j < len(b):
        v = _min(a[i], b[j])
        while i < len(a) and a[i] <= v:
            i += 1
        while j < len(b) and b[j] <= v:
            j += 1
        d = _max(d, abs(i / len(a) - j / len(b)))
    ne = len(a) * len(b) / (len(a) + len(b))
    rn = _sqrt(ne)
    return Test(d, _NAN, kolmogorov_sf((rn + 0.12 + 0.11 / rn) * d))


def _ad_inf(z):
    if z <= 0:
        return 0.0
    if z < 2:
        return (_exp(-1.2337141 / z) / _sqrt(z)
                * (2.00012 + (0.247105 - (0.0649821 - (0.0347962 - (0.011672 - 0.00168691 * z) * z) * z) * z) * z))
    return _exp(-_exp(1.0776 - (2.30695 - (0.43424 - (0.082433 - (0.008056 - 0.0003146 * z) * z) * z) * z) * z))


@_public
def ad_test(x, cdf):
    """Anderson and Darling's test of values against a distribution function (asymptotic p-value)."""
    s = sorted(_vec(x))
    n = len(s)
    tot = 0.0
    for i in range(n):
        f1 = _min(1 - 1e-16, _max(1e-300, float(cdf(s[i]))))
        f2 = _min(1 - 1e-16, _max(1e-300, float(cdf(s[n - 1 - i]))))
        tot += (2 * i + 1) * (_log(f1) + _log1p(-f2))
    a2 = -n - tot / n
    return Test(a2, _NAN, 1 - _ad_inf(a2))


@_public
def runs_test(residuals):
    """The runs test of the signs of residuals: too few runs say the model misses a trend."""
    plus = minus = runs = last = 0
    for r in _vec(residuals):
        s = 1 if r > 0 else (-1 if r < 0 else 0)
        if s == 0:
            continue
        if s > 0:
            plus += 1
        else:
            minus += 1
        if s != last:
            runs += 1
        last = s
    n = float(plus + minus)
    e = 2.0 * plus * minus / n + 1
    v = (e - 1) * (e - 2) / (n - 1)
    z = (runs - e) / _sqrt(v) if v > 0 else _NAN
    return Runs(runs, e, z, norm_cdf(z))


@_public
def pull_summary(observed, expected, errors=None):
    """The pulls (o - e) / σ: their mean and width, 0 and 1 for a good model."""
    observed, expected, errors = _vec(observed), _vec(expected), _vec(errors)
    p = []
    for i in range(len(observed)):
        e = _sqrt(expected[i]) if errors is None else errors[i]
        if e > 0:
            p.append((observed[i] - expected[i]) / e)
    m = mean(p)
    s = std(p)
    return Pulls(m.value, m.error, s.value, s.error, len(p))


# ====================================================================================================================
# Resampling
# ====================================================================================================================

@_public
def bootstrap(x, statistic, n=1000, seed=1, cl=ONE_SIGMA):
    """The bootstrap of a statistic: n resamples, seeded; its error, percentile interval at cl and bias."""
    x = _vec(x)
    est = float(statistic(list(x)))
    rng = Rng(seed)
    reps = [0.0] * n
    for r in range(n):
        sample = [x[rng.below(len(x))] for _ in range(len(x))]
        reps[r] = float(statistic(sample))
    m = mean(reps)
    s = std(reps)
    sr = sorted(reps)
    return Bootstrap(est, s.value, quantile_sorted(sr, 0.5 * (1 - cl)), quantile_sorted(sr, 1 - 0.5 * (1 - cl)),
                     m.value - est)


@_public
def jackknife(x, statistic):
    """The jackknife of a statistic: its bias and error from the samples that leave one value out."""
    x = _vec(x)
    n = len(x)
    est = float(statistic(list(x)))
    t = [float(statistic(x[:i] + x[i + 1:])) for i in range(n)]
    mt = 0.0
    for v in t:
        mt += v
    mt /= n
    ss = 0.0
    for v in t:
        ss += (v - mt) * (v - mt)
    return Jackknife(est, (n - 1) * (mt - est), _sqrt((n - 1.0) / n * ss))


# ====================================================================================================================
# PDF uncertainties
# ====================================================================================================================

@_public
def pdf_hessian_symmetric(values):
    """Symmetric Hessian PDF uncertainty, values as X1+, X1-, X2+, X2-..."""
    values = _vec(values)
    s = 0.0
    for i in range(0, len(values) - 1, 2):
        d = values[i] - values[i + 1]
        s += d * d
    return 0.5 * _sqrt(s)


@_public
def pdf_hessian_asymmetric(central, values):
    """Asymmetric Hessian PDF uncertainty around the central member's value."""
    values = _vec(values)
    p = 0.0
    m = 0.0
    for i in range(0, len(values) - 1, 2):
        a = values[i] - central
        b = values[i + 1] - central
        up = _max(0.0, _max(a, b))
        dn = _max(0.0, _max(-a, -b))
        p += up * up
        m += dn * dn
    return Asymmetric(_sqrt(p), _sqrt(m))


@_public
def pdf_replicas(values, cl=ONE_SIGMA):
    """Monte Carlo replicas: their mean, standard deviation and the central interval holding cl of them."""
    values = _vec(values)
    s = sorted(values)
    return Spread(mean(values).value, std(values).value, quantile_sorted(s, 0.5 * (1 - cl)),
                  quantile_sorted(s, 1 - 0.5 * (1 - cl)))


# ====================================================================================================================
# sWeights
# ====================================================================================================================

@_public
def sweights(pdf, yields):
    """sWeights: pdf[e][k] the normalized density of species k at event e, yields[k] the fitted yields."""
    pdf = _mat(pdf)
    yields = _vec(yields)
    ne = len(pdf)
    ns = len(yields)
    vinv = [[0.0] * ns for _ in range(ns)]
    den = [0.0] * ne
    for e in range(ne):
        d = 0.0
        for k in range(ns):
            d += yields[k] * pdf[e][k]
        den[e] = d
        for i in range(ns):
            for j in range(ns):
                vinv[i][j] += pdf[e][i] * pdf[e][j] / (d * d)
    v = _inverse(vinv)
    if v is None:
        raise ValueError("the species cannot be told apart: their densities are proportional")
    w = [[0.0] * ns for _ in range(ne)]
    for e in range(ne):
        for i in range(ns):
            s = 0.0
            for j in range(ns):
                s += v[i][j] * pdf[e][j]
            w[e][i] = s / den[e]
    return SWeights(w, v)


# ====================================================================================================================
# Fits
# ====================================================================================================================

@_public
def delta_chi2(cl=ONE_SIGMA, dof=1):
    """The Δχ² of a coverage cl in dof dimensions: 1 for 68.27 % in one, 2.30 in two (ΔlnL is half)."""
    return chi2_ppf(cl, dof)


@_public
def error_ellipse(cov, i=0, j=1, cl=0.3934693402873666):
    """The ellipse of coverage cl of parameters i and j: Ellipse(a, b, angle) (0.3935 gives the one-σ ellipse)."""
    cov = _mat(cov)
    k = _sqrt(chi2_ppf(cl, 2))
    a = cov[i][i]
    b = cov[j][j]
    c = cov[i][j]
    mid = 0.5 * (a + b)
    d = _sqrt(0.25 * (a - b) * (a - b) + c * c)
    l1 = mid + d
    l2 = _max(0.0, mid - d)
    return Ellipse(k * _sqrt(l1), k * _sqrt(l2), 0.5 * math.atan2(2 * c, a - b))


@_public
def polyfit(x, y, ey=None, degree=1):
    """A polynomial fitted to y(x) ± ey by least squares: PolyFit(params (constant first), cov, chi2, ndf, pvalue)."""
    x, y, ey = _vec(x), _vec(y), _vec(ey)
    n = len(x)
    p = degree + 1
    ata = [[0.0] * p for _ in range(p)]
    aty = [0.0] * p
    for i in range(n):
        w = 1.0 if ey is None else 1 / (ey[i] * ey[i])
        row = [0.0] * p
        v = 1.0
        for k in range(p):
            row[k] = v
            v *= x[i]
        for a in range(p):
            aty[a] += w * row[a] * y[i]
            for b in range(p):
                ata[a][b] += w * row[a] * row[b]
    cov = _inverse(ata)
    if cov is None:
        raise ValueError("the fit is singular (too few distinct x)")
    params = _matvec(cov, aty)
    chi2 = 0.0
    for i in range(n):
        f = 0.0
        v = 1.0
        for k in range(p):
            f += params[k] * v
            v *= x[i]
        w = 1.0 if ey is None else 1 / (ey[i] * ey[i])
        chi2 += w * (y[i] - f) * (y[i] - f)
    ndf = n - p
    if ey is None and ndf > 0:
        s2 = chi2 / ndf
        for r in cov:
            for k in range(p):
                r[k] *= s2
    return PolyFit(params, cov, chi2, ndf, chi2_sf(chi2, ndf) if (ey is not None and ndf > 0) else _NAN)


@_public
def calorimeter_resolution(energy, rel_sigma, rel_sigma_error):
    """A calorimeter's resolution σ/E = a/sqrt(E) ⊕ b/E ⊕ c fitted to measurements: Resolution."""
    energy, rel_sigma, rel_sigma_error = _vec(energy), _vec(rel_sigma), _vec(rel_sigma_error)
    n = len(energy)
    ata = [[0.0] * 3 for _ in range(3)]
    aty = [0.0] * 3
    for i in range(n):
        yv = rel_sigma[i] * rel_sigma[i]
        e = 2 * rel_sigma[i] * rel_sigma_error[i]
        w = 1 / (e * e)
        row = [1 / energy[i], 1 / (energy[i] * energy[i]), 1.0]
        for a in range(3):
            aty[a] += w * row[a] * yv
            for b in range(3):
                ata[a][b] += w * row[a] * row[b]
    cov = _inverse(ata)
    if cov is None:
        raise ValueError("the resolution fit is singular (three energies at least)")
    q = _matvec(cov, aty)
    chi2 = 0.0
    for i in range(n):
        yv = rel_sigma[i] * rel_sigma[i]
        e = 2 * rel_sigma[i] * rel_sigma_error[i]
        f = q[0] / energy[i] + q[1] / (energy[i] * energy[i]) + q[2]
        chi2 += (yv - f) * (yv - f) / (e * e)
    t = [0.0] * 3
    er = [0.0] * 3
    for k in range(3):
        t[k] = _sqrt(_max(0.0, q[k]))
        er[k] = _sqrt(cov[k][k]) / (2 * t[k]) if t[k] > 0 else _sqrt(_sqrt(cov[k][k]))
    return Resolution(t[0], er[0], t[1], er[1], t[2], er[2], chi2, n - 3)


def _default_step(v):
    return 0.1 * abs(v) if v != 0 else 0.1


def _fit_gradient(g, u, d, fu, errordef):
    m = len(u)
    grad = [0.0] * m
    rel = _cbrt(3 * EPS * (1 + abs(fu) / errordef))
    for k in range(m):
        h = _max(rel * d[k], 1e-13 * _max(1.0, abs(u[k])))
        p = list(u)
        q = list(u)
        p[k] = u[k] + h
        q[k] = u[k] - h
        grad[k] = (g(p) - g(q)) / (p[k] - q[k])
    return grad


def _fit_metric(d, errordef):
    m = len(d)
    h = [[0.0] * m for _ in range(m)]
    for k in range(m):
        h[k][k] = d[k] * d[k] / (2 * errordef)
    return h


def _edm(grad, v):
    return 0.5 * _quadratic(v, grad)


def _minimize(f, x0, steps, errordef, fixed, hesse_wanted):
    if not (errordef > 0):
        raise ValueError("errordef must be > 0 (1 for a chi2, 0.5 for a negative log-likelihood)")
    x0 = _vec(x0)
    n = len(x0)
    index = [i for i in range(n) if fixed is None or not fixed[i]]
    base = list(x0)
    calls = [0]

    def g(u):
        x = list(base)
        for k in range(len(index)):
            x[index[k]] = u[k]
        calls[0] += 1
        return float(f(x))

    m = len(index)
    d = [0.0] * m
    u = [0.0] * m
    for k in range(m):
        i = index[k]
        u[k] = x0[i]
        d[k] = steps[i] if (steps is not None and steps[i] > 0) else _default_step(x0[i])
    fu = g(u)
    if not _isfinite(fu):
        raise ValueError("the function is not finite at the starting point")
    if m == 0:
        return Fit(list(x0), [0.0] * n, [[0.0] * n for _ in range(n)], fu, 0.0, calls[0], True, _NAN, 0, _NAN)
    hinv = _fit_metric(d, errordef)
    grad = _fit_gradient(g, u, d, fu, errordef)
    edm = _edm(grad, hinv)
    converged = False
    resets = 0
    flat = 0
    for _ in range(200 + 100 * m):
        if edm < 1e-14 * errordef:
            converged = True
            break
        p = [0.0] * m
        for a in range(m):
            s = 0.0
            for b in range(m):
                s -= hinv[a][b] * grad[b]
            p[a] = s
        slope = _dot(grad, p)
        if not (slope < 0):
            hinv = _fit_metric(d, errordef)
            for a in range(m):
                p[a] = -hinv[a][a] * grad[a]
            slope = _dot(grad, p)
            if not (slope < 0):
                break
        alpha = 1.0
        fnew = _NAN
        unew = u
        ok = False
        for _ls in range(60):
            unew = [u[a] + alpha * p[a] for a in range(m)]
            fnew = g(unew)
            if _isfinite(fnew) and fnew <= fu + 1e-4 * alpha * slope:
                ok = True
                break
            nxt = 0.1 * alpha
            if _isfinite(fnew):
                den = 2 * (fnew - fu - slope * alpha)
                if den > 0:
                    nxt = -slope * alpha * alpha / den
            alpha = _max(0.1 * alpha, _min(0.5 * alpha, nxt))
        if not ok:
            if resets < 2:
                resets += 1
                hinv = _fit_metric(d, errordef)
                edm = _edm(grad, hinv)
                continue
            break
        gnew = _fit_gradient(g, unew, d, fnew, errordef)
        s = [unew[a] - u[a] for a in range(m)]
        y = [gnew[a] - grad[a] for a in range(m)]
        sy = _dot(s, y)
        if sy > 0:
            rho = 1 / sy
            hy = _matvec(hinv, y)
            yhy = _dot(y, hy)
            nxt = [[0.0] * m for _ in range(m)]
            for a in range(m):
                for b in range(m):
                    nxt[a][b] = hinv[a][b] - rho * (s[a] * hy[b] + hy[a] * s[b]) + (rho * rho * yhy + rho) * s[a] * s[b]
            hinv = nxt
        drop = fu - fnew
        u = list(unew)
        fu = fnew
        grad = gnew
        edm = _edm(grad, hinv)
        for a in range(m):
            e = _sqrt(abs(2 * errordef * hinv[a][a]))
            if e > 0 and _isfinite(e):
                d[a] = e
        flat = flat + 1 if drop <= 1e-15 * _max(1.0, abs(fu)) else 0
        if flat >= 3:
            converged = edm < 1e-4 * errordef
            break
    if not converged and edm < 1e-4 * errordef:
        converged = True
    params = list(x0)
    for k in range(m):
        params[index[k]] = u[k]
    cov = [[0.0] * n for _ in range(n)]
    valid = converged
    cov_free = None
    if hesse_wanted:
        cov_free = _hesse_free(g, u, d, errordef)
        if cov_free is None:
            valid = False
    if cov_free is None:
        cov_free = [[2 * errordef * hinv[a][b] for b in range(m)] for a in range(m)]
    else:
        h = _inverse(cov_free)
        if h is not None:
            v = [[cov_free[a][b] / (2 * errordef) for b in range(m)] for a in range(m)]
            edm = _edm(grad, v)
    for a in range(m):
        for b in range(m):
            cov[index[a]][index[b]] = cov_free[a][b]
    errors = [_sqrt(_max(0.0, cov[i][i])) for i in range(n)]
    return Fit(params, errors, cov, fu, edm, calls[0], valid, _NAN, 0, _NAN)


def _hesse_free(g, u, d, errordef):
    m = len(u)

    def scaled(v):
        return g([u[a] + d[a] * v[a] for a in range(m)])

    value = _hessian(scaled, [0.0] * m, _Options())[0]
    h = [[value[a][b] / (d[a] * d[b]) for b in range(m)] for a in range(m)]
    if _cholesky(h) is None:
        return None
    inv = _inverse(h)
    if inv is None:
        return None
    for row in inv:
        for b in range(m):
            row[b] *= 2 * errordef
    return _symmetrize(inv)


@_public
def minimize(f, x0, errordef=1.0, steps=None):
    """The minimum of f(params) from x0 and the covariance of its parameters: Fit. errordef: 1 for a χ², 0.5 for a
    negative log-likelihood; steps: the parameters' starting errors (None: a tenth of their values)."""
    return _minimize(f, x0, _vec(steps), float(errordef), None, True)


@_public
def hesse(f, x, errordef=1.0, steps=None):
    """The covariance at a minimum x: 2 errordef H^-1 (None when H is not positive definite)."""
    x = _vec(x)
    steps = _vec(steps)
    d = [steps[i] if (steps is not None and steps[i] > 0) else _default_step(x[i]) for i in range(len(x))]
    return _hesse_free(lambda v: float(f(list(v))), list(x), d, float(errordef))


def _profile_fit(f, fit, i, v, start, errordef):
    x = list(start)
    x[i] = v
    fixed = [False] * len(x)
    fixed[i] = True
    return _minimize(f, x, fit.errors, errordef, fixed, False)


@_public
def profile(f, fit, i, values, errordef=1.0):
    """f minimized over the other parameters at each value of parameter i."""
    out = []
    start = list(fit.params)
    for v in _vec(values):
        p = _profile_fit(f, fit, i, v, start, errordef)
        out.append(p.fval)
        start = p.params
    return out


def _minos_side(f, fit, i, errordef, direction):
    sigma = fit.errors[i] if fit.errors[i] > 0 else _default_step(fit.params[i])
    target = _sqrt(errordef)
    t_a = 0.0
    h_a = 0.0
    t_lo = 0.0
    h_lo = 0.0
    t_hi = _NAN
    h_hi = _NAN
    t = sigma
    start = list(fit.params)
    for _ in range(60):
        p = _profile_fit(f, fit, i, fit.params[i] + direction * t, start, errordef)
        rise = p.fval - fit.fval
        if not _isfinite(rise):
            t_hi = t
            h_hi = _INF
            t = 0.5 * (t_lo + t)
            continue
        start = p.params
        if abs(rise - errordef) <= 1e-9 * errordef:
            return t
        h = _sqrt(_max(0.0, rise))
        if h < target:
            t_lo = t
            h_lo = h
        else:
            t_hi = t
            h_hi = h
        nxt = t + (target - h) * (t - t_a) / (h - h_a) if h != h_a else _NAN
        if t_hi != t_hi:
            if not (nxt > t):
                nxt = 2 * t
            nxt = _min(nxt, t + 10 * _max(sigma, t))
        elif not (t_lo < nxt < t_hi):
            nxt = _NAN if math.isinf(h_hi) else t_lo + (target - h_lo) * (t_hi - t_lo) / (h_hi - h_lo)
            if not (t_lo < nxt < t_hi):
                nxt = 0.5 * (t_lo + t_hi)
        t_a = t
        h_a = h
        if abs(nxt - t) <= 1e-10 * _max(sigma, t):
            return nxt
        t = nxt
    return t


@_public
def minos(f, fit, i, errordef=1.0):
    """The asymmetric errors of parameter i: where f, minimized over the others, rises by errordef."""
    return Asymmetric(_minos_side(f, fit, i, float(errordef), 1), _minos_side(f, fit, i, float(errordef), -1))


@_public
def curve_fit(model, x, y, ey, p0):
    """A least-squares fit of model(x, p) to y ± ey (ey None: unit errors, the covariance scaled by χ²/ndf): Fit."""
    x, y, ey = _vec(x), _vec(y), _vec(ey)
    n = len(x)

    def chi2(p):
        s = 0.0
        for k in range(n):
            r = y[k] - model(x[k], p)
            s += r * r if ey is None else r * r / (ey[k] * ey[k])
        return s

    p0 = _vec(p0)
    fit = _minimize(chi2, p0, None, 1.0, None, True)
    ndf = n - len(p0)
    if ey is None and ndf > 0:
        scale = fit.fval / ndf
        cov = [[v * scale for v in row] for row in fit.cov]
        errors = [_sqrt(_max(0.0, cov[a][a])) for a in range(len(p0))]
        return Fit(fit.params, errors, cov, fit.fval, fit.edm, fit.calls, fit.valid, fit.fval, ndf, _NAN)
    return fit._replace(chi2=fit.fval, ndf=ndf, pvalue=chi2_sf(fit.fval, ndf) if ndf > 0 else _NAN)


@_public
def nll_fit(pdf, data, p0):
    """An unbinned maximum-likelihood fit of a normalized density pdf(x, p) to the values: Fit."""
    data = _vec(data)

    def nll(p):
        s = 0.0
        for v in data:
            d = pdf(v, p)
            if not (d > 0):
                return _INF
            s -= _log(d)
        return s

    return _minimize(nll, _vec(p0), None, 0.5, None, True)


def _bin_integral(model, a, b, p):
    return (model(a, p) + 4 * model(0.5 * (a + b), p) + model(b, p)) / 6 * (b - a)


@_public
def poisson_fit(model, edges, counts, p0):
    """A binned Poisson likelihood fit of a density model(x, p) (events per unit of x) to a histogram: Fit, its χ²
    twice the negative log-likelihood ratio to the saturated model."""
    edges, counts = _vec(edges), _vec(counts)
    if len(edges) != len(counts) + 1:
        raise ValueError("n bins need n + 1 edges")

    def nll(p):
        s = 0.0
        for k in range(len(counts)):
            e = _bin_integral(model, edges[k], edges[k + 1], p)
            c = counts[k]
            if c > 0:
                if not (e > 0):
                    return _INF
                s += e - c + c * _log(c / e)
            else:
                s += e
        return s

    p0 = _vec(p0)
    fit = _minimize(nll, p0, None, 0.5, None, True)
    dof = len(counts) - len(p0)
    c2 = 2 * fit.fval
    return fit._replace(chi2=c2, ndf=dof, pvalue=chi2_sf(c2, dof) if dof > 0 else _NAN)


@_public
def fit_band(model, xs, p, cov):
    """A fitted curve at the points xs and its error band: Band(y, error)."""
    xs, p, cov = _vec(xs), _vec(p), _mat(cov)
    np_ = len(p)
    d = [_sqrt(cov[a][a]) if cov[a][a] > 0 else 0.0 for a in range(np_)]
    corr = [[cov[a][b] / (d[a] * d[b]) if (d[a] > 0 and d[b] > 0) else 0.0 for b in range(np_)] for a in range(np_)]

    def g(u):
        q = [p[a] + d[a] * u[a] for a in range(np_)]
        return [float(model(xx, q)) for xx in xs]

    u0 = [0.0] * np_
    y = g(u0)
    value, error, calls = _derivative_matrix(g, u0, _Options())
    c = _carry(value, corr)
    return Band(y, [_sqrt(c[i][i]) for i in range(len(y))])


# ====================================================================================================================
# Roots and minima of one variable
# ====================================================================================================================

def _zero(f, a, b, tol):
    fa = f(a)
    fb = f(b)
    if fa == 0:
        return a
    if fb == 0:
        return b
    if fa != fa or fb != fb or (fa > 0) == (fb > 0):
        return _NAN
    c = b
    fc = fb
    d = b - a
    e = d
    for _ in range(300):
        if (fb > 0 and fc > 0) or (fb < 0 and fc < 0):
            c = a
            fc = fa
            d = b - a
            e = d
        if abs(fc) < abs(fb):
            a = b
            b = c
            c = a
            fa = fb
            fb = fc
            fc = fa
        tol1 = 2 * EPS * abs(b) + 0.5 * tol
        xm = 0.5 * (c - b)
        if abs(xm) <= tol1 or fb == 0:
            return b
        if abs(e) >= tol1 and abs(fa) > abs(fb):
            s = fb / fa
            if a == c:
                p = 2 * xm * s
                q = 1 - s
            else:
                qq = fa / fc
                r = fb / fc
                p = s * (2 * xm * qq * (qq - r) - (b - a) * (r - 1))
                q = (qq - 1) * (r - 1) * (s - 1)
            if p > 0:
                q = -q
            p = abs(p)
            min1 = 3 * xm * q - abs(tol1 * q)
            min2 = abs(e * q)
            if 2 * p < _min(min1, min2):
                e = d
                d = p / q
            else:
                d = xm
                e = d
        else:
            d = xm
            e = d
        a = b
        fa = fb
        b += d if abs(d) > tol1 else (tol1 if xm >= 0 else -tol1)
        fb = f(b)
        if fb != fb:
            return _NAN
    return b


_GOLD = 0.3819660112501051


def _minimum(f, a, b, tol):
    sqrt_eps = 1.4901161193847656e-8
    x = a + _GOLD * (b - a)
    w = x
    v = x
    fx = f(x)
    fw = fx
    fv = fx
    d = 0.0
    e = 0.0
    for _ in range(500):
        xm = 0.5 * (a + b)
        tol1 = sqrt_eps * abs(x) + tol / 3
        tol2 = 2 * tol1
        if abs(x - xm) <= tol2 - 0.5 * (b - a):
            break
        golden = True
        if abs(e) > tol1:
            r = (x - w) * (fx - fv)
            q = (x - v) * (fx - fw)
            p = (x - v) * q - (x - w) * r
            q = 2 * (q - r)
            if q > 0:
                p = -p
            else:
                q = -q
            etemp = e
            e = d
            if abs(p) < abs(0.5 * q * etemp) and p > q * (a - x) and p < q * (b - x):
                d = p / q
                u = x + d
                if u - a < tol2 or b - u < tol2:
                    d = tol1 if xm >= x else -tol1
                golden = False
        if golden:
            e = a - x if x >= xm else b - x
            d = _GOLD * e
        u = x + d if abs(d) >= tol1 else x + (tol1 if d >= 0 else -tol1)
        fu = f(u)
        if fu <= fx:
            if u >= x:
                a = x
            else:
                b = x
            v = w
            fv = fw
            w = x
            fw = fx
            x = u
            fx = fu
        else:
            if u < x:
                a = u
            else:
                b = u
            if fu <= fw or w == x:
                v = w
                fv = fw
                w = u
                fw = fu
            elif fu <= fv or v == x or v == w:
                v = u
                fv = fu
    return x


# ====================================================================================================================
# Hypothesis tests of a counting experiment in bins
# ====================================================================================================================

def _term(k, lam):
    if k > 0:
        return lam - k + k * _log(k / lam) if lam > 0 else _INF
    return lam


def _fraction_above(srt, q):
    lo = 0
    hi = len(srt)
    while lo < hi:
        mid = (lo + hi) // 2
        if srt[mid] < q:
            lo = mid + 1
        else:
            hi = mid
    return (len(srt) - lo) / len(srt)


class CountingModel(object):
    """n_i ~ Poisson(mu s_i + beta_i); a background known to ± sigma_i constrained by an auxiliary measurement
    m_i = tau_i b_i ~ Poisson(tau_i beta_i), tau_i = b_i / sigma_i² (sigma_i = 0: beta_i = b_i). The backgrounds are
    profiled in closed form."""

    def __init__(self, n, s, b, sigma_b=None):
        s = _vec(s)
        k = len(s)
        n = _vec(n)
        b = _vec(b)
        sigma_b = _vec(sigma_b)
        if len(n) != k or len(b) != k or (sigma_b is not None and len(sigma_b) != k):
            raise ValueError("n, s, b and sigma_b need one entry per bin")
        self.n = n
        self.s = s
        self.b = b
        self.tau = [0.0] * k
        self.m = [0.0] * k
        self.aux = [False] * k
        lo = -_INF
        sum_s = 0.0
        sum_n = 0.0
        for i in range(k):
            if n[i] < 0 or s[i] < 0 or b[i] < 0:
                raise ValueError("counts, signals and backgrounds are >= 0")
            sig = 0.0 if sigma_b is None else sigma_b[i]
            if sig > 0 and b[i] > 0:
                self.aux[i] = True
                self.tau[i] = b[i] / (sig * sig)
                self.m[i] = self.tau[i] * b[i]
            elif s[i] > 0:
                lo = _max(lo, -b[i] / s[i])
            sum_s += s[i]
            sum_n += n[i]
        if not (sum_s > 0):
            raise ValueError("the signal is zero in every bin")
        self.mu_min = lo
        self.scale = _sqrt(sum_n + 1) / sum_s
        self._mu_hat = None
        self._nll_hat = None

    def _beta_hat(self, i, mu, nn, mm):
        if not self.aux[i]:
            return self.b[i]
        t = self.tau[i]
        ms = mu * self.s[i]
        a = nn[i] + mm[i] - (1 + t) * ms
        d = _sqrt(_max(0.0, a * a + 4 * (1 + t) * mm[i] * ms))
        return (a + d) / (2 * (1 + t)) if a >= 0 else 2 * mm[i] * ms / (d - a)

    def _nll(self, mu, nn, mm):
        total = 0.0
        for i in range(len(self.s)):
            beta = self._beta_hat(i, mu, nn, mm)
            total += _term(nn[i], mu * self.s[i] + beta)
            if self.aux[i]:
                total += _term(mm[i], self.tau[i] * beta)
        return total

    def nll(self, mu):
        """The profile negative log-likelihood of the data at mu."""
        return self._nll(mu, self.n, self.m)

    def _muhat(self, nn, mm):
        f = lambda mu: self._nll(mu, nn, mm)
        sum_n = sum_b = sum_s = 0.0
        for i in range(len(self.s)):
            sum_n += nn[i]
            sum_b += self.b[i]
            sum_s += self.s[i]
        w = self.scale
        x = (sum_n - sum_b) / sum_s
        if x <= self.mu_min:
            x = self.mu_min + 0.5 * w
        fx = f(x)
        left = _max(self.mu_min, x - w)
        right = x + w
        fl = f(left)
        fr = f(right)
        guard = 0
        while fl < fx and left > self.mu_min and guard < 200:
            right = x
            x = left
            fx = fl
            w *= 2
            left = _max(self.mu_min, x - w)
            fl = f(left)
            guard += 1
        guard = 0
        while fr < fx and guard < 200:
            left = x
            x = right
            fx = fr
            w *= 2
            right = x + w
            fr = f(right)
            guard += 1
        return _minimum(f, left, right, 1e-10 * self.scale)

    def mu_hat(self):
        if self._mu_hat is None:
            self._mu_hat = self._muhat(self.n, self.m)
            self._nll_hat = self.nll(self._mu_hat)
        return self._mu_hat

    def _q0(self, nn, mm):
        mh = self._muhat(nn, mm)
        if mh <= 0:
            return 0.0
        return _max(0.0, 2 * (self._nll(0.0, nn, mm) - self._nll(mh, nn, mm)))

    def _qmu_tilde(self, mu, nn, mm):
        mh = self._muhat(nn, mm)
        if mh > mu:
            return 0.0
        if mh < 0:
            return _max(0.0, 2 * (self._nll(mu, nn, mm) - self._nll(0.0, nn, mm)))
        return _max(0.0, 2 * (self._nll(mu, nn, mm) - self._nll(mh, nn, mm)))

    def q0(self):
        mh = self.mu_hat()
        if mh <= 0:
            return 0.0
        return _max(0.0, 2 * (self.nll(0.0) - self._nll_hat))

    def qmu(self, mu):
        mh = self.mu_hat()
        if mh > mu:
            return 0.0
        return _max(0.0, 2 * (self.nll(mu) - self._nll_hat))

    def qmu_tilde(self, mu):
        mh = self.mu_hat()
        if mh > mu:
            return 0.0
        if mh < 0:
            return _max(0.0, 2 * (self.nll(mu) - self.nll(0.0)))
        return _max(0.0, 2 * (self.nll(mu) - self._nll_hat))

    def asimov(self, mu):
        return [mu * self.s[i] + self.b[i] for i in range(len(self.s))]

    def _qmu_asimov(self, mu):
        na = self.asimov(0.0)
        return _max(0.0, 2 * (self._nll(mu, na, self.m) - self._nll(0.0, na, self.m)))

    def discovery(self):
        return discovery_from_q0(self.q0())

    def discovery_expected(self):
        return discovery_from_q0(self._q0(self.asimov(1.0), self.m))

    def cls(self, mu):
        return cls_asymptotic(self.qmu_tilde(mu), self._qmu_asimov(mu))

    def mu_interval(self, cl):
        mh = self.mu_hat()
        cut = chi2_ppf(cl, 1)
        t = lambda mu: 2 * (self.nll(mu) - self._nll_hat) - cut
        w = self.scale
        hi = mh + w
        guard = 0
        while t(hi) < 0 and guard < 200:
            w *= 2
            hi = mh + w
            guard += 1
        upper = _zero(t, mh, hi, 1e-12 * self.scale)
        w = self.scale
        lo = _max(self.mu_min, mh - w)
        guard = 0
        while t(lo) < 0 and lo > self.mu_min and guard < 200:
            w *= 2
            lo = _max(self.mu_min, mh - w)
            guard += 1
        lower = lo if t(lo) < 0 else _zero(t, lo, mh, 1e-12 * self.scale)
        return Estimate(mh, lower, upper)

    def _limit_of(self, g):
        lo = 0.0
        hi = _max(self.mu_hat(), 0.0) + 2 * self.scale
        guard = 0
        while g(hi) > 0 and guard < 300:
            lo = hi
            hi *= 2
            guard += 1
        return _zero(g, lo, hi, 1e-10 * self.scale)

    def upper_limit(self, cl):
        alpha = 1 - cl
        obs = self._limit_of(lambda mu: self.cls(mu).cls - alpha)
        exp = []
        for k in range(-2, 3):
            exp.append(self._limit_of(
                lambda mu, k=k: norm_sf(_sqrt(self._qmu_asimov(mu)) - k) / norm_cdf(k) - alpha))
        return Limit(obs, exp)

    def _toys(self, mu, ntoys, rng):
        k = len(self.s)
        beta = [self._beta_hat(i, mu, self.n, self.m) for i in range(k)]
        out = []
        for _ in range(ntoys):
            nn = [0.0] * k
            mm = [0.0] * k
            for i in range(k):
                nn[i] = float(rng.poisson(mu * self.s[i] + beta[i]))
                mm[i] = float(rng.poisson(self.tau[i] * beta[i])) if self.aux[i] else self.m[i]
            out.append((nn, mm))
        return out

    def cls_toys(self, mu, ntoys, seed):
        if ntoys < 1:
            raise ValueError("at least one toy")
        rng = Rng(seed)
        sb = self._toys(mu, ntoys, rng)
        bo = self._toys(0.0, ntoys, rng)
        qsb = sorted(self._qmu_tilde(mu, t[0], t[1]) for t in sb)
        qb = sorted(self._qmu_tilde(mu, t[0], t[1]) for t in bo)
        qobs = self.qmu_tilde(mu)
        clsb = _fraction_above(qsb, qobs)
        clb = _fraction_above(qb, qobs)
        e = []
        for k in range(-2, 3):
            q = quantile_sorted(qb, norm_cdf(-k))
            pb = _fraction_above(qb, q)
            e.append(_fraction_above(qsb, q) / pb if pb > 0 else _NAN)
        return Cls(clsb / clb if clb > 0 else _NAN, clsb, clb, e)

    def discovery_toys(self, ntoys, seed):
        if ntoys < 1:
            raise ValueError("at least one toy")
        rng = Rng(seed)
        bo = self._toys(0.0, ntoys, rng)
        q = sorted(self._q0(t[0], t[1]) for t in bo)
        p = _fraction_above(q, self.q0())
        return Significance(norm_isf(p), p)

    def upper_limit_toys(self, cl, ntoys, seed):
        alpha = 1 - cl
        asym = self.upper_limit(cl)
        centre = asym.observed if asym.observed > 0 else asym.expected[2]
        points = 12
        mus = [centre * (0.2 + 2.8 * k / (points - 1.0)) for k in range(points)]
        curves = [[0.0] * points for _ in range(6)]
        for k in range(points):
            c = self.cls_toys(mus[k], ntoys, seed)
            curves[0][k] = c.cls
            for e in range(5):
                curves[e + 1][k] = c.expected[e]
        obs = _crossing(mus, curves[0], alpha)
        return Limit(obs, [_crossing(mus, curves[e + 1], alpha) for e in range(5)])


def _crossing(x, y, alpha):
    for k in range(len(x) - 1):
        if y[k] >= alpha and y[k + 1] < alpha:
            if not (y[k + 1] > 0):
                return x[k] + (x[k + 1] - x[k]) * (y[k] - alpha) / (y[k] - y[k + 1])
            a = _log(y[k])
            c = _log(y[k + 1])
            return x[k] + (x[k + 1] - x[k]) * (a - _log(alpha)) / (a - c)
    return _NAN


__all__.append("CountingModel")


@_public
def discovery_from_q0(q0):
    """The p-value and significance of a discovery test statistic q0."""
    z = _sqrt(_max(0.0, q0))
    return Significance(z, norm_sf(z))


@_public
def cls_asymptotic(qtilde, q_a):
    """CLs from q̃_μ of the data and q_μ,A of the background-only Asimov data: Cls with the expected band."""
    sq = _sqrt(_max(0.0, qtilde))
    sa = _sqrt(_max(0.0, q_a))
    if qtilde <= q_a:
        clsb = norm_sf(sq)
        clb = norm_cdf(sa - sq)
    else:
        clsb = norm_sf((qtilde + q_a) / (2 * sa))
        clb = norm_sf((qtilde - q_a) / (2 * sa))
    e = [norm_sf(sa - k) / norm_cdf(k) for k in range(-2, 3)]
    return Cls(clsb / clb, clsb, clb, e)


@_public
def profile_nll(mu, n, s, b, sigma_b=None):
    """The profile negative log-likelihood at strength mu (n counts, s signal, b background ± sigma_b per bin)."""
    return CountingModel(n, s, b, sigma_b).nll(mu)


@_public
def fit_mu(n, s, b, sigma_b=None):
    """The fitted signal strength and half the width of its 68.27 % profile-likelihood interval."""
    e = CountingModel(n, s, b, sigma_b).mu_interval(ONE_SIGMA)
    return Value(e.value, 0.5 * (e.hi - e.lo))


@_public
def q0(n, s, b, sigma_b=None):
    return CountingModel(n, s, b, sigma_b).q0()


@_public
def qmu(mu, n, s, b, sigma_b=None):
    return CountingModel(n, s, b, sigma_b).qmu(mu)


@_public
def qmu_tilde(mu, n, s, b, sigma_b=None):
    return CountingModel(n, s, b, sigma_b).qmu_tilde(mu)


@_public
def discovery(n, s, b, sigma_b=None):
    """The observed discovery significance, asymptotic."""
    return CountingModel(n, s, b, sigma_b).discovery()


@_public
def discovery_expected(s, b, sigma_b=None):
    """The median discovery significance expected for the signal s."""
    return CountingModel(b, s, b, sigma_b).discovery_expected()


@_public
def cls(mu, n, s, b, sigma_b=None):
    """CLs at strength mu, asymptotic, with the expected band."""
    return CountingModel(n, s, b, sigma_b).cls(mu)


@_public
def upper_limit_cls(n, s, b, sigma_b=None, cl=0.95):
    """The upper limit on the signal strength at cl, asymptotic CLs: Limit(observed, expected[-2..+2])."""
    return CountingModel(n, s, b, sigma_b).upper_limit(cl)


@_public
def mu_interval(n, s, b, sigma_b=None, cl=ONE_SIGMA):
    """The profile-likelihood interval of the signal strength at cl: Estimate."""
    return CountingModel(n, s, b, sigma_b).mu_interval(cl)


@_public
def cls_toys(mu, n, s, b, sigma_b=None, ntoys=1000, seed=1):
    """CLs at strength mu from pseudo-experiments."""
    return CountingModel(n, s, b, sigma_b).cls_toys(mu, ntoys, seed)


@_public
def discovery_toys(n, s, b, sigma_b=None, ntoys=1000, seed=1):
    """The discovery significance from pseudo-experiments of the background alone."""
    return CountingModel(n, s, b, sigma_b).discovery_toys(ntoys, seed)


@_public
def upper_limit_toys(n, s, b, sigma_b=None, cl=0.95, ntoys=1000, seed=1):
    """The upper limit at cl from CLs computed with pseudo-experiments."""
    return CountingModel(n, s, b, sigma_b).upper_limit_toys(cl, ntoys, seed)


@_public
def asimov(s, b, mu=0.0):
    """The Asimov counts mu s + b."""
    s, b = _vec(s), _vec(b)
    return [mu * s[i] + b[i] for i in range(len(s))]


# ====================================================================================================================
# For Sphere's checks
# ====================================================================================================================

def flat(v):
    """Every number of a result, in order: named tuples, lists and numbers flattened (None and missing as NaN), a
    derivative's value, error and calls, as C++ and Julia give them."""
    out = []

    def walk(t):
        if t is None:
            out.append(_NAN)
        elif isinstance(t, bool):
            out.append(1.0 if t else 0.0)
        elif isinstance(t, Derivative):
            walk(t[0])
            walk(t[1])
            out.append(float(t.calls))
        elif isinstance(t, (int, float)):
            out.append(float(t))
        elif hasattr(t, "tolist"):
            walk(t.tolist())
        elif isinstance(t, (list, tuple)):
            for e in t:
                walk(e)
        else:
            out.append(float(t))

    walk(v)
    return out


__all__.append("flat")


def read_rows(path):
    """The rows of numbers of a text file, one row per line; empty lines and lines starting with # are skipped."""
    rows = []
    with open(path) as f:
        for line in f:
            t = line.strip()
            if t and not t.startswith("#"):
                rows.append([float(w) for w in t.split()])
    return rows


__all__.append("read_rows")

if __name__ == "__main__":
    print("Hepstats for Python: %d functions. import sphere_hepstats as hs; help(hs)" % len(__all__))
