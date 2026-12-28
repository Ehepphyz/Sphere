# SphereHepstats.jl -- Hepstats for Julia: the statistics and the error analyses of high-energy physics.
#
#     include(joinpath(ENV["SPHERE_BRIDGE_LIB"], "SphereHepstats.jl"))
#     import .SphereHepstats as hs                # Julia 1.6 on; else `using .SphereHepstats` and `const hs = SphereHepstats`
#
#     hs.poisson_interval(3, 0.9)                 # (lo = 0.8177, hi = 7.754)
#     d = hs.derivative(f, x)                     # d.value, d.error: the matrix of derivatives and its errors
#     hs.propagate(f, x, cov)                     # (y = f(x), cov = its covariance)
#     hs.upper_limit_cls(n, s, b, sigma_b, 0.95)  # (observed, expected = [-2 .. +2 sigma])
#
# The same functions, under the same names, with their arguments in the same order and the same results, are in Python
# (sphere_hepstats.py), C++ (sphere_hepstats.hpp, namespace sphere::hepstats) and Sphere itself
# (com.sphere.core.hepstats.Hepstats, in camelCase): the four are written with the same algorithms in the same order of
# operations, and ':hepstats check' holds them to one another. Here results are named tuples with the same field names,
# matrices are Matrix{Float64} (value[i, j] = ∂f_i/∂x_j) and the index of a parameter (minos, profile, error_ellipse)
# counts from 1. derivative, gradient, hessian and propagate take their options as keywords: method (:auto -- central
# differences where f is defined around x, one-sided where it is not --, :central, :forward, :backward), rtol (the
# relative precision wanted, 0 for the best f allows), maxiter, maxorder, step = (first step relative to |x|, shrink
# factor), diagonal (f_i depends on x_i alone), mask (the inputs to differentiate along), vectorized (f takes tables of
# points) and explore (look for independent inputs). Plain Julia 1.x, no package.

__precompile__(false)      # loaded by include in what Sphere starts: nothing is written to Julia's depot
module SphereHepstats

export EPS, ONE_SIGMA, AUTO, CENTRAL, FORWARD, BACKWARD, Rng, next, uniform, normal, poisson, below, CountingModel,
       lgamma, gamma_p, gamma_q, gamma_p_inv, gamma_q_inv, beta_i, beta_i_inv, erf, erfc, norm_pdf, norm_cdf, norm_sf,
       norm_ppf, norm_isf, chi2_pdf, chi2_cdf, chi2_sf, chi2_ppf, chi2_isf, t_cdf, t_ppf, poisson_pmf, poisson_cdf,
       poisson_sf, poisson_ppf, binom_pmf, binom_cdf, binom_sf, kolmogorov_sf, p_to_z, z_to_p, p_to_z_two_sided,
       breit_wigner_pdf, landau_pdf, voigt_pdf, crystalball_pdf,
       z_to_p_two_sided,
       derivative, derivative_each, gradient, gradient_each, hessian, hessian_each, second_derivative, second_derivatives,
       propagate,
       propagate_each, propagate_second_order, propagate_mc,
       n_eff, mean, variance, std, rms, skewness, kurtosis, quantile_sorted, quantile, median, quantile_interval, iqr,
       mad, trimmed_mean, sigma_eff, rms_central, covariance, correlation, spearman, describe,
       hist_mean, hist_std, hist_integral, hist_quantile, hist_median, hist_mode, hist_fwhm, hist_sigma_eff, bin_errors,
       bin_width, bin_count, bayesian_blocks, bayesian_blocks_measures, kde_bandwidth, kde, ratio, asymmetry,
       asymmetry_counts, ratio_counts,
       poisson_interval, feldman_cousins, upper_limit, cls_counting, expected_upper_limit, signal_yield,
       sideband_subtraction, punzi,
       z_sqrt_b, z_sqrt_sb, z_asimov, z_poisson, z_bi, z_bi_uncertain, z_li_ma, z_from_llr, global_p_trials,
       global_p_upcrossings, combine_p_fisher, combine_z_stouffer, signal_for_significance,
       efficiency, feldman_cousins_binomial, efficiency_weighted,
       weighted_average, scaled_average, blue, quadrature, symmetrize, systematic_from_variations, envelope,
       combine_asymmetric, pull, chi2_cov, cov_from_corr, cov_from_corr_each, corr_from_cov,
       chi2_test, chi2_two_hist, chi2_two_hist_weighted, ks_test, ks_2samp, ad_test, runs_test, pull_summary,
       bootstrap, jackknife, pdf_hessian_symmetric, pdf_hessian_asymmetric, pdf_replicas, sweights,
       delta_chi2, error_ellipse, polyfit, calorimeter_resolution, minimize, hesse, profile, minos, curve_fit, nll_fit,
       poisson_fit, fit_band,
       nll, mu_hat, q0, qmu, qmu_tilde, asimov, discovery, discovery_expected, cls, mu_interval, cls_toys,
       discovery_toys, upper_limit_toys, discovery_from_q0, cls_asymptotic, profile_nll, fit_mu, upper_limit_cls, flat, read_rows

const EPS = 2.220446049250313e-16
const ONE_SIGMA = 0.6826894921370859
const _TINY = 1e-300
const _SQRT2 = 1.4142135623730951
const _SQRT2PI = 2.5066282746310002
const _LN_SQRT2PI = 0.9189385332046728
const _PI = 3.141592653589793

# Java's arithmetic, which every language of Hepstats follows: a NaN rather than an exception out of the domain.
_log(v::Real) = v > 0 ? log(Float64(v)) : (v == 0 ? -Inf : NaN)
_log1p(v::Real) = v > -1 ? log1p(Float64(v)) : (v == -1 ? -Inf : NaN)
_sqrt(v::Real) = v >= 0 ? sqrt(Float64(v)) : NaN
_pow(a::Real, b::Real) = (a < 0 && b != round(b)) ? NaN : Float64(a)^Float64(b)

function _sum(v)
    s = 0.0
    for t in v
        s += t
    end
    return s
end

"""The cube root by Newton's method in [1, 8): the four operations only, the same bits in every language."""
function _cbrt(v::Real)
    v = Float64(v)
    (isnan(v) || v == 0 || isinf(v)) && return v
    v < 0 && return -_cbrt(-v)
    scale = 1.0
    while v >= 8
        v /= 8
        scale *= 2
    end
    while v < 1
        v *= 8
        scale /= 2
    end
    r = 1.5
    for _ in 1:8
        r = r - (r * r * r - v) / (3 * r * r)
    end
    return r * scale
end

_vec(v::Nothing) = nothing
_vec(v::Real) = [Float64(v)]
_vec(v) = Float64[Float64(t) for t in v]

_mat(m::AbstractMatrix) = Matrix{Float64}(m)
function _mat(m::AbstractVector)
    n = length(m)
    n == 0 && return zeros(0, 0)
    k = length(m[1])
    all(row -> length(row) == k, m) || throw(ArgumentError("the rows of a table must have the same length: N rows of K numbers"))
    return Float64[Float64(m[i][j]) for i in 1:n, j in 1:k]
end

_Value(v, e) = (value = Float64(v), error = Float64(e))
_Interval(lo, hi) = (lo = Float64(lo), hi = Float64(hi))
_Estimate(v, lo, hi) = (value = Float64(v), lo = Float64(lo), hi = Float64(hi))
_Asymmetric(p, m) = (plus = Float64(p), minus = Float64(m))
_Test(s, ndf, p) = (statistic = Float64(s), ndf = Float64(ndf), pvalue = Float64(p))
_Significance(z, p) = (z = Float64(z), pvalue = Float64(p))
_Width(w, lo, hi) = (width = Float64(w), lo = Float64(lo), hi = Float64(hi))
_Limit(o, e) = (observed = Float64(o), expected = e)
_Cls(c, sb, b, e) = (cls = Float64(c), clsb = Float64(sb), clb = Float64(b), expected = e)

_name(m, default) = lowercase(string(m === nothing ? default : m))

# ====================================================================================================================
# Special functions and distributions
# ====================================================================================================================

const _LANCZOS = (0.99999999999980993, 676.5203681218851, -1259.1392167224028, 771.32342877765313,
                  -176.61502916214059, 12.507343278686905, -0.13857109526572012, 9.9843695780195716e-6,
                  1.5056327351493116e-7)

"""ln|Γ(x)|."""
function lgamma(x::Real)
    x = Float64(x)
    isnan(x) && return NaN
    isinf(x) && return Inf
    (x <= 0 && x == floor(x)) && return Inf
    x < 0.5 && return _log(_PI / abs(sin(_PI * x))) - lgamma(1 - x)
    (x == 1 || x == 2) && return 0.0
    z = x - 1
    a = _LANCZOS[1]
    t = z + 7.5
    for i in 1:8
        a += _LANCZOS[i + 1] / (z + i)
    end
    return _LN_SQRT2PI + (z + 0.5) * _log(t) - t + _log(a)
end

_lbeta(a, b) = lgamma(a) + lgamma(b) - lgamma(a + b)
_max_iterations(a) = trunc(Int, min(1.0e7, 1000 + 50 * _sqrt(abs(a))))

"""The regularized lower incomplete gamma function P(a, x)."""
function gamma_p(a::Real, x::Real)
    a = Float64(a); x = Float64(x)
    (isnan(a) || isnan(x) || a <= 0 || x < 0) && return NaN
    x == 0 && return 0.0
    isinf(x) && return 1.0
    x < a + 1 && return _gamma_series(a, x)
    return 1 - _gamma_fraction(a, x)
end

"""The regularized upper incomplete gamma function Q(a, x) = 1 - P(a, x)."""
function gamma_q(a::Real, x::Real)
    a = Float64(a); x = Float64(x)
    (isnan(a) || isnan(x) || a <= 0 || x < 0) && return NaN
    x == 0 && return 1.0
    isinf(x) && return 0.0
    x < a + 1 && return 1 - _gamma_series(a, x)
    return _gamma_fraction(a, x)
end

function _gamma_series(a, x)
    ap = a
    dl = 1 / a
    s = dl
    for _ in 1:_max_iterations(a)
        ap += 1
        dl *= x / ap
        s += dl
        abs(dl) < abs(s) * EPS && break
    end
    return s * exp(-x + a * _log(x) - lgamma(a))
end

function _gamma_fraction(a, x)
    b = x + 1 - a
    c = 1 / _TINY
    d = 1 / b
    h = d
    for i in 1:_max_iterations(a)
        an = -i * (i - a)
        b += 2
        d = an * d + b
        abs(d) < _TINY && (d = _TINY)
        c = b + an / c
        abs(c) < _TINY && (c = _TINY)
        d = 1 / d
        de = d * c
        h *= de
        abs(de - 1) < EPS && break
    end
    return exp(-x + a * _log(x) - lgamma(a)) * h
end

"""The x with P(a, x) = p."""
function gamma_p_inv(a::Real, p::Real)
    a = Float64(a); p = Float64(p)
    (isnan(a) || isnan(p) || a <= 0 || p < 0 || p > 1) && return NaN
    p == 0 && return 0.0
    p == 1 && return Inf
    return _gamma_inverse(a, p, 1 - p, p <= 0.5)
end

"""The x with Q(a, x) = q."""
function gamma_q_inv(a::Real, q::Real)
    a = Float64(a); q = Float64(q)
    (isnan(a) || isnan(q) || a <= 0 || q < 0 || q > 1) && return NaN
    q == 1 && return 0.0
    q == 0 && return Inf
    return _gamma_inverse(a, 1 - q, q, q > 0.5)
end

function _gamma_inverse(a, p, q, lower)
    if a > 1
        z = lower ? -norm_isf(p) : norm_isf(q)
        t = 1 / (9 * a)
        w = 1 - t + z * _sqrt(t)
        x = a * w * w * w
        if x <= 0
            x = exp((_log(max(p, _TINY)) + lgamma(a + 1)) / a)
        end
    else
        t = 1 - a * (0.253 + a * 0.12)
        x = p < t ? _pow(p / t, 1 / a) : 1 - _log1p(-(p - t) / (1 - t))
        if !(x > 0) || isinf(x)
            x = lower ? _pow(p * exp(lgamma(a + 1)), 1 / a) : 1.0
        end
    end
    (!(x > 0) || isinf(x)) && (x = a)
    lo = 0.0
    hi = Inf
    lg = lgamma(a)
    for _ in 1:400
        f = lower ? gamma_p(a, x) - p : q - gamma_q(a, x)
        f == 0 && return x
        if f < 0
            lo = x
        else
            hi = x
        end
        dens = exp((a - 1) * _log(x) - x - lg)
        nxt = (dens > 0 && isfinite(dens)) ? x - f / dens : NaN
        if !(lo < nxt < hi) || isnan(nxt)
            nxt = isinf(hi) ? max(2 * x, x + 1) : (lo > 0 ? _sqrt(lo * hi) : 0.5 * hi)
            if lo > 0 && hi / lo < 4
                nxt = 0.5 * (lo + hi)
            end
        end
        abs(nxt - x) <= 4 * EPS * abs(nxt) && return nxt
        (isfinite(hi) && hi - lo <= 4 * EPS * hi) && return 0.5 * (lo + hi)
        x = nxt
    end
    return x
end

"""The regularized incomplete beta function I_x(a, b)."""
function beta_i(a::Real, b::Real, x::Real)
    a = Float64(a); b = Float64(b); x = Float64(x)
    (isnan(a) || isnan(b) || isnan(x) || a <= 0 || b <= 0) && return NaN
    x <= 0 && return 0.0
    x >= 1 && return 1.0
    x < (a + 1) / (a + b + 2) && return _beta_front(a, b, x) * _beta_fraction(a, b, x) / a
    return 1 - _beta_front(b, a, 1 - x) * _beta_fraction(b, a, 1 - x) / b
end

function _beta_ic(a, b, x)
    (isnan(a) || isnan(b) || isnan(x) || a <= 0 || b <= 0) && return NaN
    x <= 0 && return 1.0
    x >= 1 && return 0.0
    x < (a + 1) / (a + b + 2) && return 1 - _beta_front(a, b, x) * _beta_fraction(a, b, x) / a
    return _beta_front(b, a, 1 - x) * _beta_fraction(b, a, 1 - x) / b
end

_beta_front(a, b, x) = exp(a * _log(x) + b * _log1p(-x) - _lbeta(a, b))

function _beta_fraction(a, b, x)
    qab = a + b
    qap = a + 1
    qam = a - 1
    c = 1.0
    d = 1 - qab * x / qap
    abs(d) < _TINY && (d = _TINY)
    d = 1 / d
    h = d
    for m in 1:_max_iterations(max(a, b))
        m2 = 2 * m
        aa = m * (b - m) * x / ((qam + m2) * (a + m2))
        d = 1 + aa * d
        abs(d) < _TINY && (d = _TINY)
        c = 1 + aa / c
        abs(c) < _TINY && (c = _TINY)
        d = 1 / d
        h *= d * c
        aa = -(a + m) * (qab + m) * x / ((a + m2) * (qap + m2))
        d = 1 + aa * d
        abs(d) < _TINY && (d = _TINY)
        c = 1 + aa / c
        abs(c) < _TINY && (c = _TINY)
        d = 1 / d
        de = d * c
        h *= de
        abs(de - 1) < EPS && break
    end
    return h
end

"""The x with I_x(a, b) = p."""
function beta_i_inv(a::Real, b::Real, p::Real)
    a = Float64(a); b = Float64(b); p = Float64(p)
    (isnan(a) || isnan(b) || isnan(p) || a <= 0 || b <= 0 || p < 0 || p > 1) && return NaN
    p == 0 && return 0.0
    p == 1 && return 1.0
    p > 0.5 && return 1 - _beta_inverse_lower(b, a, 1 - p)
    return _beta_inverse_lower(a, b, p)
end

function _beta_inverse_lower(a, b, p)
    if a >= 1 && b >= 1
        z = norm_isf(p)
        r = (z * z - 3) / 6
        s = 1 / (2 * a - 1)
        t = 1 / (2 * b - 1)
        h = 2 / (s + t)
        w = z * _sqrt(h + r) / h - (t - s) * (r + 5.0 / 6 - 2 / (3 * h))
        x = a / (a + b * exp(2 * w))
    else
        lna = _log(a / (a + b))
        lnb = _log(b / (a + b))
        t = exp(a * lna) / a
        u = exp(b * lnb) / b
        w = t + u
        x = p < t / w ? _pow(a * w * p, 1 / a) : 1 - _pow(b * w * (1 - p), 1 / b)
    end
    (0 < x < 1) || (x = 0.5)
    lo = 0.0
    hi = 1.0
    lb = _lbeta(a, b)
    for _ in 1:400
        f = beta_i(a, b, x) - p
        f == 0 && return x
        if f < 0
            lo = x
        else
            hi = x
        end
        dens = exp((a - 1) * _log(x) + (b - 1) * _log1p(-x) - lb)
        nxt = (dens > 0 && isfinite(dens)) ? x - f / dens : NaN
        if isnan(nxt) || !(lo < nxt < hi)
            nxt = (lo > 0 && hi / lo > 16) ? _sqrt(lo * hi) : 0.5 * (lo + hi)
        end
        abs(nxt - x) <= 4 * EPS * abs(nxt) && return nxt
        hi - lo <= 4 * EPS * hi && return 0.5 * (lo + hi)
        x = nxt
    end
    return x
end

"""The error function."""
function erf(x::Real)
    x = Float64(x)
    isnan(x) && return NaN
    xx = x * x
    if xx < 1.5
        v = xx == 0 ? 0.0 : _gamma_series(0.5, xx)
        return x < 0 ? -v : v
    end
    v = 1 - _gamma_fraction(0.5, xx)
    return x < 0 ? -v : v
end

"""The complementary error function 1 - erf(x), accurate in its tail."""
function erfc(x::Real)
    x = Float64(x)
    isnan(x) && return NaN
    x == Inf && return 0.0
    x == -Inf && return 2.0
    xx = x * x
    if xx < 1.5
        v = xx == 0 ? 0.0 : _gamma_series(0.5, xx)
        return x < 0 ? 1 + v : 1 - v
    end
    xx > 1e6 && return x > 0 ? 0.0 : 2.0
    v = _gamma_fraction(0.5, xx)
    return x < 0 ? 2 - v : v
end

"""The standard normal density."""
norm_pdf(x::Real) = exp(-0.5 * Float64(x) * Float64(x)) / _SQRT2PI
"""Φ(x)."""
norm_cdf(x::Real) = 0.5 * erfc(-Float64(x) / _SQRT2)
"""1 - Φ(x), accurate far in the upper tail."""
norm_sf(x::Real) = 0.5 * erfc(Float64(x) / _SQRT2)

const _QA = (-3.969683028665376e+01, 2.209460984245205e+02, -2.759285104469687e+02, 1.383577518672690e+02,
             -3.066479806614716e+01, 2.506628277459239e+00)
const _QB = (-5.447609879822406e+01, 1.615858368580409e+02, -1.556989798598866e+02, 6.680131188771972e+01,
             -1.328068155288572e+01)
const _QC = (-7.784894002430293e-03, -3.223964580411365e-01, -2.400758277161838e+00, -2.549732539343734e+00,
             4.374664141464968e+00, 2.938163982698783e+00)
const _QD = (7.784695709041462e-03, 3.224671290700398e-01, 2.445134137142996e+00, 3.754408661907416e+00)

function _norm_lower_quantile(p)
    if p < 0.02425
        q = _sqrt(-2 * _log(p))
        x = (((((_QC[1] * q + _QC[2]) * q + _QC[3]) * q + _QC[4]) * q + _QC[5]) * q + _QC[6]) /
            ((((_QD[1] * q + _QD[2]) * q + _QD[3]) * q + _QD[4]) * q + 1)
    else
        q = p - 0.5
        r = q * q
        x = (((((_QA[1] * r + _QA[2]) * r + _QA[3]) * r + _QA[4]) * r + _QA[5]) * r + _QA[6]) * q /
            (((((_QB[1] * r + _QB[2]) * r + _QB[3]) * r + _QB[4]) * r + _QB[5]) * r + 1)
    end
    for _ in 1:2
        e = norm_cdf(x) - p
        u = e * _SQRT2PI * exp(0.5 * x * x)
        nxt = x - u / (1 + 0.5 * x * u)
        isfinite(nxt) || break
        x = nxt
    end
    return x
end

"""The quantile Φ^-1(p)."""
function norm_ppf(p::Real)
    p = Float64(p)
    (isnan(p) || p < 0 || p > 1) && return NaN
    p == 0 && return -Inf
    p == 1 && return Inf
    p > 0.5 && return -_norm_lower_quantile(1 - p)
    return _norm_lower_quantile(p)
end

"""The x with 1 - Φ(x) = q, accurate for the smallest p-values."""
function norm_isf(q::Real)
    q = Float64(q)
    (isnan(q) || q < 0 || q > 1) && return NaN
    q == 0 && return Inf
    q == 1 && return -Inf
    q > 0.5 && return _norm_lower_quantile(1 - q)
    return -_norm_lower_quantile(q)
end

"""The χ² density of k degrees of freedom."""
function chi2_pdf(x::Real, k::Real)
    x = Float64(x); k = Float64(k)
    x < 0 && return 0.0
    x == 0 && return k == 2 ? 0.5 : (k < 2 ? Inf : 0.0)
    return exp((0.5 * k - 1) * _log(x) - 0.5 * x - 0.5 * k * _log(2) - lgamma(0.5 * k))
end

chi2_cdf(x::Real, k::Real) = x <= 0 ? 0.0 : gamma_p(0.5 * k, 0.5 * x)
"""The p-value of a χ²: P(X >= x)."""
chi2_sf(x::Real, k::Real) = x <= 0 ? 1.0 : gamma_q(0.5 * k, 0.5 * x)
chi2_ppf(p::Real, k::Real) = 2 * gamma_p_inv(0.5 * k, p)
chi2_isf(q::Real, k::Real) = 2 * gamma_q_inv(0.5 * k, q)

"""Student's t distribution of nu degrees of freedom."""
function t_cdf(t::Real, nu::Real)
    t = Float64(t); nu = Float64(nu)
    (isnan(t) || isnan(nu) || nu <= 0) && return NaN
    isinf(t) && return t > 0 ? 1.0 : 0.0
    t2 = t * t
    tail = nu < t2 ? 0.5 * beta_i(0.5 * nu, 0.5, nu / (nu + t2)) : 0.5 * _beta_ic(0.5, 0.5 * nu, t2 / (nu + t2))
    return t > 0 ? 1 - tail : tail
end

function t_ppf(p::Real, nu::Real)
    p = Float64(p); nu = Float64(nu)
    (isnan(p) || isnan(nu) || nu <= 0 || p < 0 || p > 1) && return NaN
    p == 0 && return -Inf
    p == 1 && return Inf
    p == 0.5 && return 0.0
    tail = p < 0.5 ? p : 1 - p
    y = 2 * tail
    if y < 0.5
        x = beta_i_inv(0.5 * nu, 0.5, y)
        t2 = nu * (1 - x) / x
    else
        z = beta_i_inv(0.5, 0.5 * nu, 1 - y)
        t2 = nu * z / (1 - z)
    end
    t = _sqrt(t2)
    return p < 0.5 ? -t : t
end

function poisson_pmf(k::Real, mu::Real)
    k = Float64(k); mu = Float64(mu)
    (k < 0 || k != floor(k) || mu < 0) && return mu < 0 ? NaN : 0.0
    mu == 0 && return k == 0 ? 1.0 : 0.0
    return exp(k * _log(mu) - mu - lgamma(k + 1))
end

"""P(N <= k | mu)."""
function poisson_cdf(k::Real, mu::Real)
    k = Float64(k); mu = Float64(mu)
    (isnan(k) || isnan(mu) || mu < 0) && return NaN
    k < 0 && return 0.0
    kk = floor(k)
    mu == 0 && return 1.0
    return gamma_q(kk + 1, mu)
end

"""P(N > k | mu)."""
function poisson_sf(k::Real, mu::Real)
    k = Float64(k); mu = Float64(mu)
    (isnan(k) || isnan(mu) || mu < 0) && return NaN
    k < 0 && return 1.0
    kk = floor(k)
    mu == 0 && return 0.0
    return gamma_p(kk + 1, mu)
end

