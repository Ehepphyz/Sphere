"""sphere_golem95 -- Golem95 1.3.4 and OneLOop 3.6.1 (one-loop integrals) from Python, in any Python Sphere starts.

Golem95 is Fortran with no Python module: this one calls the C interface Sphere builds with Golem95's own sources into
a library of its own folder (bridge/snn/<side>/golem95, made once, the first time it is needed, or by
'snn golem95 build'), through ctypes. Nothing is installed in any Python.

    import sphere_golem95 as golem               # or: golem = snn.use("golem95")
    d0 = golem.integral("dd0", 0, 0, 0, 0, s, t, 0, 0, 0, 0, mu2=mu2)     # a massless box
    d0.pole2, d0.pole1, d0.finite                                        # its Laurent series in eps
    golem.integral("cc12", p1, p2, p3, m1, m2, m3)                        # a form factor, by LoopTools' name
    golem.integral("bb0", 0.0, 80.4**2 - 80.4j * 2.1, 0.0)                # complex masses: a complex argument

The names and the order of the arguments are LoopTools' (the invariants, then the squared masses), the values those of
Golem95's g*0i functions, every rank they compute: aa00, bb001, cc0000, dd00001 included, which Golem95 1.3.4 read cut
short (Sphere's fix 2 to its sources), and a hexagon's s123, s234, s345 in their place, where it had them one place off
(fix 3). A name they do not compute, or a STOP of Golem95, raises Golem95Error instead of ending the Python.
"""

import ctypes
import os
import sys

__all__ = ["integral", "arguments", "version", "library", "check_guard", "Laurent", "Golem95Error"]

ARGUMENTS = {"a": "m1", "b": "p1 m1 m2", "c": "p1 p2 p3 m1 m2 m3", "d": "p1 p2 p3 p4 s12 s23 m1 m2 m3 m4",
             "e": "p1 p2 p3 p4 p5 s12 s23 s34 s45 s51 m1 m2 m3 m4 m5",
             "f": "p1 p2 p3 p4 p5 p6 s12 s23 s34 s45 s56 s61 s123 s234 s345 m1 m2 m3 m4 m5 m6"}


class Golem95Error(RuntimeError):
    """A name Golem95 does not read as it is, arguments it does not take, or a STOP of Golem95."""


class Laurent(object):
    """An integral's Laurent series in epsilon: pole2 / eps^2 + pole1 / eps + finite (complex numbers). warnings: what
    Golem95 warned of while computing it, in its own words ('' when it did not): a singular matrix it tried, which
    massless kinematics make it meet and do without, or a method that did not reach its accuracy."""

    __slots__ = ("pole2", "pole1", "finite", "warnings", "name")

    def __init__(self, pole2, pole1, finite, warnings="", name=""):
        self.pole2, self.pole1, self.finite, self.warnings, self.name = pole2, pole1, finite, warnings, name

    @property
    def warned(self):
        return bool(self.warnings)

    def __iter__(self):
        return iter((self.pole2, self.pole1, self.finite))

    def __getitem__(self, k):
        return (self.pole2, self.pole1, self.finite)[k]

    def __repr__(self):
        return "%s(%r / eps^2 + %r / eps + %r)" % (self.name or "Laurent", self.pole2, self.pole1, self.finite)


_LIB = None


def library():
    """The shared library this module calls: $SPHERE_GOLEM95_LIB, else the network's build of this side, made now
    (once, a few minutes) when there is none."""
    given = os.environ.get("SPHERE_GOLEM95_LIB")
    if given and os.path.isfile(given):
        return given
    here = os.path.dirname(os.path.abspath(__file__))
    if here not in sys.path:
        sys.path.insert(0, here)
    import sphere_snn
    path = sphere_snn.golem95_library()
    if path is None:
        sys.stderr.write("sphere_golem95: building Golem95 %s for %s from the sources Sphere carries (once; a few minutes)\n"
                         % (sphere_snn.GOLEM95_VERSION, sphere_snn.side()))
        sphere_snn.golem95_build(progress=lambda s: sys.stderr.write(s + "\n"))
        path = sphere_snn.golem95_library()
    if path is None:
        raise Golem95Error("no Golem95 library for this side")
    return path


def _lib():
    global _LIB
    if _LIB is None:
        path = library()
        if os.name == "nt" and hasattr(os, "add_dll_directory"):
            os.add_dll_directory(os.path.dirname(path))
        so = ctypes.CDLL(path)
        d = ctypes.POINTER(ctypes.c_double)
        for f in (so.sphere_golem95_integral, so.sphere_golem95_integral_complex):
            f.restype = ctypes.c_int
            f.argtypes = [ctypes.c_char_p, d, ctypes.c_int, ctypes.c_double, d]
        so.sphere_golem95_arguments.restype = ctypes.c_int
        so.sphere_golem95_arguments.argtypes = [ctypes.c_char_p]
        so.sphere_golem95_error.restype = ctypes.c_char_p
        so.sphere_golem95_warnings.restype = ctypes.c_char_p
        so.sphere_golem95_version.restype = ctypes.c_char_p
        so.sphere_golem95_check_guard.restype = ctypes.c_int
        _LIB = so
    return _LIB


def version():
    return _lib().sphere_golem95_version().decode("utf-8")


def arguments(name):
    """The arguments a LoopTools name takes, in their order: 'p1 m1 m2' for bb1."""
    n = _lib().sphere_golem95_arguments(str(name).encode("ascii", "replace"))
    if n < 0:
        raise Golem95Error("'%s' is not a LoopTools name: two equal letters a..f, then digits (aa0, bb1, cc00, dd0012)" % name)
    return ARGUMENTS[str(name)[0].lower()].split()


def integral(name, *args, **kw):
    """One-loop integral by its LoopTools name, its arguments in LoopTools' order; mu2 the square of the
    renormalization scale (1 by default). A complex argument (a complex mass) takes Golem95's functions for complex
    masses. Returns a Laurent: pole2, pole1, finite."""
    mu2 = float(kw.pop("mu2", 1.0))
    if kw:
        raise TypeError("integral() takes mu2 only as a keyword, not %s" % ", ".join(kw))
    if len(args) == 1 and hasattr(args[0], "__len__") and not isinstance(args[0], str):
        args = tuple(args[0])
    so = _lib()
    out = (ctypes.c_double * 6)()
    complex_ = any(isinstance(a, complex) or getattr(getattr(a, "dtype", None), "kind", "") == "c" for a in args)
    if complex_:
        flat = []
        for a in args:
            z = complex(a)
            flat += [z.real, z.imag]
        buf = (ctypes.c_double * len(flat))(*flat)
        status = so.sphere_golem95_integral_complex(str(name).encode("ascii", "replace"), buf, len(args), mu2, out)
    else:
        buf = (ctypes.c_double * max(1, len(args)))(*[float(a) for a in args])
        status = so.sphere_golem95_integral(str(name).encode("ascii", "replace"), buf, len(args), mu2, out)
    if status < 0:
        raise Golem95Error(so.sphere_golem95_error().decode("utf-8", "replace"))
    v = list(out)
    said = so.sphere_golem95_warnings().decode("utf-8", "replace") if status == 1 else ""
    return Laurent(complex(v[0], v[1]), complex(v[2], v[3]), complex(v[4], v[5]), said, str(name))


def check_guard():
    """True when a STOP of the Fortran comes back to Python as an error, as it must (the library's own check)."""
    return _lib().sphere_golem95_check_guard() == 0
