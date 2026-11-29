# SphereSNN.jl
#
# The Sphere Neural Network from Julia (sphere_snn.py says what the network is): what the machine holds, Julia's own
# neurons (JetReconstruction.jl) wired to the others, and every neuron of any Python, on either side of WSL, through
# the gateway -- ROOT, FastJet and fjcontrib, HepMC3, Geant4 (through Cling), PyTorch, TensorFlow, JAX, pyhf. Nothing
# to install: arrays go as SPX files, as everywhere in Sphere.
#
#     include(joinpath(ENV["SPHERE_BRIDGE_LIB"], "SphereSNN.jl"))
#     using .SphereSNN
#
#     SphereSNN.neurons()                                   # every neuron: id, version, side, languages
#     SphereSNN.has("geant4")                               # held by the machine, on either side
#     jets = SphereSNN.jets(px, py, pz, E; R = 0.4)          # JetReconstruction.jl when installed, else FastJet
#     jets = SphereSNN.jets(px, py, pz, E; via = :fastjet)   # FastJet, in the Python that holds it
#     SphereSNN.hub("ROOT.gROOT.GetVersion()")               # Python where the neurons are; arrays as keywords
#     SphereSNN.material("G4_WATER")                        # Geant4's: density, X0, lambda_I (through Cling)
#     SphereSNN.tree(path, "jets", ["pt", "eta"])            # a ROOT tree's branches as a Matrix
#     SphereSNN.pyhf(s, b, db, n; points = 21)              # CLs and the upper limit
#     SphereSNN.golem95("dd0", 0, 0, 0, 0, s, t, 0, 0, 0, 0)  # Golem95's one-loop integrals (pole2, pole1, finite)
#     SphereSNN.route("hepmc3", "pyhf")                     # the synapses carrying data from one neuron to another

__precompile__(false)      # loaded by `using SphereSNN` in what Sphere starts: nothing is written to Julia's depot
module SphereSNN

isdefined(Main, :SphereMLink) || Base.include(@__MODULE__, joinpath(@__DIR__, "SphereMLink.jl"))
const ML = isdefined(Main, :SphereMLink) ? Main.SphereMLink : SphereMLink

export neurons, has, jets, hub, material, tree, pyhf, route, synapses, golem95

"""windows, wsl-<distribution>, linux or macos: where this Julia runs."""
function side()
    Sys.iswindows() && return "windows"
    Sys.isapple() && return "macos"
    text = isfile("/proc/version") ? lowercase(read("/proc/version", String)) : ""
    occursin("microsoft", text) || return "linux"
    d = get(ENV, "WSL_DISTRO_NAME", "")
    isempty(d) ? "wsl" : "wsl-" * d
end

"""\$SPHERE_SNN: the network's folder, one subfolder a side."""
network_folder() = get(ENV, "SPHERE_SNN", joinpath(ML.SPX.bridge_folder(), "snn"))

const Row = NamedTuple{(:id, :title, :version, :side, :languages, :where, :family),NTuple{7,String}}

function readtsv(path, n)
    rows = Vector{Vector{String}}()
    isfile(path) || return rows
    for line in eachline(path)
        (isempty(line) || startswith(line, "#")) && continue
        f = String.(split(line, '\t'))
        length(f) < n && append!(f, fill("", n - length(f)))
        push!(rows, f[1:n])
    end
    rows
end

"""The neurons the machine holds as this side sees them (from Windows, those of WSL too)."""
function neurons(; of_side = side())
    [Row(Tuple(r)) for r in readtsv(joinpath(network_folder(), of_side, "neurons.tsv"), 7)]
end

has(id::AbstractString) = any(n -> n.id == id, neurons())
version(id::AbstractString) = (i = findfirst(n -> n.id == id, neurons()); i === nothing ? "" : neurons()[i].version)

"""The synapses of the network: (id, from, to, what, languages)."""
function synapses()
    rows = readtsv(joinpath(network_folder(), side(), "synapses.tsv"), 5)
    [(id = r[1], from = r[2], to = r[3], what = r[4], languages = r[5]) for r in rows]
end

