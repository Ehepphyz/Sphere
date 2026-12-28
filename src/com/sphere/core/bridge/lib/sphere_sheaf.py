# -*- coding: utf-8 -*-
# sphere_sheaf.py -- Sheaf for Python: arrays whose elements may be anything, lists of any length, records, texts.
#
#   import sphere_sheaf as sf
#   ev = sf.open("events.root")                       # any file of events or columns; nothing is read yet
#   mu = ev.muon[ev.muon.pt > 20]                     # as with NumPy, each event having as many muons as it has
#   a, b = sf.unzip(sf.combinations(mu, 2))           # every pair, in every event
#   m = (a + b).mass                                  # records know more than their fields: these are four-vectors
#   m[a.charge != b.charge].numpy()                   # only now is anything read or computed, in one pass
#
#   sf.run("sum(ev.muon.pt[ev.muon.pt > 20], axis=1)")   the same in the language of ':sheaf', your variables being known to it
#   for e in ev.muon: ...                             # loops see NumPy arrays and records; so do those compiled by Numba
#   f = sf.layer(lambda x: sf.sum(x ** 2, axis=1))    # a layer of PyTorch, TensorFlow or JAX, derivatives and all
#
# The arrays stay in Sphere.jar, in a Java process that this module starts when it is first used and that ends with Python: what
# you hold is a name for one. A line of Python is one question to it, answered at once: what is wrong is said on the line that
# is wrong, while the numbers wait until somebody looks at them, so that a whole computation is done in one pass, by all
# processors, reading only the columns that matter. Every function of ':sheaf list' is here under its name, with its help:
# help(sf.sum). Functions given to them, as in sf.grad(lambda x: x ** 2, a), are not called on numbers: they are followed once,
# with symbols, and what they do is compiled there.
#
# NumPy is needed. PyTorch, TensorFlow, JAX, CuPy, pandas, Arrow, Polars, Numba and ROOT are used when they are there. Every
# program Sphere starts finds this file on PYTHONPATH; elsewhere, add its folder to it, or copy it and set SPHERE_HOME to
# Sphere's folder. SPHERE_SHEAF_MEMORY=4g gives Java that much memory, SPHERE_SHEAF_JAVA says which java is started.
import atexit as _atexit
import base64 as _base64
import collections as _collections
import datetime as _datetime
import functools as _functools
import inspect as _inspect
import io as _io
import itertools as _itertools
import json as _json
import operator as _operator
import os as _os
import re as _re
import shutil as _shutil
import subprocess as _subprocess
import sys as _sys
import tempfile as _tempfile
import threading as _threading
import weakref as _weakref

import numpy as _np

__all__ = ["Array", "Record", "View", "Row", "Session", "SheafError", "open", "run", "needs", "define", "array", "kind", "layer", "builder", "session",
           "from_buffers", "to_torch", "from_torch", "to_tensorflow", "from_tensorflow", "to_jax", "from_jax", "to_cupy", "from_cupy",
           "to_pandas", "from_pandas", "to_arrow", "from_arrow", "to_polars", "from_polars", "to_cudf", "from_cudf", "from_dlpack",
           "to_rdataframe", "from_rdataframe", "to_list", "to_numpy"]


# ===========================================================================
# What can go wrong
# ===========================================================================

class SheafError(Exception):
    """What Sheaf says when something cannot be done; also a ValueError, an IndexError, an OSError or an ArithmeticError."""


class _Value(SheafError, ValueError):
    pass


class _Index(SheafError, IndexError):
    pass


class _File(SheafError, OSError):
    pass


class _Missing(SheafError, FileNotFoundError):
    pass


class _Sum(SheafError, ArithmeticError):
    pass


for _k in (_Value, _Index, _File, _Missing, _Sum):
    _k.__name__ = _k.__qualname__ = "SheafError"
del _k


def _wrong(message, kind):
    if kind == "file":
        return (_Missing if message.startswith("there is no file") else _File)(message)
    return {"index": _Index, "arithmetic": _Sum}.get(kind, _Value)(message)


# ===========================================================================
# Where Sphere and Java are
# ===========================================================================

_HERE = _os.path.dirname(_os.path.abspath(__file__))
_WINDOWS = _os.name == "nt"


def _native(path):
    """A path of Windows as Linux has it when Python runs in WSL."""
    m = None if _WINDOWS or not path else _re.match(r"^([A-Za-z]):[\\/](.*)$", path)
    return "/mnt/%s/%s" % (m.group(1).lower(), m.group(2).replace("\\", "/")) if m else path


def _sphere():
    """Sphere's folder: the one SPHERE_HOME says, the one that wrote this file, or the one whose sources it is among."""
    for f in (_os.environ.get("SPHERE_HOME"), _os.path.join(_HERE, *[".."] * 3), _os.path.join(_HERE, *[".."] * 6)):
        f = _native(f)
        if f and any(_os.path.isfile(_os.path.join(f, n)) for n in ("Sphere.jar", "settings.conf")):
            return _os.path.normpath(_os.path.abspath(f))
    return None


def _classes():
    given = _os.environ.get("SPHERE_SHEAF_CLASSPATH")
    if given:
        return given
    root = _sphere()
    for name in ("Sphere.jar", "bin"):
        if root and _os.path.exists(_os.path.join(root, name)):
            return _os.path.join(root, name)
    raise SheafError("Sphere.jar is not found: set SPHERE_HOME to Sphere's folder")


def _javas():
    """The programs java that may run it, the one Sphere uses first."""
    found = [_os.environ.get("SPHERE_SHEAF_JAVA")]
    root = _sphere()
    if root and _os.path.isfile(_os.path.join(root, "settings.conf")):
        with _io.open(_os.path.join(root, "settings.conf"), encoding="utf-8", errors="replace") as f:
            said = dict(line.strip().split("=", 1) for line in f if "=" in line and not line.lstrip().startswith("#"))
        found += [said.get(k, "").strip().strip('"') for k in ("JAVA_ALTER", "JAVA_EXEC")]
    if _os.environ.get("JAVA_HOME"):
        found.append(_os.path.join(_os.environ["JAVA_HOME"], "bin", "java"))
    found.append(_shutil.which("java"))
    out = []
    for j in found:
        for p in (_native(j), (_native(j) or "") + ".exe"):
            if j and _os.path.isfile(p) and p not in out:
                out.append(p)
    return out


# ===========================================================================
# The process that has the arrays
# ===========================================================================

class Session(object):
    """
    A Java process with arrays of its own, and names for them. The module has one, which starts when it is needed, and every
    function uses the session its arrays are in: another is only needed to keep things apart, or to give it more memory.

        with sf.Session(memory="8g") as s:
            s.run("ev = read('events.root'); sum(ev.muon.pt, axis=1)")
    """

    def __init__(self, memory=None, java=None):
        self._memory = memory
        self._java = java
        self._lock = _threading.RLock()
        self._process = None
        self._count = 0
        self._dropped = _collections.deque()
        self._folder = None
        self._at = None
        self._functions = None
        self._translated = False

    # -- the process --------------------------------------------------------

    def _start(self):
        said = []
        classes = _classes()
        root = _sphere()
        for java in [self._java] if self._java else _javas():
            # a java of Windows started from Linux wants the names Windows has for files
            self._translated = not _WINDOWS and java.lower().endswith(".exe")
            self._folder = _tempfile.mkdtemp(prefix="sheaf-", dir=root if self._translated else None)
            memory = self._memory or _os.environ.get("SPHERE_SHEAF_MEMORY")
            command = [java, "-Djava.awt.headless=true", "-Dfile.encoding=UTF-8"] + (["-Xmx" + str(memory)] if memory else [])
            command += self._archive(root, classes) + ["-cp", self._there(classes), "com.sphere.core.sheaf.Main", "serve", self._there(self._folder)]
            errors = _io.open(_os.path.join(self._folder, "said.txt"), "wb")
            try:
                p = _subprocess.Popen(command, stdin=_subprocess.PIPE, stdout=_subprocess.PIPE, stderr=errors,
                                      creationflags=0x08000000 if _WINDOWS else 0)
            except OSError as e:
                said.append("%s: %s" % (java, e))
                continue
            finally:
                errors.close()
            first = p.stdout.readline()
            if first.startswith(b'{"sheaf"'):
                self._process, self._at, self._pid = p, None, _os.getpid()
                _LIVE.add(self)
                return
            p.stdin.close()
            p.wait()
            what = self._errors()
            said.append(java + ": " + ("this Sphere has no Sheaf yet, build it again (run.bat)" if "ClassNotFoundException" in what else
                                       "older than what Sphere is made for" if "UnsupportedClassVersion" in what else what or first.decode("utf-8", "replace")))
            _shutil.rmtree(self._folder, ignore_errors=True)
        raise SheafError("Sheaf did not start\n  " + "\n  ".join(said) if said else "no java is found: set SPHERE_SHEAF_JAVA to one")

    def _archive(self, root, classes):
        """Where Java keeps its classes ready, which makes it start in half the time from the second time on."""
        folder = _os.path.join(root, "config", "bridge", "build") if root else None
        if not classes.endswith(".jar") or not folder or not _os.path.isdir(_os.path.dirname(folder)):
            return []
        try:
            _os.makedirs(folder, exist_ok=True)
        except OSError:
            return []
        return ["-XX:+AutoCreateSharedArchive", "-XX:SharedArchiveFile=" + self._there(_os.path.join(folder, "sheaf.jsa")), "-Xlog:cds=off", "-Xlog:cds+dynamic=off"]

    def _errors(self):
        try:
            with _io.open(_os.path.join(self._folder, "said.txt"), encoding="utf-8", errors="replace") as f:
                return f.read()[-2000:].strip()
        except OSError:
            return ""

    def _there(self, path):
        m = _re.match(r"^/mnt/([a-z])/(.*)$", path) if self._translated else None
        return "%s:/%s" % (m.group(1).upper(), m.group(2)) if m else path

    def ask(self, what, **request):
        """One question to the process, as Main in com.sphere.core.sheaf tells them, and its answer."""
        with self._lock:
            if self._process is None or self._pid != _os.getpid():
                self._start()
            self._count += 1
            request.update({"id": self._count, "do": what})
            gone = []
            while self._dropped:
                gone.append(self._dropped.popleft())
            if gone:
                request["drop"] = gone
            now = _os.getcwd()
            if now != self._at:
                request["folder"] = self._there(now)
                self._at = now
            try:
                self._process.stdin.write(_json.dumps(request).encode("ascii") + b"\n")
                self._process.stdin.flush()
                while True:
                    line = self._process.stdout.readline()
                    if not line:
                        raise OSError
                    answer = _json.loads(line)
                    if answer["id"] == self._count:
                        # what is before it answers a question somebody stopped waiting for
                        break
            except OSError:
                what = self._errors()
                self._process = None
                raise SheafError("the Java process that had the arrays has ended" + (":\n" + what if what else ""))
        if not answer["ok"]:
            raise _wrong(answer["error"], answer.get("kind"))
        return answer

    def close(self):
        """Ends the process; its arrays are gone."""
        with self._lock:
            p, self._process = self._process, None
            if p is not None and self._pid == _os.getpid():
                try:
                    p.stdin.write(b'{"do":"quit"}\n')
                    p.stdin.close()
                    p.stdout.close()
                    p.wait(20)
                except (OSError, ValueError, _subprocess.TimeoutExpired):
                    p.kill()
                    p.wait()
                _shutil.rmtree(self._folder, ignore_errors=True)

    def __enter__(self):
        return self

    def __exit__(self, *_):
        self.close()

    # -- what is asked of it ------------------------------------------------

    def run(self, text, **names):
        """
        Runs statements of Sheaf's language and gives the value of the last one. What they name stays known to the session. The
        names they use are those of the session, of the arguments given here, and then of your own variables where you call it.
        """
        return self._run(text, self._lent(text, names, _sys._getframe(1)))

    def _lent(self, text, names, frame):
        if names and all(n in names for n in _uses(text)):
            return names
        while frame is not None and frame.f_globals is globals():
            frame = frame.f_back
        wanted = {}
        for n in _uses(text):
            for scope in (frame.f_locals, frame.f_globals) if frame is not None and n not in names else ():
                if n in scope:
                    if _is_data(scope[n]) or _inspect.isfunction(scope[n]) and n not in self.functions():
                        wanted[n] = scope[n]
                    break
        if wanted:
            known = self.ask("names")["value"]
            wanted = {k: v for k, v in wanted.items() if k not in known}
        wanted.update(names)
        return wanted

    def _run(self, text, names=None):
        return self._value(self._asked("run", text, names))

    def _asked(self, what, text, names):
        kept = {k: self._give(v) for k, v in (names or {}).items()}
        lent = {k: v._name for k, v in kept.items()}
        return self.ask(what, text=text, **({"with": lent} if lent else {}))

    def _give(self, v):
        """Any value, under a name the process knows it by."""
        if isinstance(v, (Array, Function)) and v._session is self:
            return v
        if not callable(v) and not isinstance(v, _SIMPLE + (dict, tuple, _datetime.date, _datetime.timedelta)):
            return array(v, session=self)
        w = _Writing(self)
        text = w.text(v)
        with self._lock:
            self._given = getattr(self, "_given", 0) + 1
            return Function(self, self.ask("run", text=text, name="_v%d" % self._given)["name"])

    def _value(self, a):
        """What Python makes of an answer."""
        what = a["is"]
        if what == "array":
            return (Record if a["single"] else Array)(self, a)
        if what == "function":
            return Function(self, a["name"])
        if what == "bytes":
            return _base64.b64decode(a["value"])
        if what == "record":
            return {k: self._value(v) for k, v in a["items"].items()}
        if "items" in a:
            return (tuple if what == "tuple" else list)(self._value(v) for v in a["items"])
        return tuple(a["value"]) if what == "tuple" else _scalar(a["value"], a.get("type"))

    def define(self, text):
        """A kind of record from text: s.define("Jet(Momentum4D): tight = pt > 30; near(o, r=0.4) = deltaR(o) < r")."""
        return self.ask("run", text=text)["value"]

    def open(self, source, **options):
        """What is in files, see open."""
        return self.call("read", (source,), options)

    def call(self, name, args=(), named=None):
        """A function of the catalog by its name."""
        w = _Writing(self)
        text = w.call(name, args, named or {})
        return w.done(text)

    def names(self):
        """The names there are and what they hold."""
        return {k: v for k, v in self.ask("names")["value"].items() if not k.startswith("_")}

    def needs(self, text, **names):
        """The columns of files that an expression stands on, by the names of the arrays they are in; nothing is read for it."""
        return dict(self._asked("needs", text, self._lent(text, names, _sys._getframe(1)))["value"])

    def functions(self):
        """The functions there are, by name."""
        if self._functions is None:
            a = self.ask("catalog")
            self._functions = {f["name"]: _Named(f["name"], f["signature"], f["help"], f["group"]) for f in a["functions"]}
            for name, arity in a["operations"]:
                self._functions[name] = _Named(name, ["x", "x, y", "x, y, z"][arity - 1], "Number by number, with lists and records brought together.", "operations")
        return self._functions

    def forget(self, *names):
        """Lets go of names that statements made; all of them when none is given."""
        self.ask("drop", drop=list(names or self.names()))

    def __repr__(self):
        return "Session(%s)" % ("not started" if self._process is None else ", ".join(self.names()) or "no names")


_LIVE = _weakref.WeakSet()


@_atexit.register
def _end():
    for s in list(_LIVE):
        s.close()


_DEFAULT = Session()


def session():
    """The session of the module."""
    return _DEFAULT


def _uses(text):
    """The names a text speaks of that it does not make first."""
    text = _re.sub(r'"(?:\\.|[^"\\])*"|\'(?:\\.|[^\'\\])*\'|#[^\n]*', "''", text)
    return _collections.OrderedDict.fromkeys(_re.findall(r"(?<![\w.])([A-Za-z_]\w*)(?!\s*=(?!=)|\w)", text))


def _is_data(v):
    if isinstance(v, (Array, View, Function, _np.ndarray, _np.generic, list, tuple, dict, str, bytes, int, float, complex, _datetime.date, _datetime.timedelta)):
        return True
    return type(v).__module__.split(".")[0] in ("torch", "tensorflow", "jax", "jaxlib", "pandas", "pyarrow", "polars", "cupy") and not isinstance(v, type) and hasattr(v, "__len__")


