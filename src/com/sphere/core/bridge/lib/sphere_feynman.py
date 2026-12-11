# -*- coding: utf-8 -*-
# sphere_feynman.py -- Feynman diagrams drawn with matplotlib, or without it as SVG and PDF in plain Python
# (Sphere Feynman Studio, ':snn' -> Feynman). SPHERE_FEYNMAN_PLAIN=1 asks for the plain drawing even with matplotlib.
#
# A diagram is a dict: its title, its vertices {id: (x, y, marker, label)} and its lines, each a tuple
#   (from, to, style, arrow, bend, label, side, momentum, momentum_direction, loop_angle, color)
# in the units of the studio (one unit is 1.6 cm, y upwards). Styles: fermion, photon, boson, gluon, scalar,
# charged-scalar, ghost, majorana, double, plain. Markers: none, dot, blob, cross, empty, square. Labels are LaTeX
# (matplotlib's mathtext): e^{-}, \bar{\nu}_{e}, \gamma. An arrow is 1 (from -> to), -1 or 0; a bend is the line's
# sagitta over its chord (to the left of from -> to when positive), or a loop's radius; side is where its label goes
# (1 left, -1 right).
#
#   d = feyn_diagram("e+ e- > mu+ mu-", {"i1": (0, 1, "none", ""), ...}, [("i1", "v1", "fermion", -1, 0, "e^{+}", 1), ...])
#   feyn_save(d, "ee_mumu")                 # ee_mumu.pdf, ee_mumu.png, ee_mumu.svg (no PNG without matplotlib)
#   feyn_save_all([d1, d2], "all.pdf")      # one page each
#   feyn_svg(d), feyn_pdf([d1, d2])         # the SVG text, the PDF bytes, in plain Python
#
# Any Python from 2.7 to the newest 3.x runs it, with any matplotlib (or none): the line below makes Python 2 divide,
# print and read text as Python 3 does, and nothing here needs a feature of a recent Python.
from __future__ import absolute_import, division, print_function, unicode_literals

import io as _feyn_io
import math
import os as _feyn_os
import sys as _feyn_sys

try:                                    # Python 2: str is bytes, unicode the text, long the large ints
    _FEYN_TEXT = (str, unicode)         # noqa: F821
    _FEYN_INT = (int, long)             # noqa: F821
except NameError:                       # Python 3
    _FEYN_TEXT = (str,)
    _FEYN_INT = (int,)
_FEYN_UNICODE = type("")                # the text type: unicode in Python 2 (unicode_literals), str in Python 3


def _feyn_str(s):
    """Text, whatever the Python and whatever was given: bytes read as UTF-8, anything else as its str()."""
    if isinstance(s, _FEYN_UNICODE):
        return s
    if isinstance(s, (bytes, bytearray)):
        return bytes(s).decode("utf-8", "replace")
    return _FEYN_UNICODE(s)


FEYN_PT = 72 / 2.54 * 1.6          # points per unit
FEYN_LW = 0.024 * FEYN_PT          # line width, points
FEYN_AMP = 0.075                   # a wave's amplitude, units
FEYN_CURL = 0.07                   # a gluon curl's size, units
FEYN_TEXT = 0.30                   # a label's size, units


def feyn_diagram(title, vertices, lines):
    """A diagram from its vertices and lines (see the head of this file)."""
    return {"title": title, "vertices": dict(vertices), "lines": [tuple(l) for l in lines]}


def _feyn_round(v):
    return int(math.floor(v + 0.5))


def _feyn_arc(ax_, ay, bx, by, bend):
    """Points from a to b, bowing to the left by bend times the chord (straight when bend is 0)."""
    c = math.hypot(bx - ax_, by - ay)
    if abs(bend) < 1e-6 or c < 1e-9:
        return [(ax_, ay), (bx, by)]
    s = bend * c
    nx, ny = -(by - ay) / c, (bx - ax_) / c
    r = (c * c / 4 + s * s) / (2 * abs(s))
    apx, apy = (ax_ + bx) / 2 + nx * s, (ay + by) / 2 + ny * s
    sg = 1.0 if s > 0 else -1.0
    cx, cy = apx - nx * sg * r, apy - ny * sg * r
    a0 = math.atan2(ay - cy, ax_ - cx)
    a1 = math.atan2(by - cy, bx - cx)
    am = math.atan2(apy - cy, apx - cx)
    ccw = (a1 - a0) % (2 * math.pi)
    sweep = ccw if (am - a0) % (2 * math.pi) <= ccw else ccw - 2 * math.pi
    n = max(24, int(math.ceil(abs(sweep) * r / 0.015)))
    pts = [(cx + r * math.cos(a0 + sweep * i / n), cy + r * math.sin(a0 + sweep * i / n)) for i in range(n + 1)]
    pts[0], pts[-1] = (ax_, ay), (bx, by)
    return pts


def _feyn_loop(x, y, r, angle):
    th = math.radians(angle)
    cx, cy = x + r * math.cos(th), y + r * math.sin(th)
    return [(cx + r * math.cos(th + math.pi + 2 * math.pi * i / 120), cy + r * math.sin(th + math.pi + 2 * math.pi * i / 120))
            for i in range(121)]