"""The shortest chain of synapses carrying data from one neuron to another; nothing when none does."""
function route(a::AbstractString, b::AbstractString)
    edges = Dict{String,Vector{Tuple{String,Any}}}()
    for s in synapses()
        push!(get!(edges, s.from, []), (s.to, s))
        occursin("<>", s.id) && push!(get!(edges, s.to, []), (s.from, s))
    end
    prev = Dict{String,Any}(a => nothing)
    todo = [a]
    while !isempty(todo)
        x = popfirst!(todo)
        x == b && break
        for (y, s) in get(edges, x, [])
            haskey(prev, y) && continue
            prev[y] = (x, s)
            push!(todo, y)
        end
    end
    haskey(prev, b) || return nothing
    chain = []
    while prev[b] !== nothing
        x, s = prev[b]
        pushfirst!(chain, s)
        b = x
    end
    chain
end

"""Python run in the gateway, every neuron of its Python at hand (one it lacks is asked of the Python that has it,
on either side of WSL); the keywords are its arrays, the value of the last expression comes back."""
hub(code::AbstractString; session = "snn", timeout = 0.0, arrays...) = ML.py(code; session, timeout, arrays...)

pyhf(s, b, db, n; kw...) = ML.pyhf(s, b, db, n; kw...)

"""A Geant4 material through Cling, in the Python that holds Geant4: density (g/cm3), X0 and lambda_I (cm)."""
material(name::AbstractString) = hub("g4\nsnn.g4_material($(repr(String(name))))")

"""A ROOT tree's branches (or expressions uproot reads) as the columns of a Matrix, one row an entry (a vector
branch flattened)."""
tree(path::AbstractString, name::AbstractString, branches::Vector{<:AbstractString}) =
    hub("uproot\nsnn._columns($(repr(String(path))), $(repr(String(name))), [$(join(repr.(String.(branches)), ", "))])")

# ---------------------------------------------------------------------------------------------------------------------
# Jets: Julia's JetReconstruction.jl, or FastJet through the gateway
# ---------------------------------------------------------------------------------------------------------------------

const JETRECO = Base.PkgId(Base.UUID("44e8cb2c-dfab-4825-9c70-d4808a591196"), "JetReconstruction")

jetreconstruction_installed() = Base.find_package("JetReconstruction") !== nothing

function jetreconstruction()
    isdefined(Main, :JetReconstruction) && return Main.JetReconstruction
    Base.require(JETRECO)
end

const ALGORITHM = Dict(-1 => "antikt_algorithm", 0 => "cambridge_algorithm", 1 => "kt_algorithm")

"""Jets of particles given by their four-momenta: a Vector of (px, py, pz, E, pt, rapidity, phi, m), the hardest
first. via = :auto takes JetReconstruction.jl when it is installed and FastJet otherwise; :jetreconstruction or
:fastjet say which. p = -1 is anti-kt, 0 Cambridge/Aachen, 1 kt."""
function jets(px, py, pz, E; R = 0.4, p = -1, ptmin = 0.0, via = :auto)
    use = via == :auto ? (jetreconstruction_installed() ? :jetreconstruction : :fastjet) : via
    if use == :jetreconstruction
        JR = jetreconstruction()
        call(f, args...; kw...) = Base.invokelatest(f, args...; kw...)
        parts = [call(JR.PseudoJet, Float64(px[i]), Float64(py[i]), Float64(pz[i]), Float64(E[i])) for i in eachindex(px)]
        algorithm = p == -1 ? JR.JetAlgorithm.AntiKt : p == 0 ? JR.JetAlgorithm.CA : JR.JetAlgorithm.Kt
        cs = call(JR.jet_reconstruct, parts; algorithm, R = Float64(R))
        found = call(JR.inclusive_jets, cs, JR.PseudoJet; ptmin = Float64(ptmin))
        out = [(px = call(JR.px, j), py = call(JR.py, j), pz = call(JR.pz, j), E = call(JR.energy, j), pt = call(JR.pt, j),
                rapidity = call(JR.rapidity, j), phi = call(JR.phi, j), m = call(JR.mass, j)) for j in found]
        return sort(out; by = j -> -j.pt)
    end
    x = hcat(Float64.(px), Float64.(py), Float64.(pz), Float64.(E))
    code = "fastjet\n[[j.px(), j.py(), j.pz(), j.E(), j.pt(), j.rap(), j.phi(), j.m()] for j in fastjet.sorted_by_pt(" *
           "fastjet.ClusterSequence([fastjet.PseudoJet(*map(float, r)) for r in x], fastjet.JetDefinition(fastjet.$(ALGORITHM[p]), " *
           "float(R.ravel()[0]))).inclusive_jets(float(ptmin.ravel()[0])))]"
    a = hub(code; x, R = [Float64(R)], ptmin = [Float64(ptmin)])
    a isa AbstractMatrix || return NamedTuple[]
    [(px = a[i, 1], py = a[i, 2], pz = a[i, 3], E = a[i, 4], pt = a[i, 5], rapidity = a[i, 6], phi = a[i, 7], m = a[i, 8])
     for i in 1:size(a, 1)]
