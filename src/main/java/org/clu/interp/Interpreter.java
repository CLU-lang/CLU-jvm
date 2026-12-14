package org.clu.interp;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

import org.clu.LanguageOptions;
import org.clu.rt.CluRoutine;
import org.clu.rt.CluSignal;
import org.clu.rt.ProgramExit;
import org.clu.rt.World;
import org.clu.sema.Analysis;
import org.clu.sema.Library;
import org.clu.sema.Program;
import org.clu.sema.Symbol;
import org.clu.sema.Type;
import org.clu.sema.TypeArg;

/**
 * Runs an analyzed program.
 *
 * <p>A routine is translated when it is first invoked, once for every combination of actual
 * parameters of the routine and of its cluster.
 */
public final class Interpreter {

    /** The exit status of a program that ends with an unhandled exception. */
    public static final int EXIT_FAILURE = 255;

    private final Analysis program;
    private final World world;
    private final Builtins builtins;
    /** The analysis that holds the tables for a routine or cluster. */
    private final Map<Symbol, Analysis> analyses = new IdentityHashMap<>();
    private final Map<List<Object>, UserRoutine> routines = new HashMap<>();
    /** The objects of routine instances that another back end runs, if it runs them. */
    private final Map<List<Object>, CluRoutine> compiled = new HashMap<>();
    private RoutineFactory factory;

    /** Makes the objects of routine instances written in CLU that another back end runs. */
    @FunctionalInterface
    public interface RoutineFactory {

        /** The object of the instance of {@code routine} with these actual parameters. */
        CluRoutine routine(Symbol.Routine routine, List<TypeArg> clusterArgs, List<TypeArg> routineArgs);
    }

    /**
     * Has the operations of this interpreter invoke routines written in CLU through objects
     * that another back end makes, so that every routine instance of the program, with its own
     * variables, exists once.
     */
    public void runCompiledRoutines(RoutineFactory factory) {
        this.factory = factory;
    }
    private final Map<List<Object>, ClusterInstance> clusters = new HashMap<>();

    /**
     * @param program a program of one unit, without errors
     */
    public Interpreter(Analysis program, World world, LanguageOptions options) {
        this(Program.of(program), world, options);
    }

    /**
     * @param program a program unit with its library units, without errors and with an
     *                implementation for every module
     */
    public Interpreter(Program program, World world, LanguageOptions options) {
        if (program.hasErrors()) {
            throw new IllegalArgumentException("the program has errors");
        }
        if (program.main() == null) {
            throw new IllegalArgumentException("there is no program unit");
        }
        if (!program.missingImplementations().isEmpty()) {
            throw new IllegalArgumentException("no implementation for: "
                    + String.join(", ", program.missingImplementations()));
        }
        this.program = program.main();
        this.world = world;
        this.builtins = new Builtins(this, world, options);
        for (Analysis a : program.units()) {
            register(a);
        }
        for (Analysis a : Library.get().sources()) {
            register(a);
        }
    }

    private void register(Analysis a) {
        for (Symbol.Routine r : a.routines()) {
            analyses.put(r, a);
        }
        for (Symbol.Cluster c : a.clusters()) {
            analyses.put(c, a);
        }
    }

    /** Whether the program defines the procedure {@code start_up}. */
    public static boolean hasStartUp(Analysis program) {
        return startUp(program) != null;
    }

    /** Whether the program unit defines the procedure {@code start_up}. */
    public static boolean hasStartUp(Program program) {
        return program.main() != null && hasStartUp(program.main());
    }

    private static Symbol.Routine startUp(Analysis program) {
        for (Symbol.Routine r : program.routines()) {
            if (r.owner() == null && r.name().equals("start_up") && !r.isIter() && r.params().isEmpty()
                    && r.signature().args().isEmpty()) {
                return r;
            }
        }
        return null;
    }

