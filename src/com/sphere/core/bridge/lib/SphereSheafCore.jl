# SphereSheafCore.jl -- what SphereSheaf.jl loads: that file says how it is used, and keeps this one ready in Sphere's folder.
#
# Local are values of Julia as columns and columns as values. Impl is what asks the process of Sheaf: symbols that functions are
# followed with, dots, brackets, the functions of the catalog.

module SphereSheafCore

export SheafArray, SheafError

# What is here: values of Julia as columns and columns as values, and the files they travel in. Its loops are as fast as loops by hand.
module Local

import Dates, Statistics

# What Sheaf says when something cannot be done; `kind` is value, index, file, arithmetic or process.
struct SheafError <: Exception
    message::String
    kind::String
end
SheafError(message) = SheafError(message, "value")
Base.showerror(io::IO, e::SheafError) = print(io, "SheafError: ", e.message)

# ----------------------------------------------------------------------------------------------------------------------
# JSON, as much of it as questions and answers need
# ----------------------------------------------------------------------------------------------------------------------

function quoted(s::String)
    out = UInt8[0x22]
    for i in 1:sizeof(s)
        b = codeunit(s, i)
        if b == 0x22 || b == 0x5c
            push!(out, 0x5c)
            push!(out, b)
        elseif b < 0x20
            for c in "\\u00"
                push!(out, c % UInt8)
            end
            push!(out, 0x30 + (b >> 4))
            push!(out, (b & 0x0f) < 0x0a ? 0x30 + (b & 0x0f) : 0x57 + (b & 0x0f))
        else
            push!(out, b)
        end
    end
    push!(out, 0x22)
    String(out)
end
quoted(s::AbstractString) = quoted(String(s))

# An object: its keys keep their order.
struct Said
    all::Vector{Pair{String,Any}}
end
function Base.get(d::Said, k::String, other)
    for p in d.all
        p.first == k && return p.second
    end
    other
end
Base.getindex(d::Said, k::String) = (v = get(d, k, d); v === d ? throw(SheafError("nothing is said of $k", "process")) : v)
Base.haskey(d::Said, k::String) = get(d, k, d) !== d

mutable struct Reading
    const s::String
    at::Int
end
now(r::Reading) = r.at <= sizeof(r.s) ? codeunit(r.s, r.at) : throw(SheafError("an answer that ends too early", "process"))
function blank(r::Reading)
    while r.at <= sizeof(r.s) && codeunit(r.s, r.at) <= 0x20
        r.at += 1
    end
end
between(s::String, a::Int, b::Int) = GC.@preserve s unsafe_string(pointer(s) + a - 1, b - a)

function parsed(s::String)
    r = Reading(s, 1)
    v = parsed(r)
    blank(r)
    r.at > sizeof(s) || throw(SheafError("an answer that is no JSON: " * first(s, 200), "process"))
    v
end
function parsed(r::Reading)
    blank(r)
    c = now(r)
    if c == UInt8('"')
        return text(r)
    elseif c == UInt8('{') || c == UInt8('[')
        pairs, list = Pair{String,Any}[], Any[]
        r.at += 1
        while true
            blank(r)
            d = now(r)
            if d == UInt8('}') || d == UInt8(']')
                r.at += 1
                return c == UInt8('{') ? Said(pairs) : list
            elseif d == UInt8(',')
                r.at += 1
            elseif c == UInt8('[')
                push!(list, parsed(r))
            else
                k = text(r)
                blank(r)
                r.at += 1
                push!(pairs, Pair{String,Any}(k, parsed(r)))
            end
        end
    end
    from = r.at
    while r.at <= sizeof(r.s) && !(codeunit(r.s, r.at) in (0x2c, 0x5d, 0x7d, 0x20, 0x0a, 0x0d))
        r.at += 1
    end
    w = between(r.s, from, r.at)
    w == "true" && return true
    w == "false" && return false
    w == "null" && return nothing
    w == "NaN" && return NaN
    w == "Infinity" && return Inf
    w == "-Infinity" && return -Inf
    i = tryparse(Int64, w)
    i === nothing || return i
    u = occursin('.', w) ? nothing : tryparse(UInt64, w)
    u === nothing ? parse(Float64, w) : u
end

function text(r::Reading)
    r.at += 1
    from = r.at
    while (c = now(r)) != UInt8('"') && c != UInt8('\\')
        r.at += 1
    end
    if c == UInt8('"')
        r.at += 1
        return between(r.s, from, r.at - 1)
    end
    out = Vector{UInt8}(between(r.s, from, r.at))
    while (c = now(r)) != UInt8('"')
        r.at += 1
        if c != UInt8('\\')
            push!(out, c)
            continue
        end
        e = now(r)
        r.at += 1
        if e == UInt8('u')
            u = hex(r)
            if 0xd800 <= u < 0xdc00 && now(r) == UInt8('\\')
                r.at += 2
                u = 0x10000 + ((u - 0xd800) << 10) + (hex(r) - 0xdc00)
            end
            append!(out, Vector{UInt8}(string(Char(u))))
        else
            push!(out, e == UInt8('n') ? 0x0a : e == UInt8('t') ? 0x09 : e == UInt8('r') ? 0x0d : e == UInt8('b') ? 0x08 : e == UInt8('f') ? 0x0c : e)
        end
    end
    r.at += 1
    String(out)
end
function hex(r::Reading)
    u = 0
    for _ in 1:4
        c = now(r)
        u = 16u + (c <= UInt8('9') ? c - 0x30 : (c | 0x20) - 0x57)
        r.at += 1
    end
    u
end

# ----------------------------------------------------------------------------------------------------------------------
# Columns that are here: vectors of anything, made of a few flat ones
# ----------------------------------------------------------------------------------------------------------------------

const Flat = Union{Bool,Int8,UInt8,Int16,UInt16,Int32,UInt32,Int64,UInt64,Float16,Float32,Float64,ComplexF32,ComplexF64}
const Words = Union{AbstractString,Symbol,AbstractChar}

# A vector whose elements are seen in columns: they are made when they are looked at, and hold nothing of their own.
abstract type Columns{T} <: AbstractVector{T} end
Base.size(v::Columns) = (getfield(v, :n),)
Base.IndexStyle(::Type{<:Columns}) = IndexLinear()

# Elements a + 1 to b of a column, without a copy.
@inline part(v::AbstractVector, a::Int, b::Int) = view(v, a+1:b)
function Base.getindex(v::Columns, r::AbstractUnitRange{<:Integer})
    @boundscheck checkbounds(v, r)
    a = isempty(r) ? 0 : Int(first(r)) - 1
    part(v, a, a + length(r))
end
kind(::Type{V}) where {V<:AbstractVector} = SubArray{eltype(V),1,V,Tuple{UnitRange{Int}},true}
kind(::Type{V}) where {V<:Columns} = V

struct Lists{T,C} <: Columns{T}
    ends::Vector{Int32}
    content::C
    from::Int
    n::Int
end
struct Fixed{T,C} <: Columns{T}         # lists that have all one length
    size::Int
    content::C
    from::Int
    n::Int
end
struct Maybe{T,C} <: Columns{T}         # elements that may be missing
    index::Vector{Int32}
    content::C
    from::Int
    n::Int
end
Lists(ends::Vector{Int32}, content::C) where {C} = Lists{kind(C),C}(ends, content, 0, length(ends) - 1)
Fixed(size::Int, content::C, n::Int) where {C} = Fixed{kind(C),C}(size, content, 0, n)
Maybe(index::Vector{Int32}, content::C) where {C} = Maybe{Union{Missing,eltype(C)},C}(index, content, 0, length(index))

# These three are made alike: what says where elements are, the elements, and which part is meant. A point asks for the same field of
# all records that they have in them, `h.muon.pt`; what they are made of is asked by a function.
const Around = Union{Lists,Fixed,Maybe}
@inline made_of(v::Around) = (getfield(v, 1), getfield(v, 2), getfield(v, 3), getfield(v, 4))
@inline part(v::V, a::Int, b::Int) where {V<:Around} = ((where, content, from, _) = made_of(v); V(where, content, from + a, b - a))

@inline function Base.getindex(v::Lists, i::Int)
    @boundscheck checkbounds(v, i)
    ends, content, from = made_of(v)
    @inbounds part(content, Int(ends[from+i]), Int(ends[from+i+1]))
end
@inline function Base.getindex(v::Fixed, i::Int)
    @boundscheck checkbounds(v, i)
    size, content, from = made_of(v)
    part(content, (from + i - 1) * size, (from + i) * size)
end
@inline function Base.getindex(v::Maybe, i::Int)
    @boundscheck checkbounds(v, i)
    index, content, from = made_of(v)
    k = @inbounds index[from+i]
    k < 0 ? missing : @inbounds content[k+1]
end

# Elements of a small set, held once each.
struct Coded{T,C} <: Columns{T}
    index::Vector{Int32}
    content::C
    from::Int
    n::Int
end
Coded(index::Vector{Int32}, content::C) where {C} = Coded{eltype(C),C}(index, content, 0, length(index))
@inline function Base.getindex(v::Coded, i::Int)
    @boundscheck checkbounds(v, i)
    @inbounds v.content[v.index[v.from+i]+1]
end
@inline part(v::Coded{T,C}, a::Int, b::Int) where {T,C} = Coded{T,C}(v.index, v.content, v.from + a, b - a)

# Texts, or strings of bytes, which are what b"..." is.
const Raws = Base.CodeUnits{UInt8,String}
struct Texts{T} <: Columns{T}
    ends::Vector{Int32}
    bytes::Vector{UInt8}
    from::Int
    n::Int
end
Texts{T}(ends::Vector{Int32}, bytes::Vector{UInt8}) where {T} = Texts{T}(ends, bytes, 0, length(ends) - 1)
@inline function Base.getindex(v::Texts{T}, i::Int) where {T}
    @boundscheck checkbounds(v, i)
    a, b = v.ends[v.from+i], v.ends[v.from+i+1]
    s = GC.@preserve(v, unsafe_string(pointer(v.bytes) + a, b - a))
    T === String ? s : codeunits(s)
end
@inline part(v::Texts{T}, a::Int, b::Int) where {T} = Texts{T}(v.ends, v.bytes, v.from + a, b - a)

# One of several types for each element.
struct Kinds{T,C<:Tuple} <: Columns{T}
    tags::Vector{Int8}
    index::Vector{Int32}
    contents::C
    from::Int
    n::Int
end
Kinds(tags, index, contents::C) where {C} = Kinds{Union{map(eltype, fieldtypes(C))...},C}(tags, index, contents, 0, length(tags))
function Base.getindex(v::Kinds, i::Int)
    @boundscheck checkbounds(v, i)
    v.contents[v.tags[v.from+i]+1][v.index[v.from+i]+1]
end
part(v::Kinds{T,C}, a::Int, b::Int) where {T,C} = Kinds{T,C}(v.tags, v.index, v.contents, v.from + a, b - a)

# Counts of a unit of time as dates or durations; what Julia's dates have no digits for is cut, `counts(v)` has all.
struct Times{T} <: Columns{T}
    counts::Vector{Int64}
    unit::String
    from::Int
    n::Int
end
const NOWHERE = typemin(Int64)
for (u, P) in (("Y", :Year), ("M", :Month), ("W", :Week), ("D", :Day), ("h", :Hour), ("m", :Minute), ("s", :Second), ("ms", :Millisecond),
        ("us", :Microsecond), ("ns", :Nanosecond))
    @eval period(::Val{Symbol($u)}) = Dates.$P
    @eval unit(::Type{Dates.$P}) = $u
end
period(::Val{u}) where {u} = throw(SheafError("Julia has no unit of time $u"))
function Times(counts::Vector{Int64}, primitive::String)
    m = match(r"^(datetime|timedelta)64(?:\[(\d*)([A-Za-z]+)\])?$", primitive)
    unit = something(m[3], "s")
    many = isnothing(m[2]) || isempty(m[2]) ? 1 : parse(Int, m[2])
    many == 1 || (counts = [c == NOWHERE ? c : c * many for c in counts])
    P = period(Val(Symbol(unit)))
    T = m[1] == "timedelta" ? P : unit in ("Y", "M", "W", "D") ? Dates.Date : Dates.DateTime
    Times{Union{Missing,T}}(counts, unit, 0, length(counts))
end
function Base.getindex(v::Times{Union{Missing,T}}, i::Int) where {T}
    @boundscheck checkbounds(v, i)
    c = v.counts[v.from+i]
    c == NOWHERE && return missing
    u = v.unit
    T <: Dates.Period && return T(c)
    T === Dates.Date && return u == "Y" ? T(1970 + c) : u == "M" ? T(1970 + fld(c, 12), mod(c, 12) + 1) : T(1970) + Dates.Day(u == "W" ? 7c : c)
    Dates.DateTime(1970) + Dates.Millisecond(u == "h" ? 3600000c : u == "m" ? 60000c : u == "s" ? 1000c : u == "ms" ? c : fld(c, u == "us" ? 1000 : 1000000))
end
part(v::Times{T}, a::Int, b::Int) where {T} = Times{T}(v.counts, v.unit, v.from + a, b - a)
"""The counts behind dates and durations, all of their digits."""
counts(v::Times) = v.counts[v.from+1:v.from+v.n]

# Records: `r.pt` is the column of a field, `r[i]` a record.
struct Rows{T,C<:NamedTuple} <: Columns{T}
    cols::C
    from::Int
    n::Int
end
# A record in columns: its fields are found where they are.
struct Row{name,C<:NamedTuple}
    cols::C
    at::Int
end
Rows{name}(cols::C, n::Int) where {name,C<:NamedTuple} = Rows{Row{name,C},C}(cols, 0, n)
@inline function Base.getindex(v::Rows{T}, i::Int) where {T}
    @boundscheck checkbounds(v, i)
    T(getfield(v, :cols), getfield(v, :from) + i)
end
@inline part(v::Rows{T,C}, a::Int, b::Int) where {T,C} = Rows{T,C}(getfield(v, :cols), getfield(v, :from) + a, b - a)
@inline function Base.getproperty(v::Rows, s::Symbol)
    f = getfield(v, :from)
    part(field(getfield(v, :cols), s), f, f + getfield(v, :n))
end
Base.propertynames(v::Rows) = keys(getfield(v, :cols))
Base.getindex(v::Rows, s::Union{Symbol,AbstractString}) = getproperty(v, Symbol(s))
@inline field(cols::NamedTuple, s::Symbol) = haskey(cols, s) ? getfield(cols, s) : throw(SheafError("no field '$s': there are $(join(keys(cols), ", "))", "field"))

Base.getproperty(v::Around, s::Symbol) = ((where, content, from, n) = made_of(v); around(v, where, column_of(content, s), from, n))
Base.getindex(v::Around, s::Union{Symbol,AbstractString}) = getproperty(v, Symbol(s))
Base.propertynames(v::Around) = (c = made_of(v)[2]; c isa Union{Around,Rows} ? propertynames(c) : ())
column_of(c::Around, s) = getproperty(c, s)
column_of(c::Rows, s) = whole(getproperty(c, s))
column_of(c, s) = throw(SheafError("no field '$s': these are no records", "field"))
around(::Lists, where, c::C, from, n) where {C} = Lists{kind(C),C}(where, c, from, n)
around(::Fixed, where, c::C, from, n) where {C} = Fixed{kind(C),C}(where, c, from, n)
around(::Maybe, where, c::C, from, n) where {C} = Maybe{Union{Missing,eltype(C)},C}(where, c, from, n)

@inline Base.getproperty(r::Row, s::Symbol) = @inbounds field(getfield(r, :cols), s)[getfield(r, :at)]
Base.propertynames(r::Row) = keys(getfield(r, :cols))
Base.getindex(r::Row, s::Union{Symbol,AbstractString}) = getproperty(r, Symbol(s))
Base.getindex(r::Row, i::Integer) = getfield(r, :cols)[i][getfield(r, :at)]
Base.keys(r::Row) = keys(getfield(r, :cols))
Base.values(r::Row) = map(c -> c[getfield(r, :at)], values(getfield(r, :cols)))
Base.pairs(r::Row) = pairs(NamedTuple(r))
Base.haskey(r::Row, s::Symbol) = haskey(getfield(r, :cols), s)
Base.length(r::Row) = length(getfield(r, :cols))
Base.iterate(r::Row, i = 1) = i > length(r) ? nothing : (r[i], i + 1)
Base.NamedTuple(r::Row) = map(c -> c[getfield(r, :at)], getfield(r, :cols))
Base.:(==)(a::Row, b::Row) = NamedTuple(a) == NamedTuple(b)
Base.:(==)(a::Row, b::NamedTuple) = NamedTuple(a) == b
Base.:(==)(a::NamedTuple, b::Row) = a == NamedTuple(b)
Base.isequal(a::Row, b::Row) = isequal(NamedTuple(a), NamedTuple(b))
Base.hash(r::Row, h::UInt) = hash(NamedTuple(r), h)

struct Tuples{T,C<:Tuple} <: Columns{T}
    cols::C
    from::Int
    n::Int
end
Tuples(cols::C, n::Int) where {C<:Tuple} = Tuples{Tuple{map(eltype, fieldtypes(C))...},C}(cols, 0, n)
@inline function Base.getindex(v::Tuples, i::Int)
    @boundscheck checkbounds(v, i)
    map(c -> @inbounds(c[v.from+i]), v.cols)
