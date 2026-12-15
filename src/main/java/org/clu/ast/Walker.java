package org.clu.ast;

import java.lang.reflect.Method;
import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * The children of the nodes of a syntax tree. Every node is a record; its children are its
 * components that are nodes or lists of nodes, in the order of the components, which is the order
 * of the source text.
 */
public final class Walker {

    private static final Map<Class<?>, List<Method>> ACCESSORS = new ConcurrentHashMap<>();

    private Walker() {
    }

    /** The children of a node, without {@code null}s. */
    public static List<Node> children(Node node) {
        List<Method> accessors = ACCESSORS.computeIfAbsent(node.getClass(), Walker::accessors);
        if (accessors.isEmpty()) {
            return List.of();
        }
        List<Node> children = new ArrayList<>();
        for (Method m : accessors) {
            Object value;
            try {
                value = m.invoke(node);
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException("cannot read " + m, e);
            }
            if (value instanceof Node n) {
                children.add(n);
            } else if (value instanceof List<?> list) {
                for (Object o : list) {
                    if (o instanceof Node n) {
                        children.add(n);
                    }
                }
            }
        }
        return children;
    }

    /** Visits a node and all nodes below it, parents before children. */
    public static void walk(Node node, Consumer<Node> visitor) {
        visitor.accept(node);
        for (Node child : children(node)) {
            walk(child, visitor);
        }
    }

    private static List<Method> accessors(Class<?> type) {
        RecordComponent[] components = type.getRecordComponents();
        if (components == null) {
            return List.of();
        }
        List<Method> accessors = new ArrayList<>();
        for (RecordComponent c : components) {
            Class<?> t = c.getType();
            if (Node.class.isAssignableFrom(t) || List.class.isAssignableFrom(t)) {
                Method m = c.getAccessor();
                m.setAccessible(true);
                accessors.add(m);
            }
        }
        return Collections.unmodifiableList(accessors);
    }
}
