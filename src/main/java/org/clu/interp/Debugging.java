package org.clu.interp;

import org.clu.rt.CluSignal;

/**
 * What a debugger learns from an interpreter that runs in debug mode. All calls come from the
 * thread that runs the program; a debugger pauses the program by not returning.
 *
 * <p>Only the code of the program's own units reports statements; the library written in CLU
 * runs without stops, but its activations are on the stack.
 */
public interface Debugging {

    /**
     * A statement is about to run: {@link Activation#offset()} of {@code top} is its start.
     * Also called before every test of a {@code while} statement and before the test of every
     * {@code elseif} arm.
     *
     * @param top    the innermost activation, which runs the statement
     * @param signal the name of the exception if the statement is a {@code signal} statement,
     *               else {@code null}
     */
    void step(Activation top, String signal);

    /**
     * A failure arises in {@code top}: an exception that its routine does not handle, or a
     * {@code failure} that leaves it. Reported once per failure, in the activation where it
     * arises, before the activation ends.
     */
    void failure(Activation top, CluSignal failure);
}