end
@inline part(v::Tuples{T,C}, a::Int, b::Int) where {T,C} = Tuples{T,C}(v.cols, v.from + a, b - a)

struct Empty <: Columns{Union{}}
    n::Int
end
Base.getindex(v::Empty, i::Int) = throw(BoundsError(v, i))
part(v::Empty, a::Int, b::Int) = Empty(b - a)

# Ordinary values of Julia: vectors of vectors, named tuples, texts.
plain(v) = v
plain(v::AbstractVector) = [plain(e) for e in v]
plain(v::Union{SubArray{<:Number},Vector{<:Number}}) = Vector(v)
plain(v::Base.CodeUnits) = v
plain(v::Empty) = Any[]
plain(r::Row) = map(plain, NamedTuple(r))
plain(t::Tuple) = map(plain, t)

# What makes one of many does so with all numbers inside, and passes over what is missing, as it does where the arrays are.
inside(v::AbstractVector) = v
inside(v::Union{Lists,Fixed}) = inside(content_of(v))
inside(v::Maybe) = inside(nonmissingtype(eltype(v))[e for e in v if e !== missing])
inside(v::Vector{<:AbstractVector}) = reduce(vcat, v, init = eltype(eltype(v))[])
for f in (:sum, :prod, :maximum, :minimum, :extrema, :any, :all, :count)
    @eval Base.$f(v::Around; init...) = $f(inside(v); init...)
end
for f in (:mean, :median, :std, :var)
    @eval Statistics.$f(v::Around; more...) = Statistics.$f(inside(v); more...)
end

places_of(v::Lists) = ((ends, _, from, n) = made_of(v); from == 0 && n == length(ends) - 1 ? ends : ends[from+1:from+n+1])
places_of(v::Maybe) = ((index, _, from, n) = made_of(v); from == 0 && n == length(index) ? index : index[from+1:from+n])
content_of(v::Lists) = ((ends, content, from, n) = made_of(v); part(content, Int(ends[from+1]), Int(ends[from+n+1])))
content_of(v::Fixed) = ((size, content, from, n) = made_of(v); part(content, from * size, (from + n) * size))
# a view of everything is the vector itself
whole(v) = v
whole(v::SubArray{T,1,Vector{T}}) where {T} = length(v) == length(parent(v)) ? parent(v) : Vector(v)
started_at_zero(ends) = ends[1] == 0 ? ends : Int32[e - ends[1] for e in ends]

# How many elements places speak of, all of them or those of one kind.
most(index) = Int(maximum(index, init = Int32(-1))) + 1
function most(index, tags, k)
    m = -1
    for i in eachindex(index)
        tags[i] == k && index[i] > m && (m = Int(index[i]))
    end
    m + 1
end

"""The numbers of lists that have all the same length, as an array of as many dimensions."""
dense(v::AbstractVector) = Vector(v)
function dense(v::Fixed)
    size_, _, _, m = made_of(v)
    c = dense(content_of(v))
    # Julia counts along the first dimension first, the columns along the last
    shape = (m, size_, Base.tail(size(c))...)
    n = length(shape)
    flat = ndims(c) == 1 ? c : permutedims(c, ndims(c):-1:1)
    permutedims(reshape(flat, reverse(shape)), n:-1:1)
end

"""The columns of records, or of records in a list, as a named tuple of vectors: a table for DataFrames and others."""
columns(v::Rows) = map(c -> part(c, getfield(v, :from), getfield(v, :from) + getfield(v, :n)), getfield(v, :cols))
columns(v::Lists) = (ends = places_of(v), content = made_of(v)[2])
columns(v::Fixed) = (size = made_of(v)[1], content = content_of(v))
columns(v::Maybe) = (index = places_of(v), content = made_of(v)[2])
columns(v::AbstractVector) = v

# ----------------------------------------------------------------------------------------------------------------------
# How columns look
# ----------------------------------------------------------------------------------------------------------------------

const NAMES = ["bool", "int8", "uint8", "int16", "uint16", "int32", "uint32", "int64", "uint64", "float16", "float32", "float64", "complex64", "complex128"]
const TYPES = Any[Bool, Int8, UInt8, Int16, UInt16, Int32, UInt32, Int64, UInt64, Float16, Float32, Float64, ComplexF32, ComplexF64]
function place_of(v, all)
    for i in 1:length(all)
        all[i] == v && return i
    end
    nothing
end
primitive(T) = NAMES[place_of(T, TYPES)]
number(name) = (k = place_of(name, NAMES); k === nothing ? nothing : TYPES[k])

# The type of what is in a column, as Sheaf writes it.
function type_text(@nospecialize(v))
    v isa Lists && return "var * " * type_text(getfield(v, 2))
    v isa Fixed && return string(getfield(v, 1)) * " * " * type_text(getfield(v, 2))
    if v isa Maybe
        c = getfield(v, 2)
        return c isa Union{Lists,Fixed} ? "option[" * type_text(c) * "]" : "?" * type_text(c)
    end
    v isa Coded && return "categorical[type=" * type_text(v.content) * "]"
    v isa Texts && return eltype(v) === String ? "string" : "bytes"
    v isa Kinds && return "union[" * join(String[type_text(c) for c in v.contents], ", ") * "]"
    v isa Tuples && return "(" * join(String[type_text(c) for c in v.cols], ", ") * ")"
    v isa Times && return (nonmissingtype(eltype(v)) <: Dates.Period ? "timedelta64[" : "datetime64[") * v.unit * "]"
    if v isa Rows
        cols, name = getfield(v, :cols), record_of(v)
        all = String[]
        for k in keys(cols)
            word = String(k)
            push!(all, (occursin(r"^[A-Za-z_]\w*$", word) ? word : quoted(word)) * ": " * type_text(cols[k]))
        end
        return name == "" ? "{" * join(all, ", ") * "}" : name * "[" * join(all, ", ") * "]"
    end
    eltype(v) <: Flat && eltype(v) !== Union{} ? primitive(eltype(v)) : "unknown"
end
record_of(@nospecialize(v)) = String((v isa Row ? typeof(v) : eltype(v)).parameters[1])

# Element i + 1 of a column, written as Julia writes such a value, by the structure of the column: nothing is compiled for each type
# there is, so that the first look at new data is quick. What goes beyond a place in the text is left out.
function told(io::IOBuffer, @nospecialize(v), i::Int, room::Int)
    if v isa Union{Lists,Fixed}
        where, from = getfield(v, 1), getfield(v, 3)
        a, b = where isa Int ? ((from + i) * where, (from + i + 1) * where) : (Int(where[from+i+1]), Int(where[from+i+2]))
        told_all(io, getfield(v, 2), a, b, room)
    elseif v isa Maybe
        k = getfield(v, 1)[getfield(v, 3)+i+1]
        k < 0 ? print(io, "missing") : told(io, getfield(v, 2), Int(k), room)
    elseif v isa Coded
        told(io, v.content, Int(v.index[v.from+i+1]), room)
    elseif v isa Kinds
        told(io, v.contents[v.tags[v.from+i+1]+1], Int(v.index[v.from+i+1]), room)
    elseif v isa Rows
        told_row(io, getfield(v, :cols), record_of(v), getfield(v, :from) + i, room)
    elseif v isa Tuples
        told_row(io, v.cols, "", v.from + i, room)
    else
        e = v[i+1]
        e isa Flat ? show(IOContext(io, :compact => true), e) : show(io, e)
    end
    nothing
end
function told_all(io::IOBuffer, @nospecialize(v), a::Int, b::Int, room::Int)
    print(io, "[")
    for i in a:b-1
        i > a && print(io, ", ")
        if position(io) > room
            print(io, "…")
            break
        end
        told(io, v, i, room)
    end
    print(io, "]")
end
function told_row(io::IOBuffer, @nospecialize(cols), name::String, i::Int, room::Int)
    print(io, name, "(")
    names = cols isa Tuple ? nothing : keys(cols)
    for k in 1:length(cols)
        k > 1 && print(io, ", ")
        if position(io) > room
            print(io, "…")
            break
        end
        names === nothing || print(io, Base.isidentifier(names[k]) ? String(names[k]) : "var" * quoted(String(names[k])), " = ")
        told(io, cols[k], i, room)
    end
    print(io, length(cols) == 1 ? ",)" : ")")
end
function Base.show(io::IO, @nospecialize(r::Row))
    b = IOBuffer()
    told_row(b, getfield(r, :cols), record_of(r), getfield(r, :at) - 1, get(io, :limit, false) ? 2 * displaysize(io)[2] : typemax(Int))
    print(io, String(take!(b)))
end
function Base.show(io::IO, @nospecialize(v::Columns))
    b = IOBuffer()
    told_all(b, v, 0, length(v), get(io, :limit, false) ? 2 * displaysize(io)[2] : typemax(Int))
    print(io, String(take!(b)))
end
function Base.show(io::IO, ::MIME"text/plain", @nospecialize(v::Columns))
    high, wide = displaysize(io)
    n, few = length(v), get(io, :limit, false)
    type = type_text(v)
    print(io, n, " * ", few && length(type) > 3wide ? first(type, 3wide) * "…" : type, " in columns here")
    lines = few ? clamp(high - 6, 4, 60) : n
    for i in 0:n-1
        if n > lines && lines ÷ 2 + lines % 2 <= i < n - lines ÷ 2
            i == lines ÷ 2 + lines % 2 && print(io, "\n ⋮")
            continue
        end
        b = IOBuffer()
        told(b, v, i, few ? wide - 8 : typemax(Int))
        text = String(take!(b))
        print(io, "\n ", few && length(text) >= wide ? first(text, wide - 2) * "…" : text)
    end
end

# ----------------------------------------------------------------------------------------------------------------------
# Columns that grow
# ----------------------------------------------------------------------------------------------------------------------

"""
    sf.builder(Vector{@NamedTuple{pt::Float64, charge::Int32}})

Columns that grow, of elements of a type: `push!(b, value)` adds one; `b.content` has the elements of lists, to which they are
added before `close!(b)` ends a list; `b.pt` is the column of a field. `sf.array(b)` makes an array of them.
"""
builder(::Type{T}) where {T} = growing(T)

abstract type Growing end
struct GrowingLists{C} <: Growing
    ends::Vector{Int32}
    content::C
end
struct GrowingRows{name,C<:NamedTuple} <: Growing
    cols::C
end
struct GrowingMaybe{C} <: Growing
    index::Vector{Int32}
    content::C
end
struct GrowingTexts{T} <: Growing
    ends::Vector{Int32}
    bytes::Vector{UInt8}
end
growing(::Type{T}) where {T<:Flat} = T[]
growing(::Type{<:AbstractString}) = GrowingTexts{String}(Int32[0], UInt8[])
growing(::Type{<:Base.CodeUnits}) = GrowingTexts{Raws}(Int32[0], UInt8[])
growing(::Type{<:AbstractVector{T}}) where {T} = GrowingLists(Int32[0], growing(T))
growing(::Type{NamedTuple{names,T}}) where {names,T} = GrowingRows(Symbol(""), NamedTuple{names}(map(growing, fieldtypes(T))))
GrowingRows(name::Symbol, cols::C) where {C} = GrowingRows{name,C}(cols)
function growing(::Type{T}) where {T}
    T >: Missing && return GrowingMaybe(Int32[], growing(nonmissingtype(T)))
    isconcretetype(T) && isstructtype(T) && fieldcount(T) > 0 || throw(SheafError("no columns grow of $T"))
    GrowingRows(nameof(T), NamedTuple{fieldnames(T)}(map(growing, fieldtypes(T))))
end
Base.getproperty(b::GrowingRows, s::Symbol) = getfield(getfield(b, :cols), s)
Base.propertynames(b::GrowingRows) = keys(getfield(b, :cols))
Base.length(b::GrowingLists) = length(b.ends) - 1
Base.length(b::GrowingTexts) = length(b.ends) - 1
Base.length(b::GrowingMaybe) = length(b.index)
Base.length(b::GrowingRows) = length(first(getfield(b, :cols)))
Base.push!(b::GrowingLists, v) = (foreach(e -> push!(b.content, e), v); close!(b))
Base.push!(b::GrowingLists{Vector{T}}, v::AbstractVector) where {T} = (append!(b.content, v); close!(b))
Base.push!(b::GrowingTexts, s) = (append!(b.bytes, s isa AbstractVector{UInt8} ? s : codeunits(string(s))); push!(b.ends, length(b.bytes)); b)
Base.push!(b::GrowingMaybe, v) = (v === missing || v === nothing ? push!(b.index, -1) : (push!(b.index, length(b.content)); push!(b.content, v)); b)
@inline Base.push!(b::GrowingRows, v) = (map((c, x) -> push!(c, x), values(getfield(b, :cols)), ordered(v, propertynames(b))); b)
@inline ordered(v, names::NTuple{N,Symbol}) where {N} = ntuple(k -> getproperty(v, names[k]), Val(N))
"""Ends a list whose elements were added to `b.content`."""
close!(b::GrowingLists) = (push!(b.ends, length(b.content)); b)
grown(b::Vector) = b
grown(b::GrowingLists) = Lists(b.ends, grown(b.content))
grown(b::GrowingRows{name}) where {name} = Rows{name}(map(grown, getfield(b, :cols)), length(b))
grown(b::GrowingMaybe) = Maybe(b.index, grown(b.content))
grown(b::GrowingTexts{T}) where {T} = Texts{T}(b.ends, b.bytes)

# ----------------------------------------------------------------------------------------------------------------------
# Values of Julia as columns
# ----------------------------------------------------------------------------------------------------------------------

many(v) = v isa AbstractArray || v isa AbstractSet || v isa Growing
rows(v::AbstractVector) = v
rows(v::AbstractSet) = collect(v)
rows(v::AbstractArray{T,0}) where {T} = [v[]]
rows(v::AbstractArray) = matrix(v)
rows(b::Growing) = grown(b)
# An array of several dimensions as lists of one length.
function matrix(m::AbstractArray{T,N}) where {T,N}
    c = vec(permutedims(m, N:-1:1))
    v = c
    for d in N:-1:2
        v = Fixed(size(m, d), v isa Fixed ? v : Vector(v), prod(size(m)[1:d-1]))
    end
    v
end

# What a vector is made of: a word for it, then flat vectors, and what other vectors are made of, or these. All that goes through
# elements is here, one loop for each sort of vector there is.
function parts(v::AbstractVector{T}) where {T}
    if T === Union{}
        return (:empty,)
    elseif T >: Missing || T === Nothing
        return T === Any ? apart(v) : maybe(v, T === Nothing ? Union{} : nonmissingtype(T))
    elseif T <: Words
        return texts(v isa AbstractVector{<:AbstractString} ? v : [string(e) for e in v], false)
    elseif T <: Base.CodeUnits
        return texts(v, true)
    elseif T <: AbstractVector
        return lists(v)
    elseif T <: Union{AbstractArray,AbstractSet,Growing}
        return lists([rows(e) for e in v])
    elseif !isconcretetype(T) || T <: AbstractDict
        return apart(v)
    elseif T <: Flat
        return (:numbers, v isa Vector ? v : Vector{T}(v))
    elseif T <: Enum
        return (:numbers, [Integer(e) for e in v])
    elseif T <: Integer
        return (:numbers, Int64[typemin(Int64) <= e <= typemax(Int64) ? Int64(e) : throw(SheafError("$e does not fit in 64 bits")) for e in v])
    elseif T <: Real
        return (:numbers, Vector{Float64}(v))
    elseif T <: Complex
        return (:numbers, Vector{ComplexF64}(v))
    elseif T <: Dates.Date
        return (:moments, Int64[Dates.value(e - Dates.Date(1970)) for e in v], "datetime", "D")
    elseif T <: Dates.DateTime
        return (:moments, Int64[Dates.value(e - Dates.DateTime(1970)) for e in v], "datetime", "ms")
    elseif T <: Dates.Period
        return (:moments, Int64[Dates.value(e) for e in v], "timedelta", unit(T))
    elseif T <: Pair
        return (:record, (:key, :value), Any[picked(v, 1), picked(v, 2)], "")
    elseif T <: Row
        return (:record, fieldnames(T.parameters[2]), Any[narrowed(Any[e[k] for e in v]) for k in 1:fieldcount(T.parameters[2])], String(T.parameters[1]))
    elseif T <: Union{Tuple,NamedTuple} || isstructtype(T) && fieldcount(T) > 0 && !(T <: Union{Function,Type,Ptr})
        # a structure of yours is a record of its name
        return (:record, T <: Tuple ? nothing : fieldnames(T), Any[picked(v, k) for k in 1:fieldcount(T)], T <: Union{Tuple,NamedTuple} ? "" : String(nameof(T)))
    end
    throw(SheafError("Sheaf has no elements like $(repr(first(v))), a $T"))
end

# A field of each element, whose type is known where the loop is.
function picked(v::AbstractVector{T}, k::Int) where {T}
    F = fieldtype(T, k)
    out = Vector{F}(undef, length(v))
    picked!(out, v, length(v) > 100000 ? Val(k) : k)
    isconcretetype(F) || F isa Union || F <: AbstractArray ? out : narrowed(out)
end
at_(::Val{k}) where {k} = k
at_(k::Int) = k
@noinline function picked!(out, v, k)
    j = 0
    for e in v
        out[j+=1] = getfield(e, at_(k))
    end