"""The smallest n with P(N <= n | mu) >= p."""
function poisson_ppf(p::Real, mu::Real)
    p = Float64(p); mu = Float64(mu)
    (isnan(p) || p < 0 || p > 1 || mu < 0) && return NaN
    mu == 0 && return 0.0
    p == 1 && return Inf
    n = max(0.0, floor(mu + _sqrt(mu) * norm_ppf(p) - 1))
    while n > 0 && poisson_cdf(n - 1, mu) >= p
        n -= 1
    end
    while poisson_cdf(n, mu) < p
        n += 1
    end
    return n
end

function binom_pmf(k::Real, n::Real, p::Real)
    k = Float64(k); n = Float64(n); p = Float64(p)
    (k < 0 || k > n || k != floor(k)) && return 0.0
    p == 0 && return k == 0 ? 1.0 : 0.0
    p == 1 && return k == n ? 1.0 : 0.0
    return exp(lgamma(n + 1) - lgamma(k + 1) - lgamma(n - k + 1) + k * _log(p) + (n - k) * _log1p(-p))
end

"""P(K <= k | n, p)."""
function binom_cdf(k::Real, n::Real, p::Real)
    k = Float64(k); n = Float64(n); p = Float64(p)
    k < 0 && return 0.0
    kk = floor(k)
    kk >= n && return 1.0
    p <= 0 && return 1.0
    p >= 1 && return 0.0
    return beta_i(n - kk, kk + 1, 1 - p)
end

"""P(K > k | n, p)."""
function binom_sf(k::Real, n::Real, p::Real)
    k = Float64(k); n = Float64(n); p = Float64(p)
    k < 0 && return 1.0
    kk = floor(k)
    kk >= n && return 0.0
    p <= 0 && return 0.0
    p >= 1 && return 1.0
    return beta_i(kk + 1, n - kk, p)
end

"""The Breit-Wigner density of a mean and a full width at half maximum gamma."""
function breit_wigner_pdf(x::Real, mean::Real=0.0, gamma::Real=1.0)
    d = Float64(x) - mean
    return 0.5 * gamma / (_PI * (d * d + 0.25 * gamma * gamma))
end

"""
The Landau density, highest at loc - 0.22278 scale. It is the inverse Laplace transform of s^s: summed along a parabola
through the saddle point of the integrand, and far above, where that would subtract nearly equal numbers, along the cut.
Equal steps converge exponentially on both: a few dozen of them give fourteen digits.
"""
function landau_pdf(x::Real, loc::Real=0.0, scale::Real=1.0)
    v = (Float64(x) - loc) / scale
    (!(scale > 0) || isnan(v)) && return NaN
    if v < 1
        m = max(exp(-1 - v), 0.5)
        m > 740 && return 0.0
        q = m > 0.5 ? -1.0 : log(0.5) + v
        h = min(0.14, 0.3 / sqrt(m))
        s = 0.5
        for k in 1:100
            t = k * h
            a = atan(t)
            l = log1p(t * t)
            size_ = m * ((1 - t * t) * l - q * t * t - 4 * t * a)
            size_ < -38 && break
            turn = 2 * m * ((1 - t * t) * a + t * (q + l))
            s += exp(size_) * (cos(turn) - t * sin(turn))
        end
        return 2 * m * exp(q * m) * h * s / (_PI * scale)
    end
    isinf(v) && return 0.0
    s = 0.0
    for k in -30:38
        w = 0.1 * k
        e = exp(-w)
        t = exp(w - e) / v
        t > 0 && (s += exp(-t * (log(t) + v)) * sin(_PI * t) * t * (1 + e))
    end
    return 0.1 * s / (_PI * scale)
end

# The real part of exp(-z^2) erfc(-iz) at z = a + ib, a and b positive: a Gaussian seen through a Breit-Wigner. The integral
# by equal steps, whose nodes are taken halfway when they fall too near the pole, plus what the pole adds.
function _blurred(a::Float64, b::Float64)
    h = 0.49159024944872637                            # what thirteen nodes of a Gaussian want: the square root of pi/13
    f = a / h - floor(a / h)
    half = b >= a || f < 0.25 || f > 0.75
    s = 0.0
    for k in 0:12
        t = (half ? k + 0.5 : Float64(k)) * h
        d = a * a - b * b - t * t
        term = exp(-t * t) * (a * a + b * b + t * t) / (d * d + 4 * a * a * b * b)
        s += half || k > 0 ? term : 0.5 * term
    end
    s = 2 * h * b / _PI * s
    if b < _PI / h
        e = exp(2 * _PI * b / h)
        g = half ? e : -e
        c = 2 * _PI * a / h
        u = 2 * a * b
        s += 2 * exp(b * b - a * a) * (cos(u) + g * cos(c - u)) / (1 + 2 * g * cos(c) + e * e)
    end
    return s
end

"""
The Voigt density at a distance x from its centre: a Breit-Wigner of full width gamma seen with a Gaussian resolution
sigma (either may be 0).
"""
function voigt_pdf(x::Real, sigma::Real, gamma::Real)
    (!(sigma >= 0 && gamma >= 0 && sigma + gamma > 0) || isnan(x)) && return NaN
    sigma == 0 && return breit_wigner_pdf(x, 0.0, gamma)
    isinf(x) && return 0.0
    return _blurred(abs(Float64(x)) / (sigma * _SQRT2), 0.5 * gamma / (sigma * _SQRT2)) / (sigma * _SQRT2PI)
end

"""
The Crystal Ball density: a Gaussian whose tail, beyond alpha standard deviations below the mean (above it when alpha is
negative), goes down as the power n > 1.
"""
function crystalball_pdf(x::Real, mean::Real, sigma::Real, alpha::Real, n::Real)
    (sigma > 0 && n > 1 && alpha != 0) || return NaN
    a = abs(Float64(alpha))
    t = (alpha < 0 ? mean - x : x - mean) / sigma
    tail = n / a / (n - 1) * exp(-0.5 * a * a)
    core = 0.5 * _SQRT2PI * (1 + erf(a / _SQRT2))
    v = t > -a ? exp(-0.5 * t * t) : exp(-0.5 * a * a) * _pow(n / a / (n / a - a - t), n)
    return v / (sigma * (tail + core))
end

"""The Kolmogorov distribution's survival function P(K > lambda)."""
function kolmogorov_sf(lam::Real)
    lam = Float64(lam)
    isnan(lam) && return NaN
    lam <= 0 && return 1.0
    if lam < 1.18
        y = exp(-_PI * _PI / (8 * lam * lam))
        s = 0.0
        j = 1
        while true
            term = _pow(y, (2 * j - 1) * (2 * j - 1))
            s += term
            j += 1
            (term > EPS * s && j < 100) || break
        end
        return 1 - _SQRT2PI / lam * s
    end
    s = 0.0
    sgn = 1.0
    for j in 1:99
        term = exp(-2.0 * j * j * lam * lam)
        s += sgn * term
        sgn = -sgn
        term < EPS * abs(s) && break
    end
    return max(0.0, min(1.0, 2 * s))
end

"""The one-sided significance of a p-value: Z = Φ^-1(1 - p)."""
p_to_z(p::Real) = norm_isf(p)
"""The one-sided p-value of a significance: p = 1 - Φ(Z)."""
z_to_p(z::Real) = norm_sf(z)
p_to_z_two_sided(p::Real) = norm_isf(0.5 * p)
z_to_p_two_sided(z::Real) = 2 * norm_sf(abs(z))

_z_of(cl) = norm_isf(0.5 * (1 - cl))

# ====================================================================================================================
# Linear algebra
# ====================================================================================================================

function _matmul(a, b)
    n = size(a, 1); k = size(b, 1); m = size(b, 2)
    c = zeros(n, m)
    for i in 1:n, j in 1:m
        s = 0.0
        for l in 1:k
            s += a[i, l] * b[l, j]
        end
        c[i, j] = s
    end
    return c
end

function _matvec(a, x)
    y = zeros(size(a, 1))
    for i in 1:size(a, 1)
        s = 0.0
        for j in eachindex(x)
            s += a[i, j] * x[j]
        end
        y[i] = s
    end
    return y
end

function _dot(a, b)
    s = 0.0
    for i in eachindex(a)
        s += a[i] * b[i]
    end
    return s
end

function _quadratic(a, x)
    s = 0.0
    for i in eachindex(x)
        r = 0.0
        for j in eachindex(x)
            r += a[i, j] * x[j]
        end
        s += x[i] * r
    end
    return s
end

function _cholesky(c)
    n = size(c, 1)
    l = zeros(n, n)
    for i in 1:n, j in 1:i
        s = c[i, j]
        for k in 1:j-1
            s -= l[i, k] * l[j, k]
        end
        if i == j
            s > 0 || return nothing
            l[i, i] = sqrt(s)
        else
            l[i, j] = s / l[j, j]
        end
    end
    return l
end

function _inverse(a)
    n = size(a, 1)
    m = Matrix{Float64}(copy(a))
    vi = zeros(n, n)
    for i in 1:n
        vi[i, i] = 1.0
    end
    for col in 1:n
        pivot = col
        for r in col+1:n
            abs(m[r, col]) > abs(m[pivot, col]) && (pivot = r)
        end
        (m[pivot, col] == 0 || !isfinite(m[pivot, col])) && return nothing
        if pivot != col
            for c in 1:n
                m[pivot, c], m[col, c] = m[col, c], m[pivot, c]
                vi[pivot, c], vi[col, c] = vi[col, c], vi[pivot, c]
            end
        end
        d = m[col, col]
        for c in 1:n
            m[col, c] /= d
            vi[col, c] /= d
        end
        for r in 1:n
            r == col && continue
            f = m[r, col]
            f == 0 && continue
            for c in 1:n
                m[r, c] -= f * m[col, c]
                vi[r, c] -= f * vi[col, c]
            end
        end
    end
    return vi
end

function _symmetrize!(a)
    n = size(a, 1)
    for i in 1:n, j in i+1:n
        s = 0.5 * (a[i, j] + a[j, i])
        a[i, j] = s
        a[j, i] = s
    end
    return a
end

# ====================================================================================================================
# Random numbers: xoshiro256** seeded by splitmix64, the same in Java, C++, Python and Julia
# ====================================================================================================================

_rotl(x::UInt64, k) = (x << k) | (x >> (64 - k))

function _mix(z::UInt64)
    z = (z ⊻ (z >> 30)) * 0xBF58476D1CE4E5B9
    z = (z ⊻ (z >> 27)) * 0x94D049BB133111EB
    return z ⊻ (z >> 31)
end

"""Random numbers that are the same in Java, C++, Python and Julia for the same seed."""
mutable struct Rng
    s0::UInt64
    s1::UInt64
    s2::UInt64
    s3::UInt64
    spare::Float64
    has_spare::Bool
end

function Rng(seed::Integer=1)
    x = seed isa Unsigned ? UInt64(seed) : reinterpret(UInt64, Int64(seed))
    s = UInt64[]
    for _ in 1:4
        x += 0x9E3779B97F4A7C15
        push!(s, _mix(x))
    end
    return Rng(s[1], s[2], s[3], s[4], 0.0, false)
end

"""The next 64 random bits."""
function next(r::Rng)
    result = _rotl(r.s1 * 0x0000000000000005, 7) * 0x0000000000000009
    t = r.s1 << 17
    r.s2 ⊻= r.s0
    r.s3 ⊻= r.s1
    r.s1 ⊻= r.s2
    r.s0 ⊻= r.s3
    r.s2 ⊻= t
    r.s3 = _rotl(r.s3, 45)
    return result
end

"""A uniform number in [0, 1), 53 random bits."""
uniform(r::Rng) = Float64(next(r) >> 11) * 1.1102230246251565e-16

"""A standard normal number (polar method)."""
function normal(r::Rng)
    if r.has_spare
        r.has_spare = false
        return r.spare
    end
    u = 0.0; v = 0.0; s = 0.0
    while true
        u = 2 * uniform(r) - 1
        v = 2 * uniform(r) - 1
        s = u * u + v * v
        (s >= 1 || s == 0) || break
    end
    f = sqrt(-2 * log(s) / s)
    r.spare = v * f
    r.has_spare = true
    return u * f
end

"""A Poisson number of mean mu."""
function poisson(r::Rng, mu::Real)
    mu = Float64(mu)
    mu > 0 || return 0
    if mu < 10
        u = uniform(r)
        p = exp(-mu)
        f = p
        k = 0
        while u > f && k < 1000
            k += 1
            p *= mu / k
            f += p
        end
        return k
    end
    slam = sqrt(mu)
    loglam = log(mu)
    b = 0.931 + 2.53 * slam
    a = -0.059 + 0.02483 * b
    invalpha = 1.1239 + 1.1328 / (b - 3.4)
    vr = 0.9277 - 3.6224 / (b - 2)
    while true
        u = uniform(r) - 0.5
        v = uniform(r)
        us = 0.5 - abs(u)
        k = floor(Int, (2 * a / us + b) * u + mu + 0.43)
        (us >= 0.07 && v <= vr) && return k
        (k < 0 || (us < 0.013 && v > us)) && continue
        if _log(v) + _log(invalpha) - _log(a / (us * us) + b) <= -mu + k * loglam - lgamma(k + 1.0)
            return k
        end
    end
end

"""A uniform integer in [0, n)."""
below(r::Rng, n::Integer) = floor(Int, uniform(r) * n)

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

const AUTO = 2
const CENTRAL = 0
const FORWARD = 1
const BACKWARD = -1
const _METHODS = Dict("auto" => AUTO, "central" => CENTRAL, "forward" => FORWARD, "backward" => BACKWARD)

const _PHI = 0.6180339887498949                # the witness stands at this fraction of a step: on no grid of steps
const _SMALLEST = 1.4210854715202004e-14       # the smallest step, relative to x (64 of its last digits)
const _LARGEST = 1e36                          # how many times the first step a step may be
const _TRUST = 4.0                             # how many times its estimate an error may be before it is disbelieved
const _CHUNK = 1024                            # points of a table worked on at once

"""r^n by multiplications: the same bits in every language."""
function _ipow(r::Float64, n::Int)
    n < 0 && return 1.0 / _ipow(r, -n)
    y = 1.0
    for _ in 1:n
        y *= r
    end
    return y
end

struct _Options
    method::Int
    rtol::Float64
    maxiter::Int
    maxorder::Int
    step::Float64
    factor::Float64
    diagonal::Bool
    mask::Union{Nothing,Vector{Bool}}
    vectorized::Union{Nothing,Bool}
    explore::Bool
    deepest::Int                               # how many times the first step may shrink, and grow
    highest::Int
end

function _options(; method=:auto, rtol=0.0, maxiter=0, maxorder=3, step=(0.25, 0.5), diagonal=false, mask=nothing,
                  vectorized=nothing, explore=true)
    md = method isa Integer ? Int(method) : get(_METHODS, _name(method, "auto"), 99)
    st = step isa Real ? (Float64(step), 0.5) : (Float64(step[1]), Float64(step[2]))
    mk = mask === nothing ? nothing : Bool[Bool(t) for t in mask]
    maxiter >= 0 || throw(ArgumentError("maxiter must be >= 0"))
    maxorder >= 0 || throw(ArgumentError("maxorder must be >= 0"))
    (0 < st[1] < 0.5) || throw(ArgumentError("the first step must be between 0 and 0.5"))
    (0 < st[2] < 1) || throw(ArgumentError("the step factor must be between 0 and 1"))
    md in (AUTO, CENTRAL, FORWARD, BACKWARD) || throw(ArgumentError("method must be auto, central, forward or backward"))
    deepest = 0
    s = st[1] * st[2]
    while s >= _SMALLEST
        deepest += 1
        s *= st[2]
    end
    highest = 0
    s = 1 / st[2]
    while s <= _LARGEST
        highest += 1
        s /= st[2]
    end
    return _Options(md, Float64(rtol), Int(maxiter), Int(maxorder), st[1], st[2], Bool(diagonal), mk, vectorized, Bool(explore),
                    deepest, highest)
end

_with_diagonal(o::_Options, d::Bool) = o.diagonal == d ? o : _Options(o.method, o.rtol, o.maxiter, o.maxorder, o.step, o.factor, d,
                                                                      o.mask, o.vectorized, o.explore, o.deepest, o.highest)

"""The step of a level, in units of the first step; that of its witness."""
function _grid(o::_Options, level::Int, witness::Bool)
    u = _ipow(o.factor, level)
    return witness ? _PHI * u : u
end

"""A quotient at a level: its round-off, its grain, its size if nothing cancelled, and the even part beside it."""
struct _Quotient
    q::Float64
    noise::Float64
    grain::Float64
    vary::Float64
    even::Float64
end

"""A row of the table: its number, truncation and round-off, and the levels a..b it rests on."""
struct _Row
    value::Float64
    trunc::Float64
    round::Float64
    a::Int
    b::Int
end

const _DONE = 0
const _LEVEL = 1
const _WITNESS = 2

"""
One number: the limit at t = 0 of a quotient q(t) whose error is a series in t^power, from q at the steps r^level.

It says in ask what it needs, _LEVEL (q at level) or _WITNESS (q at the witness of level a, against the polynomial through
the levels a..b), and is told; _DONE when it has value, error, and top, the level of the largest step it rests on. q comes
with its round-off, as the function's size says, its grain, what the rounding of x does through the function's slope, and
vary, the size q would have if the function's changes did not cancel.
"""
mutable struct _Seq
    power::Int
    order::Int
    units::Int                                 # in units of the function, the truncation goes as t^units
    opt::_Options
    maxorder::Int
    coef::Vector{Float64}
    amp::Vector{Float64}
    at::Dict{Int,_Quotient}
    origin::Int
    natural::Float64                           # the size of the number if every scale were 1
    value::Float64
    error::Float64
    sure::Bool                                 # backed by a witness
    top::Int
    limited::Bool                              # by round-off
    part::Float64                              # the error in proportion
    climbing::Bool
    anchored::Bool
    anchor_value::Float64                      # what was found before climbing
    anchor_error::Float64
    good::Int                                  # the largest step known to be fit
    bad::Int                                   # the smallest step known to be too large
    refuted::Int
    missed::Float64
    spare_value::Float64                       # the best of the numbers refuted
    spare_error::Float64
    spare_part::Float64
    ask::Int
    level::Int
    a::Int
    b::Int
    # the table being filled
    s::Int
    k::Int
    row::Vector{Float64}
    stall::Int
    scatter::Float64                           # what the rows after the best say of its round-off
    last::Float64                              # the truncation of the last row, and of the one before
    slack::Float64
    guess::Float64
    ended::Bool
    measured::Bool
    doubted::Bool
    doubt::Int                                 # the level to start again from if the witness does not back the best number
    proof::Float64                             # how close, in proportion, the witness must then come
    patience::Int                              # the rows without progress after which the table ends
    best::_Row
    claim::_Row
end

function _Seq(power::Int, order::Int, opt::_Options, natural::Float64, first::Int)
    maxorder = power == 2 ? opt.maxorder : 2 * opt.maxorder
    coef = zeros(maxorder + 1)
    amp = zeros(maxorder + 1)
    amp[1] = 1.0
    for l in 1:maxorder
        rp = 1.0 / _ipow(opt.factor, power * l)
        coef[l+1] = 1 / (rp - 1)
        amp[l+1] = amp[l] * (rp + 1) / (rp - 1)
    end
    none = _Row(NaN, Inf, 0.0, first, first)
    s = _Seq(power, order, power + order, opt, maxorder, coef, amp, Dict{Int,_Quotient}(), first, natural, NaN, Inf, false, first,
             false, Inf, false, false, 0.0, 0.0, first, -opt.highest - 1, 0, 0.0, NaN, Inf, Inf, _LEVEL, first, first, first,
             first, first, Float64[], 0, 0.0, Inf, 0.0, Inf, false, false, false, first, 0.02, 2, none, none)
    _start!(s, first)
    return s
end

"""A table from level from on."""
function _start!(s::_Seq, from::Int)
    s.s = from
    s.k = from
    s.row = Float64[]
    s.stall = 0
    s.scatter = 0.0
    s.last = Inf
    s.slack = 0.0
    s.guess = Inf
    s.ended = false
    s.measured = false
    s.doubted = false
    s.doubt = from
    s.proof = 0.02
    s.patience = 2
    s.best = _Row(NaN, Inf, 0.0, from, from)
    s.claim = s.best
    return nothing
end

"""The table from a level on, as far as the levels known go."""
function _run!(s::_Seq, from::Int)
    j = from
    while true
        if j > s.opt.deepest
            _give_up!(s)
            return nothing
        end
        q = get(s.at, j, nothing)
        if q === nothing
            s.ask = _LEVEL
            s.level = j
            return nothing
        end
        if !isfinite(q.q)
            _start!(s, j + 1)
        elseif _add!(s, j, q)
            return nothing
        end
        j += 1
    end
end

"""The row of a level; true when the run is over, with something to ask or nothing more to do."""
function _add!(s::_Seq, j::Int, q::_Quotient)
    n = j - s.s
    s.k = j
    if n == 0
        s.row = [q.q]
        s.sure || (s.value = q.q)
        if s.opt.maxiter == 1
            s.ask = _DONE
            return true
        end
        return false
    end
    rb, re, rt, rn, rl = NaN, Inf, Inf, 0.0, 0
    most = min(n, s.maxorder)
    now = zeros(most + 1)
    now[1] = q.q
    for l in 1:most
        now[l+1] = now[l] + (now[l] - s.row[l]) * s.coef[l+1]
        trunc = max(abs(now[l+1] - now[l]), abs(now[l+1] - s.row[l]))
        noise = s.amp[l+1] * q.noise
        if trunc + noise < re
            rb, re, rt, rn, rl = now[l+1], trunc + noise, trunc, noise, l
        end
    end
    if s.maxorder == 0                         # nothing to extrapolate with
        rb, rt, rn = now[1], abs(now[1] - s.row[1]), q.noise
        re = rt + rn
    end
    s.row = now
    here = _Row(rb, rt, rn, j - rl, j)
    s.doubted = false
    if re < s.best.trunc + s.best.round
        s.best = here
        s.stall = 0
        s.scatter = 0.0
    else
        s.stall += 1
        s.scatter = max(s.scatter, rt * _ipow(s.opt.factor, s.order * s.stall))
        gap = abs(s.best.value - rb)
        if gap > _TRUST * (s.best.trunc + s.best.round) && gap > 100 * q.noise
            # smaller steps see something else: a structure the best number missed, or the function's own noise; a
            # structure closes in on its number, or leaps, and noise does neither: a few more steps tell
            if rt < 0.5 * s.last && 0.5 * s.last < 0.25 * s.slack
                s.doubted = true
                s.doubt = max(j - rl, s.s + 1)
                s.proof = 1e-4
            elseif _leaps(s, j)
                s.doubted = true
                s.doubt = j + 2 * s.refuted
                s.proof = 0.02
            else
                s.patience = 6
            end
        end
    end
    pace = n >= 2 && s.last > 0 ? min(1.0, rt / s.last) : 1.0
    s.slack = s.last < Inf ? s.last : 0.0
    s.last = rt
    s.ended = (0 < s.opt.maxiter && s.opt.maxiter <= n + 1) || (n > s.maxorder && s.stall >= s.patience)
    rtol = s.opt.rtol
    s.guess = rt * pace                        # what is really left of the truncation, the rows closing in at this pace
    left = _TRUST * s.guess
    if s.doubted && s.opt.maxiter == 0
        s.claim = s.best
        s.measured = false
    elseif rt <= rn || (n >= 2 && left <= rn) || (rtol > 0 && left + rn <= rtol * abs(rb))
        s.claim = here
        s.measured = true
        s.doubted = false
    elseif s.ended
        if s.opt.maxiter == 0 && s.best.trunc > 100 * s.best.round && s.best.trunc > 1e-3 * s.at[s.best.b].vary
            s.doubted = true                   # it still changes by more than round-off could
            s.doubt = j + 2 * s.refuted
            s.proof = 0.02
        end
        s.claim = s.best
        s.measured = false
    else
        return false
    end
    s.ask = _WITNESS
    s.a = s.claim.a
    s.b = s.claim.b
    return true
end

"""True when q has been growing as 1/t^order: the function leaps between x and the smallest step."""
function _leaps(s::_Seq, j::Int)
    haskey(s.at, j - 2) || return false
    d1 = s.at[j].q - s.at[j-1].q
    d0 = s.at[j-1].q - s.at[j-2].q
    full = d0 / _ipow(s.opt.factor, s.order)
    return abs(d1) > 100 * s.at[j].noise && abs(d1 - full) <= 0.25 * abs(full)
