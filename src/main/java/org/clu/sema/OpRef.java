package org.clu.sema;

import java.util.List;

/**
 * A reference to a routine, with all parameters bound.
 *
 * @param owner    the type the operation belongs to, as in {@code owner$name}; {@code null} for
 *                 a routine that is not an operation of a type
 * @param name     the routine or operation name
 * @param routine  the routine definition; {@code null} for an operation that has none: the
 *                 operations of selector types and routine types, and the operations a type
 *                 parameter is required to have
 * @param typeArgs the actual parameters of the routine itself (not those of its cluster)
 * @param type     the type of the routine as seen by the caller
 */
public record OpRef(Type owner, String name, Symbol.Routine routine, List<TypeArg> typeArgs,
        Type.ApplyType type) {

    public OpRef {
        typeArgs = List.copyOf(typeArgs);
    }

    @Override
    public String toString() {
        String params = typeArgs.isEmpty() ? "" : "[" + Type.join(typeArgs) + "]";
        return (owner == null ? "" : owner + "$") + name + params;
    }
}
