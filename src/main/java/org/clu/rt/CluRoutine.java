package org.clu.rt;

/**
 * A procedure or iterator object. Arguments and results are passed as objects; primitive
 * values (int, bool, char, real) are boxed as {@link Long}.
 */
public abstract class CluRoutine {

    /** Receives the values an iterator yields. */
    public abstract static class LoopBody {

        /**
         * Runs the loop body for one yielded item.
         *
         * @param values the yielded values; a single value is passed directly, several values
         *               as an {@code Object[]}, none as {@code null}
         * @return whether the iterator should go on
         */
        public abstract boolean yield(Object values);
    }

    /** A readable name, for messages. */
    public abstract String name();

    /**
     * Invokes a procedure.
     *
     * @return {@code null} if the procedure returns nothing, the result if it returns one value,
     *         an {@code Object[]} if it returns several
     */
    public Object call(Object[] args) {
        throw new IllegalStateException(name() + " is not a procedure");
    }

    /** Invokes an iterator. */
    public void iterate(Object[] args, LoopBody body) {
        throw new IllegalStateException(name() + " is not an iterator");
    }

    @Override
    public String toString() {
        return name();
    }
}