class _FeynPath:
    """A polyline measured along its length."""

    def __init__(self, pts):
        self.p = pts
        self.cum = [0.0]
        for (x0, y0), (x1, y1) in zip(pts, pts[1:]):
            self.cum.append(self.cum[-1] + math.hypot(x1 - x0, y1 - y0))
        self.length = self.cum[-1]

    def _seg(self, s):
        lo, hi = 0, len(self.cum) - 1
        while hi - lo > 1:
            mid = (lo + hi) // 2
            if self.cum[mid] <= s:
                lo = mid
            else:
                hi = mid
        return lo

    def tangent(self, s):
        if len(self.p) < 2:
            return 1.0, 0.0
        c = max(0.0, min(self.length - 1e-9, s))
        i = self._seg(c)
        while i < len(self.p) - 2 and self.cum[i + 1] - self.cum[i] < 1e-12:
            i += 1
        (x0, y0), (x1, y1) = self.p[i], self.p[i + 1]
        d = math.hypot(x1 - x0, y1 - y0)
        return (1.0, 0.0) if d < 1e-12 else ((x1 - x0) / d, (y1 - y0) / d)

    def normal(self, s):
        tx, ty = self.tangent(s)
        return -ty, tx

    def at(self, s):
        c = max(0.0, min(self.length, s))
        i = self._seg(c)
        span = self.cum[i + 1] - self.cum[i]
        f = 0.0 if span < 1e-12 else (c - self.cum[i]) / span
        (x0, y0), (x1, y1) = self.p[i], self.p[i + 1]
        x, y = x0 + f * (x1 - x0), y0 + f * (y1 - y0)
        if s < 0 or s > self.length:
            tx, ty = self.tangent(s)
            over = s if s < 0 else s - self.length
            x, y = x + tx * over, y + ty * over
        return x, y


def _feyn_wave(path):
    n_half = max(2, _feyn_round(path.length / 0.13))
    n = n_half * 16
    out = []
    for i in range(n + 1):
        s = path.length * i / n
        (x, y), (nx, ny) = path.at(s), path.normal(s)
        off = FEYN_AMP * math.sin(math.pi * n_half * s / path.length)
        out.append((x + nx * off, y + ny * off))
    return out


def _feyn_curls(path):
    length = path.length
    loops = max(2, _feyn_round(length / 0.165))
    a, b = length / (2 * math.pi * loops), FEYN_CURL
    total, n = 2 * math.pi * loops, loops * 40
    out = []
    for i in range(n + 1):
        phi = total * i / n
        along = a * phi - 0.95 * b * math.sin(phi)
        t = max(0.0, min(1.0, min(phi, total - phi) / math.pi))
        off = b * (1 - math.cos(phi)) - b * t * t * (3 - 2 * t)
        x, y = path.at(along)
        nx, ny = path.normal(max(0.0, min(length, along)))
        out.append((x + nx * off, y + ny * off))
    return out


def _feyn_offset(path, d):
    n = max(2, int(math.ceil(path.length / 0.03)))
    out = []
    for i in range(n + 1):
        s = path.length * i / n
        (x, y), (nx, ny) = path.at(s), path.normal(s)
        out.append((x + nx * d, y + ny * d))
    return out


def _feyn_head(x, y, tx, ty, length, hw):
    bx, by = x - tx * length, y - ty * length
    nx, ny = -ty, tx
    inner = length * 0.22
    return [(x, y), (bx + nx * hw, by + ny * hw), (bx + tx * inner, by + ty * inner), (bx - nx * hw, by - ny * hw)]


def _feyn_align(fx, fy):
    ha = "left" if fx < 0.33 else "right" if fx > 0.67 else "center"
    va = "bottom" if fy < 0.33 else "top" if fy > 0.67 else "center"
    return ha, va


def _feyn_offset_for(style):
    return {"photon": 0.2 + FEYN_AMP, "boson": 0.2 + FEYN_AMP, "gluon": 0.22 + FEYN_CURL * 1.6, "double": 0.24}.get(style, 0.2)


def _feyn_color(c):
    if isinstance(c, _FEYN_INT) and not isinstance(c, bool):
        return "#%06x" % (c & 0xFFFFFF)
    return c or "black"


def _feyn_path(d, line):
    a, b, style, arrow, bend = line[:5]
    x0, y0 = d["vertices"][a][:2]
    x1, y1 = d["vertices"][b][:2]
    if a == b:
        return _FeynPath(_feyn_loop(x0, y0, bend if bend > 0.05 else 0.42, line[9] if len(line) > 9 else 90.0))
    return _FeynPath(_feyn_arc(x0, y0, x1, y1, bend))