end

function ended(size, v)
    ends = Vector{Int32}(undef, length(v) + 1)
    ends[1] = 0
    at, i = 0, 1
    for e in v
        at += size(e)
        at <= typemax(Int32) || throw(SheafError("more elements than the 2^31 - 1 that an array has places for"))
        ends[i+=1] = at
    end
    ends
end

function texts(v, raw)
    ends = ended(sizeof, v)
    bytes = Vector{UInt8}(undef, ends[end])
    i = 0
    for s in v
        copyto!(bytes, ends[i+=1] + 1, raw ? s : codeunits(s), 1, sizeof(s))
    end
    (:texts, ends, bytes, raw)
end

function lists(v)
    V = eltype(v)
    T = isconcretetype(V) ? eltype(V) : mapreduce(eltype, (a, b) -> a === b ? a : Union{a,b}, v, init = Union{})
    ends = ended(length, v)
    (:lists, ends, T === Union{} ? (:empty,) : after(Vector{T}(undef, ends[end]), v))
end
@noinline function after(all, v)
    at = 1
    for e in v
        copyto!(all, at, e, firstindex(e), length(e))
        at += length(e)
    end
    all
end

function maybe(v, ::Type{U}) where {U}
    index, some = Vector{Int32}(undef, length(v)), U[]
    i = 0
    for e in v
        if e === missing || e === nothing
            index[i+=1] = -1
        else
            index[i+=1] = length(some)
            push!(some, e)
        end
    end
    (:maybe, index, some)
end

# columns that are here already
parts(v::Lists) = (:lists, started_at_zero(places_of(v)), whole(content_of(v)))
parts(v::Fixed) = (:fixed, made_of(v)[1], whole(content_of(v)))
parts(@nospecialize(v::Maybe)) = (:maybe, near(places_of(v), getfield(v, 2))...)
parts(@nospecialize(v::Coded)) = (:coded, v.index[v.from+1:v.from+v.n], v.content)
parts(@nospecialize(v::Rows)) = (:record, keys(getfield(v, :cols)), cut(getfield(v, :cols), getfield(v, :from), getfield(v, :n)), record_of(v))
parts(@nospecialize(v::Tuples)) = (:record, nothing, cut(v.cols, v.from, v.n), "")
parts(v::Empty) = (:empty,)
function cut(@nospecialize(cols), from::Int, n::Int)
    all = Any[]
    for c in cols
        push!(all, from == 0 && length(c) == n ? c : whole(part(c, from, from + n)))
    end
    all
end
function parts(@nospecialize(v::Kinds))
    tags, index, all = v.tags[v.from+1:v.from+v.n], v.index[v.from+1:v.from+v.n], Any[]
    for k in 1:length(v.contents)
        mine = findall(==(Int8(k - 1)), tags)
        places, c = near(index[mine], v.contents[k])
        index[mine] = places
        push!(all, c)
    end
    (:kinds, tags, index, all)
end
# places in a column, and as much of it as they speak of
function near(index::Vector{Int32}, @nospecialize(v))
    lo, hi = typemax(Int32), Int32(-1)
    for i in index
        i < 0 && continue
        i < lo && (lo = i)
        i > hi && (hi = i)
    end
    hi < 0 && return index, whole(part(v, 0, 0))
    lo == 0 && hi + 1 == length(v) && return index, v
    Int32[i < 0 ? i : i - lo for i in index], whole(part(v, Int(lo), Int(hi) + 1))
end
function parts(v::Texts{T}) where {T}
    ends = v.ends[v.from+1:v.from+v.n+1]
    (:texts, started_at_zero(ends), v.bytes[ends[1]+1:ends[end]], T !== String)
end
parts(v::Times{Union{Missing,T}}) where {T} = (:moments, counts(v), T <: Dates.Period ? "timedelta" : "datetime", v.unit)

# What an element is among others: each sort has a column of its own.
sort_of(e::Bool) = :bool
sort_of(e::Number) = e isa Complex ? :complex : :number
sort_of(e::Words) = :text
sort_of(e::Base.CodeUnits) = :bytes
sort_of(e::Union{AbstractArray,AbstractSet,Growing}) = :list
sort_of(e::Row{name}) where {name} = (:record, name)
sort_of(e::Union{NamedTuple,AbstractDict}) = (:record, Symbol(""))
sort_of(e::Tuple) = (:tuple, length(e))
sort_of(e) = typeof(e)

# Elements of several types, also in places where Julia knows none of them: Any[1, "a", nothing].
function apart(v)
    sorts, groups = Any[], Vector{Any}[]
    tags, index, places = Int8[], Int32[], Int32[]
    for e in v
        if e === missing || e === nothing
            push!(places, -1)
            continue
        end
        s = sort_of(e)
        k = findfirst(isequal(s), sorts)
        if k === nothing
            push!(sorts, s)
            push!(groups, Any[])
            k = length(sorts)
        end
        push!(places, length(tags))
        push!(tags, k - 1)
        push!(index, length(groups[k]))
        push!(groups[k], e)
    end
    if :number in sorts && :complex in sorts
        # one column takes all numbers
        return apart(Any[e isa Number && !(e isa Bool) ? ComplexF64(e) : e for e in v])
    end
    contents = Any[alike(s, all) for (s, all) in zip(sorts, groups)]
    inside = isempty(contents) ? (:empty,) : length(contents) == 1 ? contents[1] : (:kinds, tags, index, contents)
    length(tags) == length(v) ? (inside isa Tuple ? inside : parts(inside)) : (:maybe, places, inside)
end

function alike(s, all)
    s === :list && return [e isa AbstractVector ? e : rows(e) for e in all]
    if s isa Tuple && s[1] === :record
        names = Symbol[]
        for e in all, k in keys(e)
            Symbol(k) in names || push!(names, Symbol(k))
        end
        return (:record, names, Any[narrowed(Any[value_of(e, k) for e in all]) for k in names], String(s[2]))
    end
    s isa Tuple && return (:record, nothing, Any[narrowed(Any[e[k] for e in all]) for k in 1:s[2]], "")
    v = narrowed(all)
    eltype(v) === Any && throw(SheafError("Sheaf has no elements like $(repr(all[1])), a $(typeof(all[1]))"))
    v
end
value_of(e::Union{NamedTuple,Row}, k) = haskey(e, k) ? e[k] : missing
value_of(e::AbstractDict, k) = haskey(e, k) ? e[k] : get(e, String(k), missing)
# The same with the narrowest type of elements that Julia has a name for.
function narrowed(v::Vector)
    isconcretetype(eltype(v)) && return v
    T, numbers = Union{}, true
    for e in v
        numbers &= e isa Real && !(e isa Bool)
        T = T === Union{} || T === typeof(e) ? typeof(e) : numbers ? promote_type(T, typeof(e)) : Any
        T === Any && return Vector{Any}(v)
    end
    Vector{T}(v)
end

end # module Local

# What does the work, apart from the functions, which have names that Julia uses for its own. It is made to start fast.
module Impl

# Calls of what is below are few and each asks the process something: they need not wait until Julia has made machine code of them,
# which would take longer than all that is asked. What is loaded as a package has it from the first time on.
ccall(:jl_generating_output, Cint, ()) == 0 && @eval Base.Experimental.@compiler_options compile = min infer = false optimize = 0

import Base64, Dates, Statistics
import ..Local
import ..Local: SheafError, Columns, Around, made_of, places_of, content_of, started_at_zero, around, Lists, Fixed, Maybe, Coded, Texts, Raws, Kinds, Times, Rows, Row, Tuples, Empty, Growing, Flat, Said, quoted, parsed,
    NAMES, TYPES, place_of, primitive, number, plain, dense, columns, counts, rows, many, parts, part, most, builder, close!

# ----------------------------------------------------------------------------------------------------------------------
# Files of arrays
# ----------------------------------------------------------------------------------------------------------------------

struct Raw          # JSON already
    text::String
end
json(v::Raw) = v.text
json(v::AbstractString) = quoted(v)
json(v::Symbol) = quoted(String(v))
json(v::Union{Bool,Integer}) = string(v)
json(::Nothing) = "null"
json(v::AbstractVector) = "[" * join(String[json(e) for e in v], ", ") * "]"
json(v::AbstractDict) = object(Any[String(k) => e for (k, e) in v])
object(pairs) = "{" * join(String[quoted(first(p)) * ": " * json(last(p)) for p in pairs], ", ") * "}"

const CODES = ["BOOL", "I8", "U8", "I16", "U16", "I32", "U32", "I64", "U64", "F16", "F32", "F64", "C64", "F64"]

undone(text::String) = Base64.base64decode(text)

# An array and whether it is one element only, from the bytes that say its description and its buffers.
function opened(io::IO)
    size = ltoh(read(io, UInt64))
    2 <= size <= 1 << 30 || throw(SheafError("not a file of arrays", "file"))
    head = parsed(String(read(io, Int(size))))
    said = get(head, "__metadata__", nothing)
    said isa Said && haskey(said, "form") || throw(SheafError("a file of tensors, not of an array of Sheaf: open it with sf.open", "file"))
    tree(parsed(said["form"]), parse(Int, said["length"]), Buffers(io, position(io), head)), haskey(said, "single")
end

struct Buffers{S<:IO}
    io::S
    base::Int
    head::Said
end
(b::Buffers)(T, name, n) = buffer(b, T, name, n)
function buffer(b::Buffers, ::Type{T}, name::String, n::Int) where {T}
    from, to = b.head[name]["data_offsets"]::Vector
    n * sizeof(T) <= (to::Int) - (from::Int) || throw(SheafError("buffer $name is shorter than it should be", "file"))
    seek(b.io, b.base + from)
    read!(b.io, Vector{T}(undef, n))
end

function tree(form::Said, n::Int, buffer::Buffers)
    class = form["class"]
    meta = something(get(form, "parameters", nothing), Said([]))
    what = get(meta, "__array__", nothing)
    key(a) = form["form_key"] * "-" * a
    inside(m) = tree(form["content"], m, buffer)
    if class == "NumpyArray"
        T = number(form["primitive"])
        return T === nothing ? Times(buffer(Int64, key("data"), n), form["primitive"]) : buffer(T, key("data"), n)
    elseif class == "ListOffsetArray"
        ends = buffer(Int32, key("offsets"), n + 1)
        content = inside(Int(ends[end]))
        return what == "string" ? Texts{String}(ends, content) : what == "bytestring" ? Texts{Raws}(ends, content) : Lists(ends, content)
    elseif class == "RegularArray"
        return Fixed(form["size"], inside(n * form["size"]), n)
    elseif class == "IndexedOptionArray"
        index = buffer(Int32, key("index"), n)
        return Maybe(index, inside(most(index)))
    elseif class == "IndexedArray"
        index = buffer(Int32, key("index"), n)
        return Coded(index, inside(most(index)))
    elseif class == "UnmaskedArray"
        return inside(n)
    elseif class == "UnionArray"
        tags, index = buffer(Int8, key("tags"), n), buffer(Int32, key("index"), n)
        return Kinds(tags, index, Tuple(Any[tree(form["contents"][k], most(index, tags, k - 1), buffer) for k in 1:length(form["contents"])]))
    elseif class == "RecordArray"
        cols = Tuple(Any[tree(c, n, buffer) for c in form["contents"]])
        names = form["fields"]
        return names === nothing ? Tuples(cols, n) : Rows{Symbol(something(get(meta, "__record__", nothing), ""))}(NamedTuple{Tuple(Symbol[Symbol(k) for k in names])}(cols), n)
    elseif class == "EmptyArray"
        return Empty(n)
    end
    throw(SheafError("a node that is not known here: $class", "file"))
end

# The buffers of an array while it is written, and how many nodes it has so far.
mutable struct Writing
    const buffers::Vector{Pair{String,Any}}
    made::Int
end
function node(w::Writing, class, @nospecialize(more...))
    k = "node$(w.made)"
    w.made += 1
    text = "{\"class\": \"$class\""
    for m in more
        if first(m) isa Symbol
            push!(w.buffers, k * "-" * String(first(m)) => last(m))
        else
            text *= ", \"$(first(m))\": " * json(last(m))
        end
    end
    Raw(text * ", \"form_key\": \"$k\"}")
end
marked(what) = "parameters" => Raw("{\"__array__\": \"$what\"}")

# The description of a vector, or of what it is made of; its flat vectors go to the buffers.
function form(w::Writing, @nospecialize(v))
    p = v isa Tuple ? v : parts(v)
    what = p[1]
    if what === :numbers
        node(w, "NumpyArray", "primitive" => primitive(eltype(p[2])), :data => p[2])
    elseif what === :moments
        node(w, "NumpyArray", "primitive" => "$(p[3])64[$(p[4])]", :data => p[2])
    elseif what === :texts
        letters = node(w, "NumpyArray", "primitive" => "uint8", marked(p[4] ? "byte" : "char"), :data => p[3])
        node(w, "ListOffsetArray", "offsets" => "i32", "content" => letters, marked(p[4] ? "bytestring" : "string"), :offsets => p[2])
    elseif what === :lists
        node(w, "ListOffsetArray", "offsets" => "i32", "content" => form(w, p[3]), :offsets => p[2])
    elseif what === :fixed
        node(w, "RegularArray", "size" => p[2], "content" => form(w, p[3]))
    elseif what === :maybe
        node(w, "IndexedOptionArray", "index" => "i32", "content" => form(w, p[3]), :index => p[2])
    elseif what === :coded
        node(w, "IndexedArray", "index" => "i32", "content" => form(w, p[3]), marked("categorical"), :index => p[2])
    elseif what === :kinds
        node(w, "UnionArray", "tags" => "i8", "index" => "i32", "contents" => Raw[form(w, c) for c in p[4]], :tags => p[2], :index => p[3])
    elseif what === :record
        names = p[2] === nothing ? nothing : String[string(n) for n in p[2]]
        named = isempty(p[4]) ? () : ("parameters" => Raw("{\"__record__\": $(quoted(p[4]))}"),)
        node(w, "RecordArray", "fields" => names, "contents" => Raw[form(w, c) for c in p[3]], named...)
    else
        node(w, "EmptyArray")
    end
end

# An array as the pieces of a file: how long it is, then its description, then buffers, the widest numbers first.
function pieces(@nospecialize(v::AbstractVector), single::Bool)
    w = Writing([], 0)
    f = form(w, v)
    head = Any["__metadata__" => Raw(object(Any["form" => f.text, "length" => string(length(v)), (single ? Any["single" => "true"] : Any[])...]))]
    at, all = 0, Any[]
    for size in (16, 8, 4, 2, 1), p in w.buffers
        k, b = p
        T = eltype(b)
        sizeof(T) == size || continue
        shape = T === ComplexF64 ? Int[length(b), 2] : Int[length(b)]
        push!(head, k => Raw("{\"dtype\": \"$(CODES[place_of(T, TYPES)])\", \"shape\": $(json(shape)), \"data_offsets\": [$at, $(at + sizeof(b))]}"))
        push!(all, b)
        at += sizeof(b)
    end
    h = object(head)
    h *= " "^mod(-sizeof(h), 8)
    pushfirst!(all, htol(UInt64(sizeof(h))), h)
end

"""Reads an array that Sheaf (to_safetensors) or sf.save wrote, without any Java."""
load(path::AbstractString) = ((v, one) = open(opened, path); one ? v[1] : v)
"""Writes values as a file that sf.load, Sheaf and the other bridges read."""
save(path::AbstractString, v) = (store(path, many(v) ? pieces(rows(v), false) : pieces([v], true)); nothing)
store(path, all) = open(io -> foreach(p -> write(io, p), all), path, "w")

# ----------------------------------------------------------------------------------------------------------------------
# Where Sphere and Java are
# ----------------------------------------------------------------------------------------------------------------------

# A path of Windows as Linux has it when Julia runs in WSL.
function native(path::AbstractString)
    m = Sys.iswindows() ? nothing : match(r"^([A-Za-z]):[\\/](.*)$", path)
    m === nothing ? String(path) : "/mnt/$(lowercase(m[1]))/$(replace(m[2], '\\' => '/'))"
end

# Sphere's folder: the one SPHERE_HOME says, the one that wrote this file, or the one whose sources it is among.
function sphere()
    for f in (native(get(ENV, "SPHERE_HOME", "")), joinpath(@__DIR__, "..", "..", ".."), joinpath(@__DIR__, "..", "..", "..", "..", "..", ".."))
        !isempty(f) && any(n -> isfile(joinpath(f, n)), ("Sphere.jar", "settings.conf")) && return normpath(abspath(f))
    end
    ""
end

function classes()
    given = get(ENV, "SPHERE_SHEAF_CLASSPATH", "")
    isempty(given) || return given
    root = sphere()
    for n in ("Sphere.jar", "bin")
        !isempty(root) && ispath(joinpath(root, n)) && return joinpath(root, n)
    end
    throw(SheafError("Sphere.jar is not found: set SPHERE_HOME to Sphere's folder", "process"))
end

