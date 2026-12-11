package com.sphere.core.snn.feynman;

import com.sphere.core.snn.feynman.FeynDiagram.Line;
import com.sphere.core.snn.feynman.FeynDiagram.Style;
import com.sphere.core.snn.feynman.FeynDiagram.Vertex;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;

/**
 * Programs that draw Feynman diagrams, written from them, and the code of a ':snn' graph cell that draws them into the
 * Plots tab when the graph runs.
 * <ul>
 * <li>C++ with ROOT: a macro of ROOT's own primitives (TCurlyLine, TCurlyArc, TArc, TEllipse, TLatex), each line of the
 * diagram one of them that ROOT's canvas lets one move; it runs with {@code root} and compiles with g++;</li>
 * <li>C++ with no library (sphere_feynman.hpp: SVG and PDF), built in the reader's own compiler's standard, from C++11 to
 * C++26;</li>
 * <li>Python with matplotlib (sphere_feynman.py: PDF, PNG, SVG), Python 2.7 to the newest 3.x, any matplotlib or none;</li>
 * <li>Julia with no package (SphereFeynman.jl: SVG and PDF), any Julia 1.x.</li>
 * </ul>
 * No program assumes the versions of the machine it was written on: what it is built or run with is the reader's.
 * The three libraries draw what the studio draws, the same geometry in four languages: a program shows the diagram
 * the studio showed. A program carries its library (it then needs nothing of Sphere) or takes it from Sphere's bridge
 * folder; the label sides the studio chose are written in, the labels in TeX.
 */
public final class FeynCode {

    /** The languages a program can be written in. */
    public enum Language {
        ROOT("C++ · ROOT", "C", "cpp", "a ROOT macro of TCurlyLine, TCurlyArc, TArc and TLatex, which also compiles: PDF and PNG"),
        CPP("C++", "cpp", "cpp", "plain C++ with sphere_feynman.hpp, in the compiler's own standard (C++11 to C++26): SVG and PDF, no library"),
        PYTHON("Python", "py", "python", "sphere_feynman.py: PDF, PNG and SVG with matplotlib, SVG and PDF in plain Python without it"),
        JULIA("Julia", "jl", "julia", "plain Julia with SphereFeynman.jl: SVG and PDF, no package");

        public final String title;
        public final String extension;
        /** The language's name in a ':snn' graph. */
        public final String graph;
        public final String note;

        Language(String title, String extension, String graph, String note) {
            this.title = title;
            this.extension = extension;
            this.graph = graph;
            this.note = note;
        }

        public static Language of(String s) {
            final String k = s == null ? "" : s.trim().toLowerCase(Locale.ROOT);
            return switch (k) {
                case "root", "c", "macro", "cpp-root", "root-cpp" -> ROOT;
                case "cpp", "c++", "cxx", "cc" -> CPP;
                case "python", "py", "python2", "python3" -> PYTHON;
                case "julia", "jl" -> JULIA;
                default -> {
                    // c++11, c++17, c++20, gnu++23 ...: the standard is the reader's compiler's, so any of them means C++
                    if (k.matches("(c|gnu)\\+\\+\\s*\\d[0-9a-z]")) {
                        yield CPP;
                    }
                    throw new IllegalArgumentException("no such language: " + s + " (root, cpp, python, julia)");
                }
            };
        }
    }

    /**
     * How a program is written: its name (its files', and its macro's for ROOT), whether it carries its library or
     * takes it from Sphere's bridge folder, and whether the momenta are drawn.
     */
    public record Options(String name, boolean embed, boolean momenta) {
        public Options {
            name = identifier(name);
        }

        public static Options of(String name) {
            return new Options(name, true, false);
        }
    }

    /**
     * The code of a graph cell: language -> section (global, end) -> text; its library lines (includes, imports,
     * using); the neurons it needs; its title.
     */
    public record Cell(String title, Map<String, Map<String, String>> code, Map<String, List<String>> libraries, List<String> neurons) {
    }

    static final String LIB_CPP = "sphere_feynman.hpp";
    static final String LIB_PYTHON = "sphere_feynman.py";
    static final String LIB_JULIA = "SphereFeynman.jl";

    private FeynCode() {
    }

    // ------------------------------------------------------------------------------------------------------------------
    // What the libraries take: the diagram with its label sides settled and its texts in TeX
    // ------------------------------------------------------------------------------------------------------------------

    private record V(String id, double x, double y, String marker, String label) {
        int fields() {
            return !label.isEmpty() ? 5 : !"none".equals(marker) ? 4 : 3;
        }
    }

    private record L(Line line, String from, String to, String style, int arrow, double bend, String label, int side, String mom,
                     int momdir, double angle, int color) {
        /** How many fields are written: up to the last that differs from its default, five at least. */
        int fields() {
            if (color != 0) {
                return 11;
            }
            if (Math.abs(angle - 90) > 1e-9) {
                return 10;
            }
            if (!mom.isEmpty()) {
                return momdir != 1 ? 9 : 8;
            }
            if (side != 1) {
                return 7;
            }
            return label.isEmpty() ? 5 : 6;
        }
    }

    private record D(FeynDiagram source, FeynGeometry geo, String title, List<V> vertices, List<L> lines) {
    }

    private static D resolve(FeynDiagram d, boolean momenta) {
        final FeynGeometry geo = FeynGeometry.of(d, FeynGeometry.Options.DEFAULT.withMomenta(momenta));
        final List<V> vs = new ArrayList<>();
        for (Vertex v : d.vertices) {
            vs.add(new V(v.id, v.x, v.y, v.marker == null || v.marker.isBlank() ? "none" : v.marker, tex(v.label)));
        }
        final List<L> ls = new ArrayList<>();
        for (Line l : d.lines) {
            if (d.vertex(l.from) == null || d.vertex(l.to) == null) {
                continue;
            }
            final int side = geo.sides.getOrDefault(l.id, l.labelSide < 0 ? -1 : 1);
            ls.add(new L(l, l.from, l.to, l.style.key, Integer.signum(l.arrow), l.bend, tex(l.label), side < 0 ? -1 : 1, tex(l.momentum),
                l.momentumDir < 0 ? -1 : 1, l.loop() ? l.loopAngle : 90, l.color & 0xFFFFFF));
        }
        final String title = d.title == null || d.title.isBlank() ? (d.process.isBlank() ? "Feynman diagram" : d.process) : d.title;
        return new D(d, geo, title, vs, ls);
    }

    private static List<D> resolve(List<FeynDiagram> ds, boolean momenta) {
        if (ds.isEmpty()) {
            throw new IllegalArgumentException("no diagram to write");
        }
        final List<D> out = new ArrayList<>();
        for (FeynDiagram d : ds) {
            out.add(resolve(d, momenta));
        }
        return out;
    }

    private static String tex(String markup) {
        return markup == null || FeynMarkup.blank(markup) ? "" : FeynMarkup.toTex(markup);
    }

