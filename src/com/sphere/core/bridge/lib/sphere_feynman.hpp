// sphere_feynman.hpp -- Feynman diagrams drawn as SVG and PDF in plain C++, header only, with no library: any C++
// compiler of C++11 or newer takes it (C++11, 14, 17, 20, 23, 26), with its own default standard.
// (Sphere Feynman Studio, ':snn' -> Feynman). The same drawing as the studio's, as sphere_feynman.py's and as
// SphereFeynman.jl's: one geometry, four languages.
//
// A diagram: its title, its vertices {id, x, y, marker, label} and its lines
//   {from, to, style, arrow, bend, label, side, momentum, momentum_direction, loop_angle, color}
// in the studio's units (one unit is 1.6 cm, y upwards). Styles: fermion, photon, boson, gluon, scalar, charged-scalar,
// ghost, majorana, double, plain. Markers: none, dot, blob, cross, empty, square. Labels are a small LaTeX: e^{-},
// \bar{\nu}_{e}, \gamma, Z/\gamma^{*}. An arrow is 1 (from -> to), -1 or 0; a bend the sagitta over the chord (to the
// left of from -> to when positive) or a loop's radius; side 1 puts the label on the left, -1 on the right.
//
//   namespace fd = sphere_feynman;
//   fd::Diagram d{"e+ e- > mu+ mu-", {{"i1", 0, 1}, {"v1", 1, 0.5, "dot"}, ...},
//                 {{"i1", "v1", "fermion", -1, 0.0, R"(e^{+})", 1}, ...}};
//   fd::save(d, "ee_mumu");                     // ee_mumu.svg, ee_mumu.pdf
//   fd::save_all({d1, d2}, "all.pdf");          // one page each
#ifndef SPHERE_FEYNMAN_HPP
#define SPHERE_FEYNMAN_HPP

// The standard this header needs (MSVC says its own in _MSVC_LANG); Sphere reads the number to give a compiler older
// than that by default the -std it lacks.
#if (defined(_MSVC_LANG) && _MSVC_LANG < 201103L) || (!defined(_MSVC_LANG) && __cplusplus < 201103L)
#error "sphere_feynman.hpp needs C++11 or newer: give this compiler -std=c++11 (or a later standard)"
#endif

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <fstream>
#include <initializer_list>
#include <map>
#include <sstream>
#include <stdexcept>
#include <string>
#include <utility>
#include <vector>

namespace sphere_feynman {

constexpr double kPi = 3.14159265358979323846;
constexpr double kPoint = 72.0 / 2.54 * 1.6;   // points per unit
constexpr double kLine = 0.024;               // line width, units
constexpr double kAmp = 0.075;              // a wave's amplitude
constexpr double kCurl = 0.07;              // a gluon curl's size
constexpr double kText = 0.30;              // a label's size

// Vertex, Line and Shape have a constructor whose arguments all have defaults, not default member values: an aggregate
// with default members is refused by C++11 and taken from C++14 on, a constructor is taken by every standard, so
// {"v1", 0, 0} or {"i1", "v1", "fermion", 1} builds the same from C++11 to C++26, whatever compiler the reader has.
struct Vertex {
    std::string id;
    double x, y;
    std::string marker;
    std::string label;

    Vertex(std::string id_ = std::string(), double x_ = 0, double y_ = 0, std::string marker_ = "none",
           std::string label_ = std::string())
        : id(std::move(id_)), x(x_), y(y_), marker(std::move(marker_)), label(std::move(label_)) {}
};

struct Line {
    std::string from, to;
    std::string style;
    int arrow;
    double bend;
    std::string label;
    int side;
    std::string momentum;
    int momdir;
    double angle;
    std::uint32_t color;