    /**
     * Runs {@code start_up}.
     *
     * @return the exit status: 0, or {@link #EXIT_FAILURE} after an unhandled exception
     */
    public int run() {
        Symbol.Routine start = startUp(program);
        if (start == null) {
            throw new IllegalStateException("the program has no procedure start_up");
        }
        try {
            instance(start, List.of(), List.of()).call(new Object[0]);
            world.flush();
            return 0;
        } catch (ProgramExit e) {
            world.flush();
            return e.status;
        } catch (CluSignal s) {
            world.output.flush();
            world.error.puts("failure: " + s.failureText() + "\n");
            world.flush();
            return EXIT_FAILURE;
        }
    }

    /**
     * Runs code of the program, such as compiled code that calls operations of this interpreter,
     * with the same handling of the end of the program as {@link #run()}.
     *
     * @return the exit status: 0, or {@link #EXIT_FAILURE} after an unhandled exception
     */
    public int execute(Runnable code) {
        try {
            code.run();
            world.flush();
            return 0;
        } catch (ProgramExit e) {
            world.flush();
            return e.status;
        } catch (CluSignal s) {
            world.output.flush();
            world.error.puts("failure: " + s.failureText() + "\n");
            world.flush();
            return EXIT_FAILURE;
        }
    }

    /**
     * An operation that is implemented in Java, for code that is compiled outside of this
     * interpreter.
     *
     * @param owner    the type the operation belongs to, without parameters of an enclosing
     *                 module; {@code null} for a library routine of no type
     * @param name     the name of the operation
     * @param typeArgs the actual parameters of the operation itself
     */
    public CluRoutine builtin(Type owner, String name, List<TypeArg> typeArgs) {
        if (owner == null) {
            return builtins.lookup(null, name, List.of());
        }
        return resolve(owner, name, null, typeArgs);
    }

    Builtins builtins() {
        return builtins;
    }

    /** Whether values of a type are kept as {@code long}: int, bool, char and real. */
    boolean isPrim(Type t) {
        if (t instanceof Type.ClusterType c && c.cluster().isLibrary()) {
            return switch (c.cluster().name()) {
                case "int_", "bool_", "char_", "real_" -> true;
                default -> false;
            };
        }
        return false;
    }

    /**
     * The routine {@code owner$name[typeArgs]}, or the routine {@code name[typeArgs]} that
     * belongs to no type.
     *
     * @param owner   a type without parameters of an enclosing module, or {@code null}
     * @param routine the definition, if the analysis has bound the reference to one
     */
    CluRoutine resolve(Type owner, String name, Symbol.Routine routine, List<TypeArg> typeArgs) {
        switch (owner) {
            case Type.ClusterType ct -> {
                Symbol.Routine r = routine != null ? routine : ct.cluster().routine(name);
                if (r == null) {
                    throw new IllegalStateException("no operation " + ct + "$" + name);
                }
                if (r.isSpecification()) {
                    return builtins.lookup(ct.cluster().name(), name, ct.args());
                }
                return routine(r, ct.args(), typeArgs);
            }
            case Type.SelectorType st -> {
                return builtins.selector(st, name);
            }
            case Type.ApplyType at -> {
                return builtins.apply(at, name);
            }
            case null -> {
                if (routine == null) {
                    throw new IllegalStateException("unbound routine " + name);
                }
                if (routine.isSpecification()) {
                    return builtins.lookup(null, name, List.of());
                }
                return routine(routine, List.of(), typeArgs);
            }
            default -> throw new IllegalStateException("type " + owner + " has no operations");
        }
    }

    /** The operation {@code name} of a library cluster without parameters. */
    CluRoutine libraryOperation(String cluster, String name) {
        Symbol.Cluster c = Library.get().cluster(cluster);
        if (c == null) {
            throw new IllegalStateException("the library has no cluster " + cluster);
        }
        return operation(new Type.ClusterType(c, List.of()), name);
    }

    /** The operation {@code type$name} without parameters of its own. */
    CluRoutine operation(Type type, String name) {
        return resolve(type, name, null, List.of());
    }

