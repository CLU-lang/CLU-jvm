package org.clu.interp;

import org.clu.rt.CluRoutine;

/** A routine that is implemented in Java. */
abstract class Builtin extends CluRoutine {

    /** The implementation of a procedure on boxed arguments. */
    @FunctionalInterface
    interface Fn {
        Object apply(Object[] args);
    }

    /** The implementation of an iterator on boxed arguments. */
    @FunctionalInterface
    interface IterFn {
        void iterate(Object[] args, LoopBody body);
    }

    /** Makes a node that applies a built-in procedure to argument nodes without boxing. */
    @FunctionalInterface
    interface NodeFn {
        E make(E[] args);
    }

    private final String name;

    Builtin(String name) {
        this.name = name;
    }

    @Override
    public String name() {
        return name;
    }

    /** A node that invokes this procedure. */
    E node(E[] args) {
        return new Nodes.CallBoxed(this, args);
    }

    static Builtin proc(String name, Fn fn) {
        return new Builtin(name) {
            @Override
            public Object call(Object[] args) {
                return fn.apply(args);
            }
        };
    }

    /** A procedure with a node of its own for direct invocations. */
    static Builtin proc(String name, Fn fn, NodeFn node) {
        return new Builtin(name) {
            @Override
            public Object call(Object[] args) {
                return fn.apply(args);
            }

            @Override
            E node(E[] args) {
                return node.make(args);
            }
        };
    }

    static Builtin iter(String name, IterFn fn) {
        return new Builtin(name) {
            @Override
            public void iterate(Object[] args, LoopBody body) {
                fn.iterate(args, body);
            }
        };
    }
}
