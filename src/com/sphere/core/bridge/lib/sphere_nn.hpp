// sphere_nn.hpp
//
// A network trained in Sphere (sphere_ml: PyTorch or Keras) run from C++: a ROOT macro, a Geant4 program (a
// tagger in an analysis, a fast simulation), any program of C++11 or newer (every standard from C++11 to C++26
// builds it as it is), with nothing but this header and
// sphere_spx.hpp -- no LibTorch, no TensorFlow, no ONNX Runtime. The seven networks of sphere_ml's zoo (an
// MLP, Deep Sets, an Energy Flow Network, ParticleNet, a Particle Transformer, and the Lorentz invariant LorentzNet and
// PELICAN, which see a jet through its particles' Minkowski products only) are evaluated in double precision with the
// formulas and in the order of sphere_ml's numpy reference, which ':ml crosscheck' holds them to; the weights are
// read in place from the mapped export, not copied.
//
//     #include "sphere_nn.hpp"
//     sphere::nn::Network net("tagger");                  // $SPHERE_BRIDGE/models/tagger.snn.spx
//     std::vector<double> p = net.probabilities(x, mask, hl);
//
// x holds a jet's particles, points x features, row by row, raw as sphere_ml's datasets hold them (log pt,
// log E, log pt/ptJ, log E/EJ, delta eta, delta phi, delta R by default); mask is 1 for a particle, 0 for
// padding; hl the raw high-level features (the MLP's only input). The network standardizes them itself, and
// its probabilities go through the calibration ':ml calibrate' wrote into it (a temperature, or an isotonic
// map of P(signal)), as Python's and Java's do.

#ifndef SPHERE_NN_HPP
#define SPHERE_NN_HPP

// The standard this header needs (MSVC says its own in _MSVC_LANG); Sphere reads the number to give a compiler older
// than that by default the -std it lacks.
#if (defined(_MSVC_LANG) && _MSVC_LANG < 201103L) || (!defined(_MSVC_LANG) && __cplusplus < 201103L)
#error "sphere_nn.hpp needs C++11 or newer: give this compiler -std=c++11 (or a later standard)"
#endif

#include "sphere_spx.hpp"

#include <algorithm>
#include <cmath>
#include <iterator>
#include <map>
#include <numeric>
#include <stdexcept>
#include <string>
#include <vector>

// std::stable_sort, unless it would warn inside the standard library: clang with a libstdc++ older than GCC 13's, in
// C++14 or later, where the std::get_temporary_buffer its stable_sort calls is marked deprecated (C++17's deprecation,
// and C++14's in the libstdc++ before GCC 12). There the same sort is made by merging, which keeps equal elements in
// their order as stable_sort does: the same order, element for element. -DSPHERE_STABLE_SORT_MERGE=1 (or =0) chooses
// the one or the other everywhere.
#ifndef SPHERE_STABLE_SORT_MERGE
#if defined(__clang__) && defined(__GLIBCXX__) && (!defined(_GLIBCXX_RELEASE) || _GLIBCXX_RELEASE < 13) \
    && __cplusplus >= 201402L
#define SPHERE_STABLE_SORT_MERGE 1
#else
#define SPHERE_STABLE_SORT_MERGE 0
#endif
#endif

