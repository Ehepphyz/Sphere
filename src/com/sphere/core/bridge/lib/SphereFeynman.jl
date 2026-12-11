# SphereFeynman.jl -- Feynman diagrams drawn as SVG and PDF in plain Julia, with no package: any Julia 1.x (1.0 on)
# (Sphere Feynman Studio, ':snn' -> Feynman).
#
# A diagram: its title, its vertices (id, x, y, marker, label) and its lines
#   (from, to, style, arrow, bend, label, side, momentum, momentum_direction, loop_angle, color)
# in the studio's units (one unit is 1.6 cm, y upwards). Styles: fermion, photon, boson, gluon, scalar, charged-scalar,
# ghost, majorana, double, plain. Markers: none, dot, blob, cross, empty, square. Labels are a small LaTeX: e^{-},
# \bar{\nu}_{e}, \gamma, Z/\gamma^{*}. An arrow is 1 (from -> to), -1 or 0; a bend the sagitta over the chord (to
# the left of from -> to when positive) or a loop's radius; side 1 puts the label on the left, -1 on the right.
#
#   d = feyn_diagram("e+ e- > mu+ mu-", [("i1", 0.0, 1.0, "none", ""), ...], [("i1", "v1", "fermion", -1, 0.0, raw"e^{+}", 1), ...])
#   feyn_save(d, "ee_mumu")                 # ee_mumu.svg, ee_mumu.pdf
#   feyn_save_all([d1, d2], "all.pdf")      # one page each

feyn_pt() = 72 / 2.54 * 1.6          # points per unit
feyn_lw() = 0.024                    # line width, units
feyn_amp() = 0.075                   # a wave's amplitude
feyn_curl() = 0.07                   # a gluon curl's size
feyn_textsize() = 0.30               # a label's size

function feyn_vertex(v)
    return (id = String(v[1]), x = Float64(v[2]), y = Float64(v[3]), marker = length(v) > 3 ? String(v[4]) : "none",
            label = length(v) > 4 ? String(v[5]) : "")
end

function feyn_line(l)
    get(k, default) = length(l) >= k ? l[k] : default
    return (from = String(l[1]), to = String(l[2]), style = String(l[3]), arrow = Int(get(4, 0)), bend = Float64(get(5, 0.0)),
            label = String(get(6, "")), side = Int(get(7, 1)), mom = String(get(8, "")), momdir = Int(get(9, 1)),
            angle = Float64(get(10, 90.0)), color = UInt32(get(11, 0)))
end

"""A diagram from its title, vertices and lines (see the head of this file)."""
feyn_diagram(title, vertices, lines) = (title = String(title), vertices = [feyn_vertex(v) for v in vertices], lines = [feyn_line(l) for l in lines])

function feyn_find(d, id)
    for v in d.vertices
        v.id == id && return v
    end
    error("no vertex $id")
end

# ---------------------------------------------------------------------------------------------------------------- paths

function feyn_mkpath(xs::Vector{Float64}, ys::Vector{Float64})
    cum = zeros(length(xs))
    for i in 2:length(xs)
        cum[i] = cum[i-1] + hypot(xs[i] - xs[i-1], ys[i] - ys[i-1])
    end
    return (xs = xs, ys = ys, cum = cum, len = cum[end])
end

function feyn_seg(p, s)
    lo, hi = 1, length(p.cum)
    while hi - lo > 1
        mid = (lo + hi) >>> 1
        if p.cum[mid] <= s
            lo = mid
        else
            hi = mid
        end
    end
    return lo
end

function feyn_tangent(p, s)
    length(p.xs) < 2 && return (1.0, 0.0)
    c = clamp(s, 0.0, p.len - 1e-9)
    i = feyn_seg(p, c)
    while i < length(p.xs) - 1 && p.cum[i+1] - p.cum[i] < 1e-12
        i += 1
    end
    dx, dy = p.xs[i+1] - p.xs[i], p.ys[i+1] - p.ys[i]
    d = hypot(dx, dy)
    return d < 1e-12 ? (1.0, 0.0) : (dx / d, dy / d)
end

function feyn_normal(p, s)
    tx, ty = feyn_tangent(p, s)
    return (-ty, tx)
end

function feyn_at(p, s)
    c = clamp(s, 0.0, p.len)
    i = feyn_seg(p, c)
    span = p.cum[i+1] - p.cum[i]
    f = span < 1e-12 ? 0.0 : (c - p.cum[i]) / span
    x = p.xs[i] + f * (p.xs[i+1] - p.xs[i])
    y = p.ys[i] + f * (p.ys[i+1] - p.ys[i])
    if s < 0 || s > p.len
        tx, ty = feyn_tangent(p, s)
        over = s < 0 ? s : s - p.len
        x += tx * over
        y += ty * over
    end
    return (x, y)