# The programs java that may run it, the one Sphere uses first.
function javas()
    found = String[get(ENV, "SPHERE_SHEAF_JAVA", "")]
    settings = joinpath(sphere(), "settings.conf")
    lines = isfile(settings) ? readlines(settings) : String[]
    for key in ("JAVA_ALTER", "JAVA_EXEC"), l in lines
        m = match(r"^\s*(\w+)\s*=\s*\"?(.*?)\"?\s*$", l)
        m !== nothing && m[1] == key && push!(found, m[2])
    end
    haskey(ENV, "JAVA_HOME") && push!(found, joinpath(ENV["JAVA_HOME"], "bin", "java"))
    push!(found, something(Sys.which("java"), ""))
    out = String[]
    for j in found, p in (native(j), native(j) * ".exe")
        isempty(j) || p in out || isfile(p) && push!(out, p)
    end
    out
end

# ----------------------------------------------------------------------------------------------------------------------
# The process that has the arrays
# ----------------------------------------------------------------------------------------------------------------------

"""
    sf.Session(memory = "8g")

A Java process with arrays of its own, and names for them. The module has one, which starts when it is needed, and what is
done with arrays is done in theirs: another is only needed to keep things apart, or to give it more memory.
"""
mutable struct Session
    memory::String
    java::String
    process::Union{Nothing,Base.Process}
    folder::String                  # where long arrays are handed over
    at::String                      # the folder names of files begin in, as the process knows it
    asked::Int
    given::Int
    translated::Bool                # a java of Windows started from Linux wants the names Windows has for files
    known::Dict{String,String}      # the functions there are, and how they are written
    const lock::ReentrantLock
    dropped::Vector{String}         # names nothing here stands for anymore
    const dropping::Threads.SpinLock
end
const LIVE = Any[]
Session(; memory = "", java = "") = Session(memory, java, nothing, "", "", 0, 0, false, Dict(), ReentrantLock(), [], Threads.SpinLock())
Base.show(io::IO, s::Session) = print(io, "Session(", s.process === nothing ? "not started" : join(keys(names_of(s)), ", "), ")")

there(s::Session, path) = (m = s.translated ? match(r"^/mnt/([a-z])/(.*)$", path) : nothing; m === nothing ? String(path) : "$(uppercase(m[1])):/$(m[2])")
errors(s::Session) = (f = joinpath(s.folder, "said.txt"); isfile(f) ? strip(last(read(f, String), 2000)) : "")

launched(command::Vector{String}, said::String) = Base.open(pipeline(Cmd(Cmd(command), windows_hide = true), stderr = said), "r+")
function start(s::Session)
    said = String[]
    code, root = classes(), sphere()
    for java in (isempty(s.java) ? javas() : [s.java])
        s.translated = !Sys.iswindows() && endswith(lowercase(java), ".exe")
        s.folder = s.translated ? mktempdir(root; prefix = "sheaf-", cleanup = false) : mktempdir(; prefix = "sheaf-", cleanup = false)
        memory = isempty(s.memory) ? get(ENV, "SPHERE_SHEAF_MEMORY", "") : s.memory
        command = [java, "-Djava.awt.headless=true", "-Dfile.encoding=UTF-8"]
        isempty(memory) || push!(command, "-Xmx" * memory)
        build = joinpath(root, "config", "bridge", "build")
        if endswith(code, ".jar") && isdir(dirname(build))
            # Java keeps its classes ready there, which makes it start in half the time from the second time on
            isdir(build) || try mkpath(build) catch end
            append!(command, ["-XX:+AutoCreateSharedArchive", "-XX:SharedArchiveFile=" * there(s, joinpath(build, "sheaf.jsa")), "-Xlog:cds=off", "-Xlog:cds+dynamic=off"])
        end
        append!(command, ["-cp", there(s, code), "com.sphere.core.sheaf.Main", "serve", there(s, s.folder)])
        first = ""
        try
            s.process = launched(command, joinpath(s.folder, "said.txt"))
            first = readline(s.process)
        catch e
            first = sprint(showerror, e)
        end
        if startswith(first, "{\"sheaf\"")
            s.at = ""
            push!(LIVE, s)
            return
        end
        if s.process !== nothing
            close(s.process.in)
            wait(s.process)
            s.process = nothing
        end
        what = errors(s)
        push!(said, java * ": " * (occursin("ClassNotFoundException", what) ? "this Sphere has no Sheaf yet, build it again (run.bat)" :
            occursin("UnsupportedClassVersion", what) ? "older than what Sphere is made for" : isempty(what) ? first : what))
        rm(s.folder, recursive = true, force = true)
    end
    throw(SheafError(isempty(said) ? "no java is found: set SPHERE_SHEAF_JAVA to one" : "Sheaf did not start\n  " * join(said, "\n  "), "process"))
end

# One question to the process, as Main in com.sphere.core.sheaf tells them, and its answer.
function ask(s::Session, what::String, more...)
    lock(s.lock)
    answer = try
        s.process === nothing && start(s)
        s.asked += 1
        request = Any["id" => s.asked, "do" => what, more...]
        gone = left(s)
        isempty(gone) || push!(request, "drop" => gone)
        now = pwd()
        now == s.at || push!(request, "folder" => there(s, now))
        s.at = now
        exchanged(s, object(request))
    finally
        unlock(s.lock)
    end
    answer["ok"] || throw(SheafError(answer["error"], get(answer, "kind", "value")))
    answer
end
# the names nothing here stands for anymore
function left(s::Session)
    lock(s.dropping)
    gone = copy(s.dropped)
    empty!(s.dropped)
    unlock(s.dropping)
    gone
end
function exchanged(s::Session, request::String)
    try
        write(s.process, request * "\n")
        flush(s.process.in)
        while true
            line = readline(s.process)
            isempty(line) && throw(EOFError())
            a = parsed(line)
            # what is before it answers a question somebody stopped waiting for
            a["id"] == s.asked && return a
        end
    catch e
        e isa Union{EOFError,Base.IOError} || rethrow()
        said = errors(s)
        s.process = nothing
        throw(SheafError("the Java process that had the arrays has ended" * (isempty(said) ? "" : ":\n" * said), "process"))
    end
end

function Base.close(s::Session)
    lock(s.lock)
    try
        p, s.process = s.process, nothing
        for i in 1:length(LIVE)
            LIVE[i] === s && (deleteat!(LIVE, i); break)
        end
        p === nothing && return
        try
            write(p, "{\"do\":\"quit\"}\n")
            close(p.in)
            wait(p)
        catch
            kill(p)
        end
        rm(s.folder, recursive = true, force = true)
    finally
        unlock(s.lock)
    end
    nothing
end
closed_all() = while !isempty(LIVE)
    close(LIVE[end])
end
__init__() = atexit(closed_all)

const DEFAULT = Session()
"""The session of the module."""
session() = DEFAULT

names_of(s::Session) = Dict{String,String}(p for p in ask(s, "names")["value"].all if !startswith(first(p), "_"))
# The functions there are, by name, and how each is written.
function known(s::Session)
    lock(s.lock) do
        if isempty(s.known)
            a = ask(s, "catalog")
            for f in a["functions"]
                s.known[f["name"]] = f["signature"]
            end
            for (n, k) in a["operations"]
                s.known[n] = ("x", "x, y", "x, y, z")[k]
            end
        end
        s.known
    end
end

# ----------------------------------------------------------------------------------------------------------------------
# What stands here for what is there
# ----------------------------------------------------------------------------------------------------------------------

# What the process has under a name.
abstract type Held end

# An array in Sheaf's process. `x.field`, `x[1]`, `x[:, 1:2]`, `x[x.pt .> 20]`, `f.(x)`, `map(f, x)`; `collect(x)` brings ordinary
# vectors here, `sf.here(x)` columns that cost no copy, `sf.type(x)` says what it is made of.
mutable struct SheafArray <: Held
    const session::Session
    name::String
    type::String
    length::Int
    fields::Vector{String}
    here::Any
end
# One record: `r.pt` is one of its fields, `NamedTuple(r)` all of them.
mutable struct SheafRecord <: Held
    const session::Session
    name::String
    type::String
    length::Int
    fields::Vector{String}
    here::Any
end
# A function that is there where the arrays are.
mutable struct SheafFunction <: Held
    const session::Session
    name::String
end

at(x::Held) = getfield(x, :session)
name(x::Held) = getfield(x, :name)

# The name of what is not used anymore goes with the next question.
function drop(x::Held)
    s = at(x)
    if trylock(s.dropping)
        push!(s.dropped, name(x))
        unlock(s.dropping)
    else
        finalizer(drop, x)
    end
    nothing
end

# What Julia makes of an answer.
function value(s::Session, a::Said)
    what = a["is"]
    if what == "array"
        T = a["single"] ? SheafRecord : SheafArray
        return finalizer(drop, T(s, a["name"], a["type"], a["length"], String[f for f in something(get(a, "fields", nothing), [])], nothing))
    elseif what == "function"
        return finalizer(drop, SheafFunction(s, a["name"]))
    elseif what == "bytes"
        return undone(a["value"])
    elseif what == "record"
        all = a["items"].all
        return NamedTuple{Tuple(Symbol[Symbol(first(p)) for p in all])}(Tuple(Any[value(s, last(p)) for p in all]))
    elseif haskey(a, "items")
        v = [value(s, e) for e in a["items"]]
        return what == "tuple" ? Tuple(v) : v
    end
    v = scalar(a["value"], get(a, "type", nothing))
    what == "tuple" ? Tuple(v) : v
end

scalar(v::Said, t) = haskey(v, "real") && t isa String && occursin("complex", t) ? complex(Float64(v["real"]), Float64(v["imag"])) : Dict(k => scalar(e, nothing) for (k, e) in v.all)
scalar(::Nothing, t) = t === nothing ? nothing : missing
scalar(v::Vector, t) = [scalar(e, nothing) for e in v]
function scalar(v, t)
    t isa String || return v
    t = lstrip(t, '?')
    m = match(r"^(datetime|timedelta)64(\[.*\])?$", t)
    m === nothing && return startswith(t, "bytes") && v isa String ? undone(v) : v isa Real ? convert(something(number(t), typeof(v)), v) : v
    v isa Integer && return Times([Int64(v)], String(t))[1]
    d = v[1:min(end, 23)]
    'T' in d ? Dates.DateTime(d) : Dates.Date(d)
end

# ----------------------------------------------------------------------------------------------------------------------
# Texts of the language
# ----------------------------------------------------------------------------------------------------------------------

# A piece of text and what it speaks of: the places of other pieces in it are marks, so that what is used several times is
# written, and computed, once.
mutable struct Node
    const text::String
    const uses::Vector{Any}         # pieces, and arrays that must not go away before the question is asked
    const of::Any                   # for what comes after a point: what it is of, and its name
    const id::Int
end
const MADE = Threads.Atomic{Int}(0)
Node(text, uses, of = nothing) = Node(text, uses, of, Threads.atomic_add!(MADE, 1))

# What stands for an array while a function is followed: everything done to it is written down instead of being done, and the text
# is compiled where the arrays are. Its depth says how deep in the array it is: 1 for one element of it, 2 for an element of that,
# 0 for all of it, -1 for a value that is no array.
struct Sym
    session::Session
    node::Node
    depth::Int
    thin::Bool              # the same for all elements along a dimension that others have
end
Sym(s::Session, text::String, d::Int, uses = Any[]; thin = false) = Sym(s, Node(text, uses), d, thin)
node(s::Sym) = getfield(s, :node)
depth(s::Sym) = getfield(s, :depth)
const Both = Union{Sym,SheafArray}
const Other = Union{Number,AbstractString,Symbol,AbstractChar,Dates.TimeType,Dates.Period,Held}
const Name = Union{Symbol,AbstractString}
symbol(s::Sym) = s
symbol(x::Held) = Sym(at(x), name(x), x isa SheafArray ? 0 : -1, Any[x])
deeper(s::Sym, d = depth(s) + 1) = Sym(getfield(s, :session), node(s), d, getfield(s, :thin))
Base.show(io::IO, s::Sym) = print(io, unfolded(node(s))[1])

# The text of a piece, with a name for each part that is used more than once, and the arrays it speaks of.
function unfolded(root::Node)
    order, kept, seen, count, texts, named = Any[], Any[], Dict{Any,Any}(), Dict{Any,Any}(), Dict{Any,Any}(), Any[]
    todo = Any[root]
    while !isempty(todo)
        n = pop!(todo)
        if n isa Tuple
            push!(order, n[1])
        elseif !haskey(seen, n.id)
            seen[n.id] = true
            push!(todo, (n,))
            for u in n.uses
                push!(u isa Node ? todo : kept, u)
            end
            for k in marks(n.text)
                count[k] = get(count, k, 0) + 1
            end
        end
    end
    for n in order
        t = n.text
        for k in marks(t)
            t = replace(t, mark(k) => texts[k])
        end
        if get(count, n.id, 0) > 1 && match(r"^\w*$", t) === nothing
            push!(named, "_s$(length(named) + 1)" => t)
            t = first(named[end])
        end
        texts[n.id] = t
    end
    out = texts[root.id]
    if !isempty(named)
        # (_s1 = ...; _s2 = ...; what is made of them)
        all = String["("]
        for (name, t) in named
            push!(all, name, " = ", t, "; ")
        end
        out = join(push!(all, out, ")"))
    end
    out, kept
end
mark(k) = "\x01$k\x02"
function marks(t::String)
    all, i = Int[], findnext('\x01', t, 1)
    while i !== nothing
        j = findnext('\x02', t, i)
        push!(all, parse(Int, SubString(t, i + 1, j - 1)))
        i = findnext('\x01', t, j)
    end
    all
end

# whether a vector is only data: what has arrays or symbols in it was written by hand, and is short
data(v::AbstractVector) = v isa Columns || length(v) > 1000 || data(eltype(v))
data(T) = T <: Union{Flat,Local.Words} || T <: AbstractArray && data(eltype(T))

# the depth of the deepest symbol in a value, -2 without any, and the session of what is in it
deepest(::Any) = -2
deepest(s::Sym) = depth(s)
deepest(@nospecialize(v::Union{Tuple,NamedTuple})) = deepest_of(values(v))
deepest(v::AbstractVector) = data(v) ? -2 : deepest_of(v)
deepest(v::Pair) = max(deepest(first(v)), deepest(last(v)))
deepest(v::AbstractDict) = deepest_of(v)
function deepest_of(@nospecialize(v))
    d = -2
    for e in v
        d = max(d, deepest(e))
    end
    d
end
deepest(v::Base.RefValue) = deepest(v[])
home(::Any) = nothing
home(s::Union{Sym,Held}) = getfield(s, :session)
home(@nospecialize(v::Union{Tuple,NamedTuple})) = home_of(values(v))
home(v::AbstractVector) = data(v) ? nothing : home_of(v)
function home_of(@nospecialize(v))
    for e in v
        s = home(e)
        s === nothing || return s
    end
    nothing
end
home(v::Pair) = something(home(first(v)), Some(home(last(v))))
home(v::AbstractDict) = home_of(values(v))
home(v::Base.RefValue) = home(v[])
thin(::Any) = true
thin(s::Sym) = getfield(s, :thin)
thin(@nospecialize(v::Union{Tuple,NamedTuple})) = thin_all(values(v))
thin(v::AbstractVector) = deepest(v) < -1 || thin_all(v)
function thin_all(@nospecialize(v))
    for e in v
        thin(e) || return false
    end
    true
end

# What a text is being made for: the depth it is at, and what it uses.
struct Text
    session::Session
    depth::Int
    uses::Vector{Any}
end
Text(depth::Int, args...) = Text(something(home(args), DEFAULT), depth, Any[])

# All dimensions the other items in brackets leave, x[sf.rest, 1], and all axes that are deeper, axis = (1, sf.rest).
struct Rest end

function word(w::Text, s::Sym)
    push!(w.uses, node(s))
    t = mark(node(s).id)
    k = depth(s)
    # in functions of what is deeper it gets a dimension of one for each that it has not
    0 <= k < w.depth ? t * "[" * ":, "^k * join(fill("None", w.depth - k), ", ") * "]" : t
end
word(w::Text, x::Held) = at(x) === w.session ? word(w, symbol(x)) : given(w, here(x))
word(::Text, ::Union{Nothing,Missing}) = "None"
word(::Text, v::Bool) = v ? "True" : "False"
word(::Text, v::Integer) = v >= 0 ? string(v) : "($v)"
function word(::Text, v::AbstractFloat)
    x = Float64(v)
    isnan(x) ? "nan" : isinf(x) ? (x > 0 ? "inf" : "(-inf)") : signbit(x) ? "($x)" : string(x)
end
word(w::Text, v::Union{Rational,AbstractIrrational}) = word(w, Float64(v))
word(w::Text, v::Complex) = "complex($(word(w, float(real(v)))), $(word(w, float(imag(v)))))"
word(::Text, v::Union{AbstractString,Symbol,AbstractChar}) = quoted(string(v))
word(::Text, v::Base.CodeUnits) = "b'" * join("\\x" * string(b, base = 16, pad = 2) for b in v) * "'"
word(::Text, v::Dates.DateTime) = "datetime64(\"$v\", \"ms\")"
word(::Text, v::Dates.Date) = "datetime64(\"$v\", \"D\")"
word(::Text, v::Dates.Period) = "timedelta64($(Dates.value(v)), \"$(Local.unit(typeof(v)))\")"
word(w::Text, v::Enum) = word(w, Integer(v))
word(::Text, ::Type{T}) where {T} = T <: AbstractString ? "\"string\"" : T <: Flat && isconcretetype(T) ? "\"$(primitive(T))\"" : throw(SheafError("Sheaf has no numbers $T"))
word(::Text, ::Rest) = "..."
word(w::Text, v::Tuple) = "(" * join(String[word(w, e) for e in v], ", ") * (length(v) == 1 ? ",)" : ")")
word(w::Text, v::Union{NamedTuple,AbstractDict}) = "{" * join(String[quoted(string(k)) * ": " * word(w, v[k]) for k in keys(v)], ", ") * "}"
word(w::Text, v::Pair) = word(w, Dict(v))
function word(w::Text, @nospecialize(v::AbstractVector))
    short = v isa Vector && length(v) <= 16 && only_of(v, Union{Real,AbstractString,Nothing,Missing,Symbol})
    short || !data(v) && has_some(v, Union{Sym,Held,AbstractDict,NamedTuple,Function,Rest}) ? "[" * join(String[word(w, e) for e in v], ", ") * "]" : given(w, v)