end

function _tell_level!(s::_Seq, q::_Quotient)
    s.at[s.level] = q
    if s.climbing
        _climbed!(s, s.level)
    else
        _run!(s, s.level)
    end
    return nothing
end

"""The polynomial through q (or the even parts) at the levels a..b at the witness, in (t / t_a)^power."""
function _interpolate(s::_Seq, even::Bool)
    v = _ipow(_PHI, s.power)
    m = s.b - s.a + 1
    node = [_ipow(s.opt.factor, s.power * j) for j in 0:m-1]
    p = [even ? s.at[s.a+j].even : s.at[s.a+j].q for j in 0:m-1]
    for w in 1:m-1, i in 1:m-w
        p[i] = ((v - node[i+w]) * p[i] + (node[i] - v) * p[i+1]) / (node[i] - node[i+w])
    end
    return p[1]
end

function _proportion(v::Float64, e::Float64, q::_Quotient)
    size = max(abs(v), 0.1 * q.vary)
    return size > 0 ? e / size : e > 0 ? Inf : 0.0
end

"""How far the function is, at the witness, from what the table says it is there."""
function _tell_witness!(s::_Seq, off::Float64, noise::Float64)
    c0 = s.claim
    miss = isfinite(off) ? abs(off) : Inf
    qb = s.at[c0.b]
    v = _ipow(_PHI, s.power)
    c = 1.0                                    # what a miss there says of the miss at zero
    for j in c0.a:c0.b
        z = _ipow(s.opt.factor, s.power * (j - c0.a))
        c *= z / abs(v - z)
    end
    w = c * max(0.0, miss - noise - 3 * qb.noise)
    # the truncation of a last row may be small by chance: that of the row before counts too
    if w > _TRUST * ((s.measured ? max(c0.trunc, s.slack) : c0.trunc) + c0.round) ||
       (s.doubted && !(max(miss, c0.trunc) <= s.proof * max(abs(c0.value), 0.1 * qb.vary)))
        s.missed = w
        if s.sure
            _settle!(s)
            return nothing
        end
        e = c0.trunc + c0.round + _TRUST * w
        share = _proportion(c0.value, e, qb)
        if share < s.spare_part
            s.spare_value = c0.value
            s.spare_error = e
            s.spare_part = share
        end
        _refute!(s)
        return nothing
    end
    # the round-off the function's size says, that of x when the witness does not rule it out, what is left of the
    # truncation, and a miss neither explains: the function's own noise
    e = c0.round + c * miss + _TRUST * w + min(s.amp[c0.b-c0.a+1] * qb.grain, 3 * miss)
    if miss > noise + 3 * qb.noise + _TRUST * s.guess / c
        e += 2 * miss
    end
    s.measured || (e = max(e, max(c0.trunc, s.scatter) + c0.round))
    if (!s.sure || e < s.error) && (!s.anchored || abs(c0.value - s.anchor_value) <= _TRUST * (e + s.anchor_error))
        s.value = c0.value
        s.error = e
        s.top = c0.a
        s.limited = c0.trunc <= _TRUST * c0.round
        s.part = _proportion(c0.value, e, qb)
    end
    s.sure = true
    if s.ended || s.doubted || c0.trunc <= c0.round || _TRUST * w <= c0.round ||
       (s.opt.rtol > 0 && s.error <= s.opt.rtol * abs(s.value))
        _settle!(s)
    else
        _run!(s, s.k + 1)
    end
    return nothing
end

"""A number refuted at a large step, yet better than what smaller ones give: the function is noisy."""
function _fall_back!(s::_Seq)
    if s.spare_part < 0.5 && s.spare_part < s.part
        s.value = s.spare_value
        s.error = s.spare_error
        return true
    end
    return false
end

"""Steps this large say nothing of the function at x: they are forgotten, and smaller ones tried."""
function _refute!(s::_Seq)
    next = s.doubted ? s.doubt : s.k + 2 * s.refuted
    s.refuted += 1
    s.bad = max(s.bad, s.best.a)
    if next > s.opt.deepest
        _give_up!(s)
    else
        _start!(s, next)
        _run!(s, next)
    end
    return nothing
end

"""No step agrees with its witness: the last number if it settled all the same, else no error holds."""
function _give_up!(s::_Seq)
    s.ask = _DONE
    (_fall_back!(s) || s.sure) && return nothing
    s.value = s.best.value
    s.error = _TRUST * max(s.best.trunc + s.best.round, s.missed)
    vary = haskey(s.at, s.origin) ? s.at[s.origin].vary : 0.0
    s.error <= 1e-3 * vary || (s.error = Inf)
    return nothing
end

"""Done, unless larger steps could bring the round-off down."""
function _settle!(s::_Seq)
    s.ask = _DONE
    _fall_back!(s) && return nothing
    (s.anchored || s.opt.rtol > 0 || s.top > s.s + 1 || !s.limited) && return nothing
    if s.error > 64 * EPS * max(s.natural, abs(s.value))
        s.anchored = true
        s.anchor_value = s.value
        s.anchor_error = s.error
        s.climbing = true
        s.good = s.s
        _climb!(s, 0.0, s.at[s.s].noise)
    end
    return nothing
end

"""The larger step to try next: where the truncation should be a thousandth of the function."""
function _climb!(s::_Seq, dev::Float64, noise::Float64)
    if noise <= 16 * EPS * max(s.natural, abs(s.anchor_value))
        _resettle!(s, s.good)
        return nothing
    end
    size = noise / (2 * EPS)
    seen = size > 0 ? max(dev, noise) / size : 1.0
    grow = 1.0 / _ipow(s.opt.factor, s.units)
    up = 0
    while seen * grow <= 1e-3 && up < 24
        seen *= grow
        up += 1
    end
    j = s.good - up
    j <= s.bad && (j = s.good - div(s.good - s.bad, 2))
    if j >= s.good || j < -s.opt.highest
        _resettle!(s, s.good)
    elseif haskey(s.at, j)
        _climbed!(s, j)
    else
        s.ask = _LEVEL
        s.level = j
    end
    return nothing
end

function _climbed!(s::_Seq, j::Int)
    q = s.at[j]
    size = q.noise / (2 * EPS)
    dev = abs(q.q - s.anchor_value)
    if !isfinite(q.q) || !(dev <= 0.1 * size + _TRUST * (s.anchor_error + q.noise))
        s.bad = j
        _climb!(s, 0.0, s.at[s.good].noise)
    elseif !(q.noise < 0.5 * s.at[s.good].noise)
        _resettle!(s, s.good)                  # larger steps bring nothing more
    else
        s.good = j
        if dev > 1e-3 * size
            _resettle!(s, j)
        else
            _climb!(s, max(0.0, dev - _TRUST * (s.anchor_error + q.noise)), q.noise)
        end
    end
    return nothing
end

function _resettle!(s::_Seq, from::Int)
    s.climbing = false
    s.ask = _DONE
    if from < s.s
        _start!(s, from)
        _run!(s, from)
    end
    return nothing
end

# -- the points asked for --------------------------------------------------------------------------------------------

"""Some coordinates of a point and where they are moved to; none for the point itself."""
const _Moves = Vector{Tuple{Int,Float64}}
const _HERE = _Moves()

"""
The points the derivatives ask for, each evaluated once, all those of a round together. A point is one of the K points of
the table with some coordinates moved. Coordinates found to act on different outputs (or all of them, when each output
depends on its own input alone) are moved together: they share evaluations.
"""
struct _Points
    ask::Any                                   # of any type, so that the engine is compiled once for every function
    points::Vector{Vector{Float64}}
    diagonal::Bool
    known::Vector{Dict{_Moves,Vector{Float64}}}
    asked::Vector{Vector{_Moves}}
    among::Vector{Set{_Moves}}
    together::Vector{Vector{Int}}              # the group each coordinate is moved with (empty: each on its own)
    spent::Vector{Int}
end

function _points(ask, points::Vector{Vector{Float64}}, diagonal::Bool)
    k = length(points)
    return _Points(ask, points, diagonal, [Dict{_Moves,Vector{Float64}}() for _ in 1:k], [_Moves[] for _ in 1:k],
                   [Set{_Moves}() for _ in 1:k], [Int[] for _ in 1:k], zeros(Int, k))
end

function _want!(p::_Points, c::Int, m::_Moves)
    if !haskey(p.known[c], m) && !(m in p.among[c])
        push!(p.among[c], m)
        push!(p.asked[c], m)
    end
    return nothing
end

function _evaluate!(p::_Points)
    batch = Vector{Float64}[]
    column = Int[]
    names = Vector{_Moves}[]
    for c in eachindex(p.points)
        isempty(p.asked[c]) && continue
        group = p.together[c]
        from = length(names)
        slots = Dict{Tuple{Int,Int},Int}()
        used = Dict{Int,Int}()
        for m in p.asked[c]
            if isempty(group) || length(m) != 1
                push!(names, [m])
                continue
            end
            j = m[1][1]
            turn = get(used, j, 0)
            used[j] = turn + 1
            key = (group[j], turn)
            if haskey(slots, key)
                push!(names[slots[key]], m)
            else
                push!(names, [m])
                slots[key] = length(names)
            end
        end
        for s in from+1:length(names)
            x = copy(p.points[c])
            for m in names[s], (j, v) in m
                x[j] = v
            end
            push!(batch, x)
            push!(column, c)
        end
        p.spent[c] += length(names) - from
        empty!(p.asked[c])
        empty!(p.among[c])
    end
    isempty(batch) && return nothing
    ys = _many(p.ask, batch)
    for (i, y) in enumerate(ys)
        here = p.known[column[i]]
        if y isa Exception                     # not defined there (it must be at the point itself)
            isempty(names[i][1]) && throw(y)
            y = fill(NaN, length(here[_HERE]))
        end
        for m in names[i]
            here[m] = y
        end
    end
    return nothing
end

# -- one input moved at one point --------------------------------------------------------------------------------------

"""The outputs' derivatives of an order (1 or 2) along one input j at one point c."""
mutable struct _Line
    points::_Points
    c::Int
    j::Int
    opt::_Options
    order::Int
    x::Float64
    h::Float64
    method::Int
    side::Int
    probing::Int
    outputs::Vector{Int}
    seqs::Vector{_Seq}
    steep::Vector{Float64}
end

function _line(points::_Points, c::Int, j::Int, opt::_Options, order::Int)
    x = points.points[c][j]
    h = opt.step * abs(x)
    return _Line(points, c, j, opt, order, x, h == 0 ? opt.step : h, opt.method, 0, 0, Int[], _Seq[], Float64[])
end

_place(l::_Line, way::Int, level::Int, witness::Bool) = _Moves([(l.j, l.x + way * l.h * _grid(l.opt, level, witness))])

"""The side it moves to when moved with others."""
_way(l::_Line) = l.method == CENTRAL ? 1 : l.method

"""An output at a point."""
function _out(l::_Line, m::_Moves, i::Int)
    y = l.points.known[l.c][m]
    return y[l.points.diagonal ? l.j : i]
end

function _defined(l::_Line, m::_Moves)
    y = l.points.known[l.c][m]
    return l.points.diagonal ? isfinite(y[l.j]) : all(isfinite, y)
end

function _request_sides!(l::_Line)
    _want!(l.points, l.c, _HERE)
    l.method != BACKWARD && _want!(l.points, l.c, _place(l, 1, l.probing, false))
    l.method != FORWARD && _want!(l.points, l.c, _place(l, -1, l.probing, false))
    return nothing
end

"""Central where the function is defined on both sides, at a smaller step if need be, else the side it has."""
function _decide!(l::_Line)
    l.opt.method != AUTO && return true
    if !_defined(l, _HERE)
        l.method = CENTRAL
        return true
    end
    p = _defined(l, _place(l, 1, l.probing, false))
    m = _defined(l, _place(l, -1, l.probing, false))
    if p && m
        l.method = CENTRAL
        return true
    end
    l.side == 0 && (l.side = p ? FORWARD : m ? BACKWARD : 0)
    if l.probing < 3 || (l.side == 0 && l.probing < 20)
        l.probing += 1
        return false
    end
    l.method = l.side != 0 ? l.side : CENTRAL
    l.side != 0 && (l.probing = 0)
    return true
end

function _begin!(l::_Line, on::Vector{Int})
    l.outputs = on
    scale = _ipow(max(abs(l.x), 1.0), l.order)
    l.seqs = _Seq[]
    for i in on
        f0 = _out(l, _HERE, i)
        s = _Seq(l.method == CENTRAL ? 2 : 1, l.order, l.opt, abs(f0) / scale, l.probing)
        isfinite(f0) || (s.ask = _DONE)
        push!(l.seqs, s)
    end
    l.steep = zeros(length(on))
    return nothing
end

function _needs(l::_Line, level::Int, witness::Bool)
    if l.method == CENTRAL
        witness && l.order == 1 && return [_place(l, 1, level, true)]
        return [_place(l, 1, level, witness), _place(l, -1, level, witness)]
    end
    l.order == 1 && return [_place(l, l.method, level, witness)]
    return [_place(l, l.method, level, witness), _place(l, l.method, level - 1, witness)]
end

function _request!(l::_Line)
    for s in l.seqs
        s.ask == _DONE && continue
        witness = s.ask == _WITNESS
        for m in _needs(l, witness ? s.a : s.level, witness)
            _want!(l.points, l.c, m)
        end
    end
    return nothing
end

"""Tells the extrapolations all that is known; true when they are done."""
function _advance!(l::_Line)
    done = true
    known = l.points.known[l.c]
    for (n, s) in enumerate(l.seqs)
        while s.ask != _DONE
            witness = s.ask == _WITNESS
            level = witness ? s.a : s.level
            needs = _needs(l, level, witness)
            if !all(m -> haskey(known, m), needs)
                done = false
                break
            end
            if !witness
                _tell_level!(s, _quotient!(l, level, false, n))
            elseif l.order == 1 && l.method == CENTRAL
                # one point is enough: the odd and the even part of the table are both held to it
                f0 = _out(l, _HERE, l.outputs[n])
                ft = _out(l, needs[1], l.outputs[n])
                t = needs[1][1][2] - l.x
                _tell_witness!(s, (ft - f0) / t - _interpolate(s, false) - 0.5 * t * _interpolate(s, true),
                               2 * EPS * (abs(ft) + abs(f0)) / t)
            else
                q = _quotient!(l, level, true, n)
                _tell_witness!(s, q.q - _interpolate(s, false), q.noise)
            end
        end
    end
    return done
end

function _quotient!(l::_Line, level::Int, witness::Bool, n::Int)
    i = l.outputs[n]
    x = l.x
    f0 = _out(l, _HERE, i)
    if l.method == CENTRAL
        up = _place(l, 1, level, witness)
        down = _place(l, -1, level, witness)
        hp = up[1][2] - x
        hm = x - down[1][2]
        fp = _out(l, up, i)
        fm = _out(l, down, i)
        second = 2 * ((fp - f0) / hp - (f0 - fm) / hm) / (hp + hm)
        slope = 0.5 * (abs(fp - f0) / hp + abs(f0 - fm) / hm)
        slope > l.steep[n] && (l.steep[n] = slope)
        grain = 2 * EPS * abs(x) * l.steep[n]
        if l.order == 1
            span = hp + hm
            return _Quotient((fp - fm) / span, 2 * EPS * (abs(fp) + abs(fm)) / span, grain / span, slope, second)
        end
        return _Quotient(second, 4 * EPS * (abs(fp) / hp + abs(f0) * (1 / hp + 1 / hm) + abs(fm) / hm) / (hp + hm),
                         2 * grain / (hp * hm), 4 * slope / (hp + hm), 0.0)
    end
    near = _place(l, l.method, level, witness)
    h1 = near[1][2] - x
    f1 = _out(l, near, i)
    g1 = (f1 - f0) / h1
    n1 = 2 * EPS * (abs(f1) + abs(f0)) / abs(h1)
    s1 = 2 * EPS * abs(x) * abs(g1) / abs(h1)
    l.order == 1 && return _Quotient(g1, n1, s1, abs(g1), 0.0)
    far = _place(l, l.method, level - 1, witness)
    h2 = far[1][2] - x
    f2 = _out(l, far, i)
    g2 = (f2 - f0) / h2
    n2 = 2 * EPS * (abs(f2) + abs(f0)) / abs(h2)
    return _Quotient(2 * (g2 - g1) / (h2 - h1), 2 * (n1 + n2) / abs(h2 - h1), 4 * s1 / abs(h2 - h1),
                     2 * (abs(g1) + abs(g2)) / abs(h2 - h1), 0.0)
end

# -- first derivatives -----------------------------------------------------------------------------------------------

"""
The derivatives of every output along every input at one point (or, when each output depends on its own input alone, the
diagonal of an order). The first steps tell which outputs each input acts on; inputs that share none are moved together
from then on, and the result is held to the function along a direction that moves them all.
"""
mutable struct _Slopes
    points::_Points
    c::Int
    opt::_Options
    order::Int
    n::Int
    inputs::Vector{Int}
    explore::Bool
    lines::Vector{_Line}
    open::Vector{_Line}
    phase::Symbol
    packed::Bool
    up::_Moves
    down::_Moves
end

function _slopes(points::_Points, c::Int, opt::_Options, order::Int)
    n = length(points.points[c])
    inputs = [j for j in 1:n if opt.mask === nothing || opt.mask[j]]
    explore = opt.explore && order == 1 && !points.diagonal && length(inputs) > 2
    t = _Slopes(points, c, opt, order, n, inputs, explore, _Line[], _Line[], :sides, false, _HERE, _HERE)
    _begin!(t)
    return t
end

function _begin!(t::_Slopes)
    t.lines = [_line(t.points, t.c, j, t.opt, t.order) for j in t.inputs]
    t.phase = :sides
    t.open = copy(t.lines)
    t.packed = false
    t.points.diagonal && (t.points.together[t.c] = ones(Int, t.n))
    return nothing
end

function _request!(t::_Slopes)
    _want!(t.points, t.c, _HERE)
    if t.phase == :sides
        foreach(_request_sides!, t.open)
    elseif t.phase == :steps
        foreach(_request!, t.open)
    else
        _want!(t.points, t.c, t.up)
        _want!(t.points, t.c, t.down)
    end
    return nothing
end

function _advance!(t::_Slopes)
    f0 = t.points.known[t.c][_HERE]
    if t.phase == :sides
        filter!(l -> !_decide!(l), t.open)
        isempty(t.open) || return false
        on = [t.points.diagonal ? [1] : collect(1:length(f0)) for _ in t.lines]
        t.explore && length(f0) > 1 && t.points.ask.whole !== true && (on = _pack!(t, f0, on))
        for (l, outputs) in zip(t.lines, on)
            _begin!(l, outputs)
        end
        t.phase = :steps
        t.open = copy(t.lines)
    end
    if t.phase == :steps
        filter!(l -> !_advance!(l), t.open)
        isempty(t.open) || return false
        t.packed || return true
        # a small move of every input at once, and the opposite one
        t.phase = :audit
        t.up = [(l.j, l.x + l.h * _grid(l.opt, isempty(l.seqs) ? 0 : l.seqs[1].top, false) / 1024) for l in t.lines]
        t.down = [(l.j, l.x - (v - l.x)) for ((_, v), l) in zip(t.up, t.lines)]
        return false
    end
    _agrees(t, f0) && return true
    # the inputs are not as independent as their first steps said: again, each on its own
    t.points.together[t.c] = Int[]
    empty!(t.points.known[t.c])
    t.points.known[t.c][_HERE] = f0
    t.explore = false
    _begin!(t)
    return false
end

"""Inputs acting on no common output put in one group, the first that takes them; the outputs each then gives."""
function _pack!(t::_Slopes, f0, on)
    known = t.points.known[t.c]
    acts = Vector{Int}[]
    groups = Set{Int}[]
    group = ones(Int, t.n)
    for l in t.lines
        yp = get(known, _place(l, 1, 0, false), nothing)
        ym = get(known, _place(l, -1, 0, false), nothing)
        some = [i for i in eachindex(f0) if (yp !== nothing && yp[i] != f0[i]) || (ym !== nothing && ym[i] != f0[i])]
        push!(acts, some)
        g = 1
        while g <= length(groups) && any(in(groups[g]), some)
            g += 1
        end
        g > length(groups) && push!(groups, Set{Int}())
        union!(groups[g], some)
        group[l.j] = g
    end
    length(groups) == length(t.lines) && return on
    t.packed = true
    t.points.together[t.c] = group
    return acts
end

function _agrees(t::_Slopes, f0)
    yp = t.points.known[t.c][t.up]
    ym = t.points.known[t.c][t.down]
    seen = zeros(length(f0))
    size = zeros(length(f0))
    for (l, (_, v)) in zip(t.lines, t.up), (s, i) in zip(l.seqs, l.outputs)
        move = s.value * 2 * (v - l.x)
        seen[i] += move
        size[i] += abs(move)
    end
    for i in eachindex(f0)
        if isfinite(yp[i]) && isfinite(ym[i]) && isfinite(seen[i]) &&
           abs(yp[i] - ym[i] - seen[i]) > 1e-4 * size[i] + 64 * EPS * (abs(yp[i]) + abs(ym[i]))
            return false
        end
    end
    return true
end

function _result(t::_Slopes)
    f0 = t.points.known[t.c][_HERE]
    value = zeros(length(f0), t.points.diagonal ? 1 : t.n)
    err_ = zero(value)
    for l in t.lines
        if t.points.diagonal
            value[l.j, 1] = l.seqs[1].value
            err_[l.j, 1] = l.seqs[1].error
            continue
        end
        if t.packed                            # an output no step moved: zero, to its round-off
            for i in eachindex(f0)
                err_[i, l.j] = 2 * EPS * abs(f0[i]) / l.h
            end
        end
        for (s, i) in zip(l.seqs, l.outputs)
            value[i, l.j] = s.value
            err_[i, l.j] = s.error
        end
    end
    return value, err_
end

# -- second derivatives ----------------------------------------------------------------------------------------------

"""A mixed second derivative, from the points where two inputs move together and those where each moves alone."""
struct _Pair
    points::_Points
    c::Int
    one::_Line
    two::_Line
    f0::Float64
    central::Bool
    seq::_Seq
end

function _pair(points::_Points, c::Int, one::_Line, two::_Line, opt::_Options)
    f0 = points.known[c][_HERE][1]
    central = one.method == CENTRAL && two.method == CENTRAL
    natural = abs(f0) / (max(abs(one.x), 1.0) * max(abs(two.x), 1.0))
    return _Pair(points, c, one, two, f0, central, _Seq(central ? 2 : 1, 2, opt, natural, 0))
end

"""What is asked: both moved, the one alone, the other alone, on each side."""
function _needs(p::_Pair)
    s = p.seq
    witness = s.ask == _WITNESS
    level = witness ? s.a : s.level
    sides = p.central ? [(1, 1), (-1, -1)] : [(_way(p.one), _way(p.two))]
    out = NTuple{3,_Moves}[]
    for (si, sj) in sides
        mi = _place(p.one, si, p.one.seqs[1].top + level, witness)
        mj = _place(p.two, sj, p.two.seqs[1].top + level, witness)
        push!(out, (vcat(mi, mj), mi, mj))
    end
    return out
end

function _request!(p::_Pair)
    for triple in _needs(p), m in triple
        _want!(p.points, p.c, m)
    end
    return nothing
end

function _advance!(p::_Pair)
    s = p.seq
    known = p.points.known[p.c]
    while s.ask != _DONE
        triples = _needs(p)
        for triple in triples, m in triple
            haskey(known, m) || return false
        end
        q = noise = grain = vary = 0.0
        for (both, one, two) in triples
            hh = (one[1][2] - p.one.x) * (two[1][2] - p.two.x)
            fb, fi, fj = known[both][1], known[one][1], known[two][1]
            part = (fb - fi - fj + p.f0) / hh
            q += part
            vary += abs(part)
            noise += 2 * EPS * (abs(fb) + abs(fi) + abs(fj) + abs(p.f0)) / abs(hh)
            grain += 4 * EPS * (abs(p.one.x) * p.one.steep[1] + abs(p.two.x) * p.two.steep[1]) / abs(hh)
        end
        m = length(triples)
        if s.ask == _WITNESS
            _tell_witness!(s, q / m - _interpolate(s, false), noise / m)
        else
            _tell_level!(s, _Quotient(q / m, noise / m, grain / m, vary / m, 0.0))
        end
    end
    return true
