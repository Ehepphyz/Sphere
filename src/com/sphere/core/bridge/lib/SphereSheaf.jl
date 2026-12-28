# SphereSheaf.jl -- Sheaf for Julia: arrays whose elements may be anything, lists of any length, records, texts.
#
#     include(joinpath(ENV["SPHERE_BRIDGE_LIB"], "SphereSheaf.jl"))   # Sphere sets it for what it starts; else its config/bridge/lib
#     import .SphereSheaf as sf                                       # Julia 1.6 on
#
#     ev = sf.open("events.root")                 # any file of events or columns; nothing is read yet
#     good = ev.muon[ev.muon.pt .> 20]            # one line of Julia is one question; the numbers wait
#     sum.(good.pt)                               # what f.(x) does to each list, one pass over all of them
#     sf.combinations(good, 2, where = (a, b) -> a.charge != b.charge)
#     for e in sf.here(good), m in e              # columns that are here, without a copy, as fast as loops by hand
#         total += m.pt
#     end
#     sf.array([[1.5, 2.5], Float64[]])           # vectors, NamedTuples, structs, tuples, missing, texts, dates; collect(x) back
#     sf.@run "sum(x * w, axis=1)"                # the language of ':sheaf' in Sphere, with the variables of Julia
#
# The arrays stay in Sphere.jar, in a Java process that starts when it is first needed and ends with Julia: a SheafArray is a
# name for one. What is wrong is said by the line that is wrong (a SheafError), the numbers wait until somebody looks at them,
# and a whole computation is then done in one pass by all processors. A dotted expression becomes one text, functions of Julia
# (where = (a, b) -> ..., sf.grad(f, x), f.(x)) are followed once with symbols, and compiled where the arrays are.
#
# Places count from 1, in brackets, where `end` is there in every dimension, x[:, end], and in all that functions take and give:
# getindex.(x, argmax.(x)) is the largest of each list. Dots line up the first dimensions, as in Julia. Only in the texts of
# sf.run places count from 0 and dense arrays line up their last dimensions, as everywhere in ':sheaf', and `axis` is that of the
# language: sf.sum(x, axis = 1) adds up each list, as sum.(x) and sum(x, dims = 2) do.
# sf.load and sf.save read and write arrays without any Java. The memory of the process is SPHERE_SHEAF_MEMORY (as 4g), its java
# SPHERE_SHEAF_JAVA. Every function of ':sheaf list' is there: ?sf.sum tells what it does. Plain Julia 1.x, no package.
#
# The first time a Julia includes this file the library is made ready for it, which takes a minute or two; from then on it is there
# at once. What is made ready stays in Sphere's folder, config/bridge/build/julia: nothing is written to Julia's own depot. Where
# there is no such folder, or none may be written, the library is read as it is, which takes a few seconds each time.
const SphereSheaf = let lib = @__DIR__, name = :SphereSheafCore
    ready = nothing
    if basename(dirname(dirname(lib))) == "config"
        paths, depots, depot = copy(LOAD_PATH), copy(DEPOT_PATH), joinpath(dirname(lib), "build", "julia")
        try
            mkpath(depot)
            pushfirst!(LOAD_PATH, lib)
            pushfirst!(DEPOT_PATH, depot)
            ready = Base.require(@__MODULE__, name)
        catch e
            e isa InterruptException && rethrow()
            @warn "Sheaf could not be kept ready in $depot: it is read as it is" exception = e
        finally
            copy!(LOAD_PATH, paths)
            copy!(DEPOT_PATH, depots)
        end
    end
    ready === nothing ? Base.include(@__MODULE__, joinpath(lib, "$name.jl")) : ready
end