end
word(w::Text, v::Union{AbstractArray,AbstractSet,Growing}) = given(w, v)
function only_of(@nospecialize(v), T)
    for e in v
        e isa T || return false
    end
    true
end
function has_some(@nospecialize(v), T)
    for e in v
        e isa T && return true
    end
    false
end
word(w::Text, v) = isstructtype(typeof(v)) && fieldcount(typeof(v)) > 0 ? "$(given(w, [v]))[0]" : throw(SheafError("Sheaf has nothing like $(repr(v)), a $(typeof(v))"))
word(w::Text, f::Function) = followed(w, f, 0)[2]
given(w::Text, v) = word(w, symbol(array(v; session = w.session)))

# A function of Julia as one of the language: it is called once with symbols, and what comes out is its text. It gets elements so
# deep in the arrays; the names of its arguments come first.
function followed(w::Text, @nospecialize(f), d::Int; many = arguments(f), own = false)
    w.session.given += 1
    names = String[own ? (k == 1 ? "self" : "o$(k - 1)") : "$('a' + k - 1)$(w.session.given)" for k in 1:many]
    r = try
        f(Any[Sym(w.session, n, d) for n in names]...)
    catch e
        e isa SheafError && rethrow()
        throw(SheafError("a function given to Sheaf is followed once, with symbols, and not called for each number. This one cannot be: " *
            "$(sprint(showerror, e))\n  write ifelse.(c, a, b) for c ? a : b, and & | ! for && || !"))
    end
    inside = Text(w.session, d, Any[])
    t = formed(inside, r)
    t, kept = unfolded(Node(t, inside.uses))
    append!(w.uses, kept)
    own ? (names[2:end], t) : (names, "(lambda $(join(names, ", ")): $t)")
end
function arguments(@nospecialize(f))
    f isa Fn && return 1
    n = 0
    for m in methods(f)
        n = max(n, Int(m.nargs) - 1)
    end
    n
end

# What a followed function gave as one text: a tuple or a named tuple is a record for each element, a vector a list.
formed(w::Text, @nospecialize(r)) = word(w, r)
function formed(w::Text, @nospecialize(r::Union{Tuple,NamedTuple}))
    deepest(r) < -1 && return word(w, r)
    all = Tuple(Any[whole(w, e) for e in values(r)])
    "zip(" * word(w, r isa Tuple ? all : NamedTuple{keys(r)}(all)) * (w.depth > 0 ? ", depth_limit=$(w.depth))" : ")")
end
formed(w::Text, @nospecialize(r::AbstractVector)) = deepest(r) < -1 ? word(w, r) :
    "concatenate([" * join(String[formed(w, e) * "[" * ":, "^w.depth * "None]" for e in r], ", ") * "], axis=$(w.depth))"
function whole(w::Text, @nospecialize(e))
    e isa Union{Tuple,NamedTuple,AbstractVector} && deepest(e) >= -1 || return e
    inside = Text(w.session, w.depth, Any[])
    Sym(w.session, formed(inside, e), w.depth, inside.uses)
end

# The value of a text that speaks of arrays only.
function asked(s::Session, n::Node, more...)
    t, kept = unfolded(n)
    GC.@preserve kept value(s, ask(s, "run", "text" => t, "align" => "first", more...))
end
# What symbols of whole arrays stand for.
result(s::Sym) = asked(getfield(s, :session), node(s))
result(t::Tuple) = Tuple(Any[result(e) for e in t])
result(t::NamedTuple) = NamedTuple{keys(t)}(result(values(t)))
result(v) = v

# A text made of those of its operands, as deep as the deepest of them; its value when none of them is a symbol.
function op(@nospecialize(f), @nospecialize(args...))
    d = deepest(args)
    w = Text(d, args...)
    t = f(String[word(w, a) for a in args]...)
    d < -1 ? asked(w.session, Node(t, w.uses)) : Sym(w.session, t, d, w.uses; thin = thin_all(args))
end

# ----------------------------------------------------------------------------------------------------------------------
# Elements: functions of Julia done to all of them at once
# ----------------------------------------------------------------------------------------------------------------------

const Dots = Base.Broadcast.Broadcasted         # a function and what it is given, which may be such calls again
isarray(::Any) = false
isarray(::SheafArray) = true
isarray(s::Sym) = depth(s) >= 0
isarray(v::AbstractArray) = ndims(v) > 0
isarray(v::Union{AbstractSet,Growing}) = true
isarray(v::Tuple) = length(v) > 1
isarray(::Base.RefValue) = false

# Whether a function is one whose text is known to say the same; others are tried on a few elements both ways.
function sure(@nospecialize(f))
    if f isa Dots
        sure(f.f) || return false
        for a in f.args
            a isa Dots && !sure(a) && return false
        end
        return true
    end
    f isa Union{SheafFunction,Fn} && return true
    f isa Type && return f <: Union{AbstractFloat,Complex}
    f isa Union{Base.Fix1,Base.Fix2} && return sure(f.f)
    f isa Base.ComposedFunction && return sure(f.outer) && sure(f.inner)
    f isa Function && parentmodule(f) !== Base.Broadcast && Base.moduleroot(parentmodule(f)) in (Base, Core, Statistics, Impl)
end

# A dotted expression is one text when all its functions are known; else each of them is done after the other.
function dotted(@nospecialize(b))
    sure(b) && return through(b.f, b.args)
    each(b.f, Tuple(Any[a isa Dots ? dotted(a) : a for a in b.args]))
end
function through(@nospecialize(f), @nospecialize(args))
    all = leaves_of(args, Any[])
    has_array(all) || return result(done(f, args, open_))
    inside = deepest_of(all) >= -1          # in a function that is followed itself
    r = try
        traced(f, args; known = true)
    catch e
        e isa MethodError && !inside || rethrow()
        nothing
    end
    r === nothing && return one_by_one(f, Tuple(Any[a isa Dots ? dotted(a) : a for a in args]))
    inside ? r : result(r)
end

# What f gives for each element of arrays that are gone through together; numbers and what is in a Ref are the same for all. The
# function is followed, and computed where the arrays are. One that cannot be followed (it asks `if`, counts, calls other packages),
# or that gives something else on the first elements when it is really called, is called for each element here, with only the
# columns brought that it uses.
function each(@nospecialize(f), @nospecialize(args::Tuple))
    sure(f) && return through(f, args)
    has_array(args) || return result(done(f, args, open_))
    deepest(args) < -1 && return one_by_one(f, args)
    telling(f) ? throw(MethodError(f, args)) : traced(f, args)
end
function one_by_one(@nospecialize(f), @nospecialize(args))
    t = nothing
    if !telling(f)
        t = try
            traced(f, args)
        catch e
            e isa SheafError && rethrow()
            nothing
        end
    end
    t !== nothing && agree(f, args) ? result(t) : here_(f, args)
end
function has_array(@nospecialize(args))
    for a in args
        isarray(a) && return true
    end
    false
end
function leaves_of(@nospecialize(args), all)
    for a in args
        a isa Dots ? leaves_of(a.args, all) : push!(all, a)
    end
    all
end
# the call, with what `put` makes of everything that is given to it
done(@nospecialize(f), @nospecialize(args), @nospecialize(put)) = meant(f)(Any[a isa Dots ? done(a.f, a.args, put) : put(a) for a in args]...)
open_(@nospecialize(a)) = a isa Base.RefValue ? a[] : a isa Held ? symbol(a) : a

# Whether a function, or one of yours that it calls, asks what sort of thing it was given, which symbols would answer wrongly without
# a word, or does something else than give an answer.
function telling(@nospecialize(f))
    f isa Function || return false
    todo, seen = Any[typeof(f)], Any[]
    while !isempty(todo) && length(seen) < 100
        T = pop!(todo)
        place_of(T, seen) === nothing || continue
        push!(seen, T)
        if T <: Union{Base.ComposedFunction,Base.Fix1,Base.Fix2}
            for P in T.parameters
                P isa DataType && push!(todo, P)
            end
            continue
        end
        for m in something(Base._methods_by_ftype(Tuple{T,Vararg{Any}}, -1, Base.get_world_counter()), Any[])
            code = try
                Base.uncompressed_ir(m.method).code
            catch
                continue
            end
            told(code, todo) && return true
        end
    end
    false
end
function told(@nospecialize(x), todo)
    if x isa Vector{Any}
        for e in x
            told(e, todo) && return true
        end
        return false
    end
    x isa Expr && return told(x.args, todo)
    x isa Core.ReturnNode && return isdefined(x, :val) && told(x.val, todo)
    x isa Core.GotoIfNot && return told(x.cond, todo)
    v = x isa QuoteNode ? x.value : x isa GlobalRef && isdefined(x.mod, x.name) ? getfield(x.mod, x.name) : x
    for a in ASKED
        a === v && return true
    end
    T = v isa Function ? typeof(v) : v isa DataType && v <: Function ? v : return false
    T <: Core.Builtin || Base.moduleroot(parentmodule(T)) in (Base, Core, Statistics) || push!(todo, T)
    false
end
const ASKED = Any[isa, typeof, ===, !==, ismissing, isnothing, something, eltype, ndims, applicable, hasmethod, push!, append!, setindex!, print, println, rand, randn, time]

function traced(@nospecialize(f), @nospecialize(args); known = false)
    all = leaves_of(args, Any[])
    d = 0
    for a in all
        isarray(a) && (d = max(d, deepest(a)))
    end
    s = something(home(all), DEFAULT)
    of = nothing            # what has as many elements as there are answers
    function element(@nospecialize(a))
        isarray(a) || return open_(a)
        w = Text(s, d, Any[])
        v = a isa Sym ? a : symbol(a isa SheafArray && at(a) === s ? a : array(a isa Tuple ? collect(a) : a; session = s))
        e = Sym(s, word(w, v), d + 1, w.uses; thin = thin(v) || depth(v) < d)
        of === nothing && !thin(e) && (of = e)
        e
    end
    r = done(f, args, element)
    # a function of Julia that says something of a symbol without asking for it, as string does, was not followed
    known && deepest(r) < -1 && throw(MethodError(f, args))
    r isa Sym && depth(r) == d + 1 && !thin(r) && return deeper(r, d)
    w = Text(s, d + 1, Any[])
    t = formed(w, r)
    full(r, d + 1) && return Sym(s, t, d, w.uses)
    # the same for all elements: as many times as there are
    of === nothing && return Sym(s, t, d, w.uses; thin = true)
    Sym(s, "broadcast_arrays($(word(w, of)), $t, depth_limit=$(d + 1))[1]", d, w.uses)
end
full(@nospecialize(v), d) = v isa Sym && depth(v) == d && !thin(v)
full(v::Union{Tuple,NamedTuple}, d) = full_any(values(v), d)
full(v::AbstractVector, d) = deepest(v) >= -1 && full_any(v, d)
function full_any(@nospecialize(v), d)
    for e in v
        full(e, d) && return true
    end
    false
end

# Whether the first elements give the same here and there.
function agree(@nospecialize(f), @nospecialize(args))
    n = 3
    for a in args
        isarray(a) && length(a) != 1 && (n = min(n, length(a)))
    end
    few = Tuple(Any[isarray(a) && length(a) != 1 ? (a isa Held ? a : a isa Tuple ? collect(a) : rows(a))[1:n] : a for a in args])
    own = try
        plain(called(f, local_all(few)))
    catch
        # what Julia itself cannot do, as going down to the numbers of lists, or finding the mass of a particle
        return true
    end
    try
        same(own, plain(here(result(traced(f, few)))))
    catch e
        e isa SheafError || rethrow()
        false
    end
end
same(@nospecialize(a), @nospecialize(b)) = isequal(a, b)
same(a::Number, b::Number) = a == b || isnan(a) && isnan(b) || isapprox(a, b, rtol = real(typeof(a)) in (Float16, Float32) || real(typeof(b)) in (Float16, Float32) ? 1e-3 : 1e-9)
same(a::AbstractVector, b::AbstractVector) = same_all(a, b)
same(a::Tuple, b::Tuple) = same_all(a, b)
same(a::NamedTuple, b::NamedTuple) = keys(a) == keys(b) && same_all(values(a), values(b))
same(a::Union{Nothing,Missing}, b::Union{Nothing,Missing}) = true
function same_all(@nospecialize(a), @nospecialize(b))
    length(a) == length(b) || return false
    for k in 1:length(a)
        same(a[k], b[k]) || return false
    end
    true
end

local_(@nospecialize(a)) = a isa Union{SheafArray,SheafRecord} ? here(a) : a isa Union{AbstractArray{<:Any,1},Tuple,Base.RefValue} || !isarray(a) ? a : rows(a)
local_all(@nospecialize(args)) = Tuple(Any[local_(a) for a in args])
# Calls the function for each element; one that knows no lists goes down to the numbers in them, which are lined up where the arrays are.
function called(@nospecialize(f), @nospecialize(args))
    goes_down(f, args) || return broadcast(f, args...)
    many_ = Any[a for a in args if isarray(a)]
    if length(many_) > 1
        together = written((w, all) -> "broadcast_arrays$all", Tuple(Any[array(a) for a in many_]), (;))
        many_ = Any[here(a) for a in together]
    end
    below(f, Any[isarray(a) ? popfirst!(many_) : a isa Base.RefValue ? a[] : a for a in args])
end
# Whether a function can do nothing with an element that is a list: it is asked with the first ones that have something in them.
function goes_down(@nospecialize(f), @nospecialize(args))
    n = 0
    for a in args
        a isa AbstractVector && (n = max(n, length(a)))
    end
    for i in 1:n
        e = Any[a isa Base.RefValue ? a[] : a isa AbstractVector ? a[length(a) == 1 ? 1 : i] : a for a in args]
        lists = nothing_ = false
        for v in e
            v isa AbstractVector && !(v isa Rows) && (lists = true)
            (v === missing || v isa AbstractVector && isempty(v)) && (nothing_ = true)
        end
        lists || return false
        nothing_ && continue
        return try
            f(e...)
            false
        catch err
            err isa MethodError
        end
    end
    false
end
function below(@nospecialize(f), args)
    v = args[findfirst(a -> a isa AbstractVector, args)]
    if v isa Lists
        ends = started_at_zero(places_of(v))
        if all(a -> !(a isa AbstractVector) || a isa Lists && started_at_zero(places_of(a)) == ends, args)
            return Lists(ends, called(f, Tuple(Any[a isa Lists ? content_of(a) : a for a in args])))
        end
    end
    [any(ismissing, e) ? missing : called(f, Tuple(e)) for e in zip((a isa AbstractVector ? a : Iterators.repeated(a, length(v)) for a in args)...)]
end

# A column that remembers it was looked at.
struct Noted{T,C} <: Columns{T}
    content::C
    path::String
    seen::Vector{String}
    from::Int
    n::Int
end
Noted(c::C, path, seen) where {C} = Noted{eltype(C),C}(c, path, seen, 0, length(c))
Base.getindex(v::Noted, i::Int) = (v.path in v.seen || push!(v.seen, v.path); v.content[v.from+i])
part(v::Noted{T,C}, a::Int, b::Int) where {T,C} = Noted{T,C}(v.content, v.path, v.seen, v.from + a, b - a)
noted(v, path, seen) = Noted(v, path, seen)
noted(v::Around, path, seen) = ((where, content, from, n) = made_of(v); Noted(around(v, where, noted_(content, path, seen), from, n), path, seen))
noted(v::Rows, path, seen) = noted_(v, path, seen)
noted_(v, path, seen) = v isa Union{Rows,Around} ? noted(v, path, seen) : v
below_(path, k) = isempty(path) ? string(k) : "$path.$k"
function noted_(v::Rows{Row{name,C}}, path, seen) where {name,C}
    cols = getfield(v, :cols)
    Rows{name}(NamedTuple{fieldnames(C)}(Tuple(Any[noted(cols[k], below_(path, k), seen) for k in keys(cols)])), getfield(v, :n))
end
leaves(v, path) = String[path]
leaves(v::Around, path) = leaves(made_of(v)[2], path)
function leaves(v::Rows, path)
    all, cols = String[], getfield(v, :cols)
    for k in keys(cols)
        append!(all, leaves(cols[k], below_(path, k)))
    end
    all
end

