package org.clu.rt;

/** Thrown to end a program at once, as {@code quit_} does; no handler of the program sees it. */
public final class ProgramExit extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /** The exit status of the program. */
    public final int status;

    public ProgramExit(int status) {
        super("program exit", null, false, false);
        this.status = status;
    }
}