def feyn_draw(ax, d, momenta=False, labels=True):
    """Draws a diagram on matplotlib axes (equal aspect, axes hidden)."""
    from matplotlib.patches import Polygon, Circle, Rectangle
    tkw = _feyn_text_kw()
    for line in d["lines"]:
        a, b, style, arrow, bend = line[:5]
        label = line[5] if len(line) > 5 else ""
        side = line[6] if len(line) > 6 and line[6] else 1
        mom = line[7] if len(line) > 7 else ""
        momdir = line[8] if len(line) > 8 else 1
        color = _feyn_color(line[10] if len(line) > 10 else 0)
        path = _feyn_path(d, line)
        kw = dict(color=color, lw=FEYN_LW, solid_capstyle="round", solid_joinstyle="round", dash_capstyle="round", zorder=2)
        if style in ("photon", "boson"):
            pts = [_feyn_wave(path)]
        elif style == "gluon":
            pts = [_feyn_curls(path)]
        elif style == "double":
            pts = [_feyn_offset(path, 0.032), _feyn_offset(path, -0.032)]
        else:
            pts = [path.p]
        for p in pts:
            xs, ys = zip(*p)
            if style in ("scalar", "charged-scalar"):
                ax.plot(xs, ys, dashes=(0.11 * FEYN_PT / FEYN_LW, 0.075 * FEYN_PT / FEYN_LW), **kw)
            elif style == "ghost":
                kw2 = dict(kw, lw=FEYN_LW * 1.5)
                ax.plot(xs, ys, dashes=(0.0001, 0.075 * FEYN_PT / (FEYN_LW * 1.5)), **kw2)
            else:
                ax.plot(xs, ys, **kw)
        s = path.length / 2
        x, y = path.at(s)
        tx, ty = path.tangent(s)
        nx, ny = path.normal(s)
        if arrow:
            tip = (x + tx * arrow * 0.09, y + ty * arrow * 0.09)
            ax.add_patch(Polygon(_feyn_head(tip[0], tip[1], tx * arrow, ty * arrow, 0.18, 0.068), closed=True, color=color, lw=0, zorder=3))
        nx, ny = nx * side, ny * side
        off = _feyn_offset_for(style)
        if labels and label:
            ha, va = _feyn_align(0.5 - 0.5 * nx, 0.5 - 0.5 * ny)
            ax.text(x + nx * off, y + ny * off, "$%s$" % label, fontsize=FEYN_TEXT * FEYN_PT, ha=ha, va=va, color=color, zorder=4, **tkw)
        if momenta and mom and a != b:
            moff = _feyn_offset_for(style) + 0.08
            length = min(0.55, 0.42 * path.length)
            dx, dy = tx * (1 if momdir >= 0 else -1), ty * (1 if momdir >= 0 else -1)
            bx, by = x - nx * moff, y - ny * moff
            ax.plot([bx - dx * length / 2, bx + dx * (length / 2 - 0.05)], [by - dy * length / 2, by + dy * (length / 2 - 0.05)],
                    color=color, lw=FEYN_LW * 0.75, solid_capstyle="round", zorder=2)
            ax.add_patch(Polygon(_feyn_head(bx + dx * length / 2, by + dy * length / 2, dx, dy, 0.1, 0.04), closed=True, color=color, lw=0))
            ha, va = _feyn_align(0.5 + 0.5 * nx, 0.5 + 0.5 * ny)
            ax.text(bx - nx * 0.13, by - ny * 0.13, "$%s$" % mom, fontsize=FEYN_TEXT * 0.72 * FEYN_PT, ha=ha, va=va, color=color, **tkw)
    for vid, v in d["vertices"].items():
        x, y, marker = v[0], v[1], v[2] if len(v) > 2 else "none"
        label = v[3] if len(v) > 3 else ""
        if marker == "dot":
            ax.add_patch(Circle((x, y), 0.055, color="black", zorder=5))
        elif marker == "empty":
            ax.add_patch(Circle((x, y), 0.075, facecolor="white", edgecolor="black", lw=FEYN_LW, zorder=5))
        elif marker == "square":
            ax.add_patch(Rectangle((x - 0.07, y - 0.07), 0.14, 0.14, color="black", zorder=5))
        elif marker == "cross":
            r, k = 0.13, 0.13 / math.sqrt(2)
            ax.add_patch(Circle((x, y), r, facecolor="white", edgecolor="black", lw=FEYN_LW, zorder=5))
            ax.plot([x - k, x + k], [y - k, y + k], color="black", lw=FEYN_LW, zorder=6)
            ax.plot([x - k, x + k], [y + k, y - k], color="black", lw=FEYN_LW, zorder=6)
        elif marker == "blob":
            ax.add_patch(Circle((x, y), 0.3, facecolor="#d9d9d9", edgecolor="black", hatch="////", lw=FEYN_LW, zorder=5))
        if labels and label:
            sx = sy = 0.0
            for line in d["lines"]:
                other = line[1] if line[0] == vid else line[0] if line[1] == vid else None
                if other is None or other == vid:
                    continue
                ox, oy = d["vertices"][other][:2]
                ln = math.hypot(ox - x, oy - y)
                if ln > 1e-9:
                    sx, sy = sx + (ox - x) / ln, sy + (oy - y) / ln
            ln = math.hypot(sx, sy)
            ux, uy = (0.0, 1.0) if ln < 1e-6 else (-sx / ln, -sy / ln)
            r = 0.42 if marker == "blob" else 0.26 if marker == "cross" else 0.2
            ha, va = _feyn_align(0.5 - 0.5 * ux, 0.5 - 0.5 * uy)
            ax.text(x + ux * r, y + uy * r, "$%s$" % label, fontsize=FEYN_TEXT * FEYN_PT, ha=ha, va=va, zorder=6, **tkw)
    ax.set_aspect("equal")
    ax.axis("off")


def _feyn_bounds(d):
    xs = [v[0] for v in d["vertices"].values()]
    ys = [v[1] for v in d["vertices"].values()]
    for line in d["lines"]:
        if line[0] == line[1]:
            x, y = d["vertices"][line[0]][:2]
            r = line[4] if line[4] > 0.05 else 0.42
            xs += [x - 2 * r, x + 2 * r]
            ys += [y - 2 * r, y + 2 * r]
        elif line[4]:
            for p in _feyn_path(d, line).p[::8]:
                xs.append(p[0])
                ys.append(p[1])
    m = 0.75
    return min(xs) - m, min(ys) - m, max(xs) + m, max(ys) + m


def _feyn_text_kw():
    """matplotlib 3.4 and later set each label's mathtext in STIX (Times-like) without touching rcParams."""
    import matplotlib
    try:
        version = tuple(int(x) for x in matplotlib.__version__.split(".")[:2])
    except ValueError:
        return {}
    return {"math_fontfamily": "stix"} if version >= (3, 4) else {}


def feyn_figure(d, momenta=False, labels=True):
    """A figure holding the diagram at its true size (one unit is 1.6 cm): a bare Figure, with no window and
    no pyplot state, so that it can be drawn where there is no display (a graph's run)."""
    from matplotlib.figure import Figure
    from matplotlib.backends.backend_agg import FigureCanvasAgg
    x0, y0, x1, y1 = _feyn_bounds(d)
    inch = 1.6 / 2.54
    fig = Figure(figsize=((x1 - x0) * inch, (y1 - y0) * inch))
    FigureCanvasAgg(fig)                # a canvas of its own: matplotlib before 3.1 gave a bare Figure none to save with
    ax = fig.add_axes([0, 0, 1, 1])
    feyn_draw(ax, d, momenta=momenta, labels=labels)
    ax.set_xlim(x0, x1)
    ax.set_ylim(y0, y1)
    return fig


