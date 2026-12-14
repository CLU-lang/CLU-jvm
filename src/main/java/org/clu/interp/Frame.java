package org.clu.interp;

import org.clu.rt.CluRoutine;

/** The activation of a routine: its variables and its results. */
final class Frame {

    /** Variables of the types int, bool, char and real (the real as its bit pattern). */
    final long[] p;
    /** All other variables. */
    final Object[] o;
    /** A single result of a primitive type. */
    long rl;
    /** A single result of another type, or several results as an {@code Object[]}. */
    Object ro;
    /** In an iterator: the loop body to run for every yielded item. */
    CluRoutine.LoopBody body;

    Frame(int primitives, int references) {
        p = primitives == 0 ? NO_LONGS : new long[primitives];
        o = references == 0 ? NO_OBJECTS : new Object[references];
    }

    private static final long[] NO_LONGS = new long[0];
    private static final Object[] NO_OBJECTS = new Object[0];
}