namespace sphere {
namespace nn {

/** std::stable_sort, or the same sort by merging where SPHERE_STABLE_SORT_MERGE says so (see above). */
template <class It, class Less>
inline void stable_sort_(It first, It last, Less less) {
#if SPHERE_STABLE_SORT_MERGE
    typedef typename std::iterator_traits<It>::value_type T;
    typedef typename std::vector<T>::difference_type D;
    std::vector<T> a(first, last);
    const D n = static_cast<D>(a.size());
    if (n < 2) return;
    std::vector<T> b(a);
    for (D w = 1; w < n; w *= 2) {
        for (D i = 0; i < n; i += 2 * w) {
            const D m = std::min(i + w, n), e = std::min(i + 2 * w, n);
            std::merge(a.begin() + i, a.begin() + m, a.begin() + m, a.begin() + e, b.begin() + i, less);
        }
        a.swap(b);
    }
    std::copy(a.begin(), a.end(), first);
#else
    std::stable_sort(first, last, less);
#endif
}

using Vec = std::vector<double>;

class Network {
public:
    explicit Network(const std::string& nameOrPath) {
        std::string path = nameOrPath;
        if (path.find('/') == std::string::npos && path.find('\\') == std::string::npos
            && path.find(".spx") == std::string::npos)
            path = spx::bridge_folder() + "/models/" + path + ".snn.spx";
        file_.open(path);
        meta_ = file_.meta();
        if (meta_["Kind"] != "sphere-nn") throw std::runtime_error(path + " is not a network exported by sphere_ml");
        model_ = meta_["Model"];
        name_ = meta_["Name"];
        classes_ = std::stoi(meta_["NClasses"]);
        features_ = std::stoi(meta_["Features"]);
        points_ = std::stoi(meta_["Points"]);
        highLevel_ = std::stoi(meta_["HighLevel"]);
        ptIndex_ = std::stoi(meta_["PtIndex"]);
        coords_ = ints(meta_["Coords"]);
        if (model_ == "mlp") {
            widths_ = ints(meta_["Widths"]);
        } else if (model_ == "deepsets" || model_ == "efn") {
            phi_ = ints(meta_["Phi"]);
            rho_ = ints(meta_["Rho"]);
        } else if (model_ == "particlenet") {
            k_ = std::stoi(meta_["K"]);
            std::string bs = meta_["Blocks"];
            size_t at = 0;
            while (at <= bs.size()) {
                const size_t semi = bs.find(';', at);
                blocks_.push_back(ints(bs.substr(at, semi == std::string::npos ? std::string::npos : semi - at)));
                if (semi == std::string::npos) break;
                at = semi + 1;
            }
        } else if (model_ == "transformer") {
            dim_ = std::stoi(meta_["Dim"]);
            heads_ = std::stoi(meta_["Heads"]);
            layers_ = std::stoi(meta_["Layers"]);
        } else if (model_ == "lorentznet") {
            dim_ = std::stoi(meta_["Dim"]);
            msg_ = std::stoi(meta_["Msg"]);
            layers_ = std::stoi(meta_["Layers"]);
            coef_ = std::stod(meta_["Coef"]);
            scale_ = std::stod(meta_["Scale"]);
        } else if (model_ == "pelican") {
            channels_ = std::stoi(meta_["Channels"]);
            layers_ = std::stoi(meta_["Layers"]);
            scale_ = std::stod(meta_["Scale"]);
        } else {
            throw std::runtime_error("no network " + model_ + " in this header (mlp, deepsets, efn, particlenet, transformer,"
                                     " lorentznet, pelican)");
        }
        for (const auto& s : file_.sections())
            if (s.second.type == spx::F64) w_[s.first] = file_.f64(s.first, &n_[s.first]);
        calibration_ = meta_.count("Calibration") ? meta_["Calibration"] : "";
        if (meta_.count("Temperature")) temperature_ = std::stod(meta_["Temperature"]);
        if (calibration_ == "isotonic" && (!w_.count("calib.x") || !w_.count("calib.y") || n_["calib.x"] != n_["calib.y"]))
            throw std::runtime_error(path + ": an isotonic calibration without its knots");
    }

    /** The calibration ':ml calibrate' wrote: "", "temperature" or "isotonic". */
    const std::string& calibration() const { return calibration_; }

    const std::string& model() const { return model_; }
    const std::string& name() const { return name_; }
    int classes() const { return classes_; }
    int points() const { return points_; }
    int features() const { return features_; }
    int highLevel() const { return highLevel_; }

    /** The logits of one jet: x is points x features (any number of points: padded or cut to the network's). */
    Vec logits(const Vec& x, const Vec& mask, const Vec& hl = Vec()) const {
        if (model_ == "mlp") {
            Vec h(highLevel_);
            const double* mean = at("norm.hl_mean");
            const double* sd = at("norm.hl_std");
            for (int f = 0; f < highLevel_; ++f) h[f] = (hl.at(f) - mean[f]) / sd[f];
            return mlp("mlp", h, static_cast<int>(widths_.size()) + 1, true);
        }
        const int n = points_, given = static_cast<int>(mask.size());
        const double* mean = at("norm.x_mean");
        const double* sd = at("norm.x_std");
        std::vector<Vec> xs(n, Vec(features_, 0.0)), pts(n, Vec(coords_.size(), 0.0));
        Vec m(n, 0.0), pt(n, 0.0);
        for (int i = 0; i < n && i < given; ++i) {
            m[i] = mask[i];
            for (int f = 0; f < features_; ++f) xs[i][f] = (x[i * features_ + f] - mean[f]) / sd[f] * m[i];
            for (size_t c = 0; c < coords_.size(); ++c) pts[i][c] = x[i * features_ + coords_[c]];
            pt[i] = std::exp(x[i * features_ + ptIndex_]) * m[i];
        }
        if (model_ == "deepsets") return deepsets(xs, m);
        if (model_ == "efn") return efn(pts, pt);
        if (model_ == "particlenet") return particleNet(xs, pts, m);
        if (model_ == "lorentznet") return lorentzNet(gram(pts, pt, m), m);
        if (model_ == "pelican") return pelican(gram(pts, pt, m), m);
        return transformer(xs, pts, pt, m);
    }