end

"""
The second derivatives of a function to one number at one point. Each input first, on its own, which gives its scale; then
which inputs interact at all: f(A and B moved) - f(A moved) - f(B moved) + f is zero when no input of A interacts with one
of B, so halves are tested against halves and only those that do interact are split further. Pairs that interact get their
own extrapolation; the others are zero, which one more point, all inputs moved, confirms.
"""
mutable struct _Curves
    points::_Points
    c::Int
    opt::_Options
    n::Int
    lines::Vector{_Line}
    open::Vector{_Line}
    phase::Symbol
    tests::Vector{Tuple{Vector{Int},Vector{Int}}}
    coupled::Vector{Tuple{Int,Int}}
    pairs::Vector{Tuple{Int,Int}}
    found::Vector{_Pair}
    left::Vector{_Pair}
    audit::Vector{Vector{Int}}
end

function _curves(points::_Points, c::Int, opt::_Options)
    n = length(points.points[c])
    lines = _Line[_line(points, c, j, opt, 2) for j in 1:n if opt.mask === nothing || opt.mask[j]]
    return _Curves(points, c, opt, n, lines, copy(lines), :sides, Tuple{Vector{Int},Vector{Int}}[], Tuple{Int,Int}[],
                      Tuple{Int,Int}[], _Pair[], _Pair[], Vector{Int}[])
end

"""Some of the inputs moved together, each by its own scale."""
function _moved(t::_Curves, some::Vector{Int}, witness::Bool)
    moves = _Moves()
    for a in sort(some)
        l = t.lines[a]
        append!(moves, _place(l, _way(l), l.seqs[1].top, witness))
    end
    return moves
end

function _request!(t::_Curves)
    _want!(t.points, t.c, _HERE)
    if t.phase == :sides
        foreach(_request_sides!, t.open)
    elseif t.phase == :steps
        foreach(_request!, t.open)
    elseif t.phase == :tests
        for (one, two) in t.tests
            _want!(t.points, t.c, _moved(t, vcat(one, two), false))
            _want!(t.points, t.c, _moved(t, one, false))
            _want!(t.points, t.c, _moved(t, two, false))
        end
    elseif t.phase == :audit
        for some in t.audit
            _want!(t.points, t.c, _moved(t, some, true))
        end
    else
        foreach(_request!, t.left)
    end
    return nothing
end

"""True when f moved by all the parts at once is the sum of what each does, to round-off."""
function _apart(t::_Curves, total::Float64, parts)
    f0 = t.points.known[t.c][_HERE][1]
    rest = total - f0
    size = abs(total) + abs(f0)
    for p in parts
        rest -= p - f0
        size += abs(p) + abs(f0)
    end
    return abs(rest) <= 16 * EPS * size
end

_split(some::Vector{Int}) = (h = div(length(some), 2); (some[1:h], some[h+1:end]))

function _halves!(t::_Curves, some::Vector{Int})
    if length(some) > 1
        one, two = _split(some)
        push!(t.tests, (one, two))
        _halves!(t, one)
        _halves!(t, two)
    end
    return nothing
end

_every(t::_Curves) = [(a, b) for a in 1:length(t.lines) for b in a+1:length(t.lines)]

function _advance!(t::_Curves)
    known = t.points.known[t.c]
    if t.phase == :sides
        filter!(l -> !_decide!(l), t.open)
        isempty(t.open) || return false
        length(known[_HERE]) == 1 || throw(ArgumentError("a Hessian needs a function to one number"))
        for l in t.lines
            _begin!(l, [1])
        end
        t.phase = :steps
        t.open = copy(t.lines)
    end
    if t.phase == :steps
        filter!(l -> !_advance!(l), t.open)
        isempty(t.open) || return false
        if t.opt.explore
            _halves!(t, collect(1:length(t.lines)))
            t.phase = :tests
        else
            _couple!(t, _every(t))
        end
    end
    t.phase == :tests && !_explored!(t) && return false
    if t.phase == :audit
        at = Float64[]
        for some in t.audit
            y = get(known, _moved(t, some, true), nothing)
            y === nothing && return false
            push!(at, y[1])
        end
        _couple!(t, _apart(t, at[1], at[2:end]) ? t.coupled : _every(t))
    end
    filter!(p -> !_advance!(p), t.left)
    return isempty(t.left)
end

"""The tests whose points are known, the halves that interact split; true when none is left."""
function _explored!(t::_Curves)
    known = t.points.known[t.c]
    while true
        later = Tuple{Vector{Int},Vector{Int}}[]
        now = Tuple{Vector{Int},Vector{Int}}[]
        for (one, two) in t.tests
            both = get(known, _moved(t, vcat(one, two), false), nothing)
            f1 = get(known, _moved(t, one, false), nothing)
            f2 = get(known, _moved(t, two, false), nothing)
            if both === nothing || f1 === nothing || f2 === nothing
                push!(later, (one, two))
            elseif !_apart(t, both[1], (f1[1], f2[1]))
                if length(one) == 1 && length(two) == 1
                    push!(t.coupled, (one[1], two[1]))
                elseif length(one) >= length(two)
                    p, q = _split(one)
                    push!(now, (p, two), (q, two))
                else
                    p, q = _split(two)
                    push!(now, (one, p), (one, q))
                end
            end
        end
        t.tests = vcat(later, now)
        isempty(now) && break
    end
    isempty(t.tests) || return false
    # inputs that interact, directly or through others, go together
    sort!(t.coupled)
    family = collect(1:length(t.lines))
    for (a, b) in t.coupled
        low, high = minmax(family[a], family[b])
        replace!(family, high => low)
    end
    families = [findall(==(f), family) for f in 1:length(family) if f in family]
    if length(families) > 1
        t.audit = vcat([collect(1:length(family))], families)
        t.phase = :audit
    else
        _couple!(t, t.coupled)
    end
    return true
end

function _couple!(t::_Curves, pairs)
    t.pairs = pairs
    t.found = _Pair[_pair(t.points, t.c, t.lines[a], t.lines[b], t.opt) for (a, b) in pairs]
    t.left = copy(t.found)
    t.phase = :pairs
    return nothing
end

function _result(t::_Curves)
    value = zeros(t.n, t.n)
    err_ = zeros(t.n, t.n)
    f0 = abs(t.points.known[t.c][_HERE][1])
    for (a, one) in enumerate(t.lines)
        s = one.seqs[1]
        value[one.j, one.j] = s.value
        err_[one.j, one.j] = s.error
        for two in t.lines[a+1:end]
            hh = one.h * _grid(t.opt, s.top, false) * two.h * _grid(t.opt, two.seqs[1].top, false)
            err_[one.j, two.j] = err_[two.j, one.j] = 64 * EPS * f0 / hh
        end
    end
    for ((a, b), p) in zip(t.pairs, t.found)
        i, j = t.lines[a].j, t.lines[b].j
        value[i, j] = value[j, i] = p.seq.value
        err_[i, j] = err_[j, i] = p.seq.error
    end
    return value, err_
end

# -- every point of a table ------------------------------------------------------------------------------------------

"""Every point's derivatives: (value, error, outputs at the point, evaluations) of each."""
function _solve(ask, points::Vector{Vector{Float64}}, opt::_Options, order::Int)
    opt.mask !== nothing && any(p -> length(p) != length(opt.mask), points) &&
        throw(ArgumentError("the mask must have one entry per input"))
    out = Tuple{Matrix{Float64},Matrix{Float64},Vector{Float64},Int}[]
    for first in 1:_CHUNK:length(points)
        pool = _points(ask, points[first:min(end, first + _CHUNK - 1)], opt.diagonal)
        tasks = [order == 2 && !opt.diagonal ? _curves(pool, c, opt) : _slopes(pool, c, opt, order) for c in eachindex(pool.points)]
        active = copy(tasks)
        while !isempty(active)
            foreach(_request!, active)
            _evaluate!(pool)
            if opt.diagonal
                all(c -> length(pool.known[c][_HERE]) == length(pool.points[c]), eachindex(pool.points)) ||
                    throw(ArgumentError("a diagonal derivative needs as many outputs as inputs"))
            end
            filter!(t -> !_advance!(t), active)
        end
        for (c, t) in enumerate(tasks)
            value, err_ = _result(t)
            push!(out, (value, err_, pool.known[c][_HERE], pool.spent[c]))
        end
    end
    return out
end

"""True for what a function raises where it is not defined."""
_undefined(e) = e isa Union{DomainError,DivideError,OverflowError,InexactError}

"""A function of a vector of Float64 to a vector of Float64, asked one point at a time."""
struct _Plain
    f::Any
    whole::Bool
end

_Plain(f) = _Plain(f, false)

function _many(a::_Plain, batch)
    return Any[try
        a.f(p)
    catch e
        _undefined(e) || rethrow()
        e
    end for p in batch]
end

"""value[i, j] = ∂f_i/∂x_j (a diagonal result has one column), its error and the calls, f on vectors of Float64."""
function _derivative_matrix(f, x::Vector{Float64}, opt::_Options)
    value, err_, _, calls = _solve(_Plain(f), [copy(x)], opt, 1)[1]
    return value, err_, calls
end

"""The second derivatives of a function of a vector of Float64 to one, their errors and the calls."""
function _hessian(f, x::Vector{Float64}, opt::_Options)
    value, err_, _, calls = _solve(_Plain(v -> Float64[f(v)]), [copy(x)], _with_diagonal(opt, false), 2)[1]
    return value, err_, calls
end

function _flatten_output!(out, y)
    if y isa Real
        push!(out, Float64(y))
    elseif y isa AbstractMatrix
        for i in 1:size(y, 1), j in 1:size(y, 2)
            _flatten_output!(out, y[i, j])
        end
    else
        for t in y
            _flatten_output!(out, t)
        end
    end
    return out
end

_is_points(x) = x isa AbstractMatrix || (x isa AbstractVector && !isempty(x) && first(x) isa AbstractVector)

"""
The user's function behind one face: a batch of points to the outputs of each, or to the error it raised there. Given a
table, it tries the function on the whole batch at once, the points as the columns of a matrix: kept when that gives, for
two points, what the function gives of them alone. The function's type is left out of it: nothing here is compiled again
for another function.
"""
mutable struct _Asker
    f::Any
    args::Any
    scalar_in::Bool
    whole::Union{Nothing,Bool}
    scalar_out::Union{Nothing,Bool}
    calls::Int
end

_Asker(f, x, args, whole) = _Asker(f, args, x isa Real, whole === nothing ? (_is_points(x) ? nothing : false) : Bool(whole),
                                   nothing, 0)

function _alone(a::_Asker, p)
    a.calls += 1
    try
        y = a.f(a.scalar_in ? p[1] : copy(p), a.args...)
        a.scalar_out === nothing && (a.scalar_out = y isa Real)
        return _flatten_output!(Float64[], y)
    catch e
        _undefined(e) || rethrow()
        return e
    end
end

"""The whole batch in one call, and whether each point gives a number."""
function _all_at_once(a::_Asker, batch)
    n = length(batch)
    table = reduce(hcat, batch)
    a.calls += 1
    y = a.f(a.scalar_in ? vec(table) : table, a.args...)
    if y isa AbstractVector{<:Real} && length(y) == n
        return Any[Float64[v] for v in y], true
    elseif y isa AbstractMatrix && size(y, 2) == n
        return Any[Float64[v for v in view(y, :, c)] for c in 1:n], false
    elseif y isa Union{AbstractVector,Tuple} && all(r -> r isa AbstractVector && length(r) == n, y)
        return Any[Float64[r[c] for r in y] for c in 1:n], false
    end
    throw(ArgumentError("a function of a table of $n points must return that many columns"))
end

function _alike(a, b)
    length(a) == length(b) || return false
    return all(isequal(s, t) || s == t || abs(s - t) <= 1e-12 * max(abs(s), abs(t)) for (s, t) in zip(a, b))
end

function _many(a::_Asker, batch)
    if a.whole === nothing
        a.whole = false
        if length(batch) > 2
            one, last_ = _alone(a, batch[1]), _alone(a, batch[end])
            if one isa Vector && last_ isa Vector
                try
                    ys, _ = _all_at_once(a, batch)
                    a.whole = _alike(ys[1], one) && _alike(ys[end], last_)
                    a.whole && return ys
                catch                          # it takes one point at a time
                    a.whole = false
                end
            end
            return vcat(Any[one], Any[_alone(a, p) for p in batch[2:end-1]], Any[last_])
        end
    end
    a.whole || return Any[_alone(a, p) for p in batch]
    ys, scalar_out = _all_at_once(a, batch)
    a.scalar_out === nothing && (a.scalar_out = scalar_out)
    return ys
end

"""(value, error, f(x), evaluations) at x, or at each point of the table x; the function as it was asked."""
function _differentiate(f, x, args, order, kw)
    opt = _options(; kw...)
    if _is_points(x)
        m = _mat(x)
        points = [m[:, c] for c in 1:size(m, 2)]
    else
        points = [x isa Real ? [Float64(x)] : _vec(x)]
    end
    ask = _Asker(f, x, args, opt.vectorized)
    return _solve(ask, points, opt, order), ask, opt
end

"""What was found at one point, or the vector of it at each point of a table."""
function _shaped(found, x, shape)
    solved, ask, _ = found
    _is_points(x) || return (value = shape(solved[1][1]), error = shape(solved[1][2]), calls = ask.calls)
    return [(value = shape(value), error = shape(err_), calls = spent) for (value, err_, _, spent) in solved]
end

"""f of a vector of Float64 to a vector of Float64, and what the shapes were."""
function _wrap(f, x, args)
    scalar_in = x isa Real
    state = Ref{Union{Nothing,Bool}}(nothing)
    g = function (xl)
        y = f(scalar_in ? xl[1] : copy(xl), args...)
        state[] === nothing && (state[] = y isa Real)
        return _flatten_output!(Float64[], y)
    end
    xv = scalar_in ? [Float64(x)] : _vec(x)
    return g, xv, scalar_in, state
end

function _shape(value, scalar_in, scalar_out, diagonal)
    if diagonal
        v = value[:, 1]
        return scalar_in ? v[1] : v
    elseif scalar_in && scalar_out
        return value[1, 1]
    elseif scalar_in
        return value[:, 1]
    elseif scalar_out
        return value[1, :]
    end
    return value
end

"""
    derivative(f, x, args...; method=:auto, rtol=0.0, maxiter=0, maxorder=3, step=(0.25, 0.5), diagonal=false, mask=nothing,
               vectorized=nothing, explore=true)

The derivatives of f(x, args...) at x and their errors: (value, error, calls). value is a number, a vector or the matrix
value[i, j] = ∂f_i/∂x_j, by the shapes of x and f(x). An x of shape (N, K) is a table of K points and gives the vector of
the K results; when f works on such a table as a whole (f(X) = X[1, :] .* X[2, :]), it is called with whole tables, a few
times whatever K, else point by point.

The steps look for the function's own scale, and every result is checked against the function at a point the extrapolation
did not use: an error of Inf says no step agreed with it (a kink, an infinite slope). maxiter is the most steps of an
extrapolation (0: as many as it takes); vectorized says whether f takes tables (nothing: found out); explore=false does
not look for inputs that act on different outputs, which are otherwise moved together.
"""
function derivative(f, x, args...; kw...)
    found = _differentiate(f, x, args, 1, kw)
    ask, opt = found[2], found[3]
    return _shaped(found, x, v -> _shape(v, ask.scalar_in, ask.scalar_out === true, opt.diagonal))
end

_table_only(xs) = _is_points(xs) || throw(ArgumentError("xs must be a table: N rows of K numbers"))

"""The derivative matrix at each of the K columns of xs, an N x K table: what derivative gives of it."""
function derivative_each(f, xs, args...; kw...)
    _table_only(xs)
    return derivative(f, xs, args...; kw...)
end

"""The gradient of a function to one number: (value, error, calls); at each point of an x of shape (N, K)."""
function gradient(f, x, args...; kw...)
    return _shaped(_differentiate(f, x, args, 1, kw), x, v -> v[1, :])
end

"""The gradient at each of the K columns of xs, an N x K table: what gradient gives of it."""
function gradient_each(f, xs, args...; kw...)
    _table_only(xs)
    return gradient(f, xs, args...; kw...)
end

"""
The Hessian matrix H[i, j] = ∂²f/∂x_i∂x_j of a function to one number, with errors: (value, error, calls).

It is found as first derivatives are, with the options of derivative: at the function's own scale, checked, central or
one-sided. Which variables interact is found first, with few evaluations: only those get a mixed derivative. An x of shape
(N, K) gives the vector of the Hessians at its K points; with diagonal=true, f works element by element and its second
derivative at every element is found in one sweep.
"""
function hessian(f, x, args...; kw...)
    found = _differentiate(f, x, args, 2, kw)
    ask, opt = found[2], found[3]
    return _shaped(found, x, v -> ask.scalar_in ? v[1, 1] : opt.diagonal ? v[:, 1] : v)
end

"""The Hessian at each of the K columns of xs, an N x K table: what hessian gives of it."""
function hessian_each(f, xs, args...; kw...)
    _table_only(xs)
    return hessian(f, xs, args...; kw...)
end

"""The second derivative of a function of one number, and its error: (value, error, calls), as hessian finds it."""
second_derivative(f, x::Number, args...; kw...) = hessian(f, x, args...; kw...)

"""The second derivative of every f_i along its own x_i, f working element by element, in one sweep."""
second_derivatives(f, x, args...; kw...) = hessian(f, x, args...; kw..., diagonal=true)

"""J C J', a zero of C keeping a NaN of J out."""
function _carry(j, c)
    m = size(j, 1)
    n = size(c, 1)
    out = zeros(m, m)
    for a in 1:m, b in a:m
        s = 0.0
        for p in 1:n, q in 1:n
            c[p, q] == 0 && continue
            s += j[a, p] * c[p, q] * j[b, q]
        end
        out[a, b] = s
        out[b, a] = s
    end
    return out
end

"""A covariance from a number (n = 1), a vector of variances or a matrix."""
function _cov_of(cov, n)
    cov isa Real && return fill(Float64(cov), 1, 1)
    if cov isa AbstractMatrix || (cov isa AbstractVector && !isempty(cov) && first(cov) isa AbstractVector)
        c = _mat(cov)
        size(c) == (n, n) || throw(ArgumentError("the covariance must be $n x $n (cov_from_corr makes it from errors)"))
        return c
    end
    d = _vec(cov)
    c = zeros(length(d), length(d))
    for i in eachindex(d)
        c[i, i] = d[i]
    end
    return c
end

function _diag_matrix(value, n)
    jm = zeros(size(value, 1), n)
    for i in 1:size(value, 1)
        jm[i, i] = value[i, 1]
    end
    return jm
end

_propagated(y, c, scalar_out) = scalar_out ? (y = y[1], cov = c[1, 1]) : (y = y, cov = c)

"""
    propagate(f, x, cov, args...; options of derivative)

First order: y = f(x) and cov(y) = J cov(x) J', J the matrix of derivatives computed numerically. cov is a matrix, a
vector of variances, or a number for a number x. (y, cov): numbers when f(x) is a number. An x of shape (N, K) is a table
of K points: the vector of the K results, cov being that of every point or a vector of K covariance matrices
(cov_from_corr makes them from a table of errors).
"""
function propagate(f, x, cov, args...; kw...)
    solved, ask, opt = _differentiate(f, x, args, 1, kw)
    each = _is_points(x) && cov isa AbstractVector && !isempty(cov) && first(cov) isa AbstractMatrix
    each && !(length(cov) in (1, length(solved))) &&
        throw(ArgumentError("$(length(cov)) covariances for $(length(solved)) points"))
    out = map(enumerate(solved)) do (k, (value, _, y, _))
        n = opt.diagonal ? length(y) : size(value, 2)
        c = _cov_of(each ? cov[length(cov) == 1 ? 1 : k] : cov, n)
        jm = opt.diagonal ? _diag_matrix(value, n) : value
        _propagated(y, _carry(jm, c), ask.scalar_out === true)
    end
    return _is_points(x) ? out : out[1]
end

"""First order at each of the K columns of xs, an N x K table: what propagate gives of it."""
function propagate_each(f, xs, cov, args...; kw...)
    _table_only(xs)
    return propagate(f, xs, cov, args...; kw...)
end

"""Second order, for normal inputs: the mean of f moves by tr(H_a C)/2 and the covariance gains tr(H_a C H_b C)/2."""
function propagate_second_order(f, x, cov, args...; kw...)
    g, xv, scalar_in, state = _wrap(f, x, args)
    n = length(xv)
    c = _cov_of(cov, n)
    opt = _options(; kw...)
    y = g(copy(xv))
    value, err_, calls = _derivative_matrix(g, xv, opt)
    jm = opt.diagonal ? _diag_matrix(value, n) : value
    first_ = _carry(jm, c)
    m = length(y)
    y2 = copy(y)
    hc = Matrix{Float64}[]
    for a in 1:m
        h = _hessian(v -> g(v)[a], xv, opt)[1]
        hca = _matmul(h, c)
        push!(hc, hca)
        tr = 0.0
        for i in 1:n
            tr += hca[i, i]
        end
        y2[a] += 0.5 * tr
    end
    cc = copy(first_)
    for a in 1:m, b in a:m
        tr = 0.0
        for i in 1:n, k in 1:n
            tr += hc[a][i, k] * hc[b][k, i]
        end
        cc[a, b] += 0.5 * tr
        cc[b, a] = cc[a, b]
    end
    return _propagated(y2, cc, state[] === true)
end

function _factor(cov)
    l = _cholesky(cov)
    l !== nothing && return l
    top = 0.0
    for i in 1:size(cov, 1)
        top = max(top, abs(cov[i, i]))
    end
    jitter = top > 0 ? top * 1e-14 : 1e-300
    t = 0
    while t < 20 && l === nothing
        c = copy(cov)
        for i in 1:size(c, 1)
            c[i, i] += jitter
        end
        l = _cholesky(c)
        t += 1
        jitter *= 10
    end
    l === nothing && throw(ArgumentError("the covariance is not positive semi-definite"))
    return l
end

"""
    propagate_mc(f, x, cov, n=100000, seed=1, args=())

By sampling: x drawn n times from the normal distribution of mean x and covariance cov (seeded).
(mean, cov, quantiles [15.87 %, 50 %, 84.13 %] of each output, samples).
"""
function propagate_mc(f, x, cov, n=100000, seed=1, args=())
    n >= 2 || throw(ArgumentError("at least 2 samples"))
    g, xv, scalar_in, state = _wrap(f, x, Tuple(args))
    d = length(xv)
    l = _factor(_cov_of(cov, d))
    rng = Rng(seed)
    ys = zeros(0, 0)
    for s in 1:n
        z = [normal(rng) for _ in 1:d]
        xs = copy(xv)
        for i in 1:d
            v = 0.0
            for k in 1:i
                v += l[i, k] * z[k]
            end
            xs[i] += v
        end
        y = g(xs)
        s == 1 && (ys = zeros(length(y), n))
        for a in eachindex(y)
            ys[a, s] = y[a]
        end
    end
    m = size(ys, 1)
    mn = zeros(m)
    for a in 1:m
        s = 0.0
        for k in 1:n
            s += ys[a, k]
        end
        mn[a] = s / n
    end
    c = zeros(m, m)
    for a in 1:m, b in a:m
        s = 0.0
        for k in 1:n
            s += (ys[a, k] - mn[a]) * (ys[b, k] - mn[b])
        end
        c[a, b] = s / (n - 1)
        c[b, a] = c[a, b]
    end
    q = zeros(m, 3)
    for a in 1:m
        srt = sort(ys[a, :])
        q[a, 1] = quantile_sorted(srt, 0.15865525393145707)
        q[a, 2] = quantile_sorted(srt, 0.5)
        q[a, 3] = quantile_sorted(srt, 0.8413447460685429)
    end
    state[] === true && return (mean = mn[1], cov = c[1, 1], quantiles = q[1, :], samples = n)
    return (mean = mn, cov = c, quantiles = q, samples = n)
end

# ====================================================================================================================
# Descriptive statistics
# ====================================================================================================================

function _check(x, w)
    (x === nothing || length(x) == 0) && throw(ArgumentError("no values"))
    (w !== nothing && length(w) != length(x)) && throw(ArgumentError("one weight per value"))
end

_ones(n) = fill(1.0, n)