    Line(std::string from_ = std::string(), std::string to_ = std::string(), std::string style_ = "plain", int arrow_ = 0,
         double bend_ = 0, std::string label_ = std::string(), int side_ = 1, std::string momentum_ = std::string(),
         int momdir_ = 1, double angle_ = 90, std::uint32_t color_ = 0)
        : from(std::move(from_)), to(std::move(to_)), style(std::move(style_)), arrow(arrow_), bend(bend_),
          label(std::move(label_)), side(side_), momentum(std::move(momentum_)), momdir(momdir_), angle(angle_),
          color(color_) {}
};

struct Diagram {
    std::string title;
    std::vector<Vertex> vertices;
    std::vector<Line> lines;
};

struct Pt {
    double x, y;
};

// ---------------------------------------------------------------------------------------------------------------- paths

/** A polyline measured along its length. */
struct Path {
    std::vector<double> xs, ys, cum;
    double len = 0;
};

inline Path make_path(std::vector<double> xs, std::vector<double> ys) {
    Path p;
    p.cum.assign(xs.size(), 0.0);
    for (std::size_t i = 1; i < xs.size(); ++i) p.cum[i] = p.cum[i - 1] + std::hypot(xs[i] - xs[i - 1], ys[i] - ys[i - 1]);
    p.len = p.cum.empty() ? 0.0 : p.cum.back();
    p.xs = std::move(xs);
    p.ys = std::move(ys);
    return p;
}

namespace detail {

inline double posmod(double a, double m) {
    const double r = std::fmod(a, m);
    return r < 0 ? r + m : r;
}

inline long iround(double v) { return static_cast<long>(std::floor(v + 0.5)); }

inline std::size_t seg(const Path& p, double s) {
    std::size_t lo = 0, hi = p.cum.size() - 1;
    while (hi - lo > 1) {
        const std::size_t mid = (lo + hi) / 2;
        if (p.cum[mid] <= s) lo = mid;
        else hi = mid;
    }
    return lo;
}

}  // namespace detail

inline Pt tangent(const Path& p, double s) {
    if (p.xs.size() < 2) return {1, 0};
    const double c = (std::min)((std::max)(s, 0.0), (std::max)(0.0, p.len - 1e-9));
    std::size_t i = detail::seg(p, c);
    while (i + 2 < p.xs.size() && p.cum[i + 1] - p.cum[i] < 1e-12) ++i;
    const double dx = p.xs[i + 1] - p.xs[i], dy = p.ys[i + 1] - p.ys[i], d = std::hypot(dx, dy);
    return d < 1e-12 ? Pt{1, 0} : Pt{dx / d, dy / d};
}

inline Pt normal(const Path& p, double s) {
    const Pt t = tangent(p, s);
    return {-t.y, t.x};
}

inline Pt at(const Path& p, double s) {
    if (p.xs.empty()) return {0, 0};
    if (p.xs.size() < 2) return {p.xs[0], p.ys[0]};
    const double c = (std::min)((std::max)(s, 0.0), p.len);
    const std::size_t i = detail::seg(p, c);
    const double span = p.cum[i + 1] - p.cum[i];
    const double f = span < 1e-12 ? 0.0 : (c - p.cum[i]) / span;
    double x = p.xs[i] + f * (p.xs[i + 1] - p.xs[i]);
    double y = p.ys[i] + f * (p.ys[i + 1] - p.ys[i]);
    if (s < 0 || s > p.len) {
        const Pt t = tangent(p, s);
        const double over = s < 0 ? s : s - p.len;
        x += t.x * over;
        y += t.y * over;
    }
    return {x, y};
}

/** From a to b, bowing to the left by bend times the chord (straight when bend is 0). */
inline Path arc(double ax, double ay, double bx, double by, double bend) {
    const double c = std::hypot(bx - ax, by - ay);
    if (std::abs(bend) < 1e-6 || c < 1e-9) return make_path({ax, bx}, {ay, by});
    const double s = bend * c;
    const double nx = -(by - ay) / c, ny = (bx - ax) / c;
    const double r = (c * c / 4 + s * s) / (2 * std::abs(s));
    const double apx = (ax + bx) / 2 + nx * s, apy = (ay + by) / 2 + ny * s;
    const double sg = s > 0 ? 1.0 : -1.0;
    const double cx = apx - nx * sg * r, cy = apy - ny * sg * r;
    const double a0 = std::atan2(ay - cy, ax - cx);
    const double a1 = std::atan2(by - cy, bx - cx);
    const double am = std::atan2(apy - cy, apx - cx);
    const double ccw = detail::posmod(a1 - a0, 2 * kPi);
    const double sweep = detail::posmod(am - a0, 2 * kPi) <= ccw ? ccw : ccw - 2 * kPi;
    const int n = (std::max)(24, static_cast<int>(std::ceil(std::abs(sweep) * r / 0.015)));
    std::vector<double> xs(n + 1), ys(n + 1);
    for (int i = 0; i <= n; ++i) {
        xs[i] = cx + r * std::cos(a0 + sweep * i / n);
        ys[i] = cy + r * std::sin(a0 + sweep * i / n);
    }
    xs[0] = ax;
    ys[0] = ay;
    xs[n] = bx;
    ys[n] = by;
    return make_path(std::move(xs), std::move(ys));
}

inline const Vertex& find(const Diagram& d, const std::string& id) {
    for (const Vertex& v : d.vertices)
        if (v.id == id) return v;
    throw std::runtime_error("sphere_feynman: no vertex " + id + " in \"" + d.title + "\"");
}

inline Path path_of(const Diagram& d, const Line& l) {
    const Vertex& a = find(d, l.from);
    const Vertex& b = find(d, l.to);
    if (l.from == l.to) {
        const double r = l.bend > 0.05 ? l.bend : 0.42;
        const double th = l.angle * kPi / 180;
        const double cx = a.x + r * std::cos(th), cy = a.y + r * std::sin(th);
        std::vector<double> xs(121), ys(121);
        for (int i = 0; i <= 120; ++i) {
            xs[i] = cx + r * std::cos(th + kPi + 2 * kPi * i / 120);
            ys[i] = cy + r * std::sin(th + kPi + 2 * kPi * i / 120);
        }
        return make_path(std::move(xs), std::move(ys));
    }
    return arc(a.x, a.y, b.x, b.y, l.bend);
}

/** A wavy line (photon, W, Z): a whole number of half waves, so that it starts and ends on its path. */
inline std::vector<Pt> wave(const Path& p) {
    const long halves = (std::max)(2L, detail::iround(p.len / 0.13));
    const long n = halves * 16;
    std::vector<Pt> out;
    out.reserve(n + 1);
    for (long i = 0; i <= n; ++i) {
        const double s = p.len * i / n;
        const Pt q = at(p, s), nv = normal(p, s);
        const double off = kAmp * std::sin(kPi * halves * s / p.len);
        out.push_back({q.x + nv.x * off, q.y + nv.y * off});
    }
    return out;
}

/** A gluon: a prolate cycloid along the path, its curls centred on the path by a smooth ramp at each end. */
inline std::vector<Pt> curls(const Path& p) {
    const long loops = (std::max)(2L, detail::iround(p.len / 0.165));
    const double a = p.len / (2 * kPi * loops), b = kCurl;
    const double total = 2 * kPi * loops;
    const long n = loops * 40;
    std::vector<Pt> out;
    out.reserve(n + 1);
    for (long i = 0; i <= n; ++i) {
        const double phi = total * i / n;
        const double along = a * phi - 0.95 * b * std::sin(phi);
        const double t = (std::min)(1.0, (std::max)(0.0, (std::min)(phi, total - phi) / kPi));
        const double off = b * (1 - std::cos(phi)) - b * t * t * (3 - 2 * t);
        const Pt q = at(p, along), nv = normal(p, (std::min)((std::max)(along, 0.0), p.len));
        out.push_back({q.x + nv.x * off, q.y + nv.y * off});
    }
    return out;
}

inline std::vector<Pt> offset(const Path& p, double dd) {
    const int n = (std::max)(2, static_cast<int>(std::ceil(p.len / 0.03)));
    std::vector<Pt> out;
    for (int i = 0; i <= n; ++i) {
        const double s = p.len * i / n;
        const Pt q = at(p, s), nv = normal(p, s);
        out.push_back({q.x + nv.x * dd, q.y + nv.y * dd});
    }
    return out;
}

inline std::vector<Pt> points(const Path& p) {
    std::vector<Pt> out(p.xs.size());
    for (std::size_t i = 0; i < p.xs.size(); ++i) out[i] = {p.xs[i], p.ys[i]};
    return out;
}

inline std::vector<Pt> head(double x, double y, double tx, double ty, double len, double hw) {
    const double bx = x - tx * len, by = y - ty * len, nx = -ty, ny = tx, inner = len * 0.22;
    return {{x, y}, {bx + nx * hw, by + ny * hw}, {bx + tx * inner, by + ty * inner}, {bx - nx * hw, by - ny * hw}};
}

inline std::vector<Pt> circle(double cx, double cy, double r, int n) {
    std::vector<Pt> out(n);
    for (int i = 0; i < n; ++i) out[i] = {cx + r * std::cos(2 * kPi * i / n), cy + r * std::sin(2 * kPi * i / n)};
    return out;
}

inline double label_offset(const std::string& style) {
    if (style == "photon" || style == "boson") return 0.2 + kAmp;
    if (style == "gluon") return 0.22 + kCurl * 1.6;
    if (style == "double") return 0.24;
    return 0.2;
}

// ---------------------------------------------------------------------------------------------------------------- labels

enum Kind { Roman, Italic, Greek, Symbol };

/** A character of a label, where it goes (x along the label, y above its baseline) and how large. */
struct Piece {
    char32_t c;
    Kind kind;
    double x, y, size;
};

/** A bar over a part of a label (\bar). */
struct Mark {
    double x0, x1, y, size;
};

struct Layout {
    std::vector<Piece> pieces;
    std::vector<Mark> marks;
    double width = 0;
};

namespace detail {

inline std::u32string utf8_decode(const std::string& s) {
    std::u32string out;
    for (std::size_t i = 0; i < s.size();) {
        const unsigned char c = static_cast<unsigned char>(s[i]);
        char32_t cp;
        int more;
        if (c < 0x80) { cp = c; more = 0; }
        else if ((c >> 5) == 0x6) { cp = c & 0x1F; more = 1; }
        else if ((c >> 4) == 0xE) { cp = c & 0x0F; more = 2; }
        else if ((c >> 3) == 0x1E) { cp = c & 0x07; more = 3; }
        else { ++i; out.push_back(U'?'); continue; }
        ++i;
        for (int k = 0; k < more && i < s.size(); ++k, ++i) cp = (cp << 6) | (static_cast<unsigned char>(s[i]) & 0x3F);
        out.push_back(cp);
    }
    return out;
}

inline std::string utf8(char32_t c) {
    std::string out;
    if (c < 0x80) out += static_cast<char>(c);
    else if (c < 0x800) { out += static_cast<char>(0xC0 | (c >> 6)); out += static_cast<char>(0x80 | (c & 0x3F)); }
    else if (c < 0x10000) {
        out += static_cast<char>(0xE0 | (c >> 12));
        out += static_cast<char>(0x80 | ((c >> 6) & 0x3F));
        out += static_cast<char>(0x80 | (c & 0x3F));
    } else {
        out += static_cast<char>(0xF0 | (c >> 18));
        out += static_cast<char>(0x80 | ((c >> 12) & 0x3F));
        out += static_cast<char>(0x80 | ((c >> 6) & 0x3F));
        out += static_cast<char>(0x80 | (c & 0x3F));
    }
    return out;
}

inline bool in(char32_t c, const char32_t* set) {
    for (; *set; ++set)
        if (*set == c) return true;
    return false;
}

inline bool is_greek(char32_t c) { return c >= 0x370 && c <= 0x3FF; }
inline bool is_upper_greek(char32_t c) { return c >= 0x391 && c <= 0x3A9; }
inline bool is_letter(char32_t c) { return (c >= U'a' && c <= U'z') || (c >= U'A' && c <= U'Z'); }

// - -> <- +- -+ ' oo x . l * * (x) (+) <= >= ~= ~ d hbar !=
constexpr char32_t SYMBOLS[] = {0x2212, 0x2192, 0x2190, 0xB1, 0x2213, 0x2032, 0x221E, 0xD7, 0xB7, 0x2113, 0x2217, 0x22C6,
                                0x2297, 0x2295, 0x2264, 0x2265, 0x2248, 0x223C, 0x2202, 0x210F, 0x2260, 0};

inline const std::map<std::string, char32_t>& greek_names() {
    static const std::map<std::string, char32_t> m = {
        {"alpha", 0x3B1}, {"beta", 0x3B2}, {"gamma", 0x3B3}, {"delta", 0x3B4}, {"epsilon", 0x3B5}, {"varepsilon", 0x3B5},
        {"zeta", 0x3B6}, {"eta", 0x3B7}, {"theta", 0x3B8}, {"vartheta", 0x3D1}, {"iota", 0x3B9}, {"kappa", 0x3BA},
        {"lambda", 0x3BB}, {"mu", 0x3BC}, {"nu", 0x3BD}, {"xi", 0x3BE}, {"pi", 0x3C0}, {"rho", 0x3C1}, {"sigma", 0x3C3},
        {"tau", 0x3C4}, {"upsilon", 0x3C5}, {"phi", 0x3C6}, {"varphi", 0x3C6}, {"chi", 0x3C7}, {"psi", 0x3C8},
        {"omega", 0x3C9}, {"Gamma", 0x393}, {"Delta", 0x394}, {"Theta", 0x398}, {"Lambda", 0x39B}, {"Xi", 0x39E},
        {"Pi", 0x3A0}, {"Sigma", 0x3A3}, {"Upsilon", 0x3A5}, {"Phi", 0x3A6}, {"Psi", 0x3A8}, {"Omega", 0x3A9}};
    return m;
}

inline const std::map<std::string, char32_t>& symbol_names() {
    static const std::map<std::string, char32_t> m = {
        {"to", 0x2192}, {"rightarrow", 0x2192}, {"leftarrow", 0x2190}, {"pm", 0xB1}, {"mp", 0x2213}, {"prime", 0x2032},
        {"ast", 0x2217}, {"star", 0x22C6}, {"infty", 0x221E}, {"cdot", 0xB7}, {"times", 0xD7}, {"ell", 0x2113},
        {"partial", 0x2202}, {"leq", 0x2264}, {"geq", 0x2265}, {"approx", 0x2248}, {"sim", 0x223C}, {"otimes", 0x2297},
        {"oplus", 0x2295}, {"neq", 0x2260}, {"hbar", 0x210F}};
    return m;
}

// The Greek letters of the PDF's Symbol font in the order of its codes (a b c ... z A B ... Z J) and their widths
constexpr char32_t SYMBOL_GREEK[] = {0x3B1, 0x3B2, 0x3C7, 0x3B4, 0x3B5, 0x3C6, 0x3B3, 0x3B7, 0x3B9, 0x3D5, 0x3BA, 0x3BB, 0x3BC,
                                     0x3BD, 0x3BF, 0x3C0, 0x3B8, 0x3C1, 0x3C3, 0x3C4, 0x3C5, 0x3D6, 0x3C9, 0x3BE, 0x3C8, 0x3B6,
                                     0x391, 0x392, 0x3A7, 0x394, 0x395, 0x3A6, 0x393, 0x397, 0x399, 0x39A, 0x39B, 0x39C, 0x39D,
                                     0x39F, 0x3A0, 0x398, 0x3A1, 0x3A3, 0x3A4, 0x3A5, 0x3A9, 0x39E, 0x3A8, 0x396, 0x3D1};
constexpr char SYMBOL_GREEK_CODES[] = "abcdefghijklmnopqrstuvwxyzABCDEFGHIKLMNOPQRSTUWXYZJ";
constexpr short SYMBOL_GREEK_WIDTHS[] = {631, 549, 549, 494, 439, 521, 411, 603, 329, 603, 549, 549, 576, 521, 549, 549, 521,
                                         549, 603, 439, 576, 713, 686, 493, 686, 494, 722, 667, 722, 612, 611, 763, 603, 722,
                                         333, 722, 686, 889, 722, 722, 768, 741, 556, 592, 611, 690, 768, 645, 795, 611, 631};

// Times-Roman and Times-Italic (WinAnsiEncoding), characters 32 to 126, in thousandths of the size
constexpr short TIMES_ROMAN[95] = {
    250, 333, 408, 500, 500, 833, 778, 180, 333, 333, 500, 564, 250, 333, 250, 278, 500, 500, 500, 500, 500, 500, 500, 500,
    500, 500, 278, 278, 564, 564, 564, 444, 921, 722, 667, 667, 722, 611, 556, 722, 722, 333, 389, 722, 611, 889, 722, 722,
    556, 722, 667, 556, 611, 722, 722, 944, 722, 722, 611, 333, 278, 333, 469, 500, 333, 444, 500, 444, 500, 444, 333, 500,
    500, 278, 278, 500, 278, 778, 500, 500, 500, 500, 333, 389, 278, 500, 500, 722, 500, 500, 444, 480, 200, 480, 541};
constexpr short TIMES_ITALIC[95] = {
    250, 333, 420, 500, 500, 833, 778, 214, 333, 333, 500, 675, 250, 333, 250, 278, 500, 500, 500, 500, 500, 500, 500, 500,
    500, 500, 333, 333, 675, 675, 675, 500, 920, 611, 611, 667, 722, 611, 611, 722, 722, 333, 444, 667, 556, 833, 667, 722,
    611, 722, 611, 500, 556, 722, 611, 833, 611, 556, 556, 389, 278, 389, 422, 500, 333, 500, 500, 444, 500, 444, 278, 500,
    500, 278, 278, 444, 278, 722, 500, 500, 500, 500, 389, 389, 278, 500, 444, 667, 444, 444, 389, 400, 275, 400, 541};

/** A character's width in the Symbol font, in thousandths of the size; 0 when it has none. */
inline int symbol_width(char32_t c) {
    for (std::size_t k = 0; k < sizeof SYMBOL_GREEK / sizeof SYMBOL_GREEK[0]; ++k)
        if (SYMBOL_GREEK[k] == c) return SYMBOL_GREEK_WIDTHS[k];
    switch (c) {
        case 0x2192: case 0x2190: return 987;
        case 0x2032: return 247;
        case 0x221E: return 713;
        case 0xB7: return 250;
        case 0x2217: case 0x22C6: return 500;
        case 0x2202: return 494;
        case 0x2297: case 0x2295: return 768;
        case 0x2212: case 0xB1: case 0x2213: case 0xD7: case 0x2264: case 0x2265: case 0x2248: case 0x223C: case 0x2260: return 549;
        default: return 0;
    }
}

/** A character's width as the PDF sets it (Times, Symbol), in units of the size. */
inline double width(char32_t c, Kind kind) {
    if (c >= 32 && c < 127) return (kind == Italic ? TIMES_ITALIC : TIMES_ROMAN)[c - 32] / 1000.0;
    if (c == 0x2113) return 0.278;
    const int w = symbol_width(c);
    return w ? w / 1000.0 : 0.5;
}

// a e g ... z, dotless i, and the Greek letters with no ascender: a bar over them sits lower
constexpr char32_t LOW[] = {U'a', U'c', U'e', U'g', U'm', U'n', U'o', U'p', U'q', U'r', U's', U'u', U'v', U'w', U'x', U'y',
                            U'z', 0x131, 0x3B1, 0x3B3, 0x3B5, 0x3B7, 0x3B9, 0x3BA, 0x3BC, 0x3BD, 0x3BF, 0x3C0, 0x3C1,
                            0x3C3, 0x3C4, 0x3C5, 0x3C7, 0x3C9, 0};

/** The label language read into pieces: groups, ^ and _, \bar, \mathrm, Greek, symbols. */
struct Reader {
    std::u32string cs;
    std::size_t i = 0;
    Layout out;
    double x = 0;

