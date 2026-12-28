/* sphere_golem95.h -- Golem95 1.3.4 and OneLOop 3.6.1 (one-loop integrals) from C and C++.
 *
 * Golem95 is Fortran and has no C interface: Sphere builds one, with Golem95's own sources, into a library of its
 * own folder (bridge/snn/<side>/golem95; the network builds it the first time, or 'snn golem95 build'). Build with
 * what the network gives:
 *
 *     g++ app.cpp $(snn-config --cflags --libs golem95)        (or pkg-config snn-golem95, or SNN::golem95 in CMake)
 *
 * A C program uses the five functions declared below the same way (the C++ part is skipped).
 *
 *     #include "sphere_golem95.h"
 *     auto d0 = sphere::golem95::integral("dd0", {0, 0, 0, 0, s, t, 0, 0, 0, 0}, mu2);   // a massless box
 *     d0.pole2, d0.pole1, d0.finite                                                     // the Laurent series in eps
 *     auto c2 = sphere::golem95::integral("cc12", {p1, p2, p3, m1, m2, m3});            // a form factor, LoopTools' name
 *     auto a0 = sphere::golem95::integral("aa0", {{80.4 * 80.4, -80.4 * 2.1}});        // complex masses (a W)
 *
 * The names and the order of the arguments are LoopTools' (the invariants, then the squared masses):
 *     A: m1                          B: p1, m1, m2                 C: p1, p2, p3, m1, m2, m3
 *     D: p1..p4, s12, s23, m1..m4    E: p1..p5, s12, s23, s34, s45, s51, m1..m5
 *     F: p1..p6, s12, s23, s34, s45, s56, s61, s123, s234, s345, m1..m6
 * and the values are those of Golem95's g*0i functions (its LoopTools interface), in its normalization (A00 =
 * m^4/4 (1/eps + 3/2 - ln(m^2/mu^2)), LoopTools' own). Every rank the g*0i compute is: aa0 aa00; bb0 ... bb111;
 * cc0 ... cc1111; dd0 ... dd11111; ee0 ... ee11111; ff0 ... ff111111 (Golem95 1.3.4 read aa00, bb001, cc0000 and
 * dd00001 cut short, as other coefficients: Sphere's fix 2 to its sources reads them whole; and it had a hexagon's
 * s123, s234 and s345 one place off: fix 3). A name they do not compute is refused, saying why (Sphere's Java engine,
 * ':golem lt', has every rank Golem95 has), and a STOP of Golem95 is an error returned, not the end of the program.
 * Calls from several threads wait for one another: Golem95 keeps its state in module variables.
 *
 * In ROOT's prompt or a macro, snn_load.C("golem95") gives it; in Python, sphere_golem95 (snn.use("golem95")); in
 * Julia, SphereSNN.golem95(name, args...).
 */
#ifndef SPHERE_GOLEM95_H
#define SPHERE_GOLEM95_H

#if defined(_WIN32) && !defined(SPHERE_GOLEM95_BUILDING)
#define SPHERE_GOLEM95_API __declspec(dllimport)
#else
#define SPHERE_GOLEM95_API
#endif

#ifdef __cplusplus
extern "C" {
#endif

/* 0: done; 1: done, and Golem95 warned (sphere_golem95_warnings() says what: a singular matrix it tried, which massless
 * kinematics make it meet and do without, or a method that did not reach its accuracy); -1: not a name Golem95 reads as
 * it is; -2: not the arguments the name takes; -3: Golem95 stopped (sphere_golem95_error() says what it said); -4: no
 * such function for complex masses in Golem95. out: Re, Im of the 1/eps^2, the 1/eps and the finite parts. */
SPHERE_GOLEM95_API int sphere_golem95_integral(const char* name, const double* args, int nargs, double mu2, double out[6]);
/* args: Re, Im of each of the nargs complex arguments in turn. A, B and C by name, D as its scalar box (dd0). */
SPHERE_GOLEM95_API int sphere_golem95_integral_complex(const char* name, const double* args, int nargs, double mu2, double out[6]);
SPHERE_GOLEM95_API int sphere_golem95_arguments(const char* name);
SPHERE_GOLEM95_API const char* sphere_golem95_error(void);
SPHERE_GOLEM95_API const char* sphere_golem95_warnings(void);
SPHERE_GOLEM95_API const char* sphere_golem95_version(void);
/* 0 when a STOP in the library comes back as an error, as it must (the library's own check). */
SPHERE_GOLEM95_API int sphere_golem95_check_guard(void);

#ifdef __cplusplus
}

// The C++ part below needs C++11 (the C part above needs nothing); MSVC says its own standard in _MSVC_LANG.
#if (defined(_MSVC_LANG) && _MSVC_LANG < 201103L) || (!defined(_MSVC_LANG) && __cplusplus < 201103L)
#error "sphere_golem95.h needs C++11 or newer from C++: give this compiler -std=c++11 (or a later standard)"
#endif

#include <complex>
#include <stdexcept>
#include <string>
#include <vector>

namespace sphere {
namespace golem95 {

/** An integral's Laurent series in epsilon: pole2 / eps^2 + pole1 / eps + finite. */
struct Laurent {
    std::complex<double> pole2, pole1, finite;
    std::string warnings;     ///< what Golem95 warned of while computing it, if it did (its own words)
};

inline Laurent laurent_(int status, const double* out) {
    if (status < 0) throw std::runtime_error(std::string("Golem95: ") + sphere_golem95_error());
    Laurent l;
    l.pole2 = {out[0], out[1]};
    l.pole1 = {out[2], out[3]};
    l.finite = {out[4], out[5]};
    if (status == 1) l.warnings = sphere_golem95_warnings();
    return l;
}

/** One integral with real kinematics, by its LoopTools name ("aa0", "bb1", "cc00", "dd0012"...): its arguments in
 *  LoopTools' order, mu2 the square of the renormalization scale. Throws std::runtime_error on an error. */
inline Laurent integral(const std::string& name, const std::vector<double>& args, double mu2 = 1.0) {
    double out[6];
    return laurent_(sphere_golem95_integral(name.c_str(), args.data(), int(args.size()), mu2, out), out);
}

/** The same with complex kinematics (complex masses: m^2 - i m Gamma). */
inline Laurent integral(const std::string& name, const std::vector<std::complex<double>>& args, double mu2 = 1.0) {
    std::vector<double> flat;
    flat.reserve(2 * args.size());
    for (const auto& z : args) {
        flat.push_back(z.real());
        flat.push_back(z.imag());
    }
    double out[6];
    return laurent_(sphere_golem95_integral_complex(name.c_str(), flat.data(), int(args.size()), mu2, out), out);
}

inline std::string version() { return sphere_golem95_version(); }

}  // namespace golem95
}  // namespace sphere
#endif

#endif /* SPHERE_GOLEM95_H */