    /** What a program draws, said in words: the process when the diagrams share one. */
    static String heading(List<FeynDiagram> ds) {
        final String process = ds.get(0).process == null ? "" : ds.get(0).process.trim();
        if (!process.isEmpty() && ds.stream().allMatch(d -> process.equals(d.process == null ? "" : d.process.trim()))) {
            return (ds.size() == 1 ? "the Feynman diagram of " : "the " + ds.size() + " Feynman diagrams of ") + process;
        }
        if (ds.size() == 1) {
            final String t = ds.get(0).title == null ? "" : FeynMarkup.toPlain(ds.get(0).title);
            return t.isBlank() ? "a Feynman diagram" : "the Feynman diagram \"" + t + "\"";
        }
        return ds.size() + " Feynman diagrams";
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Programs
    // ------------------------------------------------------------------------------------------------------------------

    /** A whole program drawing the diagrams. */
    public static String program(Language lang, List<FeynDiagram> diagrams, Options o) {
        final List<D> ds = resolve(diagrams, o.momenta());
        final String what = heading(diagrams);
        return switch (lang) {
            case ROOT -> rootProgram(ds, o, what);
            case CPP -> cppProgram(ds, o, what);
            case PYTHON -> pythonProgram(ds, o, what);
            case JULIA -> juliaProgram(ds, o, what);
        };
    }

    /** The file a program is best saved to. */
    public static String fileName(Language lang, Options o) {
        return o.name() + "." + lang.extension;
    }

    // ------------------------------------------------------------------------------------------------------------------
    // The block of diagrams in a program: what the studio writes, and reads back
    // ------------------------------------------------------------------------------------------------------------------

    /** The words opening the first and the last line of a block, after the language's comment. */
    public static final String MARK = "==== Feynman diagrams \"";
    public static final String MARK_END = "==== end of the Feynman diagrams \"";

    /** The comment of a language: # in Python and Julia, // in C++. */
    public static String comment(Language lang) {
        return lang == Language.PYTHON || lang == Language.JULIA ? "#" : "//";
    }

    /** The first line of a block: its name, and who keeps it. */
    public static String blockStart(Language lang, String name) {
        return comment(lang) + " " + MARK + name + "\" -- kept by Sphere Feynman Studio (:feynman); "
            + (lang == Language.ROOT ? "change them there, the macro follows" : "change them there or here, each follows the other")
            + " ====\n";
    }

    public static String blockEnd(Language lang, String name) {
        return comment(lang) + " " + MARK_END + name + "\" ====\n";
    }

    /**
     * The block of a program holding the diagrams, named (a function in C++, a variable in Python and Julia, the
     * macro's drawing in ROOT): what the studio writes again when they change. 'hint' adds the line saying how to draw
     * them, for a block put into a program of one's own.
     */
    public static String block(Language lang, List<FeynDiagram> diagrams, String name, boolean momenta, boolean hint) {
        final List<D> ds = resolve(diagrams, momenta);
        final String n = identifier(name);
        return switch (lang) {
            case CPP -> cppBlock(ds, n, hint);
            case PYTHON -> pythonBlock(ds, n, hint);
            case JULIA -> juliaBlock(ds, n, hint);
            case ROOT -> rootBlock(ds, n, momenta);
        };
    }

    /**
     * A block found in a program's text: its name, the comment it is written with, and where it lies -- from the start
     * of its first line to the end of its last (the line break included).
     */
    public record Block(String name, String comment, int start, int end) {
        public String text(String source) {
            return source.substring(start, end);
        }
    }

    /** The blocks of diagrams of a program, in their order; a block whose last line is missing is not one. */
    public static List<Block> blocks(String source) {
        final List<Block> out = new ArrayList<>();
        if (source == null) {
            return out;
        }
        int at = 0;
        while (at < source.length()) {
            final int eol = lineEnd(source, at);
            final String line = source.substring(at, eol).strip();
            int next = eol < source.length() ? eol + 1 : source.length();
            for (String c : new String[]{"//", "#"}) {
                if (line.startsWith(c) && line.substring(c.length()).strip().startsWith(MARK)) {
                    final String rest = line.substring(c.length()).strip().substring(MARK.length());
                    final int q = rest.indexOf('"');
                    if (q > 0) {
                        final String name = rest.substring(0, q);
                        final int end = blockEndAt(source, eol, c, name);
                        if (end > 0) {
                            out.add(new Block(name, c, at, end));
                            next = end;
                        }
                    }
                    break;
                }
            }
            at = next;
        }
        return out;
    }

    /** The block of that name in a program (null: none). */
    public static Block block(String source, String name) {
        for (Block b : blocks(source)) {
            if (b.name().equals(name)) {
                return b;
            }
        }
        return null;
    }

    /** The block around a place of a program, else the program's only block (null: neither). */
    public static Block blockAt(String source, int offset) {
        final List<Block> all = blocks(source);
        for (Block b : all) {
            if (offset >= b.start() && offset <= b.end()) {
                return b;
            }
        }
        return all.size() == 1 ? all.get(0) : null;
    }

    /** The source with a block put in the place of another (the text around it as it was). */
    public static String replace(String source, Block b, String block) {
        return source.substring(0, b.start()) + block + source.substring(b.end());
    }

    private static int lineEnd(String s, int from) {
        final int n = s.indexOf('\n', from);
        return n < 0 ? s.length() : n;
    }

    /** The end of the block's last line (after its line break), searched from 'from'; -1 when it is not there. */
    private static int blockEndAt(String s, int from, String c, String name) {
        int at = from < s.length() ? from + 1 : s.length();
        while (at < s.length()) {
            final int eol = lineEnd(s, at);
            final String line = s.substring(at, eol).strip();
            if (line.startsWith(c) && line.substring(c.length()).strip().startsWith(MARK_END + name + "\"")) {
                return eol < s.length() ? eol + 1 : s.length();
            }
            if (line.startsWith(c) && line.substring(c.length()).strip().startsWith(MARK)) {
                return -1;               // another block begins before this one ends
            }
            at = eol + 1;
        }
        return -1;
    }

    private static String stamp() {
        return "Written by Sphere Feynman Studio (:snn -> Feynman) on " + LocalDate.now() + ".";
    }

    // --- Python ---------------------------------------------------------------------------------------------------------

    private static String pythonProgram(List<D> ds, Options o, String what) {
        final StringBuilder b = new StringBuilder();
        final String n = o.name();
        b.append("#!/usr/bin/env python3\n");
        b.append("# -*- coding: utf-8 -*-\n");
        b.append("# ").append(n).append(".py -- ").append(what).append(", drawn with matplotlib (or, without it, as SVG and PDF in\n");
        b.append("# plain Python).\n");
        b.append("# ").append(stamp()).append('\n');
        b.append("#   python3 ").append(n).append(".py [base]      writes base.pdf, base.svg (and base.png with matplotlib); for\n");
        b.append("#                                  several diagrams base_1.pdf, .svg, ... and base.pdf, a page each\n");
        b.append("#   (python3, python or py: any Python from 2.7 to the newest 3.x, with any matplotlib or none)\n");
        b.append("# A diagram: its vertices {id: (x, y, marker, label)} and its lines (from, to, style, arrow, bend, label, side,\n");
        b.append("# momentum, momentum direction, loop angle, color), one unit being 1.6 cm, y upwards; labels in TeX.\n");
        b.append("from __future__ import absolute_import, division, print_function, unicode_literals\n\n");
        b.append("import sys\n\n");
        if (o.embed()) {
            b.append(banner("#", LIB_PYTHON + ", carried here: this program needs nothing else (matplotlib when there)"));
            b.append(pythonLibraryBody()).append('\n');
            b.append(banner("#", "end of " + LIB_PYTHON));
        } else {
            b.append("# sphere_feynman.py lies in Sphere's bridge folder (config/bridge/lib), which Sphere puts on PYTHONPATH\n");
            b.append("from sphere_feynman import feyn_diagram, feyn_save, feyn_save_all\n");
        }
        b.append("\n\n").append(pythonBlock(ds, "DIAGRAMS", false)).append("\n\n");
        b.append("def main(base=").append(py(n)).append("):\n");
        final String mom = o.momenta() ? ", momenta=True" : "";
        b.append("    if len(DIAGRAMS) == 1:\n");
        b.append("        print(\"written:\", \", \".join(feyn_save(DIAGRAMS[0], base").append(mom).append(")))\n");
        b.append("        return\n");
        b.append("    for k, d in enumerate(DIAGRAMS, 1):\n");
        b.append("        print(\"written:\", \", \".join(feyn_save(d, \"%s_%d\" % (base, k)").append(mom).append(")))\n");
        b.append("    print(\"written:\", feyn_save_all(DIAGRAMS, base + \".pdf\"").append(mom).append("))\n");
        b.append("\n\nif __name__ == \"__main__\":\n    main(*sys.argv[1:2])\n");
        return b.toString();
    }

    /** The diagrams as Python data, between the markers the studio finds them by. */
    private static String pythonBlock(List<D> ds, String name, boolean hint) {
        final StringBuilder b = new StringBuilder(blockStart(Language.PYTHON, name));
        if (hint) {
            b.append("# feyn_save_all(").append(name).append(", \"").append(fileName(name)).append(".pdf\") draws them, a page each;")
                .append(" feyn_save(").append(name).append("[0], \"").append(fileName(name)).append("\") the first as PDF, PNG, SVG\n");
        }
        b.append(name).append(" = [\n");
        for (D d : ds) {
            b.append(pyDiagram(d, "    ")).append(",\n");
        }
        b.append("]\n");
        return b.append(blockEnd(Language.PYTHON, name)).toString();
    }

    private static String pyDiagram(D d, String in) {
        final StringBuilder b = new StringBuilder();
        b.append(in).append("feyn_diagram(").append(py(d.title())).append(", {\n");
        for (V v : d.vertices()) {
            b.append(in).append("    ").append(py(v.id())).append(": (").append(String.join(", ", vertexValues(v, FeynCode::py).subList(1, v.fields())))
                .append("),\n");
        }
        b.append(in).append("}, [\n");
        for (L l : d.lines()) {
            b.append(in).append("    (").append(String.join(", ", lineValues(l, FeynCode::py, "0x%06x"))).append("),\n");
        }
        b.append(in).append("])");
        return b.toString();
    }

    // --- Julia ----------------------------------------------------------------------------------------------------------

    private static String juliaProgram(List<D> ds, Options o, String what) {
        final StringBuilder b = new StringBuilder();
        final String n = o.name();
        b.append("# ").append(n).append(".jl -- ").append(what).append(", drawn as SVG and PDF in plain Julia (no package).\n");
        b.append("# ").append(stamp()).append('\n');
        b.append("#   julia ").append(n).append(".jl [base]      writes base.svg and base.pdf; for several diagrams base_1.svg,\n");
        b.append("#                              base_1.pdf, ... and base.pdf, a page each\n");
        b.append("# A diagram: its vertices (id, x, y, marker, label) and its lines (from, to, style, arrow, bend, label, side,\n");
        b.append("# momentum, momentum direction, loop angle, color), one unit being 1.6 cm, y upwards; labels in TeX.\n\n");
        if (o.embed()) {
            b.append(banner("#", LIB_JULIA + ", carried here: this program needs Julia (any 1.x) and nothing else"));
            b.append(library(LIB_JULIA).strip()).append('\n');
            b.append(banner("#", "end of " + LIB_JULIA));
        } else {
            b.append("# SphereFeynman.jl lies in Sphere's bridge folder (config/bridge/lib), named by SPHERE_BRIDGE_LIB where Sphere runs programs\n");
            b.append("include(joinpath(get(ENV, \"SPHERE_BRIDGE_LIB\", @__DIR__), \"SphereFeynman.jl\"))\n");
        }
        b.append('\n').append(juliaBlock(ds, "diagrams", false)).append('\n');
        final String mom = o.momenta() ? "; momenta = true" : "";
        b.append("function main(base = ").append(jl(n)).append(")\n");
        b.append("    if length(diagrams) == 1\n");
        b.append("        println(\"written: \", join(feyn_save(diagrams[1], base").append(mom).append("), \", \"))\n");
        b.append("        return\n");
        b.append("    end\n");
        b.append("    for (k, d) in enumerate(diagrams)\n");
        b.append("        println(\"written: \", join(feyn_save(d, string(base, \"_\", k)").append(mom).append("), \", \"))\n");
        b.append("    end\n");
        b.append("    println(\"written: \", feyn_save_all(diagrams, string(base, \".pdf\")").append(mom).append("))\n");
        b.append("end\n\nmain(isempty(ARGS) ? ").append(jl(n)).append(" : ARGS[1])\n");
        return b.toString();
    }

    /** The diagrams as Julia data, between the markers the studio finds them by. */
    private static String juliaBlock(List<D> ds, String name, boolean hint) {
        final StringBuilder b = new StringBuilder(blockStart(Language.JULIA, name));
        if (hint) {
            b.append("# feyn_save_all(").append(name).append(", \"").append(fileName(name)).append(".pdf\") draws them, a page each;")
                .append(" feyn_save(").append(name).append("[1], \"").append(fileName(name)).append("\") the first as SVG and PDF\n");
        }
        b.append(name).append(" = [\n");
        for (D d : ds) {
            b.append(jlDiagram(d, "    ")).append(",\n");
        }
        b.append("]\n");
        return b.append(blockEnd(Language.JULIA, name)).toString();
    }

    private static String jlDiagram(D d, String in) {
        final StringBuilder b = new StringBuilder();
        b.append(in).append("feyn_diagram(").append(jl(d.title())).append(", [\n");
        for (V v : d.vertices()) {
            b.append(in).append("    (").append(String.join(", ", vertexValues(v, FeynCode::jl).subList(0, v.fields()))).append("),\n");
        }
        b.append(in).append("], [\n");
        for (L l : d.lines()) {
            b.append(in).append("    (").append(String.join(", ", lineValues(l, FeynCode::jl, "0x%06x"))).append("),\n");
        }
        b.append(in).append("])");
        return b.toString();
    }

    // --- C++ ------------------------------------------------------------------------------------------------------------

    private static String cppProgram(List<D> ds, Options o, String what) {
        final StringBuilder b = new StringBuilder();
        final String n = o.name();
        b.append("// ").append(n).append(".cpp -- ").append(what).append(", drawn as SVG and PDF in plain C++ (no library).\n");
        b.append("// ").append(stamp()).append('\n');
        b.append("//   g++ -O2 ").append(n).append(".cpp -o ").append(n).append(" && ./").append(n).append(" [base]\n");
        b.append("//   (or clang++, icpx ...: any compiler of C++11 or newer, each in its own default standard -- one older than\n");
        b.append("//   GCC 6 or Clang 6, whose default is still C++98, is given -std=c++11)\n");
        b.append("//   writes base.svg and base.pdf; for several diagrams base_1.svg, base_1.pdf, ... and base.pdf, a page each\n");
        b.append("// A diagram: its vertices {id, x, y, marker, label} and its lines {from, to, style, arrow, bend, label, side,\n");
        b.append("// momentum, momentum direction, loop angle, color}, one unit being 1.6 cm, y upwards; labels in TeX.\n");
        if (o.embed()) {
            b.append(banner("//", LIB_CPP + ", carried here: this program needs a C++ compiler (C++11 or newer) and nothing else"));
            b.append(library(LIB_CPP).strip()).append('\n');
            b.append(banner("//", "end of " + LIB_CPP));
        } else {
            b.append("// sphere_feynman.hpp lies in Sphere's bridge folder (config/bridge/lib): compile with -I on it\n");
            b.append("#include \"sphere_feynman.hpp\"\n");
        }
        b.append("#include <cstdio>\n#include <string>\n#include <vector>\n\n");
        b.append(cppBlock(ds, "diagrams", false)).append('\n');
        final String mom = o.momenta() ? ", {\"svg\", \"pdf\"}, true" : "";
        b.append("int main(int argc, char **argv) {\n");
        b.append("   const std::string base = argc > 1 ? argv[1] : ").append(cpp(n)).append(";\n");
        b.append("   const std::vector<sphere_feynman::Diagram> ds = diagrams();\n");
        b.append("   if (ds.size() == 1) {\n");
        b.append("      for (const std::string &f : sphere_feynman::save(ds[0], base").append(mom).append(")) std::printf(\"written: %s\\n\", f.c_str());\n");
        b.append("      return 0;\n");
        b.append("   }\n");
        b.append("   for (std::size_t k = 0; k < ds.size(); ++k)\n");
        b.append("      for (const std::string &f : sphere_feynman::save(ds[k], base + \"_\" + std::to_string(k + 1)").append(mom)
            .append(")) std::printf(\"written: %s\\n\", f.c_str());\n");
        b.append("   std::printf(\"written: %s\\n\", sphere_feynman::save_all(ds, base + \".pdf\"").append(o.momenta() ? ", true" : "")
            .append(").c_str());\n");
        b.append("   return 0;\n}\n");
        return b.toString();
    }

    /** The diagrams as C++ data (a function giving them), between the markers the studio finds them by. */
    private static String cppBlock(List<D> ds, String name, boolean hint) {
        final StringBuilder b = new StringBuilder(blockStart(Language.CPP, name));
        if (hint) {
            b.append("// sphere_feynman::save_all(").append(name).append("(), \"").append(fileName(name)).append(".pdf\") draws them, a page each;")
                .append(" sphere_feynman::save(").append(name).append("()[0], \"").append(fileName(name)).append("\") the first as SVG and PDF\n");
        }
        b.append(hint ? "inline " : "").append("std::vector<sphere_feynman::Diagram> ").append(name).append("() {\n");
        b.append(cppDiagrams(ds, "   "));
        b.append("}\n");
        return b.append(blockEnd(Language.CPP, name)).toString();
    }

    private static String cppDiagrams(List<D> ds, String in) {
        final StringBuilder b = new StringBuilder();
        b.append(in).append("return {\n");
        for (D d : ds) {
            b.append(in).append("   {").append(cpp(d.title())).append(",\n");
            b.append(in).append("    {");
            final List<String> vs = new ArrayList<>();
            for (V v : d.vertices()) {
                vs.add("{" + String.join(", ", vertexValues(v, FeynCode::cpp).subList(0, v.fields())) + "}");
            }
            b.append(wrap(vs, in + "     ", 100)).append("},\n");
            b.append(in).append("    {");
            final List<String> ls = new ArrayList<>();
            for (L l : d.lines()) {
                ls.add("{" + String.join(", ", lineValues(l, FeynCode::cpp, "0x%06X")) + "}");
            }
            b.append(String.join(",\n" + in + "     ", ls)).append("}},\n");
        }
        b.append(in).append("};\n");
        return b.toString();
    }

    // --- ROOT -----------------------------------------------------------------------------------------------------------

    /** ROOT's drawing of a diagram: the helpers every macro of the studio shares, guarded so that two cells hold them once. */
    static final String ROOT_HELPERS = """
        #ifndef SPHERE_FEYN_ROOT
        #define SPHERE_FEYN_ROOT
        // Feynman diagrams of ROOT's own primitives (Sphere Feynman Studio), in nothing newer than C++98, so that any ROOT
        // runs them: ROOT 6 (Cling) in its own standard, C++11 to C++20 and later, ROOT 5 (CINT) too. A canvas is given the
        // diagram's range with one scale on both axes, so that arcs, circles and curls keep their shape. ROOT measures a curly line's wavelength and
        // amplitude in fractions of the canvas's larger side, a text's size in fractions of its smaller side.
        namespace sphere_feyn_root {

        const double kPixelsPerUnit = 150;      // one unit of the studio is 1.6 cm

        inline double &Larger() { static double v = 1; return v; }
        inline double &Smaller() { static double v = 1; return v; }
        inline int Pixels(double units) { const int p = (int)std::floor(units * kPixelsPerUnit + 0.5); return p < 1 ? 1 : p; }
        inline int Color(int rgb) { return rgb == 0 ? (int)kBlack : (int)TColor::GetColor((rgb >> 16) & 255, (rgb >> 8) & 255, rgb & 255); }
        // A number written out (std::to_string is C++11: a macro runs in whatever standard its ROOT was built with).
        inline std::string Number(int k) { std::ostringstream s; s << k; return s.str(); }

        // A white canvas showing x0..x1, y0..y1 at one scale.
        inline TCanvas *Canvas(const char *name, const char *title, double x0, double y0, double x1, double y1) {
           const int w = Pixels(x1 - x0), h = Pixels(y1 - y0);
           TCanvas *c = new TCanvas(name, title, w, h);
           c->SetCanvasSize(w, h);
           c->SetFillColor(kWhite);
           c->SetBorderMode(0);
           c->Range(x0, y0, x1, y1);
           Larger() = std::max(x1 - x0, y1 - y0);
           Smaller() = std::min(x1 - x0, y1 - y0);
           return c;
        }

        // A straight line: style 1 solid (fermion), 2 dashed (scalar), 3 dotted (ghost).
        inline void Line(double x1, double y1, double x2, double y2, int style, int rgb, double width = 0.024) {
           TLine *l = new TLine(x1, y1, x2, y2);
           l->SetLineStyle(style);
           l->SetLineWidth(Pixels(width));
           l->SetLineColor(Color(rgb));
           l->Draw();
        }

        // An arc of the circle of centre (x, y) and radius r, from phi1 to phi2 degrees counterclockwise.
        inline void Arc(double x, double y, double r, double phi1, double phi2, int style, int rgb, double width = 0.024) {
           TArc *a = new TArc(x, y, r, phi1, phi2);
           a->SetNoEdges(kTRUE);
           a->SetFillStyle(0);
           a->SetLineStyle(style);
           a->SetLineWidth(Pixels(width));
           a->SetLineColor(Color(rgb));
           a->Draw("only");
        }

        // A photon, W or Z (wavy) or a gluon (curly), straight or along an arc.
        inline void Curly(double x1, double y1, double x2, double y2, bool wavy, int rgb) {
           TCurlyLine *c = wavy ? new TCurlyLine(x1, y1, x2, y2, 0.26 / Larger(), 0.075 / Larger())
                                : new TCurlyLine(x1, y1, x2, y2, 0.165 / Larger(), 0.07 / Larger());
           if (wavy) c->SetWavy();
           c->SetLineWidth(Pixels(0.024));
           c->SetLineColor(Color(rgb));
           c->Draw();
        }
        inline void CurlyArc(double x, double y, double r, double phi1, double phi2, bool wavy, int rgb) {
           TCurlyArc *c = wavy ? new TCurlyArc(x, y, r, phi1, phi2, 0.26 / Larger(), 0.075 / Larger())
                               : new TCurlyArc(x, y, r, phi1, phi2, 0.165 / Larger(), 0.07 / Larger());
           if (wavy) c->SetWavy();
           c->SetLineWidth(Pixels(0.024));
           c->SetLineColor(Color(rgb));
           c->Draw();
        }

        // An arrowhead, its tip at (x, y), pointing along (tx, ty): its length and half width in units.
        inline void Head(double x, double y, double tx, double ty, double length, double half, int rgb) {
           const double bx = x - tx * length, by = y - ty * length, inner = length * 0.22;
           double xs[5] = {x, bx - ty * half, bx + tx * inner, bx + ty * half, x};
           double ys[5] = {y, by + tx * half, by + ty * inner, by - tx * half, y};
           TPolyLine *p = new TPolyLine(5, xs, ys);
           p->SetFillColor(Color(rgb));
           p->SetLineColor(Color(rgb));
           p->Draw("f");
        }

        // The marks of vertices: a disc filled (style 1001) or hatched (3004), outlined in black.
        inline void Disc(double x, double y, double r, int fill, int style = 1001) {
           TEllipse *e = new TEllipse(x, y, r);
           e->SetFillColor(fill);
           e->SetFillStyle(style);
           e->SetLineColor(kBlack);
           e->SetLineWidth(Pixels(0.024));
           e->Draw();
        }
        inline void Dot(double x, double y) { Disc(x, y, 0.055, kBlack); }
        inline void Empty(double x, double y) { Disc(x, y, 0.075, kWhite); }
        inline void Square(double x, double y) {
           TBox *b = new TBox(x - 0.07, y - 0.07, x + 0.07, y + 0.07);
           b->SetFillColor(kBlack);
           b->Draw();
        }
        inline void Cross(double x, double y) {
           const double k = 0.13 / std::sqrt(2.0);
           Disc(x, y, 0.13, kWhite);
           Line(x - k, y - k, x + k, y + k, 1, 0);
           Line(x - k, y + k, x + k, y - k, 1, 0);
        }
        inline void Blob(double x, double y) {
           Disc(x, y, 0.3, Color(0xD9D9D9));
           Disc(x, y, 0.3, Color(0x555555), 3004);
        }

        // A label (TLatex, Times) centred on (x, y), its size in units.
        inline void Label(double x, double y, const char *latex, double size, int rgb) {
           TLatex *t = new TLatex(x, y, latex);
           t->SetTextFont(132);
           t->SetTextAlign(22);
           t->SetTextSize(size / Smaller());
           t->SetTextColor(Color(rgb));
           t->Draw();
        }

        }  // namespace sphere_feyn_root
        #endif
        """;

    /** The headers ROOT's drawing includes. */
    static final List<String> ROOT_INCLUDES = List.of("TArc.h", "TBox.h", "TCanvas.h", "TColor.h", "TCurlyArc.h", "TCurlyLine.h",
        "TEllipse.h", "TLatex.h", "TLine.h", "TPolyLine.h", "TROOT.h");

    private static String rootProgram(List<D> ds, Options o, String what) {
        final StringBuilder b = new StringBuilder();
        final String n = o.name();
        b.append("// ").append(n).append(".C -- ").append(what).append(", drawn with ROOT's own primitives\n");
        b.append("// (TCurlyLine, TCurlyArc, TArc, TEllipse, TLatex): each line of a diagram is an object ROOT's canvas lets one move.\n");
        b.append("// ").append(stamp()).append(" One unit of the studio is 1.6 cm.\n");
        b.append("//   root -l -b -q ").append(n).append(".C                      or  root -l -b -q '").append(n).append(".C(\"base\")'\n");
        b.append("//   g++ -O2 ").append(n).append(".C $(root-config --cflags --libs) -o ").append(n).append(" && ./").append(n).append(" [base]\n");
        b.append(ds.size() == 1 ? "// It writes base.pdf and base.png.\n" : "// It writes base.pdf, a page each, and base_1.png, base_2.png, ...\n");
        for (String h : ROOT_INCLUDES) {
            b.append("#include <").append(h).append(">\n");
        }
        b.append("#include <algorithm>\n#include <cmath>\n#include <sstream>\n#include <string>\n\n");
        b.append(ROOT_HELPERS).append('\n');
        b.append(rootBlock(ds, n, o.momenta())).append('\n');
        b.append("#if !defined(__CLING__) && !defined(__CINT__) && !defined(__ACLIC__)\n")
            .append("int main(int argc, char **argv) {\n   gROOT->SetBatch(kTRUE);\n   ").append(n)
            .append("(argc > 1 ? argv[1] : ").append(cpp(n)).append(");\n   return 0;\n}\n#endif\n");
        return b.toString();
    }

    /**
     * The diagrams drawn by ROOT, a function each, and the macro's function drawing them all, between the markers the
     * studio finds them by: ROOT's drawing is not read back, the studio writes it.
     */
    private static String rootBlock(List<D> ds, String n, boolean momenta) {
        final StringBuilder b = new StringBuilder(blockStart(Language.ROOT, n));
        final List<String> fns = new ArrayList<>();
        for (int k = 0; k < ds.size(); k++) {
            final String fn = n + "_" + (k + 1);
            fns.add(fn);
            b.append(rootDiagram(ds.get(k), fn, momenta)).append('\n');
        }
        b.append("// Draws each diagram on its canvas and writes the files.\n");
        b.append("void ").append(n).append("(const char *base = ").append(cpp(fileName(n))).append(") {\n");
        b.append(rootWrite(ds, fns, "std::string(base)", false));
        b.append("}\n");
        return b.append(blockEnd(Language.ROOT, n)).toString();
    }

    /** The code that draws each canvas and writes it: a PNG each, and one PDF with a page each. */
    private static String rootWrite(List<D> ds, List<String> fns, String base, boolean cell) {
        final StringBuilder b = new StringBuilder();
        final String in = "   ";
        b.append(in).append("TCanvas *(*draw[])() = {").append(String.join(", ", fns)).append("};\n");
        b.append(in).append("const char *titles[] = {");
        final List<String> ts = new ArrayList<>();
        for (D d : ds) {
            ts.add(cpp(ascii(d.title())));
        }
        b.append(String.join(", ", ts)).append("};\n");
        b.append(in).append("const int n = ").append(ds.size()).append(";\n");
        b.append(in).append("for (int k = 0; k < n; ++k) {\n");
        b.append(in).append("   TCanvas *c = draw[k]();\n");
        final String png = cell ? "sphere_plot(" + base + " + \"_\" + sphere_feyn_root::Number(k + 1) + \".png\")"
            : "(n == 1 ? " + base + " + \".png\" : " + base + " + \"_\" + sphere_feyn_root::Number(k + 1) + \".png\")";
        final String pdf = cell ? "sphere_plot(" + base + " + \".pdf\")" : base + " + \".pdf\"";
        b.append(in).append("   c->SaveAs(").append(png).append(".c_str());\n");
        b.append(in).append("   const std::string pdf = ").append(pdf).append(" + (n == 1 ? \"\" : k == 0 ? \"(\" : k == n - 1 ? \")\" : \"\");\n");
        b.append(in).append("   c->Print(pdf.c_str(), (std::string(\"Title:\") + titles[k]).c_str());\n");
        b.append(in).append(cell ? "   delete c;\n" : "   if (k > 0 || gROOT->IsBatch()) delete c;      // the first stays on screen when ROOT shows one\n");
        b.append(in).append("}\n");
        return b.toString();
    }

    /** One diagram drawn on a canvas of its own, in ROOT's primitives. */
    private static String rootDiagram(D d, String fn, boolean momenta) {
        final StringBuilder b = new StringBuilder();
        final FeynDiagram src = d.source();
        final double[] box = d.geo().bounds();
        final double m = 0.25;
        b.append("// ").append(oneLine(d.title())).append('\n');
        b.append("TCanvas *").append(fn).append("() {\n");
        b.append("   using namespace sphere_feyn_root;\n");
        b.append("   TCanvas *c = Canvas(").append(cpp(fn)).append(", ").append(cpp(d.title())).append(", ").append(num(box[0] - m))
            .append(", ").append(num(box[1] - m)).append(", ").append(num(box[2] + m)).append(", ").append(num(box[3] + m)).append(");\n");
        for (L l : d.lines()) {
            final Line line = l.line();
            final Vertex a = src.vertex(l.from());
            final Vertex z = src.vertex(l.to());
            final FeynGeometry.Path p = FeynGeometry.path(src, line);
            if (a == null || z == null || p == null) {
                continue;
            }
            final String col = l.color() == 0 ? "0" : String.format(Locale.ROOT, "0x%06X", l.color());
            final Style st = line.style;
            final boolean wavy = st == Style.PHOTON || st == Style.BOSON;
            final boolean curly = st == Style.GLUON;
            final int dash = st == Style.SCALAR || st == Style.CHARGED_SCALAR ? 2 : st == Style.GHOST ? 3 : 1;
            final String width = st == Style.GHOST ? ", 0.036" : "";
            b.append("   // ").append(l.from()).append(" -> ").append(l.to()).append(": ").append(st.title.toLowerCase(Locale.ROOT));
            if (!l.label().isEmpty()) {
                b.append(", ").append(oneLine(l.label()));
            }
            b.append('\n');
            final double[] circle;     // x, y, r, phi1, phi2 (degrees) of an arc or a loop; null when straight
            if (line.loop()) {
                final double r = line.bend > 0.05 ? line.bend : 0.42;
                final double th = Math.toRadians(line.loopAngle);
                circle = new double[]{a.x + r * Math.cos(th), a.y + r * Math.sin(th), r, 0, 360};
            } else if (Math.abs(line.bend) > 1e-6 && Math.hypot(z.x - a.x, z.y - a.y) > 1e-9) {
                final double[] g = FeynGeometry.arcGeometry(a.x, a.y, z.x, z.y, line.bend);
                final double p0 = Math.toDegrees(Math.min(g[3], g[3] + g[4]));
                final double p1 = Math.toDegrees(Math.max(g[3], g[3] + g[4]));
                circle = new double[]{g[0], g[1], g[2], p0, p1};
            } else {
                circle = null;
            }
            if (circle == null) {
                final String ends = num(a.x) + ", " + num(a.y) + ", " + num(z.x) + ", " + num(z.y);
                if (wavy || curly) {
                    b.append("   Curly(").append(ends).append(", ").append(wavy).append(", ").append(col).append(");\n");
                } else if (st == Style.DOUBLE) {
                    final double len = Math.hypot(z.x - a.x, z.y - a.y);
                    final double nx = -(z.y - a.y) / len * 0.032;
                    final double ny = (z.x - a.x) / len * 0.032;
                    for (int s = -1; s <= 1; s += 2) {
                        b.append("   Line(").append(num(a.x + s * nx)).append(", ").append(num(a.y + s * ny)).append(", ").append(num(z.x + s * nx))
                            .append(", ").append(num(z.y + s * ny)).append(", 1, ").append(col).append(");\n");
                    }
                } else {
                    b.append("   Line(").append(ends).append(", ").append(dash).append(", ").append(col).append(width).append(");\n");
                }
            } else {
                final String arc = num(circle[0]) + ", " + num(circle[1]) + ", ";
                final String phis = num(circle[3]) + ", " + num(circle[4]);
                if (wavy || curly) {
                    b.append("   CurlyArc(").append(arc).append(num(circle[2])).append(", ").append(phis).append(", ").append(wavy).append(", ")
                        .append(col).append(");\n");
                } else if (st == Style.DOUBLE) {
                    for (double dr : new double[]{-0.032, 0.032}) {
                        b.append("   Arc(").append(arc).append(num(circle[2] + dr)).append(", ").append(phis).append(", 1, ").append(col).append(");\n");
                    }
                } else {
                    b.append("   Arc(").append(arc).append(num(circle[2])).append(", ").append(phis).append(", ").append(dash).append(", ")
                        .append(col).append(width).append(");\n");
                }
            }
            final double s = p.length() / 2;
            final double[] at = p.at(s);
            final double[] t = p.tangent(s);
            if (l.arrow() != 0) {
                final int dir = l.arrow();
                b.append("   Head(").append(num(at[0] + t[0] * dir * 0.09)).append(", ").append(num(at[1] + t[1] * dir * 0.09)).append(", ")
                    .append(num(t[0] * dir)).append(", ").append(num(t[1] * dir)).append(", 0.18, 0.068, ").append(col).append(");\n");
            }
            if (momenta && !l.mom().isEmpty() && !line.loop()) {
                final double[] nv = p.normal(s);
                final double nx = nv[0] * l.side();
                final double ny = nv[1] * l.side();
                final double moff = labelOffset(st) + 0.08;
                final double len = Math.min(0.55, 0.42 * p.length());
                final double dir = l.momdir() < 0 ? -1 : 1;
                final double bx = at[0] - nx * moff;
                final double by = at[1] - ny * moff;
                final double x0 = bx - t[0] * dir * len / 2;
                final double y0 = by - t[1] * dir * len / 2;
                final double x1 = bx + t[0] * dir * len / 2;
                final double y1 = by + t[1] * dir * len / 2;
                b.append("   Line(").append(num(x0)).append(", ").append(num(y0)).append(", ").append(num(x1 - t[0] * dir * 0.05)).append(", ")
                    .append(num(y1 - t[1] * dir * 0.05)).append(", 1, ").append(col).append(", 0.018);\n");
                b.append("   Head(").append(num(x1)).append(", ").append(num(y1)).append(", ").append(num(t[0] * dir)).append(", ")
                    .append(num(t[1] * dir)).append(", 0.1, 0.04, ").append(col).append(");\n");
            }
        }
        boolean marks = false;
        for (V v : d.vertices()) {
            final String call = switch (v.marker()) {
                case "dot" -> "Dot";
                case "empty" -> "Empty";
                case "square" -> "Square";
                case "cross" -> "Cross";
                case "blob" -> "Blob";
                default -> null;
            };
            if (call != null) {
                if (!marks) {
                    b.append("   // the vertices\n");
                    marks = true;
                }
                b.append("   ").append(call).append('(').append(num(v.x())).append(", ").append(num(v.y())).append(");\n");
            }
        }
        boolean labels = false;
        for (Object item : d.geo().items) {
            if (!(item instanceof FeynGeometry.Text t)) {
                continue;
            }
            if (!labels) {
                b.append("   // the labels\n");
                labels = true;
            }
            final FeynMarkup.Layout lay = FeynGeometry.layout(t);
            final double h = lay.ascent() + lay.descent();
            final double cx = t.x() - t.ax() * lay.width() + lay.width() / 2;
            final double cy = t.y() - t.ay() * h + h / 2;
            final String latex = t.plain() ? t.text().replace("#", "\\#") : FeynMarkup.toTLatex(t.text());
            final int rgb = t.rgb() & 0xFFFFFF;
            b.append("   Label(").append(num(cx)).append(", ").append(num(cy)).append(", ").append(cpp(latex)).append(", ").append(num(t.size()))
                .append(", ").append(rgb == 0 ? "0" : String.format(Locale.ROOT, "0x%06X", rgb)).append(");\n");
        }
        b.append("   c->Update();\n   return c;\n}\n");
        return b.toString();
    }

    private static double labelOffset(Style s) {
        return switch (s) {
            case PHOTON, BOSON -> 0.2 + 0.075;
            case GLUON -> 0.22 + 0.07 * 1.6;
            case DOUBLE -> 0.24;
            default -> 0.2;
        };
    }

    // ------------------------------------------------------------------------------------------------------------------
    // A ':snn' graph cell
    // ------------------------------------------------------------------------------------------------------------------

    /**
     * The code of a graph cell that draws the diagrams into the Plots tab at the end of a run, in the three languages
     * of a graph: its data in the global section, named after the cell (${id}), its drawing in the end section. In C++
     * it draws with ROOT's primitives when root is asked (the cell then needs ROOT), else with sphere_feynman.hpp.
     */
    public static Cell cell(List<FeynDiagram> diagrams, boolean root) {
        final List<D> ds = resolve(diagrams, false);
        final String what = heading(diagrams);
        final String note = "Sphere Feynman Studio: " + what + ", drawn into the Plots tab at the end of the run";
        final Map<String, Map<String, String>> code = new LinkedHashMap<>();
        final Map<String, List<String>> libs = new LinkedHashMap<>();
        final List<String> neurons = new ArrayList<>();
        final int n = ds.size();
        final String count = n + (n == 1 ? " diagram" : " diagrams");
        // C++
        final Map<String, String> cpp = new LinkedHashMap<>();
        if (root) {
            final StringBuilder g = new StringBuilder("// ").append(note).append(" (ROOT)\n");
            g.append("#include <algorithm>\n#include <cmath>\n#include <string>\n");
            g.append(ROOT_HELPERS);
            final List<String> fns = new ArrayList<>();
            for (int k = 0; k < n; k++) {
                final String fn = "feyn_${id}_" + (k + 1);
                fns.add(fn);
                g.append('\n').append(rootDiagram(ds.get(k), fn, false));
            }
            cpp.put("global", g.toString().strip());
            cpp.put("end", "gROOT->SetBatch(true);\n{\n" + rootWrite(ds, fns, "std::string(\"${graph}_${id}\")", true)
                + "   std::printf(\"Feynman: " + count + " drawn with ROOT into the Plots tab, a page each in %s\\n\", sphere_plot(\"${graph}_${id}.pdf\").c_str());\n}");
            final List<String> includes = new ArrayList<>();
            for (String h : ROOT_INCLUDES) {
                includes.add("#include <" + h + ">");
            }
            for (String h : List.of("algorithm", "cmath", "sstream", "string")) {
                includes.add("#include <" + h + ">");
            }
            libs.put("includes", includes);
            neurons.add("root");
        } else {
            final StringBuilder g = new StringBuilder("// ").append(note).append('\n');
            g.append("inline std::vector<sphere_feynman::Diagram> feyn_${id}() {\n").append(cppDiagrams(ds, "   ")).append("}");
            cpp.put("global", g.toString());
            cpp.put("end", "{\n"
                + "   const std::vector<sphere_feynman::Diagram> ds = feyn_${id}();\n"
                + "   for (std::size_t k = 0; k < ds.size(); ++k) sphere_feynman::save(ds[k], sphere_plot(\"${graph}_${id}_\" + std::to_string(k + 1)));\n"
                + "   std::printf(\"Feynman: " + count + " in the Plots tab, a page each in %s\\n\", sphere_feynman::save_all(ds, sphere_plot(\"${graph}_${id}.pdf\")).c_str());\n"
                + "}");
            libs.put("includes", List.of("#include \"sphere_feynman.hpp\""));
        }
        code.put("cpp", cpp);
        // Python
        final Map<String, String> python = new LinkedHashMap<>();
        final StringBuilder pg = new StringBuilder("# ").append(note).append("\nfeyn_${id} = [\n");
        for (D d : ds) {
            pg.append(pyDiagram(d, "    ")).append(",\n");
        }
        pg.append("]");
        python.put("global", pg.toString());
        python.put("end", "for _k, _d in enumerate(feyn_${id}, 1):\n"
            + "    feyn_save(_d, sphere_plot(\"${graph}_${id}_%d\" % _k), formats=(\"png\", \"pdf\"))\n"
            + "print(\"Feynman: " + count + " in the Plots tab, a page each in %s\" % feyn_save_all(feyn_${id}, sphere_plot(\"${graph}_${id}.pdf\")))");
        code.put("python", python);
        libs.put("imports", List.of("from sphere_feynman import feyn_diagram, feyn_save, feyn_save_all"));
        // Julia
        final Map<String, String> julia = new LinkedHashMap<>();
        final StringBuilder jg = new StringBuilder("# ").append(note).append('\n');
        jg.append("@isdefined(feyn_svg) || include(joinpath(get(ENV, \"SPHERE_BRIDGE_LIB\", \".\"), \"SphereFeynman.jl\"))\n");
        jg.append("feyn_${id} = [\n");
        for (D d : ds) {
            jg.append(jlDiagram(d, "    ")).append(",\n");
        }
        jg.append("]");
        julia.put("global", jg.toString());
        julia.put("end", "for (k, d) in enumerate(feyn_${id})\n"
            + "    feyn_save(d, joinpath(get(ENV, \"SPHERE_PLOTS\", \".\"), string(\"${graph}_${id}_\", k)))\n"
            + "end\n"
            + "println(\"Feynman: " + count + " in the Plots tab, a page each in \", "
            + "feyn_save_all(feyn_${id}, joinpath(get(ENV, \"SPHERE_PLOTS\", \".\"), \"${graph}_${id}.pdf\")))");
        code.put("julia", julia);
        final String process = diagrams.get(0).process == null ? "" : diagrams.get(0).process.trim();
        final String title = "Feynman · " + (!process.isEmpty() ? process : FeynMarkup.toPlain(ds.get(0).title()));
        return new Cell(title.length() > 60 ? title.substring(0, 59) + "…" : title, code, libs, neurons);
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Pieces
    // ------------------------------------------------------------------------------------------------------------------

    private static List<String> vertexValues(V v, Function<String, String> str) {
        return List.of(str.apply(v.id()), num(v.x()), num(v.y()), str.apply(v.marker()), str.apply(v.label()));
    }

    private static List<String> lineValues(L l, Function<String, String> str, String hex) {
        final List<String> all = List.of(str.apply(l.from()), str.apply(l.to()), str.apply(l.style()), Integer.toString(l.arrow()),
            num(l.bend()), str.apply(l.label()), Integer.toString(l.side()), str.apply(l.mom()), Integer.toString(l.momdir()),
            num(l.angle()), String.format(Locale.ROOT, hex, l.color()));
        return all.subList(0, l.fields());
    }

    /** A number as code writes it: four decimals at most, no trailing zeros, no negative zero. */
    static String num(double v) {
        if (!Double.isFinite(v)) {
            return "0";
        }
        final double r = Math.round(v * 10000.0) / 10000.0;
        if (r == 0) {
            return "0";
        }
        if (r == Math.rint(r) && Math.abs(r) < 1e12) {
            return Long.toString((long) r);
        }
        return BigDecimal.valueOf(r).stripTrailingZeros().toPlainString();
    }

    /** A C++ string literal (UTF-8, as g++, clang and Cling read it): raw (R"(...)") when it holds backslashes and can be. */
    static String cpp(String s) {
        if (s.indexOf('\\') >= 0 && !s.contains(")\"") && s.indexOf('\n') < 0) {
            return "R\"(" + s + ")\"";
        }
        final StringBuilder b = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) {
            final char c = s.charAt(i);
            switch (c) {
                case '\\' -> b.append("\\\\");
                case '"' -> b.append("\\\"");
                case '\n' -> b.append("\\n");
                case '\t' -> b.append("\\t");
                default -> {
                    if (c < 32 || c == 127) {
                        b.append(String.format(Locale.ROOT, "\\%03o", (int) c));
                    } else {
                        b.append(c);
                    }
                }
            }
        }
        return b.append('"').toString();
    }

    /** A Python string literal: r"..." when it holds backslashes and can be. */
    static String py(String s) {
        if (s.indexOf('\\') >= 0 && s.indexOf('"') < 0 && !s.endsWith("\\") && s.indexOf('\n') < 0) {
            return "r\"" + s + "\"";
        }
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\"";
    }

    /** A Julia string literal: raw"..." when it holds backslashes and can be; $ escaped otherwise. */
    static String jl(String s) {
        if (s.indexOf('\\') >= 0 && s.indexOf('"') < 0 && !s.endsWith("\\") && s.indexOf('\n') < 0) {
            return "raw\"" + s + "\"";
        }
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"").replace("$", "\\$").replace("\n", "\\n") + "\"";
    }

