// sphere_view.hpp -- what Sphere's ROOT browser asks the engine.
//
// An inventory of what the session holds (canvases, objects in memory, open
// files and their keys), and any object or canvas as the numbers a viewer
// draws from, in plain JSON. Built with ROOT's own accessors rather than by
// serializing the classes: a profile gives its means, a function the curve
// it paints, a stack its members, a canvas its pads with the options each
// object was drawn with. Sphere declares this file in its engine; a macro can
// include it too.
#pragma once

#include "TROOT.h"
#include "TCanvas.h"
#include "TColor.h"
#include "TDirectory.h"
#include "TError.h"
#include "TFile.h"
#include "TF1.h"
#include "TF2.h"
#include "TF3.h"
#include "TGraph.h"
#include "TGraph2D.h"
#include "TGraphAsymmErrors.h"
#include "TGraphErrors.h"
#include "TH1.h"
#include "THStack.h"
#include "TKey.h"
#include "TLatex.h"
#include "TLeaf.h"
#include "TBranch.h"
#include "TLegend.h"
#include "TLegendEntry.h"
#include "TLine.h"
#include "TList.h"
#include "TMultiGraph.h"
#include "TPave.h"
#include "TPaveText.h"
#include "TPaveLabel.h"
#include "TPaveStats.h"
#include "TProfile.h"
#include "TRandom3.h"
#include "TStyle.h"
#include "TText.h"
#include "TTree.h"
#include "TVirtualPad.h"

#include <algorithm>
#include <cctype>
#include <chrono>
#include <cmath>
#include <cstdlib>
#include <cstdio>
#include <iostream>
#include <string>
#include <vector>

