package org.clu.interp;

/** An executable statement. Executing it reports how control leaves it. */
abstract class S {

    /** The statement completed. */
    static final int NORMAL = 0;
    /** A {@code break} is leaving the innermost loop. */
    static final int BREAK = 1;
    /** A {@code continue} is ending the current iteration of the innermost loop. */
    static final int CONTINUE = 2;
    /** The routine is returning; in an iterator also: the loop body asked it to stop. */
    static final int RETURN = 3;

    abstract int exec(Frame f);
}
