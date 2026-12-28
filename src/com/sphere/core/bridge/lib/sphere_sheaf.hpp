// sphere_sheaf.hpp -- Sheaf for C++: arrays whose elements may be anything, lists of any length, records, texts. Header only,
// C++17, nothing to link.
//
//   #include "sphere_sheaf.hpp"
//   namespace sf = sphere::sheaf;
//
//   sf::Session s;
//   s.open("ev", "events.root");                                       // any file of events or columns; nothing is read yet
//   const sf::Array ht = s.run("sum(ev.muon.pt[ev.muon.pt > 20], axis=1)");
//   std::vector<double> v = ht.as<std::vector<double>>();              // only now is anything read or computed
//   for (const auto e : s.run("ev.muon")) std::cout << e << "\n";      // elements know what they are
//
//   struct Muon { double pt, eta; int charge; };
//   SHEAF_RECORD(Muon, pt, eta, charge)
//   for (const std::vector<Muon>& mu : s.run("ev.muon").each<std::vector<Muon>>()) ...   // or are what you say they are
//   sf::Array x = s.array(std::vector<std::vector<Muon>>{...});        // and back; x["pt"] > 20, x[x["pt"] > 20], x.call("num")
//
// The arrays stay in Sphere.jar, in a Java process that a session starts when it is first used and that ends with it: an Array
// is a name for one. What is wrong is said by the line that is wrong (an sf::Error), the numbers wait until somebody looks at
// them, and a whole computation is then done in one pass by all processors. The language is that of ':sheaf' in Sphere, and
// every function of ':sheaf list' is there: x.call("combinations", 2), sf::arg("axis") = 1 being an argument with a name.
//
// Without any Java, sf::load(path) reads the arrays that ':sheaf write x to x.safetensors' keeps, and sf::save writes them:
// sf::Column<T> grows such an array a value at a time. Every program Sphere starts finds this header on CPLUS_INCLUDE_PATH and
// ROOT_INCLUDE_PATH; elsewhere, copy it and set SPHERE_HOME to Sphere's folder. SPHERE_SHEAF_MEMORY=4g gives Java that much
// memory, SPHERE_SHEAF_JAVA says which java is started.
#ifndef SPHERE_SHEAF_HPP
#define SPHERE_SHEAF_HPP

#if (defined(_MSVC_LANG) && _MSVC_LANG < 201703L) || (!defined(_MSVC_LANG) && __cplusplus < 201703L)
#error "sphere_sheaf.hpp needs C++17 or newer: give this compiler -std=c++17 (or a later standard)"
#endif

#ifdef _MSC_VER
#pragma warning(push)
#pragma warning(disable : 4127 4244 4459 4702 4996)
#endif

#include <algorithm>
#include <array>
#include <chrono>
#include <cmath>
#include <complex>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <fstream>
#include <functional>
#include <initializer_list>
#include <iomanip>
#include <iterator>
#include <limits>
#include <map>
#include <memory>
#include <mutex>
#include <optional>
#include <ostream>
#include <sstream>
#include <stdexcept>
#include <string>
#include <tuple>
#include <type_traits>
#include <utility>
#include <variant>
#include <vector>

#ifdef _WIN32
#include <direct.h>
#include <fcntl.h>
#include <io.h>
#include <wchar.h>
#else
#include <cerrno>
#include <fcntl.h>
#include <signal.h>
#include <sys/stat.h>
#include <sys/types.h>
#include <sys/wait.h>
#include <unistd.h>
#endif

namespace sphere {
namespace sheaf {

/** What Sheaf says when something cannot be done; kind() is value, index, file, arithmetic or process. */
class Error : public std::runtime_error {
public:
    explicit Error(const std::string& what, std::string kind = "value") : std::runtime_error(what), kind_(std::move(kind)) {}
    const std::string& kind() const { return kind_; }

private:
    std::string kind_;
};

namespace detail {

// ---------------------------------------------------------------------------------------------------------------------
// JSON, as much of it as questions and answers need
// ---------------------------------------------------------------------------------------------------------------------

class Json {
public:
    enum Sort { NONE, BOOL, NUMBER, TEXT, LIST, RECORD };
    Sort sort = NONE;
    double number = 0;
    std::string text;                                    // of a text, or a number as it is written
    std::vector<Json> list;                              // of a list, or the values of a record
    std::vector<std::string> names;

    static Json parse(const std::string& s) {
        std::size_t at = 0;
        Json j = value(s, at);
        blank(s, at);
        if (at != s.size()) throw Error("an answer that is no JSON: " + s.substr(0, 200), "process");
        return j;
    }

    const Json* find(const std::string& name) const {
        for (std::size_t i = 0; i < names.size(); i++)
            if (names[i] == name) return &list[i];
        return nullptr;
    }

    const Json& operator[](const std::string& name) const {
        const Json* j = find(name);
        if (!j) throw Error("nothing is said of " + name, "process");
        return *j;
    }

    bool truth() const { return sort == BOOL && number != 0; }
    std::int64_t whole() const { return sort == TEXT || sort == NUMBER ? std::strtoll(text.c_str(), nullptr, 10) : 0; }

    static std::string quoted(const std::string& s) {
        std::string out = "\"";
        for (const char c : s) {
            if (c == '"' || c == '\\') {
                out += '\\';
                out += c;
            } else if (static_cast<unsigned char>(c) < 0x20) {
                char b[8];
                std::snprintf(b, sizeof b, "\\u%04x", c);
                out += b;
            } else {
                out += c;
            }
        }
        return out + "\"";
    }

private:
    static void blank(const std::string& s, std::size_t& at) {
        while (at < s.size() && (s[at] == ' ' || s[at] == '\n' || s[at] == '\t' || s[at] == '\r')) at++;
    }

    static void utf8(std::string& out, unsigned c) {
        if (c < 0x80) {
            out += static_cast<char>(c);
        } else if (c < 0x800) {
            out += static_cast<char>(0xC0 | c >> 6);
            out += static_cast<char>(0x80 | (c & 0x3F));
        } else if (c < 0x10000) {
            out += static_cast<char>(0xE0 | c >> 12);
            out += static_cast<char>(0x80 | (c >> 6 & 0x3F));
            out += static_cast<char>(0x80 | (c & 0x3F));
        } else {
            out += static_cast<char>(0xF0 | c >> 18);
            out += static_cast<char>(0x80 | (c >> 12 & 0x3F));
            out += static_cast<char>(0x80 | (c >> 6 & 0x3F));
            out += static_cast<char>(0x80 | (c & 0x3F));
        }
    }

    static std::string string(const std::string& s, std::size_t& at) {
        std::string out;
        for (at++; at < s.size() && s[at] != '"'; at++) {
            if (s[at] != '\\') {
                out += s[at];
                continue;
            }
            const char c = s[++at];
            if (c == 'u') {
                unsigned u = static_cast<unsigned>(std::strtoul(s.substr(at + 1, 4).c_str(), nullptr, 16));
                at += 4;
                if (u >= 0xD800 && u < 0xDC00 && s.compare(at + 1, 2, "\\u") == 0) {
                    u = 0x10000 + ((u - 0xD800) << 10) + (static_cast<unsigned>(std::strtoul(s.substr(at + 3, 4).c_str(), nullptr, 16)) - 0xDC00);
                    at += 6;
                }
                utf8(out, u);
            } else {
                out += c == 'n' ? '\n' : c == 't' ? '\t' : c == 'r' ? '\r' : c == 'b' ? '\b' : c == 'f' ? '\f' : c;
            }
        }
        at++;
        return out;
    }

    static Json value(const std::string& s, std::size_t& at) {
        blank(s, at);
        Json j;
        if (at >= s.size()) throw Error("an answer that ends too early: " + s.substr(0, 200), "process");
        const char c = s[at];
        if (c == '{') {
            j.sort = RECORD;
            for (at++;;) {
                blank(s, at);
                if (s[at] == '}') break;
                j.names.push_back(string(s, at));
                blank(s, at);
                at++;
                j.list.push_back(value(s, at));
                blank(s, at);
                if (s[at] == ',') at++;
            }
            at++;
        } else if (c == '[') {
            j.sort = LIST;
            for (at++;;) {
                blank(s, at);
                if (s[at] == ']') break;
                j.list.push_back(value(s, at));
                blank(s, at);
                if (s[at] == ',') at++;
            }
            at++;
        } else if (c == '"') {
            j.sort = TEXT;
            j.text = string(s, at);
        } else {
            const std::size_t from = at;
            while (at < s.size() && std::strchr(",]} \n\t\r", s[at]) == nullptr) at++;
            j.text = s.substr(from, at - from);
            if (j.text == "true" || j.text == "false") {
                j.sort = BOOL;
                j.number = j.text == "true";
            } else if (j.text != "null") {
                j.sort = NUMBER;
                j.number = j.text == "NaN" ? std::numeric_limits<double>::quiet_NaN() : j.text == "Infinity" ? std::numeric_limits<double>::infinity()
                    : j.text == "-Infinity" ? -std::numeric_limits<double>::infinity() : std::strtod(j.text.c_str(), nullptr);
            }
        }
        return j;
    }
};

inline std::string base64(const std::string& b) {
    static const char* const digits = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
    std::string out;
    out.reserve((b.size() + 2) / 3 * 4);
    for (std::size_t i = 0; i < b.size(); i += 3) {
        const unsigned v = static_cast<unsigned char>(b[i]) << 16 | (i + 1 < b.size() ? static_cast<unsigned char>(b[i + 1]) << 8 : 0)
            | (i + 2 < b.size() ? static_cast<unsigned char>(b[i + 2]) : 0);
        out += digits[v >> 18];
        out += digits[v >> 12 & 63];
        out += i + 1 < b.size() ? digits[v >> 6 & 63] : '=';
        out += i + 2 < b.size() ? digits[v & 63] : '=';
    }
    return out;
}

inline std::string unbase64(const std::string& s) {
    std::string out;
    out.reserve(s.size() / 4 * 3);
    unsigned v = 0;
    int bits = 0;
    for (const char c : s) {
        const int d = c >= 'A' && c <= 'Z' ? c - 'A' : c >= 'a' && c <= 'z' ? c - 'a' + 26 : c >= '0' && c <= '9' ? c - '0' + 52 : c == '+' ? 62 : c == '/' ? 63 : -1;
        if (d < 0) break;
        v = v << 6 | static_cast<unsigned>(d);
        bits += 6;
        if (bits >= 8) {
            bits -= 8;
            out += static_cast<char>(v >> bits & 0xFF);
        }
    }
    return out;
}

// ---------------------------------------------------------------------------------------------------------------------
// Types of numbers
// ---------------------------------------------------------------------------------------------------------------------

/** Sixteen bits of a real number. */
struct Half {
    std::uint16_t bits;
    operator float() const {
        const int e = bits >> 10 & 31, m = bits & 1023;
        const float v = e == 31 ? (m ? std::numeric_limits<float>::quiet_NaN() : std::numeric_limits<float>::infinity())
            : e ? std::ldexp(static_cast<float>(m + 1024), e - 25) : std::ldexp(static_cast<float>(m), -24);
        return bits >> 15 ? -v : v;
    }
};

enum class Number { BOOL, I8, U8, I16, U16, I32, U32, I64, U64, F16, F32, F64, C64, C128 };

inline Number number_of(const std::string& name) {
    static const std::map<std::string, Number> all = {{"bool", Number::BOOL}, {"int8", Number::I8}, {"uint8", Number::U8}, {"int16", Number::I16},
        {"uint16", Number::U16}, {"int32", Number::I32}, {"uint32", Number::U32}, {"int64", Number::I64}, {"uint64", Number::U64}, {"float16", Number::F16},
        {"float32", Number::F32}, {"float64", Number::F64}, {"complex64", Number::C64}, {"complex128", Number::C128}};
    if (name.rfind("datetime64", 0) == 0 || name.rfind("timedelta64", 0) == 0) return Number::I64;
    const auto e = all.find(name);
    if (e == all.end()) throw Error("numbers of a type that is not known here: " + name);
    return e->second;
}

template <class T> struct Is { using type = T; };

/** Calls f with the type of C++ that such numbers are of. */
template <class F> auto typed(Number n, F&& f) {
    switch (n) {
        case Number::BOOL: return f(Is<bool>());
        case Number::I8: return f(Is<std::int8_t>());
        case Number::U8: return f(Is<std::uint8_t>());
        case Number::I16: return f(Is<std::int16_t>());
        case Number::U16: return f(Is<std::uint16_t>());
        case Number::I32: return f(Is<std::int32_t>());
        case Number::U32: return f(Is<std::uint32_t>());
        case Number::I64: return f(Is<std::int64_t>());
        case Number::U64: return f(Is<std::uint64_t>());
        case Number::F16: return f(Is<Half>());
        case Number::F32: return f(Is<float>());
        case Number::F64: return f(Is<double>());
        case Number::C64: return f(Is<std::complex<float>>());
        default: return f(Is<std::complex<double>>());
    }
}

template <class T> struct is_complex : std::false_type {};
template <class T> struct is_complex<std::complex<T>> : std::true_type {};

template <class T> constexpr const char* name_of() {
    if constexpr (std::is_same_v<T, bool>) return "bool";
    else if constexpr (is_complex<T>::value) return sizeof(T) == 8 ? "complex64" : "complex128";
    else if constexpr (std::is_floating_point_v<T>) return sizeof(T) == 4 ? "float32" : "float64";
    else if constexpr (sizeof(T) == 1) return std::is_signed_v<T> ? "int8" : "uint8";
    else if constexpr (sizeof(T) == 2) return std::is_signed_v<T> ? "int16" : "uint16";
    else if constexpr (sizeof(T) == 4) return std::is_signed_v<T> ? "int32" : "uint32";
    else return std::is_signed_v<T> ? "int64" : "uint64";
}

/** A number as another type, or an error when that type has not got it. */
template <class T, class S> T converted(S v) {
    if constexpr (std::is_same_v<T, S>) {
        return v;
    } else if constexpr (is_complex<T>::value) {
        using R = typename T::value_type;
        if constexpr (is_complex<S>::value) return T(static_cast<R>(v.real()), static_cast<R>(v.imag()));
        else return T(converted<R>(v));
    } else if constexpr (is_complex<S>::value) {
        throw Error("complex numbers are read as std::complex");
    } else if constexpr (std::is_same_v<S, Half>) {
        return converted<T>(static_cast<float>(v));
    } else if constexpr (std::is_floating_point_v<T>) {
        return static_cast<T>(v);
    } else if constexpr (std::is_same_v<T, bool>) {
        return v != 0;
    } else {
        if constexpr (std::is_floating_point_v<S>) {
            throw Error(std::string("real numbers would be cut in ") + name_of<T>());
        } else {
            const T out = static_cast<T>(v);
            if (static_cast<S>(out) != v || (out < T(0)) != (v < S(0))) throw Error(std::to_string(v) + " does not fit in " + name_of<T>());
            return out;
        }
    }
}

// ---------------------------------------------------------------------------------------------------------------------
// Arrays as a tree of columns
// ---------------------------------------------------------------------------------------------------------------------

struct Tree {
    enum Sort { NOTHING, NUMBERS, TEXT, BYTES, LISTS, FIXED, MAYBE, CODED, RECORD, TUPLE, KINDS };
    Sort sort = NOTHING;
    std::int64_t n = 0;
    Number number = Number::F64;
    std::string primitive;
    const char* data = nullptr;
    const std::int32_t* starts = nullptr;                // of lists: where they begin, and one further where they end
    const std::int32_t* index = nullptr;
    const std::int8_t* tags = nullptr;
    std::int64_t size = 0;
    std::vector<std::string> names;
    std::string kind;                                    // what records are called
    std::vector<std::shared_ptr<const Tree>> contents;
    std::shared_ptr<const std::string> bytes;            // what all of it points into

    const Tree& content() const { return *contents[0]; }

    int place(const std::string& name) const {
        for (std::size_t i = 0; i < names.size(); i++)
            if (names[i] == name) return static_cast<int>(i);
        return -1;
    }

    /** The elements of a list, as places in what the lists are made of. */
    std::pair<std::int64_t, std::int64_t> range(std::int64_t i) const {
        return sort == FIXED ? std::make_pair(i * size, (i + 1) * size) : std::make_pair<std::int64_t, std::int64_t>(starts[i], starts[i + 1]);
    }

    /** The type of an element, in the language of types. */
    std::string said() const {
        std::string all;
        for (std::size_t i = 0; sort >= RECORD && i < contents.size(); i++) all += (i ? ", " : "") + (sort == RECORD ? names[i] + ": " : "") + contents[i]->said();
        switch (sort) {
            case NOTHING: return "unknown";
            case NUMBERS: return primitive;
            case TEXT: return "string";
            case BYTES: return "bytes";
            case LISTS: return "var * " + content().said();
            case FIXED: return std::to_string(size) + " * " + content().said();
            case MAYBE: return content().sort == LISTS || content().sort == FIXED ? "option[" + content().said() + "]" : "?" + content().said();
            case CODED: return "categorical[type=" + content().said() + "]";
            case TUPLE: return "(" + all + ")";
            case KINDS: return "union[" + all + "]";
            default: return kind.empty() ? "{" + all + "}" : kind + "[" + all + "]";
        }
    }
};

using Branch = std::shared_ptr<const Tree>;

struct Opened {
    Branch tree;
    bool single = false;
};

/** An array from the bytes it travels in: the description of its nodes among the notes of a file of tensors. */
class Opening {
public:
    static Opened of(std::string bytes) {
        Opening o;
        o.bytes_ = std::make_shared<const std::string>(std::move(bytes));
        const std::string& b = *o.bytes_;
        std::uint64_t size = 0;
        if (b.size() >= 8) std::memcpy(&size, b.data(), 8);
        if (size < 2 || size > b.size() - 8) throw Error("not a file of arrays", "file");
        o.head_ = Json::parse(b.substr(8, static_cast<std::size_t>(size)));
        o.base_ = 8 + static_cast<std::size_t>(size);
        const Json* said = o.head_.find("__metadata__");
        const Json* form = said ? said->find("form") : nullptr;
        if (!form) throw Error("a file of tensors, not of an array of Sheaf: read it with Session::open", "file");
        Opened out;
        out.tree = o.tree(Json::parse(form->text), (*said)["length"].whole());
        out.single = said->find("single") != nullptr;
        return out;
    }

private:
    std::shared_ptr<const std::string> bytes_;
    Json head_;
    std::size_t base_ = 0;

    template <class T> const T* buffer(const Json& form, const char* attribute, std::int64_t n) const {
        const std::string name = form["form_key"].text + "-" + attribute;
        const Json& t = head_[name];
        const std::int64_t from = t["data_offsets"].list[0].whole(), to = t["data_offsets"].list[1].whole();
        if (from < 0 || to < from || base_ + static_cast<std::size_t>(to) > bytes_->size() || to - from < n * static_cast<std::int64_t>(sizeof(T)))
            throw Error("buffer " + name + " is shorter than it should be", "file");
        return reinterpret_cast<const T*>(bytes_->data() + base_ + from);
    }

    Branch tree(const Json& form, std::int64_t n) const {
        auto t = std::make_shared<Tree>();
        t->n = n;
        t->bytes = bytes_;
        const std::string& kind = form["class"].text;
        const Json* meta = form.find("parameters");
        const Json* array = meta ? meta->find("__array__") : nullptr;
        const std::string what = array ? array->text : "";
        if (kind == "NumpyArray") {
            t->sort = Tree::NUMBERS;
            t->primitive = form["primitive"].text;
            t->number = number_of(t->primitive);
            t->data = buffer<char>(form, "data", n * typed(t->number, [](auto k) { return static_cast<std::int64_t>(sizeof(typename decltype(k)::type)); }));
        } else if (kind == "ListOffsetArray") {
            t->starts = buffer<std::int32_t>(form, "offsets", n + 1);
            const Branch c = tree(form["content"], t->starts[n]);
            if (what == "string" || what == "bytestring") {
                t->sort = what == "string" ? Tree::TEXT : Tree::BYTES;
                t->data = c->data;
            } else {
                t->sort = Tree::LISTS;
                t->contents.push_back(c);
            }
        } else if (kind == "RegularArray") {
            t->sort = Tree::FIXED;
            t->size = form["size"].whole();
            t->contents.push_back(tree(form["content"], n * t->size));
        } else if (kind == "IndexedOptionArray" || kind == "IndexedArray") {
            t->sort = kind == "IndexedArray" ? Tree::CODED : Tree::MAYBE;
            t->index = buffer<std::int32_t>(form, "index", n);
            t->contents.push_back(tree(form["content"], most(t->index, n)));
        } else if (kind == "UnmaskedArray") {
            return tree(form["content"], n);
        } else if (kind == "UnionArray") {
            t->sort = Tree::KINDS;
            t->tags = buffer<std::int8_t>(form, "tags", n);
            t->index = buffer<std::int32_t>(form, "index", n);
            const auto& c = form["contents"].list;
            for (std::size_t k = 0; k < c.size(); k++) {
                std::int64_t m = 0;
                for (std::int64_t i = 0; i < n; i++)
                    if (t->tags[i] == static_cast<std::int8_t>(k)) m = std::max<std::int64_t>(m, t->index[i] + 1);
                t->contents.push_back(tree(c[k], m));
            }
        } else if (kind == "RecordArray") {
            const Json& names = form["fields"];
            t->sort = names.sort == Json::LIST ? Tree::RECORD : Tree::TUPLE;
            for (const auto& c : form["contents"].list) {
                t->names.push_back(names.sort == Json::LIST ? names.list[t->contents.size()].text : std::to_string(t->contents.size()));
                t->contents.push_back(tree(c, n));
            }
            const Json* called = meta ? meta->find("__record__") : nullptr;
            t->kind = called ? called->text : "";
        } else if (kind != "EmptyArray") {
            throw Error("a node that is not known here: " + kind, "file");
        }
        return t;
    }