namespace SphereView {

/** Past this many cells a histogram is refused rather than sent. */
constexpr long kMaxCells = 4000000;

inline std::string Q(const char *text) {
  std::string out = "\"";
  for (const char *p = text != nullptr ? text : ""; *p != '\0'; ++p) {
    const unsigned char c = static_cast<unsigned char>(*p);
    switch (c) {
    case '"': out += "\\\""; break;
    case '\\': out += "\\\\"; break;
    case '\n': out += "\\n"; break;
    case '\r': out += "\\r"; break;
    case '\t': out += "\\t"; break;
    default:
      if (c < 0x20) {
        char buffer[8];
        std::snprintf(buffer, sizeof(buffer), "\\u%04x", c);
        out += buffer;
      } else {
        out += static_cast<char>(c);
      }
    }
  }
  return out + "\"";
}

inline std::string Q(const std::string &text) { return Q(text.c_str()); }

inline std::string N(double value) {
  if (!std::isfinite(value)) return "null";
  char buffer[32];
  std::snprintf(buffer, sizeof(buffer), "%.9g", value);
  return buffer;
}

/** A number with all the digits it takes: a function's parameter, which its derivatives are only as exact as. */
inline std::string Exact(double value) {
  if (!std::isfinite(value)) return "null";
  char buffer[32];
  for (int digits = 15; digits <= 17; ++digits) {
    std::snprintf(buffer, sizeof(buffer), "%.*g", digits, value);
    if (std::strtod(buffer, nullptr) == value) break;
  }
  return buffer;
}

inline std::string Exact(const std::vector<double> &values) {
  std::string out = "[";
  for (std::size_t i = 0; i < values.size(); ++i) out += (i > 0 ? "," : "") + Exact(values[i]);
  return out + "]";
}

inline std::string B(bool value) { return value ? "true" : "false"; }

/** A ROOT color index as #rrggbb, which is what the viewer paints with. */
inline std::string Color(Int_t index) {
  TColor *color = gROOT->GetColor(index);
  if (color == nullptr) return "null";
  return Q(color->AsHexString());
}

/** The palette COLZ, LEGO2 and SURF1 take their colors from. */
inline std::string Palette() {
  std::string out = "[";
  const Int_t n = gStyle->GetNumberOfColors();
  for (Int_t i = 0; i < n; ++i) {
    if (i > 0) out += ",";
    out += Color(gStyle->GetColorPalette(i));
  }
  return out + "]";
}

inline std::string Attributes(TObject *object) {
  std::string out;
  if (auto *line = dynamic_cast<TAttLine *>(object)) {
    out += ",\"lc\":" + Color(line->GetLineColor()) + ",\"lw\":" + N(line->GetLineWidth()) +
           ",\"ls\":" + N(line->GetLineStyle());
  }
  if (auto *fill = dynamic_cast<TAttFill *>(object)) {
    out += ",\"fc\":" + Color(fill->GetFillColor()) + ",\"fs\":" + N(fill->GetFillStyle());
  }
  if (auto *marker = dynamic_cast<TAttMarker *>(object)) {
    out += ",\"mc\":" + Color(marker->GetMarkerColor()) + ",\"mst\":" + N(marker->GetMarkerStyle()) +
           ",\"msz\":" + N(marker->GetMarkerSize());
  }
  return out;
}

inline std::string Head(const char *kind, TObject *object, const char *option, const std::string &title) {
  return std::string("{\"k\":") + Q(kind) + ",\"c\":" + Q(object->ClassName()) + ",\"n\":" +
         Q(object->GetName()) + ",\"t\":" + Q(title) + ",\"o\":" + Q(option) + Attributes(object);
}

inline std::string Head(const char *kind, TObject *object, const char *option) {
  return Head(kind, object, option, object->GetTitle());
}

inline std::string Axis(TAxis *axis) {
  std::string out = "{\"n\":" + std::to_string(axis->GetNbins()) + ",\"lo\":" + N(axis->GetXmin()) +
                    ",\"hi\":" + N(axis->GetXmax()) + ",\"t\":" + Q(axis->GetTitle());
  if (axis->GetXbins() != nullptr && axis->GetXbins()->GetSize() > 0) {
    out += ",\"e\":[";
    for (Int_t i = 1; i <= axis->GetNbins() + 1; ++i) {
      if (i > 1) out += ",";
      out += N(axis->GetBinLowEdge(i));
    }
    out += "]";
  }
  if (axis->TestBit(TAxis::kAxisRange)) {
    out += ",\"first\":" + std::to_string(axis->GetFirst()) + ",\"last\":" + std::to_string(axis->GetLast());
  }
  if (axis->GetLabels() != nullptr) {
    out += ",\"labels\":[";
    for (Int_t i = 1; i <= axis->GetNbins(); ++i) {
      if (i > 1) out += ",";
      out += Q(axis->GetBinLabel(i));
    }
    out += "]";
  }
  return out + "}";
}

/* ------------------------------------------------------------------------ */
/* Functions that are code                                                  */
/* ------------------------------------------------------------------------ */

/** What the points around a place say of a function there. */
struct Guess {
  double value = NAN;
  /** The size of the polynomial's last terms: how little it is sure. */
  double doubt = INFINITY;
  /** What a scatter of 1 in the values is in the difference between the polynomial and the function. */
  double gain = 1;
  /** The largest value read. */
  double size = 0;
};

/**
 * A function at t, from its values v at the points x: the polynomial through the points around, taken one at a time on
 * the nearer side, or on the other when the function bends far less there (a kink is not stepped over), and kept where
 * its last terms are the smallest.
 */
inline Guess Guessed(const std::vector<double> &x, const std::vector<double> &v, double t) {
  constexpr int kMost = 16;
  const int n = static_cast<int>(x.size());
  Guess g;
  if (n < 2) return g;
  int l = static_cast<int>(std::upper_bound(x.begin(), x.end(), t) - x.begin()) - 1;
  l = std::max(0, std::min(l, n - 2));
  int r = l + 1;
  int from = l, to = r;
  // distances are in widths of the gap, whose powers stay within a double's range
  const double width = x[r] - x[l];
  // the divided differences that start at the first point, and those that end at the last
  double left[kMost + 1], right[kMost + 1], low[kMost + 1], high[kMost + 1];
  left[0] = v[l];
  right[0] = v[r];
  left[1] = right[1] = v[r] - v[l];
  double sum = v[l] + left[1] * ((t - x[l]) / width);
  double product = (t - x[l]) / width * ((t - x[r]) / width);
  double before = std::fabs(v[r] - v[l]);
  g.value = sum;
  g.size = std::max(std::fabs(v[l]), std::fabs(v[r]));
  for (int k = 2; k < kMost && (l > 0 || r + 1 < n); ++k) {
    if (l > 0) {
      low[0] = v[l - 1];
      for (int j = 0; j < k; ++j) low[j + 1] = (left[j] - low[j]) / ((x[l + j] - x[l - 1]) / width);
    }
    if (r + 1 < n) {
      high[0] = v[r + 1];
      for (int j = 0; j < k; ++j) high[j + 1] = (high[j] - right[j]) / ((x[r + 1] - x[r - j]) / width);
    }
    bool down = l > 0;
    if (l > 0 && r + 1 < n) {
      down = t - x[l - 1] <= x[r + 1] - t;
      const double near = std::fabs(down ? low[k] : high[k]), far = std::fabs(down ? high[k] : low[k]);
      if (far < 0.25 * near) down = !down;
    }
    const double term = (down ? low[k] : high[k]) * product;
    if (down) {
      --l;
      std::copy(low, low + k + 1, left);
      right[k] = low[k];
    } else {
      ++r;
      std::copy(high, high + k + 1, right);
      left[k] = high[k];
    }
    const int added = down ? l : r;
    sum += term;
    product *= (t - x[added]) / width;
    g.size = std::max(g.size, std::fabs(v[added]));
    const double doubt = std::max(std::fabs(term), before);
    before = std::fabs(term);
    if (doubt < g.doubt) {
      g.doubt = doubt;
      g.value = sum;
      from = l;
      to = r;
    }
  }
  double squares = 1;
  for (int i = from; i <= to; ++i) {
    double weight = 1;
    for (int j = from; j <= to; ++j) {
      if (j != i) weight *= (t - x[j]) / (x[i] - x[j]);
    }
    squares += weight * weight;
  }
  g.gain = std::sqrt(squares);
  return g;
}

/**
 * The points a function f(x, y) that is code is known by: it has no formula to send, so what is sent is its values, at
 * points close enough for its derivatives to be found from them. They start as the points drawn; the function is then
 * asked near the middle of each gap, at a place no grid has, and where the points around had not foretold its value, the
 * place is kept and the two gaps it makes are asked in turn. A function of two variables is asked on a grid, which whole
 * lines are added to.
 */
template <class F> class Points {
public:
  /** The lines of the grid along one variable; of each gap between them, how wrong the last guess was (< 0: settled). */
  struct Side {
    std::vector<double> at;
    std::vector<int> born;
    std::vector<double> off;
  };

  Side x, y;
  /** The values, v[j][i] at x[i] and y[j]; a function of x has one y. */
  std::vector<std::vector<double>> v;
  /** Whether the points tell the function: its values are then exact, but for the scatter said at each x, if any. */
  bool told = false;
  std::vector<double> scatter;
  /** Whether every value not given could be asked for in the time allowed. */
  bool whole = true;

  Points(F f, std::vector<double> xs, std::vector<double> ys, std::vector<std::vector<double>> vs, long calls, double seconds)
      : v(std::move(vs)), fF(f), fCalls(calls),
        fUntil(std::chrono::steady_clock::now() + std::chrono::microseconds(static_cast<long>(1e6 * seconds))) {
    x.at = std::move(xs);
    y.at = std::move(ys);
    for (std::size_t j = 0; j < v.size(); ++j) {
      for (std::size_t i = 0; i < x.at.size() && !Spent(); ++i) {
        if (!std::isfinite(v[j][i])) v[j][i] = Ask(x.at[i], y.at[j]);
      }
    }
    whole = !Spent();
    if (v.size() == 1) {
      Edges();
      for (std::size_t i = x.at.size(); i-- > 0;) {
        if (std::isfinite(v[0][i])) continue;
        fNone.push_back(x.at[i]);
        x.at.erase(x.at.begin() + i);
        v[0].erase(v[0].begin() + i);
      }
    }
    for (Side *side : {&x, &y}) {
      side->born.assign(side->at.size(), 0);
      side->off.assign(side->at.empty() ? 0 : side->at.size() - 1, INFINITY);
    }
    for (const auto &line : v) {
      for (double value : line) fTop = std::isfinite(value) ? std::max(fTop, std::fabs(value)) : fTop;
    }
  }

  bool Spent() const { return fCalls <= 0 || std::chrono::steady_clock::now() > fUntil; }

  double Ask(double a, double b) {
    --fCalls;
    return fF(a, b);
  }

  /** Closes the gaps until the points around foretell the function in every one, to tol of its size there. */
  void Refine(double tol) {
    Close(tol);
    // where a function of x has no value: nothing is to be told across these places
    for (double t : fNone) {
      const auto i = std::lower_bound(x.at.begin(), x.at.end(), t) - x.at.begin();
      x.at.insert(x.at.begin() + i, t);
      v[0].insert(v[0].begin() + i, NAN);
      if (!scatter.empty()) scatter.insert(scatter.begin() + i, 0);
    }
  }

private:
  F fF;
  long fCalls;
  std::chrono::steady_clock::time_point fUntil;
  double fTop = 0, fTurn = 0;
  /** A place, and how far off a value was there for no other reason than its scatter. */
  typedef std::pair<double, double> Off;
  std::vector<Off> fX, fY, fOff;
  std::vector<double> fNone;
  /** The scatter relative to the values, and from where it is a grain: more than what computing them leaves. */
  double fLoose = 0;
  static constexpr double kGrain = 1e-12;

  /** Next to the places where a function of x has no value, finds where it ends. */
  void Edges() {
    for (std::size_t i = 0; i + 1 < x.at.size(); ++i) {
      const bool first = std::isfinite(v[0][i]);
      if (first == std::isfinite(v[0][i + 1])) continue;
      double at[2] = {x.at[i], x.at[i + 1]}, value[2] = {v[0][i], v[0][i + 1]};
      for (int k = 0; k < 12 && !Spent(); ++k) {
        const double t = 0.5 * (at[0] + at[1]), got = Ask(t, y.at[0]);
        const int side = std::isfinite(got) == first ? 0 : 1;
        at[side] = t;
        value[side] = got;
      }
      for (int side : {0, 1}) {
        if (!(at[side] > x.at[i] && at[side] < x.at[i + 1])) continue;
        ++i;
        x.at.insert(x.at.begin() + i, at[side]);
        v[0].insert(v[0].begin() + i, value[side]);
      }
    }
  }

  void Close(double tol) {
    told = fTop == 0;
    if (told || x.at.size() < 5) return;
    Probe();
    for (int g = 1; g <= 10 && !Spent(); ++g) {
      const bool more = Halve(x, false, g, tol);
      if (!(y.at.size() > 4 && Halve(y, true, g, tol)) && !more) break;
    }
    // gaps left open are kinks and steps, unless they are many: the function has a grain that the points do not show
    told = true;
    for (const Side *side : {&x, &y}) {
      const auto open = std::count_if(side->off.begin(), side->off.end(), [](double off) { return off >= 0; });
      told = told && 4 * open <= static_cast<long>(side->off.size());
    }
    if (!told || fLoose < 1e-15) return;
    told = y.at.size() == 1;
    std::vector<Off> &off = fLoose > kGrain ? fOff : fX;
    std::sort(off.begin(), off.end());
    for (std::size_t i = 0; told && i < x.at.size(); ++i) scatter.push_back(Near(off, x.at[i], 7));
  }

  /** A place in a gap: on which line it is asked, what the points there foretell, how far off that may be. */
  struct Middle {
    std::size_t gap = 0, line = 0;
    double t = 0, room = 0, doubt = -1, got = NAN, off = 0;
    Guess guess;
  };

  /** How much the values scatter, at a few places: what is left of five of them so close that a smooth function is smooth. */
  void Probe() {
    const std::size_t places = 12, nx = x.at.size(), ny = y.at.size();
    double squares = 0;
    for (std::size_t k = 0; k < places && !Spent(); ++k) {
      const std::size_t i = 1 + (nx - 3) * (2 * k + 1) / (2 * places), j = ny * (2 * k + 1) / (2 * places);
      const double t = x.at[i], s = y.at[j], d = 1e-4 * std::min(x.at[i + 1] - t, t - x.at[i - 1]);
      const double left = Ask(t - 2 * d, s) - 4 * Ask(t - d, s) + 6 * Ask(t, s) - 4 * Ask(t + d, s) + Ask(t + 2 * d, s);
      const double size = std::max(std::fabs(v[j][i]), std::max(std::fabs(v[j][i - 1]), std::fabs(v[j][i + 1])));
      if (!std::isfinite(left) || !std::isfinite(size)) continue;
      const double off = std::fabs(left) / std::sqrt(70.);
      fX.emplace_back(t, off);
      fY.emplace_back(s, off);
      if (size > 0) squares += off / size * (off / size);
    }
    std::sort(fY.begin(), fY.end());
    if (!fX.empty()) fLoose = std::sqrt(squares / fX.size());
  }

  /** The scatter of the values around a place: the mean square of the n nearest known, of ascending places. */
  static double Near(const std::vector<Off> &p, double t, std::size_t n) {
    std::size_t to = std::lower_bound(p.begin(), p.end(), Off(t, 0)) - p.begin(), from = to;
    double squares = 0;
    while (to - from < n && (from > 0 || to < p.size())) {
      const bool down = to == p.size() || (from > 0 && t - p[from - 1].first < p[to].first - t);
      const double off = down ? p[--from].second : p[to++].second;
      squares += off * off;
    }
    return to > from ? std::sqrt(squares / (to - from)) : 0;
  }

  /** Asks the function in each open gap of one variable, the least sure first; true when lines were added. */
  bool Halve(Side &side, bool across, int generation, double tol) {
    const std::size_t lines = across ? x.at.size() : y.at.size();
    std::vector<std::vector<double>> at(lines), values(lines);
    for (std::size_t j = 0; j < lines; ++j) {
      for (std::size_t i = 0; i < side.at.size(); ++i) {
        const double value = across ? v[i][j] : v[j][i];
        if (!std::isfinite(value)) continue;
        at[j].push_back(side.at[i]);
        values[j].push_back(value);
      }
    }
    std::vector<Middle> middles;
    for (std::size_t i = 0; i < side.off.size(); ++i) {
      if (side.off[i] < 0) continue;
      Middle m;
      m.gap = i;
      fTurn = std::fmod(fTurn + 0.6180339887498949, 1.);
      m.t = side.at[i] + (0.4 + 0.2 * fTurn) * (side.at[i + 1] - side.at[i]);
      const double loose = Near(across ? fY : fX, m.t, 5);
      for (std::size_t j = 0; j < lines; ++j) {
        if (at[j].size() < 4) continue;
        const Guess guess = Guessed(at[j], values[j], m.t);
        const double room = std::max(tol * std::max(guess.size, 1e-15 * fTop), 5 * guess.gain * loose);
        if (!(guess.doubt / room > m.doubt)) continue;
        m.doubt = guess.doubt / room;
        m.line = j;
        m.room = room;
        m.guess = guess;
      }
      if (m.doubt >= 0) middles.push_back(m);
    }
    std::sort(middles.begin(), middles.end(), [](const Middle &a, const Middle &b) { return a.doubt > b.doubt; });
    std::vector<Middle> wrong;
    std::size_t asked = 0;
    double before = 0, now = 0;
    for (Middle &m : middles) {
      if (Spent()) break;
      ++asked;
      m.got = across ? Ask(x.at[m.line], m.t) : Ask(m.t, y.at[m.line]);
      m.off = std::fabs(m.got - m.guess.value);
      if (!std::isfinite(m.got) && lines == 1) fNone.push_back(m.t);
      const double last = side.off[m.gap];
      side.off[m.gap] = -1;
      if (std::isfinite(last) && std::isfinite(m.off)) {
        before += last;
        now += m.off;
      }
      if (m.off > std::max(m.room, tol * std::fabs(m.got))) wrong.push_back(m);
      else if (std::isfinite(m.off)) fOff.emplace_back(m.t, m.off / m.guess.gain);
    }
    if (asked > 32 && now > 0.75 * before && now < 1e-3 * fTop * asked) {
      // at half the distance the function is off by as much: it has a grain, and the points were close enough already
      fLoose = INFINITY;
      for (const Middle &m : wrong) fOff.emplace_back(m.t, m.off / m.guess.gain);
      for (std::size_t i = side.at.size(); i-- > 0;) {
        if (side.born[i] > 0 && side.born[i] >= generation - 1) Drop(side, across, i);
      }
      side.off.assign(side.at.size() - 1, -1);
      return false;
    }
    // whole lines, then each in its place, from the last to the first
    struct Line {
      std::size_t gap;
      double at;
      std::vector<double> v;
    };
    std::vector<Line> added;
    for (const Middle &m : wrong) {
      if (lines > 1 && Spent()) break;
      std::vector<double> line(lines, m.got);
      for (std::size_t j = 0; j < lines; ++j) {
        if (j != m.line) line[j] = across ? Ask(x.at[j], m.t) : Ask(m.t, y.at[j]);
      }
      side.off[m.gap] = m.off;
      added.push_back({m.gap, m.t, std::move(line)});
    }
    std::sort(added.begin(), added.end(), [](const Line &a, const Line &b) { return a.gap > b.gap; });
    for (Line &one : added) {
      const std::size_t i = one.gap;
      side.at.insert(side.at.begin() + i + 1, one.at);
      side.born.insert(side.born.begin() + i + 1, generation);
      side.off.insert(side.off.begin() + i + 1, side.off[i]);
      if (across) {
        v.insert(v.begin() + i + 1, std::move(one.v));
      } else {
        for (std::size_t j = 0; j < lines; ++j) v[j].insert(v[j].begin() + i + 1, one.v[j]);
      }
    }
    return !added.empty();
  }

  void Drop(Side &side, bool across, std::size_t i) {
    side.at.erase(side.at.begin() + i);
    side.born.erase(side.born.begin() + i);
    if (across) {
      v.erase(v.begin() + i);
    } else {
      for (auto &line : v) line.erase(line.begin() + i);
    }
  }
};

template <class F>
Points<F> PointsOf(F f, std::vector<double> x, std::vector<double> y, std::vector<std::vector<double>> v, long calls,
                   double seconds) {
  return Points<F>(f, std::move(x), std::move(y), std::move(v), calls, seconds);
}

/** True when a formula is code, or calls what the viewer may not know: the user's own, or a rarer function of ROOT. */
inline bool CallsMore(const std::string &formula) {
  if (formula.find('{') != std::string::npos) return true;
  static const std::string known = " sin cos tan asin acos atan atan2 sinh cosh tanh asinh acosh atanh exp log log2 log10 sqrt cbrt"
                                   " pow power sq abs fabs min max sign int floor ceil round erf erfc gamma pi e gaus landau"
                                   " breitwigner gaussian_pdf normal_pdf bigaussian_pdf breitwigner_pdf landau_pdf"
                                   " crystalball_function ";
  std::size_t at = 0;
  while ((at = formula.find('(', at)) != std::string::npos) {
    std::size_t end = at, from;
    while (end > 0 && formula[end - 1] == ' ') --end;
    for (from = end; from > 0; --from) {
      const char c = formula[from - 1];
      if (!std::isalnum(static_cast<unsigned char>(c)) && c != '_' && c != ':') break;
    }
    ++at;
    if (from == end || std::isdigit(static_cast<unsigned char>(formula[from]))) continue;
    std::string name = formula.substr(from, end - from);
    for (const char *space : {"TMath::", "ROOT::Math::", "std::"}) {
      if (name.rfind(space, 0) == 0) name = name.substr(std::string(space).size());
    }
    std::transform(name.begin(), name.end(), name.begin(), [](unsigned char c) { return static_cast<char>(std::tolower(c)); });
    if (known.find(" " + name + " ") == std::string::npos) return true;
  }
  return false;
}

/**
 * C++ code read back from a file: nothing is left of it but the values it was saved with, which ROOT joins by lines.
 * They are the function's to their digits, where the points drawn are only near it.
 */
struct Saved : TF1 {
  static bool Only(const TF1 *f) {
    return !(f->*(&Saved::fSave)).empty() && f->GetFormula() == nullptr && f->GetMethodCall() == nullptr &&
           !(f->*(&Saved::fFunctor)) && !(f->*(&Saved::fComposition));
  }