    /** The classes' probabilities of one jet, through the network's calibration if it has one. */
    Vec probabilities(const Vec& x, const Vec& mask, const Vec& hl = Vec()) const {
        return calibrated(logits(x, mask, hl));
    }

    // Logits made probabilities as sphere_ml.calibrated does: softmax(logits / T) for a temperature; P(signal)
    // through the isotonic map (linear between its knots, its end levels beyond, np.interp's formula).
    Vec calibrated(Vec z) const {
        if (calibration_ == "temperature")
            for (double& v : z) v /= temperature_;
        const double mx = *std::max_element(z.begin(), z.end());
        double s = 0;
        for (double& v : z) s += (v = std::exp(v - mx));
        for (double& v : z) v /= s;
        if (calibration_ == "isotonic" && z.size() == 2) {
            const double p1 = std::min(1.0, std::max(0.0, interp(z[1], at("calib.x"), at("calib.y"),
                                                                 static_cast<int>(n_.at("calib.x")))));
            z = {1.0 - p1, p1};
        }
        return z;
    }

    static double interp(double v, const double* xs, const double* ys, int n) {
        if (v >= xs[n - 1]) return ys[n - 1];
        if (v < xs[0]) return ys[0];
        int lo = 0, hi = n - 1;   // xs[lo] <= v < xs[hi]
        while (hi - lo > 1) {
            const int mid = (lo + hi) / 2;
            if (xs[mid] <= v) lo = mid; else hi = mid;
        }
        if (xs[lo] == v) return ys[lo];
        const double slope = (ys[lo + 1] - ys[lo]) / (xs[lo + 1] - xs[lo]);
        return slope * (v - xs[lo]) + ys[lo];
    }

private:
    static constexpr double BIG = 1.0e9;

    static std::vector<int> ints(const std::string& s) {
        std::vector<int> out;
        size_t at = 0;
        while (at < s.size()) {
            size_t comma = s.find(',', at);
            if (comma == std::string::npos) comma = s.size();
            const std::string t = s.substr(at, comma - at);
            if (!t.empty()) out.push_back(std::stoi(t));
            at = comma + 1;
        }
        return out;
    }

    const double* at(const std::string& name) const {
        auto it = w_.find(name);
        if (it == w_.end()) throw std::runtime_error(name_ + ": no weight " + name);
        return it->second;
    }

    std::int64_t size(const std::string& name) const { return n_.at(name); }

    /** x W + b, W as numpy's (in, out) row-major. */
    Vec dense(const std::string& name, const Vec& x) const {
        const double* W = at(name + ".W");
        const double* b = at(name + ".b");
        const int out = static_cast<int>(size(name + ".b")), in = static_cast<int>(x.size());
        Vec y(b, b + out);
        for (int i = 0; i < in; ++i) {
            const double xi = x[i];
            if (xi == 0) continue;
            const double* row = W + static_cast<std::int64_t>(i) * out;
            for (int o = 0; o < out; ++o) y[o] += xi * row[o];
        }
        return y;
    }

    static Vec& relu(Vec& x) {
        for (double& v : x) v = std::max(v, 0.0);
        return x;
    }

    Vec mlp(const std::string& prefix, Vec x, int n, bool lastLinear) const {
        for (int i = 0; i < n; ++i) {
            x = dense(prefix + "." + std::to_string(i), x);
            if (i < n - 1 || !lastLinear) relu(x);
        }
        return x;
    }

    Vec norm(const std::string& name, const Vec& x) const {
        const double* g = at(name + ".g");
        const double* b = at(name + ".b");
        double m = 0, v = 0;
        for (double a : x) m += a;
        m /= x.size();
        for (double a : x) v += (a - m) * (a - m);
        v /= x.size();
        const double s = std::sqrt(v + 1e-5);
        Vec out(x.size());
        for (size_t i = 0; i < x.size(); ++i) out[i] = (x[i] - m) / s * g[i] + b[i];
        return out;
    }

    Vec deepsets(const std::vector<Vec>& xs, const Vec& m) const {
        Vec sum;
        for (size_t i = 0; i < xs.size(); ++i) {
            const Vec h = mlp("phi", xs[i], static_cast<int>(phi_.size()), false);
            if (sum.empty()) sum.assign(h.size(), 0.0);
            for (size_t c = 0; c < h.size(); ++c) sum[c] += h[c] * m[i];
        }
        return mlp("rho", sum, static_cast<int>(rho_.size()) + 1, true);
    }