def feyn_save(d, base, formats=("pdf", "png", "svg"), momenta=False, dpi=200):
    """Writes the diagram to base.pdf, base.png, base.svg; answers the files written. Without matplotlib, SVG and PDF
    are drawn in plain Python and PNG is left out."""
    if not feyn_matplotlib():
        return _feyn_save_plain(d, base, formats, momenta)
    fig = feyn_figure(d, momenta=momenta)
    written = []
    for fmt in formats:
        name = "%s.%s" % (base, fmt)
        fig.savefig(name, dpi=dpi, facecolor="white")
        written.append(name)
    return written


def feyn_save_all(diagrams, pdf, momenta=False):
    """Every diagram on a page of its own in one PDF."""
    if not feyn_matplotlib():
        with open(pdf, "wb") as out:
            out.write(feyn_pdf(list(diagrams), momenta=momenta))
        return pdf
    from matplotlib.backends.backend_pdf import PdfPages
    out = PdfPages(pdf)
    try:
        for d in diagrams:
            out.savefig(feyn_figure(d, momenta=momenta))
    finally:
        out.close()
    return pdf


# ------------------------------------------------------------------------------------------------ without matplotlib
# The same drawing as SVG and PDF in plain Python, in the PDF's standard fonts (Times, Symbol), as SphereFeynman.jl and
# sphere_feynman.hpp draw it: what feyn_save and feyn_save_all write where matplotlib is not installed.

_FEYN_MPL = []


def feyn_matplotlib():
    """Whether matplotlib draws the diagrams (else plain SVG and PDF); SPHERE_FEYNMAN_PLAIN=1 asks for the plain ones."""
    if not _FEYN_MPL:
        plain = _feyn_os.environ.get("SPHERE_FEYNMAN_PLAIN", "").strip() not in ("", "0")
        found = False
        if not plain:
            try:
                import matplotlib  # noqa: F401
                found = True
            except Exception:
                found = False
        _FEYN_MPL.append(found)
    return _FEYN_MPL[0]


_FEYN_NOTED = []


def _feyn_save_plain(d, base, formats, momenta):
    written = []
    for fmt in formats:
        name = "%s.%s" % (base, fmt)
        if fmt == "svg":
            with _feyn_io.open(name, "w", encoding="utf-8", newline="\n") as out:
                out.write(feyn_svg(d, momenta=momenta))
        elif fmt == "pdf":
            with open(name, "wb") as out:
                out.write(feyn_pdf([d], momenta=momenta))
        else:
            if not _FEYN_NOTED:
                _FEYN_NOTED.append(fmt)
                print("sphere_feynman: no matplotlib here: SVG and PDF are drawn in plain Python, %s is left out"
                      " ('pip install matplotlib' draws it)" % fmt.upper(), file=_feyn_sys.stderr)
            continue
        written.append(name)
    return written


_FEYN_GREEK = {"alpha": "α", "beta": "β", "gamma": "γ", "delta": "δ", "epsilon": "ε", "varepsilon": "ε", "zeta": "ζ",
               "eta": "η", "theta": "θ", "vartheta": "ϑ", "iota": "ι", "kappa": "κ", "lambda": "λ", "mu": "μ", "nu": "ν",
               "xi": "ξ", "pi": "π", "rho": "ρ", "sigma": "σ", "tau": "τ", "upsilon": "υ", "phi": "φ", "varphi": "φ",
               "chi": "χ", "psi": "ψ", "omega": "ω", "Gamma": "Γ", "Delta": "Δ", "Theta": "Θ", "Lambda": "Λ", "Xi": "Ξ",
               "Pi": "Π", "Sigma": "Σ", "Upsilon": "Υ", "Phi": "Φ", "Psi": "Ψ", "Omega": "Ω"}
_FEYN_SYMBOLS = {"to": "→", "rightarrow": "→", "leftarrow": "←", "pm": "±", "mp": "∓", "prime": "′", "ast": "∗",
                 "star": "⋆", "infty": "∞", "cdot": "·", "times": "×", "ell": "ℓ", "partial": "∂", "leq": "≤",
                 "geq": "≥", "approx": "≈", "sim": "∼", "otimes": "⊗", "oplus": "⊕", "neq": "≠", "hbar": "ℏ"}
_FEYN_SYMBOL_CHARS = "−→←±∓′∞×·ℓ∗⋆⊗⊕≤≥≈∼∂ℏ≠"
_FEYN_LOW = "acegmnopqrsuvwxyzıαγεηικμνοπρστυχω"
# the Greek letters of the PDF's Symbol font in the order of its codes (a b c ... z A B ... Z J), and their widths
_FEYN_SYMBOL_GREEK = "αβχδεφγηιϕκλμνοπθρστυϖωξψζΑΒΧΔΕΦΓΗΙΚΛΜΝΟΠΘΡΣΤΥΩΞΨΖϑ"
_FEYN_SYMBOL_CODES = "abcdefghijklmnopqrstuvwxyzABCDEFGHIKLMNOPQRSTUWXYZJ"
_FEYN_SYMBOL_WIDTHS = (631, 549, 549, 494, 439, 521, 411, 603, 329, 603, 549, 549, 576, 521, 549, 549, 521, 549, 603, 439,
                       576, 713, 686, 493, 686, 494, 722, 667, 722, 612, 611, 763, 603, 722, 333, 722, 686, 889, 722, 722,
                       768, 741, 556, 592, 611, 690, 768, 645, 795, 611, 631)