    private static final String GREEK = "αβγδεζηθικλμνξπρστυφχψωΓΔΘΛΞΠΣΥΦΨΩ";
    private static final String[] GREEK_WORDS = {"alpha", "beta", "gamma", "delta", "epsilon", "zeta", "eta", "theta", "iota", "kappa",
        "lambda", "mu", "nu", "xi", "pi", "rho", "sigma", "tau", "upsilon", "phi", "chi", "psi", "omega", "Gamma", "Delta", "Theta",
        "Lambda", "Xi", "Pi", "Sigma", "Upsilon", "Phi", "Psi", "Omega"};

    /** The text in ASCII (a PDF bookmark of ROOT's): e⁺ e⁻ → μ⁺ μ⁻ is e+ e- -> mu+ mu-, t̄ tbar. */
    static String ascii(String s) {
        final StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            final char c = s.charAt(i);
            final int g = GREEK.indexOf(c);
            if (c >= 32 && c < 127) {
                b.append(c);
            } else if (g >= 0) {
                b.append(GREEK_WORDS[g]);
            } else if (c == '̄' || c == '̅') {
                b.append("bar");
            } else if (c >= '⁰' && c <= '⁹' && c != 'ⁱ' && c != '⁲' && c != '⁳') {
                b.append((char) ('0' + (c - '⁰')));
            } else if (c >= '₀' && c <= '₉') {
                b.append((char) ('0' + (c - '₀')));
            } else {
                b.append(switch (c) {
                    case '·', '—', '–', '⁻', '₋', '−' -> "-";
                    case '⁺', '₊' -> "+";
                    case '¹' -> "1";
                    case '²' -> "2";
                    case '³' -> "3";
                    case '→' -> "->";
                    case '←' -> "<-";
                    case '′' -> "'";
                    case '∗' -> "*";
                    case '\n', '\t' -> " ";
                    default -> "";
                });
            }
        }
        return b.toString();
    }

    private static String oneLine(String s) {
        return s.replace('\n', ' ').replace("*/", "* /");
    }

    /**
     * The file a block's diagrams are drawn into: its name in small letters, without the feyn_ the studio puts before
     * it (FEYN_EP_EM_TO_EP_EM, the Python constant, draws into ep_em_to_ep_em.pdf).
     */
    public static String fileName(String block) {
        String f = identifier(block).toLowerCase(Locale.ROOT);
        if (f.startsWith("feyn_") && f.length() > 5) {
            f = f.substring(5);
        }
        return f;
    }

    /** A name fit for a file and for a C++, Python or Julia identifier. */
    public static String identifier(String s) {
        String k = s == null ? "" : s.replaceAll("[^A-Za-z0-9_]+", "_").replaceAll("^_+|_+$", "");
        if (k.isEmpty()) {
            k = "feynman";
        }
        if (Character.isDigit(k.charAt(0))) {
            k = "d" + k;
        }
        return k.length() > 60 ? k.substring(0, 60) : k;
    }

    private static String banner(String comment, String text) {
        final String head = comment + " ---- " + text + " ";
        return head + "-".repeat(Math.max(4, 118 - head.length())) + "\n";
    }

    private static String wrap(List<String> items, String indent, int width) {
        final StringBuilder b = new StringBuilder();
        int col = 0;
        for (int i = 0; i < items.size(); i++) {
            final String it = items.get(i) + (i + 1 < items.size() ? ", " : "");
            if (col > 0 && col + it.length() > width) {
                b.append('\n').append(indent);
                col = 0;
            }
            b.append(it);
            col += it.length();
        }
        return b.toString().replaceAll(", \n", ",\n");
    }

    // ------------------------------------------------------------------------------------------------------------------
    // The libraries
    // ------------------------------------------------------------------------------------------------------------------

    /**
     * sphere_feynman.py as a program carries it: without its coding line and its __future__ import, which the program
     * says once at its head (Python takes a __future__ import only there).
     */
    static String pythonLibraryBody() {
        final StringBuilder b = new StringBuilder();
        for (String line : library(LIB_PYTHON).strip().split("\\R", -1)) {
            if (line.startsWith("from __future__ import") || line.matches("#.*-\\*-\\s*coding[:=].*")) {
                continue;
            }
            b.append(line).append('\n');
        }
        return b.toString().strip();
    }

    /** A drawing library as this Sphere carries it: sphere_feynman.hpp, sphere_feynman.py or SphereFeynman.jl. */
    public static String library(String name) {
        try (InputStream in = FeynCode.class.getResourceAsStream("/com/sphere/core/bridge/lib/" + name)) {
            if (in != null) {
                return new String(in.readAllBytes(), StandardCharsets.UTF_8);
            }
        } catch (IOException e) {
            // read from the sources below
        }
        final Path source = Path.of("src", "com", "sphere", "core", "bridge", "lib", name);
        try {
            if (Files.isRegularFile(source)) {
                return Files.readString(source, StandardCharsets.UTF_8);
            }
        } catch (IOException e) {
            // missing
        }
        throw new IllegalStateException("the drawing library " + name + " is missing from this build of Sphere");
    }
}