    // F(sum_i z_i Phi(deta_i, dphi_i)), z_i the particle's share of the jet's pt: infrared and collinear safe.
    Vec efn(const std::vector<Vec>& pts, const Vec& pt) const {
        const double total = std::max(std::accumulate(pt.begin(), pt.end(), 0.0), 1e-30);
        Vec sum;
        for (size_t i = 0; i < pts.size(); ++i) {
            const Vec h = mlp("phi", pts[i], static_cast<int>(phi_.size()), false);
            if (sum.empty()) sum.assign(h.size(), 0.0);
            const double z = pt[i] / total;
            for (size_t c = 0; c < h.size(); ++c) sum[c] += h[c] * z;
        }
        return mlp("rho", sum, static_cast<int>(rho_.size()) + 1, true);
    }

    /** The k nearest of each particle, by distance then index (numpy's stable argsort); padding never chosen. */
    static std::vector<std::vector<int>> nearest(const std::vector<Vec>& p, const Vec& m, int k) {
        const int n = static_cast<int>(p.size());
        std::vector<std::vector<int>> out(n);
        std::vector<int> order(n);
        Vec d(n);
        for (int i = 0; i < n; ++i) {
            for (int j = 0; j < n; ++j) {
                double s = 0;
                for (size_t c = 0; c < p[i].size(); ++c) {
                    const double t = p[i][c] - p[j][c];
                    s += t * t;
                }
                d[j] = s + (1.0 - m[j]) * BIG + (i == j ? BIG : 0.0);
                order[j] = j;
            }
            stable_sort_(order.begin(), order.end(), [&](int a, int b) { return d[a] < d[b]; });
            out[i].assign(order.begin(), order.begin() + k);
        }
        return out;
    }

    std::vector<Vec> edgeConv(int b, const std::vector<Vec>& pts, const std::vector<Vec>& x, const Vec& m, int k,
                              const std::vector<int>& widths) const {
        const int n = static_cast<int>(x.size()), c = static_cast<int>(x[0].size()), c0 = widths[0];
        const auto nb = nearest(pts, m, k);
        const std::string ec = "ec" + std::to_string(b);
        const double* W0 = at(ec + ".0.W");
        const double* b0 = at(ec + ".0.b");
        // the first layer split as sphere_ml splits it: x_i (W_i - W_j) + b, then x_j W_j
        std::vector<Vec> own(n, Vec(c0)), their(n, Vec(c0));
        for (int i = 0; i < n; ++i)
            for (int o = 0; o < c0; ++o) {
                double a = 0, t = 0;
                for (int f = 0; f < c; ++f) {
                    const double wi = W0[f * c0 + o], wj = W0[(c + f) * c0 + o];
                    a += x[i][f] * (wi - wj);
                    t += x[i][f] * wj;
                }
                own[i][o] = a + b0[o];
                their[i][o] = t;
            }
        std::vector<Vec> out(n);
        for (int i = 0; i < n; ++i) {
            Vec agg;
            for (int t = 0; t < k; ++t) {
                const int j = nb[i][t];
                Vec e(c0);
                for (int o = 0; o < c0; ++o) e[o] = std::max(their[j][o] + own[i][o], 0.0);
                for (size_t l = 1; l < widths.size(); ++l) {
                    e = dense(ec + "." + std::to_string(l), e);
                    relu(e);
                }
                if (agg.empty()) agg.assign(e.size(), 0.0);
                for (size_t o = 0; o < e.size(); ++o) agg[o] += e[o];
            }
            Vec sc = dense(ec + ".s", x[i]);
            for (size_t o = 0; o < sc.size(); ++o) sc[o] = std::max(agg[o] / k + sc[o], 0.0) * m[i];
            out[i] = sc;
        }
        return out;
    }

    Vec particleNet(const std::vector<Vec>& xs, const std::vector<Vec>& pts, const Vec& m) const {
        const int k = std::min(k_, points_ - 1);
        std::vector<Vec> h = xs;
        for (size_t b = 0; b < blocks_.size(); ++b) h = edgeConv(static_cast<int>(b), b == 0 ? pts : h, h, m, k, blocks_[b]);
        Vec g(h[0].size(), 0.0);
        double count = 0;
        for (size_t i = 0; i < h.size(); ++i) {
            count += m[i];
            for (size_t c = 0; c < g.size(); ++c) g[c] += h[i][c] * m[i];
        }
        for (double& v : g) v /= std::max(count, 1.0);
        Vec f = dense("fc.0", g);
        return dense("fc.1", relu(f));
    }

