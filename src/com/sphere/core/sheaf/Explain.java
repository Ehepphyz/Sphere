package com.sphere.core.sheaf;

import java.util.ArrayList;
import java.util.List;

/** What is left to do for each part of an array: read it, compute it and how, or nothing. */
final class Explain {

    private Explain() {
    }

    static String of(Layout x) {
        final List<String> out = new ArrayList<>();
        of(x, "", out);
        return out.isEmpty() ? "nothing to compute" : String.join("\n", out);
    }

    private static void of(Layout x, String path, List<String> out) {
        final String name = path.isEmpty() ? "" : path + ": ";
        if (x instanceof Layout.Later l && !l.isRead()) {
            out.add(name + l.length + " elements to read from " + l.name);
            return;
        }
        final Layout y = x.now();
        if (y instanceof Layout.Numbers n) {
            if (n.column.isReady()) {
                out.add(name + n.length + " " + n.column.type.name() + ", there");
            } else {
                out.add(name + n.length + " " + n.column.type.name() + ", to compute:\n    " + Plan.of(n.column).explain().strip().replace("\n", "\n    "));
            }
            return;
        }
        final List<Layout> parts = y.parts();
        for (int i = 0; i < parts.size(); i++) {
            final String p = y instanceof Layout.Fields f ? f.name(i) : y instanceof Layout.Variants ? "type " + i : "";
            of(parts.get(i), p.isEmpty() ? path : path.isEmpty() ? p : path + "." + p, out);
        }
    }
}