    static std::int64_t most(const std::int32_t* index, std::int64_t n) {
        std::int64_t m = 0;
        for (std::int64_t i = 0; i < n; i++) m = std::max<std::int64_t>(m, index[i] + 1);
        return m;
    }
};

/** Goes from an element to where it is: past what may be missing, codes, and which of several types it is of. */
inline bool reach(const Tree*& t, std::int64_t& i) {
    for (;;) {
        if (t->sort == Tree::MAYBE || t->sort == Tree::CODED) {
            i = t->index[i];
            if (i < 0) return false;
            t = t->contents[0].get();
        } else if (t->sort == Tree::KINDS) {
            const Tree* c = t->contents[static_cast<std::size_t>(t->tags[i])].get();
            i = t->index[i];
            t = c;
        } else {
            return true;
        }
    }
}

template <class T, class = void> struct has_push : std::false_type {};
template <class T> struct has_push<T, std::void_t<typename T::value_type, decltype(std::declval<T&>().push_back(std::declval<typename T::value_type>()))>>
    : std::bool_constant<!std::is_same_v<T, std::string>> {};
template <class T, class = void> struct has_data : std::false_type {};
template <class T> struct has_data<T, std::void_t<decltype(std::declval<T&>().data()), decltype(std::declval<T&>().resize(1))>> : std::true_type {};

}  // namespace detail

// ---------------------------------------------------------------------------------------------------------------------
// Structures of yours as records
// ---------------------------------------------------------------------------------------------------------------------

/** What SHEAF_RECORD says of a structure: the names of its members and where they are. */
template <class T> struct Members {
    static constexpr bool known = false;
};

}  // namespace sheaf
}  // namespace sphere

#define SHEAF_EXPAND(x) x
#define SHEAF_AT_1(f, a, x) f(a, x)
#define SHEAF_AT_2(f, a, x, ...) f(a, x), SHEAF_EXPAND(SHEAF_AT_1(f, a, __VA_ARGS__))
#define SHEAF_AT_3(f, a, x, ...) f(a, x), SHEAF_EXPAND(SHEAF_AT_2(f, a, __VA_ARGS__))
#define SHEAF_AT_4(f, a, x, ...) f(a, x), SHEAF_EXPAND(SHEAF_AT_3(f, a, __VA_ARGS__))
#define SHEAF_AT_5(f, a, x, ...) f(a, x), SHEAF_EXPAND(SHEAF_AT_4(f, a, __VA_ARGS__))
#define SHEAF_AT_6(f, a, x, ...) f(a, x), SHEAF_EXPAND(SHEAF_AT_5(f, a, __VA_ARGS__))
#define SHEAF_AT_7(f, a, x, ...) f(a, x), SHEAF_EXPAND(SHEAF_AT_6(f, a, __VA_ARGS__))
#define SHEAF_AT_8(f, a, x, ...) f(a, x), SHEAF_EXPAND(SHEAF_AT_7(f, a, __VA_ARGS__))
#define SHEAF_AT_9(f, a, x, ...) f(a, x), SHEAF_EXPAND(SHEAF_AT_8(f, a, __VA_ARGS__))
#define SHEAF_AT_10(f, a, x, ...) f(a, x), SHEAF_EXPAND(SHEAF_AT_9(f, a, __VA_ARGS__))
#define SHEAF_AT_11(f, a, x, ...) f(a, x), SHEAF_EXPAND(SHEAF_AT_10(f, a, __VA_ARGS__))
#define SHEAF_AT_12(f, a, x, ...) f(a, x), SHEAF_EXPAND(SHEAF_AT_11(f, a, __VA_ARGS__))
#define SHEAF_AT_13(f, a, x, ...) f(a, x), SHEAF_EXPAND(SHEAF_AT_12(f, a, __VA_ARGS__))
#define SHEAF_AT_14(f, a, x, ...) f(a, x), SHEAF_EXPAND(SHEAF_AT_13(f, a, __VA_ARGS__))
#define SHEAF_AT_15(f, a, x, ...) f(a, x), SHEAF_EXPAND(SHEAF_AT_14(f, a, __VA_ARGS__))
#define SHEAF_AT_16(f, a, x, ...) f(a, x), SHEAF_EXPAND(SHEAF_AT_15(f, a, __VA_ARGS__))
#define SHEAF_AT_17(f, a, x, ...) f(a, x), SHEAF_EXPAND(SHEAF_AT_16(f, a, __VA_ARGS__))
#define SHEAF_AT_18(f, a, x, ...) f(a, x), SHEAF_EXPAND(SHEAF_AT_17(f, a, __VA_ARGS__))
#define SHEAF_AT_19(f, a, x, ...) f(a, x), SHEAF_EXPAND(SHEAF_AT_18(f, a, __VA_ARGS__))
#define SHEAF_AT_20(f, a, x, ...) f(a, x), SHEAF_EXPAND(SHEAF_AT_19(f, a, __VA_ARGS__))
#define SHEAF_AT_21(f, a, x, ...) f(a, x), SHEAF_EXPAND(SHEAF_AT_20(f, a, __VA_ARGS__))
#define SHEAF_AT_22(f, a, x, ...) f(a, x), SHEAF_EXPAND(SHEAF_AT_21(f, a, __VA_ARGS__))
#define SHEAF_AT_23(f, a, x, ...) f(a, x), SHEAF_EXPAND(SHEAF_AT_22(f, a, __VA_ARGS__))
#define SHEAF_AT_24(f, a, x, ...) f(a, x), SHEAF_EXPAND(SHEAF_AT_23(f, a, __VA_ARGS__))
#define SHEAF_MANY(_1, _2, _3, _4, _5, _6, _7, _8, _9, _10, _11, _12, _13, _14, _15, _16, _17, _18, _19, _20, _21, _22, _23, _24, name, ...) name
#define SHEAF_EACH(f, a, ...)                                                                                                                              \
    SHEAF_EXPAND(SHEAF_MANY(__VA_ARGS__, SHEAF_AT_24, SHEAF_AT_23, SHEAF_AT_22, SHEAF_AT_21, SHEAF_AT_20, SHEAF_AT_19, SHEAF_AT_18, SHEAF_AT_17,             \
        SHEAF_AT_16, SHEAF_AT_15, SHEAF_AT_14, SHEAF_AT_13, SHEAF_AT_12, SHEAF_AT_11, SHEAF_AT_10, SHEAF_AT_9, SHEAF_AT_8, SHEAF_AT_7, SHEAF_AT_6,           \
        SHEAF_AT_5, SHEAF_AT_4, SHEAF_AT_3, SHEAF_AT_2, SHEAF_AT_1, )(f, a, __VA_ARGS__))
#define SHEAF_NAME(T, m) #m
#define SHEAF_MEMBER(T, m) &T::m

/** Makes a structure a record of its members, up to 24 of them; written outside of any namespace. */
#define SHEAF_RECORD(T, ...) SHEAF_RECORD_AS("", T, __VA_ARGS__)
/** The same, records of a name knowing what Sheaf's kinds of that name know: SHEAF_RECORD_AS("Momentum4D", Muon, pt, eta, phi, mass). */
#define SHEAF_RECORD_AS(called, T, ...)                                                                                                                    \
    template <> struct sphere::sheaf::Members<T> {                                                                                                         \
        static constexpr bool known = true;                                                                                                                \
        static constexpr const char* name() { return called; }                                                                                             \
        static constexpr auto all() { return std::make_tuple(SHEAF_EACH(SHEAF_MEMBER, T, __VA_ARGS__)); }                                                   \
        static const char* const* names() {                                                                                                                \
            static const char* const all[] = {SHEAF_EACH(SHEAF_NAME, T, __VA_ARGS__)};                                                                      \
            return all;                                                                                                                                    \
        }                                                                                                                                                  \
    };

namespace sphere {
namespace sheaf {

class Element;
template <class T> class Each;

namespace detail {

// ---------------------------------------------------------------------------------------------------------------------
// Dates
// ---------------------------------------------------------------------------------------------------------------------

/** How long the count of one of numpy's units is: num / den seconds, or months. */
struct Unit {
    std::int64_t num = 1, den = 1;
    int months = 0;

    static Unit of(const std::string& primitive) {
        const std::size_t a = primitive.find('['), b = primitive.find(']');
        std::string u = a == std::string::npos ? "s" : primitive.substr(a + 1, b - a - 1);
        std::size_t k = 0;
        while (k < u.size() && u[k] >= '0' && u[k] <= '9') k++;
        const std::int64_t many = k ? std::strtoll(u.c_str(), nullptr, 10) : 1;
        u = u.substr(k);
        Unit x;
        if (u == "Y" || u == "M") x.months = u == "Y" ? 12 : 1;
        else if (u == "W" || u == "D" || u == "h" || u == "m") x.num = u == "W" ? 604800 : u == "D" ? 86400 : u == "h" ? 3600 : 60;
        else for (const char* const* p = std::begin(PARTS); p != std::end(PARTS) && u != *p; p++) x.den *= 1000;
        x.num *= many;
        return x;
    }

    static constexpr const char* const PARTS[] = {"s", "ms", "us", "ns", "ps", "fs", "as"};
};

inline std::int64_t floored(std::int64_t a, std::int64_t b) { return a / b - (a % b < 0); }

/** Days since 1970 of the first of a month, months counted from January 1970: years begin in March, so that leap days end them. */
inline std::int64_t days_of(std::int64_t month) {
    const std::int64_t m = month + 1970 * 12 - 2, y = floored(m, 12), k = m - y * 12;
    return y * 365 + floored(y, 4) - floored(y, 100) + floored(y, 400) + (153 * k + 2) / 5 - 719468;
}

inline std::string date(std::int64_t v, const Unit& u) {
    std::int64_t day = 0, second = 0, part = 0;
    if (!u.months) {
        const std::int64_t s = u.den > 1 ? floored(v, u.den) : v * u.num;
        part = u.den > 1 ? v - s * u.den : 0;
        day = floored(s, 86400);
        second = s - day * 86400;
    }
    std::int64_t month = u.months ? v * u.months : floored(day * 12, 365);
    while (!u.months && days_of(month) > day) month--;
    while (!u.months && days_of(month + 1) <= day) month++;
    const std::int64_t year = 1970 + floored(month, 12);
    char b[80];
    int n = std::snprintf(b, sizeof b, "%04lld", static_cast<long long>(year));
    if (u.months != 12) n += std::snprintf(b + n, sizeof b - n, "-%02d", static_cast<int>(month - (year - 1970) * 12 + 1));
    if (!u.months) n += std::snprintf(b + n, sizeof b - n, "-%02d", static_cast<int>(day - days_of(month) + 1));
    if (!u.months && (u.num < 86400 || u.num % 86400))
        n += std::snprintf(b + n, sizeof b - n, "T%02d:%02d:%02d", static_cast<int>(second / 3600), static_cast<int>(second / 60 % 60), static_cast<int>(second % 60));
    if (u.den > 1) {
        int digits = 0;
        for (std::int64_t d = u.den; d > 1; d /= 10) digits++;
        std::snprintf(b + n, sizeof b - n, ".%0*lld", digits, static_cast<long long>(part));
    }
    return b;
}

// ---------------------------------------------------------------------------------------------------------------------
// Elements as text
// ---------------------------------------------------------------------------------------------------------------------

/** The shortest digits that are this number again. */
inline std::string digits(double v, bool narrow) {
    if (v != v) return "NaN";
    if (std::isinf(v)) return v > 0 ? "Infinity" : "-Infinity";
    char b[40];
    for (int p = narrow ? 6 : 15;; p++) {
        std::snprintf(b, sizeof b, "%.*g", p, v);
        if (p == (narrow ? 9 : 17) || (narrow ? std::strtof(b, nullptr) == static_cast<float>(v) : std::strtod(b, nullptr) == v)) break;
    }
    return std::strpbrk(b, ".e") ? b : std::string(b) + ".0";
}

inline void print(std::ostream& out, const Tree* t, std::int64_t i) {
    if (!reach(t, i)) {
        out << "null";
        return;
    }
    switch (t->sort) {
        case Tree::NUMBERS:
            if (t->primitive.rfind("datetime64", 0) == 0) {
                const std::int64_t v = reinterpret_cast<const std::int64_t*>(t->data)[i];
                out << (v == (std::numeric_limits<std::int64_t>::min)() ? "null" : '"' + date(v, Unit::of(t->primitive)) + '"');
                return;
            }
            typed(t->number, [&](auto k) {
                using S = typename decltype(k)::type;
                const S v = reinterpret_cast<const S*>(t->data)[i];
                if constexpr (std::is_same_v<S, bool>) out << (v ? "true" : "false");
                else if constexpr (is_complex<S>::value) out << "{\"real\": " << digits(v.real(), sizeof(S) == 8) << ", \"imag\": " << digits(v.imag(), sizeof(S) == 8) << "}";
                else if constexpr (std::is_same_v<S, Half> || std::is_floating_point_v<S>) out << digits(static_cast<double>(static_cast<std::conditional_t<std::is_same_v<S, Half>, float, S>>(v)), sizeof(S) < 8);
                else out << std::to_string(v);
            });
            return;
        case Tree::TEXT:
        case Tree::BYTES: {
            const std::string s(t->data + t->starts[i], t->data + t->starts[i + 1]);
            out << (t->sort == Tree::BYTES ? "b" : "") << Json::quoted(s);
            return;
        }
        case Tree::LISTS:
        case Tree::FIXED: {
            const auto r = t->range(i);
            out << "[";
            for (std::int64_t k = r.first; k < r.second; k++) {
                if (k > r.first) out << ", ";
                print(out, t->contents[0].get(), k);
            }
            out << "]";
            return;
        }
        default:
            out << (t->sort == Tree::TUPLE ? "(" : "{");
            for (std::size_t k = 0; k < t->contents.size(); k++) {
                if (k) out << ", ";
                if (t->sort == Tree::RECORD) out << Json::quoted(t->names[k]) << ": ";
                print(out, t->contents[k].get(), i);
            }
            out << (t->sort == Tree::TUPLE ? ")" : "}");
    }
}

/** A field of all records in a tree, inside of the lists they are in. */
inline Branch field(const Branch& t, const std::string& name) {
    if (t->sort == Tree::RECORD || t->sort == Tree::TUPLE) {
        const int k = t->place(name);
        if (k >= 0) return t->contents[static_cast<std::size_t>(k)];
        const std::size_t dot = name.find('.');
        if (dot != std::string::npos && t->place(name.substr(0, dot)) >= 0) return field(field(t, name.substr(0, dot)), name.substr(dot + 1));
        std::string all;
        for (const auto& n : t->names) all += (all.empty() ? "" : ", ") + n;
        throw Error("no field '" + name + "': there are " + all);
    }
    if (t->contents.empty()) throw Error("no field '" + name + "' in " + t->said());
    const auto out = std::make_shared<Tree>(*t);
    for (auto& c : out->contents) c = field(c, name);
    return out;
}

}  // namespace detail

// ---------------------------------------------------------------------------------------------------------------------
// Elements
// ---------------------------------------------------------------------------------------------------------------------

/**
 * An element of an array that is here: a number, a text, a record, or a list of others, as an array as a whole is. A number is
 * used as one (e["pt"] > 20); as<T>() and each<T>() make any type of a program of it.
 */
class Element {
public:
    class Iterator {
    public:
        using iterator_category = std::input_iterator_tag;
        using value_type = Element;
        using difference_type = std::ptrdiff_t;
        using pointer = const Element*;
        using reference = Element;
        Iterator(detail::Branch tree, std::int64_t at) : tree_(std::move(tree)), at_(at) {}
        Element operator*() const;
        Iterator& operator++() {
            at_++;
            return *this;
        }
        Iterator operator++(int) {
            Iterator was = *this;
            at_++;
            return was;
        }
        bool operator==(const Iterator& o) const { return at_ == o.at_; }
        bool operator!=(const Iterator& o) const { return at_ != o.at_; }

    private:
        detail::Branch tree_;
        std::int64_t at_;
    };

    Element() = default;
    Element(detail::Branch tree, std::int64_t at) : tree_(std::move(tree)), at_(at) {
        const detail::Tree* t = tree_.get();
        if (t && !detail::reach(t, at_)) tree_ = nullptr;
        else if (t != tree_.get()) tree_ = detail::Branch(tree_, t);
    }

    bool missing() const { return !tree_; }
    double number() const { return as<double>(); }
    std::int64_t whole() const { return as<std::int64_t>(); }
    bool truth() const { return as<bool>(); }
    std::string text() const { return as<std::string>(); }
    operator double() const { return number(); }

    /** As a type of yours: numbers, std::string, containers, std::optional, tuples, maps, std::variant, times, SHEAF_RECORDs. */
    template <class T> T as() const;
    /** The elements of a list as such a type, one after another, without a container for all. */
    template <class T> Each<T> each() const;

    /** Elements of a list, bytes of a text, fields of a record. */
    std::size_t size() const {
        there();
        if (tree_->sort == detail::Tree::RECORD || tree_->sort == detail::Tree::TUPLE) return tree_->contents.size();
        if (tree_->sort == detail::Tree::TEXT || tree_->sort == detail::Tree::BYTES) return static_cast<std::size_t>(tree_->starts[at_ + 1] - tree_->starts[at_]);
        const auto r = list();
        return static_cast<std::size_t>(r.second - r.first);
    }
    bool empty() const { return size() == 0; }

    /** An element of a list, from its end when negative, or the value in that place of a tuple. */
    template <class I, class = std::enable_if_t<std::is_integral_v<I>>> Element operator[](I i) const {
        there();
        const bool inside = tree_->sort == detail::Tree::TUPLE;
        const auto r = inside ? std::make_pair<std::int64_t, std::int64_t>(0, static_cast<std::int64_t>(tree_->contents.size())) : list();
        const std::int64_t n = r.second - r.first, k = static_cast<std::int64_t>(i) + (i < I(0) ? n : 0);
        if (k < 0 || k >= n) throw Error("no element " + std::to_string(i) + " among " + std::to_string(n), "index");
        return inside ? Element(tree_->contents[static_cast<std::size_t>(k)], at_) : Element(tree_->contents[0], r.first + k);
    }

    /** A field of a record, or the same field of all records in a list, one column of them; "muon.pt" is a field of a field. */
    Element operator[](const std::string& name) const {
        there();
        return Element(detail::field(tree_, name), at_);
    }
    Element operator[](const char* name) const {
        if (tree_ && tree_->sort == detail::Tree::RECORD)
            for (std::size_t i = 0; i < tree_->names.size(); i++)
                if (tree_->names[i] == name) return Element(tree_->contents[i], at_);
        return (*this)[std::string(name)];
    }

    /** The names of the fields of records, also of those in lists. */
    std::vector<std::string> fields() const {
        const detail::Tree* t = tree_.get();
        while (t && t->sort != detail::Tree::RECORD && t->contents.size() == 1) t = t->contents[0].get();
        return t && t->sort == detail::Tree::RECORD ? t->names : std::vector<std::string>();
    }
    bool has(const std::string& name) const {
        const auto all = fields();
        return std::find(all.begin(), all.end(), name) != all.end();
    }

