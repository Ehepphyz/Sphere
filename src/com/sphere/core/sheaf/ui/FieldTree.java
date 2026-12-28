package com.sphere.core.sheaf.ui;

import com.sphere.core.sheaf.Catalog;
import com.sphere.core.sheaf.Session;
import com.sphere.core.sheaf.Sheaf;
import com.sphere.core.sheaf.Type;

import javax.swing.tree.DefaultMutableTreeNode;

/** Names, the fields of what they hold and the fields of these, each with the expression that gives it. */
final class FieldTree {

    /** Records deeper in one another than this are not shown. */
    private static final int DEEP = 12;

    /** A name, or a field of what it holds. */
    record Field(String expression, String name, String type, boolean top) {
        @Override
        public String toString() {
            return name + "   " + (type.length() > 80 ? type.substring(0, 77) + "..." : type);
        }
    }

    private FieldTree() {
    }

    static void fill(DefaultMutableTreeNode root, Session session) {
        root.removeAllChildren();
        session.names().forEach((k, v) -> {
            final DefaultMutableTreeNode n = new DefaultMutableTreeNode(new Field(k, k, Session.kind(v), true));
            if (v instanceof Sheaf s) {
                add(n, k, s.type(), 0);
            }
            root.add(n);
        });
    }

    private static void add(DefaultMutableTreeNode to, String path, Type t, int depth) {
        switch (t) {
            case Type.ListOf l -> add(to, path, l.of(), depth);
            case Type.Opt o -> add(to, path, o.of(), depth);
            case Type.Rec r when depth < DEEP -> {
                for (int i = 0; i < r.types().size(); i++) {
                    final String name = r.names() == null ? Integer.toString(i) : r.names().get(i);
                    final String e = name.matches("[A-Za-z_]\\w*") && !Catalog.has(name) ? path + "." + name
                        : path + "[\"" + name.replace("\\", "\\\\").replace("\"", "\\\"") + "\"]";
                    final DefaultMutableTreeNode n = new DefaultMutableTreeNode(new Field(e, name, r.types().get(i).text(), false));
                    add(n, e, r.types().get(i), depth + 1);
                    to.add(n);
                }
            }
            default -> {
            }
        }
    }
}
