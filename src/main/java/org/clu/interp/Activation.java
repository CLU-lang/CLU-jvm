package org.clu.interp;

import java.util.Collections;
import java.util.Map;

import org.clu.sema.Analysis;
import org.clu.sema.Symbol;
import org.clu.sema.Type;
import org.clu.sema.TypeArg;
import org.clu.source.SourceText;

/**
 * The activation of a routine instance in an interpreter that runs in debug mode, or the body
 * of a {@code for} statement over an iterator written in CLU while it runs for one item. The
 * body shares the frame of the routine that contains the statement.
 *
 * <p>Only the thread that runs the program changes an activation; others may read it while
 * the program is paused in {@link Debugging#step} or {@link Debugging#failure}.
 */
public final class Activation {

    private final Activation caller;
    final UserRoutine routine;
    final Frame frame;
    private final boolean loopBody;
    private final int depth;
    /** The start of the statement that runs, or -1 before the first one. */
    int offset = -1;
    /** Whether the statement at {@link #offset} is the first one of the activation. */
    boolean entry;

    Activation(Activation caller, UserRoutine routine, Frame frame, boolean loopBody) {
        this.caller = caller;
        this.routine = routine;
        this.frame = frame;
        this.loopBody = loopBody;
        this.depth = caller == null ? 0 : caller.depth + 1;
    }

    /** The number of activations below this one. */
    public int depth() {
        return depth;
    }

    /** The activation below this one on the stack, or {@code null}. */
    public Activation caller() {
        return caller;
    }

    /** The name of the routine instance, such as {@code point$add} or {@code sort[int]}. */
    public String name() {
        return routine.name();
    }

    public Symbol.Routine routine() {
        return routine.symbol;
    }

    /** The analysis of the unit that defines the routine. */
    public Analysis analysis() {
        return routine.analysis();
    }

    public SourceText source() {
        return analysis().parse().source();
    }

    /** Whether the routine belongs to the library written in CLU, which reports no statements. */
    public boolean isLibrary() {
        return routine.interpreter.isLibrary(analysis());
    }

    /** Whether this is the body of a {@code for} statement, run for one item of an iterator. */
    public boolean isLoopBody() {
        return loopBody;
    }

    /** The start of the statement that runs, or -1 if none has run yet. */
    public int offset() {
        return offset;
    }

    /**
     * Whether the statement that runs is the first one that the activation reports: the
     * routine has just been entered, or the loop body has just begun.
     */
    public boolean atEntry() {
        return entry;
    }

    /** Whether both activations work on the same variables: a routine and its loop bodies. */
    public boolean sameFrame(Activation other) {
        return other != null && frame == other.frame;
    }

    /** The actual parameters of the routine instance and of its cluster instance; empty if there are none. */
    public Map<Symbol.Param, TypeArg> bindings() {
        return Collections.unmodifiableMap(routine.bindings);
    }

    /** A type with the actual parameters of this instance; {@code cvt} becomes the representation. */
    public Type concrete(Type t) {
        return Type.substitute(t, routine.bindings, routine.rep);
    }

    /** Whether the variable has storage in this instance: it is assigned or read somewhere. */
    public boolean has(Symbol.Variable v) {
        return target(v) != null;
    }

    /**
     * The value of a variable: a {@code Long} for int, bool, char and real (the bits of the
     * {@code float}), else the object, {@code null} if the variable was never assigned.
     */
    public Object value(Symbol.Variable v) {
        Nodes.Target t = target(v);
        if (t == null) {
            return null;
        }
        if (t.owns() != null) {
            return t.prim() ? (Object) t.owns().p[t.slot()] : t.owns().o[t.slot()];
        }
        return t.prim() ? (Object) frame.p[t.slot()] : frame.o[t.slot()];
    }

    /**
     * Changes the value of a variable that {@link #has storage}.
     *
     * @param value as {@link #value} returns it: a {@code Long} for int, bool, char and real
     */
    public void set(Symbol.Variable v, Object value) {
        Nodes.Target t = target(v);
        if (t == null) {
            throw new IllegalStateException(v.name() + " has no storage: the routine never uses it");
        }
        if (t.owns() != null) {
            if (t.prim()) {
                t.owns().p[t.slot()] = (Long) value;
            } else {
                t.owns().o[t.slot()] = value;
            }
        } else if (t.prim()) {
            frame.p[t.slot()] = (Long) value;
        } else {
            frame.o[t.slot()] = value;
        }
    }

    private Nodes.Target target(Symbol.Variable v) {
        UserRoutine.Code code = routine.loaded();
        Nodes.Target t = code == null ? null : code.variables().get(v);
        if (t == null && routine.cluster != null) {
            t = routine.cluster.variables.get(v);
        }
        return t;
    }
}
