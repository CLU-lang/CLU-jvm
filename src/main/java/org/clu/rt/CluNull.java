package org.clu.rt;

/** The single object of type {@code null}. */
public final class CluNull {

    public static final CluNull NIL = new CluNull();

    private CluNull() {
    }

    @Override
    public String toString() {
        return "nil";
    }
}