    Iterator begin() const { return Iterator(tree_->contents.empty() ? tree_ : tree_->contents[0], list().first); }
    Iterator end() const { return Iterator(nullptr, list().second); }

    /** What it is made of, in the language of types. */
    std::string type() const { return tree_ ? tree_->said() : "nothing"; }

    /** The numbers of a list, one after another in memory, when they are of this very type. */
    template <class T> const T* data() const {
        const auto r = list();
        return numbers<T>(tree_->contents[0].get()) + r.first;
    }
    /** For lists of numbers in a list: the numbers of all of them; those of list i are at offsets()[i] .. offsets()[i + 1]. */
    template <class T> const T* flat() const {
        list();
        const detail::Tree* t = tree_->contents[0].get();
        while (t->sort == detail::Tree::LISTS || t->sort == detail::Tree::FIXED) t = t->contents[0].get();
        return numbers<T>(t);
    }
    const std::int32_t* offsets() const {
        const auto r = list();
        if (tree_->contents[0]->sort != detail::Tree::LISTS) throw Error("no lists of their own lengths in " + type());
        return tree_->contents[0]->starts + r.first;
    }

    void print(std::ostream& out) const {
        if (tree_) detail::print(out, tree_.get(), at_);
        else out << "null";
    }
    std::string str() const {
        std::ostringstream s;
        print(s);
        return s.str();
    }

    const detail::Branch& tree() const { return tree_; }
    std::int64_t place() const { return at_; }

private:
    detail::Branch tree_;
    std::int64_t at_ = 0;

    void there() const {
        if (!tree_) throw Error("the element is missing: ask missing() first");
    }
    std::pair<std::int64_t, std::int64_t> list() const {
        there();
        if (tree_->sort != detail::Tree::LISTS && tree_->sort != detail::Tree::FIXED) throw Error(tree_->said() + " is no list");
        return tree_->range(at_);
    }
    template <class T> static const T* numbers(const detail::Tree* t) {
        bool same = false;
        if (t->sort == detail::Tree::NUMBERS)
            detail::typed(t->number, [&](auto k) {
                using S = typename decltype(k)::type;
                same = std::is_same_v<S, T> || (std::is_integral_v<S> && std::is_integral_v<T> && !std::is_same_v<S, bool> && !std::is_same_v<T, bool> && sizeof(S) == sizeof(T)
                    && std::is_signed_v<S> == std::is_signed_v<T>);
            });
        if (!same) throw Error("these are " + t->said() + ": as<std::vector<...>>() converts them");
        return reinterpret_cast<const T*>(t->data);
    }
};

inline Element Element::Iterator::operator*() const { return Element(tree_, at_); }
inline std::ostream& operator<<(std::ostream& out, const Element& e) {
    e.print(out);
    return out;
}
template <class S, class = std::enable_if_t<std::is_same_v<S, std::string>>> bool operator==(const Element& e, const S& s) { return !e.missing() && e.text() == s; }
template <class S, class = std::enable_if_t<std::is_same_v<S, std::string>>> bool operator!=(const Element& e, const S& s) { return !(e == s); }
template <std::size_t N> bool operator==(const Element& e, const char (&s)[N]) { return e == std::string(s); }
template <std::size_t N> bool operator!=(const Element& e, const char (&s)[N]) { return !(e == std::string(s)); }

namespace detail {

// ---------------------------------------------------------------------------------------------------------------------
// From columns to the types of a program: names are found once, then every element costs what it costs by hand
// ---------------------------------------------------------------------------------------------------------------------

template <class T, class = void> struct is_range : std::false_type {};
template <class T> struct is_range<T, std::void_t<typename T::value_type, decltype(std::declval<const T&>().begin()), decltype(std::declval<const T&>().end())>>
    : std::bool_constant<!std::is_same_v<T, std::string> && !std::is_same_v<T, std::string_view> && !std::is_same_v<T, Element>> {};
template <class T, class = void> struct is_map : std::false_type {};
template <class T> struct is_map<T, std::void_t<typename T::key_type, typename T::mapped_type>> : std::true_type {};
template <class T> struct is_array : std::false_type {};
template <class T, std::size_t N> struct is_array<std::array<T, N>> : std::true_type {};
template <class T> constexpr bool is_number = std::is_arithmetic_v<T> || std::is_enum_v<T> || is_complex<T>::value;
template <class T> constexpr bool is_list = is_range<T>::value && !is_map<T>::value && !is_array<T>::value && !Members<T>::known;

/** What may be nothing. */
template <class T> struct maybe {
    static constexpr bool is = false;
};
template <class U> struct maybe<std::optional<U>> {
    static constexpr bool is = true;
    using type = U;
    static std::optional<U> of(U&& v) { return std::optional<U>(std::move(v)); }
};
template <class U> struct maybe<std::unique_ptr<U>> {
    static constexpr bool is = true;
    using type = U;
    static std::unique_ptr<U> of(U&& v) { return std::make_unique<U>(std::move(v)); }
};
template <class U> struct maybe<std::shared_ptr<U>> {
    static constexpr bool is = true;
    using type = std::remove_const_t<U>;
    static std::shared_ptr<U> of(type&& v) { return std::make_shared<type>(std::move(v)); }
};

template <class T> struct is_variant : std::false_type {};
template <class... T> struct is_variant<std::variant<T...>> : std::true_type {
    static constexpr bool nothing = (std::is_same_v<T, std::monostate> || ...);
};
template <class T> struct is_time : std::false_type {};
template <class R, class P> struct is_time<std::chrono::duration<R, P>> : std::true_type {
    using duration = std::chrono::duration<R, P>;
    static constexpr const char* kind = "timedelta64";
};
template <class C, class D> struct is_time<std::chrono::time_point<C, D>> : std::true_type {
    using duration = D;
    static constexpr const char* kind = "datetime64";
};

template <class P> struct member;
template <class M, class C> struct member<M C::*> {
    using type = M;
};

inline std::string called(const std::string& at) { return at.empty() ? "an element" : at; }

template <class T, class = void> struct Plain;

template <class T> class Reader {
public:
    Reader() = default;
    Reader(const Branch& t, const std::string& at) : at_(at) {
        if (t->sort == Tree::MAYBE || t->sort == Tree::CODED || t->sort == Tree::KINDS) {
            index_ = t->index;
            tags_ = t->tags;
            for (const auto& c : t->contents) inside_.emplace_back(c, at);
        } else {
            plain_ = std::make_shared<Plain<T>>(t, at);
        }
    }

    /** Whether there is an element, which is then in out. */
    bool get(std::int64_t i, T& out) const {
        const Reader* r = this;
        while (r->index_) {
            const std::int64_t k = r->index_[i];
            if (k < 0) return false;
            r = &r->inside_[r->tags_ ? static_cast<std::size_t>(r->tags_[i]) : 0];
            i = k;
        }
        return r->plain_->get(i, out);
    }

    void read(std::int64_t i, T& out) const {
        if (get(i, out)) return;
        if constexpr (std::is_floating_point_v<T>) out = std::numeric_limits<T>::quiet_NaN();
        else if constexpr (is_complex<T>::value) out = T(std::numeric_limits<typename T::value_type>::quiet_NaN(), std::numeric_limits<typename T::value_type>::quiet_NaN());
        else if constexpr (maybe<T>::is || std::is_same_v<T, Element>) out = T();
        else if constexpr (is_variant<T>::value) {
            if constexpr (is_variant<T>::nothing) out = std::monostate();
            else none();
        } else none();
    }

    const Plain<T>* plain() const { return index_ ? nullptr : plain_.get(); }

private:
    std::string at_;
    const std::int32_t* index_ = nullptr;
    const std::int8_t* tags_ = nullptr;
    std::vector<Reader> inside_;
    std::shared_ptr<const Plain<T>> plain_;

    [[noreturn]] void none() const { throw Error((at_.empty() ? "an element" : "an element of " + at_) + " is missing: std::optional takes such"); }
};

template <class T> struct Plain<T, std::enable_if_t<is_number<T>>> {
    using Stored = typename std::conditional_t<std::is_enum_v<T>, std::underlying_type<T>, Is<T>>::type;
    const char* data = nullptr;
    T (*take)(const char*, std::int64_t) = nullptr;
    bool same = false;

    Plain(const Branch& t, const std::string& at) : data(t->data) {
        if (t->sort == Tree::NOTHING) return;
        if (t->sort != Tree::NUMBERS) throw Error(called(at) + " is " + t->said() + ", not a number");
        typed(t->number, [&](auto k) {
            using S = typename decltype(k)::type;
            take = &one<S>;
            same = std::is_same_v<S, Stored> || (std::is_integral_v<S> && std::is_integral_v<Stored> && !std::is_same_v<S, bool> && !std::is_same_v<Stored, bool>
                && sizeof(S) == sizeof(Stored) && std::is_signed_v<S> == std::is_signed_v<Stored>);
        });
        const bool real = t->number == Number::F16 || t->number == Number::F32 || t->number == Number::F64;
        if (!is_complex<Stored>::value && (t->number == Number::C64 || t->number == Number::C128)) throw Error(called(at) + " is " + t->said() + ": std::complex takes it");
        if (std::is_integral_v<Stored> && !std::is_same_v<Stored, bool> && real) throw Error(called(at) + " is " + t->said() + ": it would be cut in " + name_of<Stored>());
    }
    template <class S> static T one(const char* d, std::int64_t i) { return static_cast<T>(converted<Stored>(reinterpret_cast<const S*>(d)[i])); }
    bool get(std::int64_t i, T& out) const {
        out = same ? reinterpret_cast<const T*>(data)[i] : take(data, i);
        return true;
    }
    const T* all() const { return same ? reinterpret_cast<const T*>(data) : nullptr; }
};

template <class T> struct Plain<T, std::enable_if_t<std::is_same_v<T, std::string> || std::is_same_v<T, std::string_view>>> {
    const char* data = nullptr;
    const std::int32_t* starts = nullptr;

    Plain(const Branch& t, const std::string& at) : data(t->data), starts(t->starts) {
        if (t->sort != Tree::TEXT && t->sort != Tree::BYTES && t->sort != Tree::NOTHING) throw Error(called(at) + " is " + t->said() + ", not text");
    }
    bool get(std::int64_t i, T& out) const {
        out = T(data + starts[i], static_cast<std::size_t>(starts[i + 1] - starts[i]));
        return true;
    }
};

template <> struct Plain<Element> {
    Branch tree;
    Plain(const Branch& t, const std::string&) : tree(t) {}
    bool get(std::int64_t i, Element& out) const {
        out = Element(tree, i);
        return true;
    }
};

template <class T> struct Plain<T, std::enable_if_t<maybe<T>::is>> {
    using U = typename maybe<T>::type;
    Reader<U> inside;
    Plain(const Branch& t, const std::string& at) : inside(t, at) {}
    bool get(std::int64_t i, T& out) const {
        U v{};
        out = inside.get(i, v) ? maybe<T>::of(std::move(v)) : T();
        return true;
    }
};

/** The lists of a node, and what reads what is in them. */
template <class U> struct Inside {
    Branch tree;
    std::string at;
    Reader<U> inside;
    bool bytes = false;

    Inside(const Branch& t, const std::string& where) : tree(t), at(where) {
        if (t->sort == Tree::NOTHING) return;
        if ((std::is_integral_v<U> || std::is_same_v<U, std::byte>) && sizeof(U) == 1 && (t->sort == Tree::TEXT || t->sort == Tree::BYTES)) {
            bytes = true;
            return;
        }
        if (t->sort != Tree::LISTS && t->sort != Tree::FIXED) throw Error(called(at) + " is " + t->said() + ", not a list");
        inside = Reader<U>(t->contents[0], at);
    }
    std::pair<std::int64_t, std::int64_t> range(std::int64_t i) const { return bytes ? std::make_pair<std::int64_t, std::int64_t>(tree->starts[i], tree->starts[i + 1]) : tree->range(i); }
    const U* all() const {
        if (bytes) return reinterpret_cast<const U*>(tree->data);
        if constexpr (is_number<U>) {
            const auto* p = inside.plain();
            return p ? p->all() : nullptr;
        }
        return nullptr;
    }
    void row(std::int64_t i, U* out, std::size_t n) const {
        const auto r = range(i);
        if (static_cast<std::size_t>(r.second - r.first) != n)
            throw Error(called(at) + " has " + std::to_string(r.second - r.first) + " elements, not " + std::to_string(n));
        for (std::size_t k = 0; k < n; k++) inside.read(r.first + static_cast<std::int64_t>(k), out[k]);
    }
};

template <class T> struct Plain<T, std::enable_if_t<is_list<T>>> : Inside<std::remove_const_t<typename T::value_type>> {
    using U = std::remove_const_t<typename T::value_type>;
    using Inside<U>::Inside;
    bool get(std::int64_t i, T& out) const {
        const auto r = this->range(i);
        if constexpr (has_data<T>::value) {
            const std::size_t n = static_cast<std::size_t>(r.second - r.first);
            out.resize(n);
            if constexpr (is_number<U> || std::is_same_v<U, std::byte>) {
                if (const U* p = this->all()) {
                    std::copy(p + r.first, p + r.second, out.data());
                    return true;
                }
            }
            for (std::size_t k = 0; k < n; k++) this->inside.read(r.first + static_cast<std::int64_t>(k), out[k]);
        } else {
            out.clear();
            for (std::int64_t k = r.first; k < r.second; k++) {
                U v{};
                if (this->bytes) {
                    if constexpr (sizeof(U) == 1 && std::is_integral_v<U>) v = static_cast<U>(this->tree->data[k]);
                } else {
                    this->inside.read(k, v);
                }
                if constexpr (has_push<T>::value) out.push_back(std::move(v));
                else out.insert(std::move(v));
            }
        }
        return true;
    }
};

template <class U, std::size_t N> struct Plain<std::array<U, N>> : Inside<U> {
    using Inside<U>::Inside;
    bool get(std::int64_t i, std::array<U, N>& out) const {
        this->row(i, out.data(), N);
        return true;
    }
};

template <class U, std::size_t N> struct Plain<U[N]> : Inside<U> {
    using Inside<U>::Inside;
    bool get(std::int64_t i, U (&out)[N]) const {
        if constexpr (std::is_same_v<U, char>) {
            // a text ends with a zero
            if (this->bytes) {
                const auto r = this->range(i);
                if (r.second - r.first >= static_cast<std::int64_t>(N)) throw Error(called(this->at) + " is a text of " + std::to_string(r.second - r.first) + " bytes: there is room for " + std::to_string(N - 1));
                std::fill(std::copy(this->tree->data + r.first, this->tree->data + r.second, out), out + N, '\0');
                return true;
            }
        }
        this->row(i, out, N);
        return true;
    }
};

template <class T> struct Fields;
template <class... U> struct Fields<std::tuple<U...>> {
    std::tuple<Reader<U>...> in;

    Fields(const Branch& t, const std::string& at) : in(make(t, at, std::index_sequence_for<U...>())) {}
    template <std::size_t... K> static std::tuple<Reader<U>...> make(const Branch& t, const std::string& at, std::index_sequence<K...>) {
        if ((t->sort != Tree::RECORD && t->sort != Tree::TUPLE) || t->contents.size() != sizeof...(U))
            throw Error(called(at) + " is " + t->said() + ", not a tuple of " + std::to_string(sizeof...(U)));
        return std::tuple<Reader<U>...>(Reader<U>(t->contents[K], (at.empty() ? "" : at + ".") + t->names[K])...);
    }
};

template <class... U> struct Plain<std::tuple<U...>> : Fields<std::tuple<U...>> {
    using Fields<std::tuple<U...>>::Fields;
    bool get(std::int64_t i, std::tuple<U...>& out) const { return each(i, out, std::index_sequence_for<U...>()); }
    template <std::size_t... K> bool each(std::int64_t i, std::tuple<U...>& out, std::index_sequence<K...>) const {
        (std::get<K>(this->in).read(i, std::get<K>(out)), ...);
        return true;
    }
};

template <class A, class B> struct Plain<std::pair<A, B>> : Fields<std::tuple<A, B>> {
    using Fields<std::tuple<A, B>>::Fields;
    bool get(std::int64_t i, std::pair<A, B>& out) const {
        std::get<0>(this->in).read(i, out.first);
        std::get<1>(this->in).read(i, out.second);
        return true;
    }
};

/** The fields of a record by their names, or pairs of a key and a value. */
template <class T> struct Plain<T, std::enable_if_t<is_map<T>::value>> {
    using K = typename T::key_type;
    using V = typename T::mapped_type;
    std::vector<std::pair<std::string, Reader<V>>> fields;
    std::shared_ptr<Inside<std::pair<K, V>>> pairs;

    Plain(const Branch& t, const std::string& at) {
        if (std::is_constructible_v<K, std::string> && t->sort == Tree::RECORD) {
            for (std::size_t k = 0; k < t->contents.size(); k++) fields.emplace_back(t->names[k], Reader<V>(t->contents[k], (at.empty() ? "" : at + ".") + t->names[k]));
        } else {
            pairs = std::make_shared<Inside<std::pair<K, V>>>(t, at);
        }
    }
    bool get(std::int64_t i, T& out) const {
        out.clear();
        if (pairs) {
            const auto r = pairs->range(i);
            for (std::int64_t k = r.first; k < r.second; k++) {
                std::pair<K, V> v{};
                pairs->inside.read(k, v);
                out.emplace(std::move(v.first), std::move(v.second));
            }
        } else if constexpr (std::is_constructible_v<K, std::string>) {
            for (const auto& f : fields) {
                V v{};
                f.second.read(i, v);
                out.emplace(K(f.first), std::move(v));
            }
        }
        return true;
    }
};

/** How well a type takes the elements of a node: not at all, or the better the more. */
template <class T> int fit(const Branch& t, const std::string& at) {
    const Tree* c = t.get();
    while (c->sort == Tree::MAYBE || c->sort == Tree::CODED) c = c->contents[0].get();
    if constexpr (std::is_same_v<T, std::monostate>) {
        return 0;
    } else if constexpr (is_number<T> && !std::is_enum_v<T>) {
        if (c->sort != Tree::NUMBERS) return 0;
        return typed(c->number, [](auto k) {
            using S = typename decltype(k)::type;
            constexpr bool real = std::is_same_v<S, Half> || std::is_floating_point_v<S>;
            if constexpr (std::is_same_v<S, T>) return 4;
            else if constexpr (std::is_same_v<S, bool> || std::is_same_v<T, bool>) return 0;
            else if constexpr (is_complex<T>::value) return is_complex<S>::value ? 3 : 1;
            else if constexpr (is_complex<S>::value) return 0;
            else return real == std::is_floating_point_v<T> ? 3 : real ? 0 : 2;
        });
    } else {
        try {
            Reader<T> r(t, at);
            return 3;
        } catch (const Error&) {
            return 0;
        }
    }
}

template <class... U> struct Plain<std::variant<U...>> {
    std::size_t which = 0;
    std::tuple<std::shared_ptr<Reader<U>>...> in;

    Plain(const Branch& t, const std::string& at) {
        if (t->sort == Tree::NOTHING) return;
        const int all[] = {fit<U>(t, at)...};
        which = static_cast<std::size_t>(std::max_element(std::begin(all), std::end(all)) - std::begin(all));
        if (all[which] == 0) throw Error("no type of the std::variant takes " + t->said() + (at.empty() ? "" : " of " + at));
        make(t, at, std::index_sequence_for<U...>());
    }
    template <std::size_t... K> void make(const Branch& t, const std::string& at, std::index_sequence<K...>) {
        ((K == which ? void(one<K>(t, at)) : void()), ...);
    }
    template <std::size_t K> void one(const Branch& t, const std::string& at) {
        using V = std::variant_alternative_t<K, std::variant<U...>>;
        if constexpr (!std::is_same_v<V, std::monostate>) std::get<K>(in) = std::make_shared<Reader<V>>(t, at);
    }
    bool get(std::int64_t i, std::variant<U...>& out) const { return each(i, out, std::index_sequence_for<U...>()); }
    template <std::size_t... K> bool each(std::int64_t i, std::variant<U...>& out, std::index_sequence<K...>) const {
        return ((K == which ? value<K>(i, out) : false) || ...);
    }
    template <std::size_t K> bool value(std::int64_t i, std::variant<U...>& out) const {
        using V = std::variant_alternative_t<K, std::variant<U...>>;
        if constexpr (std::is_same_v<V, std::monostate>) {
            return false;
        } else {
            V v{};
            if (!std::get<K>(in)->get(i, v)) return false;
            out = std::variant<U...>(std::in_place_index<K>, std::move(v));
            return true;
        }
    }
};

template <> struct Plain<std::monostate> {
    Plain(const Branch&, const std::string&) {}
    bool get(std::int64_t, std::monostate&) const { return true; }
};

/** A count of one unit in another, rounded towards minus infinity when it is a whole number. */
template <class R> R rescaled(std::int64_t v, std::int64_t num, std::int64_t den) {
    if constexpr (std::is_floating_point_v<R>) {
        return static_cast<R>(static_cast<long double>(v) * num / den);
    } else {
        const std::int64_t whole = floored(v, den);
        return static_cast<R>(whole * num + (den == 1 ? 0 : static_cast<std::int64_t>(static_cast<long double>(v - whole * den) * num / den)));
    }
}

inline std::int64_t common(std::int64_t a, std::int64_t b) { return b ? common(b, a % b) : a; }

template <class T> struct Plain<T, std::enable_if_t<is_time<T>::value>> {
    using D = typename is_time<T>::duration;
    const std::int64_t* data = nullptr;
    Unit unit;
    std::int64_t num = 1, den = 1;

    Plain(const Branch& t, const std::string& at) : data(reinterpret_cast<const std::int64_t*>(t->data)) {
        if (t->sort == Tree::NOTHING) return;
        if (t->sort != Tree::NUMBERS || t->primitive.rfind(is_time<T>::kind, 0) != 0) throw Error(called(at) + " is " + t->said() + ", not " + is_time<T>::kind);
        unit = Unit::of(t->primitive);
        if (unit.months) {
            if (std::string(is_time<T>::kind) == "timedelta64") throw Error(called(at) + ": months and years have no length of their own");
            unit.num = 86400;
        }
        const std::int64_t a = common(unit.num, D::period::num), b = common(D::period::den, unit.den);
        num = unit.num / a * (D::period::den / b);
        den = D::period::num / a * (unit.den / b);
    }
    bool get(std::int64_t i, T& out) const {
        std::int64_t v = data[i];
        if (v == (std::numeric_limits<std::int64_t>::min)()) return false;
        if (unit.months) v = days_of(v * unit.months);
        out = T(D(rescaled<typename D::rep>(v, num, den)));
        return true;
    }
};

template <class T> struct Structure;
template <class... P> struct Structure<std::tuple<P...>> {
    using Readers = std::tuple<Reader<typename member<P>::type>...>;
};

template <class T> struct Plain<T, std::enable_if_t<Members<T>::known>> {
    using All = decltype(Members<T>::all());
    using Places = std::make_index_sequence<std::tuple_size_v<All>>;
    typename Structure<All>::Readers in;

    Plain(const Branch& t, const std::string& at) : in(make(t, at, Places())) {}
    template <std::size_t... K> static auto make(const Branch& t, const std::string& at, std::index_sequence<K...>) {
        if (t->sort != Tree::RECORD && t->sort != Tree::NOTHING && !(t->sort == Tree::TUPLE && t->contents.size() == sizeof...(K)))
            throw Error(called(at) + " is " + t->said() + ", not a record");
        return typename Structure<All>::Readers(one<K>(t, at)...);
    }
    template <std::size_t K> static auto one(const Branch& t, const std::string& at) {
        using M = typename member<std::tuple_element_t<K, All>>::type;
        const std::string name = Members<T>::names()[K];
        if (t->sort == Tree::NOTHING) return Reader<M>();
        return Reader<M>(t->sort == Tree::TUPLE ? t->contents[K] : field(t, name), (at.empty() ? "" : at + ".") + name);
    }
    bool get(std::int64_t i, T& out) const { return each(i, out, Places()); }
    template <std::size_t... K> bool each(std::int64_t i, T& out, std::index_sequence<K...>) const {
        (std::get<K>(in).read(i, out.*std::get<K>(Members<T>::all())), ...);
        return true;
    }
};

/** The columns that a type takes, by their names; false when it takes all there is. */
template <class T> bool wants(std::vector<std::string>& out, const std::string& at);

template <class T, std::size_t... K> void wants_each(std::vector<std::string>& out, const std::string& at, std::index_sequence<K...>) {
    (wants<typename member<std::tuple_element_t<K, decltype(Members<T>::all())>>::type>(out, (at.empty() ? "" : at + ".") + Members<T>::names()[K]), ...);
}

template <class T> bool wants(std::vector<std::string>& out, const std::string& at) {
    if constexpr (Members<T>::known) {
        wants_each<T>(out, at, std::make_index_sequence<std::tuple_size_v<decltype(Members<T>::all())>>());
        return true;
    } else if constexpr (maybe<T>::is) {
        return wants<typename maybe<T>::type>(out, at);
    } else if constexpr (std::is_array_v<T>) {
        return wants<std::remove_extent_t<T>>(out, at);
    } else if constexpr (is_list<T> || is_array<T>::value) {
        return wants<std::remove_const_t<typename T::value_type>>(out, at);
    } else {
        if (at.empty()) return false;
        out.push_back(at);
        return true;
    }
}

/** One list with all elements of an array, or the one element it is of. */
inline Element whole(const Opened& o) {
    if (o.single) return Element(o.tree, 0);
    if (o.tree->n > (std::numeric_limits<std::int32_t>::max)()) throw Error("more elements than places");
    const auto t = std::make_shared<Tree>();
    t->sort = Tree::LISTS;
    t->n = 1;
    const auto ends = std::make_shared<std::string>(8, '\0');
    const std::int32_t last = static_cast<std::int32_t>(o.tree->n);
    std::memcpy(&(*ends)[4], &last, 4);
    t->bytes = ends;
    t->starts = reinterpret_cast<const std::int32_t*>(ends->data());
    t->contents.push_back(o.tree);
    return Element(t, 0);
}

}  // namespace detail

template <class T> T Element::as() const {
    T out{};
    if (tree_ && detail::Plain<T>(tree_, std::string()).get(at_, out)) return out;
    detail::Tree none;
    const std::int32_t nowhere = -1;
    none.sort = detail::Tree::MAYBE;
    none.index = &nowhere;
    detail::Reader<T>(std::make_shared<const detail::Tree>(none), "").read(0, out);
    return out;
}

/** The elements of a list as a type, read one after another; any of them by its place, also by several threads. */
template <class T> class Each {
    struct Held {
        detail::Branch tree;
        detail::Reader<T> read;
        Held(const detail::Branch& t) : tree(t), read(t, "") {}
    };
    std::shared_ptr<const Held> held_;
    std::int64_t from_, to_;

public:
    class Iterator {
    public:
        using iterator_category = std::input_iterator_tag;
        using value_type = T;
        using difference_type = std::ptrdiff_t;
        using pointer = const T*;
        using reference = const T&;
        Iterator(const Held* held, std::int64_t at) : held_(held), at_(at) {}
        const T& operator*() const {
            if (have_ != at_) {
                held_->read.read(at_, value_);
                have_ = at_;
            }
            return value_;
        }
        const T* operator->() const { return &**this; }
        Iterator& operator++() {
            at_++;
            return *this;
        }
        bool operator==(const Iterator& o) const { return at_ == o.at_; }
        bool operator!=(const Iterator& o) const { return at_ != o.at_; }

    private:
        const Held* held_;
        std::int64_t at_;
        mutable std::int64_t have_ = -1;
        mutable T value_{};
    };

    Each(const detail::Branch& list, std::int64_t from, std::int64_t to) : held_(std::make_shared<Held>(list)), from_(from), to_(to) {}
    std::size_t size() const { return static_cast<std::size_t>(to_ - from_); }
    Iterator begin() const { return Iterator(held_.get(), from_); }
    Iterator end() const { return Iterator(held_.get(), to_); }
    T operator[](std::size_t i) const {
        T out{};
        read(i, out);
        return out;
    }
    /** The same, reusing the memory of out. */
    void read(std::size_t i, T& out) const {
        if (i >= size()) throw Error("no element " + std::to_string(i) + " among " + std::to_string(size()), "index");
        held_->read.read(from_ + static_cast<std::int64_t>(i), out);
    }
};

template <class T> Each<T> Element::each() const {
    const auto r = list();
    return Each<T>(tree_->contents[0], r.first, r.second);
}

namespace detail {

// ---------------------------------------------------------------------------------------------------------------------
// From the types of a program to columns
// ---------------------------------------------------------------------------------------------------------------------

/** The buffers of an array while it is written, and the file they make. */
class Writing {
public:
    /** Numbers, and what is said of them. */
    template <class T> std::string numbers(const T* data, std::size_t n, const std::string& primitive = name_of<T>(), const std::string& more = "") {
        const std::string key = named("data", data, n);
        return "{\"class\": \"NumpyArray\", \"primitive\": \"" + primitive + "\"" + more + ", \"form_key\": \"" + key + "\"}";
    }
    std::string lists(const std::vector<std::int32_t>& ends, const std::string& content, const std::string& more = "") {
        const std::string key = named("offsets", ends.data(), ends.size());
        return "{\"class\": \"ListOffsetArray\", \"offsets\": \"i32\", \"content\": " + content + more + ", \"form_key\": \"" + key + "\"}";
    }
    std::string text(const std::string& chars, const std::vector<std::int32_t>& ends, bool raw = false) {
        const std::string in = numbers(reinterpret_cast<const std::uint8_t*>(chars.data()), chars.size(), "uint8", raw ? ", \"parameters\": {\"__array__\": \"byte\"}" : ", \"parameters\": {\"__array__\": \"char\"}");
        return lists(ends, in, raw ? ", \"parameters\": {\"__array__\": \"bytestring\"}" : ", \"parameters\": {\"__array__\": \"string\"}");
    }
    std::string maybe(const std::vector<std::int32_t>& index, const std::string& content) {
        const std::string key = named("index", index.data(), index.size());
        return "{\"class\": \"IndexedOptionArray\", \"index\": \"i32\", \"content\": " + content + ", \"form_key\": \"" + key + "\"}";
    }
    std::string kinds(const std::vector<std::int8_t>& tags, const std::vector<std::int32_t>& index, const std::vector<std::string>& contents) {
        const std::string key = named("tags", tags.data(), tags.size());
        buffers_.push_back({key.substr(0, key.rfind('/')) + "-index", "I32", 4, index.size(), false, index.data()});
        return "{\"class\": \"UnionArray\", \"tags\": \"i8\", \"index\": \"i32\", \"contents\": [" + joined(contents) + "], \"form_key\": \"" + key + "\"}";
    }
    std::string record(const std::vector<std::string>* names, const std::vector<std::string>& contents, const std::string& called) {
        std::string all;
        for (std::size_t i = 0; names && i < names->size(); i++) all += (i ? ", " : "") + Json::quoted((*names)[i]);
        return "{\"class\": \"RecordArray\", \"fields\": " + (names ? "[" + all + "]" : "null") + ", \"contents\": [" + joined(contents) + "]"
            + (called.empty() ? "" : ", \"parameters\": {\"__record__\": " + Json::quoted(called) + "}") + ", \"form_key\": \"node" + std::to_string(made_++) + "\"}";
    }
    std::string regular(std::size_t size, const std::string& content) {
        return "{\"class\": \"RegularArray\", \"size\": " + std::to_string(size) + ", \"content\": " + content + ", \"form_key\": \"node" + std::to_string(made_++) + "\"}";
    }
    static std::string nothing() { return "{\"class\": \"EmptyArray\"}"; }