    static Vec pairFeatures(double pti, double ptj, double deta, double dphi, double mm) {
        const double eps = 1e-8;
        const double delta = std::sqrt(deta * deta + dphi * dphi + eps);
        const double ptmin = std::min(pti, ptj), kt = ptmin * delta, z = ptmin / (pti + ptj + eps);
        const double sh = std::sinh(0.5 * deta), sn = std::sin(0.5 * dphi);
        const double m2 = 4.0 * pti * ptj * (sh * sh + sn * sn);
        return {std::log(delta + eps) * mm, std::log(kt + eps) * mm, std::log(z + eps) * mm,
                std::log(std::max(m2, 0.0) + eps) * mm};
    }

    std::vector<Vec> attention(const std::string& name, const std::vector<Vec>& q, const std::vector<Vec>& kv,
                               const Vec& keyMask, const std::vector<std::vector<Vec>>* bias) const {
        const size_t nq = q.size(), nk = kv.size();
        const int dh = dim_ / heads_;
        std::vector<Vec> Q(nq), K(nk), V(nk);
        for (size_t i = 0; i < nq; ++i) Q[i] = dense(name + ".q", q[i]);
        for (size_t j = 0; j < nk; ++j) {
            K[j] = dense(name + ".k", kv[j]);
            V[j] = dense(name + ".v", kv[j]);
        }
        const double scale = std::sqrt(static_cast<double>(dh));
        std::vector<Vec> out(nq);
        Vec s(nk);
        for (size_t i = 0; i < nq; ++i) {
            Vec o(dim_, 0.0);
            for (int h = 0; h < heads_; ++h) {
                double mx = -std::numeric_limits<double>::infinity();
                for (size_t j = 0; j < nk; ++j) {
                    double dot = 0;
                    for (int t = h * dh; t < (h + 1) * dh; ++t) dot += Q[i][t] * K[j][t];
                    s[j] = dot / scale + (bias ? (*bias)[h][i][j] : 0.0) - (1.0 - keyMask[j]) * BIG;
                    mx = std::max(mx, s[j]);
                }
                double sum = 0;
                for (size_t j = 0; j < nk; ++j) sum += (s[j] = std::exp(s[j] - mx));
                for (size_t j = 0; j < nk; ++j) {
                    const double a = s[j] / sum;
                    for (int t = h * dh; t < (h + 1) * dh; ++t) o[t] += a * V[j][t];
                }
            }
            out[i] = dense(name + ".o", o);
        }
        return out;
    }

    std::vector<Vec> block(const std::string& name, const std::vector<Vec>& x, const std::vector<Vec>* kv,
                           const Vec& keyMask, const std::vector<std::vector<Vec>>* bias) const {
        std::vector<Vec> h(x.size());
        for (size_t i = 0; i < x.size(); ++i) h[i] = norm(name + ".n1", x[i]);
        std::vector<Vec> hk;
        if (kv) {
            hk.resize(kv->size());
            for (size_t j = 0; j < kv->size(); ++j) hk[j] = norm(name + ".n1", (*kv)[j]);
        }
        const auto a = attention(name, h, kv ? hk : h, keyMask, bias);
        std::vector<Vec> out(x.size());
        for (size_t i = 0; i < x.size(); ++i) {
            Vec r(dim_);
            for (int t = 0; t < dim_; ++t) r[t] = x[i][t] + a[i][t];
            Vec f0 = dense(name + ".f0", norm(name + ".n2", r));
            const Vec f = dense(name + ".f1", relu(f0));
            for (int t = 0; t < dim_; ++t) r[t] += f[t];
            out[i] = r;
        }
        return out;
    }

    Vec transformer(const std::vector<Vec>& xs, const std::vector<Vec>& pts, const Vec& pt, const Vec& m) const {
        const size_t n = xs.size();
        std::vector<Vec> h(n);
        for (size_t i = 0; i < n; ++i) {
            h[i] = mlp("emb", xs[i], 2, false);
            for (double& v : h[i]) v *= m[i];
        }
        std::vector<std::vector<Vec>> bias(heads_, std::vector<Vec>(n, Vec(n)));
        for (size_t i = 0; i < n; ++i)
            for (size_t j = 0; j < n; ++j) {
                const Vec b = mlp("pair", pairFeatures(pt[i], pt[j], pts[i][0] - pts[j][0], pts[i][1] - pts[j][1],
                                                       m[i] * m[j]), 2, true);
                for (int hh = 0; hh < heads_; ++hh) bias[hh][i][j] = b[hh];
            }
        for (int l = 0; l < layers_; ++l) {
            h = block("blk" + std::to_string(l), h, nullptr, m, &bias);
            for (size_t i = 0; i < n; ++i)
                for (double& v : h[i]) v *= m[i];
        }
        const double* token = at("cls.token");
        const Vec cls(token, token + dim_);
        std::vector<Vec> kv;
        kv.reserve(n + 1);
        kv.push_back(cls);
        kv.insert(kv.end(), h.begin(), h.end());
        Vec km(n + 1, 1.0);
        std::copy(m.begin(), m.end(), km.begin() + 1);
        const auto c = block("cls", std::vector<Vec>{cls}, &kv, km, nullptr);
        return dense("head", norm("head.n", c[0]));
    }

