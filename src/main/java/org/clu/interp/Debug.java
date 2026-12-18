package org.clu.interp;

import org.clu.rt.CluSignal;

/** The stack of activations of an interpreter in debug mode, and its link to the debugger. */
final class Debug {

    private final Debugging hook;
    private Activation top;
    /** The failure reported last; a failure passes through several activations. */
    private CluSignal reported;

    Debug(Debugging hook) {
        this.hook = hook;
    }

    Activation push(UserRoutine routine, Frame frame, boolean loopBody) {
        Activation a = new Activation(top, routine, frame, loopBody);
        top = a;
        return a;
    }

    void pop(Activation a) {
        top = a.caller();
    }

    /** Reports the statement at {@code offset} of the innermost activation. */
    void step(int offset, String signal) {
        Activation a = top;
        a.entry = a.offset < 0;
        a.offset = offset;
        hook.step(a, signal);
    }

    void failure(CluSignal failure) {
        if (failure == reported) {
            return;
        }
        if (failure == overflow) {
            // the debugger needs room on the stack: report where the stack is lower
            if (top.depth() > overflowDepth - OVERFLOW_ROOM && top.caller() != null) {
                return;
            }
            overflow = null;
        }
        reported = failure;
        hook.failure(top, failure);
    }

    /** How many activations a stack overflow is reported below the one where it happened. */
    private static final int OVERFLOW_ROOM = 64;
    /** A failure for a stack overflow that is not reported yet, and the depth where it happened. */
    private CluSignal overflow;
    private int overflowDepth;

    /** A stack overflow in the activation {@code a}: reported further down, as it unwinds. */
    void overflow(CluSignal failure, Activation a) {
        overflow = failure;
        overflowDepth = a.depth();
    }

    /**
     * A loop body ends with an exception, which the for statement throws again: the routine
     * that contains the statement now stands where the exception left the body.
     */
    void escape(Activation body) {
        for (Activation a = body.caller(); a != null; a = a.caller()) {
            if (a.sameFrame(body)) {
                a.offset = body.offset;
                return;
            }
        }
    }
}