    /** Keeps something until all is written. */
    template <class T> const T& keep(T&& v) {
        const auto p = std::make_shared<const T>(std::move(v));
        kept_.push_back(p);
        return *p;
    }

    /** Gives the bytes of a file of n elements, piece by piece. */
    template <class F> void pieces(const std::string& form, std::int64_t n, bool single, F&& take) {
        // the widest numbers first, so that all of them are aligned
        std::stable_sort(buffers_.begin(), buffers_.end(), [](const Buffer& a, const Buffer& b) { return a.wide > b.wide; });
        std::string head = "{\"__metadata__\": {\"form\": " + Json::quoted(form) + ", \"length\": \"" + std::to_string(n) + "\"" + (single ? ", \"single\": \"true\"" : "") + "}";
        std::size_t at = 0;
        for (const auto& b : buffers_) {
            const std::size_t size = b.wide * b.many;
            head += ", \"" + b.key + "\": {\"dtype\": \"" + b.code + "\", \"shape\": [" + std::to_string(b.many) + (b.pairs ? ", 2" : "") + "], \"data_offsets\": [" + std::to_string(at) + ", " + std::to_string(at + size) + "]}";
            at += size;
        }
        head += "}";
        head.append((8 - head.size() % 8) % 8, ' ');
        const std::uint64_t size = head.size();
        take(reinterpret_cast<const char*>(&size), 8);
        take(head.data(), head.size());
        for (const auto& b : buffers_)
            if (b.many) take(static_cast<const char*>(b.data), b.wide * b.many);
    }

private:
    struct Buffer {
        std::string key;
        const char* code;
        std::size_t wide, many;
        bool pairs;
        const void* data;
    };
    std::vector<Buffer> buffers_;
    std::vector<std::shared_ptr<const void>> kept_;
    int made_ = 0;

    template <class T> std::string named(const char* attribute, const T* data, std::size_t n) {
        const std::string key = "node" + std::to_string(made_++);
        const char* code = is_complex<T>::value ? (sizeof(T) == 8 ? "C64" : "F64") : std::is_same_v<T, bool> ? "BOOL" : std::is_floating_point_v<T> ? (sizeof(T) == 4 ? "F32" : "F64")
            : sizeof(T) == 1 ? (std::is_signed_v<T> ? "I8" : "U8") : sizeof(T) == 2 ? (std::is_signed_v<T> ? "I16" : "U16") : sizeof(T) == 4 ? (std::is_signed_v<T> ? "I32" : "U32")
            : std::is_signed_v<T> ? "I64" : "U64";
        buffers_.push_back({key + "-" + attribute, code, sizeof(T), n, is_complex<T>::value && sizeof(T) == 16, data});
        return key;
    }
    static std::string joined(const std::vector<std::string>& all) {
        std::string out;
        for (const auto& s : all) out += (out.empty() ? "" : ", ") + s;
        return out;
    }
};

[[noreturn]] inline void too_many() { throw Error("more elements than the 2^31 - 1 that an array has places for"); }

template <class T, class = void> struct Writer;

/** Ends of lists or texts, the first being where they begin. */
struct Ends {
    std::vector<std::int32_t> ends{0};
    std::int64_t size() const { return static_cast<std::int64_t>(ends.size()) - 1; }
    void end(std::int64_t at) {
        if (at > (std::numeric_limits<std::int32_t>::max)()) too_many();
        ends.push_back(static_cast<std::int32_t>(at));
    }
};

template <class T> struct Writer<T, std::enable_if_t<is_number<T>>> {
    using Stored = typename std::conditional_t<std::is_enum_v<T>, std::underlying_type<T>, Is<T>>::type;
    using Kept = std::conditional_t<std::is_same_v<Stored, bool>, char, Stored>;
    std::vector<Kept> v;

    void push_back(const T& x) { v.push_back(static_cast<Kept>(x)); }
    void append(const T* x, std::size_t n) {
        if constexpr (std::is_same_v<T, Kept>) v.insert(v.end(), x, x + n);
        else for (std::size_t i = 0; i < n; i++) push_back(x[i]);
    }
    std::int64_t size() const { return static_cast<std::int64_t>(v.size()); }
    void clear() { v.clear(); }
    std::string form(Writing& w) const { return w.numbers(reinterpret_cast<const Stored*>(v.data()), v.size()); }
};

template <class T> struct Writer<T, std::enable_if_t<std::is_same_v<T, std::string> || std::is_same_v<T, std::string_view> || std::is_same_v<T, const char*>>> {
    std::string chars;
    Ends at;
    void push_back(std::string_view x) {
        chars.append(x.data(), x.size());
        at.end(static_cast<std::int64_t>(chars.size()));
    }
    std::int64_t size() const { return at.size(); }
    void clear() { *this = Writer(); }
    std::string form(Writing& w) const { return w.text(chars, at.ends); }
};

template <class T> struct Writer<T, std::enable_if_t<maybe<T>::is>> {
    Writer<typename maybe<T>::type> inside;
    std::vector<std::int32_t> index;
    void push_back(const T& x) {
        if (x) {
            index.push_back(static_cast<std::int32_t>(inside.size()));
            inside.push_back(*x);
        } else {
            index.push_back(-1);
        }
    }
    std::int64_t size() const { return static_cast<std::int64_t>(index.size()); }
    void clear() { *this = Writer(); }
    std::string form(Writing& w) const { return w.maybe(index, inside.form(w)); }
};

template <class T> struct Writer<T, std::enable_if_t<is_list<T> || is_map<T>::value>> {
    using U = std::conditional_t<is_map<T>::value, typename T::value_type, std::remove_const_t<typename T::value_type>>;
    Writer<U> inside;
    Ends at;
    void push_back(const T& x) {
        if constexpr (has_data<T>::value && is_number<U>) inside.append(x.data(), x.size());
        else for (const auto& u : x) inside.push_back(static_cast<const U&>(u));
        close();
    }
    /** Ends a list whose elements were given to inside. */
    void close() { at.end(inside.size()); }
    std::int64_t size() const { return at.size(); }
    void clear() { *this = Writer(); }
    std::string form(Writing& w) const { return w.lists(at.ends, inside.form(w)); }
};

template <class U, std::size_t N> struct Writer<std::array<U, N>> {
    Writer<U> inside;
    std::int64_t n = 0;
    void push_back(const std::array<U, N>& x) {
        for (const U& u : x) inside.push_back(u);
        n++;
    }
    std::int64_t size() const { return n; }
    void clear() { *this = Writer(); }
    std::string form(Writing& w) const { return w.regular(N, inside.form(w)); }
};

template <class U, std::size_t N> struct Writer<U[N]> {
    Writer<U> inside;
    std::int64_t n = 0;
    void push_back(const U (&x)[N]) {
        for (const U& u : x) inside.push_back(u);
        n++;
    }
    std::int64_t size() const { return n; }
    void clear() { *this = Writer(); }
    std::string form(Writing& w) const { return w.regular(N, inside.form(w)); }
};

template <std::size_t N> struct Writer<char[N]> : Writer<std::string> {
    void push_back(const char (&x)[N]) { Writer<std::string>::push_back(std::string_view(x, static_cast<std::size_t>(std::find(x, x + N, '\0') - x))); }
};

template <class... U> struct Writer<std::tuple<U...>> {
    std::tuple<Writer<U>...> in;
    std::int64_t n = 0;
    void push_back(const std::tuple<U...>& x) { each(x, std::index_sequence_for<U...>()); }
    template <std::size_t... K> void each(const std::tuple<U...>& x, std::index_sequence<K...>) {
        (std::get<K>(in).push_back(std::get<K>(x)), ...);
        n++;
    }
    std::int64_t size() const { return n; }
    void clear() { *this = Writer(); }
    std::string form(Writing& w) const {
        return std::apply([&](const auto&... c) { return w.record(nullptr, {c.form(w)...}, ""); }, in);
    }
};

/** Two values: a tuple, or what a map has for a key. */
template <class A, class B> struct Writer<std::pair<A, B>> {
    Writer<std::remove_const_t<A>> first;
    Writer<B> second;
    void push_back(const std::pair<A, B>& x) {
        first.push_back(x.first);
        second.push_back(x.second);
    }
    std::int64_t size() const { return first.size(); }
    void clear() { *this = Writer(); }
    std::string form(Writing& w) const {
        static const std::vector<std::string> names = {"key", "value"};
        const std::string a = first.form(w), b = second.form(w);
        return w.record(std::is_const_v<A> ? &names : nullptr, {a, b}, "");
    }
};

template <> struct Writer<std::monostate> {
    std::int64_t n = 0;
    void push_back(const std::monostate&) { n++; }
    std::int64_t size() const { return n; }
    std::string form(Writing&) const { return Writing::nothing(); }
};

template <class... U> struct Writer<std::variant<U...>> {
    std::tuple<Writer<U>...> in;
    std::vector<std::int8_t> tags;
    std::vector<std::int32_t> index;
    void push_back(const std::variant<U...>& x) {
        std::visit([&](const auto& v) {
            using V = std::decay_t<decltype(v)>;
            if constexpr (std::is_same_v<V, std::monostate>) {
                tags.push_back(-1);
                index.push_back(-1);
            } else {
                auto& c = std::get<Writer<V>>(in);
                tags.push_back(static_cast<std::int8_t>(x.index()));
                index.push_back(static_cast<std::int32_t>(c.size()));
                c.push_back(v);
            }
        }, x);
    }
    std::int64_t size() const { return static_cast<std::int64_t>(tags.size()); }
    void clear() { *this = Writer(); }
    std::string form(Writing& w) const {
        // missing ones are outside of the union, whose types are those that are there
        std::vector<std::string> forms;
        std::vector<int> now;
        const auto one = [&](const auto& c) {
            using C = std::decay_t<decltype(c)>;
            const bool none = std::is_same_v<C, Writer<std::monostate>>;
            now.push_back(none ? -1 : static_cast<int>(forms.size()));
            if (!none) forms.push_back(c.form(w));
        };
        std::apply([&](const auto&... c) { (one(c), ...); }, in);
        std::vector<std::int8_t> t;
        std::vector<std::int32_t> i, places;
        for (std::size_t k = 0; k < tags.size(); k++) {
            places.push_back(tags[k] < 0 ? -1 : static_cast<std::int32_t>(t.size()));
            if (tags[k] < 0) continue;
            t.push_back(static_cast<std::int8_t>(now[static_cast<std::size_t>(tags[k])]));
            i.push_back(index[k]);
        }
        const bool all = t.size() == tags.size();
        const std::string u = forms.size() == 1 ? forms[0] : w.kinds(w.keep(std::move(t)), w.keep(std::vector<std::int32_t>(i)), forms);
        return forms.size() == 1 ? w.maybe(w.keep(std::vector<std::int32_t>(index)), u) : all ? u : w.maybe(w.keep(std::move(places)), u);
    }
};

template <class T> struct Writer<T, std::enable_if_t<is_time<T>::value>> {
    using D = typename is_time<T>::duration;
    std::vector<std::int64_t> v;
    void push_back(const T& x) {
        if constexpr (std::is_same_v<T, D>) v.push_back(static_cast<std::int64_t>(x.count()));
        else v.push_back(static_cast<std::int64_t>(x.time_since_epoch().count()));
    }
    std::int64_t size() const { return static_cast<std::int64_t>(v.size()); }
    void clear() { v.clear(); }
    std::string form(Writing& w) const {
        using P = typename D::period;
        static_assert(P::num == 1 || P::den == 1, "a unit of time that is a whole number of seconds, or a part of one");
        static const char* const names[] = {"s", "ms", "us", "ns", "ps", "fs", "as"};
        std::string unit = P::num == 60 ? "m" : P::num == 3600 ? "h" : P::num == 86400 ? "D" : P::num == 604800 ? "W" : "";
        std::int64_t scale = 1, den = P::den;
        if (unit.empty()) {
            int k = 0;
            for (; den > 1 && k < 6; k++) {
                scale = den < 1000 ? 1000 / den : 1;
                den = (den + 999) / 1000;
            }
            unit = names[k];
            scale *= P::num;
        }
        if (scale == 1) return w.numbers(v.data(), v.size(), std::string(is_time<T>::kind) + "[" + unit + "]");
        std::vector<std::int64_t> more(v);
        for (auto& x : more) x *= scale;
        const auto& k = w.keep(std::move(more));
        return w.numbers(k.data(), k.size(), std::string(is_time<T>::kind) + "[" + unit + "]");
    }
};

template <class T> struct Structure2;
template <class... P> struct Structure2<std::tuple<P...>> {
    using Writers = std::tuple<Writer<typename member<P>::type>...>;
};

template <class T> struct Writer<T, std::enable_if_t<Members<T>::known>> {
    using All = decltype(Members<T>::all());
    using Places = std::make_index_sequence<std::tuple_size_v<All>>;
    typename Structure2<All>::Writers in;
    std::int64_t n = 0;
    void push_back(const T& x) { each(x, Places()); }
    template <std::size_t... K> void each(const T& x, std::index_sequence<K...>) {
        (std::get<K>(in).push_back(x.*std::get<K>(Members<T>::all())), ...);
        n++;
    }
    std::int64_t size() const { return n; }
    void clear() { *this = Writer(); }
    std::string form(Writing& w) const {
        const std::vector<std::string> names(Members<T>::names(), Members<T>::names() + std::tuple_size_v<All>);
        return std::apply([&](const auto&... c) {
            const std::vector<std::string> forms = {c.form(w)...};
            return w.record(&names, forms, Members<T>::name());
        }, in);
    }
};

// ---------------------------------------------------------------------------------------------------------------------
// Arrays whose type is found while they grow
// ---------------------------------------------------------------------------------------------------------------------

class Grown {
public:
    enum What { BOOL, WHOLE, REAL, COMPLEX, TEXT, BYTES, TIME, LIST, RECORD, TUPLE };
    struct Kind {
        What what;
        std::string name;                                  // of records, or the unit of times
        std::vector<char> flags;
        std::vector<std::int64_t> wholes;
        std::vector<double> reals;
        std::vector<std::complex<double>> pairs;
        std::string chars;
        Ends at;
        std::vector<std::string> names;
        std::vector<std::unique_ptr<Grown>> inside;
        std::int64_t n = 0;