"""The effective number of entries of weights: (Σw)² / Σw²."""
function n_eff(w)
    w = _vec(w)
    s = 0.0
    s2 = 0.0
    for v in w
        s += v
        s2 += v * v
    end
    return s2 > 0 ? s * s / s2 : 0.0
end

function _wmean(x, w)
    sw = 0.0
    swx = 0.0
    for i in eachindex(x)
        sw += w[i]
        swx += w[i] * x[i]
    end
    return swx / sw
end

function _moment(x, w, m, k)
    sw = 0.0
    s = 0.0
    for i in eachindex(x)
        d = x[i] - m
        p = 1.0
        for _ in 1:k
            p *= d
        end
        sw += w[i]
        s += w[i] * p
    end
    return s / sw
end

function _prep(x, w)
    x = _vec(x)
    w = _vec(w)
    _check(x, w)
    return x, (w === nothing ? _ones(length(x)) : w), w
end

"""The mean and its error (the standard deviation over the root of the effective entries)."""
function mean(x, w=nothing)
    x, ww, w = _prep(x, w)
    ne = n_eff(ww)
    m = _wmean(x, ww)
    v = _moment(x, ww, m, 2) * (ne > 1 ? ne / (ne - 1) : NaN)
    return _Value(m, _sqrt(v / ne))
end

"""The unbiased variance and its error (from the fourth moment, for any distribution)."""
function variance(x, w=nothing)
    x, ww, w = _prep(x, w)
    ne = n_eff(ww)
    m = _wmean(x, ww)
    m2 = _moment(x, ww, m, 2)
    m4 = _moment(x, ww, m, 4)
    ne > 1 || return _Value(NaN, NaN)
    v = m2 * ne / (ne - 1)
    v2 = m4 / ne - v * v * (ne - 3) / (ne * (ne - 1))
    v2 > 0 || (v2 = 2 * v * v / (ne - 1))
    return _Value(v, _sqrt(v2))
end

"""The standard deviation and its error."""
function std(x, w=nothing)
    v = variance(x, w)
    s = _sqrt(v.value)
    return _Value(s, s > 0 ? v.error / (2 * s) : 0.0)
end

"""The root mean square sqrt(Σw x² / Σw) and its error."""
function rms(x, w=nothing)
    x, ww, w = _prep(x, w)
    ne = n_eff(ww)
    x2 = [v * v for v in x]
    m2 = _wmean(x2, ww)
    r = _sqrt(m2)
    v = _moment(x2, ww, m2, 2) * (ne > 1 ? ne / (ne - 1) : NaN)
    return _Value(r, r > 0 ? _sqrt(v / ne) / (2 * r) : 0.0)
end

"""The skewness, corrected for the sample's size, and its standard error."""
function skewness(x, w=nothing)
    x, ww, w = _prep(x, w)
    n = n_eff(ww)
    m = _wmean(x, ww)
    m2 = _moment(x, ww, m, 2)
    m3 = _moment(x, ww, m, 3)
    g1 = m3 / _pow(m2, 1.5)
    value = n > 2 ? g1 * _sqrt(n * (n - 1)) / (n - 2) : NaN
    se = n > 2 ? _sqrt(6 * n * (n - 1) / ((n - 2) * (n + 1) * (n + 3))) : NaN
    return _Value(value, se)
end

"""The excess kurtosis, corrected for the sample's size, and its standard error."""
function kurtosis(x, w=nothing)
    x, ww, w = _prep(x, w)
    n = n_eff(ww)
    m = _wmean(x, ww)
    m2 = _moment(x, ww, m, 2)
    m4 = _moment(x, ww, m, 4)
    g2 = m4 / (m2 * m2) - 3
    value = n > 3 ? ((n + 1) * g2 + 6) * (n - 1) / ((n - 2) * (n - 3)) : NaN
    ses = n > 2 ? _sqrt(6 * n * (n - 1) / ((n - 2) * (n + 1) * (n + 3))) : NaN
    se = n > 3 ? 2 * ses * _sqrt((n * n - 1) / ((n - 3) * (n + 5))) : NaN
    return _Value(value, se)
end

"""The q-quantile of sorted values, interpolated between order statistics (h = (n - 1) q)."""
function quantile_sorted(s, q)
    n = length(s)
    n == 0 && return NaN
    n == 1 && return Float64(s[1])
    h = (n - 1) * min(1.0, max(0.0, Float64(q)))
    isnan(h) && return NaN
    lo = floor(Int, h)
    lo + 1 >= n && return Float64(s[n])
    return s[lo + 1] + (h - lo) * (s[lo + 2] - s[lo + 1])
end

"""The q-quantile; with weights, the weighted distribution interpolated at the middle of each weight."""
function quantile(x, q, w=nothing)
    x = _vec(x)
    w = _vec(w)
    _check(x, w)
    q = Float64(q)
    w === nothing && return quantile_sorted(sort(x), q)
    idx = sortperm(x)
    total = _sum(w)
    c = 0.0
    prev_p = NaN
    prev_x = NaN
    for i in idx
        p = (c + 0.5 * w[i]) / total
        c += w[i]
        if p >= q
            isnan(prev_p) && return x[i]
            return prev_x + (q - prev_p) / (p - prev_p) * (x[i] - prev_x)
        end
        prev_p = p
        prev_x = x[i]
    end
    return prev_x
end

"""The median and its error (sqrt(π/2) σ / sqrt(n), the median's spread for a normal sample)."""
function median(x, w=nothing)
    m = quantile(x, 0.5, w)
    s = std(x, w)
    ne = w === nothing ? length(_vec(x)) : n_eff(w)
    return _Value(m, 1.2533141373155003 * s.value / _sqrt(ne))
end

"""A distribution-free interval of the q-quantile: two order statistics that hold it with probability cl."""
function quantile_interval(x, q=0.5, cl=ONE_SIGMA)
    s = sort(_vec(x))
    n = length(s)
    a = 0.5 * (1 - cl)
    guess = floor(Int, n * q - norm_isf(a) * _sqrt(n * q * (1 - q)))
    l = max(1, min(n, guess))
    while l > 1 && binom_cdf(l - 1, n, q) > a
        l -= 1
    end
    while l < n && binom_cdf(l, n, q) <= a
        l += 1
    end
    guess = ceil(Int, n * q + norm_isf(a) * _sqrt(n * q * (1 - q)))
    u = max(1, min(n, guess))
    while u < n && binom_cdf(u - 1, n, q) < 1 - a
        u += 1
    end
    while u > 1 && binom_cdf(u - 2, n, q) >= 1 - a
        u -= 1
    end
    lo = binom_cdf(l - 1, n, q) <= a ? s[l] : -Inf
    hi = binom_cdf(u - 1, n, q) >= 1 - a ? s[u] : Inf
    return _Interval(lo, hi)
end

"""The interquartile range."""
function iqr(x)
    s = sort(_vec(x))
    return quantile_sorted(s, 0.75) - quantile_sorted(s, 0.25)
end

"""The median absolute deviation, scaled to estimate σ for a normal sample."""
function mad(x)
    s = sort(_vec(x))
    m = quantile_sorted(s, 0.5)
    d = sort([abs(v - m) for v in s])
    return 1.482602218505602 * quantile_sorted(d, 0.5)
end

"""The mean once a fraction is cut from each end, and its error (winsorized variance)."""
function trimmed_mean(x, fraction=0.1)
    (0 <= fraction < 0.5) || throw(ArgumentError("the fraction cut from each end is in [0, 0.5)"))
    s = sort(_vec(x))
    n = length(s)
    g = floor(Int, fraction * n)
    tot = 0.0
    for i in g+1:n-g
        tot += s[i]
    end
    m = tot / (n - 2 * g)
    wz = copy(s)
    for i in 0:g-1
        wz[i + 1] = s[g + 1]
        wz[n - i] = s[n - g]
    end
    mw = 0.0
    for v in wz
        mw += v
    end
    mw /= n
    ss = 0.0
    for v in wz
        ss += (v - mw) * (v - mw)
    end
    sw = _sqrt(ss / (n - 1))
    gm = g / n
    return _Value(m, sw / ((1 - 2 * gm) * _sqrt(n)))
end

"""Half the width of the smallest interval holding a fraction of the values: (width, lo, hi)."""
function sigma_eff(x, fraction=ONE_SIGMA)
    s = sort(_vec(x))
    n = length(s)
    k = max(1, ceil(Int, fraction * n))
    k >= n && return _Width(0.5 * (s[n] - s[1]), s[1], s[n])
    best = 0
    w = Inf
    for i in 0:n-k
        d = s[i + k] - s[i + 1]
        if d < w
            w = d
            best = i
        end
    end
    return _Width(0.5 * w, s[best + 1], s[best + k])
end

"""The standard deviation of the values in the smallest interval holding a fraction of them."""
function rms_central(x, fraction=0.9)
    x = _vec(x)
    w = sigma_eff(x, fraction)
    a = Float64[v for v in x if w.lo <= v <= w.hi]
    length(a) < 2 && return 0.0
    o = _ones(length(a))
    m = _wmean(a, o)
    return _sqrt(_moment(a, o, m, 2))
end

"""The unbiased covariance of two samples."""
function covariance(x, y)
    x = _vec(x)
    y = _vec(y)
    (length(x) != length(y) || length(x) < 2) && throw(ArgumentError("two samples of the same size, at least 2"))
    mx = _wmean(x, _ones(length(x)))
    my = _wmean(y, _ones(length(y)))
    s = 0.0
    for i in eachindex(x)
        s += (x[i] - mx) * (y[i] - my)
    end
    return s / (length(x) - 1)
end

function _correlation_of(r, n, cl, se_scale)
    err = n > 2 ? _sqrt(max(0.0, 1 - r * r) / (n - 2)) : NaN
    lo = NaN
    hi = NaN
    if n > 3 && abs(r) < 1
        z = 0.5 * _log((1 + r) / (1 - r))
        se = se_scale / _sqrt(n - 3)
        k = _z_of(cl)
        lo = tanh(z - k * se)
        hi = tanh(z + k * se)
    elseif abs(r) == 1
        lo = r
        hi = r
    end
    p = NaN
    if n > 2
        if abs(r) >= 1
            p = 0.0
        else
            t = r * _sqrt((n - 2) / (1 - r * r))
            p = 2 * t_cdf(-abs(t), n - 2)
        end
    end
    return (r = Float64(r), error = err, lo = lo, hi = hi, pvalue = p)
end

"""Pearson's correlation, its error, its interval at cl (Fisher's z) and the p-value of no correlation."""
function correlation(x, y, cl=ONE_SIGMA)
    x = _vec(x)
    y = _vec(y)
    (length(x) != length(y) || length(x) < 3) && throw(ArgumentError("two samples of the same size, at least 3"))
    n = length(x)
    mx = _wmean(x, _ones(n))
    my = _wmean(y, _ones(n))
    sxy = 0.0
    sxx = 0.0
    syy = 0.0
    for i in 1:n
        sxy += (x[i] - mx) * (y[i] - my)
        sxx += (x[i] - mx) * (x[i] - mx)
        syy += (y[i] - my) * (y[i] - my)
    end
    r = (sxx > 0 && syy > 0) ? sxy / _sqrt(sxx * syy) : NaN
    return _correlation_of(r, n, cl, 1.0)
end

function _ranks(x)
    idx = sortperm(x)
    n = length(x)
    r = zeros(n)
    i = 0
    while i < n
        j = i
        while j + 1 < n && x[idx[j + 2]] == x[idx[i + 1]]
            j += 1
        end
        rank = 0.5 * (i + j) + 1
        for k in i:j
            r[idx[k + 1]] = rank
        end
        i = j + 1
    end
    return r
end

"""Spearman's rank correlation, its interval and p-value."""
function spearman(x, y, cl=ONE_SIGMA)
    x = _vec(x)
    y = _vec(y)
    (length(x) != length(y) || length(x) < 3) && throw(ArgumentError("two samples of the same size, at least 3"))
    c = correlation(_ranks(x), _ranks(y), cl)
    return _correlation_of(c.r, length(x), cl, 1.0300487)
end

"""All the descriptive statistics of a sample at once."""
function describe(x, w=nothing)
    x = _vec(x)
    w = _vec(w)
    _check(x, w)
    ww = w === nothing ? _ones(length(x)) : w
    s = sort(x)
    return (n = length(x), sum_w = _sum(ww), n_eff = n_eff(ww), mean = mean(x, w), std = std(x, w),
            rms = rms(x, w).value, skewness = skewness(x, w), kurtosis = kurtosis(x, w), min = s[1], max = s[end],
            median = median(x, w), q16 = quantile(x, 0.15865525393145707, w), q84 = quantile(x, 0.8413447460685429, w),
            iqr = iqr(x), mad = mad(x), sigma_eff = sigma_eff(x, ONE_SIGMA))
end

# ====================================================================================================================
# Histograms and binning
# ====================================================================================================================

_check_hist(edges, counts) = length(edges) == length(counts) + 1 || throw(ArgumentError("n bins need n + 1 edges"))
_centre(edges, i) = 0.5 * (edges[i] + edges[i + 1])

function _hist_n_eff(counts, errors)
    s = 0.0
    s2 = 0.0
    for i in eachindex(counts)
        s += counts[i]
        s2 += errors === nothing ? abs(counts[i]) : errors[i] * errors[i]
    end
    return s2 > 0 ? s * s / s2 : 0.0
end

"""A histogram's mean and its error, from the bin centres."""
function hist_mean(edges, counts, errors=nothing)
    edges = _vec(edges); counts = _vec(counts); errors = _vec(errors)
    _check_hist(edges, counts)
    s = 0.0
    sx = 0.0
    for i in eachindex(counts)
        s += counts[i]
        sx += counts[i] * _centre(edges, i)
    end
    m = sx / s
    v = 0.0
    for i in eachindex(counts)
        d = _centre(edges, i) - m
        v += counts[i] * d * d
    end
    v /= s
    return _Value(m, _sqrt(v / _hist_n_eff(counts, errors)))
end

"""A histogram's standard deviation and its error."""
function hist_std(edges, counts, errors=nothing)
    edges = _vec(edges); counts = _vec(counts); errors = _vec(errors)
    _check_hist(edges, counts)
    m = hist_mean(edges, counts, errors)
    s = 0.0
    v = 0.0
    for i in eachindex(counts)
        d = _centre(edges, i) - m.value
        s += counts[i]
        v += counts[i] * d * d
    end
    sd = _sqrt(v / s)
    return _Value(sd, sd / _sqrt(2 * _hist_n_eff(counts, errors)))
end

"""The sum of the contents and its error."""
function hist_integral(counts, errors=nothing)
    counts = _vec(counts); errors = _vec(errors)
    s = 0.0
    e2 = 0.0
    for i in eachindex(counts)
        s += counts[i]
        e2 += errors === nothing ? abs(counts[i]) : errors[i] * errors[i]
    end
    return _Value(s, _sqrt(e2))
end

"""The q-quantile of a histogram, the contents spread evenly in each bin."""
function hist_quantile(edges, counts, q)
    edges = _vec(edges); counts = _vec(counts)
    _check_hist(edges, counts)
    total = 0.0
    for c in counts
        total += max(0.0, c)
    end
    total > 0 || return NaN
    target = q * total
    cum = 0.0
    for i in eachindex(counts)
        c = max(0.0, counts[i])
        if c > 0 && cum + c >= target
            return edges[i] + (edges[i + 1] - edges[i]) * (target - cum) / c
        end
        cum += c
    end
    return edges[end]
end

hist_median(edges, counts) = hist_quantile(edges, counts, 0.5)

"""The most probable value: the fullest bin's centre, moved by the parabola through it and its neighbours."""
function hist_mode(edges, counts)
    edges = _vec(edges); counts = _vec(counts)
    _check_hist(edges, counts)
    k = 1
    for i in 2:length(counts)
        counts[i] > counts[k] && (k = i)
    end
    c = _centre(edges, k)
    (k == 1 || k == length(counts)) && return c
    a = counts[k - 1]
    b = counts[k]
    d = counts[k + 1]
    den = a - 2 * b + d
    den < 0 || return c
    shift = 0.5 * (a - d) / den
    return c + shift * (edges[k + 1] - edges[k])
end

"""The full width at half maximum: (width, lo, hi)."""
function hist_fwhm(edges, counts)
    edges = _vec(edges); counts = _vec(counts)
    _check_hist(edges, counts)
    nb = length(counts)
    k = 1
    for i in 2:nb
        counts[i] > counts[k] && (k = i)
    end
    half = 0.5 * counts[k]
    lo = edges[1]
    for i in k:-1:2
        if counts[i - 1] < half
            x0 = _centre(edges, i - 1)
            x1 = _centre(edges, i)
            lo = x0 + (half - counts[i - 1]) / (counts[i] - counts[i - 1]) * (x1 - x0)
            break
        end
    end
    hi = edges[end]
    for i in k:nb-1
        if counts[i + 1] < half
            x0 = _centre(edges, i)
            x1 = _centre(edges, i + 1)
            hi = x0 + (counts[i] - half) / (counts[i] - counts[i + 1]) * (x1 - x0)
            break
        end
    end
    return _Width(hi - lo, lo, hi)
end

function _inverse_cdf(edges, cdf, p)
    n = length(cdf) - 1
    for i in 1:n
        if cdf[i + 1] >= p && cdf[i + 1] > cdf[i]
            p <= cdf[i] && return edges[i]
            return edges[i] + (edges[i + 1] - edges[i]) * (p - cdf[i]) / (cdf[i + 1] - cdf[i])
        end
    end
    return edges[n + 1]
end

"""Half the width of the smallest interval holding a fraction of a histogram's contents."""
function hist_sigma_eff(edges, counts, fraction=ONE_SIGMA)
    edges = _vec(edges); counts = _vec(counts)
    _check_hist(edges, counts)
    n = length(counts)
    cdf = zeros(n + 1)
    for i in 1:n
        cdf[i + 1] = cdf[i] + max(0.0, counts[i])
    end
    total = cdf[n + 1]
    total > 0 || return _Width(NaN, NaN, NaN)
    for i in 1:n+1
        cdf[i] /= total
    end
    starts = Float64[]
    for i in 1:n+1
        cdf[i] <= 1 - fraction && push!(starts, cdf[i])
        p = cdf[i] - fraction
        p >= 0 && push!(starts, p)
    end
    best = Inf
    blo = NaN
    bhi = NaN
    for p in starts
        a = _inverse_cdf(edges, cdf, p)
        b = _inverse_cdf(edges, cdf, min(1.0, p + fraction))
        if b - a < best
            best = b - a
            blo = a
            bhi = b
        end
    end
    return _Width(0.5 * best, blo, bhi)
end

"""The errors of each bin below and above its content: [below, above]. "sqrt", "garwood" (exact central Poisson
interval) or "bayes"."""
function bin_errors(counts, method="garwood", cl=ONE_SIGMA)
    counts = _vec(counts)
    md = _name(method, "garwood")
    lo = zeros(length(counts))
    hi = zeros(length(counts))
    for i in eachindex(counts)
        n = counts[i]
        if md == "sqrt"
            lo[i] = _sqrt(abs(n))
            hi[i] = lo[i]
        else
            iv = poisson_interval(max(0.0, round(n)), cl, md)
            lo[i] = n - iv.lo
            hi[i] = iv.hi - n
        end
    end
    return [lo, hi]
end

function _skewness_biased(x)
    w = _ones(length(x))
    m = _wmean(x, w)
    return _moment(x, w, m, 3) / _pow(_moment(x, w, m, 2), 1.5)
end

"""The width of a bin by a rule: "sturges", "sqrt", "rice", "scott", "fd" (Freedman-Diaconis) or "doane"."""
function bin_width(x, rule="fd")
    xv = _vec(x)
    s = sort(xv)
    n = length(s)
    rng = s[n] - s[1]
    r = _name(rule, "fd")
    r == "sturges" && return rng / (_log(n) / _log(2) + 1)
    r == "sqrt" && return rng / _sqrt(n)
    r == "rice" && return rng / (2 * _cbrt(n))
    r == "scott" && return _cbrt(24 * _sqrt(_PI) / n) * std(xv).value
    if r == "doane"
        n <= 2 && return rng
        g1 = abs(_skewness_biased(xv))
        sg1 = _sqrt(6.0 * (n - 2) / ((n + 1.0) * (n + 3)))
        return rng / (1 + _log(n) / _log(2) + _log(1 + g1 / sg1) / _log(2))
    end
    r in ("fd", "freedman-diaconis", "freedman_diaconis") &&
        return 2 * (quantile_sorted(s, 0.75) - quantile_sorted(s, 0.25)) / _cbrt(n)
    throw(ArgumentError("unknown rule $rule (sturges, sqrt, rice, scott, fd, doane)"))
end

"""How many bins a rule gives the range of the values."""
function bin_count(x, rule="fd")
    x = _vec(x)
    w = bin_width(x, rule)
    lo = x[1]
    hi = x[1]
    for v in x
        lo = min(lo, v)
        hi = max(hi, v)
    end
    return w > 0 ? max(1, ceil(Int, (hi - lo) / w)) : 1
end

function _backtrack(edges, last_, n)
    cps = Int[]
    ind = n
    while ind > 0
        push!(cps, ind)
        ind = last_[ind]
    end
    push!(cps, 0)
    return Float64[edges[i + 1] for i in reverse(cps)]
end

"""Bayesian blocks of events: the edges of the optimal piecewise-constant histogram (p0 the false-alarm probability
of a change point)."""
function bayesian_blocks(t, weights=nothing, p0=0.05)
    t = _vec(t)
    weights = _vec(weights)
    _check(t, weights)
    idx = sortperm(t)
    xs = Float64[]
    ws = Float64[]
    for i in idx
        v = t[i]
        w = weights === nothing ? 1.0 : weights[i]
        if !isempty(xs) && xs[end] == v
            ws[end] += w
        else
            push!(xs, v)
            push!(ws, w)
        end
    end
    n = length(xs)
    n == 1 && return [xs[1], xs[1]]
    edges = zeros(n + 1)
    edges[1] = xs[1]
    for i in 1:n-1
        edges[i + 1] = 0.5 * (xs[i] + xs[i + 1])
    end
    edges[n + 1] = xs[n]
    block_length = [edges[n + 1] - edges[i] for i in 1:n+1]
    ncp = 4 - _log(73.53 * p0 * _pow(n, -0.478))
    best = zeros(n)
    last_ = zeros(Int, n)
    for r in 0:n-1
        cnt = 0.0
        top = -Inf
        arg = 0
        for i in r:-1:0
            cnt += ws[i + 1]
            width = block_length[i + 1] - block_length[r + 2]
            if width > 0 && cnt > 0
                fit = cnt * (_log(cnt) - _log(width))
            else
                fit = cnt > 0 ? Inf : 0.0
            end
            a = fit - ncp + (i > 0 ? best[i] : 0.0)
            if a >= top
                top = a
                arg = i
            end
        end
        best[r + 1] = top
        last_[r + 1] = arg
    end
    return _backtrack(edges, last_, n)
end

"""Bayesian blocks of point measurements y(x) ± sigma: the edges in x of the piecewise-constant fit."""
function bayesian_blocks_measures(x, y, sigma)
    x = _vec(x); y = _vec(y); sigma = _vec(sigma)
    n = length(x)
    (length(y) != n || length(sigma) != n) && throw(ArgumentError("x, y and sigma of the same length"))
    idx = sortperm(x)
    edges = zeros(n + 1)
    edges[1] = x[idx[1]]
    for i in 1:n-1
        edges[i + 1] = 0.5 * (x[idx[i]] + x[idx[i + 1]])
    end
    edges[n + 1] = x[idx[n]]
    ncp = 1.32 + 0.577 * log10(n)
    best = zeros(n)
    last_ = zeros(Int, n)
    for r in 0:n-1
        a = 0.0
        b = 0.0
        top = -Inf
        arg = 0
        for i in r:-1:0
            k = idx[i + 1]
            w = 1 / (sigma[k] * sigma[k])
            a += 0.5 * w
            b -= y[k] * w
            v = b * b / (4 * a) - ncp + (i > 0 ? best[i] : 0.0)
            if v >= top
                top = v
                arg = i
            end
        end
        best[r + 1] = top
        last_[r + 1] = arg
    end
    return _backtrack(edges, last_, n)
end

