package org.clu.sema;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.StringJoiner;
import java.util.TreeMap;
import java.util.TreeSet;

import org.clu.LanguageOptions;
import org.clu.ast.Definition;
import org.clu.ast.Name;
import org.clu.ast.Stmt;

/**
 * Writes the interface of a compilation unit: the headings of its modules, without bodies, in
 * the form of a specification file ({@code .spc}). Equates are expanded, so the text uses no
 * names but those of modules and built-in types. A cluster is written with the headings of the
 * operations it exports and with {@code rep = any}.
 *
 * <p>The text starts with a header of comment lines: the version of the format, the width of
 * {@code int} and a hash of the interface. The hash covers the modules with their parameters,
 * types and requirements. It does not depend on the order of the modules in the unit, on the
 * names of the arguments or on the layout.
 *
 * <p>For the units that the JVM implementation compiles ahead of time, the interface is written
 * with the representations of the clusters instead of {@code rep = any}: code compiled against
 * the interface passes values of a cluster type in the form of its representation. Their hash
 * covers the representations too.
 */
public final class InterfaceWriter {

    /** The version of the format, in the first line of the header. */
    public static final int VERSION = 1;

    private InterfaceWriter() {
    }

    /**
     * The interface of a unit.
     *
     * @param unit    a unit without errors
     * @param options the options the unit was analyzed with
     */
    public static String write(Analysis unit, LanguageOptions options) {
        return write(unit, options, false);
    }

    /**
     * The interface of a unit.
     *
     * @param unit    a unit without errors
     * @param options the options the unit was analyzed with
     * @param reps    whether the clusters are written with their representations
     */
    public static String write(Analysis unit, LanguageOptions options, boolean reps) {
        requireChecked(unit);
        StringBuilder b = new StringBuilder();
        b.append("% CLU interface ").append(VERSION).append('\n');
        b.append("% int-bits: ").append(options.intBits()).append('\n');
        b.append("% interface-hash: ").append(hash(unit, reps)).append('\n');
        for (Definition d : unit.parse().unit().definitions()) {
            switch (d) {
                case Definition.Routine r -> {
                    if (unit.symbol(r.name()) instanceof Symbol.Routine s) {
                        b.append('\n');
                        routine(b, s, "");
                    }
                }
                case Definition.Cluster c -> {
                    if (unit.symbol(c.name()) instanceof Symbol.Cluster s) {
                        b.append('\n');
                        cluster(b, s, reps);
                    }
                }
                default -> {
                }
            }
        }
        return b.toString();
    }

    /** The hash of the interface of a unit: {@code sha256:} and 64 hexadecimal digits. */
    public static String hash(Analysis unit) {
        return hash(unit, false);
    }

    /**
     * The hash of the interface of a unit, with the representations of its clusters if
     * {@code reps} is set.
     */
    public static String hash(Analysis unit, boolean reps) {
        requireChecked(unit);
        // One entry for each module, sorted by name.
        TreeMap<String, String> modules = new TreeMap<>();
        for (Symbol.Routine r : unit.routines()) {
            if (r.owner() == null) {
                modules.put(r.name(), r.name() + " = " + canonical(r) + "\n");
            }
        }
        for (Symbol.Cluster c : unit.clusters()) {
            StringBuilder b = new StringBuilder();
            TreeSet<String> exported = exported(c);
            b.append(c.name()).append(" = cluster").append(parameters(c.params)).append(" is ")
                    .append(String.join(", ", exported)).append(requirements(c.requirements, " ")).append('\n');
            if (reps) {
                b.append("  rep = ").append(c.rep()).append('\n');
            }
            for (String name : exported) {
                Symbol.Routine r = c.routine(name);
                if (r != null) {
                    b.append("  ").append(name).append(" = ").append(canonical(r)).append('\n');
                }
            }
            modules.put(c.name(), b.toString());
        }
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (String text : modules.values()) {
                digest.update(text.getBytes(StandardCharsets.UTF_8));
            }
            return "sha256:" + HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void requireChecked(Analysis unit) {
        if (unit.hasErrors()) {
            throw new IllegalArgumentException("the unit has errors");
        }
    }

    /** A routine for the hash: parameters, type and requirements, without the names of the arguments. */
    private static String canonical(Symbol.Routine r) {
        return parameters(r.params).stripLeading() + (r.params.isEmpty() ? "" : " ") + r.signature()
                + requirements(r.requirements, " ");
    }

    private static TreeSet<String> exported(Symbol.Cluster c) {
        TreeSet<String> names = new TreeSet<>();
        for (Name n : c.node().operations()) {
            names.add(n.text());
        }
        return names;
    }

    private static void cluster(StringBuilder b, Symbol.Cluster c, boolean reps) {
        StringJoiner operations = new StringJoiner(", ");
        List<Symbol.Routine> exported = new ArrayList<>();
        for (Name n : c.node().operations()) {
            operations.add(n.text());
            if (c.routine(n.text()) != null) {
                exported.add(c.routine(n.text()));
            }
        }
        b.append(c.name()).append(" = cluster").append(parameters(c.params)).append(" is ").append(operations)
                .append(requirements(c.requirements, "\n            ")).append('\n');
        b.append("    rep = ").append(reps ? c.rep().toString() : "any").append('\n');
        for (Symbol.Routine r : exported) {
            routine(b, r, "    ");
        }
        b.append("    end ").append(c.name()).append('\n');
    }

    private static void routine(StringBuilder b, Symbol.Routine r, String indent) {
        Type.ApplyType type = r.signature();
        b.append(indent).append(r.name()).append(" = ").append(r.isIter() ? "iter" : "proc")
                .append(parameters(r.params)).append(" (");
        int i = 0;
        for (Stmt.Decl d : r.node().arguments()) {
            for (Name n : d.names()) {
                b.append(i == 0 ? "" : ", ").append(n.text()).append(": ").append(type.args().get(i));
                i++;
            }
        }
        b.append(')');
        if (!type.results().isEmpty()) {
            b.append(r.isIter() ? " yields (" : " returns (").append(Type.join(type.results())).append(')');
        }
        if (!type.signals().isEmpty()) {
            StringJoiner j = new StringJoiner(", ", " signals (", ")");
            for (Type.Signal s : type.signals()) {
                j.add(s.types().isEmpty() ? s.name() : s.name() + "(" + Type.join(s.types()) + ")");
            }
            b.append(j);
        }
        b.append(requirements(r.requirements, "\n" + indent + "            ")).append('\n');
        b.append(indent).append("    end ").append(r.name()).append('\n');
    }

    /** The parameters of a module with a blank in front, {@code " [t: type, n: int]"}, or nothing. */
    private static String parameters(List<Symbol.Param> params) {
        if (params.isEmpty()) {
            return "";
        }
        StringJoiner j = new StringJoiner(", ", " [", "]");
        for (Symbol.Param p : params) {
            j.add(p.name() + ": " + p.type());
        }
        return j.toString();
    }

    /** A where clause after {@code separator}, with one restriction for each operation, sorted; or nothing. */
    private static String requirements(List<Checker.Requirement> requirements, String separator) {
        if (requirements == null || requirements.isEmpty()) {
            return "";
        }
        TreeSet<String> restrictions = new TreeSet<>();
        for (Checker.Requirement q : requirements) {
            restrictions.add(q.param().name() + " has " + q.operation() + ": " + q.type());
        }
        return separator + "where " + String.join(", ", restrictions);
    }
}
