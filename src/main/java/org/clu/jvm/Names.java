package org.clu.jvm;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;

import org.clu.ir.Ir;
import org.clu.ir.TypeKeys;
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
            TypeKeys.args(b, instance.clusterArgs());
            b.append('$');
        }
        b.append(r.name());
        TypeKeys.args(b, instance.routineArgs());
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
        TypeKeys.args(b, args);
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
            TypeKeys.type(b, owner);
        }
        b.append('$').append(name);
        TypeKeys.args(b, typeArgs);
        return b.toString();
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

    /**
     * The key of a class name, or {@code null} if the name is a hash of its key or not the name
     * of a class of a key.
     */
    public static String key(String className) {
        if (!className.startsWith(INSTANCE_PACKAGE) || isHashed(className)) {
            return null;
        }
        StringBuilder b = new StringBuilder();
        String s = className.substring(INSTANCE_PACKAGE.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '^' && i + 1 < s.length()) {
                b.append((char) (s.charAt(++i) - 'a' + 'A'));
            } else if (c == '$' && i + 1 < s.length() && s.charAt(i + 1) == 'u' && i + 5 < s.length()) {
                b.append((char) Integer.parseInt(s.substring(i + 2, i + 6), 16));
                i += 5;
            } else if (c == '$' && i + 2 < s.length()) {
                b.append((char) Integer.parseInt(s.substring(i + 1, i + 3), 16));
                i += 2;
            } else {
                b.append(c);
            }
        }
        return b.toString();
    }

    /** Whether a class name is a hash of its key, which cannot be read back from the name. */
    public static boolean isHashed(String className) {
        return className.length() == INSTANCE_PACKAGE.length() + 33 && className.startsWith(INSTANCE_PACKAGE + "h")
                && className.indexOf('$') < 0;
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