    void push(char32_t c, Kind k, double y, double size) {
        out.pieces.push_back({c, k, x, y, size});
        x += width(c, k) * size;
    }

    void seq(double y, double size, bool upright, bool group) {
        while (i < cs.size()) {
            const char32_t c = cs[i];
            if (c == U'}') {
                ++i;
                if (group) return;
            } else if (c == U'^' || c == U'_') {
                ++i;
                atom(c == U'^' ? y + 0.42 * size : y - 0.2 * size, size * 0.7, upright);
            } else {
                atom(y, size, upright);
            }
        }
    }

    void atom(double y, double size, bool upright) {
        if (i >= cs.size()) return;
        const char32_t c = cs[i];
        if (c == U'{') {
            ++i;
            seq(y, size, upright, true);
        } else if (c == U'$') {
            ++i;
        } else if (c == U'\\') {
            ++i;
            if (i >= cs.size()) return;
            const std::size_t j = i;
            if (is_letter(cs[i])) {
                while (i < cs.size() && is_letter(cs[i])) ++i;
            } else {
                ++i;
            }
            std::string name;
            for (std::size_t k = j; k < i; ++k) name += static_cast<char>(cs[k] < 0x80 ? cs[k] : U'?');
            if (name == "bar" || name == "overline" || name == "tilde" || name == "widetilde" || name == "hat" || name == "widehat") {
                const double x0 = x;
                const std::size_t n0 = out.pieces.size();
                atom(y, size, upright);
                bool low = true;
                for (std::size_t k = n0; k < out.pieces.size(); ++k) low = low && in(out.pieces[k].c, LOW);
                out.marks.push_back({x0 + 0.13 * size, x + 0.05 * size, y + (low ? 0.6 : 0.8) * size, size});
            } else if (name == "mathrm" || name == "text" || name == "rm" || name == "textrm" || name == "operatorname" ||
                       name == "mathsf") {
                atom(y, size, true);
            } else if (name == "mathit" || name == "mathbf" || name == "boldsymbol" || name == "mathcal" || name == "textit") {
                atom(y, size, upright);
            } else if (name == "," || name == ";" || name == ":" || name == " " || name == "quad" || name == "\\") {
                x += 0.25 * size;
            } else if (name == "!") {
                // a negative thin space: nothing
            } else if (greek_names().count(name)) {
                push(greek_names().at(name), Greek, y, size);
            } else if (symbol_names().count(name)) {
                push(symbol_names().at(name), Symbol, y, size);
            } else {
                for (char ch : name) push(static_cast<char32_t>(static_cast<unsigned char>(ch)), Roman, y, size);
            }
        } else {
            ++i;
            if (c == U' ') return;      // math mode: a space only ends a command; "\ " is the space one sees
            if (is_letter(c)) push(c, upright ? Roman : Italic, y, size);
            else if (is_greek(c)) push(c, Greek, y, size);
            else if (c == U'-' && !upright) push(0x2212, Symbol, y, size);
            else if (in(c, SYMBOLS)) push(c, Symbol, y, size);
            else push(c, Roman, y, size);
        }
    }
};

}  // namespace detail

/** A label laid out at a size: its characters, its bars and its width. */
inline Layout layout(const std::string& tex, double size) {
    detail::Reader r;
    r.cs = detail::utf8_decode(tex);
    r.seq(0.0, size, false, false);
    r.out.width = r.x;
    return r.out;
}

// ---------------------------------------------------------------------------------------------------------------- what is drawn

/** A polyline, stroked (its width, its dashes) or filled: the shapes are drawn in their order. */
struct Shape {
    std::vector<Pt> pts;
    bool fill;
    double width;
    bool dashed;
    double on, off;
    std::uint32_t color;