end

# ---------------------------------------------------------------------------------------------------------------------
# Golem95: one-loop integrals, from the library the network builds for this side (its C interface, sphere_golem95.h)
# ---------------------------------------------------------------------------------------------------------------------

const GOLEM95 = Ref{Ptr{Cvoid}}(C_NULL)

"""The network's Golem95 library of this side: \$SPHERE_GOLEM95_LIB (what Sphere gives the processes it starts), else
bridge/snn/<side>/golem95, which the network builds once ('snn golem95 build')."""
function golem95_library()
    p = get(ENV, "SPHERE_GOLEM95_LIB", "")
    isfile(p) && return p
    d = joinpath(network_folder(), side(), "golem95")
    p = Sys.iswindows() ? joinpath(d, "bin", "sphere_golem95.dll") :
        joinpath(d, "lib", Sys.isapple() ? "libsphere_golem95.dylib" : "libsphere_golem95.so")
    isfile(p) || error("Golem95 is not built for $(side()) yet: 'snn golem95 build' builds it (once, a few minutes)")
    p
end

function golem95_symbol(name::Symbol)
    # Base.Libc.Libdl: in Base itself (the Libdl stdlib re-exports it), so nothing need be in Julia's environment
    GOLEM95[] == C_NULL && (GOLEM95[] = Base.Libc.Libdl.dlopen(golem95_library()))
    Base.Libc.Libdl.dlsym(GOLEM95[], name)
end

"""A one-loop integral of Golem95 by its LoopTools name ("aa0", "bb1", "cc00", "dd0012" ...), its arguments in
LoopTools' order (the invariants, then the squared masses), mu2 the square of the renormalization scale: the Laurent
series in epsilon as (pole2, pole1, finite, warnings), warnings what Golem95 warned of while computing it ("" when it
did not). A complex argument (a complex mass) takes Golem95's functions for complex masses. A name Golem95 would read
cut short, or a STOP of Golem95, is an error, not the end of Julia."""
function golem95(name::AbstractString, args::Number...; mu2::Real = 1.0)
    out = zeros(Float64, 6)
    if any(a -> a isa Complex, args)
        flat = Float64[]
        for a in args
            push!(flat, Float64(real(a)), Float64(imag(a)))
        end
        st = ccall(golem95_symbol(:sphere_golem95_integral_complex), Cint, (Cstring, Ptr{Float64}, Cint, Float64, Ptr{Float64}),
                   name, flat, length(args), Float64(mu2), out)
    else
        x = Float64[Float64(a) for a in args]
        st = ccall(golem95_symbol(:sphere_golem95_integral), Cint, (Cstring, Ptr{Float64}, Cint, Float64, Ptr{Float64}),
                   name, x, length(args), Float64(mu2), out)
    end
    st < 0 && error("Golem95: " * unsafe_string(ccall(golem95_symbol(:sphere_golem95_error), Cstring, ())))
    said = st == 1 ? unsafe_string(ccall(golem95_symbol(:sphere_golem95_warnings), Cstring, ())) : ""
    (pole2 = complex(out[1], out[2]), pole1 = complex(out[3], out[4]), finite = complex(out[5], out[6]), warnings = said)
end

# ---------------------------------------------------------------------------------------------------------------------
# The check: what ':snn check' asks of Julia
# ---------------------------------------------------------------------------------------------------------------------

"""The event every language of the check builds the same, bit for bit (only +, -, *, / and sqrt)."""
function reference_particles()
    out = NTuple{4,Float64}[]
    for k in 0:59
        a, i = k % 3, k ÷ 3
        if a == 0
            px, py, pz = 40.0 + (i % 5) * 1.5, 10.0 + (i % 4) * 0.75, 25.0 + (i % 6) * 2.0
        elseif a == 1
            px, py, pz = -35.0 - (i % 4) * 1.25, -12.0 - (i % 5) * 0.5, -30.0 + (i % 3) * 1.0
        else
            px, py, pz = (i % 7) * 0.5 - 1.5, (i % 5) * 0.4 - 0.8, (i % 9) * 0.7 - 2.8
        end
        push!(out, (px, py, pz, sqrt(px * px + py * py + pz * pz + 0.13957 * 0.13957)))
    end
    out