end

"""From a to b, bowing to the left by bend times the chord (straight when bend is 0)."""
function feyn_arc(ax, ay, bx, by, bend)
    c = hypot(bx - ax, by - ay)
    if abs(bend) < 1e-6 || c < 1e-9
        return feyn_mkpath([ax, bx], [ay, by])
    end
    s = bend * c
    nx, ny = -(by - ay) / c, (bx - ax) / c
    r = (c * c / 4 + s * s) / (2 * abs(s))
    apx, apy = (ax + bx) / 2 + nx * s, (ay + by) / 2 + ny * s
    sg = sign(s)
    cx, cy = apx - nx * sg * r, apy - ny * sg * r
    a0 = atan(ay - cy, ax - cx)
    a1 = atan(by - cy, bx - cx)
    am = atan(apy - cy, apx - cx)
    ccw = mod(a1 - a0, 2pi)
    sweep = mod(am - a0, 2pi) <= ccw ? ccw : ccw - 2pi
    n = max(24, ceil(Int, abs(sweep) * r / 0.015))
    xs = [cx + r * cos(a0 + sweep * i / n) for i in 0:n]
    ys = [cy + r * sin(a0 + sweep * i / n) for i in 0:n]
    xs[1], ys[1], xs[end], ys[end] = ax, ay, bx, by
    return feyn_mkpath(xs, ys)
end

function feyn_path(d, l)
    a = feyn_find(d, l.from)
    b = feyn_find(d, l.to)
    if l.from == l.to
        r = l.bend > 0.05 ? l.bend : 0.42
        th = deg2rad(l.angle)
        cx, cy = a.x + r * cos(th), a.y + r * sin(th)
        xs = [cx + r * cos(th + pi + 2pi * i / 120) for i in 0:120]
        ys = [cy + r * sin(th + pi + 2pi * i / 120) for i in 0:120]
        return feyn_mkpath(xs, ys)
    end
    return feyn_arc(a.x, a.y, b.x, b.y, l.bend)
end

feyn_round(v) = floor(Int, v + 0.5)

function feyn_wave(p)
    halves = max(2, feyn_round(p.len / 0.13))
    n = halves * 16
    out = Tuple{Float64,Float64}[]
    for i in 0:n
        s = p.len * i / n
        x, y = feyn_at(p, s)
        nx, ny = feyn_normal(p, s)
        off = feyn_amp() * sin(pi * halves * s / p.len)
        push!(out, (x + nx * off, y + ny * off))
    end
    return out
end

function feyn_curls(p)
    loops = max(2, feyn_round(p.len / 0.165))
    a, b = p.len / (2pi * loops), feyn_curl()
    total, n = 2pi * loops, loops * 40
    out = Tuple{Float64,Float64}[]
    for i in 0:n
        phi = total * i / n
        along = a * phi - 0.95 * b * sin(phi)
        t = clamp(min(phi, total - phi) / pi, 0.0, 1.0)
        off = b * (1 - cos(phi)) - b * t * t * (3 - 2t)
        x, y = feyn_at(p, along)
        nx, ny = feyn_normal(p, clamp(along, 0.0, p.len))
        push!(out, (x + nx * off, y + ny * off))
    end
    return out
end

function feyn_offset(p, dd)
    n = max(2, ceil(Int, p.len / 0.03))
    out = Tuple{Float64,Float64}[]
    for i in 0:n
        s = p.len * i / n
        x, y = feyn_at(p, s)
        nx, ny = feyn_normal(p, s)
        push!(out, (x + nx * dd, y + ny * dd))
    end
    return out
end

function feyn_head(x, y, tx, ty, len, hw)
    bx, by = x - tx * len, y - ty * len
    nx, ny = -ty, tx
    inner = len * 0.22
    return [(x, y), (bx + nx * hw, by + ny * hw), (bx + tx * inner, by + ty * inner), (bx - nx * hw, by - ny * hw)]
end

feyn_circle(cx, cy, r, n) = [(cx + r * cos(2pi * i / n), cy + r * sin(2pi * i / n)) for i in 0:n-1]

function feyn_label_offset(style)
    style in ("photon", "boson") && return 0.2 + feyn_amp()
    style == "gluon" && return 0.22 + feyn_curl() * 1.6
    style == "double" && return 0.24
    return 0.2
end

# ---------------------------------------------------------------------------------------------------------------- labels