    /** The object of a routine instance written in CLU. */
    private CluRoutine routine(Symbol.Routine r, List<TypeArg> clusterArgs, List<TypeArg> routineArgs) {
        if (factory == null) {
            return instance(r, clusterArgs, routineArgs);
        }
        return compiled.computeIfAbsent(List.of(r, clusterArgs, routineArgs),
                k -> factory.routine(r, clusterArgs, routineArgs));
    }

    private UserRoutine instance(Symbol.Routine r, List<TypeArg> clusterArgs, List<TypeArg> routineArgs) {
        List<Object> key = List.of(r, clusterArgs, routineArgs);
        UserRoutine u = routines.get(key);
        if (u != null) {
            return u;
        }
        ClusterInstance ci = r.owner() == null ? null : cluster(r.owner(), clusterArgs);
        Map<Symbol.Param, TypeArg> bindings = new HashMap<>();
        if (ci != null) {
            bindings.putAll(ci.bindings);
        }
        List<Symbol.Param> params = r.params();
        for (int i = 0; i < params.size(); i++) {
            bindings.put(params.get(i), routineArgs.get(i));
        }
        Type rep = ci == null ? null : ci.rep;
        Type.ApplyType signature = (Type.ApplyType) Type.substitute(r.signature(), bindings, rep);
        int n = signature.args().size();
        int[] slots = new int[n];
        boolean[] prim = new boolean[n];
        int primCount = 0;
        int refCount = 0;
        for (int i = 0; i < n; i++) {
            prim[i] = isPrim(signature.args().get(i));
            slots[i] = prim[i] ? primCount++ : refCount++;
        }
        int results = r.isIter() ? 0 : signature.results().size();
        boolean resultPrim = results == 1 && isPrim(signature.results().get(0));
        StringBuilder name = new StringBuilder();
        if (r.owner() != null) {
            name.append(new Type.ClusterType(r.owner(), clusterArgs)).append('$');
        }
        name.append(r.name());
        if (!routineArgs.isEmpty()) {
            name.append('[').append(Type.join(routineArgs)).append(']');
        }
        u = new UserRoutine(this, r, bindings, ci, rep,
                new Nodes.Layout(slots, prim, primCount, refCount, results, resultPrim), name.toString());
        routines.put(key, u);
        return u;
    }

    private ClusterInstance cluster(Symbol.Cluster c, List<TypeArg> args) {
        List<Object> key = List.of(c, args);
        ClusterInstance ci = clusters.get(key);
        if (ci != null) {
            return ci;
        }
        Map<Symbol.Param, TypeArg> bindings = new HashMap<>();
        List<Symbol.Param> params = c.params();
        for (int i = 0; i < params.size(); i++) {
            bindings.put(params.get(i), args.get(i));
        }
        ci = new ClusterInstance(c, bindings);
        ci.rep = Type.substitute(c.rep(), bindings, null);
        clusters.put(key, ci);
        Lowerer lowerer = new Lowerer(this, analysis(c), bindings, ci.rep, ci, ci.owns);
        ci.init = lowerer.clusterOwns(c.node());
        ci.primCount = lowerer.primCount();
        ci.refCount = lowerer.refCount();
        return ci;
    }

    private Analysis analysis(Symbol symbol) {
        Analysis a = analyses.get(symbol);
        if (a == null) {
            throw new IllegalStateException("no analysis for " + symbol);
        }
        return a;
    }

    /** Translates a routine instance. */
    UserRoutine.Code lower(UserRoutine r) {
        Lowerer lowerer = new Lowerer(this, analysis(r.symbol), r.bindings, r.rep, r.cluster, r.owns);
        return lowerer.routine(r);
    }

    /** The routine instances created so far, for diagnostics. */
    List<String> instances() {
        List<String> names = new ArrayList<>();
        for (UserRoutine u : routines.values()) {
            names.add(u.name());
        }
        return names;
    }
}