_FEYN_SYMBOL_TABLE = {"−": 0x2D, "→": 0xAE, "←": 0xAC, "±": 0xB1, "′": 0xA2, "∞": 0xA5, "×": 0xB4, "·": 0xD7, "∗": 0x2A,
                      "⋆": 0x2A, "∂": 0xB6, "≤": 0xA3, "≥": 0xB3, "≈": 0xBB, "∼": 0x7E, "⊗": 0xC4, "⊕": 0xC5, "≠": 0xB9}
# Times-Roman and Times-Italic (WinAnsiEncoding), characters 32 to 126, in thousandths of the size
_FEYN_TIMES_ROMAN = (250, 333, 408, 500, 500, 833, 778, 180, 333, 333, 500, 564, 250, 333, 250, 278, 500, 500, 500, 500,
                     500, 500, 500, 500, 500, 500, 278, 278, 564, 564, 564, 444, 921, 722, 667, 667, 722, 611, 556, 722,
                     722, 333, 389, 722, 611, 889, 722, 722, 556, 722, 667, 556, 611, 722, 722, 944, 722, 722, 611, 333,
                     278, 333, 469, 500, 333, 444, 500, 444, 500, 444, 333, 500, 500, 278, 278, 500, 278, 778, 500, 500,
                     500, 500, 333, 389, 278, 500, 500, 722, 500, 500, 444, 480, 200, 480, 541)
_FEYN_TIMES_ITALIC = (250, 333, 420, 500, 500, 833, 778, 214, 333, 333, 500, 675, 250, 333, 250, 278, 500, 500, 500, 500,
                      500, 500, 500, 500, 500, 500, 333, 333, 675, 675, 675, 500, 920, 611, 611, 667, 722, 611, 611, 722,
                      722, 333, 444, 667, 556, 833, 667, 722, 611, 722, 611, 500, 556, 722, 611, 833, 611, 556, 556, 389,
                      278, 389, 422, 500, 333, 500, 500, 444, 500, 444, 278, 500, 500, 278, 278, 444, 278, 722, 500, 500,
                      500, 500, 389, 389, 278, 500, 444, 667, 444, 444, 389, 400, 275, 400, 541)
_FEYN_NAMED = {"black": 0x000000, "white": 0xFFFFFF, "red": 0xFF0000, "green": 0x008000, "blue": 0x0000FF,
               "gray": 0x808080, "grey": 0x808080, "orange": 0xFFA500, "purple": 0x800080, "magenta": 0xFF00FF,
               "cyan": 0x00FFFF, "brown": 0xA52A2A, "darkgreen": 0x006400, "navy": 0x000080}


def _feyn_symbol_width(c):
    k = _FEYN_SYMBOL_GREEK.find(c)
    if k >= 0:
        return _FEYN_SYMBOL_WIDTHS[k]
    if c in "→←":
        return 987
    if c == "′":
        return 247
    if c == "∞":
        return 713
    if c == "·":
        return 250
    if c in "∗⋆":
        return 500
    if c == "∂":
        return 494
    if c in "⊗⊕":
        return 768
    if c in "−±∓×≤≥≈∼≠":
        return 549
    return 0


def _feyn_char_width(c, kind):
    """A character's width as the PDF sets it (Times, Symbol), in units of its size."""
    u = ord(c)
    if 32 <= u < 127:
        return (_FEYN_TIMES_ITALIC if kind == "italic" else _FEYN_TIMES_ROMAN)[u - 32] / 1000.0
    if c == "ℓ":
        return 0.278
    w = _feyn_symbol_width(c)
    return w / 1000.0 if w > 0 else 0.5


class _FeynLabel:
    """A label of TeX laid out: its characters (text, kind, x, y, size), its bars (x0, x1, y, size), its width."""

    def __init__(self, tex, size):
        self.cs = _feyn_str(tex)
        self.i = 0
        self.x = 0.0
        self.pieces = []
        self.marks = []
        self.seq(0.0, size, False, False)

    def seq(self, y, size, upright, ingroup):
        while self.i < len(self.cs):
            c = self.cs[self.i]
            if c == "}":
                self.i += 1
                if ingroup:
                    return
            elif c in "^_":
                self.i += 1
                self.atom(y + 0.42 * size if c == "^" else y - 0.2 * size, size * 0.7, upright)
            else:
                self.atom(y, size, upright)

    def push(self, c, kind, y, size):
        self.pieces.append((c, kind, self.x, y, size))
        self.x += _feyn_char_width(c, kind) * size

    def atom(self, y, size, upright):
        if self.i >= len(self.cs):
            return
        c = self.cs[self.i]
        if c == "{":
            self.i += 1
            self.seq(y, size, upright, True)
        elif c == "$":
            self.i += 1
        elif c == "\\":
            self.i += 1
            if self.i >= len(self.cs):
                return
            j = self.i
            if ord(self.cs[j]) < 128 and self.cs[j].isalpha():
                while self.i < len(self.cs) and ord(self.cs[self.i]) < 128 and self.cs[self.i].isalpha():
                    self.i += 1
            else:
                self.i += 1
            name = self.cs[j:self.i]
            if name in ("bar", "overline", "tilde", "widetilde", "hat", "widehat"):
                x0, n0 = self.x, len(self.pieces)
                self.atom(y, size, upright)
                low = all(all(ch in _FEYN_LOW for ch in p[0]) for p in self.pieces[n0:])
                self.marks.append((x0 + 0.13 * size, self.x + 0.05 * size, y + (0.6 if low else 0.8) * size, size))
            elif name in ("mathrm", "text", "rm", "textrm", "operatorname", "mathsf"):
                self.atom(y, size, True)
            elif name in ("mathit", "mathbf", "boldsymbol", "mathcal", "textit"):
                self.atom(y, size, upright)
            elif name in (",", ";", ":", " ", "quad", "\\"):
                self.x += 0.25 * size
            elif name == "!":
                pass
            elif name in _FEYN_GREEK:
                self.push(_FEYN_GREEK[name], "greek", y, size)
            elif name in _FEYN_SYMBOLS:
                self.push(_FEYN_SYMBOLS[name], "symbol", y, size)
            else:
                for ch in name:
                    self.push(ch, "roman", y, size)
        else:
            self.i += 1
            if c == " ":
                return                  # math mode: a space only ends a command; "\ " is the space one sees
            if ord(c) < 128 and c.isalpha():
                self.push(c, "roman" if upright else "italic", y, size)
            elif 0x370 <= ord(c) <= 0x3FF:
                self.push(c, "greek", y, size)
            elif c == "-" and not upright:
                self.push("−", "symbol", y, size)
            elif c in _FEYN_SYMBOL_CHARS:
                self.push(c, "symbol", y, size)
            else:
                self.push(c, "roman", y, size)


