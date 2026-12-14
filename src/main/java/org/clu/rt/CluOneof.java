package org.clu.rt;

/**
 * A oneof or variant object: a tag and a value. The tag is the position of the selector name
 * in the sorted list of selectors. Only variant objects are ever changed.
 */
public final class CluOneof {

    public int tag;
    public Object value;

    public CluOneof(int tag, Object value) {
        this.tag = tag;
        this.value = value;
    }
}