"""A Gaussian kernel's bandwidth: "scott" (1.06 σ n^-1/5) or "silverman" (0.9 min(σ, IQR/1.34) n^-1/5)."""
function kde_bandwidth(x, rule="scott")
    x = _vec(x)
    s = std(x).value
    n = Float64(length(x))
    if _name(rule, "") == "silverman"
        spread = min(s, iqr(x) / 1.349)
        return 0.9 * (spread > 0 ? spread : s) * _pow(n, -0.2)
    end
    return 1.0592238410488122 * s * _pow(n, -0.2)
end

"""The Gaussian kernel density estimate of the values at the points (bandwidth nothing: Scott's rule)."""
function kde(x, points, bandwidth=nothing)
    x = _vec(x)
    points = _vec(points)
    bw = bandwidth === nothing ? kde_bandwidth(x, "scott") : Float64(bandwidth)
    out = zeros(length(points))
    nrm = 1 / (length(x) * bw * _SQRT2PI)
    for p in eachindex(points)
        s = 0.0
        for v in x
            u = (points[p] - v) / bw
            s += exp(-0.5 * u * u)
        end
        out[p] = s * nrm
    end
    return out
end

"""a / b with uncorrelated errors."""
function ratio(a, ea, b, eb)
    a = Float64(a); ea = Float64(ea); b = Float64(b); eb = Float64(eb)
    r = a / b
    e = _sqrt(ea * ea / (b * b) + a * a * eb * eb / (b * b * b * b))
    return _Value(r, e)
end

"""(a - b) / (a + b) with uncorrelated errors."""
function asymmetry(a, ea, b, eb)
    a = Float64(a); ea = Float64(ea); b = Float64(b); eb = Float64(eb)
    s = a + b
    v = (a - b) / s
    e = 2 / (s * s) * _sqrt(b * b * ea * ea + a * a * eb * eb)
    return _Value(v, e)
end

"""(a - b) / (a + b) of two Poisson counts."""
asymmetry_counts(a, b) = asymmetry(a, _sqrt(a), b, _sqrt(b))

"""The ratio of two Poisson means from their counts n1 / n2, with its exact interval at cl."""
function ratio_counts(n1, n2, cl=ONE_SIGMA)
    n1 = Float64(n1); n2 = Float64(n2)
    p = efficiency(n1, n1 + n2, cl, "clopper_pearson")
    lo = p.lo / (1 - p.lo)
    hi = p.hi >= 1 ? Inf : p.hi / (1 - p.hi)
    return _Estimate(n1 / n2, lo, hi)
end

# ====================================================================================================================
# Counting: intervals and limits
# ====================================================================================================================

"""
    poisson_interval(n, cl=ONE_SIGMA, method="garwood")

The interval of a Poisson mean from a count n at cl: "garwood" (exact central), "sqrt", "score", "bayes" (central,
flat prior), "bayes_hpd" (shortest, flat prior) or "feldman_cousins".
"""
function poisson_interval(n, cl=ONE_SIGMA, method="garwood")
    n = Float64(n)
    n < 0 && throw(ArgumentError("a count is >= 0"))
    a = 1 - cl
    m = _name(method, "garwood")
    if m in ("garwood", "exact", "neyman")
        return _Interval(n == 0 ? 0.0 : 0.5 * chi2_ppf(0.5 * a, 2 * n), 0.5 * chi2_isf(0.5 * a, 2 * n + 2))
    elseif m in ("sqrt", "normal")
        e = _z_of(cl) * _sqrt(n)
        return _Interval(max(0.0, n - e), n + e)
    elseif m in ("score", "pearson")
        z = _z_of(cl)
        c = n + 0.5 * z * z
        d = z * _sqrt(n + 0.25 * z * z)
        return _Interval(max(0.0, c - d), c + d)
    elseif m == "bayes"
        return _Interval(gamma_p_inv(n + 1, 0.5 * a), gamma_q_inv(n + 1, 0.5 * a))
    elseif m in ("bayes_hpd", "hpd")
        n == 0 && return _Interval(0.0, -_log(a))
        return _hpd(v -> gamma_p(n + 1, v), p -> gamma_p_inv(n + 1, p), v -> n * _log(v) - v, 0.0, n, cl)
    elseif m in ("feldman_cousins", "fc")
        return feldman_cousins(n, 0.0, cl)
    end
    throw(ArgumentError("unknown method $method (garwood, sqrt, score, bayes, bayes_hpd, feldman_cousins)"))
end

function _hpd(cdf, icdf, log_pdf, lower, mode, cl)
    lo = lower
    hi = icdf(1 - cl)
    hi = min(hi, mode)
    for _ in 1:200
        l = 0.5 * (lo + hi)
        u = icdf(min(1.0, cdf(l) + cl))
        g = log_pdf(u) - log_pdf(l)
        if g > 0
            lo = l
        else
            hi = l
        end
        hi - lo <= 1e-15 * max(1.0, abs(hi)) && break
    end
    l = 0.5 * (lo + hi)
    return _Interval(l, icdf(min(1.0, cdf(l) + cl)))
end

function _fc_rank(n, lam, b)
    best = max(Float64(n), b)
    n == 0 && return -lam + best
    best == 0 && return -Inf
    return n * _log(lam / best) - lam + best
end

function _fc_acceptance(mu, b, cl)
    lam = mu + b
    peak = floor(Int, max(lam, b))
    while peak > 0 && _fc_rank(peak - 1, lam, b) >= _fc_rank(peak, lam, b)
        peak -= 1
    end
    while _fc_rank(peak + 1, lam, b) > _fc_rank(peak, lam, b)
        peak += 1
    end
    lo = peak
    hi = peak
    s = poisson_pmf(peak, lam)
    guard = 0
    while s < cl && guard < 10000000
        guard += 1
        rl = lo > 0 ? _fc_rank(lo - 1, lam, b) : -Inf
        rr = _fc_rank(hi + 1, lam, b)
        if rl >= rr
            lo -= 1
            s += poisson_pmf(lo, lam)
        else
            hi += 1
            s += poisson_pmf(hi, lam)
        end
    end
    return lo, hi
end

function _belt_interval(accepted, frm, to, steps, floor_, ceiling)
    first_ = -1
    last_ = -1
    st = (to - frm) / steps
    for _ in 1:8
        first_ = -1
        last_ = -1
        for i in 0:steps
            mu = frm + i * st
            if accepted(mu)
                first_ < 0 && (first_ = i)
                last_ = i
            end
        end
        first_ < 0 && return _Interval(NaN, NaN)
        again = false
        if last_ == steps && to < ceiling
            to = min(ceiling, frm + 2 * (to - frm))
            again = true
        end
        if first_ == 0 && frm > floor_
            frm = max(floor_, frm - (to - frm))
            again = true
        end
        again || break
        st = (to - frm) / steps
    end
    if first_ == 0
        lo = frm
    else
        a = frm + (first_ - 1) * st
        c = frm + first_ * st
        for _ in 1:60
            m = 0.5 * (a + c)
            if accepted(m)
                c = m
            else
                a = m
            end
        end
        lo = c
    end
    if last_ == steps
        hi = frm + last_ * st
    else
        a = frm + last_ * st
        c = frm + (last_ + 1) * st
        for _ in 1:60
            m = 0.5 * (a + c)
            if accepted(m)
                a = m
            else
                c = m
            end
        end
        hi = a
    end
    return _Interval(lo, hi)
end

"""The Feldman-Cousins unified interval of a signal mean s >= 0 from a count n over a known background b."""
function feldman_cousins(n, b=0.0, cl=0.9)
    n = Float64(n)
    b = Float64(b)
    root = _sqrt(n + 1)
    frm = max(0.0, n - b - 8 * root - 5)
    to = max(n - b, 0.0) + 8 * root + 10
    accepted = function (mu)
        lo, hi = _fc_acceptance(mu, b, cl)
        return lo <= n <= hi
    end
    return _belt_interval(accepted, frm, to, 2000, 0.0, Inf)
end

"""
    upper_limit(n, b=0, cl=0.95, method="cls")

The upper limit on a signal mean from a count n over a known background b: "classical", "bayes" (flat prior on
s >= 0), "cls" (the same for one count) or "feldman_cousins".
"""
function upper_limit(n::Real, b::Real=0.0, cl::Real=0.95, method="cls")
    n = Float64(n)
    b = Float64(b)
    m = _name(method, "cls")
    m in ("classical", "neyman") && return 0.5 * chi2_isf(1 - cl, 2 * n + 2) - b
    m in ("bayes", "cls") && return gamma_q_inv(n + 1, (1 - cl) * gamma_q(n + 1, b)) - b
    m in ("feldman_cousins", "fc") && return feldman_cousins(n, b, cl).hi
    throw(ArgumentError("unknown method $method (classical, bayes, cls, feldman_cousins)"))
end

"""CLs of a signal s for a count n over a background b: (cls, clsb, clb, expected = nothing)."""
function cls_counting(n, s, b)
    clsb = poisson_cdf(n, s + b)
    clb = poisson_cdf(n, b)
    return _Cls(clsb / clb, clsb, clb, nothing)
end

"""The expected upper limit with a background b alone, at -2 .. +2 standard deviations: (observed, expected)."""
function expected_upper_limit(b, cl=0.95, method="cls")
    e = Float64[]
    for k in -2:2
        n = poisson_ppf(norm_cdf(k), b)
        push!(e, upper_limit(n, b, cl, method))
    end
    return _Limit(e[3], e)
end

"""The signal of a count over a background: n - b, with sqrt(n + σ_b²)."""
signal_yield(n, b, sigma_b=0.0) = _Value(n - b, _sqrt(n + sigma_b * sigma_b))

"""n_on - α n_off, the background of the signal region scaled from a sideband."""
function sideband_subtraction(n_on, n_off, alpha, sigma_alpha=0.0)
    n_on = Float64(n_on); n_off = Float64(n_off)
    return _Value(n_on - alpha * n_off, _sqrt(n_on + alpha * alpha * n_off + n_off * n_off * sigma_alpha * sigma_alpha))
end

"""The figure of merit of a selection for a search at a sigmas: ε / (a/2 + sqrt(B))."""
punzi(efficiency, b, a=5.0) = efficiency / (0.5 * a + _sqrt(b))

# ====================================================================================================================
# Significance
# ====================================================================================================================

z_sqrt_b(s, b) = s / _sqrt(b)
z_sqrt_sb(s, b) = s / _sqrt(s + b)

"""The median discovery significance of a signal s over a background b (known, or ± σ_b)."""
function z_asimov(s, b, sigma_b=0.0)
    s = Float64(s); b = Float64(b); sigma_b = Float64(sigma_b)
    b > 0 || return NaN
    if !(sigma_b > 0)
        q = 2 * ((s + b) * _log1p(s / b) - s)
    else
        v = sigma_b * sigma_b
        q = 2 * ((s + b) * _log((s + b) * (b + v) / (b * b + (s + b) * v)) - b * b / v * _log1p(v * s / (b * (b + v))))
    end
    return copysign(_sqrt(max(0.0, q)), s)
end

"""The observed significance of n counts over a known background b: P(N >= n | b)."""
function z_poisson(n, b)
    n = Float64(n)
    p = n <= 0 ? 1.0 : gamma_p(floor(n), b)
    return _Significance(norm_isf(p), p)
end

"""The significance of an on/off measurement, the control region tau times larger."""
function z_bi(n_on, n_off, tau)
    p = n_on <= 0 ? 1.0 : beta_i(n_on, n_off + 1, 1 / (1 + tau))
    return _Significance(norm_isf(p), p)
end

"""Z_Bi of n_on counts over a background b known to ± σ_b."""
function z_bi_uncertain(n_on, b, sigma_b)
    tau = b / (sigma_b * sigma_b)
    return z_bi(n_on, tau * b, tau)
end

"""The on/off significance of n_on and n_off counts, alpha the ratio of on to off exposures."""
function z_li_ma(n_on, n_off, alpha)
    n_on = Float64(n_on); n_off = Float64(n_off); alpha = Float64(alpha)
    t = n_on + n_off
    s = 0.0
    n_on > 0 && (s += n_on * _log((1 + alpha) / alpha * n_on / t))
    n_off > 0 && (s += n_off * _log((1 + alpha) * n_off / t))
    return copysign(_sqrt(max(0.0, 2 * s)), n_on - alpha * n_off)
end

"""The significance of a likelihood ratio Δ(-2 ln L) with dof degrees of freedom."""
function z_from_llr(delta2nll, dof=1)
    p = chi2_sf(delta2nll, dof)
    return _Significance(norm_isf(0.5 * p), p)
end

"""The global p-value of the smallest local one among independent trials: "sidak" or "bonferroni"."""
function global_p_trials(p, trials, method="sidak")
    _name(method, "") == "bonferroni" && return min(1.0, trials * p)
    return -expm1(trials * _log1p(-p))
end

"""The global significance of a local one in a scan, from the upcrossings counted at a lower level."""
function global_p_upcrossings(z_local, n_ref, z_ref)
    p = min(1.0, norm_sf(z_local) + n_ref * exp(-0.5 * (z_local * z_local - z_ref * z_ref)))
    return _Significance(norm_isf(p), p)
end

"""Independent p-values combined by Fisher's method."""
function combine_p_fisher(ps)
    ps = _vec(ps)
    x = 0.0
    for p in ps
        x += -2 * _log(p)
    end
    p = chi2_sf(x, 2.0 * length(ps))
    return _Significance(norm_isf(p), p)
end

"""Independent significances combined by Stouffer's method, weights optional."""
function combine_z_stouffer(zs, w=nothing)
    zs = _vec(zs)
    w = _vec(w)
    s = 0.0
    s2 = 0.0
    for i in eachindex(zs)
        wi = w === nothing ? 1.0 : w[i]
        s += wi * zs[i]
        s2 += wi * wi
    end
    z = s / _sqrt(s2)
    return _Significance(z, norm_sf(z))
end

"""The signal that gives a median significance z over a background b (± σ_b)."""
function signal_for_significance(b, z=5.0, sigma_b=0.0)
    lo = 0.0
    hi = max(1.0, z * _sqrt(b))
    while z_asimov(hi, b, sigma_b) < z && hi < 1e300
        hi *= 2
    end
    for _ in 1:200
        m = 0.5 * (lo + hi)
        if z_asimov(m, b, sigma_b) < z
            lo = m
        else
            hi = m
        end
        hi - lo <= 1e-14 * hi && break
    end
    return 0.5 * (lo + hi)
end

# ====================================================================================================================
# Efficiencies
# ====================================================================================================================

"""
    efficiency(k, n, cl=ONE_SIGMA, method="clopper_pearson")

An efficiency k / n and its interval at cl: (value, lo, hi). Methods: "wald", "wilson", "clopper_pearson" (exact),
"agresti_coull", "jeffreys", "bayes", "bayes_hpd", "feldman_cousins", "mid_p".
"""
function efficiency(k, n, cl=ONE_SIGMA, method="clopper_pearson")
    k = Float64(k)
    n = Float64(n)
    (k < 0 || n < 0 || k > n) && throw(ArgumentError("an efficiency needs 0 <= k <= n"))
    n == 0 && return _Estimate(NaN, 0.0, 1.0)
    p = k / n
    a = 1 - cl
    z = _z_of(cl)
    m = _name(method, "clopper_pearson")
    if m in ("wald", "normal")
        e = z * _sqrt(p * (1 - p) / n)
        return _Estimate(p, max(0.0, p - e), min(1.0, p + e))
    elseif m == "wilson"
        z2 = z * z
        d = 1 + z2 / n
        c = (p + z2 / (2 * n)) / d
        h = z * _sqrt(p * (1 - p) / n + z2 / (4 * n * n)) / d
        return _Estimate(p, max(0.0, c - h), min(1.0, c + h))
    elseif m in ("clopper_pearson", "exact")
        return _Estimate(p, k == 0 ? 0.0 : beta_i_inv(k, n - k + 1, 0.5 * a),
                         k == n ? 1.0 : beta_i_inv(k + 1, n - k, 1 - 0.5 * a))
    elseif m == "agresti_coull"
        nt = n + z * z
        pt = (k + 0.5 * z * z) / nt
        e = z * _sqrt(pt * (1 - pt) / nt)
        return _Estimate(p, max(0.0, pt - e), min(1.0, pt + e))
    elseif m == "jeffreys"
        return _Estimate(p, k == 0 ? 0.0 : beta_i_inv(k + 0.5, n - k + 0.5, 0.5 * a),
                         k == n ? 1.0 : beta_i_inv(k + 0.5, n - k + 0.5, 1 - 0.5 * a))
    elseif m == "bayes"
        return _Estimate(p, beta_i_inv(k + 1, n - k + 1, 0.5 * a), beta_i_inv(k + 1, n - k + 1, 1 - 0.5 * a))
    elseif m in ("bayes_hpd", "hpd")
        k == 0 && return _Estimate(p, 0.0, 1 - _pow(a, 1 / (n + 1)))
        k == n && return _Estimate(p, _pow(a, 1 / (n + 1)), 1.0)
        iv = _hpd(v -> beta_i(k + 1, n - k + 1, v), q -> beta_i_inv(k + 1, n - k + 1, q),
                  v -> k * _log(v) + (n - k) * _log1p(-v), 0.0, p, cl)
        return _Estimate(p, iv.lo, iv.hi)
    elseif m in ("feldman_cousins", "fc")
        iv = feldman_cousins_binomial(k, n, cl)
        return _Estimate(p, iv.lo, iv.hi)
    elseif m == "mid_p"
        lo = 0.0
        if k > 0
            x0 = 0.0
            x1 = p
            for _ in 1:200
                mm = 0.5 * (x0 + x1)
                f = binom_sf(k, n, mm) + 0.5 * binom_pmf(k, n, mm)
                if f < 0.5 * a
                    x0 = mm
                else
                    x1 = mm
                end
            end
            lo = 0.5 * (x0 + x1)
        end
        hi = 1.0
        if k < n
            x0 = p
            x1 = 1.0
            for _ in 1:200
                mm = 0.5 * (x0 + x1)
                f = binom_cdf(k - 1, n, mm) + 0.5 * binom_pmf(k, n, mm)
                if f > 0.5 * a
                    x0 = mm
                else
                    x1 = mm
                end
            end
            hi = 0.5 * (x0 + x1)
        end
        return _Estimate(p, lo, hi)
    end
    throw(ArgumentError("unknown method $method (wald, wilson, clopper_pearson, agresti_coull, jeffreys, bayes, " *
                        "bayes_hpd, feldman_cousins, mid_p)"))
end

function _binom_log_pmf(k, n, p)
    p <= 0 && return k == 0 ? 0.0 : -Inf
    p >= 1 && return k == n ? 0.0 : -Inf
    return lgamma(n + 1) - lgamma(k + 1) - lgamma(n - k + 1) + k * _log(p) + (n - k) * _log1p(-p)
end

"""The Feldman-Cousins unified interval of an efficiency."""
function feldman_cousins_binomial(k, n, cl=ONE_SIGMA)
    k = Float64(k)
    n = Float64(n)
    nn = floor(Int, n + 0.5)
    accepted = function (ef)
        rank = Float64[_binom_log_pmf(j, n, ef) - _binom_log_pmf(j, n, j / n) for j in 0:nn]
        peak = 0
        for j in 0:nn
            rank[j + 1] > rank[peak + 1] && (peak = j)
        end
        lo = peak
        hi = peak
        s = exp(_binom_log_pmf(peak, n, ef))
        while s < cl && (lo > 0 || hi < nn)
            rl = lo > 0 ? rank[lo] : -Inf
            rr = hi < nn ? rank[hi + 2] : -Inf
            if rl >= rr
                lo -= 1
                s += exp(_binom_log_pmf(lo, n, ef))
            else
                hi += 1
                s += exp(_binom_log_pmf(hi, n, ef))
            end
        end
        return lo <= k <= hi
    end
    return _belt_interval(accepted, 0.0, 1.0, 2000, 0.0, 1.0)
end

"""An efficiency of weighted events: Σw passing / Σw in all, with its error."""
function efficiency_weighted(sw_pass, sw2_pass, sw_total, sw2_total)
    e = sw_pass / sw_total
    v = ((1 - 2 * e) * sw2_pass + e * e * sw2_total) / (sw_total * sw_total)
    return _Value(e, _sqrt(max(0.0, v)))
end

# ====================================================================================================================
# Combination and systematics
# ====================================================================================================================

"""The weighted average of measurements x ± σ, its χ², p-value and scale factor S = sqrt(χ²/(N-1))."""
function weighted_average(x, sigma)
    x = _vec(x); sigma = _vec(sigma)
    sw = 0.0
    swx = 0.0
    for i in eachindex(x)
        w = 1 / (sigma[i] * sigma[i])
        sw += w
        swx += w * x[i]
    end
    m = swx / sw
    chi2 = 0.0
    for i in eachindex(x)
        chi2 += (x[i] - m) * (x[i] - m) / (sigma[i] * sigma[i])
    end
    ndf = length(x) - 1
    scale = ndf > 0 ? _sqrt(chi2 / ndf) : NaN
    return (mean = m, error = 1 / _sqrt(sw), chi2 = chi2, ndf = ndf, pvalue = ndf > 0 ? chi2_sf(chi2, ndf) : NaN,
            scale = scale)
end

"""The weighted average with its error scaled by S when S > 1."""
function scaled_average(x, sigma)
    a = weighted_average(x, sigma)
    f = a.scale > 1 ? a.scale : 1.0
    return merge(a, (error = a.error * f,))
end

"""Correlated measurements of one quantity combined by the best linear unbiased estimate."""
function blue(x, cov)
    x = _vec(x)
    n = length(x)
    vi = _inverse(_mat(cov))
    vi === nothing && throw(ArgumentError("the covariance is singular"))
    u = zeros(n)
    total = 0.0
    for i in 1:n
        s = 0.0
        for j in 1:n
            s += vi[i, j]
        end
        u[i] = s
        total += s
    end
    w = zeros(n)
    m = 0.0
    for i in 1:n
        w[i] = u[i] / total
        m += w[i] * x[i]
    end
    r = [x[i] - m for i in 1:n]
    chi2 = _quadratic(vi, r)
    ndf = n - 1
    return (mean = m, error = _sqrt(1 / total), weights = w, chi2 = chi2, ndf = ndf,
            pvalue = ndf > 0 ? chi2_sf(chi2, ndf) : NaN)
end

"""Uncorrelated errors added in quadrature: quadrature(a, b, c) or quadrature([a, b, c])."""
function quadrature(errors::AbstractVector)
    s = 0.0
    for e in errors
        s += Float64(e) * Float64(e)
    end
    return _sqrt(s)
end
quadrature(errors::Real...) = quadrature(collect(Float64, errors))

"""An asymmetric error made symmetric: (value = the shift of the centre, error)."""
symmetrize(plus, minus) = _Value(0.5 * (plus - minus), 0.5 * (plus + minus))

"""The total systematic error of up and down variations: each source's largest shifts in quadrature."""
function systematic_from_variations(nominal, ups, downs)
    ups = _vec(ups); downs = _vec(downs)
    p = 0.0
    m = 0.0
    for i in eachindex(ups)
        d1 = ups[i] - nominal
        d2 = downs[i] - nominal
        plus = max(0.0, max(d1, d2))
        minus = min(0.0, min(d1, d2))
        p += plus * plus
        m += minus * minus
    end
    return _Asymmetric(_sqrt(p), _sqrt(m))
end

"""The envelope of variations around a nominal value."""
function envelope(nominal, variations)
    hi = Float64(nominal)
    lo = Float64(nominal)
    for v in _vec(variations)
        hi = max(hi, v)
        lo = min(lo, v)
    end
    return _Asymmetric(hi - nominal, nominal - lo)
end

"""Asymmetric errors of independent sources, each side added in quadrature."""
combine_asymmetric(plus, minus) = _Asymmetric(quadrature(_vec(plus)), quadrature(_vec(minus)))

"""(x - x0) / σ."""
pull(x, x0, sigma) = (x - x0) / sigma

"""The χ² of data against a prediction with their covariance."""
function chi2_cov(data, prediction, cov)
    data = _vec(data); prediction = _vec(prediction)
    r = [data[i] - prediction[i] for i in eachindex(data)]
    vi = _inverse(_mat(cov))
    vi === nothing && throw(ArgumentError("the covariance is singular"))
    chi2 = _quadratic(vi, r)
    return _Test(chi2, Float64(length(data)), chi2_sf(chi2, length(data)))
end

