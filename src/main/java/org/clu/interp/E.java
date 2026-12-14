package org.clu.interp;

/**
 * An executable expression.
 *
 * <p>Every expression can be asked for its value in two forms. Values of the types int, bool,
 * char and real are {@code long}s (bool as 0 or 1, char as its code, real as its bit pattern)
 * and are boxed as {@link Long} when an object is needed. Which form to ask for follows from
 * the static type the consumer expects; an expression of another type must not be asked for a
 * {@code long}.
 */
abstract class E {

    abstract Object exec(Frame f);

    abstract long execL(Frame f);

    /** An expression that computes a {@code long}. */
    abstract static class Prim extends E {

        @Override
        final Object exec(Frame f) {
            return execL(f);
        }
    }

    /** An expression that computes an object, possibly a boxed {@code long}. */
    abstract static class Ref extends E {

        @Override
        final long execL(Frame f) {
            return (Long) exec(f);
        }
    }
}