        /** The column of a field, a new one missing in the records before. */
        Grown& field(const std::string& f) {
            const std::size_t k = static_cast<std::size_t>(std::find(names.begin(), names.end(), f) - names.begin());
            if (k == names.size()) {
                names.push_back(f);
                inside.push_back(std::make_unique<Grown>());
                for (std::int64_t i = 0; i < n; i++) inside.back()->none();
            }
            return *inside[k];
        }
        void end() {
            n++;
            for (auto& c : inside)
                if (what == RECORD || what == TUPLE) {
                    while (c->size() < n) c->none();
                }
        }
    };

    std::int64_t size() const { return static_cast<std::int64_t>(tags_.size()); }
    void none() {
        tags_.push_back(-1);
        index_.push_back(-1);
    }

    /** The place for one more element of a kind, which the caller fills. */
    Kind& more(What what, const std::string& name = "") {
        std::size_t k = 0;
        while (k < kinds_.size() && !(kinds_[k]->name == name && (kinds_[k]->what == what || (what <= COMPLEX && what >= WHOLE && kinds_[k]->what <= COMPLEX && kinds_[k]->what >= WHOLE)))) k++;
        if (k == kinds_.size()) {
            if (k > 126) throw Error("more than 127 types of elements in one place");
            kinds_.push_back(std::make_unique<Kind>());
            kinds_[k]->what = what;
            kinds_[k]->name = name;
        }
        Kind& c = *kinds_[k];
        if (what > c.what) {
            // numbers become as wide as the widest among them
            if (what == REAL) for (const auto v : c.wholes) c.reals.push_back(static_cast<double>(v));
            else if (c.what == WHOLE) for (const auto v : c.wholes) c.pairs.emplace_back(static_cast<double>(v));
            else c.pairs.assign(c.reals.begin(), c.reals.end());
            c.wholes.clear();
            if (what == COMPLEX) c.reals.clear();
            c.what = what;
        }
        tags_.push_back(static_cast<std::int8_t>(k));
        index_.push_back(static_cast<std::int32_t>(count(c)));
        return c;
    }

    void whole(std::int64_t v) {
        Kind& c = more(WHOLE);
        if (c.what == WHOLE) c.wholes.push_back(v);
        else if (c.what == REAL) c.reals.push_back(static_cast<double>(v));
        else c.pairs.emplace_back(static_cast<double>(v));
    }
    void real(double v) {
        Kind& c = more(REAL);
        if (c.what == REAL) c.reals.push_back(v);
        else c.pairs.emplace_back(v);
    }

    /** Any value, also of the types that Writer knows. */
    template <class T> void push_back(const T& x) {
        if constexpr (std::is_same_v<T, bool>) more(BOOL).flags.push_back(x);
        else if constexpr (std::is_enum_v<T>) push_back(static_cast<std::underlying_type_t<T>>(x));
        else if constexpr (std::is_integral_v<T>) whole(converted<std::int64_t>(x));
        else if constexpr (std::is_floating_point_v<T>) real(static_cast<double>(x));
        else if constexpr (is_complex<T>::value) more(COMPLEX).pairs.emplace_back(x.real(), x.imag());
        else if constexpr (std::is_convertible_v<const T&, std::string_view>) text(x, TEXT);
        else if constexpr (std::is_same_v<T, Element>) element(x);
        else if constexpr (std::is_same_v<T, std::monostate>) none();
        else if constexpr (maybe<T>::is) {
            if (x) push_back(*x);
            else none();
        } else if constexpr (is_variant<T>::value) std::visit([&](const auto& v) { push_back(v); }, x);
        else if constexpr (is_time<T>::value) {
            Writer<T> w;
            w.push_back(x);
            Writing o;
            const std::string f = w.form(o), key = "\"primitive\": \"";
            const std::size_t at = f.find(key) + key.size();
            more(TIME, f.substr(at, f.find('"', at) - at)).wholes.push_back(w.v[0]);
        } else if constexpr (Members<T>::known) structure(x, std::make_index_sequence<std::tuple_size_v<decltype(Members<T>::all())>>());
        else if constexpr (is_pair<T>::value || is_tuple<T>::value) {
            Kind& c = more(TUPLE, std::to_string(std::tuple_size_v<T>));
            std::size_t k = 0;
            std::apply([&](const auto&... v) { (c.field(std::to_string(k++)).push_back(v), ...); }, x);
            c.end();
        } else if constexpr (is_text_map<T>::value) {
            Kind& c = more(RECORD);
            for (const auto& e : x) c.field(std::string(e.first)).push_back(e.second);
            c.end();
        } else {
            static_assert(is_range<T>::value || std::is_array_v<T>, "Sheaf has no elements like this one: SHEAF_RECORD says what is in a structure");
            Kind& c = more(LIST);
            if (c.inside.empty()) c.inside.push_back(std::make_unique<Grown>());
            for (const auto& v : x) c.inside[0]->push_back(static_cast<const std::decay_t<decltype(*std::begin(x))>&>(v));
            c.at.end(c.inside[0]->size());
        }
    }

    void text(std::string_view s, What what) {
        Kind& c = more(what);
        c.chars.append(s.data(), s.size());
        c.at.end(static_cast<std::int64_t>(c.chars.size()));
    }

    std::string form(Writing& w) const {
        std::vector<std::string> forms;
        for (const auto& c : kinds_) forms.push_back(form(w, *c));
        const bool some = std::find(tags_.begin(), tags_.end(), std::int8_t(-1)) != tags_.end();
        if (forms.empty()) return some ? w.maybe(index_, Writing::nothing()) : Writing::nothing();
        if (forms.size() == 1) return some ? w.maybe(index_, forms[0]) : forms[0];
        if (!some) return w.kinds(tags_, index_, forms);
        std::vector<std::int8_t> t;
        std::vector<std::int32_t> i, places;
        for (std::size_t k = 0; k < tags_.size(); k++) {
            places.push_back(tags_[k] < 0 ? -1 : static_cast<std::int32_t>(t.size()));
            if (tags_[k] < 0) continue;
            t.push_back(tags_[k]);
            i.push_back(index_[k]);
        }
        const std::string u = w.kinds(w.keep(std::move(t)), w.keep(std::move(i)), forms);
        return w.maybe(w.keep(std::move(places)), u);
    }

private:
    std::vector<std::int8_t> tags_;                          // of which kind each element is, -1 for a missing one
    std::vector<std::int32_t> index_;
    std::vector<std::unique_ptr<Kind>> kinds_;

    template <class T, class = void> struct is_text_map : std::false_type {};
    template <class T> struct is_text_map<T, std::enable_if_t<is_map<T>::value>> : std::is_convertible<const typename T::key_type&, std::string_view> {};
    template <class T> struct is_pair : std::false_type {};
    template <class A, class B> struct is_pair<std::pair<A, B>> : std::true_type {};
    template <class T> struct is_tuple : std::false_type {};
    template <class... A> struct is_tuple<std::tuple<A...>> : std::true_type {};

    static std::int64_t count(const Kind& c) {
        const std::int64_t n = c.what == BOOL ? static_cast<std::int64_t>(c.flags.size()) : c.what == WHOLE || c.what == TIME ? static_cast<std::int64_t>(c.wholes.size())
            : c.what == REAL ? static_cast<std::int64_t>(c.reals.size()) : c.what == COMPLEX ? static_cast<std::int64_t>(c.pairs.size()) : c.what <= LIST ? c.at.size() : c.n;
        if (n >= (std::numeric_limits<std::int32_t>::max)()) too_many();
        return n;
    }

    template <class T, std::size_t... K> void structure(const T& x, std::index_sequence<K...>) {
        Kind& c = more(RECORD, Members<T>::name());
        (c.field(Members<T>::names()[K]).push_back(x.*std::get<K>(Members<T>::all())), ...);
        c.end();
    }

    void element(const Element& e) {
        if (e.missing()) {
            none();
            return;
        }
        const Tree& t = *e.tree();
        switch (t.sort) {
            case Tree::NUMBERS:
                if (t.primitive.find("64[") != std::string::npos) more(TIME, t.primitive).wholes.push_back(reinterpret_cast<const std::int64_t*>(t.data)[e.place()]);
                else if (t.number == Number::BOOL) push_back(e.truth());
                else if (t.number == Number::C64 || t.number == Number::C128) push_back(e.as<std::complex<double>>());
                else if (t.number == Number::F16 || t.number == Number::F32 || t.number == Number::F64) real(e.number());
                else whole(e.whole());
                return;
            case Tree::TEXT:
            case Tree::BYTES:
                text(e.as<std::string_view>(), t.sort == Tree::TEXT ? TEXT : BYTES);
                return;
            case Tree::RECORD:
            case Tree::TUPLE: {
                Kind& c = more(t.sort == Tree::RECORD ? RECORD : TUPLE, t.sort == Tree::RECORD ? t.kind : std::to_string(t.contents.size()));
                for (std::size_t k = 0; k < t.contents.size(); k++) c.field(t.names[k]).element(Element(t.contents[k], e.place()));
                c.end();
                return;
            }
            default: {
                Kind& c = more(LIST);
                if (c.inside.empty()) c.inside.push_back(std::make_unique<Grown>());
                for (const Element v : e) c.inside[0]->element(v);
                c.at.end(c.inside[0]->size());
            }
        }
    }

    static std::string form(Writing& w, const Kind& c) {
        switch (c.what) {
            case BOOL: return w.numbers(reinterpret_cast<const bool*>(c.flags.data()), c.flags.size());
            case WHOLE: return w.numbers(c.wholes.data(), c.wholes.size());
            case TIME: return w.numbers(c.wholes.data(), c.wholes.size(), c.name);
            case REAL: return w.numbers(c.reals.data(), c.reals.size());
            case COMPLEX: return w.numbers(c.pairs.data(), c.pairs.size());
            case TEXT:
            case BYTES: return w.text(c.chars, c.at.ends, c.what == BYTES);
            case LIST: return w.lists(c.at.ends, c.inside.empty() ? Writing::nothing() : c.inside[0]->form(w));
            default: {
                std::vector<std::string> forms;
                for (const auto& f : c.inside) forms.push_back(f->form(w));
                return w.record(c.what == RECORD ? &c.names : nullptr, forms, c.what == RECORD ? c.name : "");
            }
        }
    }
};

template <> struct Writer<Element> : Grown {};

#ifdef _WIN32
inline std::string narrow(const wchar_t* w) {
    std::string out;
    for (; *w; w++) {
        unsigned c = static_cast<unsigned>(*w);
        if (c >= 0xD800 && c < 0xDC00 && w[1]) c = 0x10000 + ((c - 0xD800) << 10) + (static_cast<unsigned>(*++w) - 0xDC00);
        if (c < 0x80) {
            out += static_cast<char>(c);
        } else {
            const int more = c < 0x800 ? 1 : c < 0x10000 ? 2 : 3;
            out += static_cast<char>((0xF00 >> more & 0xFF) | c >> 6 * more);
            for (int k = more - 1; k >= 0; k--) out += static_cast<char>(0x80 | (c >> 6 * k & 0x3F));
        }
    }
    return out;
}

inline std::wstring wide(const std::string& s) {
    std::wstring out;
    for (std::size_t i = 0; i < s.size();) {
        const unsigned char c = static_cast<unsigned char>(s[i]);
        const std::size_t more = c < 0x80 ? 0 : c < 0xE0 ? 1 : c < 0xF0 ? 2 : 3;
        unsigned v = more == 0 ? c : c & (0x3Fu >> more);
        for (std::size_t k = 1; k <= more && i + k < s.size(); k++) v = v << 6 | (static_cast<unsigned char>(s[i + k]) & 0x3Fu);
        i += more + 1;
        if (v >= 0x10000) {
            out += static_cast<wchar_t>(0xD800 + ((v - 0x10000) >> 10));
            v = 0xDC00 + ((v - 0x10000) & 0x3FF);
        }
        out += static_cast<wchar_t>(v);
    }
    return out;
}
#endif

/** Files by names in UTF-8 on every system. */
inline std::FILE* file(const std::string& path, const char* mode) {
#ifdef _WIN32
    const std::wstring p = wide(path), m = wide(mode);
    std::FILE* f = nullptr;
    return _wfopen_s(&f, p.c_str(), m.c_str()) == 0 ? f : nullptr;
#else
    return std::fopen(path.c_str(), mode);
#endif
}

inline std::string content(const std::string& path) {
    std::FILE* const f = file(path, "rb");
    if (!f) throw Error("there is no file " + path, "file");
    std::string out;
#ifdef _WIN32
    _fseeki64(f, 0, SEEK_END);
    const long long size = _ftelli64(f);
#else
    fseeko(f, 0, SEEK_END);
    const long long size = static_cast<long long>(ftello(f));
#endif
    std::rewind(f);
    out.resize(static_cast<std::size_t>(size > 0 ? size : 0));
    const std::size_t n = out.empty() ? 0 : std::fread(&out[0], 1, out.size(), f);
    std::fclose(f);
    if (n != out.size()) throw Error(path + " cannot be read", "file");
    return out;
}

template <class W> void into(const std::string& path, const W& w, bool single) {
    std::FILE* const f = file(path, "wb");
    if (!f) throw Error(path + " cannot be written", "file");
    Writing o;
    bool good = true;
    const std::string form = w.form(o);
    o.pieces(form, w.size(), single, [&](const char* p, std::size_t n) { good = good && std::fwrite(p, 1, n, f) == n; });
    if (std::fclose(f) != 0 || !good) throw Error(path + " cannot be written: is the disk full?", "file");
}

template <class W> std::string bytes(const W& w, bool single) {
    Writing o;
    std::string out;
    const std::string form = w.form(o);
    o.pieces(form, w.size(), single, [&](const char* p, std::size_t n) { out.append(p, n); });
    return out;
}

template <class T> constexpr bool is_many = is_list<T> || is_array<T>::value || std::is_array_v<T>;
template <> inline constexpr bool is_many<std::string> = false;

/** The columns of a value: of the elements of a container, or of one element. */
template <class T> auto columns(const T& x) {
    if constexpr (is_many<T> && !std::is_convertible_v<const T&, std::string_view>) {
        Writer<std::remove_const_t<std::remove_reference_t<decltype(*std::begin(x))>>> w;
        for (const auto& v : x) w.push_back(v);
        return w;
    } else {
        Writer<T> w;
        w.push_back(x);
        return w;
    }
}

}  // namespace detail

/**
 * An array that grows, of elements of one type: a container of columns, which takes much less room than one of elements.
 *
 *     sf::Column<std::vector<Muon>> all;
 *     while (...) {
 *         for (...) all.inside().push_back(muon);         // the elements of a list, without a vector for them
 *         all.close();                                    // ends it; or all.push_back(muons) for one that is there
 *     }
 *     sf::Array x = s.array(all);
 */
template <class T> class Column {
public:
    void push_back(const T& v) { in_.push_back(v); }
    std::size_t size() const { return static_cast<std::size_t>(in_.size()); }
    void clear() { in_.clear(); }
    auto& inside() { return in_.inside; }
    void close() { in_.close(); }
    /** Writes a file that sf::load, Sheaf and every other bridge read. */
    void save(const std::string& path) const { detail::into(path, in_, false); }
    const detail::Writer<T>& writer() const { return in_; }

private:
    detail::Writer<T> in_;
};

/**
 * An array whose type is what it is given: elements of any type, in any order, records that have not the same fields.
 *
 *     sf::Builder b;
 *     b << 1 << 2.5 << "text" << sf::none;                 // or whole values of a program
 *     b.list(); b << 1 << 2; b.end();
 *     b.record("Muon"); b.field("pt") << 30.0; b.field("hits"); b.list(); b << 1; b.end(); b.end();
 */
class Builder {
public:
    Builder() : root_(std::make_shared<detail::Grown>()) {}