function feyn_greek_names()
    return Dict("alpha" => 'α', "beta" => 'β', "gamma" => 'γ', "delta" => 'δ', "epsilon" => 'ε', "varepsilon" => 'ε',
        "zeta" => 'ζ', "eta" => 'η', "theta" => 'θ', "vartheta" => 'ϑ', "iota" => 'ι', "kappa" => 'κ', "lambda" => 'λ',
        "mu" => 'μ', "nu" => 'ν', "xi" => 'ξ', "pi" => 'π', "rho" => 'ρ', "sigma" => 'σ', "tau" => 'τ', "upsilon" => 'υ',
        "phi" => 'φ', "varphi" => 'φ', "chi" => 'χ', "psi" => 'ψ', "omega" => 'ω', "Gamma" => 'Γ', "Delta" => 'Δ',
        "Theta" => 'Θ', "Lambda" => 'Λ', "Xi" => 'Ξ', "Pi" => 'Π', "Sigma" => 'Σ', "Upsilon" => 'Υ', "Phi" => 'Φ',
        "Psi" => 'Ψ', "Omega" => 'Ω')
end

function feyn_symbol_names()
    return Dict("to" => '→', "rightarrow" => '→', "leftarrow" => '←', "pm" => '±', "mp" => '∓', "prime" => '′', "ast" => '∗',
        "star" => '⋆', "infty" => '∞', "cdot" => '·', "times" => '×', "ell" => 'ℓ', "partial" => '∂', "leq" => '≤',
        "geq" => '≥', "approx" => '≈', "sim" => '∼', "otimes" => '⊗', "oplus" => '⊕', "neq" => '≠', "hbar" => 'ℏ')
end

feyn_isgreek(c::Char) = 0x370 <= UInt32(c) <= 0x3FF
feyn_issymbol(c::Char) = c in "−→←±∓′∞×·ℓ∗⋆⊗⊕≤≥≈∼∂ℏ≠"

"""A label laid out: its characters (text, kind, x, y, size), its bars (x0, x1, y, size) and its width."""
function feyn_layout(tex::AbstractString, size::Float64)
    cs = collect(tex)
    pieces = Tuple{String,Symbol,Float64,Float64,Float64}[]
    marks = Tuple{Float64,Float64,Float64,Float64}[]
    x = Ref(0.0)
    i = Ref(1)
    feyn_seq!(cs, i, 0.0, size, false, pieces, marks, x, false)
    return pieces, marks, x[]
end

function feyn_seq!(cs, i, y, size, upright, pieces, marks, x, ingroup)
    while i[] <= length(cs)
        c = cs[i[]]
        if c == '}'
            i[] += 1
            ingroup && return
        elseif c == '^' || c == '_'
            i[] += 1
            feyn_atom!(cs, i, c == '^' ? y + 0.42 * size : y - 0.2 * size, size * 0.7, upright, pieces, marks, x)
        else
            feyn_atom!(cs, i, y, size, upright, pieces, marks, x)
        end
    end
end

# The Greek letters of the PDF's Symbol font in the order of its codes (a b c ... z A B ... Z J) and their widths
feyn_symbol_greek() = "αβχδεφγηιϕκλμνοπθρστυϖωξψζΑΒΧΔΕΦΓΗΙΚΛΜΝΟΠΘΡΣΤΥΩΞΨΖϑ"
feyn_symbol_greek_codes() = "abcdefghijklmnopqrstuvwxyzABCDEFGHIKLMNOPQRSTUWXYZJ"
feyn_symbol_greek_widths() = (631, 549, 549, 494, 439, 521, 411, 603, 329, 603, 549, 549, 576, 521, 549, 549, 521, 549, 603, 439,
    576, 713, 686, 493, 686, 494, 722, 667, 722, 612, 611, 763, 603, 722, 333, 722, 686, 889, 722, 722, 768, 741, 556, 592, 611,
    690, 768, 645, 795, 611, 631)

# Times-Roman and Times-Italic (WinAnsiEncoding), characters 32 to 126, in thousandths of the size
feyn_times_roman() = (250, 333, 408, 500, 500, 833, 778, 180, 333, 333, 500, 564, 250, 333, 250, 278, 500, 500, 500, 500, 500,
    500, 500, 500, 500, 500, 278, 278, 564, 564, 564, 444, 921, 722, 667, 667, 722, 611, 556, 722, 722, 333, 389, 722, 611, 889,
    722, 722, 556, 722, 667, 556, 611, 722, 722, 944, 722, 722, 611, 333, 278, 333, 469, 500, 333, 444, 500, 444, 500, 444, 333,
    500, 500, 278, 278, 500, 278, 778, 500, 500, 500, 500, 333, 389, 278, 500, 500, 722, 500, 500, 444, 480, 200, 480, 541)