    Shape(std::vector<Pt> pts_ = std::vector<Pt>(), bool fill_ = false, double width_ = kLine, bool dashed_ = false,
          double on_ = 0, double off_ = 0, std::uint32_t color_ = 0)
        : pts(std::move(pts_)), fill(fill_), width(width_), dashed(dashed_), on(on_), off(off_), color(color_) {}
};

/** A label at (x, y), its box placed by fx, fy (0 left/bottom, 1 right/top). */
struct Text {
    double x, y;
    std::string tex;
    double size, fx, fy;
    std::uint32_t color;
};

struct Geometry {
    std::vector<Shape> shapes;
    std::vector<Text> texts;
};

/** What a diagram draws: its shapes, in the order they are drawn, and its labels, in units. */
inline Geometry geometry(const Diagram& d, bool momenta = false, bool labels = true) {
    Geometry g;
    auto stroke = [&g](std::vector<Pt> pts, double w, std::uint32_t col) { g.shapes.push_back({std::move(pts), false, w, false, 0, 0, col}); };
    auto dashed = [&g](std::vector<Pt> pts, double w, double on, double off, std::uint32_t col) {
        g.shapes.push_back({std::move(pts), false, w, true, on, off, col});
    };
    auto fill = [&g](std::vector<Pt> pts, std::uint32_t col) { g.shapes.push_back({std::move(pts), true, 0, false, 0, 0, col}); };
    for (const Line& l : d.lines) {
        const Path p = path_of(d, l);
        const std::uint32_t col = l.color;
        if (l.style == "photon" || l.style == "boson") {
            stroke(wave(p), kLine, col);
        } else if (l.style == "gluon") {
            stroke(curls(p), kLine, col);
        } else if (l.style == "scalar" || l.style == "charged-scalar") {
            dashed(points(p), kLine, 0.11, 0.075, col);
        } else if (l.style == "ghost") {
            dashed(points(p), kLine * 1.5, 0.0001, 0.075, col);
        } else if (l.style == "double") {
            stroke(offset(p, 0.032), kLine, col);
            stroke(offset(p, -0.032), kLine, col);
        } else {
            stroke(points(p), kLine, col);
        }
        const double s = p.len / 2;
        const Pt q = at(p, s), t = tangent(p, s);
        Pt nv = normal(p, s);
        if (l.arrow != 0) {
            const double a = l.arrow > 0 ? 1.0 : -1.0;
            fill(head(q.x + t.x * a * 0.09, q.y + t.y * a * 0.09, t.x * a, t.y * a, 0.18, 0.068), col);
        }
        const double side = l.side < 0 ? -1.0 : 1.0;
        nv = {nv.x * side, nv.y * side};
        const double off = label_offset(l.style);
        if (labels && !l.label.empty())
            g.texts.push_back({q.x + nv.x * off, q.y + nv.y * off, l.label, kText, 0.5 - 0.5 * nv.x, 0.5 - 0.5 * nv.y, col});
        if (momenta && !l.momentum.empty() && l.from != l.to) {
            const double moff = off + 0.08, len = (std::min)(0.55, 0.42 * p.len), sg = l.momdir < 0 ? -1.0 : 1.0;
            const double dx = t.x * sg, dy = t.y * sg, bx = q.x - nv.x * moff, by = q.y - nv.y * moff;
            stroke({{bx - dx * len / 2, by - dy * len / 2}, {bx + dx * (len / 2 - 0.05), by + dy * (len / 2 - 0.05)}}, kLine * 0.75, col);
            fill(head(bx + dx * len / 2, by + dy * len / 2, dx, dy, 0.1, 0.04), col);
            g.texts.push_back({bx - nv.x * 0.13, by - nv.y * 0.13, l.momentum, kText * 0.72, 0.5 + 0.5 * nv.x, 0.5 + 0.5 * nv.y, col});
        }
    }
    const std::uint32_t black = 0, white = 0xFFFFFF;
    auto closed = [](std::vector<Pt> c) { c.push_back(c.front()); return c; };
    for (const Vertex& v : d.vertices) {
        if (v.marker == "dot") {
            fill(circle(v.x, v.y, 0.055, 24), black);
        } else if (v.marker == "empty") {
            fill(circle(v.x, v.y, 0.075, 28), white);
            stroke(closed(circle(v.x, v.y, 0.075, 28)), kLine, black);
        } else if (v.marker == "square") {
            fill({{v.x - 0.07, v.y - 0.07}, {v.x + 0.07, v.y - 0.07}, {v.x + 0.07, v.y + 0.07}, {v.x - 0.07, v.y + 0.07}}, black);
        } else if (v.marker == "cross") {
            const double r = 0.13, k = r / std::sqrt(2.0);
            fill(circle(v.x, v.y, r, 36), white);
            stroke(closed(circle(v.x, v.y, r, 36)), kLine, black);
            stroke({{v.x - k, v.y - k}, {v.x + k, v.y + k}}, kLine, black);
            stroke({{v.x - k, v.y + k}, {v.x + k, v.y - k}}, kLine, black);
        } else if (v.marker == "blob") {
            const double r = 0.3, u = std::sqrt(0.5);
            fill(circle(v.x, v.y, r, 64), 0xD9D9D9);
            for (double c = -r + 0.06; c < r; c += 0.075) {
                const double h = std::sqrt((std::max)(0.0, r * r - c * c)) * 0.96, px = v.x + c * u, py = v.y - c * u;
                stroke({{px - h * u, py - h * u}, {px + h * u, py + h * u}}, kLine * 0.55, 0x555555);
            }
            stroke(closed(circle(v.x, v.y, r, 64)), kLine, black);
        }
        if (labels && !v.label.empty()) {
            double sx = 0, sy = 0;
            for (const Line& l : d.lines) {
                const std::string other = l.from == v.id ? l.to : l.to == v.id ? l.from : std::string();
                if (other.empty() || other == v.id) continue;
                const Vertex& o = find(d, other);
                const double ln = std::hypot(o.x - v.x, o.y - v.y);
                if (ln > 1e-9) {
                    sx += (o.x - v.x) / ln;
                    sy += (o.y - v.y) / ln;
                }
            }
            const double ln = std::hypot(sx, sy);
            const double ux = ln < 1e-6 ? 0.0 : -sx / ln, uy = ln < 1e-6 ? 1.0 : -sy / ln;
            const double r = v.marker == "blob" ? 0.42 : v.marker == "cross" ? 0.26 : 0.2;
            g.texts.push_back({v.x + ux * r, v.y + uy * r, v.label, kText, 0.5 - 0.5 * ux, 0.5 - 0.5 * uy, black});
        }
    }
    return g;
}

/** Where a text's characters start (its box placed by fx, fy) and its layout. */
struct Placed {
    double x, y;
    Layout lay;
};

inline Placed place(const Text& t) {
    Layout lay = layout(t.tex, t.size);
    const double h = 0.94 * t.size;
    return {t.x - t.fx * lay.width, t.y - t.fy * h + 0.22 * t.size, std::move(lay)};
}

/** The box around everything drawn: x0, y0, x1, y1. */
inline std::vector<double> bounds(const Geometry& g) {
    double x0 = 1e300, y0 = 1e300, x1 = -1e300, y1 = -1e300;
    for (const Shape& sh : g.shapes) {
        const double w = sh.fill ? 0.0 : sh.width;
        for (const Pt& p : sh.pts) {
            x0 = (std::min)(x0, p.x - w); y0 = (std::min)(y0, p.y - w);
            x1 = (std::max)(x1, p.x + w); y1 = (std::max)(y1, p.y + w);
        }
    }
    for (const Text& t : g.texts) {
        const Placed pl = place(t);
        x0 = (std::min)(x0, pl.x); y0 = (std::min)(y0, pl.y - 0.22 * t.size);
        x1 = (std::max)(x1, pl.x + pl.lay.width); y1 = (std::max)(y1, pl.y + 0.72 * t.size);
    }
    if (x0 > x1) return {0, 0, 1, 1};
    return {x0, y0, x1, y1};
}

namespace detail {

inline std::string num(double v) {
    double r = std::round(v * 1000.0) / 1000.0;
    if (r == 0) r = 0;
    char buf[64];
    if (r == std::round(r)) {
        std::snprintf(buf, sizeof buf, "%.0f", r);
        return buf;
    }
    std::snprintf(buf, sizeof buf, "%.3f", r);
    std::string s = buf;
    while (!s.empty() && s.back() == '0') s.pop_back();
    if (!s.empty() && s.back() == '.') s.pop_back();
    return s;
}

inline std::string hex(std::uint32_t c) {
    char buf[16];
    std::snprintf(buf, sizeof buf, "#%06x", static_cast<unsigned>(c & 0xFFFFFF));
    return buf;
}

inline std::string xml(const std::string& s) {
    std::string out;
    for (char c : s) {
        if (c == '&') out += "&amp;";
        else if (c == '<') out += "&lt;";
        else if (c == '>') out += "&gt;";
        else if (c == '"') out += "&quot;";
        else out += c;
    }
    return out;
}

}  // namespace detail

// ---------------------------------------------------------------------------------------------------------------- SVG

/** The diagram as an SVG document. */
inline std::string svg(const Diagram& d, bool momenta = false) {
    using detail::num;
    const Geometry g = geometry(d, momenta);
    const std::vector<double> b = bounds(g);
    const double s = kPoint * 1.25, m = 20.0;
    const double w = (b[2] - b[0]) * s + 2 * m, h = (b[3] - b[1]) * s + 2 * m;
    const double ox = m - b[0] * s, oy = m + b[3] * s;
    std::ostringstream o;
    o << "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n";
    o << "<!-- " << detail::xml(d.title) << " (Sphere Feynman Studio) -->\n";
    o << "<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"" << num(w) << "\" height=\"" << num(h) << "\" viewBox=\"0 0 "
      << num(w) << " " << num(h) << "\">\n<rect width=\"100%\" height=\"100%\" fill=\"white\"/>\n";
    auto path = [&](const std::vector<Pt>& pts, bool close) {
        std::string out;
        for (std::size_t k = 0; k < pts.size(); ++k) out += (k == 0 ? "M" : "L") + num(ox + pts[k].x * s) + " " + num(oy - pts[k].y * s);
        return close ? out + "Z" : out;
    };
    for (const Shape& sh : g.shapes) {
        if (sh.fill) {
            o << "<path d=\"" << path(sh.pts, true) << "\" fill=\"" << detail::hex(sh.color) << "\"/>\n";
            continue;
        }
        o << "<path d=\"" << path(sh.pts, false) << "\" fill=\"none\" stroke=\"" << detail::hex(sh.color) << "\" stroke-width=\""
          << num(sh.width * s) << "\" stroke-linecap=\"round\" stroke-linejoin=\"round\"";
        if (sh.dashed) o << " stroke-dasharray=\"" << num((std::max)(0.01, sh.on * s)) << " " << num(sh.off * s) << "\"";
        o << "/>\n";
    }
    for (const Text& t : g.texts) {
        const Placed pl = place(t);
        for (const Piece& p : pl.lay.pieces) {
            const bool italic = p.kind == Italic || (p.kind == Greek && !detail::is_upper_greek(p.c));
            std::string ch = detail::utf8(p.c);
            if (p.c == U'&') ch = "&amp;";
            else if (p.c == U'<') ch = "&lt;";
            else if (p.c == U'>') ch = "&gt;";
            o << "<text x=\"" << num(ox + (pl.x + p.x) * s) << "\" y=\"" << num(oy - (pl.y + p.y) * s)
              << "\" font-family=\"'Times New Roman', Times, serif\" font-size=\"" << num(p.size * s) << "\""
              << (italic ? " font-style=\"italic\"" : "") << " fill=\"" << detail::hex(t.color) << "\">" << ch << "</text>\n";
        }
        for (const Mark& mk : pl.lay.marks) {
            const std::string yy = num(oy - (pl.y + mk.y) * s);
            o << "<line x1=\"" << num(ox + (pl.x + mk.x0) * s) << "\" y1=\"" << yy << "\" x2=\"" << num(ox + (pl.x + mk.x1) * s)
              << "\" y2=\"" << yy << "\" stroke=\"" << detail::hex(t.color) << "\" stroke-width=\""
              << num((std::max)(0.5, 0.055 * mk.size * s)) << "\" stroke-linecap=\"round\"/>\n";
        }
    }
    o << "</svg>\n";
    return o.str();
}

// ---------------------------------------------------------------------------------------------------------------- PDF

namespace detail {

/** A character's code in the PDF's Symbol font, or 0. */
inline int symbol_code(char32_t c) {
    for (std::size_t k = 0; k < sizeof SYMBOL_GREEK / sizeof SYMBOL_GREEK[0]; ++k)
        if (SYMBOL_GREEK[k] == c) return static_cast<unsigned char>(SYMBOL_GREEK_CODES[k]);
    switch (c) {
        case 0x2212: return 0x2D;
        case 0x2192: return 0xAE;
        case 0x2190: return 0xAC;
        case 0xB1: return 0xB1;
        case 0x2032: return 0xA2;
        case 0x221E: return 0xA5;
        case 0xD7: return 0xB4;
        case 0xB7: return 0xD7;
        case 0x2217: case 0x22C6: return 0x2A;
        case 0x2202: return 0xB6;
        case 0x2264: return 0xA3;
        case 0x2265: return 0xB3;
        case 0x2248: return 0xBB;
        case 0x223C: return 0x7E;
        case 0x2297: return 0xC4;
        case 0x2295: return 0xC5;
        case 0x2260: return 0xB9;
        default: return 0;
    }
}

inline std::string pdfstr(int b) {
    if (b == '(' || b == ')' || b == '\\') return std::string("\\") + static_cast<char>(b);
    if (b < 32 || b > 126) {
        char buf[8];
        std::snprintf(buf, sizeof buf, "\\%03o", b & 0xFF);
        return buf;
    }
    return std::string(1, static_cast<char>(b));
}

inline std::string rgb(std::uint32_t c) {
    return num(((c >> 16) & 0xFF) / 255.0) + " " + num(((c >> 8) & 0xFF) / 255.0) + " " + num((c & 0xFF) / 255.0);
}

struct Page {
    double w, h;
    std::string content;
};

inline Page page(const Diagram& d, bool momenta) {
    const Geometry g = geometry(d, momenta);
    const std::vector<double> b = bounds(g);
    const double s = kPoint, m = 18.0;
    const double w = (b[2] - b[0]) * s + 2 * m, h = (b[3] - b[1]) * s + 2 * m;
    const double ox = m - b[0] * s, oy = m - b[1] * s;
    std::ostringstream o;
    o << "1 J 1 j\n";
    auto moves = [&](const std::vector<Pt>& pts) {
        for (std::size_t k = 0; k < pts.size(); ++k) o << num(ox + pts[k].x * s) << " " << num(oy + pts[k].y * s) << (k == 0 ? " m " : " l ");
    };
    for (const Shape& sh : g.shapes) {
        if (sh.fill) {
            o << rgb(sh.color) << " rg ";
            moves(sh.pts);
            o << "h f\n";
            continue;
        }
        o << rgb(sh.color) << " RG " << num(sh.width * s) << " w ";
        if (sh.dashed) o << "[" << num((std::max)(0.01, sh.on * s)) << " " << num(sh.off * s) << "] 0 d ";
        else o << "[] 0 d ";
        moves(sh.pts);
        o << "S\n";
    }
    for (const Text& t : g.texts) {
        const Placed pl = place(t);
        o << rgb(t.color) << " rg\n";
        for (const Piece& p : pl.lay.pieces) {
            std::string font = "TR";
            int code = '?';
            const int sym = symbol_code(p.c);
            if ((p.kind == Greek || p.kind == Symbol) && sym) { font = "SY"; code = sym; }
            else if (p.c == 0x2113) { font = "TI"; code = 'l'; }
            else if (p.kind == Italic && p.c < 128) { font = "TI"; code = static_cast<int>(p.c); }
            else if (p.c < 128) { font = "TR"; code = static_cast<int>(p.c); }
            o << "BT /" << font << " " << num(p.size * s) << " Tf 1 0 0 1 " << num(ox + (pl.x + p.x) * s) << " "
              << num(oy + (pl.y + p.y) * s) << " Tm (" << pdfstr(code) << ") Tj ET\n";
        }
        for (const Mark& mk : pl.lay.marks) {
            const std::string yy = num(oy + (pl.y + mk.y) * s);
            o << rgb(t.color) << " RG " << num((std::max)(0.4, 0.055 * mk.size * s)) << " w [] 0 d " << num(ox + (pl.x + mk.x0) * s)
              << " " << yy << " m " << num(ox + (pl.x + mk.x1) * s) << " " << yy << " l S\n";
        }
    }
    return {w, h, o.str()};
}

}  // namespace detail

/** The diagrams as a PDF, a page each, in the PDF's standard fonts (Times, Symbol): its bytes. */
inline std::string pdf(const std::vector<Diagram>& ds, bool momenta = false) {
    using detail::num;
    std::vector<detail::Page> pages;
    for (const Diagram& d : ds) pages.push_back(detail::page(d, momenta));
    std::string out = "%PDF-1.4\n";
    std::map<int, std::size_t> offsets;
    auto obj = [&](int id, const std::string& body) {
        offsets[id] = out.size();
        out += std::to_string(id) + " 0 obj\n" + body + "\nendobj\n";
    };
    const int n = static_cast<int>(pages.size()), first = 7;
    std::string kids;
    for (int k = 0; k < n; ++k) kids += (k ? " " : "") + std::to_string(first + 2 * k) + " 0 R";
    obj(1, "<< /Type /Catalog /Pages 2 0 R >>");
    obj(2, "<< /Type /Pages /Kids [" + kids + "] /Count " + std::to_string(n) + " >>");
    obj(3, "<< /Type /Font /Subtype /Type1 /BaseFont /Times-Italic /Encoding /WinAnsiEncoding >>");
    obj(4, "<< /Type /Font /Subtype /Type1 /BaseFont /Times-Roman /Encoding /WinAnsiEncoding >>");
    obj(5, "<< /Type /Font /Subtype /Type1 /BaseFont /Symbol >>");
    std::string title;
    if (!ds.empty())
        for (char c : ds[0].title)
            if (static_cast<unsigned char>(c) < 128) title += detail::pdfstr(c);
    obj(6, "<< /Title (" + title + ") /Producer (sphere_feynman.hpp) >>");
    for (int k = 0; k < n; ++k) {
        const int p = first + 2 * k;
        obj(p, "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 " + num(pages[k].w) + " " + num(pages[k].h) +
                   "] /Resources << /Font << /TI 3 0 R /TR 4 0 R /SY 5 0 R >> >> /Contents " + std::to_string(p + 1) + " 0 R >>");
        obj(p + 1, "<< /Length " + std::to_string(pages[k].content.size()) + " >>\nstream\n" + pages[k].content + "\nendstream");
    }
    const int count = first + 2 * n;
    const std::size_t xref = out.size();
    out += "xref\n0 " + std::to_string(count) + "\n0000000000 65535 f \n";
    for (int id = 1; id < count; ++id) {
        const std::string where = std::to_string(offsets[id]);
        out += std::string(where.size() < 10 ? 10 - where.size() : 0, '0') + where + " 00000 n \n";
    }
    out += "trailer\n<< /Size " + std::to_string(count) + " /Root 1 0 R /Info 6 0 R >>\nstartxref\n" + std::to_string(xref) + "\n%%EOF\n";
    return out;
}

inline std::string pdf(const Diagram& d, bool momenta = false) { return pdf(std::vector<Diagram>{d}, momenta); }

inline void write_file(const std::string& name, const std::string& bytes) {
    std::ofstream f(name, std::ios::binary);
    if (!f) throw std::runtime_error("sphere_feynman: cannot write " + name);
    f.write(bytes.data(), static_cast<std::streamsize>(bytes.size()));
}

/** Writes the diagram to base.svg and base.pdf (the formats asked); answers the files written. */
inline std::vector<std::string> save(const Diagram& d, const std::string& base,
                                     std::initializer_list<const char*> formats = {"svg", "pdf"}, bool momenta = false) {
    std::vector<std::string> written;
    for (const char* f : formats) {
        const std::string fmt = f, name = base + "." + fmt;
        if (fmt == "svg") write_file(name, svg(d, momenta));
        else if (fmt == "pdf") write_file(name, pdf(d, momenta));
        else continue;
        written.push_back(name);
    }
    return written;
}

/** Every diagram on a page of its own in one PDF. */
inline std::string save_all(const std::vector<Diagram>& ds, const std::string& file, bool momenta = false) {
    write_file(file, pdf(ds, momenta));
    return file;
}

}  // namespace sphere_feynman

#endif  // SPHERE_FEYNMAN_HPP