function here_(@nospecialize(f), @nospecialize(args))
    s = something(home(args), DEFAULT)
    ready = Any[]
    for a in args
        if !(a isa SheafArray) || getfield(a, :here) !== nothing || isempty(getfield(a, :fields)) || length(a) <= 1000
            push!(ready, local_(a))
            continue
        end
        # which columns it uses is seen on the first elements
        few, seen = here(a[1:min(length(a), 100)]), String[]
        try
            called(f, Tuple(Any[b === a ? noted(few, "", seen) : b isa SheafArray && length(b) != 1 ? here(b[1:min(length(b), 100)]) : local_(b) for b in args]))
            used = looked_at(leaves(few, ""), seen)
            push!(ready, isempty(used) ? here(a) : here(a; only = used))
        catch
            push!(ready, here(a))
        end
    end
    out = try
        called(f, Tuple(ready))
    catch e
        e isa SheafError && e.kind == "field" || rethrow()
        called(f, local_all(args))
    end
    array(out; session = s)
end
# The columns of numbers that were looked at; of a list whose elements nobody saw one is enough, which tells how long it is.
function looked_at(all, seen)
    used = String[]
    for p in seen
        inside = any(startswith(p * "."), seen)
        for l in all
            if l == p || !inside && startswith(l, p * ".")
                l in used || push!(used, l)
                break
            end
        end
    end
    used
end

struct SheafStyle <: Base.Broadcast.BroadcastStyle end
const Dotted = Base.Broadcast.Broadcasted{SheafStyle}
Base.Broadcast.BroadcastStyle(::Type{<:Union{SheafArray,SheafRecord,Sym}}) = SheafStyle()
Base.Broadcast.BroadcastStyle(::SheafStyle, ::Base.Broadcast.BroadcastStyle) = SheafStyle()
Base.Broadcast.BroadcastStyle(::SheafStyle, ::Base.Broadcast.Unknown) = SheafStyle()
Base.broadcastable(x::Union{Held,Sym}) = x
Base.Broadcast.instantiate(@nospecialize(b::Dotted)) = b
Base.Broadcast.materialize(@nospecialize(b::Dotted)) = dotted(b)
Base.copy(@nospecialize(b::Dotted)) = dotted(b)
Base.Broadcast.materialize!(to::AbstractArray, b::Dotted) = copyto!(to, dense(here(copy(b))))
unchanged() = throw(SheafError("arrays do not change: write x = ifelse.(c, a, b), or x.name = values"))
Base.Broadcast.materialize!(::Union{SheafArray,Sym}, b) = unchanged()
Base.Broadcast.materialize!(::Union{SheafArray,Sym}, ::Base.Broadcast.Broadcasted{<:Any}) = unchanged()
Base.Broadcast.materialize!(::Union{SheafArray,Sym}, ::Dotted) = unchanged()
if isdefined(Base.Broadcast, :AndAnd)
    # c .&& d and c .|| d ask for both sides: they have no other effect
    const Ours = Union{SheafArray,SheafRecord,Sym,Dotted}
    for (T, t) in ((:AndAnd, :&), (:OrOr, :|)), (A, B) in ((:Ours, :Ours), (:Ours, :Any), (:Any, :Ours), (:Ours, :(Base.Broadcast.Broadcasted)))
        @eval Base.Broadcast.broadcasted(::Base.Broadcast.$T, a::$A, b::$B) = Base.Broadcast.broadcasted($t, a, b)
    end
end

# ----------------------------------------------------------------------------------------------------------------------
# Records and what they know
# ----------------------------------------------------------------------------------------------------------------------

function Base.getproperty(x::Sym, k::Symbol)
    t = string(k)
    r = op(a -> occursin(WORD, t) ? "$a.$t" : "$a[$(quoted(t))]", x)
    # what comes after a point may be a method, which is called on what it belongs to
    Sym(getfield(r, :session), Node(node(r).text, node(r).uses, (x, t)), depth(r), thin(r))
end
const WORD = r"^[A-Za-z_]\w*$"
Base.indexed_iterate(x::Sym, i::Int, _ = nothing) = (getproperty(x, Symbol(i - 1)), i + 1)
(m::Sym)(args...; named...) = method_called(m, args, named)
function method_called(m::Sym, @nospecialize(args), @nospecialize(named))
    of = node(m).of
    of === nothing && throw(SheafError("$m is no function"))
    written((w, all) -> word(w, of[1]) * "." * of[2] * all, args, NamedTuple(named), of[1])
end
# A call as a text: `f` gets what stands between the brackets.
function written(@nospecialize(f), @nospecialize(args), @nospecialize(named), @nospecialize(more...))
    all = (more..., args..., values(named)...)
    d = deepest(all)
    w = Text(d, all...)
    t = f(w, "(" * join(append!(String[word(w, a) for a in args], String["$k=$(word(w, named[k]))" for k in keys(named)]), ", ") * ")")
    d < -1 ? asked(w.session, Node(t, w.uses)) : Sym(w.session, t, d, w.uses; thin = thin_all(all))
end
(f::SheafFunction)(args...; named...) = written((w, all) -> name(f) * all, args, NamedTuple(named), f)

Base.getproperty(x::Union{SheafArray,SheafRecord}, k::Symbol) = result(getproperty(symbol(x), k))
Base.propertynames(x::Union{SheafArray,SheafRecord}, private::Bool = false) = Symbol.(getfield(x, :fields))
function Base.setproperty!(x::Union{SheafArray,SheafRecord}, k::Symbol, v)
    y = written((w, all) -> "with_field$(all)", (x, v, String(k)), (;))
    # x stands for the new one, and what stood for that goes with the old name
    for f in (:name, :type, :length, :fields, :here)
        old = getfield(x, f)
        setfield!(x, f, getfield(y, f))
        setfield!(y, f, old)
    end
    v
end
Base.setproperty!(::Sym, k::Symbol, v) = throw(SheafError("a followed function changes nothing: sf.with_field(x, values, \"$k\") gives another"))

Base.length(x::SheafArray) = getfield(x, :length)
Base.size(x::SheafArray) = (length(x),)
Base.axes(x::SheafArray) = (Base.OneTo(length(x)),)
Base.eachindex(x::SheafArray) = Base.OneTo(length(x))
Base.isempty(x::SheafArray) = length(x) == 0
Base.eltype(x::SheafArray) = eltype(here(x))
Base.IteratorEltype(::Type{SheafArray}) = Base.EltypeUnknown()
Base.collect(x::SheafArray) = plain(here(x))
Base.Vector(x::SheafArray) = plain(here(x))
Base.Vector{T}(x::SheafArray) where {T} = convert(Vector{T}, plain(here(x)))
Base.Array(x::SheafArray) = dense(here(x))
Base.Matrix(x::SheafArray) = convert(Matrix, dense(here(x)))
Base.NamedTuple(x::SheafRecord) = plain(here(x))
Base.collect(x::SheafRecord) = plain(here(x))
Base.keys(x::SheafRecord) = Tuple(Symbol.(getfield(x, :fields)))
Base.length(x::SheafRecord) = length(getfield(x, :fields))
Base.getindex(x::SheafRecord, k::Name) = getproperty(x, Symbol(k))
Base.getindex(x::SheafRecord, k::Integer) = x[getfield(x, :fields)[k]]
Base.iterate(x::SheafRecord, i = 1) = i > length(x) ? nothing : (x[i], i + 1)
Base.copy(x::Union{SheafArray,SheafRecord}) = result(symbol(x))
Base.:(==)(x::SheafArray, y::Union{SheafArray,AbstractVector}) = op((a, b) -> "array_equal($a, $b, dtype_exact=False, check_parameters=False, check_regular=False)", x, y)
Base.:(==)(y::AbstractVector, x::SheafArray) = x == y
Base.isequal(x::SheafArray, y::Union{SheafArray,AbstractVector}) = op((a, b) -> "array_equal($a, $b, equal_nan=True, dtype_exact=False, check_parameters=False, check_regular=False)", x, y)
Base.isequal(y::AbstractVector, x::SheafArray) = isequal(x, y)
Base.:(==)(x::SheafRecord, y::SheafRecord) = here(x) == here(y)
Base.hash(x::Union{SheafArray,SheafRecord}, h::UInt) = hash(name(x), h)

# what vectors do without a dot
Base.:-(x::SheafArray) = op(a -> "(-$a)", x)
Base.:+(x::SheafArray) = x
for (f, t) in (:+ => "+", :- => "-"), (A, B) in ((:SheafArray, :SheafArray), (:SheafArray, :AbstractArray), (:AbstractArray, :SheafArray))
    @eval Base.$f(x::$A, y::$B) = op((a, b) -> "(" * a * $(" $t ") * b * ")", x, y)
end
Base.:*(x::SheafArray, k::Number) = x .* k
Base.:*(k::Number, x::SheafArray) = k .* x
Base.:/(x::SheafArray, k::Number) = x ./ k

# ----------------------------------------------------------------------------------------------------------------------
# Here and there
# ----------------------------------------------------------------------------------------------------------------------

"""
    sf.here(x; only = nothing)

The columns of an array, brought here once: a vector of numbers, of lists, of records (`e.muon`, `m.pt`), which costs no copy to go
through and as much as loops by hand. `only = ["muon.pt", "met"]` brings only these.
"""
function here(x::Union{SheafArray,SheafRecord}; only = nothing)
    h = getfield(x, :here)
    h === nothing || return h
    a = only === nothing ? ask(at(x), "get", "name" => name(x)) : ask(at(x), "get", "name" => name(x), "only" => collect(String, only))
    v = if haskey(a, "path")
        p = native(a["path"])
        f = open(opened, p)
        rm(p)
        first(f)
    else
        first(opened(IOBuffer(undone(a["data"]))))
    end
    x isa SheafRecord && (v = v[1])
    only === nothing && setfield!(x, :here, v)
    v
end
here(v; only = nothing) = v

# a loop goes through the columns, and is compiled as what they are made of is
@eval Local begin
    Base.iterate(x::$SheafArray) = (v = $here(x); on(v, iterate(v)))
    Base.iterate(::$SheafArray, (v, s)) = on(v, iterate(v, s))
    on(v, next) = next === nothing ? nothing : (next[1], (v, next[2]))
end

"""
    sf.array(values; type = nothing, dtype = nothing)

An array in Sheaf's process from anything: vectors in vectors, named tuples, structures, tuples, dictionaries, texts, dates, matrices,
`missing`, `sf.builder(T)`.
"""
function array(@nospecialize(v); session = nothing, type = nothing, dtype = nothing)
    s = something(session, home(v), DEFAULT)
    if !(v isa Held && at(v) === s)
        c = here(v)
        x = many(c) ? put(s, pieces(rows(c), false)) : put(s, pieces([c], true))
    else
        x = v
    end
    type === nothing && dtype === nothing && return x
    named = (; (k => t for (k, t) in (:type => type, :dtype => dtype) if t !== nothing)...)
    written((w, all) -> "array$all", (x,), named)
end

const SMALL = 1 << 16
function put(s::Session, parts)
    n, name_ = lock(() -> (s.process === nothing && start(s); s.given += 1; (sum(sizeof, parts), "_p$(s.given)")), s.lock)
    if n < SMALL
        io = IOBuffer()
        foreach(p -> write(io, p), parts)
        return value(s, ask(s, "put", "name" => name_, "data" => Base64.base64encode(take!(io))))
    end
    path = joinpath(s.folder, name_ * ".safetensors")
    try
        store(path, parts)
        value(s, ask(s, "put", "name" => name_, "path" => there(s, path)))
    finally
        rm(path, force = true)
    end
end

# What a name in a text will be: arrays under the names they have, other values under new ones.
function lent(s::Session, @nospecialize(v))
    v isa Held && at(v) === s && return v
    v isa Union{AbstractArray,AbstractSet,Growing} && return array(v; session = s)
    w = Text(s, -2, Any[])
    t = word(w, v)
    given_ = lock(() -> (s.given += 1), s.lock)
    a = GC.@preserve w ask(s, "run", "text" => unfolded(Node(t, w.uses))[1], "name" => "_v$given_")
    finalizer(drop, SheafFunction(s, a["name"]))
end

"""
    sf.run(text; names...)

Statements of Sheaf's language, and the value of the last one. What they name stays known. They use the names given here; with
sf.@run they know your variables too:

    good = sf.run("ev.muon[ev.muon.pt > cut]", cut = 20)
    sf.@run "sum(good.pt, axis=1) / num(good)"
"""
run(text::AbstractString; session = DEFAULT, names...) = run(session, text, names)
function run(s::Session, text, @nospecialize(names))
    kept = Any[string(first(p)) => lent(s, last(p)) for p in (names isa Vector ? names : collect(Any, pairs(names)))]
    GC.@preserve kept value(s, isempty(kept) ? ask(s, "run", "text" => text) :
        ask(s, "run", "text" => text, "with" => Raw(object(Any[first(p) => name(last(p)) for p in kept]))))
end
# The names a text speaks of that it does not make first.
function used(text)
    bare = replace(text, r"\"(?:\\.|[^\"\\])*\"|'(?:\\.|[^'\\])*'|#[^\n]*" => "''")
    unique(m[1] for m in eachmatch(r"(?<![\w.])([A-Za-z_]\w*)(?!\s*=(?!=)|\w)", bare))
end
# What sf.@run does with the variables it found: data, and functions of yours.
function run_with(text, found::Vector{Pair{Symbol,Any}})
    s = DEFAULT
    ok = filter(((k, v),) -> v isa Union{Held,Number,AbstractString,AbstractArray,AbstractDict,NamedTuple,Tuple,Dates.TimeType,Dates.Period,Growing} ||
        v isa Function && !(Base.moduleroot(parentmodule(v)) in (Base, Core)) && !(v isa Fn), found)
    if !isempty(ok)
        there_ = names_of(s)
        filter!(((k, v),) -> !haskey(there_, string(k)), ok)
    end
    run(s, text, ok)
end

"""A kind of record from text: sf.define("Jet(Momentum4D): tight = pt > 30; near(o, r=0.4) = deltaR(o) < r"); see also sf.kind."""
define(text::AbstractString; session = DEFAULT) = ask(session, "run", "text" => text)["value"]

const KEPT = Any[]
"""
    sf.kind("Jet", "Momentum4D"; tight = j -> j.pt > 30, near = (j, o) -> j.deltaR(o) < 0.4)

A kind of record that knows more than its fields: a function of the record alone is a quantity of it, one of more a method.
sf.with_name(x, "Jet") makes records of that kind.
"""
function kind(name::Name, parents::Name...; session = DEFAULT, more...)
    lines = map(collect(pairs(more))) do (k, f)
        f isa AbstractString && return "$k = $f"
        w = Text(session, 1, Any[])
        rest, t = followed(w, f, 1; own = true)
        append!(KEPT, w.uses)
        isempty(rest) ? "$k = $t" : "$k($(join(rest, ", "))) = $t"
    end
    define("$name$(isempty(parents) ? "" : "($(join(parents, ", ")))"): " * join(lines, "; "); session = session)
end

"""
    sf.open("events.root"; columns = ["Muon_*"], where = "MET_pt > 50")

What is in a file, or in several (a vector, a pattern, a folder): ROOT, Parquet, Arrow, Avro, CSV, JSON, HepMC, LHE, NumPy, safetensors and
others. Nothing is read before it is used, and only what is used.
"""
reading(source; session = DEFAULT, options...) = written((w, all) -> "read$all", (source,), NamedTuple(options), SheafFunction(session, "read"))

"""What a computation would read of files, without reading it: sf.needs("sum(ev.muon.pt)"), sf.needs(f, x)."""
needs(text::AbstractString; session = DEFAULT) = Dict(k => String.(v) for (k, v) in ask(session, "needs", "text" => text)["value"].all)
needs(f, x) = written((w, all) -> "needs$all", (f, x), (;))
"""How an array is computed: its steps, and what became one loop."""
explain(x::SheafArray) = println(ask(at(x), "explain", "name" => name(x))["text"])
"""The type of an array, as 3 * var * float64."""
type(x::Union{SheafArray,SheafRecord}) = getfield(x, :type)
type(x) = type(array(x))
"""The names that statements gave to values, and what these are."""
names_there(; session = DEFAULT) = names_of(session)
"""Lets go of names that statements made; all of them when none is given."""
forget(names_::Name...; session = DEFAULT) = (ask(session, "drop", "drop" => isempty(names_) ? collect(keys(names_of(session))) : collect(String, string.(names_))); nothing)

shown(x, rows, cols, digits) = ask(at(x), "show", "name" => name(x), "rows" => rows, "cols" => cols, "digits" => digits)["text"]
"""An array as a table or lines: sf.show(x; rows = 20, cols = 100, digits = 6)."""
show(x::Union{SheafArray,SheafRecord}; rows = 20, cols = 100, digits = 6) = println(shown(x, rows, cols, digits))
Base.show(io::IO, x::Union{SheafArray,SheafRecord}) = print(io, get(io, :compact, false) ? type(x) : shown(x, 20, 100, 6))
Base.show(io::IO, ::MIME"text/plain", x::Union{SheafArray,SheafRecord}) = ((h, c) = displaysize(io); print(io, shown(x, clamp(h - 6, 4, 40), max(40, c), 6)))
Base.show(io::IO, f::SheafFunction) = print(io, "SheafFunction(", name(f), ")")

# ----------------------------------------------------------------------------------------------------------------------
# The functions of the catalog
# ----------------------------------------------------------------------------------------------------------------------

