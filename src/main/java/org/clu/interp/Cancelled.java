package org.clu.interp;

/**
 * Thrown inside a running program when its thread has been interrupted. Loops and invocations
 * check for it, so that a program that does not end can be stopped.
 */
public final class Cancelled extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private Cancelled() {
        super("program cancelled", null, false, false);
    }

    /** Throws {@link Cancelled} if the current thread has been interrupted. */
    public static void check() {
        if (Thread.currentThread().isInterrupted()) {
            throw new Cancelled();
        }
    }
}
