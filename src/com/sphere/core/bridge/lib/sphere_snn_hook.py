"""sphere_snn_hook -- the Sphere Neural Network in every Python, at no cost until it is needed.

Sphere's sitecustomize imports this module when a Python Sphere started starts (the bridge library is on the path of
those Pythons only: nothing is installed in any Python of the machine). It puts one finder at the end of sys.meta_path: it is asked only about an import every other finder failed, and only for the
module of a neuron (ROOT, lhapdf, yoda, rivet, fastjet, pyhepmc...). It then asks the network (sphere_snn):

  * the neuron's installation can be loaded by this Python (ROOT's PyROOT built for its version, MadGraph's LHAPDF,
    YODA and Rivet modules): their folders are given and their libraries loaded in order, and the import proceeds;
  * a C++ neuron built without its Python module (MadGraph's Pythia 8): its classes come through Cling, as the module;
  * another Python holds it (on this side of WSL or the other): a module is given that sends what is done with it to
    that Python through the gateway, the objects staying there (sphere_snn.RemoteModule). A notice says so once.

And one guard at the front, for the few modules whose libraries the machine has from two installations (FastJet's
from a Python wheel and from MadGraph, LHAPDF's, YODA's, Rivet's): an import that would bring a second copy of a
library the process already holds is refused, saying why, instead of letting the two copies corrupt each other. It finds
nothing itself: an import it lets through proceeds as without it.

SPHERE_SNN_IMPORT=0 turns both off; SPHERE_SNN_REMOTE=0 keeps the finder to installations of this side.
"""

import sys

# The modules the network gives (sphere_snn.PY_MODULE_NEURONS has their neurons).
NAMES = frozenset(("ROOT", "cppyy", "lhapdf", "yoda", "rivet", "fastjet", "pyhepmc", "pythia8", "uproot", "awkward",
                   "vector", "iminuit", "pyhf", "torch", "tensorflow", "keras", "jax", "zfit", "pylhe", "pyg4ometry",
                   "hist", "coffea", "particle", "spey", "onnx", "sklearn", "geant4_pybind"))
# The modules whose libraries can come from two installations into one process.
GUARDED = frozenset(("fastjet", "lhapdf", "yoda", "rivet", "pythia8"))


class SphereNetworkFinder:
    """The last finder of sys.meta_path: a neuron's module no other finder found."""

    busy = False

    def find_spec(self, name, path=None, target=None):
        if path is not None or name not in NAMES or SphereNetworkFinder.busy:
            return None
        import os
        if os.environ.get("SPHERE_SNN_IMPORT", "1") == "0":
            return None
        SphereNetworkFinder.busy = True        # what sphere_snn imports to answer is not asked of it again
        try:
            import sphere_snn
        except Exception as e:
            sys.stderr.write("snn: %s: %s\n" % (name, e))
            SphereNetworkFinder.busy = False
            return None
        try:
            return sphere_snn.find_spec(name)
        except sphere_snn.SnnError as e:       # the module is there, and cannot be taken: the import says why
            raise ModuleNotFoundError("No module named %r here: %s" % (name, e), name=name) from None
        except Exception as e:                 # an import that fails says why, as one would without the network
            sys.stderr.write("snn: %s: %s\n" % (name, e))
            return None
        finally:
            SphereNetworkFinder.busy = False

    def invalidate_caches(self):
        pass


class SphereNetworkGuard:
    """The first finder of sys.meta_path: an import of a module whose libraries this machine has twice, refused when
    it would bring a second copy of one the process holds. It never finds a module itself."""

    busy = False

    def find_spec(self, name, path=None, target=None):
        if path is not None or name not in GUARDED or SphereNetworkGuard.busy or name in sys.modules \
                or not sys.platform.startswith("linux"):
            return None
        import os
        if os.environ.get("SPHERE_SNN_IMPORT", "1") == "0":
            return None
        SphereNetworkGuard.busy = True
        try:
            import sphere_snn
            sphere_snn.guard(name)              # ImportError, saying why, when the import would bring a second copy
        except ImportError:
            raise
        except Exception:                       # what the guard cannot judge, it lets through
            pass
        finally:
            SphereNetworkGuard.busy = False
        return None

    def invalidate_caches(self):
        pass


def install():
    if not any(type(f).__name__ == "SphereNetworkFinder" for f in sys.meta_path):
        sys.meta_path.append(SphereNetworkFinder())
    if not any(type(f).__name__ == "SphereNetworkGuard" for f in sys.meta_path):
        sys.meta_path.insert(0, SphereNetworkGuard())


install()
