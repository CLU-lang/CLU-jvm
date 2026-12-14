package org.clu.ir;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.clu.LanguageOptions;
import org.clu.sema.Analysis;
import org.clu.sema.Library;
import org.clu.sema.Program;
import org.clu.sema.Symbol;
import org.clu.sema.Type;
import org.clu.sema.TypeArg;

/**
 * What the back end needs to know about a whole program: the analysis that holds the tables of
 * each routine and cluster, which modules belong to the library, and how values of each type are
 * represented.
 */
public final class ProgramIndex {

    private final Program program;
    private final LanguageOptions options;
    private final Map<Symbol, Analysis> analyses = new IdentityHashMap<>();
    private final Set<Symbol> library = Collections.newSetFromMap(new IdentityHashMap<>());
    /** The routines and clusters of the specifications of the library, which are implemented in Java. */
    private final Set<Symbol> java = Collections.newSetFromMap(new IdentityHashMap<>());
    /** The top-level routines and clusters of the units of the program, by name. */
    private final Map<String, Symbol> modules = new java.util.HashMap<>();

    /**
     * @param program a program unit with its library units, without errors and with an
     *                implementation for every module
     */
    public ProgramIndex(Program program, LanguageOptions options) {
        this.program = program;
        this.options = options;
        for (Analysis a : program.units()) {
            register(a, false, false);
            for (Symbol.Routine r : a.routines()) {
                if (r.owner() == null) {
                    modules.merge(r.name(), r, ProgramIndex::implementation);
                }
            }
            for (Symbol.Cluster c : a.clusters()) {
                modules.merge(c.name(), c, ProgramIndex::implementation);
            }
        }
        for (Analysis a : library().sources()) {
            register(a, true, false);
        }
        for (Analysis a : library().specifications()) {
            register(a, true, true);
        }
    }

    /** Of a module and its interface, the module. */
    private static Symbol implementation(Symbol a, Symbol b) {
        return isInterface(a) ? b : a;
    }

    private static boolean isInterface(Symbol s) {
        return s instanceof Symbol.Routine r ? r.isSpecification()
                : s instanceof Symbol.Cluster c && c.isSpecification();
    }

    private void register(Analysis a, boolean isLibrary, boolean isJava) {
        for (Symbol.Routine r : a.routines()) {
            analyses.put(r, a);
            if (isLibrary) {
                library.add(r);
            }
            if (isJava) {
                java.add(r);
            }
        }
        for (Symbol.Cluster c : a.clusters()) {
            analyses.put(c, a);
            if (isLibrary) {
                library.add(c);
            }
            if (isJava) {
                java.add(c);
            }
        }
    }

    /**
     * Whether a routine is implemented in Java: one of the specifications of the library. A
     * routine of an interface unit is implemented in CLU, by a unit compiled before.
     */
    public boolean isJava(Symbol.Routine r) {
        return r.isSpecification() && (java.contains(r) || r.owner() != null && java.contains(r.owner()));
    }

    /** Whether a cluster is a type of the library implemented in Java. */
    public boolean isJava(Symbol.Cluster c) {
        return c.isSpecification() && java.contains(c);
    }

    /**
     * Whether the body of a routine is part of this program: it is written in CLU, and its unit
     * was analyzed from source, not read as an interface.
     */
    public boolean hasBody(Symbol.Routine r) {
        return !r.isSpecification();
    }

    /**
     * The top-level routine or cluster of the units of the program with this name, or
     * {@code null}. Of a module with an interface and an implementation it is the implementation.
     */
    public Symbol module(String name) {
        return modules.get(name);
    }

    /** The cluster of the library with this type name ({@code int} for {@code int_}), or {@code null}. */
    public Symbol.Cluster libraryCluster(String typeName) {
        Symbol.Cluster c = library().cluster(typeName + "_");
        if (c != null && c.typeName().equals(typeName)) {
            return c;
        }
        return library().cluster(typeName);
    }

    /** The routine of the library with this name that is not an operation of a type, or {@code null}. */
    public Symbol.Routine libraryRoutine(String name) {
        return library().routine(name);
    }

    /** The form of the library the program was analyzed with. */
    public Library library() {
        return program.library();
    }

    public Program program() {
        return program;
    }

    public LanguageOptions options() {
        return options;
    }

    /** The analysis that holds the tables of a routine or cluster written in CLU. */
    public Analysis analysis(Symbol symbol) {
        Analysis a = analyses.get(symbol);
        if (a == null) {
            throw new IllegalStateException("no analysis for " + symbol);
        }
        return a;
    }

    /** Whether a routine or cluster written in CLU belongs to the library. */
    public boolean isLibrary(Symbol symbol) {
        return library.contains(symbol);
    }

    /** The procedure {@code start_up} of the program unit, or {@code null}. */
    public Symbol.Routine startUp() {
        if (program.main() == null) {
            return null;
        }
        for (Symbol.Routine r : program.main().routines()) {
            if (r.owner() == null && r.name().equals("start_up") && !r.isIter() && r.params().isEmpty()
                    && r.signature().args().isEmpty()) {
                return r;
            }
        }
        return null;
    }

    /** How values of a type without type parameters are represented. */
    public Ir.Kind kind(Type type) {
        return kind(type, 0);
    }

    private Ir.Kind kind(Type type, int depth) {
        if (type instanceof Type.ClusterType ct) {
            Symbol.Cluster c = ct.cluster();
            if (isJava(c)) {
                return switch (c.name()) {
                    case "int_" -> options.intBits() == 64 ? Ir.Kind.LONG : Ir.Kind.INT;
                    case "bool_" -> Ir.Kind.BOOL;
                    case "char_" -> Ir.Kind.CHAR;
                    case "real_" -> Ir.Kind.REAL;
                    default -> Ir.Kind.REF;
                };
            }
            if (c.rep() == null || depth > 32) {
                return Ir.Kind.REF;
            }
            // a cluster value is its representation
            return kind(rep(ct), depth + 1);
        }
        return Ir.Kind.REF;
    }

    /**
     * Whether an array or sequence with elements of this type stores them as {@code long}: the
     * types int, bool, char and real themselves, as in the interpreter, whose objects the back
     * end shares. Elements of other types, including clusters represented by one of these, are
     * stored as objects, with primitive values boxed as {@code Long}.
     */
    public static boolean primStorage(Type type) {
        if (type instanceof Type.ClusterType c && c.cluster().isLibrary()) {
            return switch (c.cluster().name()) {
                case "int_", "bool_", "char_", "real_" -> true;
                default -> false;
            };
        }
        return false;
    }

    /** The representation of a cluster type, with the actual parameters of the type. */
    public static Type rep(Type.ClusterType ct) {
        return Type.substitute(ct.cluster().rep(), bindings(ct.cluster().params(), ct.args()), null);
    }

    /** Binds parameters to actual parameters. */
    public static Map<Symbol.Param, TypeArg> bindings(List<Symbol.Param> params, List<TypeArg> args) {
        Map<Symbol.Param, TypeArg> map = new java.util.HashMap<>();
        for (int i = 0; i < params.size(); i++) {
            map.put(params.get(i), args.get(i));
        }
        return map;
    }
}
