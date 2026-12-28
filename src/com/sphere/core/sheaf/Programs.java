package com.sphere.core.sheaf;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

/** What is written in the console or the window as a program of its own in another language, with all it stands on. */
public final class Programs {

    /** Where an expression of Sheaf can be used. */
    public enum Language {
        PYTHON("Python", "py"), CPP("C++", "cpp"), JULIA("Julia", "jl"), JAVA("Java", "java"), SHELL("Command line", "sh");

        public final String title;
        public final String ending;

        Language(String title, String ending) {
            this.title = title;
            this.ending = ending;
        }
    }

    private Programs() {
    }

    /** A program that does statements, after others they stand on (see {@link Session#recipe}). */
    public static String of(Language in, List<String> before, String text) {
        final List<String> kinds = before.stream().filter(Session::isKind).toList();
        final List<String> all = new ArrayList<>(before.stream().filter(s -> !Session.isKind(s)).toList());
        all.add(text.strip());
        final String body = String.join("\n", all);
        return switch (in) {
            case PYTHON -> "import sphere_sheaf as sf\n\n" + kinds.stream().map(k -> "sf.define(" + triple(k) + ")\n").collect(Collectors.joining())
                + "x = sf.run(" + triple(body) + ")\n"
                + "print(x)\n"
                + "# x.type, x.numpy(), x.to_list(), x.to_torch(), x.to_pandas()... and x + 1, x[x > 2], sf.sum(x, axis=1)\n";
            case CPP -> "// C++17: g++ -std=c++17 -I\"$SPHERE_BRIDGE_LIB\" sheaf.cpp\n#include \"sphere_sheaf.hpp\"\n#include <iostream>\n\nint main() {\n    namespace sf = sphere::sheaf;\n    sf::Session s;\n"
                + kinds.stream().map(k -> "    s.define(" + raw(k) + ");\n").collect(Collectors.joining())
                + "    const sf::Array x = s.run(" + raw(body) + ");\n    std::cout << x.type() << \"\\n\" << x << \"\\n\";\n"
                + "    // for (const auto e : x) ... goes over its elements, x.as<std::vector<double>>() gives them typed; x + 1, x[x > 2], sf::sum(x)\n}\n";
            case JULIA -> "include(joinpath(ENV[\"SPHERE_BRIDGE_LIB\"], \"SphereSheaf.jl\"))\nimport .SphereSheaf as sf\n\n"
                + kinds.stream().map(k -> "sf.define(raw" + triple(julia(k)).replaceFirst("^r", "") + ")\n").collect(Collectors.joining())
                + "x = sf.run(raw" + triple(julia(body)).replaceFirst("^r", "") + ")\nprintln(x)\n"
                + "# collect(x): vectors of vectors, of named tuples...; and x .+ 1, x[x .> 2], sum.(x)\n";
            case JAVA -> "import com.sphere.core.sheaf.Behaviors;\nimport com.sphere.core.sheaf.Session;\nimport com.sphere.core.sheaf.Sheaf;\n\npublic final class Analysis {\n    public static void main(String[] args) {\n"
                + "        final Session s = new Session();\n" + kinds.stream().map(k -> "        Behaviors.define(" + block(k) + ");\n").collect(Collectors.joining())
                + "        final Sheaf x = Sheaf.of(s.run(" + block(body) + "));\n        System.out.println(x.show());\n    }\n}\n";
            case SHELL -> "java -cp Sphere.jar com.sphere.core.sheaf.Main '" + String.join("\n", concat(kinds, body)).replace("'", "'\\''") + "'\n";
        };
    }

    private static List<String> concat(List<String> kinds, String body) {
        final List<String> all = new ArrayList<>(kinds);
        all.add(body);
        return all;
    }

    private static String triple(String s) {
        return s.contains("\n") || s.contains("\"") || s.contains("\\") ? (s.contains("\\") ? "r" : "") + "\"\"\"" + (s.contains("\n") ? "\n" : "") + s + (s.contains("\n") || s.endsWith("\"") ? "\n" : "") + "\"\"\"" : '"' + s + '"';
    }

    /** In a raw text of Julia only the backslashes right before a quote mean something: they are said twice, and one more. */
    private static String julia(String s) {
        return s.replaceAll("(\\\\+)\"", "$1$1\\\\\"");
    }

    private static String raw(String s) {
        String word = "";
        while (s.contains(")" + word + "\"")) {
            word += "_";
        }
        return "R\"" + word + "(" + (s.contains("\n") ? "\n" : "") + s + (s.contains("\n") ? "\n" : "") + ")" + word + "\"";
    }

    private static String block(String s) {
        return "\"\"\"\n            " + s.replace("\\", "\\\\").replace("\"\"\"", "\\\"\"\"").replaceFirst("\"$", "\\\\\"").replace("\n", "\n            ") + "\"\"\"";
    }
}