"""
A covariance from errors and their correlations (none: a diagonal one). Errors of shape (N, K) are those of K points: the
vector of their K matrices, as propagate takes them.
"""
function cov_from_corr(errors, corr = nothing)
    _is_points(errors) && return [cov_from_corr(e, corr) for e in eachcol(_mat(errors))]
    errors = _vec(errors)
    n = length(errors)
    corr === nothing && return [i == j ? errors[i] * errors[i] : 0.0 for i in 1:n, j in 1:n]
    corr = _mat(corr)
    size(corr) == (n, n) || throw(ArgumentError("the correlations must be $n x $n"))
    return [corr[i, j] * errors[i] * errors[j] for i in 1:n, j in 1:n]
end

"""The covariance at each of K points from their errors, an N x K table: what cov_from_corr gives of it."""
function cov_from_corr_each(errors, corr = nothing)
    _is_points(errors) || throw(ArgumentError("errors must be a table: N rows of K numbers"))
    return cov_from_corr(errors, corr)
end

"""The correlations of a covariance."""
function corr_from_cov(cov)
    cov = _mat(cov)
    n = size(cov, 1)
    return [cov[i, j] / _sqrt(cov[i, i] * cov[j, j]) for i in 1:n, j in 1:n]
end

# ====================================================================================================================
# Goodness of fit
# ====================================================================================================================

"""
    chi2_test(observed, expected, errors=nothing, method="pearson", nfit=0)

The χ² of observed counts against expected ones: "pearson", "neyman", "poisson" (likelihood ratio) or "errors"; nfit
fitted parameters are taken from the degrees of freedom.
"""
function chi2_test(observed, expected, errors=nothing, method="pearson", nfit=0)
    observed = _vec(observed); expected = _vec(expected); errors = _vec(errors)
    chi2 = 0.0
    used = 0
    m = _name(method, "pearson")
    m in ("pearson", "neyman", "poisson", "likelihood", "errors") ||
        throw(ArgumentError("unknown method $method (pearson, neyman, poisson, errors)"))
    for i in eachindex(observed)
        o = observed[i]
        e = expected[i]
        if m == "pearson"
            if e > 0
                chi2 += (o - e) * (o - e) / e
                used += 1
            end
        elseif m == "neyman"
            if o > 0
                chi2 += (o - e) * (o - e) / o
                used += 1
            end
        elseif m in ("poisson", "likelihood")
            chi2 += 2 * (e - o + (o > 0 ? o * _log(o / e) : 0.0))
            used += 1
        else
            if errors[i] > 0
                chi2 += (o - e) * (o - e) / (errors[i] * errors[i])
                used += 1
            end
        end
    end
    ndf = used - nfit
    return _Test(chi2, Float64(ndf), ndf > 0 ? chi2_sf(chi2, ndf) : NaN)
end

"""The χ² of two histograms of counts having the same parent distribution."""
function chi2_two_hist(h1, h2)
    h1 = _vec(h1); h2 = _vec(h2)
    n1 = 0.0
    n2 = 0.0
    for i in eachindex(h1)
        n1 += h1[i]
        n2 += h2[i]
    end
    chi2 = 0.0
    used = 0
    for i in eachindex(h1)
        s = h1[i] + h2[i]
        s <= 0 && continue
        d = n2 * h1[i] - n1 * h2[i]
        chi2 += d * d / s
        used += 1
    end
    chi2 /= n1 * n2
    ndf = used - 1
    return _Test(chi2, Float64(ndf), ndf > 0 ? chi2_sf(chi2, ndf) : NaN)
end

"""The χ² of two histograms with errors, compared as shapes."""
function chi2_two_hist_weighted(h1, e1, h2, e2)
    h1 = _vec(h1); e1 = _vec(e1); h2 = _vec(h2); e2 = _vec(e2)
    n1 = 0.0
    n2 = 0.0
    for i in eachindex(h1)
        n1 += h1[i]
        n2 += h2[i]
    end
    chi2 = 0.0
    used = 0
    for i in eachindex(h1)
        v = e1[i] * e1[i] / (n1 * n1) + e2[i] * e2[i] / (n2 * n2)
        v > 0 || continue
        d = h1[i] / n1 - h2[i] / n2
        chi2 += d * d / v
        used += 1
    end
    ndf = used - 1
    return _Test(chi2, Float64(ndf), ndf > 0 ? chi2_sf(chi2, ndf) : NaN)
end

"""Kolmogorov and Smirnov's test of values against a distribution function."""
function ks_test(x, cdf)
    s = sort(_vec(x))
    n = length(s)
    d = 0.0
    for i in 0:n-1
        f = Float64(cdf(s[i + 1]))
        d = max(d, max((i + 1.0) / n - f, f - i / n))
    end
    rn = _sqrt(n)
    return _Test(d, NaN, kolmogorov_sf((rn + 0.12 + 0.11 / rn) * d))
end

"""Kolmogorov and Smirnov's test of two samples."""
function ks_2samp(x, y)
    a = sort(_vec(x))
    b = sort(_vec(y))
    na = length(a)
    nb = length(b)
    i = 0
    j = 0
    d = 0.0
    while i < na && j < nb
        v = min(a[i + 1], b[j + 1])
        while i < na && a[i + 1] <= v
            i += 1
        end
        while j < nb && b[j + 1] <= v
            j += 1
        end
        d = max(d, abs(i / na - j / nb))
    end
    ne = na * nb / (na + nb)
    rn = _sqrt(ne)
    return _Test(d, NaN, kolmogorov_sf((rn + 0.12 + 0.11 / rn) * d))
end

function _ad_inf(z)
    z <= 0 && return 0.0
    if z < 2
        return exp(-1.2337141 / z) / _sqrt(z) *
               (2.00012 + (0.247105 - (0.0649821 - (0.0347962 - (0.011672 - 0.00168691 * z) * z) * z) * z) * z)
    end
    return exp(-exp(1.0776 - (2.30695 - (0.43424 - (0.082433 - (0.008056 - 0.0003146 * z) * z) * z) * z) * z))
end

"""Anderson and Darling's test of values against a distribution function (asymptotic p-value)."""
function ad_test(x, cdf)
    s = sort(_vec(x))
    n = length(s)
    tot = 0.0
    for i in 0:n-1
        f1 = min(1 - 1e-16, max(1e-300, Float64(cdf(s[i + 1]))))
        f2 = min(1 - 1e-16, max(1e-300, Float64(cdf(s[n - i]))))
        tot += (2 * i + 1) * (_log(f1) + _log1p(-f2))
    end
    a2 = -n - tot / n
    return _Test(a2, NaN, 1 - _ad_inf(a2))
end

"""The runs test of the signs of residuals: too few runs say the model misses a trend."""
function runs_test(residuals)
    plus = 0
    minus = 0
    runs = 0
    lastsign = 0
    for r in _vec(residuals)
        s = r > 0 ? 1 : (r < 0 ? -1 : 0)
        s == 0 && continue
        if s > 0
            plus += 1
        else
            minus += 1
        end
        s != lastsign && (runs += 1)
        lastsign = s
    end
    n = Float64(plus + minus)
    e = 2.0 * plus * minus / n + 1
    v = (e - 1) * (e - 2) / (n - 1)
    z = v > 0 ? (runs - e) / _sqrt(v) : NaN
    return (runs = runs, expected = e, z = z, pvalue = norm_cdf(z))
end

"""The pulls (o - e) / σ: their mean and width, 0 and 1 for a good model."""
function pull_summary(observed, expected, errors=nothing)
    observed = _vec(observed); expected = _vec(expected); errors = _vec(errors)
    p = Float64[]
    for i in eachindex(observed)
        e = errors === nothing ? _sqrt(expected[i]) : errors[i]
        e > 0 && push!(p, (observed[i] - expected[i]) / e)
    end
    m = mean(p)
    s = std(p)
    return (mean = m.value, mean_error = m.error, std = s.value, std_error = s.error, n = length(p))
end

# ====================================================================================================================
# Resampling
# ====================================================================================================================

"""The bootstrap of a statistic: n resamples, seeded; its error, percentile interval at cl and bias."""
function bootstrap(x, statistic, n=1000, seed=1, cl=ONE_SIGMA)
    x = _vec(x)
    est = Float64(statistic(copy(x)))
    rng = Rng(seed)
    reps = zeros(n)
    nx = length(x)
    for r in 1:n
        sample = Float64[x[below(rng, nx) + 1] for _ in 1:nx]
        reps[r] = Float64(statistic(sample))
    end
    m = mean(reps)
    s = std(reps)
    sr = sort(reps)
    return (estimate = est, error = s.value, lo = quantile_sorted(sr, 0.5 * (1 - cl)),
            hi = quantile_sorted(sr, 1 - 0.5 * (1 - cl)), bias = m.value - est)
end

"""The jackknife of a statistic: its bias and error from the samples that leave one value out."""
function jackknife(x, statistic)
    x = _vec(x)
    n = length(x)
    est = Float64(statistic(copy(x)))
    t = Float64[Float64(statistic(vcat(x[1:i-1], x[i+1:end]))) for i in 1:n]
    mt = 0.0
    for v in t
        mt += v
    end
    mt /= n
    ss = 0.0
    for v in t
        ss += (v - mt) * (v - mt)
    end
    return (estimate = est, bias = (n - 1) * (mt - est), error = _sqrt((n - 1.0) / n * ss))
end

# ====================================================================================================================
# PDF uncertainties
# ====================================================================================================================

"""Symmetric Hessian PDF uncertainty, values as X1+, X1-, X2+, X2-..."""
function pdf_hessian_symmetric(values)
    v = _vec(values)
    s = 0.0
    for i in 1:2:length(v)-1
        d = v[i] - v[i + 1]
        s += d * d
    end
    return 0.5 * _sqrt(s)
end

"""Asymmetric Hessian PDF uncertainty around the central member's value."""
function pdf_hessian_asymmetric(central, values)
    v = _vec(values)
    p = 0.0
    m = 0.0
    for i in 1:2:length(v)-1
        a = v[i] - central
        b = v[i + 1] - central
        up = max(0.0, max(a, b))
        dn = max(0.0, max(-a, -b))
        p += up * up
        m += dn * dn
    end
    return _Asymmetric(_sqrt(p), _sqrt(m))
end

"""Monte Carlo replicas: their mean, standard deviation and the central interval holding cl of them."""
function pdf_replicas(values, cl=ONE_SIGMA)
    v = _vec(values)
    s = sort(v)
    return (mean = mean(v).value, std = std(v).value, lo = quantile_sorted(s, 0.5 * (1 - cl)),
            hi = quantile_sorted(s, 1 - 0.5 * (1 - cl)))
end

# ====================================================================================================================
# sWeights
# ====================================================================================================================

"""sWeights: pdf[e, k] the normalized density of species k at event e, yields[k] the fitted yields."""
function sweights(pdf, yields)
    pdf = _mat(pdf)
    yields = _vec(yields)
    ne = size(pdf, 1)
    ns = length(yields)
    vinv = zeros(ns, ns)
    den = zeros(ne)
    for e in 1:ne
        d = 0.0
        for k in 1:ns
            d += yields[k] * pdf[e, k]
        end
        den[e] = d
        for i in 1:ns, j in 1:ns
            vinv[i, j] += pdf[e, i] * pdf[e, j] / (d * d)
        end
    end
    v = _inverse(vinv)
    v === nothing && throw(ArgumentError("the species cannot be told apart: their densities are proportional"))
    w = zeros(ne, ns)
    for e in 1:ne, i in 1:ns
        s = 0.0
        for j in 1:ns
            s += v[i, j] * pdf[e, j]
        end
        w[e, i] = s / den[e]
    end
    return (weights = w, cov = v)
end

# ====================================================================================================================
# Fits
# ====================================================================================================================

"""The Δχ² of a coverage cl in dof dimensions: 1 for 68.27 % in one, 2.30 in two (ΔlnL is half)."""
delta_chi2(cl=ONE_SIGMA, dof=1) = chi2_ppf(cl, dof)

"""The ellipse of coverage cl of parameters i and j (from 1): (a, b, angle) (0.3935 gives the one-σ ellipse)."""
function error_ellipse(cov, i=1, j=2, cl=0.3934693402873666)
    cov = _mat(cov)
    k = _sqrt(chi2_ppf(cl, 2))
    a = cov[i, i]
    b = cov[j, j]
    c = cov[i, j]
    mid = 0.5 * (a + b)
    d = _sqrt(0.25 * (a - b) * (a - b) + c * c)
    l1 = mid + d
    l2 = max(0.0, mid - d)
    return (a = k * _sqrt(l1), b = k * _sqrt(l2), angle = 0.5 * atan(2 * c, a - b))
end

"""A polynomial fitted to y(x) ± ey by least squares: (params (constant first), cov, chi2, ndf, pvalue)."""
function polyfit(x, y, ey=nothing, degree=1)
    x = _vec(x); y = _vec(y); ey = _vec(ey)
    n = length(x)
    p = degree + 1
    ata = zeros(p, p)
    aty = zeros(p)
    for i in 1:n
        w = ey === nothing ? 1.0 : 1 / (ey[i] * ey[i])
        row = zeros(p)
        v = 1.0
        for k in 1:p
            row[k] = v
            v *= x[i]
        end
        for a in 1:p
            aty[a] += w * row[a] * y[i]
            for b in 1:p
                ata[a, b] += w * row[a] * row[b]
            end
        end
    end
    cov = _inverse(ata)
    cov === nothing && throw(ArgumentError("the fit is singular (too few distinct x)"))
    params = _matvec(cov, aty)
    chi2 = 0.0
    for i in 1:n
        f = 0.0
        v = 1.0
        for k in 1:p
            f += params[k] * v
            v *= x[i]
        end
        w = ey === nothing ? 1.0 : 1 / (ey[i] * ey[i])
        chi2 += w * (y[i] - f) * (y[i] - f)
    end
    ndf = n - p
    if ey === nothing && ndf > 0
        s2 = chi2 / ndf
        for a in 1:p, b in 1:p
            cov[a, b] *= s2
        end
    end
    return (params = params, cov = cov, chi2 = chi2, ndf = ndf,
            pvalue = (ey !== nothing && ndf > 0) ? chi2_sf(chi2, ndf) : NaN)
end

"""A calorimeter's resolution σ/E = a/sqrt(E) ⊕ b/E ⊕ c fitted to measurements."""
function calorimeter_resolution(energy, rel_sigma, rel_sigma_error)
    energy = _vec(energy); rel_sigma = _vec(rel_sigma); rel_sigma_error = _vec(rel_sigma_error)
    n = length(energy)
    ata = zeros(3, 3)
    aty = zeros(3)
    for i in 1:n
        yv = rel_sigma[i] * rel_sigma[i]
        e = 2 * rel_sigma[i] * rel_sigma_error[i]
        w = 1 / (e * e)
        row = (1 / energy[i], 1 / (energy[i] * energy[i]), 1.0)
        for a in 1:3
            aty[a] += w * row[a] * yv
            for b in 1:3
                ata[a, b] += w * row[a] * row[b]
            end
        end
    end
    cov = _inverse(ata)
    cov === nothing && throw(ArgumentError("the resolution fit is singular (three energies at least)"))
    q = _matvec(cov, aty)
    chi2 = 0.0
    for i in 1:n
        yv = rel_sigma[i] * rel_sigma[i]
        e = 2 * rel_sigma[i] * rel_sigma_error[i]
        f = q[1] / energy[i] + q[2] / (energy[i] * energy[i]) + q[3]
        chi2 += (yv - f) * (yv - f) / (e * e)
    end
    t = zeros(3)
    er = zeros(3)
    for k in 1:3
        t[k] = _sqrt(max(0.0, q[k]))
        er[k] = t[k] > 0 ? _sqrt(cov[k, k]) / (2 * t[k]) : _sqrt(_sqrt(cov[k, k]))
    end
    return (a = t[1], a_error = er[1], b = t[2], b_error = er[2], c = t[3], c_error = er[3], chi2 = chi2, ndf = n - 3)
end

_default_step(v) = v != 0 ? 0.1 * abs(v) : 0.1

function _fit_gradient(g, u, d, fu, errordef)
    m = length(u)
    grad = zeros(m)
    rel = _cbrt(3 * EPS * (1 + abs(fu) / errordef))
    for k in 1:m
        h = max(rel * d[k], 1e-13 * max(1.0, abs(u[k])))
        p = copy(u)
        q = copy(u)
        p[k] = u[k] + h
        q[k] = u[k] - h
        grad[k] = (g(p) - g(q)) / (p[k] - q[k])
    end
    return grad
end

function _fit_metric(d, errordef)
    m = length(d)
    h = zeros(m, m)
    for k in 1:m
        h[k, k] = d[k] * d[k] / (2 * errordef)
    end
    return h
end

_edm(grad, v) = 0.5 * _quadratic(v, grad)

_fit(params, errors, cov, fval, edm, calls, valid) =
    (params = params, errors = errors, cov = cov, fval = Float64(fval), edm = Float64(edm), calls = calls,
     valid = valid, chi2 = NaN, ndf = 0, pvalue = NaN)

function _minimize(f, x0, steps, errordef, fixed, hesse_wanted)
    errordef > 0 || throw(ArgumentError("errordef must be > 0 (1 for a chi2, 0.5 for a negative log-likelihood)"))
    x0 = _vec(x0)
    n = length(x0)
    index = [i for i in 1:n if fixed === nothing || !fixed[i]]
    base = copy(x0)
    calls = 0
    g = function (u)
        x = copy(base)
        for k in eachindex(index)
            x[index[k]] = u[k]
        end
        calls += 1
        return Float64(f(x))
    end
    m = length(index)
    d = zeros(m)
    u = zeros(m)
    for k in 1:m
        i = index[k]
        u[k] = x0[i]
        d[k] = (steps !== nothing && steps[i] > 0) ? steps[i] : _default_step(x0[i])
    end
    fu = g(u)
    isfinite(fu) || throw(ArgumentError("the function is not finite at the starting point"))
    m == 0 && return _fit(copy(x0), zeros(n), zeros(n, n), fu, 0.0, calls, true)
    hinv = _fit_metric(d, errordef)
    grad = _fit_gradient(g, u, d, fu, errordef)
    edm = _edm(grad, hinv)
    converged = false
    resets = 0
    flatcount = 0
    for _ in 1:(200 + 100 * m)
        if edm < 1e-14 * errordef
            converged = true
            break
        end
        p = zeros(m)
        for a in 1:m
            s = 0.0
            for b in 1:m
                s -= hinv[a, b] * grad[b]
            end
            p[a] = s
        end
        slope = _dot(grad, p)
        if !(slope < 0)
            hinv = _fit_metric(d, errordef)
            for a in 1:m
                p[a] = -hinv[a, a] * grad[a]
            end
            slope = _dot(grad, p)
            slope < 0 || break
        end
        alpha = 1.0
        fnew = NaN
        unew = u
        ok = false
        for _ in 1:60
            unew = [u[a] + alpha * p[a] for a in 1:m]
            fnew = g(unew)
            if isfinite(fnew) && fnew <= fu + 1e-4 * alpha * slope
                ok = true
                break
            end
            nxt = 0.1 * alpha
            if isfinite(fnew)
                den = 2 * (fnew - fu - slope * alpha)
                den > 0 && (nxt = -slope * alpha * alpha / den)
            end
            alpha = max(0.1 * alpha, min(0.5 * alpha, nxt))
        end
        if !ok
            if resets < 2
                resets += 1
                hinv = _fit_metric(d, errordef)
                edm = _edm(grad, hinv)
                continue
            end
            break
        end
        gnew = _fit_gradient(g, unew, d, fnew, errordef)
        s = [unew[a] - u[a] for a in 1:m]
        y = [gnew[a] - grad[a] for a in 1:m]
        sy = _dot(s, y)
        if sy > 0
            rho = 1 / sy
            hy = _matvec(hinv, y)
            yhy = _dot(y, hy)
            nxt = zeros(m, m)
            for a in 1:m, b in 1:m
                nxt[a, b] = hinv[a, b] - rho * (s[a] * hy[b] + hy[a] * s[b]) + (rho * rho * yhy + rho) * s[a] * s[b]
            end
            hinv = nxt
        end
        drop = fu - fnew
        u = copy(unew)
        fu = fnew
        grad = gnew
        edm = _edm(grad, hinv)
        for a in 1:m
            e = _sqrt(abs(2 * errordef * hinv[a, a]))
            (e > 0 && isfinite(e)) && (d[a] = e)
        end
        flatcount = drop <= 1e-15 * max(1.0, abs(fu)) ? flatcount + 1 : 0
        if flatcount >= 3
            converged = edm < 1e-4 * errordef
            break
        end
    end
    (!converged && edm < 1e-4 * errordef) && (converged = true)
    params = copy(x0)
    for k in 1:m
        params[index[k]] = u[k]
    end
    cov = zeros(n, n)
    valid = converged
    cov_free = nothing
    if hesse_wanted
        cov_free = _hesse_free(g, u, d, errordef)
        cov_free === nothing && (valid = false)
    end
    if cov_free === nothing
        cov_free = [2 * errordef * hinv[a, b] for a in 1:m, b in 1:m]
    else
        if _inverse(cov_free) !== nothing
            v = [cov_free[a, b] / (2 * errordef) for a in 1:m, b in 1:m]
            edm = _edm(grad, v)
        end
    end
    for a in 1:m, b in 1:m
        cov[index[a], index[b]] = cov_free[a, b]
    end
    errors = [_sqrt(max(0.0, cov[i, i])) for i in 1:n]
    return _fit(params, errors, cov, fu, edm, calls, valid)
end

function _hesse_free(g, u, d, errordef)
    m = length(u)
    scaled = v -> g([u[a] + d[a] * v[a] for a in 1:m])
    value = _hessian(scaled, zeros(m), _options())[1]
    h = [value[a, b] / (d[a] * d[b]) for a in 1:m, b in 1:m]
    _cholesky(h) === nothing && return nothing
    vi = _inverse(h)
    vi === nothing && return nothing
    for a in 1:m, b in 1:m
        vi[a, b] *= 2 * errordef
    end
    return _symmetrize!(vi)
end

"""
    minimize(f, x0, errordef=1.0, steps=nothing)

The minimum of f(params) from x0 and the covariance of its parameters: (params, errors, cov, fval, edm, calls, valid,
chi2, ndf, pvalue). errordef: 1 for a χ², 0.5 for a negative log-likelihood; steps: the parameters' starting errors
(nothing: a tenth of their values).
"""
minimize(f, x0, errordef=1.0, steps=nothing) = _minimize(f, x0, _vec(steps), Float64(errordef), nothing, true)

"""The covariance at a minimum x: 2 errordef H^-1 (nothing when H is not positive definite)."""
function hesse(f, x, errordef=1.0, steps=nothing)
    x = _vec(x)
    steps = _vec(steps)
    d = [(steps !== nothing && steps[i] > 0) ? steps[i] : _default_step(x[i]) for i in eachindex(x)]
    return _hesse_free(v -> Float64(f(copy(v))), copy(x), d, Float64(errordef))
end

function _profile_fit(f, fit, i, v, start, errordef)
    x = copy(start)
    x[i] = v
    fixed = fill(false, length(x))
    fixed[i] = true
    return _minimize(f, x, fit.errors, errordef, fixed, false)
end

"""f minimized over the other parameters at each value of parameter i (from 1)."""
function profile(f, fit, i, values, errordef=1.0)
    out = Float64[]
    start = copy(fit.params)
    for v in _vec(values)
        p = _profile_fit(f, fit, i, v, start, Float64(errordef))
        push!(out, p.fval)
        start = p.params
    end
    return out
end

function _minos_side(f, fit, i, errordef, direction)
    sigma = fit.errors[i] > 0 ? fit.errors[i] : _default_step(fit.params[i])
    target = _sqrt(errordef)
    t_a = 0.0
    h_a = 0.0
    t_lo = 0.0
    h_lo = 0.0
    t_hi = NaN
    h_hi = NaN
    t = sigma
    start = copy(fit.params)
    for _ in 1:60
        p = _profile_fit(f, fit, i, fit.params[i] + direction * t, start, errordef)
        rise = p.fval - fit.fval
        if !isfinite(rise)
            t_hi = t
            h_hi = Inf
            t = 0.5 * (t_lo + t)
            continue
        end
        start = p.params
        abs(rise - errordef) <= 1e-9 * errordef && return t
        h = _sqrt(max(0.0, rise))
        if h < target
            t_lo = t
            h_lo = h
        else
            t_hi = t
            h_hi = h
        end
        nxt = h != h_a ? t + (target - h) * (t - t_a) / (h - h_a) : NaN
        if isnan(t_hi)
            nxt > t || (nxt = 2 * t)
            nxt = min(nxt, t + 10 * max(sigma, t))
        elseif !(t_lo < nxt < t_hi)
            nxt = isinf(h_hi) ? NaN : t_lo + (target - h_lo) * (t_hi - t_lo) / (h_hi - h_lo)
            (t_lo < nxt < t_hi) || (nxt = 0.5 * (t_lo + t_hi))
        end
        t_a = t
        h_a = h
        abs(nxt - t) <= 1e-10 * max(sigma, t) && return nxt
        t = nxt
    end
    return t
