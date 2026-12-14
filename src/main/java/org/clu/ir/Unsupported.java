package org.clu.ir;

/**
 * Thrown when a program uses a construct that the bytecode back end does not translate yet. The
 * program can still run on the interpreter.
 */
public final class Unsupported extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public Unsupported(String what) {
        super("not supported by the bytecode back end yet: " + what, null, false, false);
    }
}