feyn_times_italic() = (250, 333, 420, 500, 500, 833, 778, 214, 333, 333, 500, 675, 250, 333, 250, 278, 500, 500, 500, 500, 500,
    500, 500, 500, 500, 500, 333, 333, 675, 675, 675, 500, 920, 611, 611, 667, 722, 611, 611, 722, 722, 333, 444, 667, 556, 833,
    667, 722, 611, 722, 611, 500, 556, 722, 611, 833, 611, 556, 556, 389, 278, 389, 422, 500, 333, 500, 500, 444, 500, 444, 278,
    500, 500, 278, 278, 444, 278, 722, 500, 500, 500, 500, 389, 389, 278, 500, 444, 667, 444, 444, 389, 400, 275, 400, 541)

"""A character's width in the Symbol font, in thousandths of the size; 0 when it has none."""
function feyn_symbol_width(c::Char)
    k = findfirst(g -> g == c, collect(feyn_symbol_greek()))
    k === nothing || return feyn_symbol_greek_widths()[k]
    c in "→←" && return 987
    c == '′' && return 247
    c == '∞' && return 713
    c == '·' && return 250
    c in "∗⋆" && return 500
    c == '∂' && return 494
    c in "⊗⊕" && return 768
    c in "−±∓×≤≥≈∼≠" && return 549
    return 0
end

"""A character's width as the PDF sets it (Times, Symbol), in units of the size."""
function feyn_width(c::Char, kind::Symbol)
    u = UInt32(c)
    32 <= u < 127 && return (kind == :italic ? feyn_times_italic() : feyn_times_roman())[u-31] / 1000
    c == 'ℓ' && return 0.278
    w = feyn_symbol_width(c)
    return w > 0 ? w / 1000 : 0.5
end

function feyn_push!(pieces, c::Char, kind::Symbol, x, y, size)
    push!(pieces, (string(c), kind, x[], y, size))
    x[] += feyn_width(c, kind) * size
end

function feyn_atom!(cs, i, y, size, upright, pieces, marks, x)
    i[] > length(cs) && return
    c = cs[i[]]
    if c == '{'
        i[] += 1
        feyn_seq!(cs, i, y, size, upright, pieces, marks, x, true)
    elseif c == '$'
        i[] += 1
    elseif c == '\\'
        i[] += 1
        i[] > length(cs) && return
        j = i[]
        if 'a' <= cs[j] <= 'z' || 'A' <= cs[j] <= 'Z'
            while i[] <= length(cs) && ('a' <= cs[i[]] <= 'z' || 'A' <= cs[i[]] <= 'Z')
                i[] += 1
            end
        else
            i[] += 1
        end
        name = String(cs[j:i[]-1])
        greek = feyn_greek_names()
        symbols = feyn_symbol_names()
        if name in ("bar", "overline", "tilde", "widetilde", "hat", "widehat")
            x0 = x[]
            n0 = length(pieces)
            feyn_atom!(cs, i, y, size, upright, pieces, marks, x)
            low = all(p -> all(ch -> ch in "acegmnopqrsuvwxyzıαγεηικμνοπρστυχω", p[1]), pieces[n0+1:end])
            push!(marks, (x0 + 0.13 * size, x[] + 0.05 * size, y + (low ? 0.6 : 0.8) * size, size))
        elseif name in ("mathrm", "text", "rm", "textrm", "operatorname", "mathsf")
            feyn_atom!(cs, i, y, size, true, pieces, marks, x)
        elseif name in ("mathit", "mathbf", "boldsymbol", "mathcal", "textit")
            feyn_atom!(cs, i, y, size, upright, pieces, marks, x)
        elseif name in (",", ";", ":", " ", "quad", "\\")
            x[] += 0.25 * size
        elseif name == "!"
        elseif haskey(greek, name)
            feyn_push!(pieces, greek[name], :greek, x, y, size)
        elseif haskey(symbols, name)
            feyn_push!(pieces, symbols[name], :symbol, x, y, size)
        else
            for ch in name
                feyn_push!(pieces, ch, :roman, x, y, size)
            end
        end
    else
        i[] += 1
        c == ' ' && return      # math mode: a space only ends a command; "\ " is the space one sees
        if ('a' <= c <= 'z' || 'A' <= c <= 'Z')
            feyn_push!(pieces, c, upright ? :roman : :italic, x, y, size)
        elseif feyn_isgreek(c)
            feyn_push!(pieces, c, :greek, x, y, size)
        elseif c == '-' && !upright
            feyn_push!(pieces, '−', :symbol, x, y, size)
        elseif feyn_issymbol(c)
            feyn_push!(pieces, c, :symbol, x, y, size)
        else
            feyn_push!(pieces, c, :roman, x, y, size)
        end
    end
