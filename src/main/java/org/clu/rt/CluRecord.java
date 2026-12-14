package org.clu.rt;

/**
 * A record or struct object. The fields are in the order of the selector names; primitive
 * values are boxed as {@link Long}.
 */
public final class CluRecord {

    public final Object[] fields;

    public CluRecord(Object[] fields) {
        this.fields = fields;
    }
}