    // ---- The Lorentz invariant networks: LorentzNet and PELICAN, on the jet's Minkowski products

    // sgn(x) log(1 + |x|), as sphere_ml's _psi.
    static double psi(double x) {
        return (x > 0 ? 1.0 : x < 0 ? -1.0 : 0.0) * std::log(1.0 + std::abs(x));
    }

    // The Minkowski products of the jet's (massless) particles in units of scale^2, as sphere_ml.gram computes them:
    // 2 pt_i pt_j (sinh^2(deta/2) + sin^2(dphi/2)), with no cancellation for close particles.
    std::vector<Vec> gram(const std::vector<Vec>& pts, const Vec& pt, const Vec& m) const {
        const int n = points_;
        std::vector<Vec> g(n, Vec(n, 0.0));
        for (int i = 0; i < n; ++i)
            for (int j = 0; j < n; ++j) {
                const double sh = std::sinh(0.5 * (pts[i][0] - pts[j][0])), sn = std::sin(0.5 * (pts[i][1] - pts[j][1]));
                g[i][j] = 2.0 * (pt[i] / scale_) * (pt[j] / scale_) * (sh * sh + sn * sn) * (m[i] * m[j]);
            }
        return g;
    }

    // x times the rows [from, from + x.size()) of a weight (in, out) of name, no bias.
    Vec project(const std::string& name, const Vec& x, int from) const {
        const double* W = at(name + ".W");
        const int out = static_cast<int>(size(name + ".b"));
        Vec y(out, 0.0);
        for (size_t i = 0; i < x.size(); ++i) {
            const double xi = x[i];
            if (xi == 0) continue;
            const double* row = W + static_cast<std::int64_t>(from + static_cast<int>(i)) * out;
            for (int o = 0; o < out; ++o) y[o] += xi * row[o];
        }
        return y;
    }

    // LorentzNet on the Gram matrix, as sphere_ml's forward: the particles' scalars from their invariants (psi of
    // their product with the jet and of the jet's mass squared), equivariant blocks moving G to A G A^T, a masked mean.
    Vec lorentzNet(std::vector<Vec> g, const Vec& m) const {
        const int n = points_;
        Vec jdot(n, 0.0);
        double mj = 0;
        for (int i = 0; i < n; ++i) {
            double s = 0;
            for (int j = 0; j < n; ++j) s += g[i][j];
            jdot[i] = s;
        }
        for (int i = 0; i < n; ++i) mj += jdot[i];
        std::vector<Vec> h(n);
        for (int i = 0; i < n; ++i) {
            Vec e = dense("lz.emb", Vec{psi(jdot[i]), psi(mj)});
            relu(e);
            for (double& v : e) v *= m[i];
            h[i] = std::move(e);
        }
        for (int l = 0; l < layers_; ++l) lgeb("lz" + std::to_string(l), h, g, m, l == layers_ - 1);
        Vec mean(dim_, 0.0);
        double count = 0;
        for (int i = 0; i < n; ++i) {
            count += m[i];
            for (int c = 0; c < dim_; ++c) mean[c] += h[i][c] * m[i];
        }
        for (int c = 0; c < dim_; ++c) mean[c] /= std::max(count, 1.0);
        Vec z = dense("lz.out.0", mean);
        relu(z);
        return dense("lz.out.1", z);
    }