end

# ---------------------------------------------------------------------------------------------------------------- what is drawn

feyn_points(p) = [(p.xs[k], p.ys[k]) for k in eachindex(p.xs)]
feyn_stroke!(shapes, pts, w, dash, col) = push!(shapes, (pts, false, Float64(w), dash, UInt32(col)))
feyn_fill!(shapes, pts, col) = push!(shapes, (pts, true, 0.0, nothing, UInt32(col)))

"""What a diagram draws: its shapes in the order drawn (points, filled, width, dash, color) and its texts
(x, y, tex, size, fx, fy, color)."""
function feyn_geometry(d; momenta::Bool = false, labels::Bool = true)
    shapes = Tuple{Vector{Tuple{Float64,Float64}},Bool,Float64,Union{Nothing,Tuple{Float64,Float64}},UInt32}[]
    texts = Tuple{Float64,Float64,String,Float64,Float64,Float64,UInt32}[]
    for l in d.lines
        p = feyn_path(d, l)
        col = l.color
        if l.style in ("photon", "boson")
            feyn_stroke!(shapes, feyn_wave(p), feyn_lw(), nothing, col)
        elseif l.style == "gluon"
            feyn_stroke!(shapes, feyn_curls(p), feyn_lw(), nothing, col)
        elseif l.style in ("scalar", "charged-scalar")
            feyn_stroke!(shapes, feyn_points(p), feyn_lw(), (0.11, 0.075), col)
        elseif l.style == "ghost"
            feyn_stroke!(shapes, feyn_points(p), feyn_lw() * 1.5, (0.0001, 0.075), col)
        elseif l.style == "double"
            feyn_stroke!(shapes, feyn_offset(p, 0.032), feyn_lw(), nothing, col)
            feyn_stroke!(shapes, feyn_offset(p, -0.032), feyn_lw(), nothing, col)
        else
            feyn_stroke!(shapes, feyn_points(p), feyn_lw(), nothing, col)
        end
        s = p.len / 2
        x, y = feyn_at(p, s)
        tx, ty = feyn_tangent(p, s)
        nx, ny = feyn_normal(p, s)
        if l.arrow != 0
            feyn_fill!(shapes, feyn_head(x + tx * l.arrow * 0.09, y + ty * l.arrow * 0.09, tx * l.arrow, ty * l.arrow, 0.18, 0.068), col)
        end
        side = l.side == 0 ? 1 : l.side
        nx, ny = nx * side, ny * side
        off = feyn_label_offset(l.style)
        if labels && !isempty(l.label)
            push!(texts, (x + nx * off, y + ny * off, l.label, feyn_textsize(), 0.5 - 0.5nx, 0.5 - 0.5ny, col))
        end
        if momenta && !isempty(l.mom) && l.from != l.to
            moff = off + 0.08
            len = min(0.55, 0.42 * p.len)
            dx, dy = tx * (l.momdir < 0 ? -1 : 1), ty * (l.momdir < 0 ? -1 : 1)
            bx, by = x - nx * moff, y - ny * moff
            feyn_stroke!(shapes, [(bx - dx * len / 2, by - dy * len / 2), (bx + dx * (len / 2 - 0.05), by + dy * (len / 2 - 0.05))], feyn_lw() * 0.75, nothing, col)
            feyn_fill!(shapes, feyn_head(bx + dx * len / 2, by + dy * len / 2, dx, dy, 0.1, 0.04), col)
            push!(texts, (bx - nx * 0.13, by - ny * 0.13, l.mom, feyn_textsize() * 0.72, 0.5 + 0.5nx, 0.5 + 0.5ny, col))
        end
    end
    black = UInt32(0)
    white = UInt32(0xFFFFFF)
    for v in d.vertices
        if v.marker == "dot"
            feyn_fill!(shapes, feyn_circle(v.x, v.y, 0.055, 24), black)
        elseif v.marker == "empty"
            feyn_fill!(shapes, feyn_circle(v.x, v.y, 0.075, 28), white)
            c = feyn_circle(v.x, v.y, 0.075, 28)
            feyn_stroke!(shapes, vcat(c, [c[1]]), feyn_lw(), nothing, black)
        elseif v.marker == "square"
            feyn_fill!(shapes, [(v.x - 0.07, v.y - 0.07), (v.x + 0.07, v.y - 0.07), (v.x + 0.07, v.y + 0.07), (v.x - 0.07, v.y + 0.07)], black)
        elseif v.marker == "cross"
            r = 0.13
            k = r / sqrt(2)
            c = feyn_circle(v.x, v.y, r, 36)
            feyn_fill!(shapes, c, white)
            feyn_stroke!(shapes, vcat(c, [c[1]]), feyn_lw(), nothing, black)
            feyn_stroke!(shapes, [(v.x - k, v.y - k), (v.x + k, v.y + k)], feyn_lw(), nothing, black)
            feyn_stroke!(shapes, [(v.x - k, v.y + k), (v.x + k, v.y - k)], feyn_lw(), nothing, black)
        elseif v.marker == "blob"
            r = 0.3
            c = feyn_circle(v.x, v.y, r, 64)
            feyn_fill!(shapes, c, UInt32(0xD9D9D9))
            cc = -r + 0.06
            u = sqrt(0.5)
            while cc < r
                h = sqrt(max(0.0, r * r - cc * cc)) * 0.96
                px, py = v.x + cc * u, v.y - cc * u
                feyn_stroke!(shapes, [(px - h * u, py - h * u), (px + h * u, py + h * u)], feyn_lw() * 0.55, nothing, UInt32(0x555555))
                cc += 0.075
            end
            feyn_stroke!(shapes, vcat(c, [c[1]]), feyn_lw(), nothing, black)
        end
        if labels && !isempty(v.label)
            sx, sy = 0.0, 0.0
            for l in d.lines
                other = l.from == v.id ? l.to : l.to == v.id ? l.from : ""
                (isempty(other) || other == v.id) && continue
                o = feyn_find(d, other)
                ln = hypot(o.x - v.x, o.y - v.y)
                if ln > 1e-9
                    sx += (o.x - v.x) / ln
                    sy += (o.y - v.y) / ln
                end
            end
            ln = hypot(sx, sy)
            ux, uy = ln < 1e-6 ? (0.0, 1.0) : (-sx / ln, -sy / ln)
            r = v.marker == "blob" ? 0.42 : v.marker == "cross" ? 0.26 : 0.2
            push!(texts, (v.x + ux * r, v.y + uy * r, v.label, feyn_textsize(), 0.5 - 0.5ux, 0.5 - 0.5uy, black))
        end
    end
    return shapes, texts
