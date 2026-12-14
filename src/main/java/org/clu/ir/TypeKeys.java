package org.clu.ir;

import java.util.List;

import org.clu.sema.Type;
import org.clu.sema.TypeArg;

/**
 * The canonical text of a type, as the keys of generated classes and the type descriptors of
 * {@code any} objects use it. Two types are the same if and only if their texts are equal, in
 * every unit of a program.
 */
public final class TypeKeys {

    private TypeKeys() {
    }

    /** The canonical text of a type without parameters of an enclosing module. */
    public static String of(Type t) {
        StringBuilder b = new StringBuilder();
        type(b, t);
        return b.toString();
    }

    /** Appends the actual parameters in brackets, or nothing if there are none. */
    public static void args(StringBuilder b, List<TypeArg> args) {
        if (args.isEmpty()) {
            return;
        }
        b.append('[');
        for (int i = 0; i < args.size(); i++) {
            if (i > 0) {
                b.append(',');
            }
            arg(b, args.get(i));
        }
        b.append(']');
    }

    private static void arg(StringBuilder b, TypeArg arg) {
        switch (arg) {
            case Type t -> type(b, t);
            case TypeArg.Const c -> {
                switch (c.value()) {
                    case String s -> b.append('"').append(s.replace("\\", "\\\\").replace("\"", "\\\"")).append('"');
                    case Character ch -> b.append('\'').append(ch).append('\'');
                    default -> b.append(c.value());
                }
            }
            case TypeArg.ParamConst p -> throw new IllegalStateException("unbound parameter " + p);
        }
    }

    /**
     * The canonical form of a type. Library clusters appear with their type name, clusters of
     * the program with a {@code @} before it, so that a cluster of the program that hides one of
     * the library gives a different key.
     */
    public static void type(StringBuilder b, Type t) {
        switch (t) {
            case Type.ClusterType ct -> {
                if (!ct.cluster().isLibrary()) {
                    b.append('@');
                }
                b.append(ct.cluster().typeName());
                args(b, ct.args());
            }
            case Type.SelectorType st -> {
                b.append(st.kind().spelling()).append('[');
                for (int i = 0; i < st.fields().size(); i++) {
                    if (i > 0) {
                        b.append(',');
                    }
                    b.append(st.fields().get(i).name()).append(':');
                    type(b, st.fields().get(i).type());
                }
                b.append(']');
            }
            case Type.ApplyType at -> {
                b.append(at.isIter() ? "itertype(" : "proctype(");
                types(b, at.args());
                b.append(")(");
                types(b, at.results());
                b.append(")(");
                for (int i = 0; i < at.signals().size(); i++) {
                    if (i > 0) {
                        b.append(',');
                    }
                    b.append(at.signals().get(i).name()).append('(');
                    types(b, at.signals().get(i).types());
                    b.append(')');
                }
                b.append(')');
            }
            case Type.Special s -> b.append(s);
            case Type.ParamType p -> throw new IllegalStateException("unbound parameter " + p);
        }
    }

    private static void types(StringBuilder b, List<Type> types) {
        for (int i = 0; i < types.size(); i++) {
            if (i > 0) {
                b.append(',');
            }
            type(b, types.get(i));
        }
    }
}
