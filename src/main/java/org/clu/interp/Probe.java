package org.clu.interp;

import org.clu.sema.Snippet;
import org.clu.sema.Type;

/**
 * An expression of a debugger, translated for one routine instance. It can be evaluated in
 * every activation of that instance while the program is paused, on the thread that runs the
 * program; invocations in it run as usual, in debug mode.
 */
public final class Probe {

    private final UserRoutine instance;
    private final E node;
    private final Type type;

    private Probe(UserRoutine instance, E node, Type type) {
        this.instance = instance;
        this.node = node;
        this.type = type;
    }

    /**
     * Translates a checked expression for the routine instance of an activation.
     *
     * @param formal the type of the place the value goes to, as seen in the routine, or
     *               {@code null}; a value goes into a place of type {@code any} as an object of
     *               that type
     * @throws IllegalStateException with a message for the user if the expression cannot be
     *                               evaluated in this instance
     */
    public static Probe of(Activation a, Snippet snippet, Type formal) {
        if (snippet.error() != null) {
            throw new IllegalStateException(snippet.error());
        }
        UserRoutine r = a.routine;
        E node = r.interpreter.snippet(r, snippet, formal);
        return new Probe(r, node, a.concrete(formal != null ? formal : snippet.type()));
    }

    /** Whether the probe was translated for the routine instance of {@code a}. */
    public boolean fits(Activation a) {
        return a.routine == instance;
    }

    /** The type of the value, with the actual parameters of the instance. */
    public Type type() {
        return type;
    }

    /**
     * Evaluates the expression with the variables of {@code a}, which the probe must
     * {@link #fits fit}.
     *
     * @return a {@code Long} for int, bool, char and real, else the object
     * @throws org.clu.rt.CluSignal if the evaluation signals
     */
    public Object evaluate(Activation a) {
        if (!fits(a)) {
            throw new IllegalArgumentException("the probe was translated for another routine instance");
        }
        return node.exec(a.frame);
    }
}