  /** These values, v[j][i] at x[i], or at x[i] and y[j]. */
  static void Kept(const TF1 *f, bool two, std::vector<double> &x, std::vector<double> &y, std::vector<std::vector<double>> &v) {
    const std::vector<double> &s = f->*(&Saved::fSave);
    const std::size_t n = s.size();
    std::size_t after = two ? 6 : 2;
    const auto ruled = [](double lo, double hi, double steps) {
      std::vector<double> at;
      for (int i = 0; i <= steps; ++i) at.push_back(lo + i * ((hi - lo) / steps));
      return at;
    };
    if (two) {
      if (n < 7) return;
      x = ruled(s[n - 6], s[n - 5], s[n - 2]);
      y = ruled(s[n - 4], s[n - 3], s[n - 1]);
    } else {
      if (n < 5) return;
      y = {0};
      const auto *h = dynamic_cast<const TH1 *>(f->GetParent());
      if (h != nullptr && s[n - 1] == s[n - 2]) {
        // fitted to a histogram with bins of several widths: at their centers
        after = 3;
        const int first = h->GetXaxis()->FindFixBin(s[n - 3]);
        for (std::size_t i = 0; i + after < n; ++i) x.push_back(h->GetXaxis()->GetBinCenter(first + static_cast<int>(i)));
      } else {
        x = ruled(s[n - 2], s[n - 1], static_cast<double>(n - 3));
      }
    }
    if (x.size() * y.size() + after != n) return;
    const double norm = f->IsEvalNormalized() && f->*(&Saved::fNormIntegral) != 0 ? f->*(&Saved::fNormIntegral) : 1;
    for (std::size_t j = 0; j < y.size(); ++j) {
      v.emplace_back();
      for (std::size_t i = 0; i < x.size(); ++i) v.back().push_back(s[j * x.size() + i] / norm);
    }
  }
};

/** What asking the user's code must leave as it was: the sequence of random numbers; and what it says then is not shown. */
struct Aside {
  const Int_t level = gErrorIgnoreLevel;
  std::streambuf *const out = std::cout.rdbuf(nullptr);
  TRandom3 *const random = dynamic_cast<TRandom3 *>(gRandom);
  const TRandom3 was = random != nullptr ? *random : TRandom3();
  Aside() { gErrorIgnoreLevel = kFatal; }
  ~Aside() {
    gErrorIgnoreLevel = level;
    std::cout.rdbuf(out);
    if (random != nullptr) *random = was;
  }
};

/** A function whose formula the viewer may not read, or that has none, by the points it is known by; "" for the others. */
inline std::string KnownOf(TF1 *f, TH1 *painted) {
  const bool two = painted->GetDimension() == 2;
  const int nx = painted->GetNbinsX(), ny = two ? painted->GetNbinsY() : 1;
  const std::string formula = f->GetExpFormula().Data();
  if (painted->GetDimension() > 2 || nx > (two ? 200 : 2000) || ny > 200 || (!formula.empty() && !CallsMore(formula))) return "";
  std::vector<double> x, y = {0};
  std::vector<std::vector<double>> v;
  bool told = false;
  std::string scatter;
  if (Saved::Only(f)) {
    Saved::Kept(f, two, x, y, v);
  } else {
    const Aside aside;
    double at[4] = {0, 0, 0, 0};
    const double *parameters = f->GetParameters();
    f->InitArgs(at, parameters);
    const auto value = [&](double a, double b) {
      at[0] = a;
      at[1] = b;
      try {
        return static_cast<double>(f->EvalPar(at, parameters));
      } catch (...) {
        return static_cast<double>(NAN);
      }
    };
    // the points drawn, and one at each end, just inside
    const auto lines = [](const TAxis *a) {
      const int n = a->GetNbins();
      std::vector<double> centers = {a->GetXmin() + 1e-6 * a->GetBinWidth(1)};
      for (int i = 1; i <= n; ++i) centers.push_back(a->GetBinCenter(i));
      centers.push_back(a->GetXmax() - 1e-6 * a->GetBinWidth(n));
      return centers;
    };
    x = lines(painted->GetXaxis());
    if (two) y = lines(painted->GetYaxis());
    v.assign(y.size(), std::vector<double>(x.size(), NAN));
    // what was drawn must still be what the function gives: it may follow chance, or other things than x
    const bool exact = dynamic_cast<TH1D *>(painted) != nullptr;
    const auto drawn = [&](int i, int j) { return two ? painted->GetBinContent(i, j) : painted->GetBinContent(i); };
    double size = 0;
    int top[2] = {1, 1};
    for (int j = 1; j <= ny; ++j) {
      for (int i = 1; i <= nx; ++i) {
        if (!(std::fabs(drawn(i, j)) > size)) continue;
        size = std::fabs(drawn(i, j));
        top[0] = i;
        top[1] = j;
      }
    }
    for (int k = 0; k <= 3; ++k) {
      const int i = k == 0 ? top[0] : std::max(1, nx * k / 4), j = k == 0 ? top[1] : std::max(1, ny * k / 4);
      const double now = value(x[i], two ? y[j] : 0), was = drawn(i, j);
      if (std::isfinite(was) && !(std::fabs(now - was) <= (exact ? 1e-12 : 1e-6) * size)) return "";
    }
    for (int i = 1; exact && !two && i <= nx; ++i) v[0][i] = drawn(i, 1);
    auto points = PointsOf(value, x, y, v, two ? 6000 : 2000, two ? 0.15 : 0.05);
    if (two && !points.whole) return "";
    points.Refine(two ? 1e-9 : 1e-11);
    x = points.x.at;
    y = points.y.at;
    v = points.v;
    told = points.told;
    for (double e : points.scatter) scatter += (scatter.empty() ? "" : ",") + N(e);
  }
  if (x.empty() || v.empty()) return "";
  std::string out = ",\"known\":{\"x\":" + Exact(x) + (two ? ",\"y\":" + Exact(y) : "") + ",\"v\":[";
  for (std::size_t j = 0; j < v.size(); ++j) {
    for (std::size_t i = 0; i < v[j].size(); ++i) out += (i + j > 0 ? "," : "") + Exact(v[j][i]);
  }
  return out + "],\"told\":" + B(told) + (scatter.empty() ? "" : ",\"e\":[" + scatter + "]") + "}";
}

inline std::string Item(TObject *object, const char *option);

/** What TAttAxis and TAxis keep besides the binning: the style the context menus of an axis change. */
inline std::string Style(TAxis *a) {
  if (a == nullptr) return "{}";
  const Int_t nd = a->GetNdivisions();
  return "{\"nd\":" + N(std::abs(nd) % 1000000) + ",\"opt\":" + B(nd > 0) + ",\"ac\":" + Color(a->GetAxisColor()) +
         ",\"lc\":" + Color(a->GetLabelColor()) + ",\"lf\":" + N(a->GetLabelFont()) +
         ",\"lo\":" + N(a->GetLabelOffset()) + ",\"ls\":" + N(a->GetLabelSize()) +
         ",\"tl\":" + N(a->GetTickLength()) + ",\"to\":" + N(a->GetTitleOffset()) +
         ",\"ts\":" + N(a->GetTitleSize()) + ",\"tc\":" + Color(a->GetTitleColor()) +
         ",\"tf\":" + N(a->GetTitleFont()) + (a->GetMaxDigits() > 0 ? ",\"md\":" + N(a->GetMaxDigits()) : std::string()) +
         ",\"mll\":" + B(a->GetMoreLogLabels()) + ",\"nexp\":" + B(a->GetNoExponent()) +
         ",\"dec\":" + B(a->GetDecimals()) + ",\"time\":" + B(a->GetTimeDisplay()) +
         ",\"tfmt\":" + Q(a->GetTimeFormat()) + ",\"rot\":" + B(a->GetRotateTitle()) +
         ",\"ctr\":" + B(a->GetCenterTitle()) + ",\"clab\":" + B(a->GetCenterLabels()) +
         ",\"ticks\":" + Q(a->GetTicks()) + "}";
}

/**
 * What a graph, a multigraph or a stack keeps for its frame. ROOT tells of it by making one where there is none, which
 * paints the current pad: it is read as it stands.
 */
template <class T> struct Framed : T {
  static TH1 *Frame(const T *object) { return object->*(&Framed::fHistogram); }
  static double Minimum(const T *object) { return object->*(&Framed::fMinimum); }
  static double Maximum(const T *object) { return object->*(&Framed::fMaximum); }
};

/** The least and the most an object was told to show; nothing when ROOT chooses them. */
inline std::string Bounds(double minimum, double maximum) {
  return (minimum != -1111 ? ",\"min\":" + N(minimum) : std::string()) + (maximum != -1111 ? ",\"max\":" + N(maximum) : "");
}

/**
 * The title of a frame and those of its axes. They come from what it frames, whose own may be "title;x;y": once, or again
 * each time it is painted. ROOT reads them here as it does there.
 */
struct Titles {
  std::string title, x, y;
  Titles(const char *written, TH1 *frame, bool again) {
    if (frame != nullptr && !again) {
      Take(frame);
    } else if (frame == nullptr && std::string(written).find(';') == std::string::npos) {
      title = written;
    } else {
      const TDirectory::TContext nowhere(nullptr);
      TH1F read("", "", 1, 0, 1);
      if (frame != nullptr) {
        read.GetXaxis()->SetTitle(frame->GetXaxis()->GetTitle());
        read.GetYaxis()->SetTitle(frame->GetYaxis()->GetTitle());
      }
      read.SetTitle(written);
      Take(&read);
    }
  }
  std::string Axes() const { return ",\"xt\":" + Q(x) + ",\"yt\":" + Q(y); }

private:
  void Take(TH1 *h) {
    title = h->GetTitle();
    x = h->GetXaxis()->GetTitle();
    y = h->GetYaxis()->GetTitle();
  }
};

/** The range of a frame that will be shown again as it is: in x, and in y where ROOT keeps that. */
inline std::string Range(TH1 *frame, bool heights) {
  const TAxis *x = frame->GetXaxis();
  std::string out = ",\"frame\":[" + N(x->GetBinLowEdge(x->GetFirst())) + "," + N(x->GetBinUpEdge(x->GetLast()));
  if (heights) out += "," + N(frame->GetMinimumStored()) + "," + N(frame->GetMaximumStored());
  return out + "]";
}

/** A function's parameters, and what the statistics box shows of its fit: name, value, error, chi2, ndf, probability. */
inline std::string FitOf(TF1 *f, bool rows) {
  std::string out = ",\"par\":[";
  for (Int_t i = 0; i < f->GetNpar(); ++i) out += (i > 0 ? "," : "") + Exact(f->GetParameter(i));
  out += "],\"pn\":[";
  for (Int_t i = 0; i < f->GetNpar(); ++i) out += (i > 0 ? "," : "") + Q(f->GetParName(i));
  out += "]";
  if (!rows) return out;
  out += ",\"fr\":[";
  for (Int_t i = 0; i < f->GetNpar(); ++i) {
    out += (i > 0 ? "," : "") + std::string("[") + Q(f->GetParName(i)) + "," + Q(N(f->GetParameter(i))) + "," +
           Q(N(f->GetParError(i))) + "]";
  }
  out += std::string(f->GetNpar() > 0 ? "," : "") + "[\"#chi2\"," + Q(N(f->GetChisquare())) + "," +
         Q(N(f->GetNDF())) + "],[\"#prob\"," + Q(N(f->GetProb())) + "]]";
  return out;
}

/** The functions of x, or of x and y, fitted to an object and drawn with it, each with its results, and those of the last. */
inline std::string Fits(TList *functions, bool two = false) {
  if (functions == nullptr) return "";
  std::string fits;
  std::string rows;
  TIter next(functions);
  while (TObject *o = next()) {
    auto *f = dynamic_cast<TF1 *>(o);
    if (f == nullptr || (dynamic_cast<TF2 *>(o) != nullptr) != two || f->TestBit(TF1::kNotDraw)) continue;
    std::string fit = Item(f, two ? "CONT3" : "C");
    rows = FitOf(f, true);
    rows = rows.substr(rows.find(",\"fr\""));
    fit.insert(fit.size() - 1, rows);
    fits += (fits.empty() ? "" : ",") + fit;
  }
  return fits.empty() ? "" : ",\"fits\":[" + fits + "]" + rows;
}

/** Any histogram, bins in the order x fastest; a function as the histogram it paints. */
inline std::string Hist(TH1 *h, const char *option, const char *formula = nullptr) {
  const int dim = h->GetDimension();
  const int nx = h->GetNbinsX();
  const int ny = dim > 1 ? h->GetNbinsY() : 1;
  const int nz = dim > 2 ? h->GetNbinsZ() : 1;
  if (static_cast<long>(nx) * ny * nz > kMaxCells) {
    return Head("big", h, option) + ",\"cells\":" + N(static_cast<double>(nx) * ny * nz) + "}";
  }
  std::string out = Head(dim == 1 ? "h1" : dim == 2 ? "h2" : "h3", h, option);
  out += ",\"x\":" + Axis(h->GetXaxis());
  if (dim > 1) out += ",\"y\":" + Axis(h->GetYaxis());
  if (dim > 2) out += ",\"z\":" + Axis(h->GetZaxis());
  else out += ",\"zt\":" + Q(h->GetZaxis()->GetTitle());
  if (dim == 1) out += ",\"yt\":" + Q(h->GetYaxis()->GetTitle());
  out += ",\"v\":[";
  bool first = true;
  for (int iz = 1; iz <= nz; ++iz) {
    for (int iy = 1; iy <= ny; ++iy) {
      for (int ix = 1; ix <= nx; ++ix) {
        if (!first) out += ",";
        first = false;
        out += N(dim == 1 ? h->GetBinContent(ix) : dim == 2 ? h->GetBinContent(ix, iy) : h->GetBinContent(ix, iy, iz));
      }
    }
  }
  out += "]";
  if (dim == 1) {
    out += ",\"err\":[";
    for (int ix = 1; ix <= nx; ++ix) {
      if (ix > 1) out += ",";
      out += N(h->GetBinError(ix));
    }
    out += "]";
    out += ",\"uf\":" + N(h->GetBinContent(0)) + ",\"of\":" + N(h->GetBinContent(nx + 1));
    if (h->GetSumw2N() > 0 && formula == nullptr) out += ",\"w2\":true";
    if (h->GetBarOffset() != 0 || h->GetBarWidth() != 1) {
      out += ",\"bar\":[" + N(h->GetBarOffset()) + "," + N(h->GetBarWidth()) + "]";
    }
  } else if (dim == 2 && h->GetSumw2N() > 0) {
    out += ",\"err\":[";
    for (int iy = 1; iy <= ny; ++iy) {
      for (int ix = 1; ix <= nx; ++ix) out += (ix == 1 && iy == 1 ? "" : ",") + N(h->GetBinError(ix, iy));
    }
    out += "]";
  }
  if (auto *profile = dynamic_cast<TProfile *>(h)) {
    out += ",\"eo\":" + Q(profile->GetErrorOption()) + ",\"be\":[";
    for (int ix = 1; ix <= nx; ++ix) out += (ix > 1 ? "," : "") + N(profile->GetBinEntries(ix));
    out += "]";
  }
  if (h->IsHighlight()) out += ",\"hl\":true";
  out += Bounds(h->GetMinimumStored(), h->GetMaximumStored());
  out += ",\"stats\":" + B(!h->TestBit(TH1::kNoStats) && formula == nullptr);
  out += ",\"entries\":" + N(h->GetEntries()) + ",\"mean\":" + N(h->GetMean(1)) + ",\"std\":" + N(h->GetStdDev(1));
  if (dim > 1) out += ",\"meany\":" + N(h->GetMean(2)) + ",\"stdy\":" + N(h->GetStdDev(2));
  if (formula != nullptr) out += ",\"fn\":" + Q(formula);
  // A fit lives in the histogram's own list of functions, not in the pad.
  if (dim < 3 && formula == nullptr) out += Fits(h->GetListOfFunctions(), dim == 2);
  return out + "}";
}

inline std::string Graph(TGraph *g, const char *option) {
  TH1 *frame = Framed<TGraph>::Frame(g);
  const Titles titles(g->GetTitle(), frame, false);
  std::string out = Head("g", g, option, titles.title);
  const Int_t n = g->GetN();
  auto series = [&](const char *key, const Double_t *values) {
    if (values == nullptr) return;
    out += std::string(",\"") + key + "\":[";
    for (Int_t i = 0; i < n; ++i) {
      if (i > 0) out += ",";
      out += N(values[i]);
    }
    out += "]";
  };
  series("x", g->GetX());
  series("y", g->GetY());
  if (auto *asym = dynamic_cast<TGraphAsymmErrors *>(g)) {
    series("exl", asym->GetEXlow());
    series("exh", asym->GetEXhigh());
    series("eyl", asym->GetEYlow());
    series("eyh", asym->GetEYhigh());
  } else if (auto *errors = dynamic_cast<TGraphErrors *>(g)) {
    series("exl", errors->GetEX());
    series("exh", errors->GetEX());
    series("eyl", errors->GetEY());
    series("eyh", errors->GetEY());
  }
  out += titles.Axes() + (frame != nullptr && !g->TestBit(TGraph::kResetHisto) ? Range(frame, true) : "") +
         Bounds(g->GetMinimum(), g->GetMaximum());
  if (g->GetEditable()) out += ",\"ed\":true";
  if (g->IsHighlight()) out += ",\"hl\":true";
  out += Fits(g->GetListOfFunctions());
  return out + "}";
}

inline std::string Graph2D(TGraph2D *g, const char *option) {
  std::string out = Head("g2", g, option, Titles(g->GetTitle(), nullptr, false).title);
  const Int_t n = g->GetN();
  auto series = [&](const char *key, const Double_t *values) {
    out += std::string(",\"") + key + "\":[";
    for (Int_t i = 0; i < n; ++i) {
      if (i > 0) out += ",";
      out += N(values[i]);
    }
    out += "]";
  };
  series("x", g->GetX());
  series("y", g->GetY());
  series("z", g->GetZ());
  out += ",\"xt\":" + Q(g->GetXaxis() ? g->GetXaxis()->GetTitle() : "") +
         ",\"yt\":" + Q(g->GetYaxis() ? g->GetYaxis()->GetTitle() : "") +
         ",\"zt\":" + Q(g->GetZaxis() ? g->GetZaxis()->GetTitle() : "");
  out += ",\"npx\":" + N(g->GetNpx()) + ",\"npy\":" + N(g->GetNpy()) + ",\"margin\":" + N(g->GetMargin());
  return out + Bounds(g->GetMinimum(), g->GetMaximum()) + "}";
}

inline std::string Text(TText *text, const char *option) {
  return Head("text", text, option) + ",\"x\":" + N(text->GetX()) + ",\"y\":" + N(text->GetY()) +
         ",\"ndc\":" + B(text->TestBit(TText::kTextNDC)) + ",\"s\":" + Q(text->GetTitle()) +
         ",\"sz\":" + N(text->GetTextSize()) + ",\"tc\":" + Color(text->GetTextColor()) +
         ",\"al\":" + N(text->GetTextAlign()) + ",\"an\":" + N(text->GetTextAngle()) +
         ",\"tf\":" + N(text->GetTextFont()) + "}";
}

inline std::string Pave(TPave *pave, const char *option) {
  std::string out = Head(dynamic_cast<TLegend *>(pave) ? "legend" : "pave", pave, option);
  out += ",\"x1\":" + N(pave->GetX1NDC()) + ",\"y1\":" + N(pave->GetY1NDC()) + ",\"x2\":" + N(pave->GetX2NDC()) +
         ",\"y2\":" + N(pave->GetY2NDC()) + ",\"bs\":" + N(pave->GetBorderSize());
  out += ",\"cr\":" + N(pave->GetCornerRadius()) + ",\"shc\":" + Color(pave->GetShadowColor());
  if (auto *att = dynamic_cast<TAttText *>(pave)) {
    out += ",\"ptf\":" + N(att->GetTextFont()) + ",\"pta\":" + N(att->GetTextAlign()) + ",\"pts\":" + N(att->GetTextSize());
  }
  // A TPaveLabel's text size is a fraction of its own height, not of the pad's.
  if (dynamic_cast<TPaveLabel *>(pave) != nullptr) out += ",\"pl\":true";
  if (auto *legend = dynamic_cast<TLegend *>(pave)) {
    out += ",\"mg\":" + N(legend->GetMargin()) + ",\"nc\":" + N(legend->GetNColumns());
    if (legend->GetHeader() != nullptr && *legend->GetHeader() != '\0') out += ",\"hd\":" + Q(legend->GetHeader());
  } else if (auto *pt = dynamic_cast<TPaveText *>(pave)) {
    out += ",\"mg\":" + N(pt->GetMargin()) + ",\"lb\":" + Q(pt->GetLabel());
  }
  out += ",\"lines\":[";
  bool first = true;
  if (auto *label = dynamic_cast<TPaveLabel *>(pave)) {
    out += "{\"s\":" + Q(label->GetLabel()) + ",\"tc\":" + Color(label->GetTextColor()) + "}";
  } else if (auto *legend = dynamic_cast<TLegend *>(pave)) {
    TIter next(legend->GetListOfPrimitives());
    while (auto *entry = dynamic_cast<TLegendEntry *>(next())) {
      // The header is an entry of option "h", sent as the legend's header.
      if (std::string(entry->GetOption()).find('h') != std::string::npos) continue;
      if (!first) out += ",";
      first = false;
      out += "{\"s\":" + Q(entry->GetLabel()) + ",\"o\":" + Q(entry->GetOption()) + Attributes(entry) + "}";
    }
  } else if (auto *paveText = dynamic_cast<TPaveText *>(pave)) {
    TIter next(paveText->GetListOfLines());
    while (TObject *line = next()) {
      if (dynamic_cast<TLine *>(line) != nullptr) {
        out += std::string(first ? "" : ",") + "{\"sep\":true}";
        first = false;
        continue;
      }
      auto *text = dynamic_cast<TText *>(line);
      if (text == nullptr) continue;
      if (!first) out += ",";
      first = false;
      // AddText leaves color, font, size and alignment at 0: the pave's own, as PaintPrimitives reads them.
      const Color_t color = text->GetTextColor() != 0 ? text->GetTextColor() : paveText->GetTextColor();
      out += "{\"s\":" + Q(text->GetTitle()) + ",\"tc\":" + Color(color);
      if (text->GetTextFont() != paveText->GetTextFont()) out += ",\"ef\":" + N(text->GetTextFont());
      if (text->GetTextAlign() != 0 && text->GetTextAlign() != paveText->GetTextAlign()) {
        out += ",\"eal\":" + N(text->GetTextAlign());
      }
      if (text->GetTextSize() != 0 && text->GetTextSize() != paveText->GetTextSize()) out += ",\"esz\":" + N(text->GetTextSize());
      out += "}";
    }
  }
  return out + "]}";
}

/** Several objects drawn in one frame, which is of none of them: what is known of it is told before them. */
inline std::string Group(const char *kind, TObject *owner, TList *members, const char *option, const Titles &titles,
                         const std::string &frame) {
  std::string out = Head(kind, owner, option, titles.title) + titles.Axes() + frame + ",\"items\":[";
  bool first = true;
  if (members != nullptr) {
    for (TObjLink *link = members->FirstLink(); link != nullptr; link = link->Next()) {
      if (!first) out += ",";
      first = false;
      out += Item(link->GetObject(), link->GetOption());
    }
  }
  return out + "]}";
}

/** A stack gives its frame its titles and its heights again each time it is painted, but for heights the mouse chose. */
inline std::string Stack(THStack *stack, const char *option) {
  using Known = Framed<THStack>;
  TH1 *frame = Known::Frame(stack);
  const bool chosen = frame != nullptr && frame->GetDimension() == 1 && frame->TestBit(TH1::kIsZoomed);
  return Group("stack", stack, stack->GetHists(), option, Titles(stack->GetTitle(), frame, true),
               (frame != nullptr ? Range(frame, chosen) : "") + Bounds(Known::Minimum(stack), Known::Maximum(stack)));
}

/** A multigraph keeps the frame it was first painted with, until one of its graphs changes. */
inline std::string Multi(TMultiGraph *multi, const char *option) {
  using Known = Framed<TMultiGraph>;
  TH1 *frame = Known::Frame(multi);
  bool kept = frame != nullptr && frame->GetMinimumStored() < frame->GetMaximumStored();
  if (TList *graphs = multi->GetListOfGraphs()) {
    for (TObject *graph : *graphs) kept = kept && !graph->TestBit(TGraph::kResetHisto);
  }
  TList *functions = const_cast<TList *>(static_cast<const TMultiGraph *>(multi)->GetListOfFunctions());
  return Group("mgraph", multi, multi->GetListOfGraphs(), option, Titles(multi->GetTitle(), frame, false),
               (kept ? Range(frame, true) : "") + Bounds(Known::Minimum(multi), Known::Maximum(multi)) + Fits(functions));
}

/** One object of a pad, by what it is; what the viewer cannot draw is named. */
inline std::string Item(TObject *object, const char *option) {
  if (object == nullptr) return "{\"k\":\"none\"}";
  if (auto *f3 = dynamic_cast<TF3 *>(object)) return Head("other", f3, option) + "}";
  if (auto *f = dynamic_cast<TF1 *>(object)) {
    TH1 *painted = f->GetHistogram();
    if (painted == nullptr) return Head("other", f, option) + "}";
    std::string json = Hist(painted, option, f->GetExpFormula().Data());
    json.insert(json.size() - 1, FitOf(f, false) + KnownOf(f, painted));
    // Named after the function, not after the histogram it fills.
    const std::string was = std::string("\"n\":") + Q(painted->GetName());
    const std::size_t at = json.find(was);
    if (at != std::string::npos) json.replace(at, was.size(), std::string("\"n\":") + Q(f->GetName()));
    return json;
  }
  if (auto *h = dynamic_cast<TH1 *>(object)) return Hist(h, option);
  if (auto *g2 = dynamic_cast<TGraph2D *>(object)) return Graph2D(g2, option);
  if (auto *g = dynamic_cast<TGraph *>(object)) return Graph(g, option);
  if (auto *stack = dynamic_cast<THStack *>(object)) return Stack(stack, option);
  if (auto *multi = dynamic_cast<TMultiGraph *>(object)) return Multi(multi, option);
  if (dynamic_cast<TPaveStats *>(object) != nullptr) return Head("stats", object, option) + "}";
  if (auto *pave = dynamic_cast<TPave *>(object)) return Pave(pave, option);
  if (auto *text = dynamic_cast<TText *>(object)) return Text(text, option);
  if (auto *line = dynamic_cast<TLine *>(object)) {
    return Head("line", line, option) + ",\"x1\":" + N(line->GetX1()) + ",\"y1\":" + N(line->GetY1()) +
           ",\"x2\":" + N(line->GetX2()) + ",\"y2\":" + N(line->GetY2()) +
           ",\"ndc\":" + B(line->TestBit(TLine::kLineNDC)) + "}";
  }
  return Head("other", object, option) + "}";
}

/** The pad ROOT paints in: an object that has no frame yet makes one for its scales. */
struct Current {
  TVirtualPad *const was = gPad;
  explicit Current(TVirtualPad *pad) { gPad = pad; }
  ~Current() { gPad = was; }
};

/** A pad and what it holds, sub-pads placed in their mother's fractions. */
inline std::string Pad(TVirtualPad *pad) {
  const Current current(pad);
  std::string out = "{\"n\":" + Q(pad->GetName()) + ",\"t\":" + Q(pad->GetTitle()) +
                    ",\"px\":" + N(pad->GetXlowNDC()) + ",\"py\":" + N(pad->GetYlowNDC()) +
                    ",\"pw\":" + N(pad->GetWNDC()) + ",\"ph\":" + N(pad->GetHNDC()) +
                    ",\"logx\":" + B(pad->GetLogx()) + ",\"logy\":" + B(pad->GetLogy()) +
                    ",\"logz\":" + B(pad->GetLogz()) + ",\"gridx\":" + B(pad->GetGridx()) +
                    ",\"gridy\":" + B(pad->GetGridy()) + ",\"theta\":" + N(pad->GetTheta()) +
                    ",\"phi\":" + N(pad->GetPhi()) + ",\"fc\":" + Color(pad->GetFillColor()) +
                    ",\"lm\":" + N(pad->GetLeftMargin()) + ",\"rm\":" + N(pad->GetRightMargin()) +
                    ",\"bm\":" + N(pad->GetBottomMargin()) + ",\"tm\":" + N(pad->GetTopMargin()) +
                    ",\"tickx\":" + N(pad->GetTickx()) + ",\"ticky\":" + N(pad->GetTicky()) +
                    ",\"bmode\":" + N(pad->GetBorderMode()) + ",\"bsize\":" + N(pad->GetBorderSize()) +
                    ",\"cross\":" + B(pad->HasCrosshair()) + ",\"editable\":" + B(pad->IsEditable()) +
                    ",\"fixed\":" + B(pad->HasFixedAspectRatio()) + ",\"ux1\":" + N(pad->GetX1()) +
                    ",\"uy1\":" + N(pad->GetY1()) + ",\"ux2\":" + N(pad->GetX2()) + ",\"uy2\":" + N(pad->GetY2());
  // The frame's fill (TFrame::SetFillColor): the frame is not sent as an object, the viewer draws it as the pad's.
  if (TList *primitives = pad->GetListOfPrimitives()) {
    for (TObjLink *link = primitives->FirstLink(); link != nullptr; link = link->Next()) {
      TObject *o = link->GetObject();
      auto *fill = dynamic_cast<TAttFill *>(o);
      if (fill == nullptr || !o->InheritsFrom("TFrame")) continue;
      out += ",\"ffc\":" + Color(fill->GetFillColor()) + ",\"ffs\":" + N(fill->GetFillStyle());
      break;
    }
  }
  // The axes of the frame: those of the first histogram, or of the histogram a graph or a stack draws its frame with.
  if (TList *primitives = pad->GetListOfPrimitives()) {
    TH1 *frame = nullptr;
    for (TObjLink *link = primitives->FirstLink(); link != nullptr && frame == nullptr; link = link->Next()) {
      TObject *o = link->GetObject();
      if (auto *h = dynamic_cast<TH1 *>(o)) frame = h;
      else if (auto *g = dynamic_cast<TGraph *>(o)) frame = g->GetHistogram();
      else if (auto *s = dynamic_cast<THStack *>(o)) frame = s->GetHistogram();
      else if (auto *m = dynamic_cast<TMultiGraph *>(o)) frame = m->GetHistogram();
    }
    if (frame != nullptr) {
      out += ",\"ax\":[" + Style(frame->GetXaxis()) + "," + Style(frame->GetYaxis()) + "," + Style(frame->GetZaxis()) + "]";
    }
  }
  std::string items;
  std::string pads;
  if (TList *primitives = pad->GetListOfPrimitives()) {
    for (TObjLink *link = primitives->FirstLink(); link != nullptr; link = link->Next()) {
      TObject *object = link->GetObject();
      if (auto *sub = dynamic_cast<TVirtualPad *>(object)) {
        pads += (pads.empty() ? "" : ",") + Pad(sub);
      } else if (object != nullptr && !object->InheritsFrom("TFrame")) {
        items += (items.empty() ? "" : ",") + Item(object, link->GetOption());
      }
    }
  }
  return out + ",\"items\":[" + items + "],\"pads\":[" + pads + "]}";
}

inline std::string Canvas(TCanvas *canvas) {
  return "{\"k\":\"canvas\",\"n\":" + Q(canvas->GetName()) + ",\"t\":" + Q(canvas->GetTitle()) +
         ",\"w\":" + N(canvas->GetWw()) + ",\"h\":" + N(canvas->GetWh()) +
         ",\"optstat\":" + N(gStyle->GetOptStat()) + ",\"opttitle\":" + N(gStyle->GetOptTitle()) +
         ",\"optfit\":" + N(gStyle->GetOptFit()) + ",\"statfmt\":" + Q(gStyle->GetStatFormat()) +
         ",\"fitfmt\":" + Q(gStyle->GetFitFormat()) + ",\"gray\":" + B(canvas->IsGrayscale()) +
         ",\"palette\":" + Palette() + ",\"pad\":" + Pad(canvas) + "}";
}

/** A single object, as a canvas of one pad would hold it. */
inline std::string Single(TObject *object, const char *option) {
  return "{\"k\":\"single\",\"optstat\":" + N(gStyle->GetOptStat()) + ",\"opttitle\":" +
         N(gStyle->GetOptTitle()) + ",\"palette\":" + Palette() + ",\"item\":" + Item(object, option) + "}";
}

/* ------------------------------------------------------------------------ */
/* The session                                                              */
/* ------------------------------------------------------------------------ */

inline std::string Keys(TDirectory *directory, int depth) {
  std::string out = "[";
  bool first = true;
  if (directory != nullptr && directory->GetListOfKeys() != nullptr) {
    TIter next(directory->GetListOfKeys());
    while (auto *key = dynamic_cast<TKey *>(next())) {
      if (!first) out += ",";
      first = false;
      out += "{\"n\":" + Q(key->GetName()) + ",\"c\":" + Q(key->GetClassName()) + ",\"t\":" + Q(key->GetTitle()) +
             ",\"cy\":" + N(key->GetCycle());
      TClass *type = TClass::GetClass(key->GetClassName());
      if (type != nullptr && type->InheritsFrom(TDirectory::Class()) && depth < 8) {
        out += ",\"d\":" + Keys(directory->GetDirectory(key->GetName()), depth + 1);
      }
      out += "}";
    }
  }
  return out + "]";
}

/** What the session holds: canvases, objects in memory, open files and their keys. */
inline std::string Inventory() {
  std::string out = "{\"canvases\":[";
  bool first = true;
  TIter canvases(gROOT->GetListOfCanvases());
  while (TObject *c = canvases()) {
    if (!first) out += ",";
    first = false;
    out += "{\"n\":" + Q(c->GetName()) + ",\"t\":" + Q(c->GetTitle()) + ",\"c\":" + Q(c->ClassName()) + "}";
  }
  out += "],\"memory\":[";
  first = true;
  TIter memory(gROOT->GetList());
  while (TObject *o = memory()) {
    if (!first) out += ",";
    first = false;
    out += "{\"n\":" + Q(o->GetName()) + ",\"t\":" + Q(o->GetTitle()) + ",\"c\":" + Q(o->ClassName()) + "}";
  }
  out += "],\"files\":[";
  first = true;
  TIter files(gROOT->GetListOfFiles());
  while (auto *f = dynamic_cast<TFile *>(files())) {
    if (!first) out += ",";
    first = false;
    out += "{\"n\":" + Q(f->GetName()) + ",\"t\":" + Q(f->GetTitle()) + ",\"keys\":" + Keys(f, 0) + "}";
  }
  return out + "]}";
}

/** A file, opened read-only if the session does not hold it yet; gDirectory is left as it was. */
inline TFile *File(const char *path) {
  if (auto *open = dynamic_cast<TFile *>(gROOT->GetListOfFiles()->FindObject(path))) return open;
  TDirectory::TContext keep;
  return TFile::Open(path, "READ");
}

/** Where an object lives: "canvas", "memory", or "file:<path>"; the path inside a file may name directories. */
inline TObject *Find(const std::string &where, const std::string &path) {
  if (where == "canvas") return gROOT->GetListOfCanvases()->FindObject(path.c_str());
  if (where == "memory") {
    TObject *o = gROOT->GetList()->FindObject(path.c_str());
    return o != nullptr ? o : gROOT->FindObject(path.c_str());
  }
  if (where.rfind("file:", 0) == 0) {
    TFile *f = File(where.substr(5).c_str());
    if (f == nullptr || f->IsZombie()) return nullptr;
    TDirectory::TContext keep;
    return f->Get(path.c_str());
  }
  return nullptr;
}

inline std::string Error(const std::string &what) { return "{\"error\":" + Q(what) + "}"; }

/** Opens a file in the session and answers with its keys. */
inline std::string Open(const char *path) {
  TFile *f = File(path);
  if (f == nullptr || f->IsZombie()) return Error(std::string("cannot open ") + path);
  return "{\"n\":" + Q(f->GetName()) + ",\"t\":" + Q(f->GetTitle()) + ",\"keys\":" + Keys(f, 0) + "}";
}

/** A canvas as its pads, anything else as one item. */
inline std::string Object(const char *where, const char *path, const char *option) {
  TObject *object = Find(where, path);
  if (object == nullptr) return Error(std::string("no object ") + path);
  if (auto *canvas = dynamic_cast<TCanvas *>(object)) return Canvas(canvas);
  return Single(object, option);
}

/** The leaves of a tree, which are what TTree::Draw takes. */
inline std::string Leaves(const char *where, const char *path) {
  auto *tree = dynamic_cast<TTree *>(Find(where, path));
  if (tree == nullptr) return Error(std::string("no tree ") + path);
  std::string out = "{\"entries\":" + N(static_cast<double>(tree->GetEntries())) + ",\"leaves\":[";
  bool first = true;
  TIter next(tree->GetListOfLeaves());
  while (auto *leaf = dynamic_cast<TLeaf *>(next())) {
    if (!first) out += ",";
    first = false;
    TBranch *branch = leaf->GetBranch();
    const bool alone = branch != nullptr && branch->GetListOfLeaves()->GetEntries() == 1;
    const std::string name = alone ? branch->GetName() : leaf->GetFullName().Data();
    out += "{\"n\":" + Q(name) + ",\"c\":" + Q(leaf->GetTypeName()) + ",\"t\":" + Q(leaf->GetTitle()) + "}";
  }
  return out + "]}";
}

/** TTree::Draw without graphics: the histogram it fills, drawn with the option given. */
inline std::string Draw(const char *where, const char *path, const char *expression, const char *cut,
                        const char *option) {
  auto *tree = dynamic_cast<TTree *>(Find(where, path));
  if (tree == nullptr) return Error(std::string("no tree ") + path);
  TDirectory::TContext keep;
  const std::string goff = std::string(option) + " goff";
  const Long64_t selected = tree->Draw(expression, cut, goff.c_str());
  if (selected < 0) return Error(std::string("TTree::Draw refused ") + expression);
  TH1 *h = tree->GetHistogram();
  if (h == nullptr) return Error("TTree::Draw made no histogram");
  return Single(h, option);
}

} // namespace SphereView
