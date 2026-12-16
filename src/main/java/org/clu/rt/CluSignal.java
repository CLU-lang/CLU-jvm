package org.clu.rt;

/**
 * A CLU exception on its way from a {@code signal} or {@code exit} statement to its handler.
 *
 * <p>It carries no stack trace. {@link #owner} identifies the routine activation that raised
 * it: a routine passes on only its own exceptions; an exception of an invoked routine that is
 * not handled becomes {@code failure(name)}.
 */
public final class CluSignal extends RuntimeException {

    private static final long serialVersionUID = 1L;
    private static final Object[] NO_ARGS = new Object[0];

    public final String name;
    /** The exception results, primitive values boxed as {@link Long}. */
    public final transient Object[] args;
    /** The activation that raised the exception; {@code null} for a built-in operation. */
    public transient Object owner;

    public CluSignal(String name) {
        this(name, NO_ARGS);
    }

    public CluSignal(String name, Object... args) {
        super(name, null, false, false);
        this.name = name;
        this.args = args;
    }

    public static CluSignal failure(String message) {
        return new CluSignal("failure", message);
    }

    /**
     * Initializes this class. The handlers for a stack overflow create a {@code failure}; if
     * that were the first use of the class, its initialization would run on the nearly full
     * stack and fail. Called before a program starts.
     */
    public static void preload() {
        failure("stack overflow");
    }

    /**
     * The exception results for a handler that declares {@code expected} variables.
     *
     * @throws CluSignal {@code failure} if the exception has a different number of results
     */
    public Object[] results(int expected) {
        if (args.length != expected) {
            throw failure("exception " + name + " has " + args.length + " results, the handler expects " + expected);
        }
        return args;
    }

    public boolean isFailure() {
        return name.equals("failure");
    }

    /** The text after {@code failure: } when the exception ends the program. */
    public String failureText() {
        return isFailure() && args.length == 1 && args[0] instanceof String s ? s : name;
    }
}