    template <class T> Builder& operator<<(const T& v) {
        next().push_back(v);
        return *this;
    }
    Builder& bytes(std::string_view v) {
        next().text(v, detail::Grown::BYTES);
        return *this;
    }
    Builder& list() {
        auto& k = next().more(detail::Grown::LIST);
        if (k.inside.empty()) k.inside.push_back(std::make_unique<detail::Grown>());
        in_.push_back({&k, k.inside[0].get()});
        return *this;
    }
    Builder& record(const std::string& name = "") {
        in_.push_back({&next().more(detail::Grown::RECORD, name), nullptr});
        return *this;
    }
    Builder& tuple(int size) {
        in_.push_back({&next().more(detail::Grown::TUPLE, std::to_string(size)), nullptr});
        for (int i = 0; i < size; i++) in_.back().first->field(std::to_string(i));
        return *this;
    }
    /** The field that the next value is of. */
    Builder& field(const std::string& name) {
        if (in_.empty() || in_.back().first->what != detail::Grown::RECORD) throw Error("field(\"" + name + "\") outside of a record");
        in_.back().second = &in_.back().first->field(name);
        return *this;
    }
    Builder& field(int place) {
        if (in_.empty() || in_.back().first->what != detail::Grown::TUPLE || place < 0 || place >= static_cast<int>(in_.back().first->names.size()))
            throw Error("no place " + std::to_string(place) + " here: begin a tuple");
        in_.back().second = in_.back().first->inside[static_cast<std::size_t>(place)].get();
        return *this;
    }
    /** Ends the list, record or tuple begun last. */
    Builder& end() {
        if (in_.empty()) throw Error("end() of nothing");
        auto& k = *in_.back().first;
        if (k.what == detail::Grown::LIST) k.at.end(k.inside[0]->size());
        else k.end();
        in_.pop_back();
        return *this;
    }
    std::size_t size() const { return static_cast<std::size_t>(root_->size()); }
    void clear() { *this = Builder(); }
    void save(const std::string& path) const { detail::into(path, writer(), false); }
    const detail::Grown& writer() const {
        if (!in_.empty()) throw Error(std::to_string(in_.size()) + " lists or records are not ended");
        return *root_;
    }

private:
    std::shared_ptr<detail::Grown> root_;
    std::vector<std::pair<detail::Grown::Kind*, detail::Grown*>> in_;

    detail::Grown& next() {
        if (in_.empty()) return *root_;
        auto& top = in_.back();
        if (!top.second) throw Error("a value in a record: field(name) says where it goes");
        if (top.first->what != detail::Grown::LIST && top.second->size() > top.first->n) throw Error("a field is given twice in one record");
        return *top.second;
    }
};

/** A missing element, for Builder, and None among the arguments of functions. */
inline constexpr std::monostate none{};

/** An array that was written by Sheaf (':sheaf write x to x.safetensors', to_safetensors) or by sf::save, read without Java. */
inline Element load(const std::string& path) { return detail::whole(detail::Opening::of(detail::content(path))); }

/** Writes a value, such as nested containers, as a file that sf::load, Sheaf and the other bridges read. */
template <class T> void save(const std::string& path, const T& value) { detail::into(path, detail::columns(value), !detail::is_many<T>); }

}  // namespace sheaf
}  // namespace sphere

// ---------------------------------------------------------------------------------------------------------------------
// The process that has the arrays
// ---------------------------------------------------------------------------------------------------------------------

#ifdef _WIN32
// the few functions of Windows that are needed, as its documentation has them: windows.h would bring names such as near and min
struct _SECURITY_ATTRIBUTES;
struct _STARTUPINFOW;
struct _PROCESS_INFORMATION;
extern "C" {
__declspec(dllimport) int __stdcall CreatePipe(void**, void**, struct _SECURITY_ATTRIBUTES*, unsigned long);
__declspec(dllimport) int __stdcall SetHandleInformation(void*, unsigned long, unsigned long);
__declspec(dllimport) int __stdcall CloseHandle(void*);
__declspec(dllimport) unsigned long __stdcall WaitForSingleObject(void*, unsigned long);
__declspec(dllimport) int __stdcall CreateProcessW(const wchar_t*, wchar_t*, struct _SECURITY_ATTRIBUTES*, struct _SECURITY_ATTRIBUTES*, int, unsigned long,
    void*, const wchar_t*, struct _STARTUPINFOW*, struct _PROCESS_INFORMATION*);
}
#endif

namespace sphere {
namespace sheaf {
namespace detail {

inline std::string environment(const char* name) {
#ifdef _WIN32
    const wchar_t* const v = _wgetenv(wide(name).c_str());
    return v ? narrow(v) : "";
#else
    const char* const v = std::getenv(name);
    return v ? v : "";
#endif
}

inline bool is_file(const std::string& path) {
    std::FILE* const f = path.empty() ? nullptr : file(path, "rb");
    if (f) std::fclose(f);
    return f != nullptr;
}

/** A name that Windows gives a file as Linux has it, when this program runs in its subsystem for Linux. */
inline std::string native(std::string path) {
#ifndef _WIN32
    if (path.size() > 2 && path[1] == ':' && (path[2] == '\\' || path[2] == '/')) {
        path = std::string("/mnt/") + static_cast<char>(path[0] | 32) + path.substr(2);
        std::replace(path.begin(), path.end(), '\\', '/');
    }
#endif
    return path;
}

/** Sphere's folder: the one SPHERE_HOME says, or the one this header is in, where it was compiled or where Sphere keeps it. */
inline std::string sphere() {
    const std::string here = __FILE__, lib = environment("SPHERE_BRIDGE_LIB");
    const std::size_t cut = here.find_last_of("/\\");
    std::vector<std::string> all = {environment("SPHERE_HOME")};
    if (!lib.empty()) all.push_back(lib + "/../../..");
    if (cut != std::string::npos) {
        all.push_back(here.substr(0, cut) + "/../../..");
        all.push_back(here.substr(0, cut) + "/../../../../../..");
    }
    for (const auto& a : all) {
        const std::string f = native(a);
        if (!f.empty() && (is_file(f + "/Sphere.jar") || is_file(f + "/settings.conf"))) return f;
    }
    return "";
}

inline std::string classes() {
    const std::string given = environment("SPHERE_SHEAF_CLASSPATH"), root = sphere();
    if (!given.empty()) return given;
    if (!root.empty() && is_file(root + "/Sphere.jar")) return root + "/Sphere.jar";
    if (!root.empty() && is_file(root + "/bin/com/sphere/core/sheaf/Main.class")) return root + "/bin";
    throw Error("Sphere.jar is not found: set SPHERE_HOME to Sphere's folder", "process");
}

/** The programs java that may run it, the one that Sphere uses first. */
inline std::vector<std::string> javas() {
    std::vector<std::string> found = {environment("SPHERE_SHEAF_JAVA")};
    const std::string root = sphere();
    if (is_file(root + "/settings.conf")) {
        std::map<std::string, std::string> said;
        std::istringstream lines(content(root + "/settings.conf"));
        for (std::string line; std::getline(lines, line);) {
            const std::size_t eq = line.find('=');
            const std::size_t a = line.find_first_not_of(" \t"), b = line.find_last_not_of(" \t\r\"");
            if (eq == std::string::npos || line[a] == '#' || b <= eq) continue;
            const std::size_t v = line.find_first_not_of(" \t\"", eq + 1);
            said[line.substr(a, line.find_last_not_of(" \t", eq - 1) - a + 1)] = line.substr(v, b - v + 1);
        }
        found.push_back(said["JAVA_ALTER"]);
        found.push_back(said["JAVA_EXEC"]);
    }
    if (!environment("JAVA_HOME").empty()) found.push_back(environment("JAVA_HOME") + "/bin/java");
#ifdef _WIN32
    const char between = ';';
#else
    const char between = ':';
#endif
    std::istringstream folders(environment("PATH"));
    for (std::string f; std::getline(folders, f, between);)
        if (!f.empty()) found.push_back(f + "/java");
    std::vector<std::string> out;
    for (const auto& j : found) {
        for (const std::string& p : {native(j), native(j) + ".exe"}) {
            if (!j.empty() && is_file(p) && std::find(out.begin(), out.end(), p) == out.end()) {
                out.push_back(p);
                break;
            }
        }
    }
    return out;
}

/** A program with its input and its output in the hands of this one. */
class Process {
public:
    Process() = default;
    Process(const Process&) = delete;
    Process& operator=(const Process&) = delete;
    ~Process() { close(); }

    bool running() const { return in_ >= 0; }

    bool start(const std::vector<std::string>& command, const std::string& errors) {
#ifdef _WIN32
        struct {
            unsigned long size;
            void* descriptor;
            int inherit;
        } shared = {0, nullptr, 1};
        shared.size = sizeof shared;
        struct {
            unsigned long size;
            wchar_t *reserved, *desktop, *title;
            unsigned long numbers[7], flags;
            unsigned short show, more;
            unsigned char* data;
            void *in, *out, *err;
        } how;
        struct {
            void *process, *thread;
            unsigned long pid, tid;
        } made = {nullptr, nullptr, 0, 0};
        std::memset(&how, 0, sizeof how);
        how.size = sizeof how;
        std::wstring line;
        for (const auto& c : command) {
            line += line.empty() ? L"\"" : L" \"";
            line += wide(c) + L"\"";
        }
        void *in = nullptr, *out = nullptr;
        auto* const safe = reinterpret_cast<struct _SECURITY_ATTRIBUTES*>(&shared);
        if (!CreatePipe(&how.in, &in, safe, 1 << 16)) return false;
        if (!CreatePipe(&out, &how.out, safe, 1 << 16)) {
            CloseHandle(how.in);
            CloseHandle(in);
            return false;
        }
        SetHandleInformation(in, 1, 0);
        SetHandleInformation(out, 1, 0);
        // what it says of itself goes to a file, which is read when it does not start
        std::FILE* const f = file(errors, "wb");
        const int kept = f ? _dup(_fileno(f)) : -1;
        how.err = kept >= 0 ? reinterpret_cast<void*>(_get_osfhandle(kept)) : how.out;
        if (kept >= 0) SetHandleInformation(how.err, 1, 1);
        how.flags = 0x100;
        const bool good = CreateProcessW(nullptr, &line[0], nullptr, nullptr, 1, 0x08000000, nullptr, nullptr, reinterpret_cast<struct _STARTUPINFOW*>(&how),
            reinterpret_cast<struct _PROCESS_INFORMATION*>(&made)) != 0;
        if (f) std::fclose(f);
        if (kept >= 0) _close(kept);
        CloseHandle(how.in);
        CloseHandle(how.out);
        if (!good) {
            CloseHandle(in);
            CloseHandle(out);
            return false;
        }
        CloseHandle(made.thread);
        process_ = made.process;
        in_ = _open_osfhandle(reinterpret_cast<std::intptr_t>(in), _O_BINARY);
        out_ = _open_osfhandle(reinterpret_cast<std::intptr_t>(out), _O_BINARY | _O_RDONLY);
#else
        int in[2], out[2];
        if (pipe(in) != 0) return false;
        if (pipe(out) != 0) {
            ::close(in[0]);
            ::close(in[1]);
            return false;
        }
        std::vector<char*> args;
        for (const auto& c : command) args.push_back(const_cast<char*>(c.c_str()));
        args.push_back(nullptr);
        const int err = ::open(errors.c_str(), O_CREAT | O_WRONLY | O_TRUNC, 0600);
        fcntl(in[1], F_SETFD, FD_CLOEXEC);
        fcntl(out[0], F_SETFD, FD_CLOEXEC);
        process_ = fork();
        if (process_ == 0) {
            dup2(in[0], 0);
            dup2(out[1], 1);
            if (err >= 0) dup2(err, 2);
            ::close(in[0]);
            ::close(out[1]);
            execv(args[0], args.data());
            _exit(127);
        }
        ::close(in[0]);
        ::close(out[1]);
        if (err >= 0) ::close(err);
        in_ = in[1];
        out_ = out[0];
        if (process_ < 0) {
            close();
            return false;
        }
#endif
        rest_.clear();
        return true;
    }

    bool write(const std::string& s) {
#ifndef _WIN32
        // writing to a program that has ended is an error here, not the end of this program
        struct sigaction quiet, was;
        std::memset(&quiet, 0, sizeof quiet);
        quiet.sa_handler = SIG_IGN;
        sigaction(SIGPIPE, &quiet, &was);
#endif
        std::size_t at = 0;
        while (at < s.size()) {
            const std::size_t some = (std::min)(s.size() - at, static_cast<std::size_t>(1) << 20);
#ifdef _WIN32
            const int n = _write(in_, s.data() + at, static_cast<unsigned>(some));
#else
            const ssize_t n = ::write(in_, s.data() + at, some);
            if (n < 0 && errno == EINTR) continue;
#endif
            if (n <= 0) break;
            at += static_cast<std::size_t>(n);
        }
#ifndef _WIN32
        sigaction(SIGPIPE, &was, nullptr);
#endif
        return at == s.size();
    }

    /** The next line, without its end; false when there is no more. */
    bool line(std::string& out) {
        for (std::size_t seen = 0;;) {
            const std::size_t end = rest_.find('\n', seen);
            if (end != std::string::npos) {
                out = rest_.substr(0, end);
                rest_.erase(0, end + 1);
                return true;
            }
            seen = rest_.size();
            char b[1 << 14];
#ifdef _WIN32
            const int n = _read(out_, b, sizeof b);
#else
            const ssize_t n = ::read(out_, b, sizeof b);
            if (n < 0 && errno == EINTR) continue;
#endif
            if (n <= 0) return false;
            rest_.append(b, static_cast<std::size_t>(n));
        }
    }

    /** Tells it that nothing more comes, and waits for its end. */
    void close() {
        if (in_ < 0) return;
#ifdef _WIN32
        _close(in_);
        WaitForSingleObject(process_, 10000);
        CloseHandle(process_);
        _close(out_);
#else
        ::close(in_);
        ::close(out_);
        if (process_ > 0) waitpid(process_, nullptr, 0);
#endif
        in_ = out_ = -1;
    }

private:
    int in_ = -1, out_ = -1;
#ifdef _WIN32
    void* process_ = nullptr;
#else
    pid_t process_ = -1;
#endif
    std::string rest_;
};

/** A session: the process, started when it is first asked something, and the names that are no longer needed. */
class Core {
public:
    using Said = std::vector<std::pair<std::string, std::string>>;

    Core(std::string memory, std::string java) : memory_(std::move(memory)), java_(std::move(java)) {}
    Core(const Core&) = delete;
    Core& operator=(const Core&) = delete;
    ~Core() { end(); }

    /** One question, as Main in com.sphere.core.sheaf tells them, and its answer; what is said is JSON already. */
    Json ask(const std::string& what, const Said& said = {}) {
        const std::lock_guard<std::recursive_mutex> lock(mutex_);
        if (ended_) throw Error("the session is closed", "process");
        if (!process_.running()) start();
        std::string q = "{\"id\": " + std::to_string(++asked_) + ", \"do\": " + Json::quoted(what);
        for (const auto& s : said) q += ", " + Json::quoted(s.first) + ": " + s.second;
        {
            const std::lock_guard<std::mutex> l(gone_mutex_);
            if (!gone_.empty()) {
                q += ", \"drop\": [";
                for (std::size_t i = 0; i < gone_.size(); i++) q += (i ? ", " : "") + Json::quoted(gone_[i]);
                q += "]";
                gone_.clear();
            }
        }
        const std::string now = current();
        if (now != folder_now_) {
            q += ", \"folder\": " + Json::quoted(there(now));
            folder_now_ = now;
        }
        std::string line;
        if (!process_.write(q + "}\n") || !process_.line(line)) {
            process_.close();
            const std::string e = errors();
            ended_ = true;
            throw Error("the process of Sheaf has ended" + (e.empty() ? "" : ": " + e), "process");
        }
        Json a = Json::parse(line);
        if (!a["ok"].truth()) throw Error(a["error"].text, a.find("kind") ? a["kind"].text : "value");
        return a;
    }

    void drop(const std::string& name) {
        const std::lock_guard<std::mutex> l(gone_mutex_);
        gone_.push_back(name);
    }

    std::string name() {
        const std::lock_guard<std::mutex> l(gone_mutex_);
        return "_c" + std::to_string(++named_);
    }

    /** A file for this session, which is taken away at its end. */
    std::string path(const std::string& what) {
        const std::lock_guard<std::recursive_mutex> lock(mutex_);
        if (!process_.running() && !ended_) start();
        files_.push_back(folder_ + "/" + what);
        return files_.back();
    }

    /** A name of a file as the process has it: a java of Windows started from Linux wants the names of Windows. */
    std::string there(const std::string& p) const {
        return translated_ && p.size() > 6 && p.compare(0, 5, "/mnt/") == 0 && p[6] == '/' ? std::string(1, static_cast<char>(p[5] & ~32)) + ":" + p.substr(6) : p;
    }

    /** Ends the process, and takes its files away. */
    void end() {
        const std::lock_guard<std::recursive_mutex> lock(mutex_);
        if (!ended_) process_.close();
        ended_ = true;
        clean();
    }

    /** The bytes that an answer has or tells the file of, which is taken away. */
    static std::string taken(const Json& a) {
        if (const Json* d = a.find("data")) return unbase64(d->text);
        const std::string p = native(a["path"].text);
        const std::string out = content(p);
        remove(p);
        return out;
    }

    static void remove(const std::string& p) {
#ifdef _WIN32
        _wremove(wide(p).c_str());
#else
        std::remove(p.c_str());
#endif
    }

private:
    std::string memory_, java_, folder_, folder_now_;
    Process process_;
    std::recursive_mutex mutex_;
    std::mutex gone_mutex_;
    std::vector<std::string> gone_, files_;
    std::int64_t asked_ = 0, named_ = 0;
    bool translated_ = false, ended_ = false;

    static std::string current() {
#ifdef _WIN32
        wchar_t* const p = _wgetcwd(nullptr, 0);
        const std::string out = p ? narrow(p) : "";
#else
        char* const p = getcwd(nullptr, 0);
        const std::string out = p ? p : "";
#endif
        std::free(p);
        return out;
    }

    static bool make(const std::string& folder) {
#ifdef _WIN32
        return _wmkdir(wide(folder).c_str()) == 0;
#else
        return mkdir(folder.c_str(), 0700) == 0;
#endif
    }

    std::string errors() const {
        std::string e;
        try {
            e = content(folder_ + "/said.txt");
        } catch (const Error&) {
        }
        e = e.size() > 2000 ? e.substr(e.size() - 2000) : e;
        const std::size_t end = e.find_last_not_of(" \r\n\t");
        return end == std::string::npos ? "" : e.substr(0, end + 1);
    }

    void clean() {
        for (const auto& f : files_) remove(f);
        files_.clear();
        if (folder_.empty()) return;
        remove(folder_ + "/said.txt");
#ifdef _WIN32
        _wrmdir(wide(folder_).c_str());
#else
        rmdir(folder_.c_str());
#endif
        folder_.clear();
    }

