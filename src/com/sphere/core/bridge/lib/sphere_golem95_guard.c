/* sphere_golem95_guard.c -- the C half of Sphere's C interface to Golem95 1.3.4 and OneLOop 3.6.1 (sphere_golem95.h
 * says how it is used, sphere_golem95.f90 is the Fortran half). Compiled with Golem95's sources into Sphere's library
 * (libsphere_golem95.so, sphere_golem95.dll), never into the machine's.
 *
 * Three things the Fortran library cannot do for a C, C++, Python or Julia program:
 *   - a LoopTools name is checked before Golem95 reads it. Golem95 1.3.4's g*0i copied it into a buffer one character
 *     too short for their highest rank (aa00, bb001, cc0000 and dd00001 were computed as aa0, bb00, cc000 and dd0000);
 *     Sphere's fix 2 to the sources it carries has them read whole, and every rank they compute is computed. A name
 *     they do not compute (cc000, aa1, a rank above theirs) would stop the program: it is refused, saying why;
 *   - a STOP of Golem95 (it has hundreds, for what it cannot compute) is an error returned to the caller, not the end
 *     of its process -- Python's, Julia's, a ROOT session's. This file defines gfortran's STOP entry points for the
 *     library (it is linked -Bsymbolic): inside an integral they come back here, outside one they do what gfortran's
 *     do;
 *   - one integral at a time: Golem95 keeps its state in module variables, so calls from several threads wait for one
 *     another. */

#include <stdatomic.h>
#include <stdbool.h>
#include <stddef.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#if defined(_WIN32)
#include <windows.h>
#define SG_API __declspec(dllexport)
#define sg_yield() Sleep(0)
#else
#include <sched.h>
#define SG_API __attribute__((visibility("default")))
#define sg_yield() sched_yield()
#endif

/* the Fortran half */
int sphere_golem95_f_real(int n, const char* name, int length, const double* args, double mu2, double* out,
                          char* warning, int capacity);
int sphere_golem95_f_complex(int n, const char* name, int length, const double* args, double mu2, double* out,
                             char* warning, int capacity);
void sphere_golem95_f_reset(char* message, int capacity);
void sphere_golem95_f_stop(void);

static const int ARGS[7] = {0, 1, 3, 6, 10, 15, 21};

static void* sg_jump[5];          /* __builtin_setjmp's buffer */
static volatile int sg_guarded;   /* inside an integral: a STOP comes back to sg_jump */
static char sg_error[1024];
static char sg_warning[2048];
static char sg_stop[512];
static atomic_flag sg_busy = ATOMIC_FLAG_INIT;

static void sg_lock(void) {
    while (atomic_flag_test_and_set_explicit(&sg_busy, memory_order_acquire)) sg_yield();
}

static void sg_unlock(void) { atomic_flag_clear_explicit(&sg_busy, memory_order_release); }

static void sg_say(const char* text) {
    strncpy(sg_error, text, sizeof sg_error - 1);
    sg_error[sizeof sg_error - 1] = '\0';
}

/* ---- gfortran's STOP, for this library ------------------------------------------------------------------------- */

static void sg_stopped(const char* text, size_t len) {
    if (sg_guarded) {
        sg_guarded = 0;
        if (text && len) {
            size_t k = len < sizeof sg_stop - 1 ? len : sizeof sg_stop - 1;
            memcpy(sg_stop, text, k);
            sg_stop[k] = '\0';
        } else {
            sg_stop[0] = '\0';
        }
        __builtin_longjmp(sg_jump, 1);
    }
}

void _gfortran_stop_string(const char* string, size_t len, bool quiet) {
    sg_stopped(string, len);
    if (!quiet && string) fprintf(stderr, "STOP %.*s\n", (int)len, string);
    exit(0);
}

void _gfortran_stop_numeric(int code, bool quiet) {
    sg_stopped("STOP with a code", 16);
    if (!quiet) fprintf(stderr, "STOP %d\n", code);
    exit(code);
}

void _gfortran_error_stop_string(const char* string, size_t len, bool quiet) {
    sg_stopped(string, len);
    if (!quiet && string) fprintf(stderr, "ERROR STOP %.*s\n", (int)len, string);
    exit(1);
}

void _gfortran_error_stop_numeric(int code, bool quiet) {
    sg_stopped("ERROR STOP with a code", 22);
    if (!quiet) fprintf(stderr, "ERROR STOP %d\n", code);
    exit(code);
}