def _feyn_rgb_int(c):
    if isinstance(c, bool):
        return 0
    if isinstance(c, _FEYN_INT):
        return c & 0xFFFFFF
    if isinstance(c, _FEYN_TEXT):
        s = c.strip().lower()
        if s.startswith("#") and len(s) == 7:
            try:
                return int(s[1:], 16)
            except ValueError:
                return 0
        return _FEYN_NAMED.get(s, 0)
    return 0


def _feyn_circle(cx, cy, r, n):
    return [(cx + r * math.cos(2 * math.pi * i / n), cy + r * math.sin(2 * math.pi * i / n)) for i in range(n)]


def _feyn_geometry(d, momenta=False, labels=True):
    """What a diagram draws: its shapes in the order drawn (points, filled, width, dash, color) and its texts
    (x, y, tex, size, fx, fy, color), in units."""
    shapes, texts = [], []
    lw = 0.024
    for line in d["lines"]:
        a, b, style, arrow, bend = line[:5]
        label = line[5] if len(line) > 5 else ""
        side = line[6] if len(line) > 6 and line[6] else 1
        mom = line[7] if len(line) > 7 else ""
        momdir = line[8] if len(line) > 8 else 1
        col = _feyn_rgb_int(line[10] if len(line) > 10 else 0)
        path = _feyn_path(d, line)
        if style in ("photon", "boson"):
            shapes.append((_feyn_wave(path), False, lw, None, col))
        elif style == "gluon":
            shapes.append((_feyn_curls(path), False, lw, None, col))
        elif style in ("scalar", "charged-scalar"):
            shapes.append((path.p, False, lw, (0.11, 0.075), col))
        elif style == "ghost":
            shapes.append((path.p, False, lw * 1.5, (0.0001, 0.075), col))
        elif style == "double":
            shapes.append((_feyn_offset(path, 0.032), False, lw, None, col))
            shapes.append((_feyn_offset(path, -0.032), False, lw, None, col))
        else:
            shapes.append((path.p, False, lw, None, col))
        s = path.length / 2
        x, y = path.at(s)
        tx, ty = path.tangent(s)
        nx, ny = path.normal(s)
        if arrow:
            shapes.append((_feyn_head(x + tx * arrow * 0.09, y + ty * arrow * 0.09, tx * arrow, ty * arrow, 0.18, 0.068),
                           True, 0.0, None, col))
        nx, ny = nx * side, ny * side
        off = _feyn_offset_for(style)
        if labels and label:
            texts.append((x + nx * off, y + ny * off, label, FEYN_TEXT, 0.5 - 0.5 * nx, 0.5 - 0.5 * ny, col))
        if momenta and mom and a != b:
            moff = off + 0.08
            length = min(0.55, 0.42 * path.length)
            sg = -1 if momdir < 0 else 1
            dx, dy = tx * sg, ty * sg
            bx, by = x - nx * moff, y - ny * moff
            shapes.append(([(bx - dx * length / 2, by - dy * length / 2),
                            (bx + dx * (length / 2 - 0.05), by + dy * (length / 2 - 0.05))], False, lw * 0.75, None, col))
            shapes.append((_feyn_head(bx + dx * length / 2, by + dy * length / 2, dx, dy, 0.1, 0.04), True, 0.0, None, col))
            texts.append((bx - nx * 0.13, by - ny * 0.13, mom, FEYN_TEXT * 0.72, 0.5 + 0.5 * nx, 0.5 + 0.5 * ny, col))
    for vid, v in d["vertices"].items():
        x, y = v[0], v[1]
        marker = v[2] if len(v) > 2 else "none"
        label = v[3] if len(v) > 3 else ""
        if marker == "dot":
            shapes.append((_feyn_circle(x, y, 0.055, 24), True, 0.0, None, 0))
        elif marker == "empty":
            c = _feyn_circle(x, y, 0.075, 28)
            shapes.append((c, True, 0.0, None, 0xFFFFFF))
            shapes.append((c + [c[0]], False, lw, None, 0))
        elif marker == "square":
            shapes.append(([(x - 0.07, y - 0.07), (x + 0.07, y - 0.07), (x + 0.07, y + 0.07), (x - 0.07, y + 0.07)], True, 0.0,
                           None, 0))
        elif marker == "cross":
            r = 0.13
            k = r / math.sqrt(2)
            c = _feyn_circle(x, y, r, 36)
            shapes.append((c, True, 0.0, None, 0xFFFFFF))
            shapes.append((c + [c[0]], False, lw, None, 0))
            shapes.append(([(x - k, y - k), (x + k, y + k)], False, lw, None, 0))
            shapes.append(([(x - k, y + k), (x + k, y - k)], False, lw, None, 0))
        elif marker == "blob":
            r = 0.3
            c = _feyn_circle(x, y, r, 64)
            shapes.append((c, True, 0.0, None, 0xD9D9D9))
            cc, u = -r + 0.06, math.sqrt(0.5)
            while cc < r:
                h = math.sqrt(max(0.0, r * r - cc * cc)) * 0.96
                px, py = x + cc * u, y - cc * u
                shapes.append(([(px - h * u, py - h * u), (px + h * u, py + h * u)], False, lw * 0.55, None, 0x555555))
                cc += 0.075
            shapes.append((c + [c[0]], False, lw, None, 0))
        if labels and label:
            sx = sy = 0.0
            for line in d["lines"]:
                other = line[1] if line[0] == vid else line[0] if line[1] == vid else None
                if other is None or other == vid:
                    continue
                ox, oy = d["vertices"][other][:2]
                ln = math.hypot(ox - x, oy - y)
                if ln > 1e-9:
                    sx, sy = sx + (ox - x) / ln, sy + (oy - y) / ln
            ln = math.hypot(sx, sy)
            ux, uy = (0.0, 1.0) if ln < 1e-6 else (-sx / ln, -sy / ln)
            r = 0.42 if marker == "blob" else 0.26 if marker == "cross" else 0.2
            texts.append((x + ux * r, y + uy * r, label, FEYN_TEXT, 0.5 - 0.5 * ux, 0.5 - 0.5 * uy, 0))
    return shapes, texts