    void start() {
        const std::string root = sphere(), jar = classes();
        const std::vector<std::string> all = java_.empty() ? javas() : std::vector<std::string>{java_};
        const std::string memory = memory_.empty() ? environment("SPHERE_SHEAF_MEMORY") : memory_;
        std::string said;
        for (const auto& java : all) {
#ifdef _WIN32
            const std::string base = environment("TEMP").empty() ? "." : environment("TEMP");
#else
            translated_ = java.size() > 4 && java.compare(java.size() - 4, 4, ".exe") == 0;
            const std::string tmp = environment("TMPDIR"), base = translated_ ? root : tmp.empty() ? "/tmp" : tmp;
#endif
            const auto t = std::chrono::steady_clock::now().time_since_epoch().count() ^ static_cast<long long>(reinterpret_cast<std::uintptr_t>(this) >> 4);
            for (int k = 0; k < 100; k++) {
                folder_ = base + "/sheaf-" + std::to_string((t + k * 7919) & 0xFFFFFFFFFFFFLL);
                if (make(folder_)) break;
            }
            std::vector<std::string> command = {java, "-Djava.awt.headless=true", "-Dfile.encoding=UTF-8"};
            if (!memory.empty()) command.push_back("-Xmx" + memory);
            const std::string build = root + "/config/bridge/build";
            if (jar.size() > 4 && jar.compare(jar.size() - 4, 4, ".jar") == 0 && (is_file(build + "/sheaf.jsa") || make(build) || is_file(root + "/config/bridge/lib/sphere_sheaf.hpp"))) {
                // Java keeps its classes ready, and starts in half the time from the second time on
                for (const std::string& o : {std::string("-XX:+AutoCreateSharedArchive"), "-XX:SharedArchiveFile=" + there(build + "/sheaf.jsa"), std::string("-Xlog:cds=off"), std::string("-Xlog:cds+dynamic=off")}) command.push_back(o);
            }
            for (const std::string& o : {std::string("-cp"), there(jar), std::string("com.sphere.core.sheaf.Main"), std::string("serve"), there(folder_)}) command.push_back(o);
            std::string first;
            if (process_.start(command, folder_ + "/said.txt") && process_.line(first) && first.compare(0, 8, "{\"sheaf\"") == 0) {
                folder_now_.clear();
                return;
            }
            process_.close();
            const std::string e = errors();
            said += "\n  " + java + ": " + (e.find("ClassNotFoundException") != std::string::npos ? "this Sphere has no Sheaf yet, build it again (run.bat)"
                : e.find("UnsupportedClassVersion") != std::string::npos ? "older than what Sphere is made for" : e.empty() ? first : e);
            clean();
        }
        throw Error(said.empty() ? "no java is found: set SPHERE_SHEAF_JAVA to one" : "Sheaf did not start" + said, "process");
    }
};

/** A number or a text of an answer as an element. */
inline Element scalar(const Json& v) {
    if (v.sort == Json::NONE) return Element();
    const auto t = std::make_shared<Tree>();
    t->n = 1;
    std::string b(8, '\0');
    const auto number = [&](const char* primitive, Number n, const auto& x) {
        t->sort = Tree::NUMBERS;
        t->primitive = primitive;
        t->number = n;
        std::memcpy(&b[0], &x, sizeof x);
    };
    if (v.sort == Json::TEXT) {
        t->sort = Tree::TEXT;
        const std::int32_t n = static_cast<std::int32_t>(v.text.size());
        std::memcpy(&b[4], &n, 4);
        b += v.text;
    } else if (v.sort == Json::BOOL) number("bool", Number::BOOL, v.number != 0);
    else if (v.text.find_first_of(".eEaI") != std::string::npos) number("float64", Number::F64, v.number);
    else if (v.text[0] != '-' && v.number >= 9223372036854775807.0) number("uint64", Number::U64, static_cast<std::uint64_t>(std::strtoull(v.text.c_str(), nullptr, 10)));
    else number("int64", Number::I64, v.whole());
    t->bytes = std::make_shared<const std::string>(std::move(b));
    t->data = t->bytes->data() + (t->sort == Tree::TEXT ? 8 : 0);
    if (t->sort == Tree::TEXT) t->starts = reinterpret_cast<const std::int32_t*>(t->bytes->data());
    return Element(t, 0);
}

/** What a name in a session is, until nobody has it any more. */
struct Held {
    std::shared_ptr<Core> core;
    std::string name, is = "value", type;
    bool single = true;
    std::size_t length = 0;
    std::vector<std::string> fields;
    Json value;
    bool said = false;                                     // whether value is all of it
    bool lent = false;                                     // a name somebody gave it, which stays
    std::mutex mutex;
    std::map<std::string, Element> here;

    ~Held() {
        if (core && !lent && !name.empty()) core->drop(name);
    }
};

}  // namespace detail

// ---------------------------------------------------------------------------------------------------------------------
// Arrays of a session
// ---------------------------------------------------------------------------------------------------------------------

/** Text of the language where a value is expected: sf::arg("where") = sf::code("lambda a, b: a.pt > b.pt"). */
struct code {
    std::string text;
    explicit code(std::string t) : text(std::move(t)) {}
};

/** An argument with its name: sf::arg("axis") = 1. */
template <class V> struct Named {
    std::string name;
    V value;
};
struct arg {
    std::string name;
    explicit arg(std::string n) : name(std::move(n)) {}
    template <class V> Named<V> operator=(V v) const { return {name, std::move(v)}; }
};

/** The elements from one place to another, everything when none is said: x(sf::slice(), sf::slice(0, 2)). */
struct slice {
    std::optional<std::int64_t> from, to, step;
    slice() = default;
    slice(std::optional<std::int64_t> a, std::optional<std::int64_t> b, std::optional<std::int64_t> s = {}) : from(a), to(b), step(s) {}
};

/** As many whole dimensions as there are between the others. */
struct Rest {};
inline constexpr Rest rest{};

class Array;
/** Names with their values, for functions such as zip: s.call("zip", sf::dict{{"pt", pt}, {"eta", eta}}). */
using dict = std::vector<std::pair<std::string, Array>>;

/**
 * A value of a session: an array, one element, a function. Operators, brackets and functions ask the session for a new one, and
 * nothing is computed until somebody looks: at number(), as<T>(), each<T>(), local(), or by printing.
 */
class Array {
public:
    Array() = default;
    Array(std::shared_ptr<detail::Core> core, const std::string& name, const detail::Json& a, bool lent = false);

    /** Its type, in the language of types: "3 * var * {pt: float64}". */
    const std::string& type() const { return held().type; }
    /** What it is: value, array, function, tuple, list or record. */
    const std::string& is() const { return held().is; }
    /** Its name in the session. */
    const std::string& name() const { return held().name; }
    bool single() const { return held().single; }
    std::size_t size() const { return held().length; }
    const std::vector<std::string>& fields() const { return held().fields; }

    double number() const { return as<double>(); }
    std::int64_t whole() const { return as<std::int64_t>(); }
    bool truth() const { return as<bool>(); }
    std::string text() const { return as<std::string>(); }

    /** All of it as a type of yours, a container unless it is one element; of records only the fields of a SHEAF_RECORD come here. */
    template <class T> T as() const { return narrow<T>().template as<T>(); }
    /** Its elements as such a type, one after another: for (const auto& mu : ev["muon"].each<std::vector<Muon>>()). */
    template <class T> Each<T> each() const { return narrow<T>().template each<T>(); }
    /** All of it here, as elements that know what they are. */
    Element local() const { return here({}); }
    Element::Iterator begin() const { return local().begin(); }
    Element::Iterator end() const { return local().end(); }

    /** A function of ':sheaf list' with this array as its first argument. */
    template <class... A> Array call(const std::string& function, const A&... a) const;
    /** What its records know: ev["muon"].method("deltaR", other). */
    template <class... A> Array method(const std::string& name, const A&... a) const;
    /** A field, or a quantity that records know, such as the mass of vectors. */
    Array operator[](const std::string& field) const;
    Array operator[](const char* field) const { return (*this)[std::string(field)]; }
    /** Elements: a place, a slice, places or conditions, also lists of them for lists. */
    template <class I, class = std::enable_if_t<!std::is_convertible_v<const I&, std::string_view>>> Array operator[](const I& i) const { return (*this)(i); }
    /** The same in several dimensions: x(sf::slice(), 0). */
    template <class... I> Array operator()(const I&... i) const;
    /** With a field more, or another in its place. */
    template <class V> Array with(const std::string& field, const V& value) const { return call("with_field", value, field); }

    /** The first rows as a table. */
    std::string show(int rows = 20) const {
        return held().core->ask("show", {{"name", detail::Json::quoted(name())}, {"rows", std::to_string(rows)}})["text"].text;
    }
    /** How it is computed. */
    std::string explain() const { return held().core->ask("explain", {{"name", detail::Json::quoted(name())}})["text"].text; }
    /** Writes it, the ending of the name says how: .parquet .root .feather .json .csv .npy .avro .safetensors .sheaf */
    void save(const std::string& path) const;

    const std::shared_ptr<detail::Core>& core() const { return held().core; }

private:
    std::shared_ptr<detail::Held> held_;

    detail::Held& held() const {
        if (!held_) throw Error("no array: this sf::Array was given no value yet");
        return *held_;
    }
    Element here(const std::vector<std::string>& only) const;
    template <class T> Element narrow() const {
        std::vector<std::string> only;
        return here(detail::wants<T>(only, "") ? only : std::vector<std::string>());
    }
};

inline std::ostream& operator<<(std::ostream& out, const Array& x) { return out << x.show(); }

namespace detail {

template <class T> struct is_named : std::false_type {};
template <class V> struct is_named<Named<V>> : std::true_type {};

/** Values as the language writes them; what is long goes to the session first, and is dropped after. */
class Texts {
public:
    explicit Texts(std::shared_ptr<Core> core) : core_(std::move(core)) {}

    template <class V> std::string of(const V& v) {
        if constexpr (std::is_same_v<V, Array>) {
            if (v.core() == core_) return v.name();
            // of another session: it travels through this program
            return put(Core::taken(v.core()->ask("get", {{"name", Json::quoted(v.name())}})));
        } else if constexpr (is_named<V>::value) return v.name + "=" + of(v.value);
        else if constexpr (std::is_same_v<V, code>) return "(" + v.text + ")";
        else if constexpr (std::is_same_v<V, slice>) return bound(v.from) + ":" + bound(v.to) + (v.step ? ":" + bound(v.step) : "");
        else if constexpr (std::is_same_v<V, Rest>) return "...";
        else if constexpr (std::is_same_v<V, std::monostate> || std::is_same_v<V, std::nullopt_t>) return "None";
        else if constexpr (std::is_same_v<V, bool>) return v ? "True" : "False";
        else if constexpr (std::is_enum_v<V>) return of(static_cast<std::underlying_type_t<V>>(v));
        else if constexpr (std::is_integral_v<V>) return v < V(0) ? "(" + std::to_string(v) + ")" : std::to_string(v);
        else if constexpr (std::is_floating_point_v<V>) return v != v ? "nan" : std::isinf(v) ? (v > 0 ? "inf" : "(-inf)") : std::signbit(v) ? "(" + digits(v, sizeof(V) == 4) + ")" : digits(v, sizeof(V) == 4);
        else if constexpr (is_complex<V>::value) return "complex(" + of(v.real()) + ", " + of(v.imag()) + ")";
        else if constexpr (std::is_convertible_v<const V&, std::string_view>) return Json::quoted(std::string(std::string_view(v)));
        else if constexpr (std::is_same_v<V, dict>) {
            std::string out = "{";
            for (const auto& e : v) out += (out.size() > 1 ? ", " : "") + Json::quoted(e.first) + ": " + of(e.second);
            return out + "}";
        } else if constexpr (is_list<V>) {
            using U = std::remove_const_t<typename V::value_type>;
            if constexpr (std::is_same_v<U, Array> || std::is_convertible_v<const U&, std::string_view> || (is_number<U> && !is_complex<U>::value)) {
                if (std::is_same_v<U, Array> || std::distance(v.begin(), v.end()) <= 100) {
                    std::string out = "[";
                    for (const auto& e : v) out += (out.size() > 1 ? ", " : "") + of(static_cast<const U&>(e));
                    return out + "]";
                }
            }
            if constexpr (!std::is_same_v<U, Array>) return put(detail::bytes(columns(v), false));
        } else if constexpr (is_writer<V>::value) return put(detail::bytes(v.writer(), false));
        else return put(detail::bytes(columns(v), !is_many<V>));
    }

    template <class... A> std::string list(const A&... a) {
        std::string out;
        ((out += (out.empty() ? "" : ", ") + of(a)), ...);
        return out;
    }

    /** Bytes of an array under a name of the session. */
    Json ask(const std::string& name, const std::string& bytes) {
        if (bytes.size() < 48000) return core_->ask("put", {{"name", Json::quoted(name)}, {"data", "\"" + base64(bytes) + "\""}});
        const std::string p = core_->path(name + ".safetensors");
        std::FILE* const f = file(p, "wb");
        const bool good = f && std::fwrite(bytes.data(), 1, bytes.size(), f) == bytes.size();
        if (f) std::fclose(f);
        if (!good) throw Error(p + " cannot be written: is the disk full?", "file");
        Json a = core_->ask("put", {{"name", Json::quoted(name)}, {"path", Json::quoted(core_->there(p))}});
        Core::remove(p);
        return a;
    }

private:
    std::shared_ptr<Core> core_;
    std::vector<Array> kept_;

    template <class V, class = void> struct is_writer : std::false_type {};
    template <class V> struct is_writer<V, std::void_t<decltype(std::declval<const V&>().writer())>> : std::true_type {};

    static std::string bound(const std::optional<std::int64_t>& v) { return v ? std::to_string(*v) : ""; }
    std::string put(const std::string& bytes) {
        const std::string name = core_->name();
        kept_.emplace_back(core_, name, ask(name, bytes));
        return name;
    }
};

inline Array evaluated(const std::shared_ptr<Core>& core, const std::string& text, const Core::Said& more = {}) {
    const std::string name = core->name();
    Core::Said said = {{"text", Json::quoted(text)}, {"name", Json::quoted(name)}};
    said.insert(said.end(), more.begin(), more.end());
    return Array(core, name, core->ask("run", said));
}

/** Whether something is an array of a session, or has one in it. */
template <class T> struct has_array : std::is_same<T, Array> {};
template <> struct has_array<dict> : std::true_type {};
template <> struct has_array<std::vector<Array>> : std::true_type {};
template <> struct has_array<std::initializer_list<Array>> : std::true_type {};
template <class V> struct has_array<Named<V>> : has_array<V> {};

template <class T> void session_of(std::shared_ptr<Core>& out, const T& v) {
    if constexpr (std::is_same_v<T, Array>) out = out ? out : v.core();
    else if constexpr (std::is_same_v<T, dict>) {
        for (const auto& e : v) out = out ? out : e.second.core();
    } else if constexpr (is_named<T>::value) session_of(out, v.value);
    else if constexpr (has_array<T>::value) {
        for (const auto& e : v) out = out ? out : e.core();
    }
}

template <class... A> Array called_with(const std::string& function, const A&... a) {
    std::shared_ptr<Core> core;
    (session_of(core, a), ...);
    if (!core) throw Error(function + " of no array: Session::call says in which session");
    Texts t(core);
    return evaluated(core, function + "(" + t.list(a...) + ")");
}

template <class A, class B> Array operated(const char* op, const A& a, const B& b) {
    std::shared_ptr<Core> core;
    session_of(core, a);
    session_of(core, b);
    Texts t(core);
    const std::string x = t.of(a);
    return evaluated(core, x + " " + op + " " + t.of(b));
}

inline bool is_name(const std::string& s) {
    bool good = !s.empty() && !(s[0] >= '0' && s[0] <= '9');
    for (const char c : s) good = good && ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_');
    return good;
}

}  // namespace detail

inline Array::Array(std::shared_ptr<detail::Core> core, const std::string& name, const detail::Json& a, bool lent) : held_(std::make_shared<detail::Held>()) {
    detail::Held& h = *held_;
    h.core = std::move(core);
    h.name = name;
    h.lent = lent;
    h.is = a["is"].text;
    if (const detail::Json* t = a.find("type")) h.type = t->text;
    if (h.is == "array") {
        h.single = a["single"].truth();
        h.length = static_cast<std::size_t>(a["length"].whole());
        for (const auto& f : a["fields"].list) h.fields.push_back(f.text);
    } else if (const detail::Json* items = a.find("items")) {
        h.length = items->list.size();
        h.fields = items->names;
        for (const auto& e : items->list)
            if (const detail::Json* n = e.find("name")) h.core->drop(n->text);
        h.type = h.is;
    } else if (const detail::Json* v = a.find("value")) {
        h.value = *v;
        h.said = true;
        h.length = v->sort == detail::Json::LIST ? v->list.size() : 1;
        if (h.type.empty()) h.type = v->sort == detail::Json::NUMBER ? (v->text.find_first_of(".eNI") == std::string::npos ? "int64" : "float64") : v->sort == detail::Json::TEXT ? "string"
            : v->sort == detail::Json::BOOL ? "bool" : v->sort == detail::Json::NONE ? "nothing" : h.is;
    }
}

inline Element Array::here(const std::vector<std::string>& only) const {
    detail::Held& h = held();
    if (h.is == "function") throw Error("this is a function, not an array");
    std::string key, names;
    for (const auto& o : only) {
        key += o + "\n";
        names += (names.empty() ? "" : ", ") + detail::Json::quoted(o);
    }
    const std::lock_guard<std::mutex> lock(h.mutex);
    auto e = h.here.find("");
    if (e == h.here.end()) e = h.here.find(key);
    if (e != h.here.end()) return e->second;
    if (h.said && h.type.find("time") == std::string::npos && h.type.find("complex") == std::string::npos && h.value.sort <= detail::Json::TEXT)
        return h.here.emplace("", detail::scalar(h.value)).first->second;
    detail::Core::Said said = {{"name", detail::Json::quoted(h.name)}};
    if (!only.empty()) said.emplace_back("only", "[" + names + "]");
    const Element x = detail::whole(detail::Opening::of(detail::Core::taken(h.core->ask("get", said))));
    h.here.emplace(key, x);
    return x;
}

template <class... A> Array Array::call(const std::string& function, const A&... a) const { return detail::called_with(function, *this, a...); }

template <class... A> Array Array::method(const std::string& name, const A&... a) const {
    detail::Texts t(core());
    return detail::evaluated(core(), this->name() + "." + name + "(" + t.list(a...) + ")");
}

inline Array Array::operator[](const std::string& field) const {
    const detail::Held& h = held();
    const bool known = std::find(h.fields.begin(), h.fields.end(), field) != h.fields.end();
    const Array x = detail::evaluated(h.core, known || !detail::is_name(field) ? h.name + "[" + detail::Json::quoted(field) + "]" : h.name + "." + field);
    if (!known && x.is() == "function") {
        std::string all;
        for (const auto& f : h.fields) all += (all.empty() ? "" : ", ") + f;
        throw Error("no field '" + field + "'" + (all.empty() ? " in " + h.type : ": there are " + all) + "; the function " + field + " is call(\"" + field + "\")");
    }
    return x;
}

template <class... I> Array Array::operator()(const I&... i) const {
    detail::Texts t(core());
    return detail::evaluated(core(), name() + "[" + t.list(i...) + "]");
}

inline void Array::save(const std::string& path) const {
    detail::Texts t(core());
    detail::evaluated(core(), "write(" + name() + ", " + t.of(core()->there(path)) + ")");
}

#define SHEAF_OPERATOR(op, text)                                                                                                                           \
    template <class B> Array operator op(const Array& a, const B& b) { return detail::operated(text, a, b); }                                               \
    template <class A, class = std::enable_if_t<!std::is_same_v<A, Array>>> Array operator op(const A& a, const Array& b) { return detail::operated(text, a, b); }
SHEAF_OPERATOR(+, "+")
SHEAF_OPERATOR(-, "-")
SHEAF_OPERATOR(*, "*")
SHEAF_OPERATOR(/, "/")
SHEAF_OPERATOR(%, "%")
SHEAF_OPERATOR(<, "<")
SHEAF_OPERATOR(>, ">")
SHEAF_OPERATOR(<=, "<=")
SHEAF_OPERATOR(>=, ">=")
SHEAF_OPERATOR(==, "==")
SHEAF_OPERATOR(!=, "!=")
SHEAF_OPERATOR(&, "&")
SHEAF_OPERATOR(|, "|")
SHEAF_OPERATOR(^, "^")
SHEAF_OPERATOR(&&, "&")
SHEAF_OPERATOR(||, "|")
#undef SHEAF_OPERATOR
inline Array operator-(const Array& a) { return detail::evaluated(a.core(), "-" + a.name()); }
inline Array operator~(const Array& a) { return detail::evaluated(a.core(), "~" + a.name()); }
inline Array operator!(const Array& a) { return ~a; }
template <class B> Array& operator+=(Array& a, const B& b) { return a = a + b; }
template <class B> Array& operator-=(Array& a, const B& b) { return a = a - b; }
template <class B> Array& operator*=(Array& a, const B& b) { return a = a * b; }
template <class B> Array& operator/=(Array& a, const B& b) { return a = a / b; }

/**
 * A Java process with arrays of its own, and names for them. It starts with the first question, and ends when the session and
 * all arrays of it are gone. Several threads may ask, one question at a time.
 */
class Session {
public:
    explicit Session(std::string memory = "", std::string java = "") : core_(std::make_shared<detail::Core>(std::move(memory), std::move(java))) {}

    /**
     * Runs lines of the language, and gives the value of the last one. Arrays and values of the program take part under the
     * names they are given: s.run("sum(x * w, axis=1)", sf::arg("x") = x, sf::arg("w") = weights).
     */
    template <class... V> Array run(const std::string& text, const Named<V>&... with) {
        std::vector<Array> kept;
        std::string all;
        [[maybe_unused]] const auto lend = [&](const auto& n) {
            kept.push_back(value(n.value));
            all += (all.empty() ? "" : ", ") + detail::Json::quoted(n.name) + ": " + detail::Json::quoted(kept.back().name());
        };
        (lend(with), ...);
        return detail::evaluated(core_, text, all.empty() ? detail::Core::Said() : detail::Core::Said{{"with", "{" + all + "}"}});
    }