    // One Lorentz group equivariant block, h and G updated in place. The last moves no four-vector: nothing reads
    // them after it, and its phi_x was not even exported.
    void lgeb(const std::string& name, std::vector<Vec>& h, std::vector<Vec>& g, const Vec& m, bool last) const {
        const int n = points_, d = dim_, dm = msg_;
        const double* W0 = at(name + ".e0.W");
        const double* b0 = at(name + ".e0.b");
        std::vector<Vec> hi(n), hj(n);
        for (int i = 0; i < n; ++i) {
            hi[i] = project(name + ".e0", h[i], 0);
            hj[i] = project(name + ".e0", h[i], d);
        }
        std::vector<Vec> a(n, Vec(n, 0.0)), agg(n, Vec(dm, 0.0));
        Vec e(dm);
        for (int i = 0; i < n; ++i)
            for (int j = 0; j < n; ++j) {
                const double nrm = g[i][i] + g[j][j] - 2.0 * g[i][j];
                const double pn = psi(nrm), pg = psi(g[i][j]);
                for (int o = 0; o < dm; ++o)
                    e[o] = std::max(hi[i][o] + hj[j][o] + pn * W0[2 * d * dm + o] + pg * W0[(2 * d + 1) * dm + o] + b0[o], 0.0);
                Vec mm = dense(name + ".e1", e);
                relu(mm);
                const double pm = i == j ? 0.0 : m[i] * m[j];
                const double wij = 1.0 / (1.0 + std::exp(-dense(name + ".m", mm)[0]));
                for (int o = 0; o < dm; ++o) agg[i][o] += mm[o] * wij * pm;
                if (!last) {
                    Vec x0 = dense(name + ".x0", mm);
                    relu(x0);
                    const double phi = dense(name + ".x1", x0)[0];
                    a[i][j] = (i == j ? 1.0 : 0.0) + coef_ * phi * pm;
                }
            }
        std::vector<Vec> h2(n);
        for (int i = 0; i < n; ++i) {
            Vec cat(d + dm);
            std::copy(h[i].begin(), h[i].end(), cat.begin());
            std::copy(agg[i].begin(), agg[i].end(), cat.begin() + d);
            Vec u = dense(name + ".h0", cat);
            relu(u);
            const Vec up = dense(name + ".h1", u);
            h2[i].assign(d, 0.0);
            for (int c = 0; c < d; ++c) h2[i][c] = (h[i][c] + up[c]) * m[i];
        }
        h = std::move(h2);
        if (last) return;
        std::vector<Vec> ag(n, Vec(n, 0.0)), g2(n, Vec(n, 0.0));
        for (int i = 0; i < n; ++i)
            for (int k = 0; k < n; ++k) {
                double s = 0;
                for (int j = 0; j < n; ++j) s += a[i][j] * g[j][k];
                ag[i][k] = s;
            }
        for (int i = 0; i < n; ++i)
            for (int l = 0; l < n; ++l) {
                double s = 0;
                for (int k = 0; k < n; ++k) s += ag[i][k] * a[l][k];
                g2[i][l] = s;
            }
        g = std::move(g2);
    }

    // x times the k-th of an Eq2to2 layer's 15 maps (rows k C .. (k + 1) C of its weight).
    static Vec eqmap(const double* W, int k, int c, int co, const Vec& x) {
        Vec y(co, 0.0);
        for (int i = 0; i < c; ++i) {
            const double xi = x[i];
            if (xi == 0) continue;
            const double* row = W + static_cast<std::int64_t>(k * c + i) * co;
            for (int o = 0; o < co; ++o) y[o] += xi * row[o];
        }
        return y;
    }

    // PELICAN, as sphere_ml's forward: the products' embedding, Eq2to2 layers, the diagonal's and the whole mean.
    Vec pelican(const std::vector<Vec>& g, const Vec& m) const {
        const int n = points_, c = channels_;
        double nreal = 0, mj = 0;
        for (int i = 0; i < n; ++i) nreal += m[i];
        nreal = std::max(nreal, 1.0);
        for (int i = 0; i < n; ++i) {
            double s = 0;
            for (int j = 0; j < n; ++j) s += g[i][j];
            mj += s;
        }
        const double rel = nreal * nreal / (mj + 1e-12);
        std::vector<std::vector<Vec>> t(n, std::vector<Vec>(n));
        for (int i = 0; i < n; ++i)
            for (int j = 0; j < n; ++j) {
                Vec e = dense("pe.in", Vec{psi(g[i][j]), psi(g[i][j] * rel)});
                relu(e);
                const double mm = m[i] * m[j];
                for (double& v : e) v *= mm;
                t[i][j] = std::move(e);
            }
        for (int l = 0; l < layers_; ++l) t = eq2to2("pe" + std::to_string(l), t, nreal, m);
        Vec sd(c, 0.0), sa(c, 0.0);
        for (int i = 0; i < n; ++i)
            for (int o = 0; o < c; ++o) sd[o] += t[i][i][o];
        for (int i = 0; i < n; ++i) {
            Vec row(c, 0.0);
            for (int j = 0; j < n; ++j)
                for (int o = 0; o < c; ++o) row[o] += t[i][j][o];
            for (int o = 0; o < c; ++o) sa[o] += row[o];
        }
        Vec cat(2 * c);
        for (int o = 0; o < c; ++o) {
            cat[o] = sd[o] / nreal;
            cat[c + o] = sa[o] / (nreal * nreal);
        }
        Vec z = dense("pe.out.0", cat);
        relu(z);
        return dense("pe.out.1", z);
    }

