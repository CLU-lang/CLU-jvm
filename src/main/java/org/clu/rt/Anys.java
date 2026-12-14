package org.clu.rt;

/**
 * Objects of type {@code any} for the generated code: a value with the canonical text of the
 * type it had (see {@code org.clu.ir.TypeKeys}).
 */
public final class Anys {

    private Anys() {
    }

    /** Converts a value, boxed the interpreter's way, to type {@code any}. */
    public static CluAny make(String type, Object value) {
        return new CluAny(type, value);
    }

    /**
     * {@code force[t](a)}: the value of {@code a}, boxed the interpreter's way, if {@code a} was
     * converted from type {@code t}.
     *
     * @throws CluSignal {@code wrong_type} otherwise
     */
    public static Object force(CluAny a, String type) {
        if (a.type().equals(type)) {
            return a.value();
        }
        throw new CluSignal("wrong_type");
    }
}
