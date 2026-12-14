package org.clu.jvm;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;

import org.clu.ir.Ir;
import org.clu.sema.Symbol;
import org.clu.sema.Type;
import org.clu.sema.TypeArg;

/**
 * Canonical keys of the classes the back end generates, and the class names made from them.
 *
 * <p>A key names a routine instance completely: whether the routine belongs to the library or to
 * the program, its cluster and name, and all actual parameters. The class name is the key with
 * every character that is not a lower-case letter, a digit or an underscore escaped, so the
 * mapping is injective and the names stay distinct on file systems that ignore case. Keys that
 * would give a name longer than {@value #MAX_LENGTH} characters are replaced by a hash.
 */
public final class Names {

    /** The package of the classes of routine instances. */
    public static final String INSTANCE_PACKAGE = "clu.i.";
    private static final int MAX_LENGTH = 200;

    private Names() {
    }

    /**
     * The key of a routine instance.
     *
     * @param isLibrary whether the routine belongs to the library
     */
    public static String key(Ir.Instance instance, boolean isLibrary) {
        StringBuilder b = new StringBuilder(isLibrary ? "l." : "u.");
        Symbol.Routine r = instance.routine();
        if (r.owner() != null) {
            b.append(r.owner().name());
            args(b, instance.clusterArgs());
            b.append('$');
        }
        b.append(r.name());
        args(b, instance.routineArgs());
        return b.toString();
    }

    /**
     * The key of a cluster instance, the home of the cluster's own variables.
     *
     * @param isLibrary whether the cluster belongs to the library
     */
    public static String clusterKey(org.clu.sema.Symbol.Cluster cluster, List<TypeArg> args, boolean isLibrary) {
        StringBuilder b = new StringBuilder(isLibrary ? "l." : "u.");
        b.append(cluster.name());
        args(b, args);
        return b.toString();
    }

    /**
     * The key of an operation implemented in Java: its type in canonical form ({@code -} for a
     * routine of no type), its name and its own actual parameters.
     */
    public static String builtinKey(Type owner, String name, List<TypeArg> typeArgs) {
        StringBuilder b = new StringBuilder("j.");
        if (owner == null) {
            b.append('-');
        } else {
            type(b, owner);
        }
        b.append('$').append(name);
        args(b, typeArgs);
        return b.toString();
    }

    private static void args(StringBuilder b, List<TypeArg> args) {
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
    private static void type(StringBuilder b, Type t) {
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

    /** The binary name of the class for a key. */
    public static String className(String key) {
        StringBuilder b = new StringBuilder(INSTANCE_PACKAGE);
        for (int i = 0; i < key.length(); i++) {
            char c = key.charAt(i);
            if (c >= 'a' && c <= 'z' || c >= '0' && c <= '9' || c == '_') {
                b.append(c);
            } else if (c >= 'A' && c <= 'Z') {
                b.append('^').append((char) (c - 'A' + 'a'));
            } else if (c < 256) {
                b.append('$').append(HexFormat.of().toHexDigits((byte) c));
            } else {
                b.append("$u").append(HexFormat.of().toHexDigits(c));
            }
        }
        if (b.length() - INSTANCE_PACKAGE.length() <= MAX_LENGTH) {
            return b.toString();
        }
        return INSTANCE_PACKAGE + "h" + hash(key);
    }

    /** A 128-bit hash of a key, in hexadecimal. */
    private static String hash(String key) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest, 0, 16);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