end

say(id, ok, detail) = (println("SNN ", id, " ", ok === nothing ? "skip" : ok ? "ok" : "FAIL", " ", detail); flush(stdout))

function attempt(f, id)
    try
        f()
    catch e
        say(id, false, sprint(showerror, e)[1:min(end, 280)])
    end
end

"""Julia's part of the check: its own neurons, and the others through the gateway, numbers held to FastJet's."""
function check()
    say("julia", true, "Julia $(VERSION) on $(side()), $(length(neurons())) neurons seen")
    ref = reference_particles()
    px, py, pz, E = getindex.(ref, 1), getindex.(ref, 2), getindex.(ref, 3), getindex.(ref, 4)
    native = nothing
    if jetreconstruction_installed()
        attempt("jetreconstruction") do
            native = jets(px, py, pz, E; R = 0.4, ptmin = 5.0, via = :jetreconstruction)
            say("jetreconstruction", true, "JetReconstruction.jl: $(length(ref)) particles -> $(length(native)) jets")
        end
    else
        say("jetreconstruction", nothing, "JetReconstruction.jl is not installed in this Julia")
    end
    attempt("mlink>fastjet") do
        theirs = jets(px, py, pz, E; R = 0.4, ptmin = 5.0, via = :fastjet)
        say("mlink>fastjet", true, "FastJet (in the gateway's Python) clustered Julia's particles: $(length(theirs)) jets")
        if native !== nothing
            same = length(native) == length(theirs) &&
                   all(isapprox(a.pt, b.pt; rtol = 1e-12) && isapprox(a.m, b.m; rtol = 1e-9, atol = 1e-9) for (a, b) in zip(native, theirs))
            say("jetreconstruction<>fastjet", same, same ? "the same $(length(native)) jets, pt to 1e-12" :
                                                    "JetReconstruction $(getfield.(native, :pt)) against FastJet $(getfield.(theirs, :pt))")
        end
    end
    attempt("mlink>root") do
        say("mlink>root", true, "ROOT $(hub("ROOT\nROOT.gROOT.GetVersion()")) answered Julia")
    end
    attempt("geant4") do
        m = material("G4_WATER")
        say("geant4", true, "G4_WATER through the gateway and Cling: $(round(m["density"]; digits = 4)) g/cm3, X0 $(round(m["X0"]; digits = 3)) cm")
    end
    attempt("pyhf") do
        r = pyhf([5.0, 10.0], [50.0, 60.0], [7.0, 8.0], [53.0, 65.0])["backends"]["numpy"]
        say("pyhf", true, "CLs $(round(r["cls_obs"]; digits = 6)) through the gateway")
    end
    attempt("golem95") do
        # held to closed forms: A0(m2) = m2/eps + m2 (1 - log(m2/mu2)), A00(m2) = m2^2/4 (1/eps + 3/2 - log(m2/mu2))
        # (read whole thanks to Sphere's fix 2), B0(p2; 0, 0) = 1/eps + 2 - log(-p2/mu2)
        a0 = golem95("aa0", 4.0; mu2 = 2.0)
        a00 = golem95("aa00", 4.0; mu2 = 2.0)
        b0 = golem95("bb0", -3.0, 0.0, 0.0)
        ok = abs(a0.pole1 - 4) < 1e-12 && abs(a0.finite - 4 * (1 - log(2.0))) < 1e-12 &&
             abs(a00.pole1 - 4) < 1e-12 && abs(a00.finite - 4 * (1.5 - log(2.0))) < 1e-12 &&
             abs(b0.pole1 - 1) < 1e-12 && abs(b0.finite - (2 - log(3.0))) < 1e-12
        refused = try golem95("dd000000", zeros(10)...); false catch; true end
        say("golem95", ok && refused, ok ? "Golem95 in Julia (ccall): A0, A00 and B0 to their closed forms to 1e-12" *
                                          (refused ? "; a rank Golem95 does not compute refused" : "; dd000000 NOT refused") :
                                          "A0 = $(a0), A00 = $(a00), B0 = $(b0)")
    end
    nothing
end

end # module