end

"""Where a text's characters start (its box placed by fx, fy), and its layout."""
function feyn_place(t)
    x, y, tex, size, fx, fy = t[1], t[2], t[3], t[4], t[5], t[6]
    pieces, marks, w = feyn_layout(tex, size)
    h = 0.94 * size
    return x - fx * w, y - fy * h + 0.22 * size, pieces, marks, w
end

function feyn_bounds(shapes, texts)
    x0, y0, x1, y1 = Inf, Inf, -Inf, -Inf
    for (pts, filled, w, _, _) in shapes
        m = filled ? 0.0 : w
        for (x, y) in pts
            x0, y0, x1, y1 = min(x0, x - m), min(y0, y - m), max(x1, x + m), max(y1, y + m)
        end
    end
    for t in texts
        bx, by, _, _, w = feyn_place(t)
        x0, y0, x1, y1 = min(x0, bx), min(y0, by - 0.22 * t[4]), max(x1, bx + w), max(y1, by + 0.72 * t[4])
    end
    return isfinite(x0) ? (x0, y0, x1, y1) : (0.0, 0.0, 1.0, 1.0)
end

feyn_hex(c::UInt32) = "#" * string(c & 0xFFFFFF; base = 16, pad = 6)
feyn_num(v) = (r = round(v; digits = 3); r == round(r) ? string(Int(round(r))) : string(r))
feyn_xml(s) = replace(replace(replace(replace(s, "&" => "&amp;"), "<" => "&lt;"), ">" => "&gt;"), "\"" => "&quot;")

# ---------------------------------------------------------------------------------------------------------------- SVG