# A function of Sheaf. Called on arrays it is done there; called in a function that is followed, on what stands for an element, its axes
# count from that element, and one that is not given is the list that the element is.
struct Fn <: Function
    name::String
    axis::Char          # what the axis is when it is not given: 'a' all, '0', '1', 'i' the innermost, ' ' when there is none
    at::Int             # which argument it is
    places::String      # "+" when the answer is places, or the name of the field that has them
end
Base.show(io::IO, f::Fn) = print(io, "sf.", f.name)
Base.show(io::IO, ::MIME"text/plain", f::Fn) = print(io, about(f))
about(f::Fn) = (s = get(known(DEFAULT), f.name, ""); "sf.$(f.name)($s)" * "\n    " * last(split(ask(DEFAULT, "about", "name" => f.name)["text"], "\n    ")))
Base.Docs.getdoc(f::Fn, ::Any = Union{}) = Base.Docs.Text(about(f))

# A group of them: sf.str.upper(x).
struct Family
    names::Vector{Symbol}
    all::Vector{Any}
end
Base.getproperty(f::Family, k::Symbol) = (i = place_of(k, getfield(f, :names)); i === nothing ? throw(SheafError("no function sf.str.$k")) : getfield(f, :all)[i])
Base.propertynames(f::Family, private::Bool = false) = getfield(f, :names)
Base.show(io::IO, f::Family) = print(io, "sf.str: ", join(propertynames(f), ", "))

(f::Fn)(args...; named...) = function_called(f, args, NamedTuple(named))
function function_called(f::Fn, @nospecialize(args), @nospecialize(named))
    args, named = arranged(f, args, named)
    r = written((w, all) -> f.name * all, args, named)
    shifted(f, r)
end
add_one(x) = x isa Tuple ? map(add_one, x) : op(a -> "($a + 1)", x)
function shifted(f::Fn, r)
    isempty(f.places) && return r
    f.places == "+" && return add_one(r)
    op(a -> "with_field($a, $a.$(f.places) + 1, $(quoted(f.places)))", r)
end

# Axes as seen from the element that symbols stand for, and functions of what is as deep as their arguments.
function arranged(f::Fn, @nospecialize(args), @nospecialize(named::NamedTuple))
    d = max(0, deepest((args..., values(named)...)))
    given_ = f.axis != ' ' && length(args) >= f.at > 0
    axis = given_ ? args[f.at] : get(named, :axis, f)
    if d > 0 && f.axis != ' '
        inner(k) = k isa Integer && k >= 0 ? Int(k) + d : k
        axis = axis === f ? (f.axis == 'a' && !startswith(replace(f.name, "nan" => ""), "arg") ? (d, Rest()) : f.axis == 'i' ? f : d) :
            axis === nothing ? (d, Rest()) : axis isa Tuple ? map(inner, axis) : inner(axis)
        if given_
            args = Base.setindex(args, axis, f.at)
        elseif axis !== f
            named = merge(named, (; axis = axis))
        end
    end
    f.name == "take" && !haskey(named, :first) && length(args) < 4 && (named = merge(named, (; first = 1)))
    # how deep in the arrays is what a function is given
    k = axis isa Integer && axis >= 0 ? Int(axis) : f.axis == '1' ? d + 1 : nothing
    if haskey(named, :where) && named.where isa Function && !(named.where isa SheafFunction)
        named = merge(named, (; where = At(named.where, something(k, 1) + 1)))
    elseif f.name in ("sort_by", "group_by") && length(args) > 1 && args[2] isa Function
        n = f.name == "group_by" ? d + 1 : k !== nothing ? k + 1 : args[1] isa SheafArray ? max(1, count(r"\* ", first(split(type(args[1]), r"[{\[(]")))) : d + 1
        args = Base.setindex(args, At(args[2], n), 2)
    elseif f.name in ("nearest", "match")
        g = length(args) > 2 ? args[3] : get(named, :metric, nothing)
        if g isa Function
            args, named = args[1:2], merge(named, (; metric = At(g, d + 3)))
        end
    end
    args, named
end
# A function of what lies so deep in arrays.
struct At <: Function
    f::Any
    depth::Int
end
word(w::Text, a::At) = followed(w, a.f, a.depth)[2]
arguments(a::At) = arguments(a.f)

# ----------------------------------------------------------------------------------------------------------------------
# Functions of Julia for arrays, and for the symbols that stand for their elements
# ----------------------------------------------------------------------------------------------------------------------

for (f, t) in (:abs => "absolute", :sqrt => "sqrt", :cbrt => "cbrt", :exp => "exp", :exp2 => "exp2", :expm1 => "expm1", :log => "log", :log2 => "log2",
        :log10 => "log10", :log1p => "log1p", :sin => "sin", :cos => "cos", :tan => "tan", :asin => "arcsin", :acos => "arccos", :atan => "arctan",
        :sinh => "sinh", :cosh => "cosh", :tanh => "tanh", :asinh => "arcsinh", :acosh => "arccosh", :atanh => "arctanh", :deg2rad => "radians",
        :rad2deg => "degrees", :sign => "sign", :conj => "conjugate", :real => "real", :imag => "imag", :angle => "angle", :isnan => "isnan",
        :isinf => "isinf", :isfinite => "isfinite", :signbit => "signbit", :count_ones => "bit_count", :! => "logical_not", :~ => "invert",
        :uppercase => "str.upper", :lowercase => "str.lower", :strip => "str.trim_whitespace", :lstrip => "str.ltrim_whitespace",
        :rstrip => "str.rtrim_whitespace")
    @eval Base.$f(x::Sym) = op(a -> $t * "(" * a * ")", x)
end
for (f, a, b) in ((:-, "(-", ")"), (:+, "", ""), (:inv, "(1 / ", ")"), (:exp10, "(10.0 ** ", ")"), (:iszero, "(", " == 0)"), (:isone, "(", " == 1)"),
        (:iseven, "(", " % 2 == 0)"), (:isodd, "(", " % 2 != 0)"))
    @eval Base.$f(x::Sym) = op(t -> $a * t * $b, x)
end
for (f, t) in (:+ => "+", :- => "-", :* => "*", :/ => "/", :^ => "**", :& => "&", :| => "|", :xor => "^", :<< => "<<", :>> => ">>", :(==) => "==", :< => "<",
        :<= => "<=", :isless => "<", :mod => "%", :fld => "//")
    for (A, B) in ((Sym, Sym), (Sym, Other), (Other, Sym))
        @eval Base.$f(x::$A, y::$B) = op((a, b) -> "(" * a * $(" $t ") * b * ")", x, y)
    end
end
for (f, t) in (:rem => "fmod", :max => "maximum", :min => "minimum", :atan => "arctan2", :hypot => "hypot", :copysign => "copysign", :ldexp => "ldexp",
        :gcd => "gcd", :lcm => "lcm", :complex => "complex")
    for (A, B) in ((Sym, Sym), (Sym, Other), (Other, Sym))
        @eval Base.$f(x::$A, y::$B) = op((a, b) -> $t * "(" * a * ", " * b * ")", x, y)
    end
end
for (A, B) in ((Sym, Sym), (Sym, Other), (Other, Sym))
    @eval begin
        Base.div(x::$A, y::$B) = fld(x - rem(x, y), y)
        Base.cld(x::$A, y::$B) = -fld(-x, y)
        Base.isapprox(x::$A, y::$B; atol = 0, rtol = atol > 0 ? 0 : sqrt(eps()), nans = false) =
            (x == y) | (abs(x - y) <= max(atol, rtol * max(abs(x), abs(y)))) | (nans & isnan(x) & isnan(y))
        Base.log(b::$A, x::$B) = log(x) / log(b)
    end
end
Base.:(==)(x::Sym, ::Missing) = missing
Base.:(==)(::Missing, x::Sym) = missing
Base.abs2(x::Sym) = real(x)^2 + imag(x)^2
Base.sincos(x::Sym) = (sin(x), cos(x))
Base.isinteger(x::Sym) = x == floor(x)
Base.float(x::Sym) = Float64(x)
Base.zero(::Sym) = 0
Base.one(::Sym) = 1
Base.muladd(x::Sym, y, z) = x * y + z
Base.clamp(x::Sym, lo, hi) = min(max(x, lo), hi)
(::Type{T})(x::Sym) where {T<:Union{AbstractFloat,Complex}} = op(a -> "values_astype($a, $(word(Text(0), T)))", x)
for (f, t) in (:floor => "floor", :ceil => "ceil", :trunc => "trunc", :round => "rint")
    @eval begin
        Base.$f(x::Sym; digits = 0) = digits == 0 ? op(a -> $t * "(" * a * ")", x) : $(f === :round ? :(op(a -> "round($a, $digits)", x)) : :($f(x * 10.0^digits) / 10.0^digits))
        Base.$f(::Type{T}, x::Sym) where {T<:Integer} = op(a -> "values_astype(" * $t * "(" * a * "), $(word(Text(0), T)))", x)
    end
end
if !(Base.ifelse isa Core.Builtin)
    Base.ifelse(c::Sym, x, y) = op((a, b, d) -> "where($a, $b, $d)", c, x, y)
end

# what may be missing, as an element of the dimension it lies in; Julia's own ismissing and isnothing stay as they are, since all
# that is compiled counts on them: `telling` sees them in a function, and a dot goes to these
is_missing(x::Sym) = depth(x) == 0 ? false : op(a -> "is_none($a, axis=$(max(depth(x) - 1, 0)))", x)
is_missing(x) = ismissing(x) || isnothing(x)
Base.coalesce(x::Sym, y::Union{Number,AbstractString}) = depth(x) < 1 ? (depth(x) == 0 ? x : throw(MethodError(coalesce, (x, y)))) : op((a, b) -> "fill_none($a, $b, axis=$(depth(x) - 1))", x, y)
Base.coalesce(x::Sym, y, more...) = depth(x) < 1 ? x : coalesce(op((a, b, c) -> "where($c, $b, $a)", x, y, is_missing(x)), more...)

# texts
Base.startswith(x::Sym, y::AbstractString) = op((a, b) -> "str.starts_with($a, $b)", x, y)
Base.endswith(x::Sym, y::AbstractString) = op((a, b) -> "str.ends_with($a, $b)", x, y)
matched(r::Regex) = (r.compile_options & Base.PCRE.CASELESS != 0 ? "(?i)" : "") * r.pattern
Base.occursin(y::Union{AbstractString,AbstractChar}, x::Sym) = op((a, b) -> "str.match_substring($a, $b)", x, y)
Base.occursin(y::Regex, x::Sym) = op((a, b) -> "str.match_substring_regex($a, $b)", x, matched(y))
Base.contains(x::Sym, y::Union{AbstractString,AbstractChar,Regex}) = occursin(y, x)
Base.replace(x::Sym, ps::Pair...) = foldl((s, p) -> op((a, b, c) -> "str.replace_substring$(first(p) isa Regex ? "_regex" : "")($a, $b, $c)", s,
    first(p) isa Regex ? matched(first(p)) : first(p), last(p)), ps, init = x)
Base.split(x::Sym) = op(a -> "str.split_whitespace($a)", x)
Base.split(x::Sym, y::Union{AbstractString,AbstractChar}) = op((a, b) -> "str.split_pattern($a, $b)", x, y)
Base.parse(::Type{T}, x::Sym) where {T<:Number} = op(a -> "strings_astype($a, $(word(Text(0), T)))", x)

# -- lists -------------------------------------------------------------------------------------------------------------

level(x::Sym) = max(depth(x), 0)
level(::SheafArray) = 0
# Something done to arrays or symbols whose answer is so deep.
made(@nospecialize(f), d::Int, @nospecialize(x...)) = (r = op(f, x...); r isa Sym && depth(r) >= 0 ? deeper(r, d) : r)
# All numbers of what x stands for made one, or those along dimensions, which then have one element, as in Julia.
function reduced(name, x::Both; dims = nothing, more = "")
    d = level(x)
    dims === nothing && return made(a -> "$name($a" * (d > 0 ? ", axis=($d, ...)" : "") * more * ")", d > 0 ? d : -1, x)
    axis = dims isa Integer ? string(d + dims - 1) : "(" * join((d + k - 1 for k in dims), ", ") * ",)"
    made(a -> "$name($a, axis=$axis, keepdims=True$more)", d, x)
end
# Lists changed, or made one element, along the dimension that x is.
along(name, x::Both, more = ""; one = false) = (d = level(x); made(a -> "$name($a, axis=$d$more)", one && d == 0 ? -1 : d, x))
again(@nospecialize(f), x::Both) = f === identity ? x : each(f, (x,))

Base.sum(x::Both; dims = nothing, init = 0) = (s = reduced("sum", x; dims = dims); init == 0 ? s : op((a, b) -> "($a + $b)", s, init))
Base.prod(x::Both; dims = nothing, init = 1) = (s = reduced("prod", x; dims = dims); init == 1 ? s : op((a, b) -> "($a * $b)", s, init))
started(init) = init === nothing ? "" : ", initial=$(word(Text(0), init)), mask_identity=False"
Base.maximum(x::Both; dims = nothing, init = nothing) = reduced("max", x; dims = dims, more = started(init))
Base.minimum(x::Both; dims = nothing, init = nothing) = reduced("min", x; dims = dims, more = started(init))
Base.extrema(x::Both; dims = nothing) = (minimum(x; dims = dims), maximum(x; dims = dims))
Base.any(x::Both; dims = nothing) = reduced("any", x; dims = dims)
Base.all(x::Both; dims = nothing) = reduced("all", x; dims = dims)
Base.count(x::Both; dims = nothing, init = 0) = reduced("count_nonzero", x; dims = dims)
Statistics.mean(x::Both; dims = nothing) = reduced("mean", x; dims = dims)
Statistics.var(x::Both; dims = nothing, corrected = true) = reduced("var", x; dims = dims, more = corrected ? ", ddof=1" : "")
Statistics.std(x::Both; dims = nothing, corrected = true) = reduced("std", x; dims = dims, more = corrected ? ", ddof=1" : "")
Statistics.median(x::Both; dims = nothing) = reduced("median", x; dims = dims)
Statistics.quantile(x::Both, q::Real) = reduced("quantile", x; more = ", q=$(word(Text(0), q))")
Statistics.cor(x::Both, y::Both) = (d = level(x); made((a, b) -> "corr($a, $b" * (d > 0 ? ", axis=($d, ...))" : ")"), d > 0 ? d : -1, x, y))
Statistics.cov(x::Both, y::Both; corrected = true) = (d = level(x); made((a, b) -> "covar($a, $b, ddof=$(Int(corrected))" * (d > 0 ? ", axis=($d, ...))" : ")"), d > 0 ? d : -1, x, y))
for f in (:sum, :prod, :maximum, :minimum, :extrema, :any, :all, :count, :findmax, :findmin)
    @eval Base.$f(f, x::Both; more...) = $f(again(f, x); more...)
end
for f in (:mean, :std, :var, :median)
    @eval Statistics.$f(f, x::Both; more...) = Statistics.$f(again(f, x); more...)
end

# places count from 1, as everywhere in Julia
for (f, t) in (:argmax => "argmax", :argmin => "argmin")
    @eval begin
        Base.$f(x::Both) = (d = level(x); made(a -> $t * "(" * a * (d > 0 ? ", axis=$d) + 1" : ") + 1"), d > 0 ? d : -1, x))
        Base.$f(f, x::Both) = x[$f(again(f, x))]
    end
