package org.clu.ast;

import java.util.ArrayList;
import java.util.List;

/** Finds the nodes of a syntax tree at an offset of the source text. */
public final class NodeFinder {

    private NodeFinder() {
    }

    /**
     * The path from a node down to the innermost node whose range holds the offset; the offset
     * right after a node counts too, so that a cursor at the end of a name finds the name. Where
     * two children qualify, the one that starts at the offset wins. The path is empty if the
     * offset is outside the root.
     */
    public static List<Node> path(Node root, int offset) {
        List<Node> path = new ArrayList<>();
        if (!covers(root, offset)) {
            return path;
        }
        Node node = root;
        while (true) {
            path.add(node);
            Node next = null;
            for (Node child : Walker.children(node)) {
                if (covers(child, offset)) {
                    next = child;
                    if (child.span().start() == offset || child.span().end() > offset) {
                        break;
                    }
                }
            }
            if (next == null) {
                return path;
            }
            node = next;
        }
    }

    private static boolean covers(Node node, int offset) {
        return node.span().start() <= offset && offset <= node.span().end();
    }
}