def _feyn_place(t):
    """Where a text's characters start (its box placed by fx, fy), and its layout."""
    x, y, tex, size, fx, fy = t[:6]
    lay = _FeynLabel(tex, size)
    return x - fx * lay.x, y - fy * 0.94 * size + 0.22 * size, lay.pieces, lay.marks, lay.x


def _feyn_plain_bounds(shapes, texts):
    x0 = y0 = float("inf")
    x1 = y1 = float("-inf")
    for pts, filled, w, _, _ in shapes:
        m = 0.0 if filled else w
        for x, y in pts:
            x0, y0, x1, y1 = min(x0, x - m), min(y0, y - m), max(x1, x + m), max(y1, y + m)
    for t in texts:
        bx, by, _, _, w = _feyn_place(t)
        x0, y0, x1, y1 = min(x0, bx), min(y0, by - 0.22 * t[3]), max(x1, bx + w), max(y1, by + 0.72 * t[3])
    return (x0, y0, x1, y1) if not (math.isinf(x0) or math.isnan(x0)) else (0.0, 0.0, 1.0, 1.0)


def _feyn_num(v):
    r = round(v, 3)
    return str(int(r)) if r == int(r) else repr(r)


def _feyn_hex(c):
    return "#%06x" % (c & 0xFFFFFF)


def _feyn_xml(s):
    return _feyn_str(s).replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace('"', "&quot;")


def feyn_svg(d, momenta=False, labels=True):
    """The diagram as an SVG document, in plain Python."""
    shapes, texts = _feyn_geometry(d, momenta, labels)
    bx0, by0, bx1, by1 = _feyn_plain_bounds(shapes, texts)
    s, m = FEYN_PT * 1.25, 20.0
    w, h = (bx1 - bx0) * s + 2 * m, (by1 - by0) * s + 2 * m
    ox, oy = m - bx0 * s, m + by1 * s
    out = ['<?xml version="1.0" encoding="UTF-8"?>',
           "<!-- %s (Sphere Feynman Studio) -->" % _feyn_xml(d["title"]).replace("--", "- -"),
           '<svg xmlns="http://www.w3.org/2000/svg" width="%s" height="%s" viewBox="0 0 %s %s">'
           % (_feyn_num(w), _feyn_num(h), _feyn_num(w), _feyn_num(h)),
           '<rect width="100%" height="100%" fill="white"/>']

    def path(pts, close):
        return "".join(("M" if k == 0 else "L") + _feyn_num(ox + x * s) + " " + _feyn_num(oy - y * s)
                       for k, (x, y) in enumerate(pts)) + ("Z" if close else "")

    for pts, filled, lw, dash, col in shapes:
        if filled:
            out.append('<path d="%s" fill="%s"/>' % (path(pts, True), _feyn_hex(col)))
            continue
        line = ('<path d="%s" fill="none" stroke="%s" stroke-width="%s" stroke-linecap="round" stroke-linejoin="round"'
                % (path(pts, False), _feyn_hex(col), _feyn_num(lw * s)))
        if dash is not None:
            line += ' stroke-dasharray="%s %s"' % (_feyn_num(max(0.01, dash[0] * s)), _feyn_num(dash[1] * s))
        out.append(line + "/>")
    for t in texts:
        bx, by, pieces, marks, _ = _feyn_place(t)
        for ch, kind, px, py, sz in pieces:
            italic = kind == "italic" or (kind == "greek" and ch.islower())
            out.append('<text x="%s" y="%s" font-family="\'Times New Roman\', Times, serif" font-size="%s"%s fill="%s">%s</text>'
                       % (_feyn_num(ox + (bx + px) * s), _feyn_num(oy - (by + py) * s), _feyn_num(sz * s),
                          ' font-style="italic"' if italic else "", _feyn_hex(t[6]), _feyn_xml(ch)))
        for mx0, mx1, my, sz in marks:
            yy = _feyn_num(oy - (by + my) * s)
            out.append('<line x1="%s" y1="%s" x2="%s" y2="%s" stroke="%s" stroke-width="%s" stroke-linecap="round"/>'
                       % (_feyn_num(ox + (bx + mx0) * s), yy, _feyn_num(ox + (bx + mx1) * s), yy, _feyn_hex(t[6]),
                          _feyn_num(max(0.5, 0.055 * sz * s))))
    out.append("</svg>")
    return "\n".join(out) + "\n"


