package org.clu.interp;

/** Thrown to end a program at once, as {@code quit_} does; no handler of the program sees it. */
final class ProgramExit extends RuntimeException {

    private static final long serialVersionUID = 1L;

    final int status;

    ProgramExit(int status) {
        super("program exit", null, false, false);
        this.status = status;
    }
}