    /** Teaches kinds of records what they know: s.define("Jet(Momentum4D):\n    width = sqrt(sum(self.dr ** 2, axis=-1))"). */
    void define(const std::string& text) { run(text); }

    /** The arrays of a file or a folder, read when they are needed and no further; arguments are those of 'read'. */
    template <class... V> Array open(const std::string& path, const Named<V>&... more) { return call("read", core_->there(path), more...); }
    /** The same under a name that the language then knows. */
    template <class... V> Array open(const std::string& name, const std::string& path, const Named<V>&... more) { return set(name, open(path, more...)); }

    /** An array of nested containers, SHEAF_RECORDs, a Column or a Builder; anything else is one element. */
    template <class T> Array array(const T& value) {
        const std::string name = core_->name();
        detail::Texts t(core_);
        if constexpr (std::is_same_v<T, Builder> || is_column<T>::value) return Array(core_, name, t.ask(name, detail::bytes(value.writer(), false)));
        else return Array(core_, name, t.ask(name, detail::bytes(detail::columns(value), !detail::is_many<T>)));
    }

    /** A function of ':sheaf list'. */
    template <class... A> Array call(const std::string& function, const A&... a) {
        detail::Texts t(core_);
        return detail::evaluated(core_, function + "(" + t.list(a...) + ")");
    }

    /** What the language calls by this name. */
    Array operator[](const std::string& name) { return detail::evaluated(core_, name); }
    /** Gives a value a name in the language. */
    template <class T> Array set(const std::string& name, const T& v) {
        const Array x = value(v);
        return Array(core_, name, core_->ask("run", {{"text", detail::Json::quoted(x.name())}, {"name", detail::Json::quoted(name)}}), true);
    }

    std::vector<std::string> names() {
        std::vector<std::string> out;
        const detail::Json a = core_->ask("names");
        for (const auto& e : a["value"].names)
            if (e[0] != '_') out.push_back(e);
        return out;
    }
    /** The columns of files that an expression would read, for each name that has some. */
    std::map<std::string, std::vector<std::string>> needs(const std::string& text) {
        std::map<std::string, std::vector<std::string>> out;
        const detail::Json a = core_->ask("needs", {{"text", detail::Json::quoted(text)}});
        const detail::Json& all = a["value"];
        for (std::size_t i = 0; i < all.names.size(); i++)
            for (const auto& c : all.list[i].list) out[all.names[i]].push_back(c.text);
        return out;
    }
    /** What a function does. */
    std::string help(const std::string& function) { return core_->ask("about", {{"name", detail::Json::quoted(function)}})["text"].text; }

    void forget(const std::string& name) { core_->drop(name); }
    /** Ends the process: the arrays of it that were not looked at are gone. */
    void close() { core_->end(); }

    const std::shared_ptr<detail::Core>& core() const { return core_; }

private:
    std::shared_ptr<detail::Core> core_;

    template <class T> struct is_column : std::false_type {};
    template <class T> struct is_column<Column<T>> : std::true_type {};

    template <class T> Array value(const T& v) {
        if constexpr (std::is_same_v<T, Array>) {
            if (v.core() == core_) return v;
        }
        detail::Texts t(core_);
        return detail::evaluated(core_, t.of(v));
    }
};

/** The session of programs that need only one. */
inline Session& session() {
    static Session one;
    return one;
}

/** An array as a data frame of ROOT: auto df = sf::frame<ROOT::RDataFrame>(ev); lists of records muon are nmuon, muon_pt, ... */
template <class Frame> Frame frame(const Array& x, const std::string& tree = "Events") {
    const std::string path = x.core()->path("frame" + x.name() + ".root");
    x.call("to_root", x.core()->there(path), arg("tree") = tree);
    return Frame(tree, path);
}

/** Columns of a data frame of ROOT, all or those named, as an array of a session: columns muon_pt, muon_eta are the records muon. */
template <class Frame> Array from_frame(Session& s, Frame& df, const std::vector<std::string>& columns = {}, const std::string& tree = "Events") {
    const std::string path = s.core()->path("snapshot" + s.core()->name() + ".root");
    if (columns.empty()) df.Snapshot(tree, path);
    else df.Snapshot(tree, path, columns);
    return s.call("materialize", s.call("from_rdataframe", s.core()->there(path), arg("tree") = tree));
}

// ---------------------------------------------------------------------------------------------------------------------
// Every function of ':sheaf list' under its own name: sf::sum(x, sf::arg("axis") = 1), sf::concatenate({x, y})
// ---------------------------------------------------------------------------------------------------------------------

#define SHEAF_FUNCTION_AS(name, said)                                                                                                                      \
    template <class... A, class = std::enable_if_t<(detail::has_array<A>::value || ...)>> Array name(const A&... a) { return detail::called_with(said, a...); } \
    template <class... B> Array name(std::initializer_list<Array> x, const B&... b) { return detail::called_with(said, std::vector<Array>(x), b...); }
#define SHEAF_FUNCTION(name) SHEAF_FUNCTION_AS(name, #name)

SHEAF_FUNCTION(all) SHEAF_FUNCTION(almost_equal) SHEAF_FUNCTION(angle) SHEAF_FUNCTION(any) SHEAF_FUNCTION(arange) SHEAF_FUNCTION(argcartesian)
SHEAF_FUNCTION(argcombinations) SHEAF_FUNCTION(argmax) SHEAF_FUNCTION(argmin) SHEAF_FUNCTION(argsort) SHEAF_FUNCTION(array) SHEAF_FUNCTION(array_equal)
SHEAF_FUNCTION(backend) SHEAF_FUNCTION(broadcast_arrays) SHEAF_FUNCTION(broadcast_fields) SHEAF_FUNCTION(cartesian) SHEAF_FUNCTION(categories)
SHEAF_FUNCTION(centered_sumofsquares) SHEAF_FUNCTION(clip) SHEAF_FUNCTION(cluster) SHEAF_FUNCTION(combinations) SHEAF_FUNCTION(complex)
SHEAF_FUNCTION(concatenate) SHEAF_FUNCTION(copy) SHEAF_FUNCTION(corr) SHEAF_FUNCTION(count) SHEAF_FUNCTION(count_nonzero) SHEAF_FUNCTION(covar)
SHEAF_FUNCTION(cumprod) SHEAF_FUNCTION(cumsum) SHEAF_FUNCTION(datetime64) SHEAF_FUNCTION(describe) SHEAF_FUNCTION(difference) SHEAF_FUNCTION(dot)
SHEAF_FUNCTION(drop_none) SHEAF_FUNCTION(enforce_type) SHEAF_FUNCTION(explain) SHEAF_FUNCTION(fields) SHEAF_FUNCTION(fill_none) SHEAF_FUNCTION(firsts)
SHEAF_FUNCTION(flatten) SHEAF_FUNCTION(form) SHEAF_FUNCTION(forth) SHEAF_FUNCTION(forth_listing) SHEAF_FUNCTION(forth_steps) SHEAF_FUNCTION(from_arrow)
SHEAF_FUNCTION(from_arrow_schema) SHEAF_FUNCTION(from_avro_file) SHEAF_FUNCTION(from_buffers) SHEAF_FUNCTION(from_categorical) SHEAF_FUNCTION(from_csv)
SHEAF_FUNCTION(from_dataframe) SHEAF_FUNCTION(from_feather) SHEAF_FUNCTION(from_hepmc) SHEAF_FUNCTION(from_json) SHEAF_FUNCTION(from_lhe)
SHEAF_FUNCTION(from_npy) SHEAF_FUNCTION(from_parquet) SHEAF_FUNCTION(from_raggedtensor) SHEAF_FUNCTION(from_rdataframe) SHEAF_FUNCTION(from_regular)
SHEAF_FUNCTION(from_root) SHEAF_FUNCTION(from_safetensors) SHEAF_FUNCTION(from_sheaf) SHEAF_FUNCTION(full) SHEAF_FUNCTION(full_like) SHEAF_FUNCTION(grad)
SHEAF_FUNCTION(group_by) SHEAF_FUNCTION(histogram) SHEAF_FUNCTION(imag) SHEAF_FUNCTION(index_in) SHEAF_FUNCTION(is_categorical) SHEAF_FUNCTION(is_in)
SHEAF_FUNCTION(is_none) SHEAF_FUNCTION(is_tuple) SHEAF_FUNCTION(is_valid) SHEAF_FUNCTION(isclose) SHEAF_FUNCTION(jvp) SHEAF_FUNCTION(lasts)
SHEAF_FUNCTION(len) SHEAF_FUNCTION(linear_fit) SHEAF_FUNCTION(linspace) SHEAF_FUNCTION(local_index) SHEAF_FUNCTION(mask) SHEAF_FUNCTION(match)
SHEAF_FUNCTION(materialize) SHEAF_FUNCTION(matmul) SHEAF_FUNCTION(max) SHEAF_FUNCTION(mean) SHEAF_FUNCTION(median) SHEAF_FUNCTION(merge_option_of_records)
SHEAF_FUNCTION(merge_union_of_records) SHEAF_FUNCTION(metadata_from_parquet) SHEAF_FUNCTION(min) SHEAF_FUNCTION(moment) SHEAF_FUNCTION(named_axis)
SHEAF_FUNCTION(nan_to_none) SHEAF_FUNCTION(nan_to_num) SHEAF_FUNCTION(nanargmax) SHEAF_FUNCTION(nanargmin) SHEAF_FUNCTION(nanmax) SHEAF_FUNCTION(nanmean)
SHEAF_FUNCTION(nanmin) SHEAF_FUNCTION(nanprod) SHEAF_FUNCTION(nanstd) SHEAF_FUNCTION(nansum) SHEAF_FUNCTION(nanvar) SHEAF_FUNCTION(nbytes)
SHEAF_FUNCTION(ndim) SHEAF_FUNCTION(nearest) SHEAF_FUNCTION(needs) SHEAF_FUNCTION(nest) SHEAF_FUNCTION(num) SHEAF_FUNCTION(ones) SHEAF_FUNCTION(ones_like)
SHEAF_FUNCTION(pack) SHEAF_FUNCTION(pad_none) SHEAF_FUNCTION(parameters) SHEAF_FUNCTION(prod) SHEAF_FUNCTION(ptp) SHEAF_FUNCTION(quantile)
SHEAF_FUNCTION(ravel) SHEAF_FUNCTION(read) SHEAF_FUNCTION(real) SHEAF_FUNCTION(record) SHEAF_FUNCTION(reshape) SHEAF_FUNCTION(reverse)
SHEAF_FUNCTION(round) SHEAF_FUNCTION(run_lengths) SHEAF_FUNCTION(searchsorted) SHEAF_FUNCTION(show) SHEAF_FUNCTION(singletons) SHEAF_FUNCTION(softmax)
SHEAF_FUNCTION(sort) SHEAF_FUNCTION(sort_by) SHEAF_FUNCTION(std) SHEAF_FUNCTION(strings_astype) SHEAF_FUNCTION(structure) SHEAF_FUNCTION(sum)
SHEAF_FUNCTION(sumofpowers) SHEAF_FUNCTION(sumofsquares) SHEAF_FUNCTION(tabulate) SHEAF_FUNCTION(take) SHEAF_FUNCTION(timedelta64) SHEAF_FUNCTION(to_arrow)
SHEAF_FUNCTION(to_arrow_schema) SHEAF_FUNCTION(to_arrow_table) SHEAF_FUNCTION(to_avro_file) SHEAF_FUNCTION(to_backend) SHEAF_FUNCTION(to_buffers)
SHEAF_FUNCTION(to_categorical) SHEAF_FUNCTION(to_csv) SHEAF_FUNCTION(to_dataframe) SHEAF_FUNCTION(to_dense) SHEAF_FUNCTION(to_feather)
SHEAF_FUNCTION(to_json) SHEAF_FUNCTION(to_list) SHEAF_FUNCTION(to_npy) SHEAF_FUNCTION(to_parquet) SHEAF_FUNCTION(to_parquet_dataset)
SHEAF_FUNCTION(to_parquet_row_groups) SHEAF_FUNCTION(to_raggedtensor) SHEAF_FUNCTION(to_rdataframe) SHEAF_FUNCTION(to_regular) SHEAF_FUNCTION(to_root)
SHEAF_FUNCTION(to_safetensors) SHEAF_FUNCTION(to_sheaf) SHEAF_FUNCTION(to_string) SHEAF_FUNCTION(top_k) SHEAF_FUNCTION(top_k_indices)
SHEAF_FUNCTION(top_k_values) SHEAF_FUNCTION(transform) SHEAF_FUNCTION(type) SHEAF_FUNCTION(unflatten) SHEAF_FUNCTION(unique) SHEAF_FUNCTION(unnest)
SHEAF_FUNCTION(unpack) SHEAF_FUNCTION(unpack_program) SHEAF_FUNCTION(unzip) SHEAF_FUNCTION(validity_error) SHEAF_FUNCTION(value_and_grad)
SHEAF_FUNCTION(value_counts) SHEAF_FUNCTION(values_astype) SHEAF_FUNCTION(var) SHEAF_FUNCTION(where) SHEAF_FUNCTION(with_attrs) SHEAF_FUNCTION(with_field)
SHEAF_FUNCTION(with_name) SHEAF_FUNCTION(with_named_axis) SHEAF_FUNCTION(with_parameter) SHEAF_FUNCTION(without_field) SHEAF_FUNCTION(without_named_axis)
SHEAF_FUNCTION(without_parameters) SHEAF_FUNCTION(write) SHEAF_FUNCTION(zeros) SHEAF_FUNCTION(zeros_like) SHEAF_FUNCTION(zip)
SHEAF_FUNCTION(zip_no_broadcast)

// functions of numbers, one by one
SHEAF_FUNCTION(absolute) SHEAF_FUNCTION(add) SHEAF_FUNCTION(arccos) SHEAF_FUNCTION(arccosh) SHEAF_FUNCTION(arcsin) SHEAF_FUNCTION(arcsinh)
SHEAF_FUNCTION(arctan) SHEAF_FUNCTION(arctan2) SHEAF_FUNCTION(arctanh) SHEAF_FUNCTION(bit_count) SHEAF_FUNCTION(bitwise_and) SHEAF_FUNCTION(bitwise_or)
SHEAF_FUNCTION(bitwise_xor) SHEAF_FUNCTION(cbrt) SHEAF_FUNCTION(ceil) SHEAF_FUNCTION(conjugate) SHEAF_FUNCTION(copysign) SHEAF_FUNCTION(cos)
SHEAF_FUNCTION(cosh) SHEAF_FUNCTION(degrees) SHEAF_FUNCTION(delta_phi) SHEAF_FUNCTION(digamma) SHEAF_FUNCTION(divide) SHEAF_FUNCTION(equal)
SHEAF_FUNCTION(erf) SHEAF_FUNCTION(erfc) SHEAF_FUNCTION(exp) SHEAF_FUNCTION(exp2) SHEAF_FUNCTION(expm1) SHEAF_FUNCTION(exponent)
SHEAF_FUNCTION(float_power) SHEAF_FUNCTION(floor) SHEAF_FUNCTION(floor_divide) SHEAF_FUNCTION(fmax) SHEAF_FUNCTION(fmin) SHEAF_FUNCTION(fmod)
SHEAF_FUNCTION(fraction) SHEAF_FUNCTION(gamma) SHEAF_FUNCTION(gcd) SHEAF_FUNCTION(greater) SHEAF_FUNCTION(greater_equal) SHEAF_FUNCTION(heaviside)
SHEAF_FUNCTION(hypot) SHEAF_FUNCTION(invert) SHEAF_FUNCTION(isfinite) SHEAF_FUNCTION(isinf) SHEAF_FUNCTION(isnan) SHEAF_FUNCTION(lcm) SHEAF_FUNCTION(ldexp)
SHEAF_FUNCTION(left_shift) SHEAF_FUNCTION(less) SHEAF_FUNCTION(less_equal) SHEAF_FUNCTION(lgamma) SHEAF_FUNCTION(log) SHEAF_FUNCTION(log10)
SHEAF_FUNCTION(log1p) SHEAF_FUNCTION(log2) SHEAF_FUNCTION(logaddexp) SHEAF_FUNCTION(logaddexp2) SHEAF_FUNCTION(logical_and) SHEAF_FUNCTION(logical_not)
SHEAF_FUNCTION(logical_or) SHEAF_FUNCTION(logical_xor) SHEAF_FUNCTION(mantissa) SHEAF_FUNCTION(maximum) SHEAF_FUNCTION(minimum) SHEAF_FUNCTION(multiply)
SHEAF_FUNCTION(negative) SHEAF_FUNCTION(nextafter) SHEAF_FUNCTION(not_equal) SHEAF_FUNCTION(polygamma) SHEAF_FUNCTION(positive) SHEAF_FUNCTION(power)
SHEAF_FUNCTION(radians) SHEAF_FUNCTION(reciprocal) SHEAF_FUNCTION(remainder) SHEAF_FUNCTION(right_shift) SHEAF_FUNCTION(rint) SHEAF_FUNCTION(sign)
SHEAF_FUNCTION(signbit) SHEAF_FUNCTION(sin) SHEAF_FUNCTION(sinh) SHEAF_FUNCTION(spacing) SHEAF_FUNCTION(sqrt) SHEAF_FUNCTION(square)
SHEAF_FUNCTION(subtract) SHEAF_FUNCTION(tan) SHEAF_FUNCTION(tanh) SHEAF_FUNCTION(trigamma) SHEAF_FUNCTION(trunc)

/** Fields of a new record: sf::zip({{"pt", pt}, {"eta", eta}}). */
template <class... B> Array zip(std::initializer_list<std::pair<std::string, Array>> x, const B&... b) { return detail::called_with("zip", dict(x), b...); }

/** Functions of texts: sf::str::upper(names). */
namespace str {
#define SHEAF_TEXT(name) SHEAF_FUNCTION_AS(name, "str." #name)
SHEAF_TEXT(capitalize) SHEAF_TEXT(center) SHEAF_TEXT(count_substring) SHEAF_TEXT(count_substring_regex) SHEAF_TEXT(ends_with) SHEAF_TEXT(extract_regex)
SHEAF_TEXT(find_substring) SHEAF_TEXT(find_substring_regex) SHEAF_TEXT(index_in) SHEAF_TEXT(is_alnum) SHEAF_TEXT(is_alpha) SHEAF_TEXT(is_ascii)
SHEAF_TEXT(is_decimal) SHEAF_TEXT(is_digit) SHEAF_TEXT(is_in) SHEAF_TEXT(is_lower) SHEAF_TEXT(is_numeric) SHEAF_TEXT(is_printable) SHEAF_TEXT(is_space)
SHEAF_TEXT(is_title) SHEAF_TEXT(is_upper) SHEAF_TEXT(join) SHEAF_TEXT(join_element_wise) SHEAF_TEXT(length) SHEAF_TEXT(lower) SHEAF_TEXT(lpad)
SHEAF_TEXT(ltrim) SHEAF_TEXT(ltrim_whitespace) SHEAF_TEXT(match_like) SHEAF_TEXT(match_substring) SHEAF_TEXT(match_substring_regex) SHEAF_TEXT(repeat)
SHEAF_TEXT(replace_slice) SHEAF_TEXT(replace_substring) SHEAF_TEXT(replace_substring_regex) SHEAF_TEXT(reverse) SHEAF_TEXT(rpad) SHEAF_TEXT(rtrim)
SHEAF_TEXT(rtrim_whitespace) SHEAF_TEXT(slice) SHEAF_TEXT(split_pattern) SHEAF_TEXT(split_pattern_regex) SHEAF_TEXT(split_whitespace)
SHEAF_TEXT(starts_with) SHEAF_TEXT(swapcase) SHEAF_TEXT(title) SHEAF_TEXT(to_categorical) SHEAF_TEXT(trim) SHEAF_TEXT(trim_whitespace) SHEAF_TEXT(upper)
#undef SHEAF_TEXT
}  // namespace str
#undef SHEAF_FUNCTION
#undef SHEAF_FUNCTION_AS

}  // namespace sheaf
}  // namespace sphere

#ifdef _MSC_VER
#pragma warning(pop)
#endif

#endif  // SPHERE_SHEAF_HPP