end
Base.findmax(x::Both) = (maximum(x), argmax(x))
Base.findmin(x::Both) = (minimum(x), argmin(x))
Base.length(x::Sym) = (d = depth(x); d > 0 ? op(a -> "num($a, axis=$d)", x) : made(a -> "len($a)", -1, x))
Base.isempty(x::Sym) = length(x) == 0
Base.eachindex(x::Sym) = made(a -> "(local_index($a, axis=$(level(x))) + 1)", level(x), x)
Base.sort(x::Both; by = identity, rev = false) = by === identity ? along("sort", x, ", ascending=$(rev ? "False" : "True")") : x[sortperm(x; by = by, rev = rev)]
Base.sortperm(x::Both; by = identity, rev = false) = (d = level(x); made(a -> "(argsort($a, axis=$d, ascending=$(rev ? "False" : "True")) + 1)", d, again(by, x)))
Base.reverse(x::Both) = along("reverse", x)
Base.unique(x::Both) = along("unique", x)
Base.unique(f, x::SheafArray) = (k = here(again(f, x)); x[unique(i -> k[i], eachindex(k))])
Base.cumsum(x::Both) = along("cumsum", x)
Base.cumprod(x::Both) = along("cumprod", x)
Base.diff(x::Both) = each(-, (x[2:End(0)], x[1:End(-1)]))
Base.skipmissing(x::Both) = along("drop_none", x)
Base.map(@nospecialize(f), x::Both, @nospecialize(more...)) = each(f, (x, more...))
Base.filter(@nospecialize(f), x::Both) = x[each(f, (x,))]
Base.foreach(f, x::SheafArray) = foreach(f, here(x))
Base.collect(x::Sym) = x
Base.findall(x::Both) = made(a -> "take((local_index($a, axis=$(level(x))) + 1), $a, axis=$(level(x)))", level(x), x)
Base.findall(f::Function, x::Both) = findall(again(f, x))
Base.findfirst(x::Both) = (d = level(x); made(a -> "mask((argmax($a, axis=$d) + 1), any($a, axis=$d))", d > 0 ? d : -1, x))
Base.findfirst(f::Function, x::Both) = findfirst(again(f, x))
Base.vcat(x::Both, more...) = joined(x, more...)
Base.vcat(x::AbstractVector, y::Both, more...) = joined(x, y, more...)
joined(all...) = (d = maximum(a -> a isa Sym ? level(a) : 0, all); made((t...) -> "concatenate([$(join(t, ", "))], axis=$d)", d, all...))
Base.in(v, x::Both) = (d = level(x); made((a, b) -> "any(($a == $b)" * (d > 0 ? ", axis=($d, ...))" : ")"), d > 0 ? d : -1, x, v))
among(x::Sym, v::Union{Tuple,AbstractArray,AbstractSet}) = op((a, b) -> "is_in($a, $b)", x, collect(v))
among(x, v) = in(x, v)
Base.in(x::Sym, v::Tuple) = among(x, v)
isdefined(Base, :Any32) && @eval Base.in(x::Sym, v::Base.Any32) = among(x, v)
Base.in(x::Sym, v::AbstractVector) = among(x, v)
Base.in(x::Sym, v::AbstractRange) = among(x, v)
Base.in(x::Sym, v::AbstractUnitRange{<:Integer}) = among(x, v)
# nothing is found by a symbol in a set or a dictionary
Base.hash(x::Sym, ::UInt) = throw(MethodError(hash, (x,)))
# what stands for a function of Julia that symbols cannot tell from others by their type
meant(f) = f
meant(::typeof(ismissing)) = is_missing
meant(::typeof(isnothing)) = is_missing
meant(::typeof(in)) = among
meant(::typeof(∉)) = (x, v) -> !among(x, v)
meant(::typeof(isequal)) = ==
meant(::typeof(!=)) = (x, y) -> op((a, b) -> "($a != $b)", x, y)
meant(::typeof(>)) = (x, y) -> op((a, b) -> "($a > $b)", x, y)
meant(::typeof(>=)) = (x, y) -> op((a, b) -> "($a >= $b)", x, y)
meant(f::Base.ComposedFunction) = meant(f.outer) ∘ meant(f.inner)
# what makes one of many
together(::Any) = nothing
together(::typeof(+)) = sum
together(::typeof(*)) = prod
together(::typeof(max)) = maximum
together(::typeof(min)) = minimum
together(::typeof(&)) = all
together(::typeof(|)) = any
together(::typeof(vcat)) = x -> made(a -> "flatten($a, axis=$(level(x) + 1))", level(x), x)
Base.reduce(f, x::Sym; init...) = (g = together(f); g === nothing ? throw(MethodError(reduce, (f, x))) : g(x; init...))
Base.reduce(f, x::SheafArray; init...) = (g = together(f); g === nothing ? reduce(f, here(x); init...) : g(x; init...))
Base.mapreduce(f, g, x::Both; init...) = reduce(g, again(f, x); init...)

# [f(q) for q in list if p(q)], and the same between the brackets of sum and others
const Loop = Union{Sym,Base.Iterators.Zip{<:Tuple{Sym,Vararg}},Base.Iterators.Enumerate{Sym}}
const Generated{F,P} = Union{Base.Generator{<:Loop,F},Base.Generator{<:Base.Iterators.Filter{P,<:Loop},F}}
gone_through(x::Sym) = ((x,), identity)
gone_through(x::Base.Iterators.Zip) = (x.is, tuple)
gone_through(x::Base.Iterators.Enumerate) = ((eachindex(x.itr), x.itr), tuple)
looped(f, x::Loop) = ((s, together) = gone_through(x); each((e...) -> f(together(e...)), s))
function looped(f, x::Base.Iterators.Filter)
    s, together = gone_through(x.itr)
    keep = each((e...) -> x.flt(together(e...)), s)
    each((e...) -> f(together(e...)), map(a -> a[keep], s))
end
Base.collect(g::Generated) = looped(g.f, g.iter)
for f in (:sum, :prod, :maximum, :minimum, :extrema, :any, :all, :count)
    @eval Base.$f(g::Generated; more...) = $f(collect(g); more...)
end
Statistics.mean(g::Generated) = Statistics.mean(collect(g))

# -- brackets ----------------------------------------------------------------------------------------------------------

# `end` in brackets, whatever the length of each list; `end - 1` is the one before.
struct End
    less::Int
end
Base.:+(e::End, n::Integer) = End(e.less + n)
Base.:-(e::End, n::Integer) = End(e.less - n)
struct Range
    from::Union{Int,End}
    by::Int
    to::Union{Int,End}
end
Base.:(:)(a::Int, b::End) = Range(a, 1, b)
Base.:(:)(a::End, b::End) = Range(a, 1, b)
Base.:(:)(a::End, b::Int) = Range(a, 1, b)
Base.:(:)(a::Int, s::Int, b::End) = Range(a, s, b)
Base.:(:)(a::End, s::Int, b::End) = Range(a, s, b)
Base.:(:)(a::End, s::Int, b::Int) = Range(a, s, b)

outside(i) = throw(SheafError("the first element is at 1 and the last at end: there is none at $i", "index"))
place(i::Integer) = i > 0 ? string(i - 1) : outside(i)
place(e::End) = e.less <= 0 ? string(e.less - 1) : outside("end + $(e.less)")
function item(r::Range)
    a, b = r.from, r.to
    a isa Int && a < 1 && outside(a)
    if r.by > 0
        # up to and with b, that is before the next one
        after = b isa Int ? string(max(b, 0)) : b.less == 0 ? "" : string(min(b.less, 0))
        return place(a) * ":" * after * (r.by == 1 ? "" : ":$(r.by)")
    end
    before = b isa Int ? (b < 2 ? "" : string(b - 2)) : string(b.less - 2)
    place(a) * ":" * before * ":$(r.by)"
end
item(i::Union{Integer,End}) = place(i)
item(r::AbstractUnitRange{<:Integer}) = isempty(r) ? "0:0" : item(Range(first(r), 1, last(r)))
item(r::OrdinalRange{<:Integer}) = isempty(r) ? "0:0" : item(Range(first(r), step(r), last(r)))
item(::Colon) = ":"
item(::Rest) = "..."
item(::Union{Nothing,CartesianIndex{0}}) = "None"
item(::Any) = nothing
item(::Bool) = throw(SheafError("true and false choose nothing alone", "index"))

Base.lastindex(x::Both, d...) = End(0)
Base.firstindex(x::Both, d...) = 1
Base.getindex(x::Both, k::Name) = getproperty(x, Symbol(k))
Base.getindex(x::SheafRecord, k::AbstractVector{<:Name}) = with_fields(x, k)
with_fields(x, k) = made((a, b) -> "$a[$b]", x isa Sym ? depth(x) : 0, x, String[string(e) for e in k])
function Base.getindex(x::Both, k, more...)
    k isa Name && return getindex(getproperty(x, Symbol(k)), more...)
    k isa AbstractVector{<:Name} && return isempty(more) ? with_fields(x, k) : getindex(with_fields(x, k), more...)
    d = level(x)
    all = map(item, (k, more...))
    if !(nothing in all)
        lost = x isa Sym && depth(x) == 0 && (k isa Union{Integer,End})
        return made(a -> "$a[" * ":, "^d * join(all, ", ") * "]", lost && isempty(more) ? -1 : d, x)
    end
    isempty(more) || throw(SheafError("choose along one dimension after the other: x[mask][:, 1]", "index"))
    # list by list, places counted from 1
    made((a, b) -> "take($a, $b, axis=$d, first=1)", d, x, k)
end
Base.getindex(x::Both) = x
Base.view(x::Both, k...) = getindex(x, k...)
Base.first(x::Both) = x[1]
Base.last(x::Both) = x[End(0)]
Base.first(x::Both, n::Integer) = x[1:Int(n)]
Base.last(x::Both, n::Integer) = n == 0 ? x[1:0] : x[Range(End(1 - n), 1, End(0))]
Base.setindex!(x::SheafArray, v, k::Name) = setproperty!(x, Symbol(k), v)
Base.setindex!(::Union{Both,SheafRecord}, v, k...) = unchanged()

# The functions there are, with their axis -- a for all, i for the innermost, or its number -- and which argument it is, and a + for
# those that answer with places, with the name of the field that has them. ':sheaf validate' holds the list to the catalog.
const TABLE = """
absolute add all:a2 almost_equal angle any:a2 arange arccos arccosh arcsin arcsinh arctan arctan2 arctanh argcartesian:12+
argcombinations:14+ argmax:a2+ argmin:a2+ argsort:i2+ array_equal backend bit_count bitwise_and bitwise_or bitwise_xor broadcast_arrays
broadcast_fields cartesian:12 categories cbrt ceil centered_sumofsquares:a3 clip cluster+places combinations:14 complex concatenate:02
conjugate copy copysign corr:a4 cos cosh count:a2 count_nonzero:a2 covar:a5 cumprod:i2 cumsum:i2 datetime64 degrees delta_phi describe
difference digamma divide dot drop_none:a2 enforce_type equal erf erfc exp exp2 expm1 exponent fields fill_none:i3 firsts:12 flatten:12
float_power floor floor_divide fmax fmin fmod form forth forth_listing forth_steps fraction from_arrow from_arrow_schema from_avro_file
from_buffers from_categorical from_csv from_dataframe from_feather from_hepmc from_json from_lhe from_npy from_parquet from_raggedtensor
from_rdataframe from_regular:12 from_root from_safetensors from_sheaf full full_like gamma gcd grad greater greater_equal group_by
heaviside histogram hypot imag index_in+ invert is_categorical is_in is_none:02 is_tuple is_valid isclose isfinite isinf isnan jvp
lasts:12 lcm ldexp left_shift len less less_equal lgamma linear_fit:a4 linspace local_index:i2+ log log10 log1p log2 logaddexp logaddexp2
logical_and logical_not logical_or logical_xor mantissa mask match+ materialize matmul max:a2 maximum mean:a3 median:a2
merge_option_of_records:i2 merge_union_of_records:i2 metadata_from_parquet min:a2 minimum moment:a4 multiply named_axis nan_to_none
nan_to_num nanargmax:a2+ nanargmin:a2+ nanmax:a2 nanmean:a3 nanmin:a2 nanprod:a2 nanstd:a4 nansum:a2 nanvar:a4 nbytes ndim nearest+index
negative nest nextafter not_equal num:12 ones ones_like pack pad_none:13 parameters polygamma positive power prod:a2 ptp:a2 quantile:a3 radians
ravel read real reciprocal record remainder reshape reverse:i2 right_shift rint round run_lengths searchsorted+ sign signbit sin
singletons:02 sinh slice softmax:i2 sort:i2 sort_by:i3 spacing sqrt square std:a4 str.capitalize str.center str.count_substring
str.count_substring_regex str.ends_with str.extract_regex str.find_substring+ str.find_substring_regex+ str.index_in+ str.is_alnum
str.is_alpha str.is_ascii str.is_decimal str.is_digit str.is_in str.is_lower str.is_numeric str.is_printable str.is_space str.is_title
str.is_upper str.join str.join_element_wise str.length str.lower str.lpad str.ltrim str.ltrim_whitespace str.match_like
str.match_substring str.match_substring_regex str.repeat str.replace_slice str.replace_substring str.replace_substring_regex str.reverse
str.rpad str.rtrim str.rtrim_whitespace str.slice str.split_pattern str.split_pattern_regex str.split_whitespace str.starts_with
str.swapcase str.title str.to_categorical str.trim str.trim_whitespace str.upper strings_astype structure subtract sum:a2 sumofpowers:a4
sumofsquares:a3 tabulate take:13 tan tanh timedelta64 to_arrow to_arrow_schema to_arrow_table to_avro_file to_backend to_buffers
to_categorical to_csv to_dataframe to_dense to_feather to_json to_list to_npy to_parquet to_parquet_dataset to_parquet_row_groups
to_raggedtensor to_rdataframe to_regular:12 to_root to_safetensors to_sheaf to_string top_k:i3+indices top_k_indices:i3+ top_k_values:i3
transform trigamma trunc unflatten:03 unique:i2 unnest unpack unpack_program unzip validity_error value_and_grad value_counts:i2
values_astype var:a4 where with_attrs with_field with_name with_named_axis with_parameter without_field without_named_axis
without_parameters write zeros zeros_like zip zip_no_broadcast
"""
function published()
    names, all, inside, texts = Symbol[], Any[], Symbol[], Any[]
    for w in split(TABLE)
        m = match(r"^(str\.)?(\w+)(?::(.)(\d))?(?:(\+)(\w*))?$", w)
        push!(m[1] === nothing ? names : inside, Symbol(m[2]))
        push!(m[1] === nothing ? all : texts, Fn(something(m[1], "") * m[2], m[3] === nothing ? ' ' : m[3][1], m[4] === nothing ? 0 : parse(Int, m[4]), m[5] === nothing ? "" : isempty(m[6]) ? "+" : m[6]))
    end
    for (k, v) in Any[:str => Family(inside, texts), :open => reading, :names => names_there, :rest => Rest(), :run => run, :define => define, :kind => kind, :array => array, :here => here,
            :load => load, :save => save, :type => type, :show => show, :needs => needs, :explain => explain, :forget => forget, :session => session, :Session => Session,
            :builder => builder, :close! => close!, :columns => columns, :counts => counts, :dense => dense, :SheafArray => SheafArray, :SheafRecord => SheafRecord,
            :SheafError => SheafError]
        push!(names, k)
        push!(all, v)
    end
    names, all
end

# What sf.@run stands for: the text, and those of your variables that it names.
function running(text)
    parts = text isa AbstractString ? Any[text] : text isa Expr && text.head === :string ? text.args : Any[]
    finds = (:($(esc(Expr(:isdefined, n))) ? $(Pair{Symbol,Any})($(QuoteNode(n)), $(esc(n))) : nothing) for n in Symbol.(used(join((p for p in parts if p isa AbstractString), " , "))))
    :($run_with($(esc(text)), $found_($(finds...))))
end
found_(all...) = Pair{Symbol,Any}[p for p in all if p !== nothing]

# What most sessions do, done once while Julia makes the package ready, so that nobody waits for it again. Without a Java only what
# needs none is made ready.
function rehearsed()
    s = DEFAULT
    try
        v = [(met = 20.5, muon = [(pt = 31.5, eta = 0.5, charge = 1), (pt = 12.25, eta = -1.5, charge = -1)], name = "a"), (met = 7.5, muon = [(pt = 5.5, eta = 0.1, charge = 1)], name = "b")]
        io = IOBuffer()
        for x in (v, [[1.5, 2.5], Float64[]], [1, 2, 3], [1.5, missing], ["a", "b"], Any[1, "a", nothing], [true, false], [[1, 2], [3]], Float32[1, 2], Int32[1, 2],
                UInt8[1, 2], Int8[1], [[1.5, missing]], [1 2; 3 4], [(1, 2.5)], [b"ab"], [Dates.DateTime(2020)], [Dates.Date(2020)], [Dates.Second(1)], [1.5 + 2im])
            foreach(p -> write(io, p), pieces(rows(x), false))
            c = first(opened(IOBuffer(undone(Base64.base64encode(take!(io))))))
            c isa Columns && sprint(Base.show, MIME("text/plain"), c)
            plain(c)
            pieces(c, false)
        end
        b = builder(Vector{@NamedTuple{pt::Float64, charge::Int32}})
        push!(b, [(pt = 1.5, charge = 1)])
        pieces(rows(b), false)
        ev = array(v)
        x, m = array([[1.5, 2.5], Float64[], [7.0]]), ev.muon
        good = m[(m.pt .> 10) .& (abs.(m.eta) .< 2.4)]
        for y in (sum.(good.pt), x .* 2 .+ 1, sqrt.(x) ./ 3, x[1], x[:, 1:1], x[end], maximum.(x), length.(x), sum(x), sum(x, dims = 2), m.pt .^ 2, .!(x .> 2),
                map(q -> sum(q) + 1, x), [length(q) for q in x], filter(q -> length(q) > 0, x), ev[1], ev.name, ifelse.(x .> 2, x, 0.0), x[[1, 3]], sort(x),
                Fn("sum", 'a', 2, "")(x, axis = 1), Fn("combinations", '1', 4, "")(good, 2), Fn("num", '1', 2, "")(x), array([1, missing, 3]), array([1, 2, 3]) .+ 1, x .== 2, x .- x)
            sprint(Base.show, y)
            sprint(Base.show, MIME("text/plain"), y)
            y isa Held && collect(y)
        end
        run("sum(x)", x = x)
        define("Rehearsed(Momentum2D): big = pt > 3")
        total = 0.0
        for e in here(m), q in e
            total += q.pt
        end
        type(x), names_of(s)
    catch
    finally
        close(s)
        s.folder = s.at = ""
        s.asked = s.given = 0
        s.dropped, s.known = String[], Dict{String,String}()
        MADE[] = 0
    end
    nothing
end

end # module Impl

let (names, all) = Impl.published()
    for i in eachindex(names)
        Core.eval(@__MODULE__, Expr(:const, Expr(:(=), names[i], QuoteNode(all[i]))))
    end
end

"""Statements of Sheaf's language, which know the variables of Julia where they are written: sf.@run "sum(x * w, axis=1)"."""
macro run(text)
    Impl.running(text)
end

ccall(:jl_generating_output, Cint, ()) == 1 && Impl.rehearsed()

end # module SphereSheafCore