"""The diagram as an SVG document."""
function feyn_svg(d; momenta::Bool = false)
    shapes, texts = feyn_geometry(d; momenta = momenta)
    bx0, by0, bx1, by1 = feyn_bounds(shapes, texts)
    s = feyn_pt() * 1.25
    m = 20.0
    w, h = (bx1 - bx0) * s + 2m, (by1 - by0) * s + 2m
    ox, oy = m - bx0 * s, m + by1 * s
    io = IOBuffer()
    println(io, """<?xml version="1.0" encoding="UTF-8"?>""")
    println(io, "<!-- ", feyn_xml(d.title), " (Sphere Feynman Studio) -->")
    println(io, """<svg xmlns="http://www.w3.org/2000/svg" width="$(feyn_num(w))" height="$(feyn_num(h))" viewBox="0 0 $(feyn_num(w)) $(feyn_num(h))">""")
    println(io, """<rect width="100%" height="100%" fill="white"/>""")
    path(pts, close) = join([(k == 1 ? "M" : "L") * feyn_num(ox + p[1] * s) * " " * feyn_num(oy - p[2] * s) for (k, p) in enumerate(pts)]) * (close ? "Z" : "")
    for (pts, filled, lw, dash, col) in shapes
        if filled
            println(io, "<path d=\"", path(pts, true), "\" fill=\"", feyn_hex(col), "\"/>")
            continue
        end
        print(io, "<path d=\"", path(pts, false), "\" fill=\"none\" stroke=\"", feyn_hex(col), "\" stroke-width=\"", feyn_num(lw * s),
              "\" stroke-linecap=\"round\" stroke-linejoin=\"round\"")
        dash === nothing || print(io, " stroke-dasharray=\"", feyn_num(max(0.01, dash[1] * s)), " ", feyn_num(dash[2] * s), "\"")
        println(io, "/>")
    end
    for t in texts
        bx, by, pieces, marks, _ = feyn_place(t)
        for (ch, kind, px, py, sz) in pieces
            italic = kind == :italic || (kind == :greek && islowercase(ch[1]))
            println(io, """<text x="$(feyn_num(ox + (bx + px) * s))" y="$(feyn_num(oy - (by + py) * s))" font-family="'Times New Roman', Times, serif" font-size="$(feyn_num(sz * s))"$(italic ? " font-style=\"italic\"" : "") fill="$(feyn_hex(t[7]))">$(feyn_xml(ch))</text>""")
        end
        for (mx0, mx1, my, sz) in marks
            yy = feyn_num(oy - (by + my) * s)
            println(io, """<line x1="$(feyn_num(ox + (bx + mx0) * s))" y1="$yy" x2="$(feyn_num(ox + (bx + mx1) * s))" y2="$yy" stroke="$(feyn_hex(t[7]))" stroke-width="$(feyn_num(max(0.5, 0.055 * sz * s)))" stroke-linecap="round"/>""")
        end
    end
    println(io, "</svg>")
    return String(take!(io))
end

# ---------------------------------------------------------------------------------------------------------------- PDF

function feyn_symbol_code(c::Char)
    k = findfirst(g -> g == c, collect(feyn_symbol_greek()))
    k === nothing || return UInt8(feyn_symbol_greek_codes()[k])
    table = Dict('−' => 0x2D, '→' => 0xAE, '←' => 0xAC, '±' => 0xB1, '′' => 0xA2, '∞' => 0xA5, '×' => 0xB4, '·' => 0xD7,
        '∗' => 0x2A, '⋆' => 0x2A, '∂' => 0xB6, '≤' => 0xA3, '≥' => 0xB3, '≈' => 0xBB, '∼' => 0x7E, '⊗' => 0xC4, '⊕' => 0xC5, '≠' => 0xB9)
    return get(table, c, nothing)
end

function feyn_pdfstr(b::UInt8)
    (b == UInt8('(') || b == UInt8(')') || b == UInt8('\\')) && return "\\" * Char(b)
    (b < 32 || b > 126) && return "\\" * string(b; base = 8, pad = 3)
    return string(Char(b))
end

feyn_rgb(c::UInt32) = join(feyn_num.([(c >> 16) & 0xFF, (c >> 8) & 0xFF, c & 0xFF] ./ 255), " ")