/* ---- names ----------------------------------------------------------------------------------------------------- */

/* The propagators a LoopTools name is for (1 for aa..., 6 for ff...), or 0 when it is none. */
static int sg_points(const char* name) {
    if (!name || !name[0] || !name[1]) return 0;
    const char a = (char)(name[0] | 0x20), b = (char)(name[1] | 0x20);
    return (a == b && a >= 'a' && a <= 'f') ? a - 'a' + 1 : 0;
}

/* 0 when Golem95 reads the name as it is, else an error said in sg_error. complex_: the complex-mass functions. */
static int sg_check(const char* name, int complex_) {
    char text[600];
    const int n = sg_points(name);
    if (n == 0) {
        snprintf(text, sizeof text, "'%s' is not a LoopTools name: two equal letters a..f, then digits (aa0, bb1, cc00, dd0012, ee0, ff0)",
                 name ? name : "(null)");
        sg_say(text);
        return -1;
    }
    const char* d = name + 2;
    const size_t len = strlen(d);
    if (len == 0 || strspn(d, "0123456789") != len) {
        snprintf(text, sizeof text, "'%s' is not a LoopTools name: after %c%c come digits only", name, name[0], name[1]);
        sg_say(text);
        return -1;
    }
    /* the digits Golem95's g*0i read whole, with Sphere's fix 2 to its sources (aa00, bb001, cc0000, dd00001 were cut
     * short), and the highest rank each computes: 2 digits for A ... 6 for F */
    static const int DIGITS[7] = {0, 2, 3, 4, 5, 5, 6};
    if ((int)len > DIGITS[n]) {
        snprintf(text, sizeof text, "'%s': Golem95's g%c0i compute %d-point coefficients of at most %d digits (%s); Sphere's Java "
                 "engine has every rank Golem95 has (:golem lt %s)", name, 'a' + n - 1, n, DIGITS[n],
                 n == 1 ? "aa0, aa00" : n == 2 ? "bb0 ... bb111" : n == 3 ? "cc0 ... cc1111" : n == 4 ? "dd0 ... dd11111"
                 : n == 5 ? "ee0 ... ee11111" : "ff0 ... ff111111", name);
        sg_say(text);
        return -1;
    }
    if ((n == 1 && strcmp(d, "0") != 0 && strcmp(d, "00") != 0) || (n == 6 && strcmp(d, "0") != 0 && strchr(d, '0'))) {
        snprintf(text, sizeof text, "'%s': Golem95's g%c0i compute %s", name, 'a' + n - 1,
                 n == 1 ? "A0 and A00 only (aa0, aa00): a tadpole has no coefficient of a momentum"
                        : "no g^{mu nu} coefficient of a hexagon (ff00...): only ff0 and the momenta's (ff1 ... ff111111)");
        sg_say(text);
        return -1;
    }
    if (strcmp(d, "0") != 0) {
        size_t z = strspn(d, "0");
        if (z % 2) {
            snprintf(text, sizeof text, "'%s': the zeros of a LoopTools name come in pairs (each pair a g^{mu nu}), first", name);
            sg_say(text);
            return -1;
        }
        for (const char* c = d + z; *c; ++c) {
            if (*c == '0') {
                snprintf(text, sizeof text, "'%s': the zeros of a LoopTools name come first, then the momenta's indices", name);
                sg_say(text);
                return -1;
            }
            if (*c - '0' > n) {
                snprintf(text, sizeof text, "'%s': index %c, but a %d-point integral has momenta 1..%d", name, *c, n, n);
                sg_say(text);
                return -1;
            }
        }
    }
    if (complex_ && (n > 4 || (n == 4 && strcmp(d, "0") != 0))) {
        snprintf(text, sizeof text, "'%s': Golem95's functions for complex masses are ga0iC, gb0iC, gc0iC and gd0c (the scalar "
                 "box, dd0); Sphere's Java engine has every form factor with complex masses (:golem)", name);
        sg_say(text);
        return -4;
    }
    return 0;
}

/* ---- the integrals --------------------------------------------------------------------------------------------- */