def _scalar(v, type_):
    if v is None or type_ is None:
        return v
    t = type_.lstrip("?")
    if t.startswith("complex") and isinstance(v, dict):
        return complex(v["real"], v["imag"])
    m = _re.match(r"(datetime|timedelta)64(?:\[(.*)\])?$", t)
    if m:
        return (_np.datetime64 if m.group(1) == "datetime" else _np.timedelta64)(v, m.group(2) or "s")
    if t.startswith("bytes") and isinstance(v, str):
        return _base64.b64decode(v)
    return v


# ===========================================================================
# Values of Python as text of the language
# ===========================================================================

_TYPES = {int: "int64", float: "float64", bool: "bool", complex: "complex128", str: "string", bytes: "bytes"}
_SIMPLE = (int, float, complex, str, bytes, bool, type(None), _np.generic)


class _Writing(object):
    """What one question is made of: its text, and the arrays that must not go away before it is answered."""

    def __init__(self, session):
        self.session = session
        self.kept = []
        self.symbols = False

    def done(self, text):
        """The value of a text, or its symbol when it speaks of symbols."""
        return Symbol(text, self.kept) if self.symbols else self.session._value(self.session.ask("run", text=text))

    def give(self, v):
        a = array(v, session=self.session)
        self.kept.append(a)
        return a._name

    def call(self, name, args, named):
        return "%s(%s)" % (name, ", ".join([self.text(a) for a in args] + ["%s=%s" % (k, self.text(v)) for k, v in named.items()]))

    def items(self, k):
        return ", ".join(self.item(i) for i in k) if isinstance(k, tuple) else self.item(k)

    def item(self, k):
        if isinstance(k, slice):
            return ":".join("" if v is None else self.text(v) for v in (k.start, k.stop) + (() if k.step is None else (k.step,)))
        return self.text(k)

    def text(self, v):
        if v is None or v is True or v is False:
            return repr(v)
        if isinstance(v, Symbol):
            self.symbols = True
            self.kept.append(v._piece)
            return v._piece.mark
        if isinstance(v, (Array, Function)):
            if v._session is not self.session:
                return self.give(v)
            self.kept.append(v)
            return v._name
        if v is Ellipsis:
            return "..."
        if isinstance(v, _np.generic):
            if v.dtype.kind in "mM":
                n = "datetime64" if v.dtype.kind == "M" else "timedelta64"
                unit = _np.datetime_data(v.dtype)[0]
                return '%s(%s, "%s")' % (n, _quoted(str(v)) if n == "datetime64" else int(v.astype("int64")), unit)
            v = v.item()
        if isinstance(v, bool):
            return repr(v)
        if isinstance(v, int):
            return str(int(v)) if v >= 0 else "(%d)" % v
        if isinstance(v, float):
            return "nan" if v != v else ("inf" if v > 0 else "(-inf)") if v in (float("inf"), -float("inf")) else ("%r" if v > 0 or str(v) == "0.0" else "(%r)") % float(v)
        if isinstance(v, complex):
            return "complex(%s, %s)" % (self.text(v.real), self.text(v.imag))
        if isinstance(v, str):
            return _quoted(str(v))
        if isinstance(v, (bytes, bytearray)):
            if len(v) > 1000:
                self.kept.append(_put(self.session, _raws([bytes(v)], None)))
                return self.kept[-1]._name + "[0]"
            return "b'%s'" % "".join("\\x%02x" % b for b in bytes(v))
        if isinstance(v, _datetime.datetime):
            if v.tzinfo is not None:
                v = v.astimezone(_datetime.timezone.utc).replace(tzinfo=None)
            return 'datetime64("%s", "us")' % v.isoformat()
        if isinstance(v, _datetime.date):
            return 'datetime64("%s", "D")' % v.isoformat()
        if isinstance(v, _datetime.timedelta):
            return 'timedelta64(%d, "us")' % (v // _datetime.timedelta(microseconds=1))
        if isinstance(v, (slice, range)):
            return "slice(%s)" % ", ".join(self.text(x) for x in (v.start, v.stop, v.step)) if isinstance(v, slice) else "arange(%d, %d, %d)" % (v.start, v.stop, v.step)
        if isinstance(v, dict):
            return "{%s}" % ", ".join("%s: %s" % (_quoted(str(k)), self.text(x)) for k, x in v.items())
        if isinstance(v, (list, tuple)):
            # what is long, or lists in lists, goes as columns
            short = len(v) <= 16 and all(isinstance(x, _SIMPLE) for x in v) or all(isinstance(x, str) for x in v)
            if short or any(isinstance(x, (Array, Symbol, dict, slice, Function)) or callable(x) or x is Ellipsis for x in v) or len(v) <= 16 and _small(v):
                return ("[%s]" if isinstance(v, list) else "(%s,)" if len(v) == 1 else "(%s)") % ", ".join(self.text(x) for x in v)
            return self.give(v)
        if isinstance(v, _np.dtype) or isinstance(v, type) and (v in _TYPES or issubclass(v, _np.generic)):
            return '"%s"' % (_TYPES[v] if isinstance(v, type) and v in _TYPES else _dtype_name(_np.dtype(v)))
        if isinstance(v, _os.PathLike):
            return _quoted(self.session._there(_os.fspath(v)))
        if isinstance(v, _Named):
            return v.__name__
        if isinstance(v, _np.ufunc):
            return "lambda %s: %s(%s)" % ((", ".join("abc"[:v.nin]), _UFUNCS.get(v.__name__, v.__name__)) + (", ".join("abc"[:v.nin]),))
        if callable(v) and not hasattr(v, "__array__"):
            return self.followed(v)
        return self.give(v)

    def whole(self, v):
        """The text of what was made of symbols."""
        text, self.kept, _ = _unfolded(self.text(v), self.kept)
        return text

    def followed(self, f):
        """A function of Python as one of the language: it is called once with symbols, and what comes out is its text."""
        return "(lambda %s: %s)" % self.follow(f)

    def follow(self, f):
        """The arguments a function takes, and the text of what it gives."""
        params, args, named = [], [], {}
        known = self.session.functions()
        for p in _inspect.signature(f).parameters.values():
            if p.kind in (p.VAR_POSITIONAL, p.VAR_KEYWORD):
                raise TypeError("a function that is followed names its arguments, *%s does not" % p.name)
            name = p.name + "_" if p.name in known or p.name in _WORDS or _re.match(r"_s\d+$", p.name) else p.name
            params.append(name if p.default is p.empty else "%s=%s" % (name, self.text(p.default)))
            if p.kind == p.KEYWORD_ONLY:
                named[p.name] = Symbol(name)
            else:
                args.append(Symbol(name))
        w = _Writing(self.session)
        text, kept, free = _unfolded(w.text(f(*args, **named)), w.kept)
        self.kept.extend(kept)
        # symbols of a function around this one
        own = {a._piece.id for a in _itertools.chain(args, named.values())}
        around = [n for n in free if n.id not in own]
        self.symbols = self.symbols or bool(around)
        self.kept.extend(around)
        return ", ".join(params), text


class _Piece(object):
    """
    A piece of text and what it speaks of. Other pieces stand in it as marks, so that what a function uses several times is
    written, and computed, once.
    """

    __slots__ = ("id", "text", "uses")
    _made = _itertools.count()

    def __init__(self, text, uses=()):
        self.id, self.text, self.uses = next(_Piece._made), text, list(uses)

    @property
    def mark(self):
        return "\x01%d\x02" % self.id


_MARK = _re.compile("\x01(\\d+)\x02")


def _unfolded(text, uses):
    """A text without marks, with a name for each part that is used more than once; the arrays, and the names, that it speaks of."""
    root = _Piece(text, uses)
    order, kept, free, seen, count, todo = [], [], [], set(), {}, [(root, False)]
    while todo:
        n, done = todo.pop()
        if done:
            order.append(n)
        elif n.id not in seen:
            seen.add(n.id)
            todo.append((n, True))
            if not n.uses and n is not root:
                free.append(n)
            for u in n.uses:
                if isinstance(u, _Piece):
                    todo.append((u, False))
                else:
                    kept.append(u)
            for k in _MARK.findall(n.text):
                count[k] = count.get(k, 0) + 1
    texts, named = {}, []
    for n in order:
        k = str(n.id)
        t = _MARK.sub(lambda m: texts[m.group(1)], n.text)
        if count.get(k, 0) > 1 and not _re.match(r"\w*$", t):
            named.append("_s%d = %s; " % (len(named) + 1, t))
            t = "_s%d" % len(named)
        texts[k] = t
    t = texts[str(root.id)]
    return "(%s%s)" % ("".join(named), t) if named else t, kept, free


_WORDS = {"lambda", "if", "else", "and", "or", "not", "in", "is", "for", "self", "true", "false", "null", "nan", "inf", "pi"}


def _small(v):
    return all(isinstance(x, _SIMPLE) or isinstance(x, (list, tuple)) and len(x) <= 16 and _small(x) for x in v)


def _quoted(s):
    return _json.dumps(s, ensure_ascii=False)


def _dtype_name(d):
    if d.kind in "mM":
        unit, n = _np.datetime_data(d)
        return "%s64%s" % ("datetime" if d.kind == "M" else "timedelta", "" if unit == "generic" else "[%s]" % unit)
    return "string" if d.kind == "U" else "bytes" if d.kind == "S" else d.name


# ===========================================================================
# Operations written with signs
# ===========================================================================

_SIGNS = {"add": "+", "sub": "-", "mul": "*", "truediv": "/", "floordiv": "//", "mod": "%", "pow": "**", "matmul": "@", "lshift": "<<",
          "rshift": ">>", "and": "&", "or": "|", "xor": "^"}
_COMPARE = {"eq": "==", "ne": "!=", "lt": "<", "le": "<=", "gt": ">", "ge": ">="}
_UFUNCS = {"divide": "divide", "true_divide": "divide", "abs": "absolute", "fabs": "absolute", "conj": "conjugate", "bitwise_not": "invert", "float_power": "power",
           "mod": "remainder", "arcsin": "arcsin", "rint": "rint"}
_FUNCTIONS = {"amax": "max", "amin": "min", "isin": "is_in", "around": "round", "average": "mean", "absolute": "absolute", "array2string": "show", "hstack": "concatenate",
              "nanpercentile": "nanquantile", "size": "count", "flip": "reverse", "histogram": "histogram", "take": None, "shape": None, "copyto": None}


def _session_of(*values):
    for v in values:
        if isinstance(v, (Array, Function)):
            return v._session
        if isinstance(v, (list, tuple)):
            s = _session_of(*v)
            if s is not None:
                return s
        if isinstance(v, dict):
            s = _session_of(*v.values())
            if s is not None:
                return s
    return None


class _Operations(object):
    """The operators, brackets and functions of NumPy: what arrays and symbols have in common."""

    __slots__ = ()
    __array_priority__ = 1000
    __hash__ = None

    def _with(self, form, *others):
        w = _Writing(_session_of(self, *others) or _DEFAULT)
        return w.done(form % tuple(w.text(v) for v in others))

    def __neg__(self):
        return self._with("(-%s)", self)

    def __pos__(self):
        return self._with("(+%s)", self)

    def __invert__(self):
        return self._with("(~%s)", self)

    def __abs__(self):
        return self._with("absolute(%s)", self)

    def __round__(self, digits=0):
        return self._with("round(%s, %s)", self, digits or 0)

    def __divmod__(self, other):
        return self // other, self % other

    def __rdivmod__(self, other):
        return other // self, other % self

    def __getitem__(self, k):
        w = _Writing(_session_of(self) or _DEFAULT)
        return w.done("%s[%s]" % (w.text(self), w.items(k)))

    def __array_ufunc__(self, ufunc, method, *inputs, **options):
        name = _UFUNCS.get(ufunc.__name__, ufunc.__name__)
        w = _Writing(_session_of(*inputs) or _DEFAULT)
        if options.pop("out", None) is not None:
            raise TypeError("an array of Sheaf is never changed: write y = f(x) rather than out=")
        if method == "reduce":
            known = {"add": "sum", "multiply": "prod", "maximum": "max", "minimum": "min", "logical_and": "all", "logical_or": "any"}
            if name in known:
                return w.done(w.call(known[name], inputs, {k: v for k, v in options.items() if k in ("axis", "keepdims", "initial")} or {"axis": 0}))
        if method != "__call__" or name not in w.session.functions():
            return NotImplemented
        options.pop("dtype", None)
        return w.done(w.call(name, inputs, options))

    def __array_function__(self, function, types, args, named):
        name = _FUNCTIONS.get(function.__name__, function.__name__)
        w = _Writing(_session_of(*args) or _session_of(*named.values()) or _DEFAULT)
        if name is None or name not in w.session.functions():
            return NotImplemented
        named = {{"a": "array", "dtype": "dtype"}.get(k, k): v for k, v in named.items() if v is not None}
        out = w.done(w.call(name, args, named))
        # NumPy gives two arrays where Sheaf gives a record of them
        return (out["counts"].numpy(), out["edges"].numpy()) if name == "histogram" and isinstance(out, dict) else out


def _operators():
    def two(sign):
        def f(self, other):
            return self._with("(%s " + sign.replace("%", "%%") + " %s)", self, other)
        return f

    def turned(sign):
        def f(self, other):
            return self._with("(%s " + sign.replace("%", "%%") + " %s)", other, self)
        return f

    for name, sign in _itertools.chain(_SIGNS.items(), _COMPARE.items()):
        setattr(_Operations, "__%s__" % name, two(sign))
        if name in _SIGNS:
            setattr(_Operations, "__r%s__" % name, turned(sign))


_operators()


# ===========================================================================
# Symbols: what a function is followed with
# ===========================================================================

class Symbol(_Operations):
    """
    What stands for an array while a function is followed. Everything done to it is written down instead of being done, and the
    text is compiled where the arrays are.
    """

    __slots__ = ("_piece",)

    def __init__(self, text, uses=()):
        self._piece = _Piece(text, uses)

    @property
    def _text(self):
        return _unfolded(self._piece.mark, [self._piece])[0]

    def __getattr__(self, name):
        if name.startswith("__"):
            raise AttributeError(name)
        return Symbol("%s.%s" % (self._piece.mark, name), [self._piece])

    def __call__(self, *args, **named):
        w = _Writing(_session_of(*args) or _session_of(*named.values()) or _DEFAULT)
        text = w.call(self._piece.mark, args, named)
        return Symbol(text, w.kept + [self._piece])

    def __bool__(self):
        raise TypeError("a function given to Sheaf is followed once, not called for each number: %s is not known yet. Write sf.where(c, a, b) "
                        "for 'a if c else b', and & | ~ for 'and', 'or', 'not'" % self._text)

    __nonzero__ = __bool__

    def __iter__(self):
        raise TypeError("how many elements %s has is not known while a function is followed: use sf.sum, sf.unzip outside of it, or x[:, 0]" % self._text)

    def __float__(self):
        raise TypeError("%s has no number yet while a function is followed: use the functions of sf or np, not those of math" % self._text)

    __int__ = __index__ = __complex__ = __float__

    def __len__(self):
        raise TypeError("use sf.num or sf.len on %s: a function given to Sheaf is followed with symbols" % self._text)

    def __repr__(self):
        return self._text


# ===========================================================================
# Functions
# ===========================================================================

class Function(object):
    """A function that is there where the arrays are."""

    def __init__(self, session, name):
        self._session = session
        self._name = name
        _weakref.finalize(self, session._dropped.append, name).atexit = False

    def __call__(self, *args, **named):
        w = _Writing(self._session)
        return w.done(w.call(w.text(self), args, named))

    def __repr__(self):
        return "<function of Sheaf>"


class _Named(object):
    """A function of the catalog: every one of ':sheaf list' is one of these."""

    def __init__(self, name, signature, help_, group):
        self.__name__ = self.__qualname__ = name
        self.__module__ = __name__
        self.__doc__ = "%s(%s)\n\n%s" % (name, signature, help_)
        self.group = group
        self._written = signature

    @property
    def __signature__(self):
        space = {}
        try:
            exec("def f(%s): pass" % self._written, {}, space)
        except (SyntaxError, NameError):
            space["f"] = lambda *args, **named: None
        return _inspect.signature(space["f"])

    def __call__(self, *args, **named):
        w = _Writing(_session_of(*args) or _session_of(*named.values()) or _DEFAULT)
        return w.done(w.call(self.__name__, args, named))

    def __repr__(self):
        return "<sf.%s(%s)>" % (self.__name__, self._written)


class _Family(object):
    """Functions whose names begin alike, as sf.str.upper."""

    def __init__(self, name, of=None):
        self._family = name
        self._of = of

    def __getattr__(self, name):
        if name.startswith("__"):
            raise AttributeError(name)
        f = _DEFAULT.functions().get(self._family + "." + name)
        if f is None:
            raise AttributeError("no function %s.%s: there are %s" % (self._family, name, ", ".join(dir(self))))
        return f if self._of is None else _functools.partial(f, self._of)

    def __dir__(self):
        n = self._family + "."
        return [k[len(n):] for k in _DEFAULT.functions() if k.startswith(n)]


class _Bound(object):
    """A function of the catalog, or a method records have, on an array."""

    def __init__(self, of, name, about=None):
        self._of = of
        self.__name__ = name
        self.__doc__ = about

    def __call__(self, *args, **named):
        w = _Writing(self._of._session)
        return w.done(w.call("%s.%s" % (w.text(self._of), self.__name__), args, named))

    def __repr__(self):
        return "<%s of an array>" % self.__name__


# ===========================================================================
# Arrays
# ===========================================================================

class Array(_Operations):
    """
    An array of Sheaf. Its operators, brackets and methods are those of NumPy, on lists of any length and records too; each gives
    a new array at once, whose numbers are computed when they are looked at. Every function of the module is also a method:
    x.sum(axis=1) is sf.sum(x, axis=1). A field is x.pt or x["pt"]; x["new"] = y puts one more in it.

    To take it elsewhere: numpy(), to_list(), local() (records and lists that read NumPy arrays, for loops), columns() (the flat
    arrays it is made of, for Numba, Cython or JAX), padded(), buffers(), to_torch(), to_tensorflow(), to_jax(), to_pandas()...
    """

    def __init__(self, session, answer):
        self.__dict__.update(_session=session, _name=answer["name"], _length=answer["length"], _node=None, _notes=None, type=answer["type"],
                             fields=answer["fields"])
        self.__dict__["_drop"] = _weakref.finalize(self, session._dropped.append, answer["name"])
        self._drop.atexit = False

    # -- what it is ---------------------------------------------------------

    @property
    def session(self):
        return self._session

    @property
    def ndim(self):
        return self._session._run("ndim(x)", {"x": self})

    @property
    def nbytes(self):
        return self._session._run("nbytes(x)", {"x": self})

    @property
    def attrs(self):
        """What was noted about it."""
        return self._session._run("x.attrs", {"x": self})

    @property
    def real(self):
        return self._session._run("real(x)", {"x": self})

    @property
    def imag(self):
        return self._session._run("imag(x)", {"x": self})

    @property
    def mask(self):
        """x.mask[condition]: None in place of what x[condition] leaves out."""
        return _Masked(self)

    @property
    def str(self):
        """The functions on texts: x.str.upper()."""
        return _Family("str", self)

    def __len__(self):
        return self._length

    def __getattr__(self, name):
        if name.startswith("__") or name.startswith("_repr_") or name.startswith("_ipython"):
            raise AttributeError(name)
        if name not in self.fields:
            f = self._session.functions().get(name)
            if f is not None and not _re.search(r"\w\[", self.type):
                return _Bound(self, name, f.__doc__)
        try:
            v = self._session.ask("run", text="%s.%s" % (self._name, name))
        except _Value as e:
            raise AttributeError(str(e))
        if v["is"] == "function":
            self._session._dropped.append(v["name"])
            return _Bound(self, name)
        return self._session._value(v)

    def __setattr__(self, name, value):
        if name.startswith("_"):
            self.__dict__[name] = value
        else:
            self[name] = value

    def __setitem__(self, name, value):
        if isinstance(name, (str, tuple)) and all(isinstance(n, str) for n in ([name] if isinstance(name, str) else name)):
            self._become(self._session.call("with_field", (self, value, name if isinstance(name, str) else list(name))))
        else:
            raise TypeError("the elements of an array do not change: y = sf.where(condition, new, x) is another array; x[\"name\"] = y gives its records a field")

    def __delitem__(self, name):
        self._become(self._session.call("without_field", (self, name)))

    def _become(self, y):
        """This name in Python for another array."""
        y._drop.detach()
        self._drop()
        Array.__init__(self, y._session, {"name": y._name, "length": y._length, "type": y.type, "fields": y.fields})

    def __contains__(self, v):
        return bool(self._session._run("any(x == v, axis=None)", {"x": self, "v": v}))

    def __bool__(self):
        if self._length == 1 and self.type.count("*") == 1 and not self.fields:
            return bool(self.to_list()[0])
        raise ValueError("an array is neither true nor false: ask sf.any(x) or sf.all(x)")

    __nonzero__ = __bool__

    def _one(self, of):
        v = self.numpy()
        if v.size != 1:
            raise TypeError("only an array of one number is a number, not " + self.type)
        return of(v.reshape(-1)[0])

    def __float__(self):
        return self._one(float)

    def __int__(self):
        return self._one(int)

    def __complex__(self):
        return self._one(complex)

    def __copy__(self):
        return self._session._value(self._session.ask("run", text=self._name))

    def __deepcopy__(self, _):
        return self.__copy__()

    def __reduce__(self):
        return _again, (self._packed(),)

    # -- how it looks -------------------------------------------------------

    def show(self, rows=20, cols=None, digits=6):
        """Its first and last elements as text."""
        cols = cols or max(60, min(180, _shutil.get_terminal_size((100, 24)).columns - 1))
        return self._session.ask("show", name=self._name, rows=rows, cols=cols, digits=digits)["text"]

    def __repr__(self):
        return self.show()

    def _repr_html_(self):
        import html
        if self.fields:
            table = self._session._run("tabulate(x, style='html', rows=20)", {"x": self})
            return table + "<p style='font-size:smaller'>%s</p>" % html.escape(_cut(self.type, 400))
        return "<pre>%s</pre>" % html.escape(self.show())

    def _repr_pretty_(self, p, cycle):
        p.text(self.show())

    def __dir__(self):
        known = [s[0].rstrip("(") for s in self._session.ask("complete", text=self._name + ".")["value"]]
        return sorted(set(object.__dir__(self)) | set(known) | set(self.fields) | set(self._session.functions()))

    def explain(self):
        """How it will be computed."""
        return self._session.ask("explain", name=self._name)["text"]

    # -- what is in it, here ------------------------------------------------

    def _fetched(self):
        """Its buffers as NumPy arrays; they are brought here once."""
        if self._node is None:
            a = self._session.ask("get", name=self._name)
            self._node, _ = _opened(_bytes_of(a, self._session))
            self._notes = a.get("notes") or {}
        return self._node

    def _packed(self):
        return _bytes_of(self._session.ask("get", name=self._name), self._session).tobytes()

    def local(self):
        """
        Its elements here: a NumPy array when they are numbers, else a View, whose elements are NumPy arrays, records with
        attributes, texts, None... Nothing is copied from one to the next, so that loops over events may be written as such.
        """
        n = self._fetched()
        return _seen(n, 0, n.n)

    def __iter__(self):
        n = self._fetched()
        return iter(n.values()) if isinstance(n, (_Numbers, _Text)) else iter(self.local())

    def to_list(self):
        """Lists, dicts, numbers and texts of Python."""
        return self._fetched().values()

    tolist = to_list

    def numpy(self, fill=None, length=None):
        """
        A NumPy array. Lists must be of the same length, unless what fills the shorter ones is said (length: how many are kept);
        None gives a masked array, records an array with fields.
        """
        if fill is not None or length is not None:
            return self._session.call("to_dense", (self, 0 if fill is None else fill), {} if length is None else {"clip": length}).numpy()
        return self._fetched().dense()

    to_numpy = numpy

    def __array__(self, dtype=None, copy=None):
        a = self.numpy()
        return a if dtype is None or a.dtype == dtype else a.astype(dtype)

    def __dlpack__(self, **options):
        return self.numpy().__dlpack__(**options)

    def __dlpack_device__(self):
        return (1, 0)

    def padded(self, fill=0, length=None):
        """The lists filled to one length, and which of the numbers are there: what networks take. Records give a dict of arrays."""
        return _padded(self._fetched(), fill, length)

    def columns(self):
        """
        The flat NumPy arrays it is made of, in named tuples: Lists(offsets, content), records by their fields, Maybe(index,
        content), Kinds(tags, index, contents), Text(offsets, bytes). Numba compiles loops over them, JAX sees a tree of leaves.
        """
        return self._fetched().columns()

    def buffers(self):
        """(form, length, buffers): what from_buffers of this module and of others put together again."""
        out = _Parts()
        n = self._fetched()
        form = n.apart(out)
        return _json.dumps(form), n.n, out.buffers



class Record(Array):
    """One record of an array. Its fields are attributes: r.pt; dict(r) and to_list() give them all."""

    def __len__(self):
        return len(self.fields)

    def keys(self):
        return list(self.fields)

    def __iter__(self):
        return iter(self.fields)

    def __bool__(self):
        return True

    def __contains__(self, name):
        return name in self.fields

    def local(self):
        return self._fetched().at(0)

    def to_list(self):
        return self._fetched().values()[0]

    tolist = to_list

    def numpy(self, fill=None, length=None):
        return self._fetched().dense()[0]

    to_numpy = numpy



class _Masked(object):
    def __init__(self, of):
        self._of = of

    def __getitem__(self, k):
        w = _Writing(self._of._session)
        return w.done("mask(%s, %s)" % (w.text(self._of), w.text(k)))


def _cut(text, n):
    return text if len(text) <= n else text[:n - 3] + "..."


# ===========================================================================
# Arrays here: a tree of NumPy arrays
# ===========================================================================

def _ends(lengths):
    out = _np.zeros(len(lengths) + 1, _np.int64)
    _np.cumsum(lengths, out=out[1:])
    return out


Lists = _collections.namedtuple("Lists", "offsets content")
Text = _collections.namedtuple("Text", "offsets bytes")
Maybe = _collections.namedtuple("Maybe", "index content")
Kinds = _collections.namedtuple("Kinds", "tags index contents")


class _Parts(object):
    """The buffers of a tree and the names its description gives them."""

    def __init__(self):
        self.count = 0
        self.buffers = _collections.OrderedDict()

    def node(self, kind, meta, **more):
        key = "node%d" % self.count
        self.count += 1
        return key, dict({"class": kind, "parameters": meta, "form_key": key}, **more)

    def put(self, key, attribute, data):
        self.buffers["%s-%s" % (key, attribute)] = data


class _Tree(object):
    """Elements in columns: n of them, and what was noted of their type."""

    __slots__ = ("n", "meta")

    def field(self, name):
        raise AttributeError("no field %r in %s" % (name, self.said()))

    def names(self):
        return []

    def said(self):
        return type(self).__name__.strip("_").lower()


class _Numbers(_Tree):
    __slots__ = ("data",)

    def __init__(self, data, meta=None):
        self.data, self.n, self.meta = data, len(data), meta or {}

    def cut(self, a, b):
        return _Numbers(self.data[a:b], self.meta)

    def pick(self, i):
        return _Numbers(self.data[i], self.meta)

    def values(self):
        return list(self.data) if self.data.dtype.kind in "mM" else self.data.tolist()

    def at(self, i):
        v = self.data[i]
        return v if self.data.dtype.kind in "mM" else v.item()

    def dense(self):
        return self.data

    def columns(self):
        return self.data

    def apart(self, out):
        k, f = out.node("NumpyArray", self.meta, primitive=_dtype_name(self.data.dtype), inner_shape=[])
        out.put(k, "data", self.data)
        return f

    def said(self):
        return _dtype_name(self.data.dtype)


class _Nothing(_Tree):
    __slots__ = ()

    def __init__(self, meta=None):
        self.n, self.meta = 0, meta or {}

    def cut(self, a, b):
        return self

    def pick(self, i):
        return self

    def values(self):
        return []

    def at(self, i):
        raise IndexError(i)

    def dense(self):
        return _np.zeros(0)

    columns = dense

    def field(self, name):
        return self

    def apart(self, out):
        return out.node("EmptyArray", self.meta)[1]


class _Text(_Tree):
    """Texts, or strings of bytes: where each begins and ends among the bytes of all."""

    __slots__ = ("starts", "stops", "data", "raw")

    def __init__(self, starts, stops, data, raw, meta=None):
        self.starts, self.stops, self.data, self.raw, self.n, self.meta = starts, stops, data, raw, len(starts), meta or {}

    def cut(self, a, b):
        return _Text(self.starts[a:b], self.stops[a:b], self.data, self.raw, self.meta)

    def pick(self, i):
        return _Text(self.starts[i], self.stops[i], self.data, self.raw, self.meta)

    def values(self):
        if not self.n:
            return []
        first = int(self.starts.min())
        b = self.data[first:max(first, int(self.stops.max()))].tobytes()
        ends = zip((self.starts - first).tolist(), (self.stops - first).tolist())
        if self.raw:
            return [b[i:j] for i, j in ends]
        try:
            t = b.decode("ascii")
            return [t[i:j] for i, j in ends]
        except UnicodeDecodeError:
            return [b[i:j].decode("utf-8", "replace") for i, j in ends]

    def at(self, i):
        b = self.data[self.starts[i]:self.stops[i]].tobytes()
        return b if self.raw else b.decode("utf-8", "replace")

    def dense(self):
        return _np.array(self.values(), dtype=_np.bytes_ if self.raw else _np.str_) if self.n else _np.zeros(0, "S1" if self.raw else "U1")

    def tight(self):
        return _tight(self.starts, self.stops, _Numbers(self.data))

    def columns(self):
        ends, data = self.tight()
        return Text(ends, data.data)

    def apart(self, out):
        ends, data = self.tight()
        k, f = out.node("ListOffsetArray", dict(self.meta, __array__="bytestring" if self.raw else "string"), offsets=_places(ends))
        out.put(k, "offsets", ends)
        k, f["content"] = out.node("NumpyArray", {"__array__": "byte" if self.raw else "char"}, primitive="uint8", inner_shape=[])
        out.put(k, "data", data.data)
        return f


def _places(a):
    return {"i": "i", "u": "u"}[a.dtype.kind] + str(8 * a.dtype.itemsize)


def _tight(starts, stops, content):
    """Lists end to end: where each ends, and only what is in them."""
    n = len(starts)
    if n == 0:
        return _np.zeros(1, _np.int64), content.cut(0, 0)
    if (starts[1:] == stops[:-1]).all():
        a = int(starts[0])
        ends = _np.empty(n + 1, starts.dtype)
        ends[:-1] = starts
        ends[-1] = stops[-1]
        return ends - a if a else ends, content.cut(a, int(stops[-1]))
    lengths = _np.maximum(stops - starts, 0)
    ends = _ends(lengths)
    return ends, content.pick(_np.repeat(starts - ends[:-1], lengths) + _np.arange(ends[-1]))


class _Lists(_Tree):
    __slots__ = ("starts", "stops", "content")

    def __init__(self, starts, stops, content, meta=None):
        self.starts, self.stops, self.content, self.n, self.meta = starts, stops, content, len(starts), meta or {}

    def cut(self, a, b):
        return _Lists(self.starts[a:b], self.stops[a:b], self.content, self.meta)

    def pick(self, i):
        return _Lists(self.starts[i], self.stops[i], self.content, self.meta)

    def tight(self):
        return _tight(self.starts, self.stops, self.content)

    def values(self):
        ends, content = self.tight()
        flat, ends = content.values(), ends.tolist()
        return [flat[a:b] for a, b in zip(ends, ends[1:])]

    def at(self, i):
        return _seen(self.content, int(self.starts[i]), int(self.stops[i]))

    def field(self, name):
        return _Lists(self.starts, self.stops, self.content.field(name), self.meta)

    def names(self):
        return self.content.names()

    def dense(self):
        ends, content = self.tight()
        lengths = _np.diff(ends)
        if self.n and (lengths != lengths[0]).any():
            raise ValueError("lists of %d to %d elements are no NumPy array: numpy(fill=0) fills the short ones, padded() tells what is there too, "
                             "local() gives NumPy arrays one by one and columns() the flat ones" % (lengths.min(), lengths.max()))
        flat = content.dense()
        return flat.reshape((self.n, int(lengths[0]) if self.n else 0) + flat.shape[1:])

    def columns(self):
        ends, content = self.tight()
        return Lists(ends, content.columns())

    def apart(self, out):
        ends, content = self.tight()
        k, f = out.node("ListOffsetArray", self.meta, offsets=_places(ends))
        out.put(k, "offsets", ends)
        f["content"] = content.apart(out)
        return f

    def said(self):
        return "lists of " + self.content.said()


class _Fixed(_Tree):
    """Lists of the same length, as the last dimensions of NumPy arrays."""

    __slots__ = ("size", "content")

    def __init__(self, size, content, n, meta=None):
        self.size, self.content, self.n, self.meta = size, content, n, meta or {}

    def cut(self, a, b):
        b = max(a, b)
        return _Fixed(self.size, self.content.cut(a * self.size, b * self.size), b - a, self.meta)

    def pick(self, i):
        if isinstance(i, _np.ndarray) and i.dtype == bool:
            i = _np.flatnonzero(i)
        i = _np.asarray(i)
        return _Fixed(self.size, self.content.pick((i[:, None] * self.size + _np.arange(self.size)).reshape(-1)), len(i), self.meta)

    def lists(self):
        s = _np.arange(self.n, dtype=_np.int64) * self.size
        return _Lists(s, s + self.size, self.content, self.meta)

    def tight(self):
        return _np.arange(self.n + 1, dtype=_np.int64) * self.size, self.content.cut(0, self.n * self.size)

    values = _Lists.values

    def at(self, i):
        return _seen(self.content, i * self.size, (i + 1) * self.size)

    def field(self, name):
        return _Fixed(self.size, self.content.field(name), self.n, self.meta)

    def names(self):
        return self.content.names()

    def dense(self):
        flat = self.content.cut(0, self.n * self.size).dense()
        return flat.reshape((self.n, self.size) + flat.shape[1:])

    columns = _Lists.columns

    def apart(self, out):
        _, f = out.node("RegularArray", self.meta, size=self.size)
        f["content"] = self.content.cut(0, self.n * self.size).apart(out)
        return f

    def said(self):
        return "%d * %s" % (self.size, self.content.said())


class _Maybe(_Tree):
    __slots__ = ("index", "content")

    def __init__(self, index, content, meta=None):
        self.index, self.content, self.n, self.meta = index, content, len(index), meta or {}

    def cut(self, a, b):
        return _Maybe(self.index[a:b], self.content, self.meta)

    def pick(self, i):
        return _Maybe(self.index[i], self.content, self.meta)

    def present(self):
        return self.content.pick(self.index[self.index >= 0])

    def values(self):
        there = iter(self.present().values())
        return [next(there) if i >= 0 else None for i in self.index.tolist()]

    def at(self, i):
        i = int(self.index[i])
        return None if i < 0 else self.content.at(i)

    def field(self, name):
        c = self.content.field(name)
        if isinstance(c, _Maybe):
            return _Maybe(_np.where(self.index < 0, -1, c.index[_np.maximum(self.index, 0)]) if c.n else self.index, c.content, c.meta)
        return _Maybe(self.index, c, self.meta)

    def names(self):
        return self.content.names()

    def dense(self):
        if isinstance(self.content, _Text):
            return _np.array(self.values(), dtype=object)
        flat = self.content.dense()
        gone = self.index < 0
        data = flat[_np.maximum(self.index, 0)] if len(flat) else _np.zeros((self.n,) + flat.shape[1:], flat.dtype)
        return _np.ma.MaskedArray(data, _np.broadcast_to(gone.reshape((-1,) + (1,) * (data.ndim - 1)), data.shape).copy())

    def columns(self):
        return Maybe(self.index, self.content.columns())

    def apart(self, out):
        k, f = out.node("IndexedOptionArray", self.meta, index=_places(self.index))
        out.put(k, "index", self.index)
        f["content"] = self.content.apart(out)
        return f

    def said(self):
        return "?" + self.content.said()


class _Coded(_Tree):
    """Elements that are places among a few others."""

    __slots__ = ("index", "content")

    def __init__(self, index, content, meta=None):
        self.index, self.content, self.n, self.meta = index, content, len(index), meta or {}

    def cut(self, a, b):
        return _Coded(self.index[a:b], self.content, self.meta)

    def pick(self, i):
        return _Coded(self.index[i], self.content, self.meta)

    def values(self):
        few = self.content.values()
        return [few[i] for i in self.index.tolist()]

    def at(self, i):
        return self.content.at(int(self.index[i]))

    def field(self, name):
        return _Coded(self.index, self.content.field(name), self.meta)

    def names(self):
        return self.content.names()

    def dense(self):
        return self.content.pick(self.index).dense()

    def columns(self):
        return self.content.pick(self.index).columns()

    def apart(self, out):
        k, f = out.node("IndexedArray", dict(self.meta, __array__="categorical"), index=_places(self.index))
        out.put(k, "index", self.index)
        f["content"] = self.content.apart(out)
        return f

    def said(self):
        return "one of " + self.content.said()


class _Fields(_Tree):
    """Records, or tuples when there are no names."""

    __slots__ = ("called", "contents", "places")

    def __init__(self, called, contents, n, meta=None):
        self.called, self.contents, self.n, self.meta = called, contents, n, meta or {}
        self.places = {k: i for i, k in enumerate(called if called is not None else map(str, range(len(contents))))}

    def cut(self, a, b):
        return _Fields(self.called, [c.cut(a, b) for c in self.contents], max(0, b - a), self.meta)

    def pick(self, i):
        c = [c.pick(i) for c in self.contents]
        return _Fields(self.called, c, c[0].n if c else int(_np.count_nonzero(i)) if getattr(i, "dtype", None) == bool else len(i), self.meta)

    def values(self):
        if not self.contents:
            return [{} if self.called is not None else () for _ in range(self.n)]
        rows = zip(*[c.cut(0, self.n).values() for c in self.contents])
        return list(rows) if self.called is None else [dict(zip(self.called, r)) for r in rows]

    def at(self, i):
        if self.called is None:
            return tuple(c.at(i) for c in self.contents)
        return Row(self, i)

    def field(self, name):
        if name not in self.places:
            raise AttributeError("no field %r: there are %s" % (name, ", ".join(self.places)))
        return self.contents[self.places[name]].cut(0, self.n)

    def names(self):
        return list(self.places)

    def dense(self):
        c = [c.cut(0, self.n).dense() for c in self.contents]
        out = _np.zeros(self.n, [(k, a.dtype, a.shape[1:]) for k, a in zip(self.places, c)])
        for k, a in zip(self.places, c):
            if isinstance(a, _np.ma.MaskedArray) and a.mask.any():
                raise ValueError("field %r has missing values, which NumPy's records have not: use sf.fill_none, or take the fields one by one" % k)
            out[k] = a
        return out

    def columns(self):
        c = [c.cut(0, self.n).columns() for c in self.contents]
        if self.called is None:
            return tuple(c)
        return _record_class(self.meta.get("__record__") or "Record", tuple(self.called))(*c)

    def apart(self, out):
        _, f = out.node("RecordArray", self.meta, fields=self.called)
        f["contents"] = [c.cut(0, self.n).apart(out) for c in self.contents]
        return f

    def said(self):
        return "{%s}" % ", ".join("%s: %s" % (k, c.said()) for k, c in zip(self.places, self.contents))


@_functools.lru_cache(None)
def _record_class(name, fields):
    return _collections.namedtuple(name if name.isidentifier() else "Record", fields, rename=True)


class _Kinds(_Tree):
    """Elements of several types."""

    __slots__ = ("tags", "index", "contents")

    def __init__(self, tags, index, contents, meta=None):
        self.tags, self.index, self.contents, self.n, self.meta = tags, index[:len(tags)], contents, len(tags), meta or {}

    def cut(self, a, b):
        return _Kinds(self.tags[a:b], self.index[a:b], self.contents, self.meta)

    def pick(self, i):
        return _Kinds(self.tags[i], self.index[i], self.contents, self.meta)

    def values(self):
        parts = []
        for k, c in enumerate(self.contents):
            parts.append(iter(c.pick(self.index[self.tags == k]).values()))
        return [next(parts[k]) for k in self.tags.tolist()]

    def at(self, i):
        return self.contents[int(self.tags[i])].at(int(self.index[i]))

    def names(self):
        return [n for n in self.contents[0].names() if all(n in c.names() for c in self.contents)]

    def field(self, name):
        return _Kinds(self.tags, self.index, [c.field(name) for c in self.contents], self.meta)

    def dense(self):
        raise ValueError("elements of several types are no NumPy array: %s" % self.said())

    def columns(self):
        return Kinds(self.tags, self.index, tuple(c.columns() for c in self.contents))

    def apart(self, out):
        k, f = out.node("UnionArray", self.meta, tags="i8", index=_places(self.index))
        out.put(k, "tags", self.tags)
        out.put(k, "index", self.index)
        f["contents"] = [c.apart(out) for c in self.contents]
        return f

    def said(self):
        return "union[%s]" % ", ".join(c.said() for c in self.contents)


def _plain(node):
    """Whether it is numbers in fixed dimensions."""
    while isinstance(node, _Fixed):
        node = node.content
    return isinstance(node, _Numbers)


def _seen(node, a, b):
    """Elements a to b as a user sees them."""
    if isinstance(node, _Numbers):
        return node.data[a:b]
    return node.cut(a, b).dense() if _plain(node) else View(node, a, b)


class View(object):
    """
    Some elements of an array, here: len, for, [i], [a:b], [NumPy array of places or of bool], and the fields of its records.
    Nothing is copied. Functions compiled by Numba take one, and the loops in them read as they do in Python.
    """

    __slots__ = ("_tree", "_from", "_to", "__weakref__")

    def __init__(self, tree, a, b):
        self._tree, self._from, self._to = tree, a, b

    def __len__(self):
        return self._to - self._from

    def __iter__(self):
        t = self._tree
        if isinstance(t, _Text):
            return iter(t.cut(self._from, self._to).values())
        return (t.at(i) for i in range(self._from, self._to))

    def __getitem__(self, k):
        if isinstance(k, (int, _np.integer)):
            i = k + len(self) if k < 0 else k
            if not 0 <= i < len(self):
                raise IndexError("element %d of %d" % (k, len(self)))
            return self._tree.at(self._from + int(i))
        if isinstance(k, str):
            return self._field(k)
        if isinstance(k, slice):
            a, b, step = k.indices(len(self))
            if step == 1:
                return _seen(self._tree, self._from + a, self._from + max(a, b))
            k = _np.arange(a, b, step)
        k = _np.asarray(k)
        if k.ndim != 1:
            raise TypeError("a view takes one element, a range of them, or a list of places; the array itself takes any slice")
        if k.dtype != bool:
            k = _np.where(k < 0, k + len(self), k)
        t = self._tree.cut(self._from, self._to).pick(k)
        return _seen(t, 0, t.n)

    def _field(self, name):
        return _seen(self._tree.field(name), self._from, self._to)

    def __getattr__(self, name):
        if name.startswith("__"):
            raise AttributeError(name)
        return self._field(name)

    @property
    def fields(self):
        return self._tree.names()

    def to_list(self):
        return self._tree.cut(self._from, self._to).values()

    tolist = to_list

    def numpy(self):
        return self._tree.cut(self._from, self._to).dense()

    def __array__(self, dtype=None, copy=None):
        a = self.numpy()
        return a if dtype is None else a.astype(dtype)

    def __repr__(self):
        n = len(self)
        return _cut("View(%r)" % self[:20].tolist() if n <= 20 else "View(%s, ... %d in all)" % (_cut(repr(self[:20].tolist()), 300), n), 400)

    def __reduce__(self):
        return _view_again, (_written(self._tree.cut(self._from, self._to)),)

    def __dir__(self):
        return list(object.__dir__(self)) + self.fields

    @property
    def _numba_type_(self):
        return _numba().type_of(self)


class Row(object):
    """One record, here: r.pt, r["pt"], dict(r), r.to_list()."""

    __slots__ = ("_tree", "_at", "__weakref__")

    def __init__(self, tree, at):
        self._tree, self._at = tree, at

    def __getattr__(self, name):
        t = self._tree
        i = t.places.get(name)
        if i is None:
            kind = t.meta.get("__record__")
            raise AttributeError("no field %r: there are %s" % (name, ", ".join(t.places)) + ("; what every %s knows is computed for all of them at once, on "
                                 "the array itself: x.%s" % (kind, name) if kind else ""))
        return t.contents[i].at(self._at)

    def __getitem__(self, name):
        try:
            return self.__getattr__(name)
        except AttributeError as e:
            raise KeyError(str(e))

    def keys(self):
        return list(self._tree.places)

    @property
    def fields(self):
        return self.keys()

    def __len__(self):
        return len(self._tree.places)

    def __iter__(self):
        return iter(self.keys())

    def to_list(self):
        return self._tree.cut(self._at, self._at + 1).values()[0]

    tolist = to_list

    def __eq__(self, other):
        return self.to_list() == (other.to_list() if isinstance(other, (Row, Record)) else other)

    def __ne__(self, other):
        return not self == other

    __hash__ = None

    def __repr__(self):
        return _cut("%s(%s)" % (self._tree.meta.get("__record__") or "Row", ", ".join("%s=%r" % kv for kv in self.to_list().items())), 400)

    def __reduce__(self):
        return _row_again, (_written(self._tree.cut(self._at, self._at + 1)),)

    def __dir__(self):
        return list(object.__dir__(self)) + self.keys()

    @property
    def _numba_type_(self):
        return _numba().type_of(self)


def _again(b):
    return _value_again(b, _DEFAULT)


def _value_again(b, session):
    node, single = _opened(_np.frombuffer(b, _np.uint8))
    return _put(session, node, single)


def _view_again(b):
    node, _ = _opened(_np.frombuffer(b, _np.uint8))
    return View(node, 0, node.n)


def _row_again(b):
    return _view_again(b)[0]


# ===========================================================================
# The file that arrays travel in
# ===========================================================================

_CODES = {"b1": "BOOL", "u1": "U8", "i1": "I8", "u2": "U16", "i2": "I16", "u4": "U32", "i4": "I32", "u8": "U64", "i8": "I64", "f2": "F16", "f4": "F32", "f8": "F64",
          "c8": "C64"}
_DTYPES = {v: _np.dtype("<" + k if k != "b1" else "?") for k, v in _CODES.items()}
_SMALL = 1 << 15
_LARGE = 1 << 26


def _bytes_of(answer, session):
    """The bytes of an array, those of a file being read or, when they are many, mapped."""
    if "data" in answer:
        return _np.frombuffer(bytearray(_base64.b64decode(answer["data"])), _np.uint8)
    path = _native(answer["path"])
    left = session.__dict__.setdefault("_left", [])
    for p in list(left):
        try:
            _os.remove(p)
            left.remove(p)
        except OSError:
            pass
    if _os.path.getsize(path) >= _LARGE:
        left.append(path)
        return _np.memmap(path, _np.uint8, "c")
    b = _np.fromfile(path, _np.uint8)
    _os.remove(path)
    return b


def _opened(b):
    """The tree in such bytes, and whether it is one element."""
    size = int.from_bytes(b[:8].tobytes(), "little")
    head = _json.loads(b[8:8 + size].tobytes().decode("utf-8"))
    said = head["__metadata__"]

    def get(name):
        t = head.get(name)
        if t is None:
            raise ValueError("no buffer %r" % name)
        lo, hi = t["data_offsets"]
        return b[8 + size + lo:8 + size + hi].view(_np.ndarray).view(_DTYPES[t["dtype"]])
    return _together(_json.loads(said["form"]), int(said["length"]), get), said.get("single") == "true"


def _written(node, single=False):
    """A tree as bytes, or in pieces for a file."""
    return b"".join(p if isinstance(p, bytes) else p.tobytes() for p in _pieces(node, single))


def _pieces(node, single):
    out = _Parts()
    form = node.apart(out)
    head = {"__metadata__": dict({"form": _json.dumps(form), "length": str(node.n)}, **({"single": "true"} if single else {}))}
    at = 0
    arrays = []
    for k, a in sorted(out.buffers.items(), key=lambda e: -e[1].dtype.itemsize):
        shape = [len(a)]
        a = _np.ascontiguousarray(a)
        if a.dtype.byteorder == ">" or a.dtype.byteorder == "=" and _sys.byteorder == "big":
            a = a.astype(a.dtype.newbyteorder("<"))
        if a.dtype.kind in "mM":
            a = a.view("<i8")
        elif a.dtype == _np.complex128:
            a, shape = a.view("<f8"), shape + [2]
        head[k] = {"dtype": _CODES[a.dtype.str[1:]], "shape": shape, "data_offsets": [at, at + a.nbytes]}
        at += a.nbytes
        arrays.append(a)
    j = _json.dumps(head).encode("ascii")
    j += b" " * (-len(j) % 8)
    return [len(j).to_bytes(8, "little"), j] + arrays


def _put(session, node, single=False):
    """An array of the session from a tree."""
    pieces = _pieces(node, single)
    with session._lock:
        session._puts = getattr(session, "_puts", 0) + 1
        name = "_p%d" % session._puts
        if sum(len(p) if isinstance(p, bytes) else p.nbytes for p in pieces) < _SMALL:
            b = b"".join(p if isinstance(p, bytes) else p.tobytes() for p in pieces)
            return session._value(session.ask("put", name=name, data=_base64.b64encode(b).decode("ascii")))
        if session._process is None:
            session.ask("names")
        path = _os.path.join(session._folder, name + ".safetensors")
        try:
            with _io.open(path, "wb") as f:
                for p in pieces:
                    f.write(p if isinstance(p, bytes) else memoryview(p).cast("B") if p.size else b"")
            return session._value(session.ask("put", name=name, path=session._there(path)))
        finally:
            _os.remove(path)


def _type_of(name):
    m = _re.match(r"(datetime|timedelta)64(?:\[(.*)\])?$", name)
    return _np.dtype("%s8%s" % ("M" if m.group(1) == "datetime" else "m", "[%s]" % m.group(2) if m.group(2) else "")) if m else _np.dtype(name)


def _together(form, n, get):
    """The tree of a description and a function that gives the buffers it names."""
    if isinstance(form, str):
        form = {"class": "NumpyArray", "primitive": form}
    kind, meta, key = form["class"], dict(form.get("parameters") or {}), form.get("form_key")
    array_, meta = meta.pop("__array__", None), meta

    def data(attribute, dtype=None):
        a = get("%s-%s" % (key, attribute))
        if not isinstance(a, _np.ndarray):
            a = _np.frombuffer(a, _np.uint8)
        if dtype is None:
            dtype = _np.dtype({"i": "int", "u": "uint"}[form[attribute][0]] + form[attribute][1:])
        return a if a.dtype == dtype else a.reshape(-1).view(_np.uint8).view(dtype)

    if kind == "EmptyArray":
        return _Nothing(meta)
    if kind == "NumpyArray":
        shape = [int(d) for d in form.get("inner_shape") or ()]
        total = n * int(_np.prod(shape, dtype=_np.int64))
        node = _Numbers(data("data", _type_of(form["primitive"]))[:total], {} if shape else meta)
        for d in range(len(shape) - 1, -1, -1):
            node = _Fixed(shape[d], node, n * int(_np.prod(shape[:d], dtype=_np.int64)), meta if d == 0 else {})
        return node
    if kind in ("ListOffsetArray", "ListArray"):
        if kind == "ListArray":
            starts, stops = data("starts")[:n], data("stops")[:n]
            total = int(stops.max()) if n else 0
        else:
            ends = data("offsets")[:n + 1]
            starts, stops, total = ends[:-1], ends[1:], int(ends[n]) if len(ends) else 0
            starts, stops = (starts, stops) if len(ends) else (_np.zeros(0, _np.int64),) * 2
        content = _together(form["content"], total, get)
        if array_ in ("string", "bytestring"):
            return _Text(starts, stops, content.data if isinstance(content, _Numbers) else _np.zeros(0, _np.uint8), array_ == "bytestring", meta)
        return _Lists(starts, stops, content, meta)
    if kind == "RegularArray":
        size = int(form["size"])
        content = _together(form["content"], n * size, get)
        if array_ in ("string", "bytestring"):
            s = _np.arange(n, dtype=_np.int64) * size
            return _Text(s, s + size, content.data, array_ == "bytestring", meta)
        return _Fixed(size, content, n, meta)
    if kind in ("IndexedOptionArray", "IndexedArray"):
        index = data("index")[:n]
        content = _together(form["content"], int(index.max()) + 1 if n and int(index.max()) >= 0 else 0, get)
        if kind == "IndexedArray":
            return _Coded(index, content, meta) if array_ == "categorical" else content.pick(index)
        if array_ == "categorical":
            return _Maybe(_np.where(index < 0, -1, _np.arange(n)), _Coded(_np.maximum(index, 0), content))
        return _Maybe(index, content, meta)
    if kind == "UnmaskedArray":
        return _Maybe(_np.arange(n), _together(form["content"], n, get), meta)
    if kind in ("ByteMaskedArray", "BitMaskedArray"):
        there = data("mask", _np.uint8)
        if kind == "BitMaskedArray":
            there = _np.unpackbits(there, bitorder="little" if form.get("lsb_order", True) else "big")
        there = (there[:n] != 0) == bool(form["valid_when"])
        return _Maybe(_np.where(there, _np.arange(n), -1), _together(form["content"], n, get), meta)
    if kind == "UnionArray":
        tags, index = data("tags", _np.int8)[:n], data("index")[:n]
        contents = []
        for k, c in enumerate(form["contents"]):
            i = index[tags == k]
            contents.append(_together(c, int(i.max()) + 1 if len(i) else 0, get))
        return _Kinds(tags, index, contents, meta)
    if kind == "RecordArray":
        contents, names = form["contents"], form.get("fields")
        if isinstance(contents, dict):
            names, contents = list(contents), list(contents.values())
        return _Fields(names, [_together(c, n, get) for c in contents], n, meta)
    raise ValueError("a description has no nodes of class %r" % kind)


def from_buffers(form, length, buffers, buffer_key="{form_key}-{attribute}", session=None):
    """
    The array of a description and its buffers, NumPy arrays or bytes in anything with [name]: what x.buffers() gives, and what
    functions called to_buffers give elsewhere.
    """
    if not isinstance(form, (str, dict)):
        form = form.to_dict() if hasattr(form, "to_dict") else _json.loads(form.to_json())
    if isinstance(form, str):
        form = _json.loads(form) if form.lstrip()[:1] in '{"' else form

    def get(name):
        key, attribute = name.rsplit("-", 1)
        return buffers[buffer_key.format(form_key=key, attribute=attribute)]
    return _put(session or _DEFAULT, _together(form, int(length), get))


# ===========================================================================
# Values of Python as columns
# ===========================================================================

def array(values, type=None, dtype=None, session=None):
    """
    An array of anything: lists in lists, dicts, tuples, texts, numbers, dates, None, NumPy arrays and lists of them; arrays of
    PyTorch, TensorFlow, JAX, CuPy, Arrow, pandas and Polars; and what takes itself apart into buffers. type is what it should be,
    as in "var * {pt: float32, name: ?string}"; dtype that of its numbers.
    """
    s = session or _session_of(values) or _DEFAULT
    if isinstance(values, Symbol):
        out = values
    elif isinstance(values, Array):
        out = values if values._session is s else _value_again(values._packed(), s)
    else:
        one = values is None or isinstance(values, (str, bytes, bytearray, int, float, complex, dict, _np.generic, Row, _datetime.date, _datetime.timedelta)) \
            or isinstance(values, tuple) and _GROWING.get(values.__class__) is None
        if one and isinstance(values, (dict, tuple)) and _session_of(values) is not None:
            # a record of arrays of the session
            w = _Writing(s)
            out = w.done("array(%s)" % w.text(values))
        else:
            out = _put(s, _tree_of([values]) if one else _tree(values), one)
    if type is not None:
        out = s.call("enforce_type", (out, type))
    return out if dtype is None else s.call("values_astype", (out, dtype))


def _tree(v):
    """The columns of a value that has elements."""
    if isinstance(v, _np.ndarray):
        return _of_numpy(v)
    if isinstance(v, View):
        return v._tree.cut(v._from, v._to)
    if isinstance(v, Array):
        return v._fetched()
    if v.__class__ in _GROWING:
        return _grown(v)
    if isinstance(v, (list, tuple)):
        return _tree_of(list(v))
    if isinstance(v, range):
        return _Numbers(_np.arange(v.start, v.stop, v.step))
    root = v.__class__.__module__.split(".")[0]
    if root in _FROM:
        return _FROM[root](v)
    apart = getattr(_sys.modules.get(root), "to_buffers", None)
    if apart is not None:
        # an array of another library, by its buffers
        form, length, data = apart(v)
        holder = {}
        _collect(form.to_dict() if hasattr(form, "to_dict") else _json.loads(form.to_json()), int(length), data, holder)
        return holder["tree"]
    if hasattr(v, "__dlpack__") and not hasattr(v, "__array__"):
        return _of_numpy(_np.from_dlpack(v))
    if hasattr(v, "__array__"):
        return _of_numpy(_np.asarray(v))
    if hasattr(v, "__iter__"):
        return _tree_of(list(v))
    raise TypeError("nothing of type %s can be put in an array" % v.__class__.__name__)


def _collect(form, length, data, holder):
    holder["tree"] = _together(form, length, lambda name: data[name])


def _of_numpy(a):
    if isinstance(a, _np.ma.MaskedArray):
        gone = _np.ma.getmaskarray(a)
        flat = _of_numpy(_np.ma.getdata(a).reshape(-1))
        node = _Maybe(_np.where(gone.reshape(-1), -1, _np.arange(gone.size)), flat)
        return _shaped(node, a.shape)
    if a.ndim == 0:
        return _of_numpy(a.reshape(1))
    if a.ndim > 1:
        return _shaped(_of_numpy(_np.ascontiguousarray(a).reshape(-1)), a.shape)
    if a.dtype.names is not None:
        return _Fields(list(a.dtype.names), [_of_numpy(_np.ascontiguousarray(a[n])) for n in a.dtype.names], len(a))
    k = a.dtype.kind
    if k == "O":
        return _tree_of(a.tolist())
    if k == "U":
        return _tree_of(a.tolist())
    if k in "SV":
        size = a.dtype.itemsize
        b = _np.ascontiguousarray(a).view(_np.uint8).reshape(-1)
        s = _np.arange(len(a), dtype=_np.int64) * size
        # NumPy fills them with zeros
        lengths = size - _np.argmax(b.reshape(len(a), size)[:, ::-1] != 0, axis=1) if len(a) and size else _np.zeros(len(a), _np.int64)
        if len(a) and size:
            lengths[~(b.reshape(len(a), size) != 0).any(axis=1)] = 0
        return _Text(s, s + (lengths if k == "S" else size), b, True)
    if a.dtype.byteorder not in "=|<" or not a.dtype.isnative:
        a = a.astype(a.dtype.newbyteorder("="))
    if a.dtype.str[1:] not in _CODES and k not in "mM" and a.dtype != _np.complex128:
        a = a.astype(_np.complex128 if k == "c" else _np.float64)
    return _Numbers(a)


def _shaped(node, shape):
    n = 1
    for d in shape:
        n *= d
    for d in range(len(shape) - 1, 0, -1):
        n = int(_np.prod(shape[:d], dtype=_np.int64))
        node = _Fixed(shape[d], node, n)
    return node


_INTEGERS = (int, _np.integer)
_REALS = (int, float, _np.integer, _np.floating)


def _family(t):
    """What sort of a column values of a type of Python belong in."""
    if issubclass(t, (bool, _np.bool_)):
        return "bool"
    if issubclass(t, _np.datetime64) or issubclass(t, _datetime.date):
        return "date"
    if issubclass(t, _np.timedelta64) or issubclass(t, _datetime.timedelta):
        return "span"
    if issubclass(t, (_np.str_, str)) or issubclass(t, _os.PathLike):
        return "text"
    if issubclass(t, (bytes, bytearray)):
        return "bytes"
    if issubclass(t, (int, float, complex, _np.number)):
        return "number"
    if issubclass(t, dict) or t in (Row, Record) or hasattr(t, "__dataclass_fields__") or issubclass(t, tuple) and hasattr(t, "_fields"):
        return "record"
    if issubclass(t, tuple):
        return "tuple"
    if issubclass(t, (list, _np.ndarray, Array, View, range, set, frozenset, _collections.deque)) or hasattr(t, "__iter__") or hasattr(t, "__array__"):
        return "list"
    if hasattr(t, "__float__"):
        return "number"
    raise TypeError("nothing of type %s can be put in an array" % t.__name__)


def _tree_of(v):
    """
    The columns of a list of values. It goes down one level at a time and not one value at a time: what a level is made of is
    told by the set of the types in it, and the lists of a level are joined to be the next, all in loops that Python has in C.
    """
    kinds = set(map(type, v))
    if type(None) in kinds:
        there = [x is not None for x in v]
        index = _np.where(there, _np.cumsum(there) - 1, -1) if v else _np.zeros(0, _np.int64)
        return _Maybe(index.astype(_np.int64), _tree_of([x for x in v if x is not None]))
    if not kinds:
        return _Nothing()
    families = {}
    for t in kinds:
        families.setdefault(_family(t), []).append(t)
    if len(families) > 1:
        # one column for each sort, in the order they are met
        order = list(_collections.OrderedDict.fromkeys(_family(type(x)) for x in v))
        tags = _np.array([order.index(_family(type(x))) for x in v], _np.int8)
        index = _np.zeros(len(v), _np.int64)
        for k in range(len(order)):
            index[tags == k] = _np.arange(_np.count_nonzero(tags == k))
        return _Kinds(tags, index, [_tree_of([x for x, t in zip(v, tags.tolist()) if t == k]) for k in range(len(order))])
    family = next(iter(families))
    return _COLUMNS[family](v, kinds)


def _bools(v, kinds):
    return _Numbers(_np.array(v, dtype=bool))


def _numbers(v, kinds):
    if len(kinds) == 1 and issubclass(next(iter(kinds)), _np.generic):
        return _of_numpy(_np.array(v))
    if all(issubclass(t, _INTEGERS) for t in kinds):
        try:
            return _Numbers(_np.array(v, dtype=_np.int64))
        except OverflowError:
            if min(v) >= 0 and max(v) < 1 << 64:
                return _Numbers(_np.array(v, dtype=_np.uint64))
            return _Numbers(_np.array([float(x) for x in v]))
    if any(issubclass(t, (complex, _np.complexfloating)) for t in kinds):
        return _Numbers(_np.array(v, dtype=_np.complex128))
    return _Numbers(_np.array(v if all(issubclass(t, _REALS) for t in kinds) else [float(x) for x in v], dtype=_np.float64))


def _texts(v, kinds):
    if any(issubclass(t, _os.PathLike) for t in kinds):
        v = [_os.fspath(x) if isinstance(x, _os.PathLike) else x for x in v]
    whole = "".join(v)
    if whole.isascii():
        data = whole.encode("ascii")
    else:
        v = [x.encode("utf-8", "surrogatepass") for x in v]
        data = b"".join(v)
    ends = _ends(_np.fromiter(map(len, v), _np.int64, len(v)))
    return _Text(ends[:-1], ends[1:], _np.frombuffer(data, _np.uint8), False)


def _raws(v, kinds):
    ends = _ends(_np.fromiter(map(len, v), _np.int64, len(v)))
    return _Text(ends[:-1], ends[1:], _np.frombuffer(b"".join(v), _np.uint8), True)


def _dates(v, kinds):
    if any(issubclass(t, _datetime.datetime) for t in kinds):
        v = [x.astimezone(_datetime.timezone.utc).replace(tzinfo=None) if isinstance(x, _datetime.datetime) and x.tzinfo is not None else x for x in v]
    a = _np.array(v, dtype="datetime64" if any(issubclass(t, _np.generic) for t in kinds) else "datetime64[us]" if any(issubclass(t, _datetime.datetime) for t in kinds)
                  else "datetime64[D]")
    return _Numbers(a)


def _spans(v, kinds):
    return _Numbers(_np.array(v, dtype="timedelta64" if any(issubclass(t, _np.generic) for t in kinds) else "timedelta64[us]"))


def _lists(v, kinds):
    if any(not issubclass(t, list) for t in kinds):
        if all(issubclass(t, _np.ndarray) for t in kinds) and all(a.ndim > 0 and a.dtype == v[0].dtype and a.shape[1:] == v[0].shape[1:] for a in v) \
                and not any(isinstance(a, _np.ma.MaskedArray) for a in v):
            # NumPy arrays end to end
            ends = _ends(_np.fromiter(map(len, v), _np.int64, len(v)))
            return _Lists(ends[:-1], ends[1:], _of_numpy(_np.concatenate(v)))
        v = [x if isinstance(x, list) else _tree(x).values() if not isinstance(x, (range, set, frozenset, _collections.deque)) else list(x) for x in v]
    ends = _ends(_np.fromiter(map(len, v), _np.int64, len(v)))
    return _Lists(ends[:-1], ends[1:], _tree_of(list(_itertools.chain.from_iterable(v))))


def _tuples(v, kinds):
    sizes = set(map(len, v))
    if len(sizes) > 1:
        order = list(_collections.OrderedDict.fromkeys(map(len, v)))
        tags = _np.array([order.index(len(x)) for x in v], _np.int8)
        index = _np.zeros(len(v), _np.int64)
        for k in range(len(order)):
            index[tags == k] = _np.arange(_np.count_nonzero(tags == k))
        return _Kinds(tags, index, [_tuples([x for x in v if len(x) == n], kinds) for n in order])
    return _Fields(None, [_tree_of(list(c)) for c in zip(*v)], len(v))


def _records(v, kinds):
    if any(not issubclass(t, dict) for t in kinds):
        v = [x if isinstance(x, dict) else x._asdict() if hasattr(x, "_asdict") else x.to_list() if isinstance(x, (Row, Record))
             else {k: getattr(x, k) for k in x.__dataclass_fields__} for x in v]
    keys = set(map(tuple, v))
    if len(keys) == 1:
        names = keys.pop()
        contents = [_tree_of(list(map(_operator.itemgetter(k), v))) for k in names]
    else:
        # a field that some have and others have not is one that may be missing
        names = _collections.OrderedDict.fromkeys(_itertools.chain.from_iterable(v))
        contents = [_tree_of([x.get(k) for x in v]) for k in names]
    kind_ = next(iter(kinds))
    meta = {"__record__": kind_.__name__} if len(kinds) == 1 and not issubclass(kind_, dict) and kind_ not in (Row, Record) else {}
    if len(kinds) == 1 and kind_ is Row:
        return _tree_of(v)
    return _Fields([str(k) for k in names], contents, len(v), meta)


_COLUMNS = {"bool": _bools, "number": _numbers, "text": _texts, "bytes": _raws, "date": _dates, "span": _spans, "list": _lists, "tuple": _tuples, "record": _records}


# ===========================================================================
# Other libraries
# ===========================================================================

def _node(x):
    return x._fetched() if isinstance(x, Array) else x._tree.cut(x._from, x._to) if isinstance(x, View) else array(x)._fetched()


def _dense_or_ragged(node, dense, ragged, what):
    """Numbers in fixed dimensions by one function, lists of them by another, records as a dict of what their fields are."""
    if isinstance(node, _Fields):
        return {k: _dense_or_ragged(node.field(k), dense, ragged, what) for k in node.names()}
    if _plain(node):
        return dense(node.dense())
    splits = []
    n = node
    while isinstance(n, (_Lists, _Fixed)) and not _plain(n):
        ends, n = n.tight()
        splits.append(ends)
    if splits and _plain(n):
        return ragged(n.dense(), splits)
    if splits and isinstance(n, _Fields):
        return {k: _dense_or_ragged(node.field(k), dense, ragged, what) for k in n.names()}
    raise TypeError("%s has no tensor of %s: fill what is missing (sf.fill_none), choose the numbers, or take columns()" % (what, node.said()))


def to_torch(x):
    """A tensor of PyTorch; lists of different lengths are a nested one (jagged), records a dict of tensors."""
    import torch

    def ragged(flat, splits):
        if len(splits) > 1:
            raise TypeError("PyTorch has tensors with one ragged dimension, not %d: flatten some, or take padded() or columns()" % len(splits))
        return torch.nested.nested_tensor_from_jagged(torch.from_numpy(flat), torch.from_numpy(splits[0].astype(_np.int64)))
    return _dense_or_ragged(_node(x), torch.from_numpy, ragged, "PyTorch")


def _of_torch(t):
    if t.is_nested:
        if str(t.layout) == "torch.jagged" and getattr(t, "_ragged_idx", 1) == 1:
            values, ends = t.values().detach().cpu().resolve_conj().numpy(), t.offsets().cpu().numpy()
            lengths = t.lengths() if callable(getattr(t, "lengths", None)) else None
            return _Lists(ends[:-1], ends[:-1] + lengths.cpu().numpy() if lengths is not None else ends[1:], _of_numpy(values))
        return _lists([u.detach().cpu().numpy() for u in t.unbind()], {_np.ndarray})
    t = t.detach().cpu().resolve_conj()
    return _of_numpy((t.float() if str(t.dtype) == "torch.bfloat16" else t).numpy())


def from_torch(tensor):
    """An array of a tensor of PyTorch, nested ones as lists."""
    return array(tensor)


def to_tensorflow(x):
    """A tensor of TensorFlow, or a RaggedTensor when lists have different lengths; records give a dict of them."""
    import tensorflow as tf
    n = _node(x)
    if isinstance(n, _Text):
        return tf.constant(n.values())
    return _dense_or_ragged(n, tf.convert_to_tensor, lambda flat, splits: tf.RaggedTensor.from_nested_row_splits(flat, [s.astype(_np.int64) for s in splits], validate=False),
                            "TensorFlow")


def _of_tensorflow(t):
    if hasattr(t, "nested_row_splits"):
        node = _of_numpy(t.flat_values.numpy())
        for s in reversed(t.nested_row_splits):
            s = s.numpy()
            node = _Lists(s[:-1], s[1:], node)
        return node
    if hasattr(t, "dense_shape") and hasattr(t, "indices"):
        import tensorflow as tf
        t = tf.sparse.to_dense(t)
    return _of_numpy(t.numpy())


def from_tensorflow(tensor):
    """An array of a tensor of TensorFlow, ragged ones as lists."""
    return array(tensor)


def to_jax(x):
    """An array of JAX, or a dict of them. JAX has no lists of different lengths: x.columns() is the tree it can take instead."""
    import jax.numpy as jnp

    def ragged(flat, splits):
        raise TypeError("JAX has no arrays of lists of different lengths: x.columns() is a tree of the flat ones, padded() fills the lists")
    return _dense_or_ragged(_node(x), jnp.asarray, ragged, "JAX")


def from_jax(values):
    """An array of one of JAX."""
    return array(values)


def to_cupy(x):
    """An array on the graphics card, by CuPy; x.columns() has the parts of lists of different lengths."""
    import cupy

    def ragged(flat, splits):
        raise TypeError("CuPy has no arrays of lists of different lengths: x.columns() has the flat ones, padded() fills the lists")
    return _dense_or_ragged(_node(x), cupy.asarray, ragged, "CuPy")


def from_cupy(values):
    """An array of one of CuPy."""
    return array(values)


def from_dlpack(values):
    """An array of anything that knows how to share its memory by DLPack."""
    return array(_np.from_dlpack(values))


def to_list(x):
    """Lists, dicts, numbers and texts of Python."""
    return x.to_list() if isinstance(x, (Array, View, Row)) else array(x).to_list()


def to_numpy(x, fill=None, length=None):
    """A NumPy array, see Array.numpy."""
    return (x if isinstance(x, Array) else array(x)).numpy(fill, length)


def _padded(node, fill, length):
    if isinstance(node, _Lists) and isinstance(node.content, _Fields):
        out = {k: _padded(node.field(k), fill, length) for k in node.names()}
        return {k: v[0] for k, v in out.items()}, next(iter(out.values()))[1]
    ends, content = node.tight()
    flat = content.dense()
    if isinstance(flat, _np.ma.MaskedArray):
        raise ValueError("what is missing in the lists is filled first: sf.fill_none(x, value)")
    lengths = _np.diff(ends)
    m = int(length if length is not None else lengths.max() if len(lengths) else 0)
    there = _np.arange(m) < lengths[:, None]
    out = _np.full((node.n, m) + flat.shape[1:], fill, flat.dtype)
    out[there] = flat[_np.repeat(ends[:-1] - _ends(_np.minimum(lengths, m))[:-1], _np.minimum(lengths, m)) + _np.arange(int(_np.minimum(lengths, m).sum()))]
    return out, there


def _series(node):
    """A column of pandas."""
    import pandas as pd
    if isinstance(node, _Coded):
        return pd.Categorical.from_codes(node.index, categories=node.content.values())
    if isinstance(node, _Maybe) and isinstance(node.content, _Coded):
        c = node.content
        return pd.Categorical.from_codes(_np.where(node.index < 0, -1, c.index[_np.maximum(node.index, 0)]) if c.n else node.index, categories=c.content.values())
    if isinstance(node, _Maybe) and isinstance(node.content, _Numbers):
        m = node.dense()
        k, gone = m.dtype.kind, _np.ma.getmaskarray(m)
        if k in "iub":
            return (pd.arrays.BooleanArray if k == "b" else pd.arrays.IntegerArray)(_np.ma.getdata(m).copy(), gone)
        if k in "mM":
            out = _np.ma.getdata(m).copy()
            out[gone] = "NaT"
            return out
        return _np.where(gone, _np.nan, _np.ma.getdata(m))
    return node.data if isinstance(node, _Numbers) else pd.Series(node.values(), dtype="str" if isinstance(node, _Text) and not node.raw else object).array


def to_pandas(x, how="inner"):
    """
    A DataFrame: a row for each innermost element, the places of the lists it is in being its index (entry, subentry...). how says
    what becomes of columns whose lists are not the same: "inner", "outer", "left", "right", or None for a frame of each sort.
    """
    import pandas as pd

    def frame(t):
        node = t._fetched()
        names = node.names()
        said = (t._notes or {}).get("table") or {}
        index = [k for k in said.get("index") or [] if k in names]
        c = {k: _series(node.field(k)) for k in names}
        f = pd.DataFrame({k: v for k, v in c.items() if k not in index}, index=None if index else range(node.n))
        if len(index) == 1:
            f.index = pd.Index(c[index[0]], name=index[0])
        elif index:
            f.index = pd.MultiIndex.from_arrays([c[k] for k in index], names=index)
        # what lists each column was in, for from_pandas
        f.attrs["sheaf"] = said
        return f
    x = array(x)
    t = x._session.call("to_dataframe", (x,), {"how": how})
    return frame(t) if how is not None else [frame(u) for u in t]


def _of_pandas(v):
    import pandas as pd
    if isinstance(v, pd.DataFrame):
        return _Fields([str(c) for c in v.columns], [_of_pandas(v.iloc[:, i]) for i in range(v.shape[1])], len(v))
    if isinstance(v, pd.MultiIndex):
        return _of_pandas(v.to_frame())
    d = v.dtype
    if isinstance(d, pd.CategoricalDtype):
        codes = _np.asarray(v.cat.codes if isinstance(v, pd.Series) else v.codes).astype(_np.int64)
        few = _of_pandas(pd.Series(d.categories))
        if (codes >= 0).all():
            return _Coded(codes, few)
        return _Maybe(_np.where(codes < 0, -1, _np.arange(len(codes))), _Coded(_np.maximum(codes, 0), few))
    if getattr(d, "tz", None) is not None:
        v = (v.dt if isinstance(v, pd.Series) else v).tz_convert("UTC")
        v = (v.dt if isinstance(v, pd.Series) else v).tz_localize(None)
        d = v.dtype
    if isinstance(d, _np.dtype) and d.kind != "O":
        return _of_numpy(_np.asarray(v))
    gone = _np.asarray(pd.isna(v))
    if hasattr(d, "numpy_dtype") and d.numpy_dtype.kind in "iubf" and not isinstance(d, pd.StringDtype):
        a = v.to_numpy(dtype=d.numpy_dtype, na_value=d.numpy_dtype.type(0))
        return _Maybe(_np.where(gone, -1, _np.arange(len(a))), _Numbers(a)) if gone.any() else _Numbers(a)
    return _tree_of([None if g else x for x, g in zip(v.tolist(), gone.tolist())])


def from_pandas(frame, nested=True):
    """
    An array of a DataFrame or a Series. When the index is of several levels of places, as to_pandas gives, the lists are made
    again (nested=False: a flat table with the levels as columns); an index with a name is one more column.
    """
    import pandas as pd
    x = array(frame)
    if not isinstance(frame, pd.DataFrame):
        return x
    levels = [n if n is not None else "level_%d" % i for i, n in enumerate(frame.index.names)]
    several = isinstance(frame.index, pd.MultiIndex)
    if not several and frame.index.name is None:
        return x
    c = frame.index.to_frame()
    c.columns = levels
    n = _tree(frame)
    places = _tree(c)
    t = _put(_DEFAULT, _Fields(levels + n.called, places.contents + n.contents, n.n))
    said = frame.attrs.get("sheaf")
    if nested and said and said.get("index") == levels:
        return t._session.call("from_dataframe", (t._session.call("with_attrs", (t, {"table": said})),))
    if nested and several and all(isinstance(p, _Numbers) and p.data.dtype.kind in "iu" for p in places.contents):
        return t._session.call("from_dataframe", (t,), {"index": levels})
    return t


def _through(x, function, ending=".arrow", **options):
    """What a library reads from a file that is written for it and taken away after."""
    x = array(x)
    path = _os.path.join(x._session._folder, "through-%d%s" % (id(x), ending))
    x._session.call("to_feather", (x, x._session._there(path)), options)
    try:
        return function(path)
    finally:
        try:
            _os.remove(path)
        except OSError:
            pass


def _back(write, session=None):
    s = session or _DEFAULT
    s.ask("names")
    path = _os.path.join(s._folder, "back-%d.arrow" % _threading.get_ident())
    try:
        write(path)
        return s.call("materialize", (s.call("from_feather", (s._there(path),)),))
    finally:
        try:
            _os.remove(path)
        except OSError:
            pass


def to_arrow(x):
    """A table of Arrow, by pyarrow."""
    import pyarrow as pa

    def read(path):
        with pa.OSFile(path, "rb") as f:
            return pa.ipc.open_file(f).read_all()
    return _through(x, read)


def _write_arrow(t, path):
    import pyarrow as pa
    t = t if hasattr(t, "schema") else pa.table({"": t})
    if isinstance(t, pa.RecordBatch):
        t = pa.Table.from_batches([t])
    with pa.OSFile(path, "wb") as f, pa.ipc.new_file(f, t.schema) as w:
        w.write_table(t)


def from_arrow(table):
    """An array of a table, a batch or an array of pyarrow."""
    x = _back(lambda path: _write_arrow(table, path))
    return x if hasattr(table, "schema") or x.fields != [""] else x[""]


def to_polars(x):
    """A DataFrame of Polars, lists and records in its cells."""
    import polars as pl
    return _through(x, lambda path: pl.read_ipc(path, memory_map=False))


def from_polars(frame):
    """An array of a DataFrame or a Series of Polars."""
    if not hasattr(frame, "write_ipc"):
        return _back(frame.to_frame("x").write_ipc).x
    return _back(frame.write_ipc)


def to_cudf(x):
    """A DataFrame of cuDF, on the graphics card."""
    import cudf
    return cudf.DataFrame.from_arrow(to_arrow(x))


def from_cudf(frame):
    """An array of a DataFrame or a Series of cuDF."""
    return from_arrow(frame.to_arrow())


def _of_array_api(v):
    return _of_numpy(_np.asarray(v))


_FROM = {"torch": _of_torch, "tensorflow": _of_tensorflow, "jax": _of_array_api, "jaxlib": _of_array_api, "pandas": _of_pandas,
         "cupy": lambda v: _of_numpy(v.get()), "pyarrow": lambda v: from_arrow(v)._fetched(), "polars": lambda v: from_polars(v)._fetched(),
         "cudf": lambda v: from_cudf(v)._fetched()}


def to_rdataframe(x, tree="Events", path=None):
    """
    A data frame of ROOT with the columns of an array: lists of records muon are nmuon, muon_pt, muon_eta... It reads a file,
    a temporary one when no path is given.
    """
    import ROOT
    x = array(x)
    if path is None:
        x._session._frames = getattr(x._session, "_frames", 0) + 1
        path = _os.path.join(x._session._folder, "frame-%d.root" % x._session._frames)
    x._session.call("to_root", (x, x._session._there(path)), {"tree": tree})
    return ROOT.RDataFrame(tree, str(path))


def from_rdataframe(frame, columns=None, where=None, tree="Events", session=None):
    """
    The columns of a data frame of ROOT as an array, columns muon_pt, muon_eta being the lists of records muon; where is a
    condition for its Filter. A file that Snapshot wrote is taken too.
    """
    s = session or _DEFAULT
    if isinstance(frame, (str, _os.PathLike)):
        return s.call("from_rdataframe", (frame,), {"tree": tree})
    s.ask("names")
    path = _os.path.join(s._folder, "snapshot-%d.root" % id(frame))
    if where is not None:
        frame = frame.Filter(where)
    names = [str(c) for c in (columns if columns is not None else frame.GetColumnNames())]
    frame.Snapshot(tree, path, names)
    try:
        return s.call("materialize", (s.call("from_rdataframe", (s._there(path),), {"tree": tree}),))
    finally:
        try:
            _os.remove(path)
        except OSError:
            pass


for _n in ("torch", "tensorflow", "jax", "cupy", "pandas", "arrow", "polars", "cudf", "rdataframe"):
    setattr(Array, "to_" + _n, globals()["to_" + _n])
del _n


# ===========================================================================
# Kinds of records, from classes
# ===========================================================================

_MEANT = dict([("__%s__" % k, "a %s b" % s) for k, s in _itertools.chain(_SIGNS.items(), _COMPARE.items())], __neg__="-a", __pos__="+a", __invert__="~a", __abs__=None)


class kind(object):
    """
    What records of a name know, written as a class:

        @sf.kind(parent="Momentum4D")
        class Muon:
            @property
            def tight(self):
                return (self.pt > 30) & (abs(self.eta) < 2.1)

            def near(self, other, r=0.4):
                return self.deltaR(other) < r

            def __add__(self, other):                 # what a + b is
                ...

            sum = "self"                              # what is added up in sf.sum: an expression, or a method of self

        mu = Muon(ev.muon)                            # these records are muons from here on
        mu[mu.tight].near(ev.jet)

    Its methods are followed once and compiled where the arrays are: they work on the records of all events together. The kinds
    that are there: ':sheaf kinds', sf.session().run("...") and sf.define("Muon(Momentum4D): tight = pt > 30") for the same in a line.
    """

    def __init__(self, cls=None, parent=None, name=None):
        self._parent, self._name = parent, name
        if cls is not None:
            self._made(cls)

    def __call__(self, x):
        if isinstance(x, type) and not hasattr(self, "text"):
            return self._made(x)
        return (_session_of(x) or _DEFAULT).call("with_name", (x, self._name))

    def _made(self, cls):
        self._name = self._name or cls.__name__
        self.__doc__ = cls.__doc__
        me, said = Symbol("self"), []
        for name, v in vars(cls).items():
            w = _Writing(_DEFAULT)
            if isinstance(v, property):
                said.append("%s = %s" % (name, w.whole(v.fget(me))))
            elif name in _MEANT and callable(v):
                if _MEANT[name] is None:
                    raise TypeError("%s is not one of the operators a kind of record gives a meaning to" % name)
                said.append("%s = %s" % (_MEANT[name], w.whole(v(*[Symbol(p) for p in ("a", "b")[:1 + (" " in _MEANT[name])]]))))
            elif name.startswith("__") or isinstance(v, (staticmethod, classmethod)):
                continue
            elif name in ("sum", "mean", "prod", "min", "max") and not (callable(v) and len(_inspect.signature(v).parameters) > 1):
                said.append("%s: %s" % (name, w.whole(v(me)) if callable(v) else v))
            elif callable(v):
                said.append("%s(%s) = %s" % ((name,) + w.follow(_functools.partial(v, me))))
            else:
                said.append("%s = %s" % (name, w.text(v)))
            if any(not isinstance(k, _Piece) for k in w.kept):
                raise TypeError("%s.%s speaks of an array: what a kind of record knows comes from its own fields and from what it is given" % (self._name, name))
        self.text = "%s%s: %s" % (self._name, "(%s)" % self._parent if self._parent else "", "; ".join(said))
        _DEFAULT.define(self.text)
        return self

    def __repr__(self):
        return "<kind of record %s>" % getattr(self, "text", self._name)


# ===========================================================================
# Arrays made one element at a time
# ===========================================================================

_GROWING = {}


def _growing_class(name, fields, how):
    c = _collections.namedtuple(name, fields, rename=True)
    _GROWING[c] = how
    return c


_GrowingLists = _growing_class("GrowingLists", ("ends", "content"), "lists")
_GrowingText = _growing_class("GrowingText", ("ends", "bytes"), "text")


def builder(type):
    """
    An array to be written a number at a time, in loops of Python or in functions compiled by Numba: columns that grow, in named
    tuples. A list is over when where it ends is written; sf.array(b) is what has been written.

        b = sf.builder("var * {pt: float64, charge: int32}")

        @numba.njit
        def tight(events, b):
            for e in events:
                for m in e.muon:
                    if m.pt > 30:
                        b.content.pt.append(m.pt)
                        b.content.charge.append(m.charge)
                b.ends.append(len(b.content.pt))
    """
    if "numba" in _sys.modules:
        from numba import from_dtype
        from numba.typed import List

        def column(d):
            return List.empty_list(from_dtype(d))
    else:
        def column(d):
            return []
    return _grows(array([], type=type)._fetched(), column)


def _grows(node, column):
    if isinstance(node, _Numbers):
        c = column(node.data.dtype)
        if isinstance(c, list):
            c = _Growing(node.data.dtype)
        return c
    if isinstance(node, _Text):
        return _GrowingText(_grows(_Numbers(_np.zeros(0, _np.int64)), column), _grows(_Numbers(_np.zeros(0, _np.uint8)), column))
    if isinstance(node, _Lists):
        return _GrowingLists(_grows(_Numbers(_np.zeros(0, _np.int64)), column), _grows(node.content, column))
    if isinstance(node, _Fields) and node.called is not None:
        c = _growing_class(node.meta.get("__record__") or "GrowingRecord", tuple(node.called), ("record", list(node.called), node.meta))
        return c(*[_grows(x, column) for x in node.contents])
    raise TypeError("columns grow for numbers, texts, lists and records with names, not for %s" % node.said())


class _Growing(list):
    """A column that grows in Python."""

    def __init__(self, dtype):
        list.__init__(self)
        self.dtype = dtype


def _grown(v):
    how = _GROWING.get(v.__class__)
    if how is None:
        dtype = v.dtype if isinstance(v, _Growing) else _numba_dtype(v)
        return _Numbers(_np.fromiter(v, dtype, len(v)) if dtype.kind not in "mM" else _np.array(list(v), dtype))
    if how == "lists" or how == "text":
        ends = _grown(v[0]).data
        starts = _np.concatenate([_np.zeros(1, _np.int64), ends[:-1]]) if len(ends) else ends
        inner = _grown(v[1])
        return _Lists(starts, ends, inner) if how == "lists" else _Text(starts, ends, inner.data, False)
    c = [_grown(x) for x in v]
    n = min(x.n for x in c) if c else 0
    if any(x.n != n for x in c):
        raise ValueError("the columns of records have grown to different lengths: " + ", ".join("%s: %d" % (k, x.n) for k, x in zip(how[1], c)))
    return _Fields(how[1], c, n, how[2])


def _numba_dtype(v):
    from numba.np.numpy_support import as_dtype
    return as_dtype(v._list_type.item_type)


# ===========================================================================
# Differentiable layers
# ===========================================================================

def layer(function):
    """
    A computation of Sheaf as a layer of PyTorch, TensorFlow or JAX, whichever its arguments are of: lists of different lengths
    in (nested or ragged tensors), and derivatives back through it, worked out where the arrays are.

        pull = sf.layer(lambda pt, w: sf.sum(pt * w, axis=1) / sf.sum(w, axis=1))
        loss = pull(pt, w).square().sum(); loss.backward()
    """
    @_functools.wraps(function)
    def applied(*args):
        roots = {a.__class__.__module__.split(".")[0] for a in args}
        if "torch" in roots:
            return _torch_layer(function, args)
        if "tensorflow" in roots:
            return _tensorflow_layer(function, args)
        if roots & {"jax", "jaxlib"}:
            return _jax_layer(function, args)
        return function(*[array(a) for a in args])
    return applied


def _back_through(function, args, y, g):
    """What a change of the answer is worth in each argument: the derivatives of sum(f(...) * g)."""
    s = y._session if isinstance(y, Array) else args[0]._session
    like = _tree_with(y._fetched(), g) if isinstance(y, Array) else None
    w = _put(s, like) if like is not None else float(_np.asarray(g).reshape(-1)[0])
    d = s.call("grad", (_Pulled(function, w),) + tuple(args))
    d = d if isinstance(d, (tuple, list)) else (d,)
    return [_flat(x) for x in d]


class _Pulled(object):
    """x -> sum(f(x) * w), with the parameters f has."""

    def __init__(self, function, w):
        self.function, self.w = function, w
        self.__signature__ = _inspect.signature(function)

    def __call__(self, *args):
        w = _Writing(_session_of(self.w) or _DEFAULT)
        return Symbol("sum(%s * %s, axis=None)" % (w.text(self.function(*args)), w.text(self.w)), w.kept)


def _flat(x):
    """All the numbers of an array, one after another."""
    if not isinstance(x, Array):
        return _np.asarray([x], dtype=_np.float64)
    n = x._fetched()
    while not isinstance(n, _Numbers):
        n = n.tight()[1]
    return n.data


def _tree_with(node, flat):
    """The same lists with other numbers."""
    if isinstance(node, _Numbers):
        return _Numbers(_np.ascontiguousarray(flat))
    ends, content = node.tight()
    inner = _tree_with(content, flat)
    return _Fixed(node.size, inner, node.n) if isinstance(node, _Fixed) else _Lists(ends[:-1], ends[1:], inner)


def _torch_layer(function, args):
    import torch
    held = {}

    class Applied(torch.autograd.Function):
        @staticmethod
        def forward(ctx, *flat):
            held["args"] = [_put(_DEFAULT, _tree_with(n, f.detach().cpu().numpy())) for n, f in zip(held["trees"], flat)]
            held["y"] = y = function(*held["args"])
            v = _flat(y)
            return torch.from_numpy(_np.array(v)).to(flat[0].device)

        @staticmethod
        def backward(ctx, g):
            d = _back_through(function, held["args"], held["y"], g.detach().cpu().numpy())
            return tuple(torch.from_numpy(_np.array(x, dtype=str(t).replace("torch.", ""))).to(g.device) for x, t in zip(d, held["types"]))
    args = [a if isinstance(a, torch.Tensor) else torch.as_tensor(a) for a in args]
    held["trees"] = [_of_torch(a) for a in args]
    # what is in the lists is what is learned from, their lengths are not
    flat = [(a.values() if a.is_nested else a).reshape(-1) for a in args]
    held["types"] = [f.dtype for f in flat]
    out = Applied.apply(*flat)
    y = held["y"]
    if not isinstance(y, Array):
        return out.reshape(())
    n = y._fetched()
    if _plain(n):
        return out.reshape(n.dense().shape)
    if isinstance(n, _Lists) and _plain(n.content):
        ends, content = n.tight()
        return torch.nested.nested_tensor_from_jagged(out.reshape(content.dense().shape), torch.from_numpy(ends.astype(_np.int64)).to(out.device))
    raise TypeError("a layer gives numbers, or lists of them, not " + y.type)


def _tensorflow_layer(function, args):
    import tensorflow as tf
    args = [a if isinstance(a, tf.RaggedTensor) else tf.convert_to_tensor(a) for a in args]
    trees = [_of_tensorflow(a) for a in args]
    held = {}

    @tf.custom_gradient
    def apply(*flat):
        held["args"] = [_put(_DEFAULT, _tree_with(n, f.numpy().reshape(-1))) for n, f in zip(trees, flat)]
        held["y"] = function(*held["args"])

        def back(g):
            d = _back_through(function, held["args"], held["y"], g.numpy())
            d = [tf.reshape(tf.convert_to_tensor(_np.array(x, dtype=f.dtype.as_numpy_dtype)), f.shape) for x, f in zip(d, flat)]
            return d if len(d) > 1 else d[0]
        return tf.convert_to_tensor(_flat(held["y"])), back
    out = apply(*[a.flat_values if isinstance(a, tf.RaggedTensor) else a for a in args])
    y = held["y"]
    if not isinstance(y, Array):
        return tf.reshape(out, ())
    n = y._fetched()
    if _plain(n):
        return tf.reshape(out, n.dense().shape)
    splits = []
    while not _plain(n):
        ends, n = n.tight()
        splits.append(ends.astype(_np.int64))
    return tf.RaggedTensor.from_nested_row_splits(tf.reshape(out, n.dense().shape), splits, validate=False)


def _jax_layer(function, args):
    import jax
    import jax.numpy as jnp

    def there(*values):
        y = function(*[array(_np.asarray(v)) for v in values])
        return _np.asarray(y.numpy() if isinstance(y, Array) else y)

    shape = jax.eval_shape(lambda *a: a, *args)
    # how large the answer is does not depend on the numbers: that of ones tells
    out = there(*[_np.ones(s.shape, s.dtype) for s in shape])
    out = jax.ShapeDtypeStruct(out.shape, jax.dtypes.canonicalize_dtype(out.dtype))

    @jax.custom_vjp
    def apply(*values):
        return jax.pure_callback(lambda *v: there(*v).astype(out.dtype), out, *values)

    def forward(*values):
        return apply(*values), values

    def back(values, g):
        def work(g, *v):
            a = [array(_np.asarray(x)) for x in v]
            y = function(*a)
            d = _back_through(function, a, y, _np.asarray(g).reshape(-1))
            return tuple(_np.asarray(x, s.dtype).reshape(s.shape) for x, s in zip(d, shape))
        return jax.pure_callback(work, tuple(jax.ShapeDtypeStruct(s.shape, s.dtype) for s in shape), g, *values)
    apply.defvjp(forward, back)
    return apply(*[jnp.asarray(a) for a in args])


# ===========================================================================
# Loops compiled by Numba
# ===========================================================================

@_functools.lru_cache(None)
def _numba():
    """
    What Numba has to know of views and records. To a compiled function a view is the addresses of its buffers, two ends, and a
    type that has all the rest: how they are nested is settled when it is compiled, and a loop over the muons of all events is
    the loop over the columns that one would write by hand. Views refer to memory that Python holds during the call; they do not
    come out of it, numbers and arrays that were made there do.
    """
    from llvmlite import ir
    from numba import from_dtype, types
    from numba.core import cgutils, typing
    from numba.core.imputils import RefType, impl_ret_new_ref, iternext_impl
    from numba.core.typing.templates import AttributeTemplate, infer_getattr, signature
    from numba.cpython import unicode as texts
    from numba.extending import NativeValue, intrinsic, lower_builtin, lower_getattr_generic, models, overload, register_model, unbox

    class TreeType(types.Type):
        def __init__(self, sort, parts, names=(), size=0):
            self.sort, self.parts, self.names, self.size = sort, tuple(parts), tuple(names), size
            types.Type.__init__(self, "%s%s(%s)" % (sort, size or "", ", ".join("%s: %s" % (n, t.name) for n, t in zip(names or [p[0] for p in parts], [p[1] for p in parts]))))

        def part(self, name):
            return dict(self.parts)[name]

        @property
        def content(self):
            return self.part("content")

    class ViewType(types.SimpleIterableType):
        def __init__(self, tree):
            self.tree = tree
            types.SimpleIterableType.__init__(self, "View(%s)" % tree.name, IterType(tree))

    class IterType(types.SimpleIteratorType):
        def __init__(self, tree):
            self.tree = tree
            types.SimpleIteratorType.__init__(self, "Iter(%s)" % tree.name, element_type(tree))

    class RowType(types.Type):
        def __init__(self, tree):
            self.tree = tree
            types.Type.__init__(self, "Row(%s)" % tree.name)

    def element_type(t):
        if t.sort == "numbers":
            return t.part("data").dtype
        if t.sort in ("lists", "fixed"):
            return ViewType(t.content)
        if t.sort == "text":
            return types.unicode_type
        if t.sort == "bytes":
            return ViewType(TreeType("numbers", [("data", t.part("data"))]))
        if t.sort == "maybe":
            e = element_type(t.content)
            return e if isinstance(e, types.Optional) else types.Optional(e)
        if t.sort == "coded":
            return element_type(t.content)
        if t.sort == "tuple":
            return types.Tuple([element_type(p) for _, p in t.parts])
        return RowType(t)

    def tree_type(n):
        def pointer(a):
            return types.CPointer(from_dtype(a.dtype))
        if isinstance(n, _Numbers):
            return TreeType("numbers", [("data", pointer(n.data))])
        if isinstance(n, _Nothing):
            return TreeType("numbers", [("data", types.CPointer(types.float64))])
        if isinstance(n, _Text):
            return TreeType("bytes" if n.raw else "text", [("starts", pointer(n.starts)), ("stops", pointer(n.stops)), ("data", types.CPointer(types.uint8))])
        if isinstance(n, _Lists):
            return TreeType("lists", [("starts", pointer(n.starts)), ("stops", pointer(n.stops)), ("content", tree_type(n.content))])
        if isinstance(n, _Fixed):
            return TreeType("fixed", [("content", tree_type(n.content))], size=n.size)
        if isinstance(n, (_Maybe, _Coded)):
            return TreeType("maybe" if isinstance(n, _Maybe) else "coded", [("index", pointer(n.index)), ("content", tree_type(n.content))])
        if isinstance(n, _Fields):
            return TreeType("tuple" if n.called is None else "record", [("f%d" % i, tree_type(c)) for i, c in enumerate(n.contents)], list(n.places))
        raise TypeError("Numba has one type for each value: elements of several types (%s) are taken apart first" % n.said())

    def addresses(n, out):
        """Where the buffers are, in the order of the type; they are kept by the tree."""
        for k in {_Numbers: ["data"], _Text: ["starts", "stops", "data"], _Lists: ["starts", "stops"], _Maybe: ["index"], _Coded: ["index"]}.get(type(n), []):
            a = getattr(n, k)
            if not a.flags.c_contiguous:
                a = _np.ascontiguousarray(a)
                setattr(n, k, a)
            out.append(a.ctypes.data)
        if isinstance(n, _Nothing):
            out.append(0)
        for c in n.contents if isinstance(n, _Fields) else [n.content] if hasattr(n, "content") else []:
            addresses(c, out)
        return out

    @register_model(TreeType)
    class TreeModel(models.StructModel):
        def __init__(self, dmm, fe):
            models.StructModel.__init__(self, dmm, fe, list(fe.parts))

    @register_model(ViewType)
    class ViewModel(models.StructModel):
        def __init__(self, dmm, fe):
            models.StructModel.__init__(self, dmm, fe, [("tree", fe.tree), ("lo", types.intp), ("hi", types.intp)])

    @register_model(RowType)
    class RowModel(models.StructModel):
        def __init__(self, dmm, fe):
            models.StructModel.__init__(self, dmm, fe, [("tree", fe.tree), ("at", types.intp)])

    @register_model(IterType)
    class IterModel(models.StructModel):
        def __init__(self, dmm, fe):
            models.StructModel.__init__(self, dmm, fe, [("tree", fe.tree), ("hi", types.intp), ("at", types.EphemeralPointer(types.intp))])

    # -- from Python --------------------------------------------------------

    def made(c, t, given):
        s = cgutils.create_struct_proxy(t)(c.context, c.builder)
        for name, p in t.parts:
            if isinstance(p, TreeType):
                setattr(s, name, made(c, p, given))
            else:
                setattr(s, name, c.builder.inttoptr(next(given), c.context.get_value_type(p)))
        return s._getvalue()

    def count(t):
        return sum(count(p) if isinstance(p, TreeType) else 1 for _, p in t.parts)

    def numbers_of(c, obj, n):
        said = c.pyapi.call_method(obj, "_addresses", ())
        failed = cgutils.is_null(c.builder, said)
        slots = [cgutils.alloca_once_value(c.builder, ir.Constant(ir.IntType(64), 0)) for _ in range(n)]
        with c.builder.if_then(c.builder.not_(failed), likely=True):
            for i, s in enumerate(slots):
                c.builder.store(c.pyapi.long_as_longlong(c.pyapi.tuple_getitem(said, i)), s)
            c.pyapi.decref(said)
        return failed, [c.builder.load(s) for s in slots]

    @unbox(ViewType)
    def _(t, obj, c):
        failed, v = numbers_of(c, obj, 2 + count(t.tree))
        s = cgutils.create_struct_proxy(t)(c.context, c.builder)
        s.lo, s.hi, s.tree = v[0], v[1], made(c, t.tree, iter(v[2:]))
        return NativeValue(s._getvalue(), is_error=failed)

    @unbox(RowType)
    def _(t, obj, c):
        failed, v = numbers_of(c, obj, 2 + count(t.tree))
        s = cgutils.create_struct_proxy(t)(c.context, c.builder)
        s.at, s.tree = v[0], made(c, t.tree, iter(v[2:]))
        return NativeValue(s._getvalue(), is_error=failed)

    # -- elements -----------------------------------------------------------

    @intrinsic
    def load(ctx, p, i):
        def code(context, builder, sig, args):
            return context.data_model_manager[sig.return_type].load_from_data_pointer(builder, builder.gep(args[0], [args[1]]))
        return signature(p.dtype, p, types.intp), code

    @intrinsic
    def view(ctx, tree, lo, hi):
        def code(context, builder, sig, args):
            s = cgutils.create_struct_proxy(sig.return_type)(context, builder)
            s.tree, s.lo, s.hi = args
            return s._getvalue()
        return signature(ViewType(tree), tree, types.intp, types.intp), code

    @intrinsic
    def row(ctx, tree, at):
        def code(context, builder, sig, args):
            s = cgutils.create_struct_proxy(sig.return_type)(context, builder)
            s.tree, s.at = args
            return s._getvalue()
        return signature(RowType(tree), tree, types.intp), code

    @intrinsic
    def bytes_tree(ctx, tree):
        to = TreeType("numbers", [("data", tree.part("data"))])

        def code(context, builder, sig, args):
            s = cgutils.create_struct_proxy(to)(context, builder)
            s.data = cgutils.create_struct_proxy(tree)(context, builder, value=args[0]).data
            return s._getvalue()
        return signature(to, tree), code

    def text(p, lo, hi):
        """Characters from the bytes of UTF-8: how wide the widest is comes first."""
        n, top, i = 0, _np.uint32(0), lo
        while i < hi:
            b = _np.uint32(load(p, i))
            if b < 0x80:
                i += 1
            else:
                w = 2 if b < 0xE0 else 3 if b < 0xF0 else 4
                b &= 0x1F if w == 2 else 0x0F if w == 3 else 0x07
                for k in range(1, w):
                    b = _np.uint32(b << 6) | (_np.uint32(load(p, i + k)) & 0x3F)
                i += w
            top = max(top, _np.uint32(b))
            n += 1
        s = texts._empty_string(1 if top < 0x100 else 2 if top < 0x10000 else 4, n, 1 if top < 0x80 else 0)
        n, i = 0, lo
        while i < hi:
            b = _np.uint32(load(p, i))
            if b < 0x80:
                i += 1
            else:
                w = 2 if b < 0xE0 else 3 if b < 0xF0 else 4
                b &= 0x1F if w == 2 else 0x0F if w == 3 else 0x07
                for k in range(1, w):
                    b = _np.uint32(b << 6) | (_np.uint32(load(p, i + k)) & 0x3F)
                i += w
            texts._set_code_point(s, n, _np.uint32(b))
            n += 1
        return s

    from numba.extending import register_jitable
    text = register_jitable(text)

    def element(tree, i):
        raise NotImplementedError

    @overload(element)
    def _(tree, i):
        sort = tree.sort
        if sort == "numbers":
            return lambda tree, i: load(tree.data, i)
        if sort == "lists":
            return lambda tree, i: view(tree.content, load(tree.starts, i), load(tree.stops, i))
        if sort == "fixed":
            size = tree.size
            return lambda tree, i: view(tree.content, i * size, (i + 1) * size)
        if sort == "text":
            return lambda tree, i: text(tree.data, load(tree.starts, i), load(tree.stops, i))
        if sort == "bytes":
            return lambda tree, i: view(bytes_tree(tree), load(tree.starts, i), load(tree.stops, i))
        if sort == "maybe":
            def maybe(tree, i):
                k = load(tree.index, i)
                return None if k < 0 else element(tree.content, k)
            return maybe
        if sort == "coded":
            return lambda tree, i: element(tree.content, load(tree.index, i))
        if sort == "record":
            return lambda tree, i: row(tree, i)
        space = {"element": element}
        exec("def of(tree, i): return (%s,)" % ", ".join("element(tree.f%d, i)" % k for k in range(len(tree.parts))), space)
        return space["of"]

    @infer_getattr
    class TreeParts(AttributeTemplate):
        key = TreeType

        def generic_resolve(self, t, name):
            return dict(t.parts).get(name)

    @lower_getattr_generic(TreeType)
    def _(context, builder, t, value, name):
        return getattr(cgutils.create_struct_proxy(t)(context, builder, value=value), name)

    # -- fields -------------------------------------------------------------

    def field_type(t, name):
        if t.sort in ("record", "tuple"):
            return t.parts[t.names.index(name)][1] if name in t.names else None
        if t.sort in ("numbers", "text", "bytes"):
            return None
        inner = field_type(t.content, name)
        return None if inner is None else TreeType(t.sort, [(k, inner if k == "content" else p) for k, p in t.parts], size=t.size)

    def chosen(context, builder, t, value, name):
        """The columns of a field, under the same lists."""
        s = cgutils.create_struct_proxy(t)(context, builder, value=value)
        if t.sort in ("record", "tuple"):
            return getattr(s, t.parts[t.names.index(name)][0])
        to = cgutils.create_struct_proxy(field_type(t, name))(context, builder)
        for k, p in t.parts:
            setattr(to, k, chosen(context, builder, p, getattr(s, k), name) if k == "content" else getattr(s, k))
        return to._getvalue()

    @infer_getattr
    class ViewFields(AttributeTemplate):
        key = ViewType

        def generic_resolve(self, t, name):
            if name in ("_tree", "_lo", "_hi"):
                return t.tree if name == "_tree" else types.intp
            f = field_type(t.tree, name)
            return None if f is None else ViewType(f)

    @lower_getattr_generic(ViewType)
    def _(context, builder, t, value, name):
        s = cgutils.create_struct_proxy(t)(context, builder, value=value)
        if name in ("_tree", "_lo", "_hi"):
            return getattr(s, name[1:])
        to = cgutils.create_struct_proxy(ViewType(field_type(t.tree, name)))(context, builder)
        to.tree, to.lo, to.hi = chosen(context, builder, t.tree, s.tree, name), s.lo, s.hi
        return to._getvalue()

    @infer_getattr
    class RowFields(AttributeTemplate):
        key = RowType

        def generic_resolve(self, t, name):
            f = field_type(t.tree, name)
            return None if f is None else element_type(f)

    @lower_getattr_generic(RowType)
    def _(context, builder, t, value, name):
        s = cgutils.create_struct_proxy(t)(context, builder, value=value)
        f = field_type(t.tree, name)
        return context.compile_internal(builder, lambda tree, i: element(tree, i), signature(element_type(f), f, types.intp),
                                        (chosen(context, builder, t.tree, s.tree, name), s.at))

    # -- loops --------------------------------------------------------------

    @lower_builtin("getiter", ViewType)
    def _(context, builder, sig, args):
        v = cgutils.create_struct_proxy(sig.args[0])(context, builder, value=args[0])
        it = cgutils.create_struct_proxy(sig.return_type)(context, builder)
        it.tree, it.hi, it.at = v.tree, v.hi, cgutils.alloca_once_value(builder, v.lo)
        return impl_ret_new_ref(context, builder, sig.return_type, it._getvalue())

    @lower_builtin("iternext", IterType)
    @iternext_impl(RefType.NEW)
    def _(context, builder, sig, args, result):
        t = sig.args[0]
        it = cgutils.create_struct_proxy(t)(context, builder, value=args[0])
        i = builder.load(it.at)
        valid = builder.icmp_signed("<", i, it.hi)
        result.set_valid(valid)
        with builder.if_then(valid):
            v = context.compile_internal(builder, lambda tree, i: element(tree, i), signature(t.yield_type, t.tree, types.intp), (it.tree, i))
            result.yield_(v)
            builder.store(builder.add(i, ir.Constant(i.type, 1)), it.at)

    @overload(len)
    def _(v):
        if isinstance(v, ViewType):
            return lambda v: v._hi - v._lo

    @overload(_operator.getitem)
    def _(v, k):
        if isinstance(v, ViewType) and isinstance(k, types.Integer):
            def one(v, k):
                n = v._hi - v._lo
                i = k + n if k < 0 else k
                if i < 0 or i >= n:
                    raise IndexError("no such element in a list")
                return element(v._tree, v._lo + i)
            return one
        if isinstance(v, ViewType) and isinstance(k, types.SliceType) and not k.has_step:
            def some(v, k):
                a, b, _ = k.indices(v._hi - v._lo)
                return view(v._tree, v._lo + a, v._lo + max(a, b))
            return some

    # -- lists of numbers ---------------------------------------------------

    def numbers(v):
        return isinstance(v, ViewType) and v.tree.sort == "numbers"

    def copied(v, dtype=None):
        if numbers(v):
            to = element_type(v.tree) if dtype in (None, types.none) or isinstance(dtype, types.Omitted) else dtype.dtype

            def make(v, dtype=None):
                out = _np.empty(v._hi - v._lo, to)
                for i in range(len(out)):
                    out[i] = load(v._tree.data, v._lo + i)
                return out
            return make
    for f in (_np.asarray, _np.array):
        overload(f)(copied)

    def summed(v):
        if numbers(v):
            d = element_type(v.tree)
            zero = _np.float64(0) if isinstance(d, types.Float) else _np.complex128(0) if isinstance(d, types.Complex) else _np.int64(0)

            def add(v):
                s = zero
                for x in v:
                    s += x
                return s
            return add
    for f in (sum, _np.sum):
        overload(f)(summed)

    @overload(_np.mean)
    def _(v):
        if numbers(v):
            return lambda v: _np.sum(v) / len(v)

    def most(least):
        def f(v):
            if numbers(v):
                def of(v):
                    if len(v) == 0:
                        raise ValueError("an empty list has no largest and no smallest element")
                    s = v[0]
                    for x in v:
                        if (x < s) if least else (x > s):
                            s = x
                    return s
                return of
        return f
    for f, least in ((max, False), (_np.max, False), (min, True), (_np.min, True)):
        overload(f)(most(least))

    class Known(object):
        @staticmethod
        def type_of(v):
            try:
                return RowType(tree_type(v._tree)) if isinstance(v, Row) else ViewType(tree_type(v._tree))
            except TypeError as e:
                # Numba only says that it does not know the type
                import warnings
                warnings.warn(str(e), stacklevel=3)
                raise AttributeError(str(e))
    Known.addresses = staticmethod(addresses)
    return Known


def _addresses_of_view(self):
    return tuple([self._from, self._to] + _numba().addresses(self._tree, []))


def _addresses_of_row(self):
    return tuple([self._at, 0] + _numba().addresses(self._tree, []))


def _as_view(x):
    n = x._fetched()
    return View(n, 0, n.n)


View._addresses = _addresses_of_view
Row._addresses = _addresses_of_row
Array._addresses = lambda self: _as_view(self)._addresses()
Array._numba_type_ = property(lambda self: _numba().type_of(_as_view(self)))
Record._addresses = lambda self: self.local()._addresses()
Record._numba_type_ = property(lambda self: _numba().type_of(self.local()))


# ===========================================================================
# The module itself
# ===========================================================================

def open(source, **options):
    """
    What is in files: ROOT, Parquet, Arrow, Avro, NumPy, CSV, JSON, HepMC, Les Houches, safetensors... A file, several, a folder, a
    pattern, an address; "file.root:tree" says which tree. Only what is used of it is read, later. columns= chooses some, where=
    is a condition on rows, as text: where="met > 30".
    """
    return _DEFAULT.open(source, **options)


def run(text, **names):
    """
    Statements of Sheaf's language and the value of the last one. They know your variables, and what they name stays known:

        sf.run("good = ev.muon[ev.muon.pt > 20]")
        sf.run("sum(good.pt, axis=1) / num(good)")
    """
    return _DEFAULT.run(text, **names)


def needs(what, *arrays, **names):
    """
    The columns of files that a computation stands on, found without reading any: those of an expression by the names of the
    arrays they are in, those of a function of an array as a list.

        sf.needs("sum(ev.muon.pt[ev.met > 20])")                  # {"ev": ["met", "muon.pt"]}
        sf.needs(lambda e: sf.sum(e.muon.pt, axis=1), ev)         # ["muon.pt"]
    """
    return _DEFAULT.needs(what, **names) if isinstance(what, str) else _DEFAULT.call("needs", (what,) + arrays, names)


def define(text):
    """A kind of record from text: sf.define("Jet(Momentum4D): tight = pt > 30; near(o, r=0.4) = deltaR(o) < r"), see also kind."""
    return _DEFAULT.define(text)


def __getattr__(name):
    if name.startswith("__"):
        raise AttributeError(name)
    if name == "str":
        return _Family("str")
    f = _DEFAULT.functions().get(name)
    if f is None:
        import difflib
        near = difflib.get_close_matches(name, _DEFAULT.functions(), 3)
        raise AttributeError("Sheaf has no function %r%s" % (name, ": is it %s?" % " or ".join(near) if near else ""))
    return f


def __dir__():
    return sorted(set(__all__) | {n for n in _DEFAULT.functions() if "." not in n} | {"str"})