function feyn_pdf_page(d; momenta::Bool = false)
    shapes, texts = feyn_geometry(d; momenta = momenta)
    bx0, by0, bx1, by1 = feyn_bounds(shapes, texts)
    s = feyn_pt()
    m = 18.0
    w, h = (bx1 - bx0) * s + 2m, (by1 - by0) * s + 2m
    ox, oy = m - bx0 * s, m - by0 * s
    io = IOBuffer()
    print(io, "1 J 1 j\n")
    for (pts, filled, lw, dash, col) in shapes
        if filled
            print(io, feyn_rgb(col), " rg ")
        else
            print(io, feyn_rgb(col), " RG ", feyn_num(lw * s), " w ")
            print(io, dash === nothing ? "[] 0 d " : "[$(feyn_num(max(0.01, dash[1] * s))) $(feyn_num(dash[2] * s))] 0 d ")
        end
        for (k, p) in enumerate(pts)
            print(io, feyn_num(ox + p[1] * s), " ", feyn_num(oy + p[2] * s), k == 1 ? " m " : " l ")
        end
        print(io, filled ? "h f\n" : "S\n")
    end
    for t in texts
        bx, by, pieces, marks, _ = feyn_place(t)
        print(io, feyn_rgb(t[7]), " rg\n")
        for (ch, kind, px, py, sz) in pieces
            c = ch[1]
            font, code = "TR", UInt8('?')
            sym = feyn_symbol_code(c)
            if (kind == :greek || kind == :symbol) && sym !== nothing
                font, code = "SY", sym
            elseif c == 'ℓ'
                font, code = "TI", UInt8('l')
            elseif kind == :italic && UInt32(c) < 128
                font, code = "TI", UInt8(c)
            elseif UInt32(c) < 128
                font, code = "TR", UInt8(c)
            end
            print(io, "BT /", font, " ", feyn_num(sz * s), " Tf 1 0 0 1 ", feyn_num(ox + (bx + px) * s), " ", feyn_num(oy + (by + py) * s),
                  " Tm (", feyn_pdfstr(code), ") Tj ET\n")
        end
        for (mx0, mx1, my, sz) in marks
            yy = feyn_num(oy + (by + my) * s)
            print(io, feyn_rgb(t[7]), " RG ", feyn_num(max(0.4, 0.055 * sz * s)), " w [] 0 d ", feyn_num(ox + (bx + mx0) * s), " ", yy,
                  " m ", feyn_num(ox + (bx + mx1) * s), " ", yy, " l S\n")
        end
    end
    return w, h, String(take!(io))
end

"""The diagrams as a PDF, a page each, in the PDF's standard fonts (Times, Symbol): its bytes."""
function feyn_pdf(ds::AbstractVector; momenta::Bool = false)
    pages = [feyn_pdf_page(d; momenta = momenta) for d in ds]
    io = IOBuffer()
    offsets = Dict{Int,Int}()
    obj(id, body) = (offsets[id] = position(io); print(io, id, " 0 obj\n", body, "\nendobj\n"))
    print(io, "%PDF-1.4\n")
    n = length(pages)
    first = 7
    obj(1, "<< /Type /Catalog /Pages 2 0 R >>")
    obj(2, "<< /Type /Pages /Kids [" * join(["$(first + 2(k - 1)) 0 R" for k in 1:n], " ") * "] /Count $n >>")
    obj(3, "<< /Type /Font /Subtype /Type1 /BaseFont /Times-Italic /Encoding /WinAnsiEncoding >>")
    obj(4, "<< /Type /Font /Subtype /Type1 /BaseFont /Times-Roman /Encoding /WinAnsiEncoding >>")
    obj(5, "<< /Type /Font /Subtype /Type1 /BaseFont /Symbol >>")
    title = join([feyn_pdfstr(UInt8(c)) for c in (isempty(ds) ? "" : ds[1].title) if UInt32(c) < 128])
    obj(6, "<< /Title ($title) /Producer (SphereFeynman.jl) >>")
    for (k, (w, h, content)) in enumerate(pages)
        p = first + 2(k - 1)
        obj(p, "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 $(feyn_num(w)) $(feyn_num(h))] /Resources << /Font << /TI 3 0 R /TR 4 0 R /SY 5 0 R >> >> /Contents $(p + 1) 0 R >>")
        obj(p + 1, "<< /Length $(sizeof(content)) >>\nstream\n" * content * "\nendstream")
    end
    count = first + 2n
    xref = position(io)
    print(io, "xref\n0 $count\n0000000000 65535 f \n")
    for id in 1:count-1
        print(io, lpad(string(offsets[id]), 10, '0'), " 00000 n \n")
    end
    print(io, "trailer\n<< /Size $count /Root 1 0 R /Info 6 0 R >>\nstartxref\n$xref\n%%EOF\n")
    return take!(io)
end

feyn_pdf(d; momenta::Bool = false) = feyn_pdf([d]; momenta = momenta)

"""Writes the diagram to base.svg and base.pdf (the formats asked); answers the files written."""
function feyn_save(d, base::AbstractString; formats = ("svg", "pdf"), momenta::Bool = false)
    written = String[]
    for fmt in formats
        name = "$base.$fmt"
        if fmt == "svg"
            write(name, feyn_svg(d; momenta = momenta))
        elseif fmt == "pdf"
            write(name, feyn_pdf(d; momenta = momenta))
        else
            continue
        end
        push!(written, name)
    end
    return written
end

"""Every diagram on a page of its own in one PDF."""
feyn_save_all(ds, file::AbstractString; momenta::Bool = false) = (write(file, feyn_pdf(ds; momenta = momenta)); file)