end

"""The asymmetric errors of parameter i (from 1): where f, minimized over the others, rises by errordef."""
minos(f, fit, i, errordef=1.0) =
    _Asymmetric(_minos_side(f, fit, i, Float64(errordef), 1), _minos_side(f, fit, i, Float64(errordef), -1))

"""A least-squares fit of model(x, p) to y ± ey (ey nothing: unit errors, the covariance scaled by χ²/ndf)."""
function curve_fit(model, x, y, ey, p0)
    x = _vec(x); y = _vec(y); ey = _vec(ey)
    n = length(x)
    chi2 = function (p)
        s = 0.0
        for k in 1:n
            r = y[k] - model(x[k], p)
            s += ey === nothing ? r * r : r * r / (ey[k] * ey[k])
        end
        return s
    end
    p0 = _vec(p0)
    fit = _minimize(chi2, p0, nothing, 1.0, nothing, true)
    ndf = n - length(p0)
    if ey === nothing && ndf > 0
        scale = fit.fval / ndf
        cov = fit.cov .* scale
        errors = [_sqrt(max(0.0, cov[a, a])) for a in 1:length(p0)]
        return merge(fit, (errors = errors, cov = cov, chi2 = fit.fval, ndf = ndf, pvalue = NaN))
    end
    return merge(fit, (chi2 = fit.fval, ndf = ndf, pvalue = ndf > 0 ? chi2_sf(fit.fval, ndf) : NaN))
end

"""An unbinned maximum-likelihood fit of a normalized density pdf(x, p) to the values."""
function nll_fit(pdf, data, p0)
    data = _vec(data)
    nll_ = function (p)
        s = 0.0
        for v in data
            d = pdf(v, p)
            d > 0 || return Inf
            s -= _log(d)
        end
        return s
    end
    return _minimize(nll_, _vec(p0), nothing, 0.5, nothing, true)
end

_bin_integral(model, a, b, p) = (model(a, p) + 4 * model(0.5 * (a + b), p) + model(b, p)) / 6 * (b - a)

"""A binned Poisson likelihood fit of a density model(x, p) (events per unit of x) to a histogram, its χ² twice the
negative log-likelihood ratio to the saturated model."""
function poisson_fit(model, edges, counts, p0)
    edges = _vec(edges); counts = _vec(counts)
    length(edges) == length(counts) + 1 || throw(ArgumentError("n bins need n + 1 edges"))
    nll_ = function (p)
        s = 0.0
        for k in eachindex(counts)
            e = _bin_integral(model, edges[k], edges[k + 1], p)
            c = counts[k]
            if c > 0
                e > 0 || return Inf
                s += e - c + c * _log(c / e)
            else
                s += e
            end
        end
        return s
    end
    p0 = _vec(p0)
    fit = _minimize(nll_, p0, nothing, 0.5, nothing, true)
    dof = length(counts) - length(p0)
    c2 = 2 * fit.fval
    return merge(fit, (chi2 = c2, ndf = dof, pvalue = dof > 0 ? chi2_sf(c2, dof) : NaN))
end

"""A fitted curve at the points xs and its error band: (y, error)."""
function fit_band(model, xs, p, cov)
    xs = _vec(xs); p = _vec(p); cov = _mat(cov)
    np_ = length(p)
    d = [cov[a, a] > 0 ? _sqrt(cov[a, a]) : 0.0 for a in 1:np_]
    corr = [(d[a] > 0 && d[b] > 0) ? cov[a, b] / (d[a] * d[b]) : 0.0 for a in 1:np_, b in 1:np_]
    g = function (u)
        q = [p[a] + d[a] * u[a] for a in 1:np_]
        return Float64[Float64(model(xx, q)) for xx in xs]
    end
    u0 = zeros(np_)
    y = g(u0)
    value, err_, calls = _derivative_matrix(g, u0, _options())
    c = _carry(value, corr)
    return (y = y, error = [_sqrt(c[i, i]) for i in eachindex(y)])
end

# ====================================================================================================================
# Roots and minima of one variable
# ====================================================================================================================

function _zero(f, a, b, tol)
    fa = f(a)
    fb = f(b)
    fa == 0 && return a
    fb == 0 && return b
    (isnan(fa) || isnan(fb) || (fa > 0) == (fb > 0)) && return NaN
    c = b
    fc = fb
    d = b - a
    e = d
    for _ in 1:300
        if (fb > 0 && fc > 0) || (fb < 0 && fc < 0)
            c = a
            fc = fa
            d = b - a
            e = d
        end
        if abs(fc) < abs(fb)
            a = b
            b = c
            c = a
            fa = fb
            fb = fc
            fc = fa
        end
        tol1 = 2 * EPS * abs(b) + 0.5 * tol
        xm = 0.5 * (c - b)
        (abs(xm) <= tol1 || fb == 0) && return b
        if abs(e) >= tol1 && abs(fa) > abs(fb)
            s = fb / fa
            if a == c
                p = 2 * xm * s
                q = 1 - s
            else
                qq = fa / fc
                r = fb / fc
                p = s * (2 * xm * qq * (qq - r) - (b - a) * (r - 1))
                q = (qq - 1) * (r - 1) * (s - 1)
            end
            p > 0 && (q = -q)
            p = abs(p)
            min1 = 3 * xm * q - abs(tol1 * q)
            min2 = abs(e * q)
            if 2 * p < min(min1, min2)
                e = d
                d = p / q
            else
                d = xm
                e = d
            end
        else
            d = xm
            e = d
        end
        a = b
        fa = fb
        b += abs(d) > tol1 ? d : (xm >= 0 ? tol1 : -tol1)
        fb = f(b)
        isnan(fb) && return NaN
    end
    return b
end

const _GOLD = 0.3819660112501051

function _minimum(f, a, b, tol)
    sqrt_eps = 1.4901161193847656e-8
    x = a + _GOLD * (b - a)
    w = x
    v = x
    fx = f(x)
    fw = fx
    fv = fx
    d = 0.0
    e = 0.0
    for _ in 1:500
        xm = 0.5 * (a + b)
        tol1 = sqrt_eps * abs(x) + tol / 3
        tol2 = 2 * tol1
        abs(x - xm) <= tol2 - 0.5 * (b - a) && break
        golden = true
        if abs(e) > tol1
            r = (x - w) * (fx - fv)
            q = (x - v) * (fx - fw)
            p = (x - v) * q - (x - w) * r
            q = 2 * (q - r)
            if q > 0
                p = -p
            else
                q = -q
            end
            etemp = e
            e = d
            if abs(p) < abs(0.5 * q * etemp) && p > q * (a - x) && p < q * (b - x)
                d = p / q
                u = x + d
                if u - a < tol2 || b - u < tol2
                    d = xm >= x ? tol1 : -tol1
                end
                golden = false
            end
        end
        if golden
            e = x >= xm ? a - x : b - x
            d = _GOLD * e
        end
        u = abs(d) >= tol1 ? x + d : x + (d >= 0 ? tol1 : -tol1)
        fu = f(u)
        if fu <= fx
            if u >= x
                a = x
            else
                b = x
            end
            v = w
            fv = fw
            w = x
            fw = fx
            x = u
            fx = fu
        else
            if u < x
                a = u
            else
                b = u
            end
            if fu <= fw || w == x
                v = w
                fv = fw
                w = u
                fw = fu
            elseif fu <= fv || v == x || v == w
                v = u
                fv = fu
            end
        end
    end
    return x
end

# ====================================================================================================================
# Hypothesis tests of a counting experiment in bins
# ====================================================================================================================

function _term(k, lam)
    if k > 0
        return lam > 0 ? lam - k + k * _log(k / lam) : Inf
    end
    return lam
end

function _fraction_above(srt, q)
    lo = 0
    hi = length(srt)
    while lo < hi
        mid = (lo + hi) ÷ 2
        if srt[mid + 1] < q
            lo = mid + 1
        else
            hi = mid
        end
    end
    return (length(srt) - lo) / length(srt)
end

"""
    CountingModel(n, s, b, sigma_b=nothing)

n_i ~ Poisson(mu s_i + beta_i); a background known to ± sigma_i constrained by an auxiliary measurement
m_i = tau_i b_i ~ Poisson(tau_i beta_i), tau_i = b_i / sigma_i² (sigma_i = 0: beta_i = b_i). The backgrounds are
profiled in closed form. nll(model, mu), mu_hat, q0, qmu, qmu_tilde, asimov, discovery, discovery_expected, cls,
mu_interval, upper_limit, cls_toys, discovery_toys and upper_limit_toys take it first.
"""
mutable struct CountingModel
    n::Vector{Float64}
    s::Vector{Float64}
    b::Vector{Float64}
    tau::Vector{Float64}
    m::Vector{Float64}
    aux::Vector{Bool}
    mu_min::Float64
    scale::Float64
    muhat::Float64
    nllhat::Float64
    fitted::Bool
end

function CountingModel(n, s, b, sigma_b=nothing)
    s = _vec(s)
    k = length(s)
    n = _vec(n)
    b = _vec(b)
    sigma_b = _vec(sigma_b)
    (length(n) != k || length(b) != k || (sigma_b !== nothing && length(sigma_b) != k)) &&
        throw(ArgumentError("n, s, b and sigma_b need one entry per bin"))
    tau = zeros(k)
    m = zeros(k)
    aux = fill(false, k)
    lo = -Inf
    sum_s = 0.0
    sum_n = 0.0
    for i in 1:k
        (n[i] < 0 || s[i] < 0 || b[i] < 0) && throw(ArgumentError("counts, signals and backgrounds are >= 0"))
        sig = sigma_b === nothing ? 0.0 : sigma_b[i]
        if sig > 0 && b[i] > 0
            aux[i] = true
            tau[i] = b[i] / (sig * sig)
            m[i] = tau[i] * b[i]
        elseif s[i] > 0
            lo = max(lo, -b[i] / s[i])
        end
        sum_s += s[i]
        sum_n += n[i]
    end
    sum_s > 0 || throw(ArgumentError("the signal is zero in every bin"))
    return CountingModel(n, s, b, tau, m, aux, lo, _sqrt(sum_n + 1) / sum_s, NaN, NaN, false)
end

function _beta_hat(c::CountingModel, i, mu, nn, mm)
    c.aux[i] || return c.b[i]
    t = c.tau[i]
    ms = mu * c.s[i]
    a = nn[i] + mm[i] - (1 + t) * ms
    d = _sqrt(max(0.0, a * a + 4 * (1 + t) * mm[i] * ms))
    return a >= 0 ? (a + d) / (2 * (1 + t)) : 2 * mm[i] * ms / (d - a)
end

function _nll(c::CountingModel, mu, nn, mm)
    total = 0.0
    for i in eachindex(c.s)
        beta = _beta_hat(c, i, mu, nn, mm)
        total += _term(nn[i], mu * c.s[i] + beta)
        c.aux[i] && (total += _term(mm[i], c.tau[i] * beta))
    end
    return total
end

"""The profile negative log-likelihood of the data at mu."""
nll(c::CountingModel, mu) = _nll(c, mu, c.n, c.m)

function _muhat(c::CountingModel, nn, mm)
    f = mu -> _nll(c, mu, nn, mm)
    sum_n = 0.0
    sum_b = 0.0
    sum_s = 0.0
    for i in eachindex(c.s)
        sum_n += nn[i]
        sum_b += c.b[i]
        sum_s += c.s[i]
    end
    w = c.scale
    x = (sum_n - sum_b) / sum_s
    x <= c.mu_min && (x = c.mu_min + 0.5 * w)
    fx = f(x)
    left = max(c.mu_min, x - w)
    right = x + w
    fl = f(left)
    fr = f(right)
    guard = 0
    while fl < fx && left > c.mu_min && guard < 200
        right = x
        x = left
        fx = fl
        w *= 2
        left = max(c.mu_min, x - w)
        fl = f(left)
        guard += 1
    end
    guard = 0
    while fr < fx && guard < 200
        left = x
        x = right
        fx = fr
        w *= 2
        right = x + w
        fr = f(right)
        guard += 1
    end
    return _minimum(f, left, right, 1e-10 * c.scale)
end

"""The fitted signal strength."""
function mu_hat(c::CountingModel)
    if !c.fitted
        c.muhat = _muhat(c, c.n, c.m)
        c.nllhat = nll(c, c.muhat)
        c.fitted = true
    end
    return c.muhat
end

function _q0(c::CountingModel, nn, mm)
    mh = _muhat(c, nn, mm)
    mh <= 0 && return 0.0
    return max(0.0, 2 * (_nll(c, 0.0, nn, mm) - _nll(c, mh, nn, mm)))
end

function _qmu_tilde(c::CountingModel, mu, nn, mm)
    mh = _muhat(c, nn, mm)
    mh > mu && return 0.0
    mh < 0 && return max(0.0, 2 * (_nll(c, mu, nn, mm) - _nll(c, 0.0, nn, mm)))
    return max(0.0, 2 * (_nll(c, mu, nn, mm) - _nll(c, mh, nn, mm)))
end

function q0(c::CountingModel)
    mh = mu_hat(c)
    mh <= 0 && return 0.0
    return max(0.0, 2 * (nll(c, 0.0) - c.nllhat))
end

function qmu(c::CountingModel, mu)
    mh = mu_hat(c)
    mh > mu && return 0.0
    return max(0.0, 2 * (nll(c, mu) - c.nllhat))
end

function qmu_tilde(c::CountingModel, mu)
    mh = mu_hat(c)
    mh > mu && return 0.0
    mh < 0 && return max(0.0, 2 * (nll(c, mu) - nll(c, 0.0)))
    return max(0.0, 2 * (nll(c, mu) - c.nllhat))
end

asimov(c::CountingModel, mu) = Float64[mu * c.s[i] + c.b[i] for i in eachindex(c.s)]

function _qmu_asimov(c::CountingModel, mu)
    na = asimov(c, 0.0)
    return max(0.0, 2 * (_nll(c, mu, na, c.m) - _nll(c, 0.0, na, c.m)))
end

discovery(c::CountingModel) = discovery_from_q0(q0(c))
discovery_expected(c::CountingModel) = discovery_from_q0(_q0(c, asimov(c, 1.0), c.m))
cls(c::CountingModel, mu) = cls_asymptotic(qmu_tilde(c, mu), _qmu_asimov(c, mu))

function mu_interval(c::CountingModel, cl)
    mh = mu_hat(c)
    cut = chi2_ppf(cl, 1)
    t = mu -> 2 * (nll(c, mu) - c.nllhat) - cut
    w = c.scale
    hi = mh + w
    guard = 0
    while t(hi) < 0 && guard < 200
        w *= 2
        hi = mh + w
        guard += 1
    end
    upper = _zero(t, mh, hi, 1e-12 * c.scale)
    w = c.scale
    lo = max(c.mu_min, mh - w)
    guard = 0
    while t(lo) < 0 && lo > c.mu_min && guard < 200
        w *= 2
        lo = max(c.mu_min, mh - w)
        guard += 1
    end
    lower = t(lo) < 0 ? lo : _zero(t, lo, mh, 1e-12 * c.scale)
    return _Estimate(mh, lower, upper)
end

function _limit_of(c::CountingModel, g)
    lo = 0.0
    hi = max(mu_hat(c), 0.0) + 2 * c.scale
    guard = 0
    while g(hi) > 0 && guard < 300
        lo = hi
        hi *= 2
        guard += 1
    end
    return _zero(g, lo, hi, 1e-10 * c.scale)
end

function upper_limit(c::CountingModel, cl::Real)
    alpha = 1 - cl
    obs = _limit_of(c, mu -> cls(c, mu).cls - alpha)
    expected = Float64[]
    for k in -2:2
        push!(expected, _limit_of(c, mu -> norm_sf(_sqrt(_qmu_asimov(c, mu)) - k) / norm_cdf(k) - alpha))
    end
    return _Limit(obs, expected)
end

function _toys(c::CountingModel, mu, ntoys, rng)
    k = length(c.s)
    beta = [_beta_hat(c, i, mu, c.n, c.m) for i in 1:k]
    out = Tuple{Vector{Float64},Vector{Float64}}[]
    for _ in 1:ntoys
        nn = zeros(k)
        mm = zeros(k)
        for i in 1:k
            nn[i] = Float64(poisson(rng, mu * c.s[i] + beta[i]))
            mm[i] = c.aux[i] ? Float64(poisson(rng, c.tau[i] * beta[i])) : c.m[i]
        end
        push!(out, (nn, mm))
    end
    return out
end

function cls_toys(c::CountingModel, mu, ntoys::Integer, seed::Integer)
    ntoys >= 1 || throw(ArgumentError("at least one toy"))
    rng = Rng(seed)
    sb = _toys(c, mu, ntoys, rng)
    bo = _toys(c, 0.0, ntoys, rng)
    qsb = sort([_qmu_tilde(c, mu, t[1], t[2]) for t in sb])
    qb = sort([_qmu_tilde(c, mu, t[1], t[2]) for t in bo])
    qobs = qmu_tilde(c, mu)
    clsb = _fraction_above(qsb, qobs)
    clb = _fraction_above(qb, qobs)
    e = Float64[]
    for k in -2:2
        q = quantile_sorted(qb, norm_cdf(-k))
        pb = _fraction_above(qb, q)
        push!(e, pb > 0 ? _fraction_above(qsb, q) / pb : NaN)
    end
    return _Cls(clb > 0 ? clsb / clb : NaN, clsb, clb, e)
end

function discovery_toys(c::CountingModel, ntoys::Integer, seed::Integer)
    ntoys >= 1 || throw(ArgumentError("at least one toy"))
    rng = Rng(seed)
    bo = _toys(c, 0.0, ntoys, rng)
    q = sort([_q0(c, t[1], t[2]) for t in bo])
    p = _fraction_above(q, q0(c))
    return _Significance(norm_isf(p), p)
end

function upper_limit_toys(c::CountingModel, cl::Real, ntoys::Integer, seed::Integer)
    alpha = 1 - cl
    asym = upper_limit(c, cl)
    centre = asym.observed > 0 ? asym.observed : asym.expected[3]
    points = 12
    mus = [centre * (0.2 + 2.8 * k / (points - 1.0)) for k in 0:points-1]
    curves = zeros(6, points)
    for k in 1:points
        r = cls_toys(c, mus[k], ntoys, seed)
        curves[1, k] = r.cls
        for e in 1:5
            curves[e + 1, k] = r.expected[e]
        end
    end
    obs = _crossing(mus, curves[1, :], alpha)
    return _Limit(obs, [_crossing(mus, curves[e + 1, :], alpha) for e in 1:5])
end

function _crossing(x, y, alpha)
    for k in 1:length(x)-1
        if y[k] >= alpha && y[k + 1] < alpha
            y[k + 1] > 0 || return x[k] + (x[k + 1] - x[k]) * (y[k] - alpha) / (y[k] - y[k + 1])
            a = _log(y[k])
            c = _log(y[k + 1])
            return x[k] + (x[k + 1] - x[k]) * (a - _log(alpha)) / (a - c)
        end
    end
    return NaN
end

"""The p-value and significance of a discovery test statistic q0."""
function discovery_from_q0(q)
    z = _sqrt(max(0.0, q))
    return _Significance(z, norm_sf(z))
end

"""CLs from q̃_μ of the data and q_μ,A of the background-only Asimov data, with the expected band."""
function cls_asymptotic(qtilde, q_a)
    sq = _sqrt(max(0.0, qtilde))
    sa = _sqrt(max(0.0, q_a))
    if qtilde <= q_a
        clsb = norm_sf(sq)
        clb = norm_cdf(sa - sq)
    else
        clsb = norm_sf((qtilde + q_a) / (2 * sa))
        clb = norm_sf((qtilde - q_a) / (2 * sa))
    end
    e = Float64[norm_sf(sa - k) / norm_cdf(k) for k in -2:2]
    return _Cls(clsb / clb, clsb, clb, e)
end

"""The profile negative log-likelihood at strength mu (n counts, s signal, b background ± sigma_b per bin)."""
profile_nll(mu, n, s, b, sigma_b=nothing) = nll(CountingModel(n, s, b, sigma_b), mu)

"""The fitted signal strength and half the width of its 68.27 % profile-likelihood interval."""
function fit_mu(n, s, b, sigma_b=nothing)
    e = mu_interval(CountingModel(n, s, b, sigma_b), ONE_SIGMA)
    return _Value(e.value, 0.5 * (e.hi - e.lo))
end

q0(n, s, b, sigma_b=nothing) = q0(CountingModel(n, s, b, sigma_b))
qmu(mu, n, s, b, sigma_b=nothing) = qmu(CountingModel(n, s, b, sigma_b), mu)
qmu_tilde(mu, n, s, b, sigma_b=nothing) = qmu_tilde(CountingModel(n, s, b, sigma_b), mu)
"""The observed discovery significance, asymptotic."""
discovery(n, s, b, sigma_b=nothing) = discovery(CountingModel(n, s, b, sigma_b))
"""The median discovery significance expected for the signal s."""
discovery_expected(s, b, sigma_b=nothing) = discovery_expected(CountingModel(b, s, b, sigma_b))
"""CLs at strength mu, asymptotic, with the expected band."""
cls(mu::Real, n, s, b, sigma_b=nothing) = cls(CountingModel(n, s, b, sigma_b), mu)
"""The upper limit on the signal strength at cl, asymptotic CLs: (observed, expected[-2..+2])."""
upper_limit_cls(n, s, b, sigma_b=nothing, cl=0.95) = upper_limit(CountingModel(n, s, b, sigma_b), cl)
"""The profile-likelihood interval of the signal strength at cl: (value, lo, hi)."""
mu_interval(n, s, b, sigma_b=nothing, cl=ONE_SIGMA) = mu_interval(CountingModel(n, s, b, sigma_b), cl)
"""CLs at strength mu from pseudo-experiments."""
cls_toys(mu::Real, n, s, b, sigma_b=nothing, ntoys=1000, seed=1) = cls_toys(CountingModel(n, s, b, sigma_b), mu, ntoys, seed)
"""The discovery significance from pseudo-experiments of the background alone."""
discovery_toys(n, s, b, sigma_b=nothing, ntoys=1000, seed=1) = discovery_toys(CountingModel(n, s, b, sigma_b), ntoys, seed)
"""The upper limit at cl from CLs computed with pseudo-experiments."""
upper_limit_toys(n, s, b, sigma_b=nothing, cl=0.95, ntoys=1000, seed=1) =
    upper_limit_toys(CountingModel(n, s, b, sigma_b), cl, ntoys, seed)
"""The Asimov counts mu s + b."""
asimov(s, b, mu=0.0) = (s = _vec(s); b = _vec(b); Float64[mu * s[i] + b[i] for i in eachindex(s)])

# ====================================================================================================================
# For Sphere's checks
# ====================================================================================================================

"""Every number of a result, in order: named tuples, tuples, vectors (matrices row by row) and numbers flattened
(nothing as NaN)."""
flat(v) = _flat!(Float64[], v)
_flat!(out, ::Nothing) = push!(out, NaN)
_flat!(out, v::Bool) = push!(out, v ? 1.0 : 0.0)
_flat!(out, v::Real) = push!(out, Float64(v))
function _flat!(out, v::AbstractMatrix)
    for i in 1:size(v, 1), j in 1:size(v, 2)
        _flat!(out, v[i, j])
    end
    return out
end
function _flat!(out, v::Union{AbstractVector,Tuple,NamedTuple})
    for e in v
        _flat!(out, e)
    end
    return out
end

"""The rows of numbers of a text file, one row per line; empty lines and lines starting with # are skipped."""
function read_rows(path)
    rows = Vector{Vector{Float64}}()
    for line in eachline(path)
        t = strip(line)
        (isempty(t) || startswith(t, "#")) && continue
        push!(rows, [parse(Float64, w) for w in split(t)])
    end
    return rows
end

end # module