static int sg_call(const char* name, const double* args, int nargs, double mu2, double out[6], int complex_) {
    int status = sg_check(name, complex_);
    if (status != 0) return status;
    const int n = sg_points(name);
    if (nargs != ARGS[n]) {
        char text[300];
        snprintf(text, sizeof text, "'%s' takes %d %sarguments (the invariants, then the squared masses, in LoopTools' order), "
                 "not %d", name, ARGS[n], complex_ ? "complex " : "", nargs);
        sg_say(text);
        return -2;
    }
    if (!args || !out) {
        sg_say("no arguments, or nowhere to put the answer");
        return -2;
    }
    char lowered[16];
    size_t k = 0;
    for (; name[k] && k < sizeof lowered - 1; ++k) lowered[k] = (char)(name[k] >= 'A' && name[k] <= 'Z' ? name[k] | 0x20 : name[k]);
    lowered[k] = '\0';
    sg_lock();
    sg_error[0] = '\0';
    sg_warning[0] = '\0';
    if (__builtin_setjmp(sg_jump) == 0) {
        sg_guarded = 1;
        status = complex_ ? sphere_golem95_f_complex(n, lowered, (int)k, args, mu2, out, sg_warning, (int)sizeof sg_warning)
                          : sphere_golem95_f_real(n, lowered, (int)k, args, mu2, out, sg_warning, (int)sizeof sg_warning);
        sg_guarded = 0;
    } else {
        char said[900];
        said[0] = '\0';
        if (__builtin_setjmp(sg_jump) == 0) {     /* the cleaning may stop too: it is guarded as well */
            sg_guarded = 1;
            sphere_golem95_f_reset(said, (int)sizeof said);
            sg_guarded = 0;
        }
        char text[1024];
        snprintf(text, sizeof text, "Golem95 stopped on %s: %s%s%s", lowered, said[0] ? said : "it said why on stderr",
                 sg_stop[0] ? " -- " : "", sg_stop);
        sg_say(text);
        for (int i = 0; i < 6; ++i) out[i] = 0.0;
        status = -3;
    }
    sg_unlock();
    return status;
}

/* One integral with real kinematics: the three coefficients of its Laurent series in epsilon. args: LoopTools' order,
 * the invariants then the squared masses -- A: m1; B: p1, m1, m2; C: p1, p2, p3, m1, m2, m3; D: p1..p4, s12, s23,
 * m1..m4; E: p1..p5, s12, s23, s34, s45, s51, m1..m5; F: p1..p6, s12, s23, s34, s45, s56, s61, s123, s234, s345,
 * m1..m6. out: Re, Im of the 1/eps^2, the 1/eps and the finite parts. 0: done; 1: done, and Golem95 warned
 * (sphere_golem95_warnings() says what: a singular matrix it tried, which massless kinematics make it meet and do
 * without, or a method that did not reach its accuracy); negative: an error, which sphere_golem95_error() says. */
SG_API int sphere_golem95_integral(const char* name, const double* args, int nargs, double mu2, double out[6]) {
    return sg_call(name, args, nargs, mu2, out, 0);
}

/* The same with complex kinematics (complex masses): args holds Re, Im of each argument in turn, nargs counts the
 * complex arguments. A, B and C by any name Golem95 reads, D as its scalar integral (dd0). */
SG_API int sphere_golem95_integral_complex(const char* name, const double* args, int nargs, double mu2, double out[6]) {
    return sg_call(name, args, nargs, mu2, out, 1);
}

/* The library's check of its own guard: a Fortran STOP made in it comes back here as an error. 0 when it does (the
 * process would otherwise have ended). */
SG_API int sphere_golem95_check_guard(void) {
    int status = 1;
    sg_lock();
    if (__builtin_setjmp(sg_jump) == 0) {
        sg_guarded = 1;
        sphere_golem95_f_stop();
        sg_guarded = 0;
    } else {
        status = strcmp(sg_stop, "the check of the STOP guard") == 0 ? 0 : 2;
    }
    sg_unlock();
    return status;
}

/* How many arguments a name takes (1, 3, 6, 10, 15 or 21), or -1 when it is no LoopTools name. */
SG_API int sphere_golem95_arguments(const char* name) {
    const int n = sg_points(name);
    return n ? ARGS[n] : -1;
}

/* What the last call that failed said. */
SG_API const char* sphere_golem95_error(void) { return sg_error; }

/* What Golem95 warned of in the last integral, when it gave 1 ("" otherwise). */
SG_API const char* sphere_golem95_warnings(void) { return sg_warning; }

SG_API const char* sphere_golem95_version(void) {
    return "Golem95 1.3.4 with OneLOop 3.6.1 (Sphere's sources, with its 2 fixes), double precision";
}