def _feyn_pdf_str(b):
    if b in (0x28, 0x29, 0x5C):
        return "\\%c" % b
    if b < 32 or b > 126:
        return "\\%03o" % b
    return "%c" % b


def _feyn_pdf_rgb(c):
    return " ".join(_feyn_num(((c >> k) & 0xFF) / 255.0) for k in (16, 8, 0))


def _feyn_pdf_glyph(c, kind):
    """The font (TI Times-Italic, TR Times-Roman, SY Symbol) and the code a character is set with."""
    k = _FEYN_SYMBOL_GREEK.find(c)
    sym = ord(_FEYN_SYMBOL_CODES[k]) if k >= 0 else _FEYN_SYMBOL_TABLE.get(c)
    if kind in ("greek", "symbol") and sym is not None:
        return "SY", sym
    if c == "ℓ":
        return "TI", ord("l")
    if kind == "italic" and ord(c) < 128:
        return "TI", ord(c)
    if ord(c) < 128:
        return "TR", ord(c)
    return "TR", ord("?")


def _feyn_pdf_page(d, momenta=False, labels=True):
    shapes, texts = _feyn_geometry(d, momenta, labels)
    bx0, by0, bx1, by1 = _feyn_plain_bounds(shapes, texts)
    s, m = FEYN_PT, 18.0
    w, h = (bx1 - bx0) * s + 2 * m, (by1 - by0) * s + 2 * m
    ox, oy = m - bx0 * s, m - by0 * s
    out = ["1 J 1 j"]
    for pts, filled, lw, dash, col in shapes:
        ops = [_feyn_pdf_rgb(col) + (" rg" if filled else " RG " + _feyn_num(lw * s) + " w")]
        if not filled:
            ops.append("[] 0 d" if dash is None else "[%s %s] 0 d" % (_feyn_num(max(0.01, dash[0] * s)), _feyn_num(dash[1] * s)))
        for k, (x, y) in enumerate(pts):
            ops.append("%s %s %s" % (_feyn_num(ox + x * s), _feyn_num(oy + y * s), "m" if k == 0 else "l"))
        ops.append("h f" if filled else "S")
        out.append(" ".join(ops))
    for t in texts:
        bx, by, pieces, marks, _ = _feyn_place(t)
        out.append(_feyn_pdf_rgb(t[6]) + " rg")
        for ch, kind, px, py, sz in pieces:
            font, code = _feyn_pdf_glyph(ch, kind)
            out.append("BT /%s %s Tf 1 0 0 1 %s %s Tm (%s) Tj ET" % (font, _feyn_num(sz * s), _feyn_num(ox + (bx + px) * s),
                                                                    _feyn_num(oy + (by + py) * s), _feyn_pdf_str(code)))
        for mx0, mx1, my, sz in marks:
            yy = _feyn_num(oy + (by + my) * s)
            out.append("%s RG %s w [] 0 d %s %s m %s %s l S" % (_feyn_pdf_rgb(t[6]), _feyn_num(max(0.4, 0.055 * sz * s)),
                                                               _feyn_num(ox + (bx + mx0) * s), yy, _feyn_num(ox + (bx + mx1) * s), yy))
    return w, h, "\n".join(out) + "\n"


def feyn_pdf(diagrams, momenta=False, labels=True):
    """The diagrams (or a diagram) as a PDF, a page each, in the PDF's standard fonts (Times, Symbol): its bytes."""
    if isinstance(diagrams, dict):
        diagrams = [diagrams]
    pages = [_feyn_pdf_page(d, momenta, labels) for d in diagrams]
    out = bytearray(b"%PDF-1.4\n")
    offsets = {}

    def obj(i, body):
        offsets[i] = len(out)
        out.extend(("%d 0 obj\n%s\nendobj\n" % (i, body)).encode("latin-1"))

    n, first = len(pages), 7
    obj(1, "<< /Type /Catalog /Pages 2 0 R >>")
    obj(2, "<< /Type /Pages /Kids [%s] /Count %d >>" % (" ".join("%d 0 R" % (first + 2 * k) for k in range(n)), n))
    obj(3, "<< /Type /Font /Subtype /Type1 /BaseFont /Times-Italic /Encoding /WinAnsiEncoding >>")
    obj(4, "<< /Type /Font /Subtype /Type1 /BaseFont /Times-Roman /Encoding /WinAnsiEncoding >>")
    obj(5, "<< /Type /Font /Subtype /Type1 /BaseFont /Symbol >>")
    title = "".join(_feyn_pdf_str(ord(c)) for c in (diagrams[0]["title"] if diagrams else "") if ord(c) < 128)
    obj(6, "<< /Title (%s) /Producer (sphere_feynman.py) >>" % title)
    for k, (w, h, content) in enumerate(pages):
        p = first + 2 * k
        obj(p, "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 %s %s] /Resources << /Font << /TI 3 0 R /TR 4 0 R /SY 5 0 R >> >>"
               " /Contents %d 0 R >>" % (_feyn_num(w), _feyn_num(h), p + 1))
        obj(p + 1, "<< /Length %d >>\nstream\n%s\nendstream" % (len(content), content))
    count = first + 2 * n
    xref = len(out)
    out.extend(("xref\n0 %d\n0000000000 65535 f \n" % count).encode("latin-1"))
    for i in range(1, count):
        out.extend(("%010d 00000 n \n" % offsets[i]).encode("latin-1"))
    out.extend(("trailer\n<< /Size %d /Root 1 0 R /Info 6 0 R >>\nstartxref\n%d\n%%%%EOF\n" % (count, xref)).encode("latin-1"))
    return bytes(out)
