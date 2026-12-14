package org.clu.rt;

/**
 * An object of type {@code any}: a value together with the type it had when it was converted.
 *
 * @param type  the type, an {@code org.clu.sema.Type} without type parameters
 * @param value the value
 */
public record CluAny(Object type, Object value) {
}