    // One Eq2to2 layer: the 15 permutation-equivariant maps of a 2-tensor, added as sphere_ml's _eq2to2 adds them.
    std::vector<std::vector<Vec>> eq2to2(const std::string& name, const std::vector<std::vector<Vec>>& t, double nreal,
                                         const Vec& m) const {
        const int n = points_, c = channels_;
        const double* W = at(name + ".W");
        const double* b = at(name + ".b");
        const int co = static_cast<int>(size(name + ".b"));
        std::vector<Vec> d(n), r(n, Vec(c, 0.0)), col(n, Vec(c, 0.0));
        Vec sd(c, 0.0), sa(c, 0.0);
        for (int i = 0; i < n; ++i) {
            d[i] = t[i][i];
            for (int j = 0; j < n; ++j)
                for (int o = 0; o < c; ++o) {
                    r[i][o] += t[i][j][o];
                    col[j][o] += t[i][j][o];
                }
        }
        for (int i = 0; i < n; ++i)
            for (int o = 0; o < c; ++o) {
                r[i][o] /= nreal;
                col[i][o] /= nreal;
            }
        for (int i = 0; i < n; ++i)
            for (int o = 0; o < c; ++o) {
                sd[o] += d[i][o];
                sa[o] += r[i][o];
            }
        for (int o = 0; o < c; ++o) {
            sd[o] /= nreal;
            sa[o] /= nreal;
        }
        const Vec sdW3 = eqmap(W, 3, c, co, sd), saW6 = eqmap(W, 6, c, co, sa);
        const Vec sdW13 = eqmap(W, 13, c, co, sd), saW14 = eqmap(W, 14, c, co, sa);
        Vec every(co);
        for (int o = 0; o < co; ++o) every[o] = sdW13[o] + saW14[o] + b[o];
        std::vector<Vec> onDiag(n, Vec(co)), rows(n, Vec(co)), cols(n, Vec(co));
        for (int i = 0; i < n; ++i) {
            const Vec dW2 = eqmap(W, 2, c, co, d[i]), rW4 = eqmap(W, 4, c, co, r[i]), cW5 = eqmap(W, 5, c, co, col[i]);
            const Vec cW7 = eqmap(W, 7, c, co, col[i]), rW8 = eqmap(W, 8, c, co, r[i]), dW11 = eqmap(W, 11, c, co, d[i]);
            const Vec cW9 = eqmap(W, 9, c, co, col[i]), rW10 = eqmap(W, 10, c, co, r[i]), dW12 = eqmap(W, 12, c, co, d[i]);
            for (int o = 0; o < co; ++o) {
                onDiag[i][o] = dW2[o] + rW4[o] + cW5[o] + (sdW3[o] + saW6[o]);
                rows[i][o] = cW7[o] + rW8[o] + dW11[o];
                cols[i][o] = cW9[o] + rW10[o] + dW12[o];
            }
        }
        std::vector<std::vector<Vec>> out(n, std::vector<Vec>(n));
        for (int i = 0; i < n; ++i)
            for (int j = 0; j < n; ++j) {
                const Vec a0 = eqmap(W, 0, c, co, t[i][j]), a1 = eqmap(W, 1, c, co, t[j][i]);
                const double mm = m[i] * m[j];
                Vec y(co);
                for (int o = 0; o < co; ++o) {
                    const double v = a0[o] + a1[o] + onDiag[i][o] * (i == j ? 1.0 : 0.0) + rows[i][o] + cols[j][o] + every[o];
                    y[o] = std::max(v, 0.0) * mm;
                }
                out[i][j] = std::move(y);
            }
        return out;
    }

    spx::File file_;
    std::map<std::string, std::string> meta_;
    std::map<std::string, const double*> w_;
    std::map<std::string, std::int64_t> n_;
    std::string model_, name_, calibration_;
    double temperature_ = 1.0;
    int classes_ = 0, features_ = 0, points_ = 0, highLevel_ = 0, ptIndex_ = 0;
    std::vector<int> coords_, widths_, phi_, rho_;
    int k_ = 0, dim_ = 0, heads_ = 0, layers_ = 0, msg_ = 0, channels_ = 0;
    double coef_ = 0.0, scale_ = 1.0;
    std::vector<std::vector<int>> blocks_;
};

}  // namespace nn
}  // namespace sphere

#endif
