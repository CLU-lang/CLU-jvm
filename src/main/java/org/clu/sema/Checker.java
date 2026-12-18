package org.clu.sema;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.clu.ast.BinaryOp;
import org.clu.ast.CompilationUnit;
import org.clu.ast.Definition;
import org.clu.ast.Equate;
import org.clu.ast.Expr;
import org.clu.ast.Name;
import org.clu.ast.Node;
import org.clu.ast.Stmt;
import org.clu.ast.TypeSpec;
import org.clu.LanguageOptions;
import org.clu.diag.Diagnostic;
import org.clu.parse.ParseResult;
import org.clu.parse.Parser;
import org.clu.sema.Symbol.Variable.Storage;
import org.clu.sema.Type.ApplyType;
import org.clu.sema.Type.ClusterType;
import org.clu.sema.Type.ParamType;
import org.clu.sema.Type.SelectorType;
import org.clu.source.SourceResolver;
import org.clu.source.SourceText;
import org.clu.source.Span;

/**
 * Resolves names, checks types and finds the operations behind syntactic sugar.
 *
 * <p>The rules, in short:
 * <ul>
 * <li>Modules and top-level equates are visible everywhere. Inside a cluster its parameters,
 * equates, own variables and routines are visible; inside a routine its parameters, arguments,
 * equates and variables. A variable is visible from its declaration to the end of its body. A
 * declaration may not reuse a name that is visible in an enclosing scope of the same module or
 * that is a top-level equate; it may hide a top-level module.</li>
 * <li>A routine of a cluster that is not listed after {@code is} can only be called by its
 * plain name inside the cluster.</li>
 * <li>A value can be assigned to a variable of the same type or of type {@code any}. There are
 * no other conversions.</li>
 * <li>{@code a + b} is {@code T$add(a, b)} where {@code T} is the type of {@code a};
 * {@code a[i]} is {@code T$fetch(a, i)}; {@code r.x} is {@code T$get_x(r)}; and so on.</li>
 * <li>In the heading of a cluster operation {@code cvt} is the abstract type for the caller and
 * the representation type inside the operation.</li>
 * </ul>
 */
final class Checker {

    /**
     * An operation that an actual parameter must have.
     *
     * @param param     the restricted parameter
     * @param operation the operation name
     * @param type      the required type of the operation, in terms of the formal parameters
     */
    record Requirement(Symbol.Param param, String operation, ApplyType type) {
    }

    private static final int MAX_RESTRICTION_DEPTH = 12;

    private final Analysis out;
    private final Scope global;
    /**
     * The scope of the top-level equates of the unit. It is local to the unit, as the equates of
     * one compilation unit are not visible in another; only the equates of the library
     * specifications are in the global scope.
     */
    private final Scope file;
    /** The names of the modules that this unit has entered into the global scope. */
    private final Set<String> modules = new HashSet<>();
    /**
     * The modules of an interface unit that another unit implements, with their
     * implementations. They are not in the global scope: every use of the name refers to the
     * implementation, and the interface is only compared with it.
     */
    private final Map<Symbol, Symbol> implemented = new LinkedHashMap<>();
    private final boolean library;
    private final boolean spec;

    // the context of what is being checked
    private Symbol.Cluster cluster;
    private Symbol.Routine routine;
    private Scope scope;
    private Map<Symbol.Param, Map<String, ApplyType>> constraints = new HashMap<>();
    /**
     * The actual parameters of the instance an expression of a debugger is checked for, or
     * {@code null}: the parameters of the module stand for these types and constants.
     */
    private Map<Symbol.Param, TypeArg> instance;
    private int loopDepth;
    private int restrictionDepth;
    /** Whether the module being checked follows a {@code # extend} directive. */
    private boolean extended;
    /** The text being checked if it is an include file, {@code null} for the analyzed text. */
    private SourceText source;

    // include files: the analyzed text, how to find and parse included files, their equates
    private SourceText unitSource;
    private SourceResolver resolver = SourceResolver.NONE;
    private LanguageOptions options = LanguageOptions.DEFAULT;
    private final List<Equate> included = new ArrayList<>();
    /** The evaluation of equates as constants; made when first needed, with the options. */
    private Constants constants;

    /**
     * The except and resignal statements around the statement being checked, innermost first.
     * Every exception that an invocation can signal, and every exit, is passed to them as in
     * PCLU: the innermost when arm that names it catches it, else an others arm or a resignal.
     */
    private Deque<Frame> handlers = new ArrayDeque<>();

    /**
     * An exception or exit that reaches a handler; {@code at} is {@code null} for failure. The
     * {@code source} is the operation that signals it, the exit statement, or {@code null}.
     */
    private record Raised(String name, List<Type> types, boolean exit, Span at, Object source) {
    }

    /** An except or resignal statement, with what its when arms catch. */
    private static final class Frame {
        final Stmt node;
        final Map<Stmt.Handler, List<Raised>> caught = new HashMap<>();

        Frame(Stmt node) {
            this.node = node;
        }
    }

    /**
     * Whether the names of the module being checked are tracked. In a top-level module (a
     * routine, or a cluster with all its operations) a name may not stand for a top-level
     * routine, cluster or type in one place and for a local variable or equate in another.
     */
    private boolean trackNames;
    /** The first use of each name that stands for a top-level routine, cluster or type. */
    private Map<String, Name> externalUses = new HashMap<>();
    /** The names declared locally so far, with the arguments of all routines of the module. */
    private Set<String> localNames = new HashSet<>();

    /**
     * @param library whether the unit belongs to the library
     * @param spec    whether the routines of the unit are specifications without bodies
     */
    Checker(Analysis out, Scope global, boolean library, boolean spec) {
        this.out = out;
        this.global = global;
        this.file = library && spec ? global : new Scope(global, Scope.Level.GLOBAL);
        this.library = library;
        this.spec = spec;
        this.scope = file;
    }

    /**
     * Lets the unit include files: {@code # include} directives in {@code unit} are resolved with
     * {@code resolver} and parsed with {@code options}.
     */
    void allowIncludes(SourceText unit, SourceResolver resolver, LanguageOptions options) {
        this.unitSource = unit;
        this.resolver = resolver;
        this.options = options;
    }

    /** The language options of the unit, for a unit that includes no files. */
    void options(LanguageOptions options) {
        this.options = options;
    }

    // ---------------------------------------------------------------- diagnostics and tables

    private void error(Span span, String message) {
        Diagnostic d = Diagnostic.error(span, message);
        out.diagnostics.add(source == null ? d : d.in(source));
    }

    private void warning(Span span, String message) {
        Diagnostic d = Diagnostic.warning(span, message);
        out.diagnostics.add(source == null ? d : d.in(source));
    }

    private void record(Name name, Symbol symbol) {
        out.symbols.put(name, symbol);
    }

    private Den record(Expr e, Den den) {
        out.denotations.put(e, den);
        return den;
    }

    // ---------------------------------------------------------------- built-in types

    private Symbol.Cluster builtin(String name) {
        Symbol s = global.lookup(name);
        if (s instanceof Symbol.Cluster c && (c.isLibrary() || library)) {
            return c;
        }
        // The specification cluster is hidden only if the library is broken.
        for (Scope sc = global; sc != null; sc = sc.parent) {
            if (sc.local(name) instanceof Symbol.Cluster c) {
                return c;
            }
        }
        throw new IllegalStateException("library has no cluster " + name);
    }

    private Type simple(String cluster) {
        return new ClusterType(builtin(cluster), List.of());
    }

    Type intType() {
        return simple("int_");
    }

    Type boolType() {
        return simple("bool_");
    }

    Type stringType() {
        return simple("string_");
    }

    private static boolean isBuiltin(Type t, String cluster) {
        return t instanceof ClusterType c && c.cluster().isLibrary() && c.cluster().name().equals(cluster);
    }

    // ---------------------------------------------------------------- collecting definitions

    /** Enters the definitions of a unit into the global scope and creates their symbols. */
    void collect(CompilationUnit unit) {
        boolean extend = false;
        for (Definition d : unit.definitions()) {
            switch (d) {
                case Definition.Routine r -> {
                    Symbol.Routine symbol = new Symbol.Routine(r, null);
                    symbol.unit = out.parse().source();
                    symbol.extended = extend;
                    declareModule(symbol);
                    setUp(symbol, file);
                }
                case Definition.Cluster c -> {
                    Symbol.Cluster symbol = new Symbol.Cluster(c, library);
                    symbol.unit = out.parse().source();
                    symbol.extended = extend;
                    symbol.spec = spec;
                    declareModule(symbol);
                    setUp(symbol);
                }
                case Equate e -> declareFile(new Symbol.Constant(e, file));
                case Definition.Directive dir -> {
                    switch (dir.name().text()) {
                        case "extend" -> extend = true;
                        case "normal" -> extend = false;
                        case "include" -> include(dir);
                        default -> {
                        }
                    }
                }
            }
        }
    }

    /**
     * Brings in the equates of an include file. As in the reference compiler, the file may
     * contain nothing but equates, which belong to the file scope of the including unit.
     */
    private void include(Definition.Directive dir) {
        if (dir.argument() == null) {
            return; // reported by the parser
        }
        if (unitSource == null) {
            error(dir.span(), "# include is not possible here");
            return;
        }
        SourceText text;
        try {
            text = resolver.resolve(unitSource, dir.argument());
        } catch (java.io.IOException e) {
            String why = e instanceof java.nio.file.NoSuchFileException ? "no such file" : e.getMessage();
            error(dir.span(), "cannot open include file " + dir.argument() + ": " + why);
            return;
        }
        ParseResult parse = Parser.parse(text, options);
        out.includes.add(parse);
        for (Diagnostic d : parse.diagnostics()) {
            out.diagnostics.add(d.in(text));
        }
        SourceText saved = source;
        source = text;
        try {
            for (Definition d : parse.unit().definitions()) {
                if (d instanceof Equate e) {
                    Symbol.Constant c = new Symbol.Constant(e, file);
                    c.source = text;
                    declareFile(c);
                    included.add(e);
                } else {
                    error(d.span(), "an include file may contain only equates");
                }
            }
        } finally {
            source = saved;
        }
    }

    /** Enters a module into the global scope, unless it is the interface of a module that has an implementation. */
    private void declareModule(Symbol symbol) {
        if (spec && !library) {
            Symbol existing = global.local(symbol.name());
            if (existing != null && existing.unit != null && !isInterface(existing)) {
                implemented.put(symbol, existing);
                record(symbol.declaration(), symbol);
                return;
            }
        }
        declareGlobal(symbol);
    }

    private static boolean isInterface(Symbol module) {
        return module instanceof Symbol.Routine r ? r.spec : module instanceof Symbol.Cluster c && c.spec;
    }

    /**
     * Enters a module into the global scope. Its name must be new there, also among the modules
     * of the other units, and it may not be an equate of this unit.
     */
    private void declareGlobal(Symbol symbol) {
        Symbol existing = global.local(symbol.name());
        if (existing == null && file != global) {
            existing = file.local(symbol.name());
        }
        if (existing != null) {
            SourceText other = existing.unit;
            String where = other != null && other != out.parse().source() ? ", also defined in " + other.name() : "";
            error(symbol.declaration().span(), "duplicate definition of " + symbol.name() + where);
            return;
        }
        global.put(symbol);
        modules.add(symbol.name());
        record(symbol.declaration(), symbol);
    }

    /**
     * Enters a top-level equate into the scope of the unit. Its name must be new in the unit; it
     * hides a module of another unit with the same name.
     */
    private void declareFile(Symbol.Constant symbol) {
        if (file == global) {
            declareGlobal(symbol);
            return;
        }
        if (file.local(symbol.name()) != null || modules.contains(symbol.name())) {
            error(symbol.declaration().span(), "duplicate definition of " + symbol.name());
            return;
        }
        file.put(symbol);
        record(symbol.declaration(), symbol);
    }

    private void declare(Scope target, Symbol symbol) {
        Symbol existing = target.conflict(symbol.name());
        if (existing != null) {
            String kind = existing.kind();
            String article = !kind.isEmpty() && "aeiou".indexOf(kind.charAt(0)) >= 0 ? "an " : "a ";
            error(symbol.declaration().span(), "redeclaration of " + symbol.name() + " (already " + article
                    + kind + ")");
        }
        if (trackNames && (symbol instanceof Symbol.Variable || symbol instanceof Symbol.Constant)
                && target.level != Scope.Level.GLOBAL && target.level != Scope.Level.LIBRARY) {
            Name used = externalUses.get(symbol.name());
            if (used != null && existing == null) {
                int line = out.parse().source().position(used.span().start()).line();
                error(symbol.declaration().span(), symbol.name() + " cannot be declared here: line " + line
                        + " of this module uses it for a routine, cluster or type");
            }
            localNames.add(symbol.name());
        }
        target.put(symbol);
        record(symbol.declaration(), symbol);
    }

    private void setUp(Symbol.Cluster c) {
        out.clusters.add(c);
        c.scope = new Scope(file, Scope.Level.CLUSTER);
        for (Equate e : c.node().equates()) {
            declare(c.scope, new Symbol.Constant(e, c.scope));
        }
        for (Definition.Routine r : c.node().routines()) {
            Symbol.Routine symbol = new Symbol.Routine(r, c);
            symbol.extended = c.extended;
            if (c.routines.containsKey(symbol.name())) {
                error(r.name().span(), "duplicate definition of " + symbol.name() + " in cluster " + c.name());
            } else {
                c.routines.put(symbol.name(), symbol);
                declare(c.scope, symbol);
            }
            setUp(symbol, c.scope);
        }
        for (Name operation : c.node().operations()) {
            Symbol.Routine r = c.routines.get(operation.text());
            if (r == null) {
                error(operation.span(), "cluster " + c.name() + " does not define operation " + operation.text());
            } else {
                record(operation, r);
            }
        }
    }

    private void setUp(Symbol.Routine r, Scope parent) {
        out.routines.add(r);
        r.spec = spec;
        r.scope = new Scope(parent, Scope.Level.ROUTINE);
        // The equates of a routine are visible in its heading.
        for (Equate e : r.node().equates()) {
            declare(r.scope, new Symbol.Constant(e, r.scope));
        }
    }

    /** Declares the parameters of a module. Needs the definitions of all units to be collected. */
    private void declareParams(List<Stmt.Decl> decls, List<Symbol.Param> params, Scope target, Symbol owner) {
        for (Stmt.Decl d : decls) {
            Type type = d.type() instanceof TypeSpec.Builtin b && b.kind() == TypeSpec.BuiltinKind.TYPE
                    ? Type.TYPE : resolveType(d.type(), false);
            for (Name n : d.names()) {
                Symbol.Param p = new Symbol.Param(n, type, owner);
                params.add(p);
                declare(target, p);
            }
        }
    }

    // ---------------------------------------------------------------- driver

    /*
     * A unit is checked in phases, after the definitions of all units have been collected. Each
     * phase is run for all units before the next one starts, so that a unit sees the headings of
     * the modules of every other unit, whatever the order of the units.
     */

    /** Phase 1: declares the parameters of the modules; headings refer to them. */
    void declareParameters() {
        for (Symbol.Cluster c : out.clusters) {
            inContext(c, null, c.scope, () -> declareParams(c.node().parameters(), c.params, c.scope, c));
        }
        for (Symbol.Routine r : out.routines) {
            inContext(r.owner(), r, r.scope, () -> declareParams(r.node().parameters(), r.params, r.scope, r));
        }
    }

    /** Phase 2: the requirements that the clusters put on their parameters. */
    void clusterRequirements() {
        for (Symbol.Cluster c : out.clusters) {
            inContext(c, null, c.scope, () -> c.requirements = requirements(c.node().where()));
        }
    }

    /** Phase 3: the headings of the routines. */
    void signatures() {
        for (Symbol.Routine r : out.routines) {
            signature(r);
        }
    }

    /** Phase 4: the bodies of the modules. */
    void checkBodies() {
        for (Symbol.Cluster c : out.clusters) {
            beginModule(c.node().name(), c.node().routines(), c.node().equates());
            checkCluster(c);
            if (c.node().endName() != null) {
                record(c.node().endName(), c);
            }
        }
        for (Symbol.Routine r : out.routines) {
            if (r.owner() == null) {
                beginModule(r.node().name(), List.of(r.node()), List.of());
                checkRoutine(r);
            }
        }
        trackNames = false;
    }

    /**
     * Starts tracking the names of a top-level module. As in PCLU, the name of the module counts
     * as used in its heading, and the arguments of all its routines and its equates count as
     * declared from the start.
     */
    private void beginModule(Name module, List<Definition.Routine> routines, List<Equate> equates) {
        trackNames = !library;
        externalUses = new HashMap<>();
        externalUses.put(module.text(), module);
        localNames = new HashSet<>();
        for (Equate e : equates) {
            localNames.add(e.name().text());
        }
        for (Definition.Routine r : routines) {
            for (Stmt.Decl d : r.arguments()) {
                for (Name n : d.names()) {
                    localNames.add(n.text());
                }
            }
            for (Equate e : r.equates()) {
                localNames.add(e.name().text());
            }
        }
    }

    /** Notes a use of a name; a top-level routine, cluster or type may not also be a local name. */
    private void external(Name name, Symbol s) {
        if (!trackNames || !(s instanceof Symbol.Cluster || s instanceof Symbol.Routine r && r.owner() == null)) {
            return;
        }
        String text = name.text();
        if (localNames.contains(text)) {
            error(name.span(), text + " is declared as a local name in this module and cannot also stand for the "
                    + s.kind() + " " + text);
        } else {
            externalUses.putIfAbsent(text, name);
        }
    }

    /**
     * The names of the modules of this interface unit that are in the global scope: those that
     * no other unit implements.
     */
    List<String> unimplemented() {
        return spec && !library ? List.copyOf(modules) : List.of();
    }

    /**
     * Compares the modules of this interface unit with their implementations in other units.
     * Needs the headings of all units.
     */
    void conformance() {
        for (Map.Entry<Symbol, Symbol> e : implemented.entrySet()) {
            Symbol declared = e.getKey();
            Symbol actual = e.getValue();
            String problem;
            if (declared instanceof Symbol.Routine s && actual instanceof Symbol.Routine m) {
                problem = difference(s, m, Map.of(), null);
            } else if (declared instanceof Symbol.Cluster s && actual instanceof Symbol.Cluster m) {
                problem = difference(s, m);
            } else {
                problem = "it is a " + actual.kind();
            }
            if (problem != null) {
                error(declared.declaration().span(), "the interface of " + declared.name()
                        + " does not match its implementation in " + actual.unit.name() + ": " + problem);
            }
        }
    }

    /** How the interface of a cluster differs from its implementation, or {@code null}. */
    private String difference(Symbol.Cluster s, Symbol.Cluster m) {
        Map<Symbol.Param, TypeArg> bindings = new HashMap<>();
        if (!bind(s.params, m.params, bindings)) {
            return "the parameters differ";
        }
        Set<String> declared = new java.util.TreeSet<>();
        s.node().operations().forEach(n -> declared.add(n.text()));
        Set<String> actual = new java.util.TreeSet<>();
        m.node().operations().forEach(n -> actual.add(n.text()));
        if (!declared.equals(actual)) {
            return "it exports " + String.join(", ", actual);
        }
        Type self = selfType(m);
        if (!sameRequirements(s.requirements, m.requirements, bindings, self)) {
            return "the where clauses differ";
        }
        for (String name : declared) {
            Symbol.Routine sr = s.routines.get(name);
            Symbol.Routine mr = m.routines.get(name);
            if (sr == null || mr == null) {
                continue; // reported where the cluster is defined
            }
            String problem = difference(sr, mr, bindings, self);
            if (problem != null) {
                return "operation " + name + ": " + problem;
            }
        }
        return null;
    }

    /**
     * How the interface of a routine differs from its implementation, or {@code null}.
     *
     * @param outer the parameters of the interface cluster, bound to those of the implementation
     * @param self  the type of the implementing cluster, which {@code cvt} stands for to clients
     */
    private String difference(Symbol.Routine s, Symbol.Routine m, Map<Symbol.Param, TypeArg> outer, Type self) {
        if (s.isIter() != m.isIter()) {
            return "it is " + (m.isIter() ? "an iterator" : "a procedure");
        }
        Map<Symbol.Param, TypeArg> bindings = new HashMap<>(outer);
        if (!bind(s.params, m.params, bindings)) {
            return "the parameters differ";
        }
        Type declared = Type.substitute(signature(s), bindings, self);
        Type actual = Type.substitute(signature(m), Map.of(), self);
        if (!declared.equals(actual)) {
            return "its type is " + actual;
        }
        if (!sameRequirements(s.requirements, m.requirements, bindings, self)) {
            return "the where clauses differ";
        }
        return null;
    }

    /** Binds the parameters of an interface to those of the implementation; false if they do not agree. */
    private static boolean bind(List<Symbol.Param> declared, List<Symbol.Param> actual,
            Map<Symbol.Param, TypeArg> bindings) {
        if (declared.size() != actual.size()) {
            return false;
        }
        for (int i = 0; i < declared.size(); i++) {
            Symbol.Param p = actual.get(i);
            if (declared.get(i).isType() != p.isType() || !p.isType() && !declared.get(i).type().equals(p.type())) {
                return false;
            }
            bindings.put(declared.get(i), p.isType() ? new ParamType(p) : new TypeArg.ParamConst(p));
        }
        return true;
    }

    private static boolean sameRequirements(List<Requirement> declared, List<Requirement> actual,
            Map<Symbol.Param, TypeArg> bindings, Type self) {
        Set<Requirement> mapped = new HashSet<>();
        if (declared != null) {
            for (Requirement q : declared) {
                Symbol.Param p = bindings.get(q.param()) instanceof ParamType t ? t.param() : q.param();
                mapped.add(new Requirement(p, q.operation(), (ApplyType) Type.substitute(q.type(), bindings, self)));
            }
        }
        Set<Requirement> wanted = new HashSet<>();
        if (actual != null) {
            for (Requirement q : actual) {
                wanted.add(new Requirement(q.param(), q.operation(), (ApplyType) Type.substitute(q.type(), Map.of(), self)));
            }
        }
        return mapped.equals(wanted);
    }

    /** Reports a procedure {@code start_up} in a unit that is not the program. */
    void forbidStartUp() {
        for (Symbol.Routine r : out.routines) {
            if (r.owner() == null && r.name().equals("start_up") && global.local("start_up") == r) {
                error(r.declaration().span(), "start_up can only be defined in the program, not in a library unit");
            }
        }
    }

    /** Resolves every equate of a unit, so that unused ones are checked too. */
    void checkEquates(CompilationUnit unit) {
        List<Equate> equates = new ArrayList<>(included);
        for (Definition d : unit.definitions()) {
            if (d instanceof Equate e) {
                equates.add(e);
            }
        }
        for (Equate e : equates) {
            if (file.local(e.name().text()) instanceof Symbol.Constant c && c.node() == e) {
                denotation(c);
            }
        }
    }

    private void inContext(Symbol.Cluster c, Symbol.Routine r, Scope s, Runnable action) {
        Symbol.Cluster savedCluster = cluster;
        Symbol.Routine savedRoutine = routine;
        Scope savedScope = scope;
        Map<Symbol.Param, Map<String, ApplyType>> savedConstraints = constraints;
        int savedLoops = loopDepth;
        boolean savedExtended = extended;
        Deque<Frame> savedHandlers = handlers;
        Map<Symbol.Param, TypeArg> savedInstance = instance;
        handlers = new ArrayDeque<>();
        instance = null;
        extended = r != null ? r.extended : c != null && c.extended;
        cluster = c;
        routine = r;
        scope = s;
        loopDepth = 0;
        constraints = new HashMap<>();
        if (c != null && c.requirements != null) {
            addConstraints(c.requirements);
        }
        if (r != null && r.requirements != null) {
            addConstraints(r.requirements);
        }
        try {
            action.run();
        } finally {
            cluster = savedCluster;
            routine = savedRoutine;
            scope = savedScope;
            constraints = savedConstraints;
            loopDepth = savedLoops;
            extended = savedExtended;
            handlers = savedHandlers;
            instance = savedInstance;
        }
    }

    private void addConstraints(List<Requirement> requirements) {
        for (Requirement q : requirements) {
            constraints.computeIfAbsent(q.param(), p -> new HashMap<>()).put(q.operation(), q.type());
        }
    }

    private void checkCluster(Symbol.Cluster c) {
        inContext(c, null, c.scope, () -> {
            for (Equate e : c.node().equates()) {
                if (c.scope.local(e.name().text()) instanceof Symbol.Constant k && k.node() == e) {
                    denotation(k);
                }
            }
            if (!library && !spec && !(c.scope.local("rep") instanceof Symbol.Constant)) {
                error(c.node().name().span(), "cluster " + c.name() + " has no rep equate");
            }
            c.rep = repType(c, null);
            owns(c.node().owns());
        });
        for (Symbol.Routine r : c.routines.values()) {
            checkRoutine(r);
        }
    }

    private void checkRoutine(Symbol.Routine r) {
        ApplyType signature = signature(r);
        inContext(r.owner(), r, r.scope, () -> {
            Definition.Routine node = r.node();
            Type rep = r.owner() != null ? repType(r.owner(), null) : null;
            int i = 0;
            for (Stmt.Decl d : node.arguments()) {
                for (Name n : d.names()) {
                    Type t = Type.substitute(signature.args().get(i++), Map.of(), rep);
                    declare(scope, new Symbol.Variable(n, t, Storage.ARGUMENT));
                }
            }
            for (Equate e : node.equates()) {
                if (scope.local(e.name().text()) instanceof Symbol.Constant k && k.node() == e) {
                    denotation(k);
                }
            }
            owns(node.owns());
            statements(node.body());
            if (node.endName() != null) {
                record(node.endName(), r);
            }
        });
    }

    /**
     * Checks an expression in the scope {@code s} inside the routine {@code r}, as if it stood
     * in the routine's body: an expression of a debugger.
     */
    Type snippet(Symbol.Routine r, Scope s, Expr e) {
        Type[] type = { Type.ERROR };
        inContext(r.owner(), r, s, () -> type[0] = check(e));
        return type[0];
    }

    /**
     * Checks an expression of a debugger as {@link #snippet(Symbol.Routine, Scope, Expr)} does,
     * for one instance of the routine: the parameters of the routine and of its cluster stand
     * for {@code actuals}, so the expression may use what the actual types have, whatever the
     * {@code where} clauses require.
     */
    Type snippet(Symbol.Routine r, Scope s, Expr e, Map<Symbol.Param, TypeArg> actuals) {
        Type[] type = { Type.ERROR };
        inContext(r.owner(), r, s, () -> {
            instance = actuals.isEmpty() ? null : actuals;
            type[0] = check(e);
        });
        return type[0];
    }

    /** A type as the instance being checked sees it; unchanged outside an instance. */
    private Type concrete(Type t) {
        return instance == null || t == null ? t : Type.substitute(t, instance, null);
    }

    /** The type of a variable, as the instance being checked sees it. */
    private Type typeOf(Symbol.Variable v) {
        return concrete(v.type());
    }

    /** What a name denotes, as the instance being checked sees it. */
    private Den concrete(Den d) {
        if (instance == null) {
            return d;
        }
        return switch (d) {
            case Den.Value v -> new Den.Value(concrete(v.type()));
            case Den.TypeDen t -> new Den.TypeDen(concrete(t.type()));
            case Den.Routine r -> new Den.Routine(concrete(r.ref()));
            case Den.Multi m -> new Den.Multi(Type.substitute(m.types(), instance, null));
            default -> d;
        };
    }

    private OpRef concrete(OpRef ref) {
        if (instance == null || ref == null) {
            return ref;
        }
        List<TypeArg> args = new ArrayList<>();
        for (TypeArg a : ref.typeArgs()) {
            args.add(Type.substituteArg(a, instance, null));
        }
        return new OpRef(concrete(ref.owner()), ref.name(), ref.routine(), args,
                (ApplyType) concrete(ref.type()));
    }

    // ---------------------------------------------------------------- headings

    /** The type of a routine as written in its heading; {@code cvt} is kept. */
    ApplyType signature(Symbol.Routine r) {
        if (r.signature != null) {
            return r.signature;
        }
        if (r.resolving) {
            return new ApplyType(r.isIter(), List.of(), List.of(), List.of());
        }
        r.resolving = true;
        inContext(r.owner(), r, r.scope, () -> {
            Definition.Routine node = r.node();
            boolean cvtOk = r.owner() != null;
            // The where clause first: the types of the heading may depend on it.
            r.requirements = requirements(node.where());
            addConstraints(r.requirements);
            List<Type> args = new ArrayList<>();
            for (Stmt.Decl d : node.arguments()) {
                Type t = resolveType(d.type(), cvtOk);
                for (int i = 0; i < d.names().size(); i++) {
                    args.add(t);
                }
            }
            List<Type> results = new ArrayList<>();
            for (TypeSpec t : node.results()) {
                results.add(resolveType(t, cvtOk));
            }
            r.signature = new ApplyType(r.isIter(), args, results, signals(node.signals(), cvtOk));
        });
        r.resolving = false;
        return r.signature;
    }

    private List<Type.Signal> signals(List<TypeSpec.ExceptionSpec> specs, boolean cvtOk) {
        List<Type.Signal> signals = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (TypeSpec.ExceptionSpec s : specs) {
            if (!seen.add(s.name().text())) {
                error(s.name().span(), "duplicate exception " + s.name().text());
                continue;
            }
            List<Type> types = new ArrayList<>();
            for (TypeSpec t : s.types()) {
                types.add(resolveType(t, cvtOk));
            }
            signals.add(new Type.Signal(s.name().text(), types));
        }
        return signals;
    }

    /** The representation type of a cluster; reports at {@code use} if there is none. */
    private Type repType(Symbol.Cluster c, Span use) {
        if (c.scope.local("rep") instanceof Symbol.Constant k) {
            if (c.resolvingRep) {
                return Type.ERROR;
            }
            c.resolvingRep = true;
            Den den = denotation(k);
            c.resolvingRep = false;
            if (den instanceof Den.TypeDen t) {
                return t.type();
            }
            if (!(den instanceof Den.Error)) {
                error(k.declaration().span(), "rep must be a type");
            }
            return Type.ERROR;
        }
        if (use != null && !c.isLibrary() && !c.spec) {
            error(use, "cluster " + c.name() + " has no rep equate");
        }
        return Type.ERROR;
    }

    /** The type a cluster defines, seen from inside: its formal parameters are the actual ones. */
    private ClusterType selfType(Symbol.Cluster c) {
        List<TypeArg> args = new ArrayList<>();
        for (Symbol.Param p : c.params) {
            args.add(p.isType() ? new ParamType(p) : new TypeArg.ParamConst(p));
        }
        return (ClusterType) concrete(new ClusterType(c, args));
    }

    // ---------------------------------------------------------------- restrictions

    private List<Requirement> requirements(List<Equate.Restriction> where) {
        List<Requirement> list = new ArrayList<>();
        for (Equate.Restriction r : where) {
            Symbol s = scope.lookup(r.parameter().text());
            if (!(s instanceof Symbol.Param p) || !p.isType()) {
                error(r.parameter().span(), r.parameter().text() + " is not a type parameter");
                continue;
            }
            record(r.parameter(), p);
            switch (r) {
                case Equate.Has has -> operDecls(has.operations(), p, list);
                case Equate.In in -> {
                    if (in.typeSet() != null) {
                        list.addAll(rebind(typeSetRequirements(in.typeSet(), null), p));
                    } else if (in.typeSetName() != null) {
                        Symbol set = scope.lookup(in.typeSetName().text());
                        if (set instanceof Symbol.Constant k && denotation(k) instanceof Den.TypeSetDen) {
                            record(in.typeSetName(), k);
                            list.addAll(rebind(k.typeSetRequirements, p));
                        } else {
                            error(in.typeSetName().span(), in.typeSetName().text() + " is not a type set");
                        }
                    }
                }
            }
        }
        return list;
    }

    private void operDecls(List<Equate.OperDecl> decls, Symbol.Param p, List<Requirement> list) {
        for (Equate.OperDecl d : decls) {
            Type t = resolveType(d.type(), false);
            if (t instanceof ApplyType a) {
                for (Equate.OperName n : d.names()) {
                    list.add(new Requirement(p, n.name().text(), a));
                }
            } else if (t != Type.ERROR) {
                error(d.type().span(), "the type of an operation must be a proctype or itertype");
            }
        }
    }

    /** The requirements of a type set, in terms of its own parameter. */
    private List<Requirement> typeSetRequirements(Equate.TypeSet set, Symbol.Constant equate) {
        Symbol.Param p = new Symbol.Param(set.parameter(), Type.TYPE, null);
        Scope saved = scope;
        scope = new Scope(scope, Scope.Level.BLOCK);
        scope.put(p);
        record(set.parameter(), p);
        List<Requirement> list = new ArrayList<>();
        equates(set.equates());
        operDecls(set.operations(), p, list);
        scope = saved;
        if (equate != null) {
            equate.typeSetParam = p;
        }
        return list;
    }

    private static List<Requirement> rebind(List<Requirement> requirements, Symbol.Param to) {
        List<Requirement> list = new ArrayList<>();
        for (Requirement q : requirements) {
            Type t = Type.substitute(q.type(), Map.of(q.param(), new ParamType(to)), null);
            list.add(new Requirement(to, q.operation(), (ApplyType) t));
        }
        return list;
    }

    /**
     * Checks that the actual parameters have the operations a module requires.
     *
     * @param what the module, for the message
     */
    private void checkRequirements(List<Requirement> requirements, Map<Symbol.Param, TypeArg> actuals, Span at,
            String what) {
        if (requirements == null) {
            return;
        }
        for (Requirement q : requirements) {
            if (!(actuals.get(q.param()) instanceof Type actual) || actual == Type.ERROR) {
                continue;
            }
            ApplyType required = (ApplyType) Type.substitute(q.type(), actuals, null);
            ApplyType found = operationType(actual, q.operation());
            if (found == null) {
                error(at, "type " + actual + " has no operation " + q.operation() + ", which " + what + " requires");
            } else if (!conforms(found, required)) {
                error(at, "operation " + actual + "$" + q.operation() + " has type " + found + ", but " + what
                        + " requires " + required);
            }
        }
    }

    /**
     * The type of an operation without routine parameters, or {@code null} if the type does not
     * have it. Reports nothing.
     */
    private ApplyType operationType(Type t, String name) {
        switch (t) {
            case ClusterType ct -> {
                Symbol.Routine r = ct.cluster().routine(name);
                if (r == null || !r.params.isEmpty() || !ct.cluster().exports(name)) {
                    return null;
                }
                Map<Symbol.Param, TypeArg> actuals = bind(ct.cluster().params, ct.args());
                ApplyType signature = signature(r);
                if (r.requirements != null && !r.requirements.isEmpty()
                        && restrictionDepth < MAX_RESTRICTION_DEPTH) {
                    restrictionDepth++;
                    try {
                        for (Requirement q : r.requirements) {
                            if (actuals.get(q.param()) instanceof Type actual && actual != Type.ERROR) {
                                ApplyType found = operationType(actual, q.operation());
                                if (found == null
                                        || !conforms(found, (ApplyType) Type.substitute(q.type(), actuals, null))) {
                                    return null;
                                }
                            }
                        }
                    } finally {
                        restrictionDepth--;
                    }
                }
                return (ApplyType) Type.substitute(signature, actuals, ct);
            }
            case SelectorType st -> {
                return selectorOperation(st, name);
            }
            case ApplyType at -> {
                return applyOperation(at, name);
            }
            case ParamType pt -> {
                Map<String, ApplyType> known = constraints.get(pt.param());
                return known == null ? null : known.get(name);
            }
            default -> {
                return null;
            }
        }
    }

    /**
     * Whether an operation can be used where a restriction requires one of type
     * {@code required}: arguments and results are equal, and the operation signals no exception
     * that the required type does not list.
     */
    private static boolean conforms(ApplyType found, ApplyType required) {
        if (found.isIter() != required.isIter() || !found.args().equals(required.args())
                || !found.results().equals(required.results())) {
            return false;
        }
        for (Type.Signal s : found.signals()) {
            Type.Signal r = required.signal(s.name());
            if (r == null || !r.types().equals(s.types())) {
                return false;
            }
        }
        return true;
    }

    private static Map<Symbol.Param, TypeArg> bind(List<Symbol.Param> formals, List<TypeArg> actuals) {
        Map<Symbol.Param, TypeArg> map = new HashMap<>();
        for (int i = 0; i < formals.size() && i < actuals.size(); i++) {
            map.put(formals.get(i), actuals.get(i));
        }
        return map;
    }

    // ---------------------------------------------------------------- operations of types

    private ApplyType proc(List<Type> args, List<Type> results, String... signals) {
        List<Type.Signal> list = new ArrayList<>();
        for (String s : signals) {
            list.add(new Type.Signal(s, List.of()));
        }
        return new ApplyType(false, args, results, list);
    }

    /**
     * {@code encode: proctype (t, istream) signals (not_possible(string))} or
     * {@code decode: proctype (istream) returns (t) signals (end_of_file, not_possible(string))}.
     */
    private ApplyType codingOperation(String name, Type t) {
        Type istream = simple("istream");
        Type.Signal notPossible = new Type.Signal("not_possible", List.of(stringType()));
        if (name.equals("encode")) {
            return new ApplyType(false, List.of(t, istream), List.of(), List.of(notPossible));
        }
        return new ApplyType(false, List.of(istream), List.of(t),
                List.of(new Type.Signal("end_of_file", List.of()), notPossible));
    }

    private ApplyType applyOperation(ApplyType t, String name) {
        return switch (name) {
            case "equal", "similar" -> proc(List.of(t, t), List.of(boolType()));
            case "copy" -> proc(List.of(t), List.of(t));
            default -> null;
        };
    }

    /**
     * The operation that {@code name} of a record, struct, oneof or variant type requires of
     * every component type (Reference Manual, Appendix II), or {@code null} if it requires none.
     */
    private static String componentRequirement(SelectorType t, String name) {
        return switch (name) {
            case "equal" -> t.isMutable() ? null : "equal";
            case "similar" -> "similar";
            case "copy" -> "copy";
            case "similar1" -> t.isMutable() ? "equal" : null;
            default -> null;
        };
    }

    /**
     * The first component of {@code t} whose type lacks the operation that {@code name}
     * requires, or {@code null} if every component has it.
     */
    private Type.Field componentLacking(SelectorType t, String name) {
        String required = componentRequirement(t, name);
        if (required == null) {
            return null;
        }
        for (Type.Field f : t.fields()) {
            Type ft = f.type();
            if (ft == Type.ERROR) {
                continue;
            }
            ApplyType wanted = required.equals("copy") ? proc(List.of(ft), List.of(ft))
                    : proc(List.of(ft, ft), List.of(boolType()));
            ApplyType op = operationType(ft, required);
            if (op == null || !conforms(op, wanted)) {
                return f;
            }
        }
        return null;
    }

    /** The operations of record, struct, oneof and variant types. */
    private ApplyType selectorOperation(SelectorType t, String name) {
        Type bool = boolType();
        if (componentLacking(t, name) != null) {
            return null;
        }
        switch (name) {
            case "equal", "similar":
                return proc(List.of(t, t), List.of(bool));
            case "copy":
                return proc(List.of(t), List.of(t));
            case "similar1":
                return t.isMutable() ? proc(List.of(t, t), List.of(bool)) : null;
            case "copy1":
                return t.isMutable() ? proc(List.of(t), List.of(t)) : null;
            case "print":
                // where every field type has print: proctype (t, pstream)
                Type pstream = simple("pstream");
                for (Type.Field f : t.fields()) {
                    ApplyType p = operationType(f.type(), "print");
                    if (p == null || !conforms(p, proc(List.of(f.type(), pstream), List.of()))) {
                        return null;
                    }
                }
                return proc(List.of(t, pstream), List.of());
            case "encode", "decode":
                // where every field type has the operation, with the signature below
                for (Type.Field f : t.fields()) {
                    ApplyType op = operationType(f.type(), name);
                    if (op == null || !conforms(op, codingOperation(name, f.type()))) {
                        return null;
                    }
                }
                return codingOperation(name, t);
            default:
                break;
        }
        TypeSpec.SelectorKind kind = t.kind();
        switch (kind) {
            case RECORD -> {
                if (name.equals("r_gets_r")) {
                    return proc(List.of(t, t), List.of());
                }
                if (name.equals("r_gets_s")) {
                    return proc(List.of(t, new SelectorType(TypeSpec.SelectorKind.STRUCT, t.fields())), List.of());
                }
                Type f = field(t, name, "get_");
                if (f != null) {
                    return proc(List.of(t), List.of(f));
                }
                f = field(t, name, "set_");
                return f == null ? null : proc(List.of(t, f), List.of());
            }
            case STRUCT -> {
                if (name.equals("s2r")) {
                    return proc(List.of(t), List.of(new SelectorType(TypeSpec.SelectorKind.RECORD, t.fields())));
                }
                if (name.equals("r2s")) {
                    return proc(List.of(new SelectorType(TypeSpec.SelectorKind.RECORD, t.fields())), List.of(t));
                }
                Type f = field(t, name, "get_");
                if (f != null) {
                    return proc(List.of(t), List.of(f));
                }
                f = field(t, name, "replace_");
                return f == null ? null : proc(List.of(t, f), List.of(t));
            }
            case ONEOF, VARIANT -> {
                boolean variant = kind == TypeSpec.SelectorKind.VARIANT;
                if (variant && name.equals("v_gets_v")) {
                    return proc(List.of(t, t), List.of());
                }
                // o2v and v2o are both operations of the oneof type (Reference Manual II.11)
                if (!variant && name.equals("o2v")) {
                    return proc(List.of(t), List.of(new SelectorType(TypeSpec.SelectorKind.VARIANT, t.fields())));
                }
                if (!variant && name.equals("v2o")) {
                    return proc(List.of(new SelectorType(TypeSpec.SelectorKind.VARIANT, t.fields())), List.of(t));
                }
                Type f = field(t, name, "make_");
                if (f != null) {
                    return proc(List.of(f), List.of(t));
                }
                f = field(t, name, "is_");
                if (f != null) {
                    return proc(List.of(t), List.of(bool));
                }
                f = field(t, name, "value_");
                if (f != null) {
                    return proc(List.of(t), List.of(f), "wrong_tag");
                }
                f = variant ? field(t, name, "change_") : null;
                return f == null ? null : proc(List.of(t, f), List.of());
            }
        }
        return null;
    }

    private static Type field(SelectorType t, String operation, String prefix) {
        return operation.startsWith(prefix) ? t.field(operation.substring(prefix.length())) : null;
    }

    /**
     * Finds {@code type$name[parameters]}.
     *
     * @return the operation, or {@code null} after reporting the problem
     */
    private OpRef operation(Type type, String name, List<Expr> parameters, Span at) {
        if (type == Type.ERROR) {
            return null;
        }
        if (type instanceof ClusterType ct) {
            Symbol.Routine r = ct.cluster().routine(name);
            if (r == null || !ct.cluster().exports(name)) {
                error(at, "type " + type + " has no operation " + name);
                return null;
            }
            List<TypeArg> typeArgs = typeArgs(parameters, r.params, at, r.name());
            if (typeArgs == null) {
                return null;
            }
            Map<Symbol.Param, TypeArg> actuals = bind(ct.cluster().params, ct.args());
            actuals.putAll(bind(r.params, typeArgs));
            ApplyType signature = signature(r);
            checkRequirements(r.requirements, actuals, at, type + "$" + name);
            return new OpRef(type, name, r, typeArgs, (ApplyType) Type.substitute(signature, actuals, ct));
        }
        if (!parameters.isEmpty()) {
            error(at, "operation " + name + " of " + type + " has no parameters");
        }
        ApplyType found = operationType(type, name);
        if (found == null) {
            if (type instanceof ParamType) {
                error(at, "parameter " + type + " is not known to have operation " + name
                        + "; a where clause must require it");
            } else if (type instanceof SelectorType st && componentLacking(st, name) instanceof Type.Field f) {
                error(at, "type " + f.type() + " has no operation " + componentRequirement(st, name) + ", which "
                        + type + "$" + name + " requires");
            } else {
                error(at, "type " + type + " has no operation " + name);
            }
            return null;
        }
        return new OpRef(type, name, null, List.of(), found);
    }

    /** A reference to a routine by its plain name. */
    private OpRef routineRef(Symbol.Routine r, List<Expr> parameters, Span at) {
        List<TypeArg> typeArgs = typeArgs(parameters, r.params, at, r.name());
        if (typeArgs == null) {
            return null;
        }
        Map<Symbol.Param, TypeArg> actuals = bind(r.params, typeArgs);
        ApplyType signature = signature(r);
        ClusterType owner = r.owner() == null ? null : selfType(r.owner());
        checkRequirements(r.requirements, actuals, at, r.name());
        return new OpRef(owner, r.name(), r, typeArgs, (ApplyType) Type.substitute(signature, actuals, owner));
    }

    // ---------------------------------------------------------------- types

    Type resolveType(TypeSpec spec, boolean cvtOk) {
        Type t = resolve(spec, cvtOk);
        out.types.put(spec, t);
        return t;
    }

    private Type resolve(TypeSpec spec, boolean cvtOk) {
        switch (spec) {
            case TypeSpec.Builtin b -> {
                return switch (b.kind()) {
                    case ANY -> Type.ANY;
                    case BOOL -> simple("bool_");
                    case CHAR -> simple("char_");
                    case INT -> simple("int_");
                    case NULL -> simple("null_");
                    case REAL -> simple("real_");
                    case STRING -> simple("string_");
                    case TYPE -> {
                        error(b.span(), "'type' can only be the type of a parameter");
                        yield Type.ERROR;
                    }
                    case CVT -> {
                        if (!cvtOk) {
                            error(b.span(), "cvt can only be used for an argument, result or exception "
                                    + "in the heading of a cluster operation");
                            yield Type.ERROR;
                        }
                        yield Type.CVT;
                    }
                };
            }
            case TypeSpec.Named n -> {
                return named(n.name(), n.parameters(), n.span());
            }
            case TypeSpec.Selector s -> {
                List<Type.Field> fields = new ArrayList<>();
                Set<String> seen = new HashSet<>();
                for (TypeSpec.FieldSpec f : s.fields()) {
                    Type t = resolveType(f.type(), false);
                    for (Name n : f.names()) {
                        if (seen.add(n.text())) {
                            fields.add(new Type.Field(n.text(), t));
                        } else {
                            error(n.span(), "duplicate selector " + n.text());
                        }
                    }
                }
                return new SelectorType(s.kind(), fields);
            }
            case TypeSpec.NamedSelector s -> {
                error(s.span(), "user-defined selector types are not supported");
                return Type.ERROR;
            }
            case TypeSpec.Apply a -> {
                List<Type> args = new ArrayList<>();
                for (TypeSpec t : a.arguments()) {
                    args.add(resolveType(t, false));
                }
                List<Type> results = new ArrayList<>();
                for (TypeSpec t : a.results()) {
                    results.add(resolveType(t, false));
                }
                return new ApplyType(a.isIter(), args, results, signals(a.signals(), false));
            }
            case TypeSpec.Bad b -> {
                return Type.ERROR;
            }
        }
    }

    /** The type named {@code name[parameters]}. */
    private Type named(Name name, List<Expr> parameters, Span at) {
        String text = name.text();
        if (text.equals("array") || text.equals("sequence")) {
            Symbol.Cluster generator = builtin(text + "_");
            record(name, generator);
            List<TypeArg> args = typeArgs(parameters, generator.params, at, text);
            return args == null ? Type.ERROR : new ClusterType(generator, args);
        }
        if (text.equals("rep")) {
            if (cluster == null) {
                error(at, "rep can only be used inside a cluster");
                return Type.ERROR;
            }
            if (cluster.scope.local("rep") instanceof Symbol.Constant k) {
                record(name, k);
            }
            return concrete(repType(cluster, at));
        }
        Symbol s = scope.lookup(text);
        if (s == null) {
            error(name.span(), "undefined type " + text);
            return Type.ERROR;
        }
        record(name, s);
        external(name, s);
        switch (s) {
            case Symbol.Param p -> {
                if (!p.isType()) {
                    error(name.span(), text + " is a constant parameter, not a type");
                    return Type.ERROR;
                }
                return noParameters(concrete(new ParamType(p)), text, parameters, at);
            }
            case Symbol.Constant k -> {
                Den den = denotation(k);
                if (den instanceof Den.TypeDen t) {
                    return noParameters(concrete(t.type()), text, parameters, at);
                }
                if (!(den instanceof Den.Error)) {
                    error(name.span(), text + " is not a type");
                }
                return Type.ERROR;
            }
            case Symbol.Cluster c -> {
                List<TypeArg> args = typeArgs(parameters, c.params, at, text);
                if (args == null) {
                    return Type.ERROR;
                }
                if (c.requirements != null) {
                    checkRequirements(c.requirements, bind(c.params, args), at, text);
                }
                return new ClusterType(c, args);
            }
            default -> {
                error(name.span(), text + " is a " + s.kind() + ", not a type");
                return Type.ERROR;
            }
        }
    }

    private Type noParameters(Type t, String name, List<Expr> parameters, Span at) {
        if (!parameters.isEmpty()) {
            error(at, name + " has no parameters");
        }
        return t;
    }

    /**
     * The actual parameters of a parameterized module.
     *
     * @return the parameters, or {@code null} after reporting a wrong number of them
     */
    private List<TypeArg> typeArgs(List<Expr> exprs, List<Symbol.Param> formals, Span at, String what) {
        if (exprs.size() != formals.size()) {
            error(at, formals.isEmpty() ? what + " has no parameters"
                    : what + " needs " + formals.size() + " parameter" + (formals.size() == 1 ? "" : "s")
                            + ", found " + exprs.size());
            return null;
        }
        List<TypeArg> args = new ArrayList<>();
        for (int i = 0; i < exprs.size(); i++) {
            Expr e = exprs.get(i);
            if (formals.get(i).isType()) {
                Den den = denote(e);
                if (den instanceof Den.TypeDen t) {
                    args.add(t.type());
                } else {
                    if (!(den instanceof Den.Error)) {
                        error(e.span(), "a type is needed as parameter " + (i + 1) + " of " + what);
                    }
                    args.add(Type.ERROR);
                }
            } else {
                Type t = check(e);
                if (!assignable(t, formals.get(i).type())) {
                    error(e.span(), "parameter " + (i + 1) + " of " + what + " must be of type "
                            + formals.get(i).type() + ", found " + t);
                }
                TypeArg constant = constant(e, 0);
                if (constant == null) {
                    error(e.span(), "parameter " + (i + 1) + " of " + what + " must be a constant");
                    constant = Type.ERROR;
                }
                args.add(constant);
            }
        }
        return args;
    }

    /** The value of a constant expression, or {@code null} if it is not one this checker can compute. */
    private TypeArg constant(Expr e, int depth) {
        return switch (e) {
            case Expr.IntLit i -> new TypeArg.Const(i.value());
            case Expr.BoolLit b -> new TypeArg.Const(b.value());
            case Expr.CharLit c -> new TypeArg.Const(c.value());
            case Expr.StringLit s -> new TypeArg.Const(s.value());
            case Expr.RealLit r -> new TypeArg.Const(r.value());
            case Expr.Minus m when m.operand() instanceof Expr.IntLit i -> new TypeArg.Const(-i.value());
            case Expr.Ident id -> {
                Symbol s = out.symbol(id.name());
                if (s instanceof Symbol.Param p && !p.isType()) {
                    yield new TypeArg.ParamConst(p);
                }
                if (s instanceof Symbol.Constant k && k.node().value() != null && depth < 32) {
                    yield constant(k.node().value(), depth + 1);
                }
                yield null;
            }
            default -> null;
        };
    }

    // ---------------------------------------------------------------- equates

    /** Declares the equates at the start of a body. */
    private void equates(List<Equate> equates) {
        List<Symbol.Constant> declared = new ArrayList<>();
        for (Equate e : equates) {
            Symbol.Constant k = new Symbol.Constant(e, scope);
            declare(scope, k);
            declared.add(k);
        }
        for (Symbol.Constant k : declared) {
            denotation(k);
        }
    }

    /** What an equated name denotes. */
    private Constants constants() {
        if (constants == null) {
            constants = new Constants(out, options, new Constants.Context() {
                @Override
                public void error(Span at, String message) {
                    Checker.this.error(at, message);
                }

                @Override
                public void resolve(Symbol.Constant equate) {
                    if (equate.denotation == null && !equate.resolving) {
                        denotation(equate);
                    }
                }
            });
        }
        return constants;
    }

    Den denotation(Symbol.Constant k) {
        if (k.denotation != null) {
            return k.denotation;
        }
        SourceText savedSource = source;
        source = k.source;
        if (k.resolving) {
            error(k.declaration().span(), "equate " + k.name() + " is defined in terms of itself");
            source = savedSource;
            return Den.ERROR;
        }
        k.resolving = true;
        Scope saved = scope;
        scope = k.scope;
        Deque<Frame> savedHandlers = handlers;
        handlers = new ArrayDeque<>();
        // an equate means the same in every instance
        Map<Symbol.Param, TypeArg> savedInstance = instance;
        instance = null;
        try {
            Equate node = k.node();
            if (node.typeSet() != null) {
                k.typeSetRequirements = typeSetRequirements(node.typeSet(), k);
                k.denotation = new Den.TypeSetDen(k);
            } else {
                Den den = denote(node.value());
                if (den instanceof Den.Multi) {
                    error(node.value().span(), "an equate needs one value");
                    den = Den.ERROR;
                }
                k.denotation = den;
                if (!library && (den instanceof Den.Value || den instanceof Den.Routine)) {
                    constants().evaluate(k);
                }
            }
        } finally {
            scope = saved;
            source = savedSource;
            handlers = savedHandlers;
            instance = savedInstance;
            k.resolving = false;
        }
        return k.denotation;
    }

    // ---------------------------------------------------------------- variables

    private void owns(List<Definition.Own> owns) {
        boolean initialized = false;
        for (Definition.Own o : owns) {
            List<Symbol.Variable> declared = declareAll(o.decls(), Storage.OWN, false);
            if (o.value() != null) {
                initialized = true;
                initialize(declared, o.value(), o.span());
            } else {
                declared.forEach(v -> v.withoutValue = true);
            }
        }
        // As PCLU: own variables that are never initialized are probably a mistake.
        if (!owns.isEmpty() && !initialized && !library) {
            warning(owns.get(owns.size() - 1).span(), "no own variable is initialized");
        }
    }

    /**
     * Declares the variables of some declarations.
     *
     * @param later whether the variables become visible only after the caller has checked the
     *              initial value
     */
    private List<Symbol.Variable> declareAll(List<Stmt.Decl> decls, Storage storage, boolean later) {
        List<Symbol.Variable> variables = new ArrayList<>();
        for (Stmt.Decl d : decls) {
            Type t = resolveType(d.type(), false);
            for (Name n : d.names()) {
                variables.add(new Symbol.Variable(n, t, storage));
            }
        }
        if (!later) {
            for (Symbol.Variable v : variables) {
                declare(scope, v);
            }
        }
        return variables;
    }

    /** Checks {@code variables := value}. */
    private void initialize(List<Symbol.Variable> variables, Expr value, Span at) {
        List<Type> targets = new ArrayList<>();
        for (Symbol.Variable v : variables) {
            targets.add(v.type());
        }
        assign(targets, List.of(value), at);
    }

    /** Checks an assignment of values to targets of the given types. */
    private void assign(List<Type> targets, List<Expr> values, Span at) {
        if (values.size() == 1 && targets.size() != 1) {
            Den den = denote(values.get(0));
            if (den instanceof Den.Multi m) {
                if (m.types().size() != targets.size()) {
                    error(at, "the invocation returns " + m.types().size() + " values, but there are "
                            + targets.size() + " variables");
                    return;
                }
                for (int i = 0; i < targets.size(); i++) {
                    if (!assignable(m.types().get(i), targets.get(i))) {
                        error(values.get(0).span(), "result " + (i + 1) + " of the invocation has type "
                                + m.types().get(i) + ", but the variable has type " + targets.get(i));
                    }
                }
            } else if (!(den instanceof Den.Error)) {
                error(at, "one value cannot be assigned to " + targets.size() + " variables");
            }
            return;
        }
        if (values.size() != targets.size()) {
            for (Expr v : values) {
                check(v);
            }
            error(at, values.size() + " values cannot be assigned to " + targets.size() + " variable"
                    + (targets.size() == 1 ? "" : "s"));
            return;
        }
        for (int i = 0; i < targets.size(); i++) {
            Type t = check(values.get(i));
            if (!assignable(t, targets.get(i))) {
                error(values.get(i).span(), "a value of type " + t + " cannot be assigned to a variable of type "
                        + targets.get(i));
            }
        }
    }

    /** Whether a value of type {@code from} may be assigned to a variable of type {@code to}. */
    static boolean assignable(Type from, Type to) {
        return to == Type.ANY || from == Type.ERROR || to == Type.ERROR || from.equals(to);
    }

    // ---------------------------------------------------------------- statements

    private void body(Stmt.Body body) {
        Scope saved = scope;
        scope = new Scope(scope, Scope.Level.BLOCK);
        equates(body.equates());
        statements(body.statements());
        scope = saved;
    }

    private void statements(List<Stmt> statements) {
        for (Stmt s : statements) {
            statement(s);
        }
    }

    private void condition(Expr test) {
        Type t = check(test);
        if (!assignable(t, boolType())) {
            error(test.span(), "the condition must be of type bool, found " + t);
        }
    }

    private void statement(Stmt s) {
        switch (s) {
            case Stmt.DeclStmt d -> declareAll(List.of(d.decl()), Storage.LOCAL, false).forEach(v -> v.withoutValue = true);
            case Stmt.DeclInit d -> {
                List<Symbol.Variable> variables = declareAll(d.decls(), Storage.LOCAL, true);
                initialize(variables, d.value(), d.span());
                for (Symbol.Variable v : variables) {
                    declare(scope, v);
                }
            }
            case Stmt.Assign a -> {
                List<Type> targets = new ArrayList<>();
                for (Name n : a.targets()) {
                    targets.add(variable(n));
                }
                assign(targets, a.values(), a.span());
            }
            case Stmt.SugarAssign a -> sugarAssign(a);
            case Stmt.InvokeStmt i -> {
                if (i.invocation() instanceof Expr.Invoke) {
                    denote(i.invocation());
                } else {
                    check(i.invocation());
                }
            }
            case Stmt.If i -> {
                for (Stmt.IfArm arm : i.arms()) {
                    condition(arm.test());
                    body(arm.body());
                }
                if (i.otherwise() != null) {
                    body(i.otherwise());
                }
            }
            case Stmt.While w -> {
                condition(w.test());
                loopDepth++;
                body(w.body());
                loopDepth--;
            }
            case Stmt.For f -> forStatement(f);
            case Stmt.TagCase t -> tagCase(t);
            case Stmt.Return r -> returnStatement(r);
            case Stmt.Yield y -> {
                if (routine == null || !routine.isIter()) {
                    error(y.span(), "yield can only be used in an iterator");
                    y.values().forEach(this::check);
                } else {
                    values(y.values(), internal(signature(routine).results()), y.span(), "yields");
                }
            }
            case Stmt.Signal g -> signal(g);
            case Stmt.Exit x -> {
                List<Type> types = new ArrayList<>();
                for (Expr a : x.arguments()) {
                    types.add(check(a));
                }
                raise(x.name().text(), types, true, x.span(), x);
            }
            case Stmt.Break b -> {
                if (loopDepth == 0) {
                    error(b.span(), "break outside of a loop");
                }
            }
            case Stmt.Continue c -> {
                if (loopDepth == 0) {
                    error(c.span(), "continue outside of a loop");
                }
            }
            case Stmt.Begin b -> body(b.body());
            case Stmt.Except x -> {
                Set<String> named = new HashSet<>();
                for (Stmt.Handler h : x.handlers()) {
                    for (Name n : h.names()) {
                        if (!named.add(n.text())) {
                            error(n.span(), "exception " + n.text() + " is handled twice by this except statement");
                        }
                    }
                }
                Frame frame = new Frame(x);
                handlers.addFirst(frame);
                statement(x.statement());
                raise("failure", List.of(stringType()), false, null, null);
                handlers.removeFirst();
                for (Stmt.Handler h : x.handlers()) {
                    Scope saved = scope;
                    scope = new Scope(scope, Scope.Level.BLOCK);
                    List<Symbol.Variable> variables = declareAll(h.decls(), Storage.LOCAL, false);
                    for (Raised r : frame.caught.getOrDefault(h, List.of())) {
                        caught(h, variables, r);
                    }
                    body(h.body());
                    scope = saved;
                }
                if (x.others() != null) {
                    Scope saved = scope;
                    scope = new Scope(scope, Scope.Level.BLOCK);
                    if (x.others().variable() != null) {
                        List<Symbol.Variable> v = declareAll(List.of(x.others().variable()), Storage.LOCAL, false);
                        if (!v.isEmpty() && !assignable(stringType(), v.get(0).type())) {
                            error(x.others().variable().span(), "the variable of an others arm must be a string");
                        }
                    }
                    body(x.others().body());
                    scope = saved;
                }
            }
            case Stmt.Resignal r -> {
                handlers.addFirst(new Frame(r));
                statement(r.statement());
                handlers.removeFirst();
                Set<String> named = new HashSet<>();
                for (Name n : r.names()) {
                    if (!named.add(n.text())) {
                        error(n.span(), "exception " + n.text() + " is resignaled twice");
                    }
                }
                for (Name n : r.names()) {
                    if (routine != null && !n.text().equals("failure") && signature(routine).signal(n.text()) == null) {
                        error(n.span(), "exception " + n.text() + " is not listed in the signals clause of "
                                + routine.name());
                    }
                }
            }
            case Stmt.Bad b -> {
            }
        }
    }

    /**
     * An exception that the statement being checked can signal, or an exit: it goes to the
     * innermost when arm that names it, else to an others arm or a resignal statement. An exit
     * must be caught by a when arm.
     */
    private void raise(String name, List<Type> types, boolean exit, Span at, Object source) {
        for (Frame f : handlers) {
            if (f.node instanceof Stmt.Except x) {
                for (Stmt.Handler h : x.handlers()) {
                    for (Name n : h.names()) {
                        if (n.text().equals(name)) {
                            f.caught.computeIfAbsent(h, k -> new ArrayList<>()).add(new Raised(name, types, exit, at, source));
                            source(n, source);
                            return;
                        }
                    }
                }
                if (x.others() != null) {
                    if (exit) {
                        error(at, "exit " + name + " is caught by an others arm, it needs a when arm");
                    }
                    return;
                }
            } else if (f.node instanceof Stmt.Resignal r) {
                for (Name n : r.names()) {
                    if (n.text().equals(name)) {
                        source(n, source);
                        resignaled(name, types, exit, at);
                        return;
                    }
                }
            }
        }
        if (exit) {
            error(at, "exit " + name + " is not caught by a when arm of an enclosing except statement");
        }
    }

    /** Records where an exception or exit that a when arm or resignal statement names comes from. */
    private void source(Name n, Object source) {
        if (source == null && !n.text().equals("failure")) {
            source = Analysis.UNKNOWN_SOURCE;
        }
        if (source != null) {
            List<Object> sources = out.exceptionSources.computeIfAbsent(n, k -> new ArrayList<>());
            if (!sources.contains(source)) {
                sources.add(source);
            }
        }
    }

    /** Checks the values of an exception or exit against the variables of the when arm that catches it. */
    private void caught(Stmt.Handler h, List<Symbol.Variable> variables, Raised r) {
        Span at = r.at() != null ? r.at() : h.span();
        String what = (r.exit() ? "exit " : "exception ") + r.name();
        if (h.anyArguments()) {
            if (r.exit()) {
                error(at, what + " is caught by a when arm with (*), it needs one that declares its values");
            }
            return;
        }
        int n = r.types().size();
        if (variables.size() != n) {
            error(at, what + " has " + n + " value" + (n == 1 ? "" : "s") + ", but the when arm that catches it"
                    + (variables.isEmpty() ? " declares none" : " declares " + variables.size()));
            return;
        }
        for (int i = 0; i < n; i++) {
            // the types must be equal, as for the arms of a tagcase statement: like PCLU, a
            // variable of type any does not take a value of another type here
            Type from = r.types().get(i);
            Type to = variables.get(i).type();
            if (from != Type.ERROR && to != Type.ERROR && !from.equals(to)) {
                error(at, "value " + (i + 1) + " of " + what + " has type " + from + ", but "
                        + variables.get(i).name() + " of the when arm that catches it has type " + to);
            }
        }
    }

    /** Checks an exception or exit that a resignal statement passes on. */
    private void resignaled(String name, List<Type> types, boolean exit, Span at) {
        String what = (exit ? "exit " : "exception ") + name;
        if (exit) {
            error(at, what + " is caught by a resignal statement, it needs a when arm");
        }
        Type.Signal declared = routine == null ? null : signature(routine).signal(name);
        if (declared == null) {
            return; // reported with the resignal statement
        }
        List<Type> inside = internal(declared.types());
        if (types.size() != inside.size()) {
            error(at, what + " has " + types.size() + " value" + (types.size() == 1 ? "" : "s") + ", but "
                    + routine.name() + " signals it with " + inside.size());
            return;
        }
        for (int i = 0; i < types.size(); i++) {
            if (!assignable(types.get(i), inside.get(i)) && !assignable(types.get(i), declared.types().get(i))) {
                error(at, "value " + (i + 1) + " of " + what + " has type " + types.get(i) + ", but " + routine.name()
                        + " signals it with type " + declared.types().get(i));
            }
        }
    }

    /** The type of the variable a name refers to. */
    private Type variable(Name n) {
        Symbol s = scope.lookup(n.text());
        if (s == null) {
            error(n.span(), "undefined variable " + n.text());
            return Type.ERROR;
        }
        record(n, s);
        if (s instanceof Symbol.Variable v) {
            return v.type();
        }
        error(n.span(), n.text() + " is a " + s.kind() + " and cannot be assigned to");
        return Type.ERROR;
    }

    /** Result types as seen inside the routine: {@code cvt} is the representation type. */
    private List<Type> internal(List<Type> types) {
        if (routine == null || routine.owner() == null) {
            return types;
        }
        return Type.substitute(types, Map.of(), repType(routine.owner(), null));
    }

    /** Checks the values of a return, yield or signal against the declared types. */
    private void values(List<Expr> values, List<Type> expected, Span at, String what) {
        if (values.size() != expected.size()) {
            values.forEach(this::check);
            error(at, routine.name() + " " + what + " " + expected.size() + " value"
                    + (expected.size() == 1 ? "" : "s") + ", found " + values.size());
            return;
        }
        for (int i = 0; i < values.size(); i++) {
            Type t = check(values.get(i));
            if (!assignable(t, expected.get(i))) {
                error(values.get(i).span(), "value " + (i + 1) + " must be of type " + expected.get(i)
                        + ", found " + t);
            }
        }
    }

    private void returnStatement(Stmt.Return r) {
        if (routine == null) {
            r.values().forEach(this::check);
        } else if (routine.isIter()) {
            if (!r.values().isEmpty()) {
                r.values().forEach(this::check);
                error(r.span(), "an iterator cannot return values");
            }
        } else {
            values(r.values(), internal(signature(routine).results()), r.span(), "returns");
        }
    }

    private void signal(Stmt.Signal g) {
        String name = g.name().text();
        if (routine == null) {
            g.arguments().forEach(this::check);
            return;
        }
        Type.Signal declared = signature(routine).signal(name);
        if (declared != null) {
            List<Type> types = internal(declared.types());
            if (g.arguments().size() != types.size()) {
                g.arguments().forEach(this::check);
                error(g.span(), "exception " + name + " has " + types.size() + " result"
                        + (types.size() == 1 ? "" : "s") + ", found " + g.arguments().size());
                return;
            }
            for (int i = 0; i < types.size(); i++) {
                Type t = check(g.arguments().get(i));
                if (!assignable(t, types.get(i))) {
                    error(g.arguments().get(i).span(), "result " + (i + 1) + " of exception " + name
                            + " must be of type " + types.get(i) + ", found " + t);
                }
            }
        } else if (name.equals("failure")) {
            if (g.arguments().size() != 1 || !assignable(check(g.arguments().get(0)), stringType())) {
                error(g.span(), "failure takes one string");
            }
        } else {
            g.arguments().forEach(this::check);
            error(g.name().span(), "exception " + name + " is not listed in the signals clause of "
                    + routine.name());
        }
    }

    private void sugarAssign(Stmt.SugarAssign a) {
        Type value = check(a.value());
        switch (a.target()) {
            case Expr.Get g -> {
                Type object = check(g.object());
                OpRef op = operation(object, "set_" + g.selector().text(), List.of(), g.span());
                if (op != null) {
                    out.operations.put(a, op);
                    arguments(op, List.of(object, value), List.of(g.object(), a.value()), a.span());
                }
            }
            case Expr.Fetch f -> store(a, check(f.object()), f.object(), f.index(), value);
            case Expr.BracketRef r when r.arguments().size() == 1 -> {
                Expr.Ident object = new Expr.Ident(r.name(), r.name().span());
                Type t = check(object);
                out.objects.put(r, object);
                store(a, t, object, r.arguments().get(0), value);
            }
            default -> {
                check(a.target());
                error(a.target().span(), "this expression cannot be assigned to");
            }
        }
    }

    private void store(Stmt.SugarAssign a, Type object, Expr objectExpr, Expr index, Type value) {
        Type indexType = check(index);
        OpRef op = operation(object, "store", List.of(), a.target().span());
        if (op != null) {
            out.operations.put(a, op);
            arguments(op, List.of(object, indexType, value), List.of(objectExpr, index, a.value()), a.span());
        }
    }

    /** Checks the types of already analyzed arguments against an operation. */
    private boolean arguments(OpRef op, List<Type> actual, List<? extends Node> nodes, Span at) {
        for (Type.Signal sig : op.type().signals()) {
            raise(sig.name(), sig.types(), false, at, op);
        }
        List<Type> formal = op.type().args();
        if (formal.size() != actual.size()) {
            error(at, op + " takes " + formal.size() + " argument" + (formal.size() == 1 ? "" : "s") + ", not "
                    + actual.size());
            return false;
        }
        boolean ok = true;
        for (int i = 0; i < formal.size(); i++) {
            if (!assignable(actual.get(i), formal.get(i))) {
                error(nodes.get(i).span(), "argument " + (i + 1) + " of " + op + " must be of type " + formal.get(i)
                        + ", found " + actual.get(i));
                ok = false;
            }
        }
        return ok;
    }

    private void forStatement(Stmt.For f) {
        List<Type> yielded = null;
        if (f.call() instanceof Expr.Invoke invoke) {
            yielded = invoke(invoke, true);
        } else {
            check(f.call());
        }
        Scope saved = scope;
        scope = new Scope(scope, Scope.Level.BLOCK);
        List<Type> targets = new ArrayList<>();
        if (!f.decls().isEmpty()) {
            for (Symbol.Variable v : declareAll(f.decls(), Storage.LOCAL, false)) {
                targets.add(v.type());
            }
        } else {
            for (Name n : f.targets()) {
                targets.add(variable(n));
            }
        }
        if (yielded != null) {
            if (yielded.size() != targets.size()) {
                error(f.call().span(), "the iterator yields " + yielded.size() + " value"
                        + (yielded.size() == 1 ? "" : "s") + ", but the loop has " + targets.size() + " variable"
                        + (targets.size() == 1 ? "" : "s"));
            } else {
                for (int i = 0; i < targets.size(); i++) {
                    if (!assignable(yielded.get(i), targets.get(i))) {
                        error(f.call().span(), "the iterator yields a value of type " + yielded.get(i)
                                + ", but loop variable " + (i + 1) + " has type " + targets.get(i));
                    }
                }
            }
        }
        loopDepth++;
        body(f.body());
        loopDepth--;
        scope = saved;
    }

    private void tagCase(Stmt.TagCase t) {
        Type subject = check(t.subject());
        SelectorType tagged = subject instanceof SelectorType st && st.isTagged() ? st : null;
        if (tagged == null && subject != Type.ERROR) {
            error(t.subject().span(), "tagcase needs a oneof or variant, found " + subject);
        }
        Set<String> seen = new HashSet<>();
        for (Stmt.TagArm arm : t.arms()) {
            Scope saved = scope;
            scope = new Scope(scope, Scope.Level.BLOCK);
            Type declared = null;
            if (arm.variable() != null) {
                List<Symbol.Variable> v = declareAll(List.of(arm.variable()), Storage.LOCAL, false);
                declared = v.isEmpty() ? null : v.get(0).type();
            }
            for (Name tag : arm.tags()) {
                if (!seen.add(tag.text())) {
                    error(tag.span(), "tag " + tag.text() + " appears twice");
                }
                if (tagged == null) {
                    continue;
                }
                Type field = tagged.field(tag.text());
                if (field == null) {
                    error(tag.span(), subject + " has no tag " + tag.text());
                } else if (declared != null && declared != Type.ERROR && field != Type.ERROR
                        && !declared.equals(field)) {
                    error(arm.variable().span(), "tag " + tag.text() + " has type " + field + ", not " + declared);
                }
            }
            body(arm.body());
            scope = saved;
        }
        if (t.others() != null) {
            if (tagged != null && tagged.fields().stream().allMatch(f -> seen.contains(f.name()))) {
                // as PCLU: an others arm that can never be taken is a mistake
                error(t.others().span(), "the others arm is not allowed: every tag of " + subject + " has an arm");
            }
            body(t.others());
        } else if (tagged != null) {
            for (Type.Field f : tagged.fields()) {
                if (!seen.contains(f.name())) {
                    error(t.subject().span(), "tagcase does not handle tag " + f.name()
                            + " and has no others arm");
                    break;
                }
            }
        }
    }

    // ---------------------------------------------------------------- expressions

    /** The type of an expression that must yield one value. */
    Type check(Expr e) {
        Den den = denote(e);
        return switch (den) {
            case Den.Value v -> v.type();
            case Den.Var v -> typeOf(v.variable());
            case Den.ParamValue p -> concrete(p.param().type());
            case Den.Routine r -> r.ref().type();
            case Den.TypeDen t -> {
                error(e.span(), "a type cannot be used as a value");
                yield Type.ERROR;
            }
            case Den.TypeSetDen t -> {
                error(e.span(), "a type set cannot be used as a value");
                yield Type.ERROR;
            }
            case Den.Multi m -> {
                error(e.span(), m.types().isEmpty() ? "the invocation returns no value"
                        : "the invocation returns " + m.types().size() + " values where one is needed");
                yield Type.ERROR;
            }
            case Den.Error err -> Type.ERROR;
        };
    }

    /** What an expression denotes; the result is recorded. */
    Den denote(Expr e) {
        Den known = out.denotation(e);
        if (known != null) {
            return known;
        }
        return record(e, compute(e));
    }

    private Den value(Type t) {
        return t == Type.ERROR ? Den.ERROR : new Den.Value(t);
    }

    private Den compute(Expr e) {
        switch (e) {
            case Expr.IntLit i -> {
                return value(intType());
            }
            case Expr.RealLit r -> {
                return value(simple("real_"));
            }
            case Expr.CharLit c -> {
                return value(simple("char_"));
            }
            case Expr.StringLit s -> {
                return value(stringType());
            }
            case Expr.BoolLit b -> {
                return value(boolType());
            }
            case Expr.NilLit n -> {
                return value(simple("null_"));
            }
            case Expr.Ident id -> {
                return identifier(id.name(), List.of(), id.span(), null);
            }
            case Expr.BracketRef r -> {
                return identifier(r.name(), r.arguments(), r.span(), r);
            }
            case Expr.TypeExpr t -> {
                Type type = resolveType(t.type(), false);
                return type == Type.ERROR ? Den.ERROR : new Den.TypeDen(type);
            }
            case Expr.Op op -> {
                Type owner = resolveType(op.type(), false);
                OpRef ref = operation(owner, op.name().text(), op.parameters(), op.span());
                if (ref == null) {
                    return Den.ERROR;
                }
                if (ref.routine() != null) {
                    record(op.name(), ref.routine());
                }
                return new Den.Routine(ref);
            }
            case Expr.Force f -> {
                Type t = resolveType(f.type(), false);
                ApplyType type = proc(List.of(Type.ANY), List.of(t), "wrong_type");
                return new Den.Routine(new OpRef(null, "force", null, List.of(t), type));
            }
            case Expr.Invoke i -> {
                List<Type> results = invoke(i, false);
                if (results == null) {
                    return Den.ERROR;
                }
                return results.size() == 1 ? value(results.get(0)) : new Den.Multi(results);
            }
            case Expr.RecordCons r -> {
                return value(recordConstructor(r));
            }
            case Expr.ArrayCons a -> {
                return value(arrayConstructor(a));
            }
            case Expr.Get g -> {
                Type object = check(g.object());
                return value(sugar(g, object, "get_" + g.selector().text(), List.of(object), List.of(g.object())));
            }
            case Expr.Fetch f -> {
                Type object = check(f.object());
                Type index = check(f.index());
                return value(sugar(f, object, "fetch", List.of(object, index), List.of(f.object(), f.index())));
            }
            case Expr.Up u -> {
                return value(convert(u.operand(), u.span(), true));
            }
            case Expr.Down d -> {
                return value(convert(d.operand(), d.span(), false));
            }
            case Expr.Not n -> {
                Type operand = check(n.operand());
                Type t = sugar(n, operand, "not", List.of(operand), List.of(n.operand()));
                fold(n, List.of(n.operand()), false);
                return value(t);
            }
            case Expr.Minus m -> {
                Type operand = check(m.operand());
                Type t = sugar(m, operand, "minus", List.of(operand), List.of(m.operand()));
                fold(m, List.of(m.operand()), false);
                return value(t);
            }
            case Expr.Binary b -> {
                return value(binary(b));
            }
            case Expr.Bad b -> {
                return Den.ERROR;
            }
        }
    }

    /**
     * {@code name} or {@code name[arguments]}.
     *
     * @param bracket the bracket expression, or {@code null} for a plain name
     */
    private Den identifier(Name name, List<Expr> arguments, Span at, Expr.BracketRef bracket) {
        String text = name.text();
        Symbol s = scope.lookup(text);
        if (s == null) {
            if (text.equals("array") || text.equals("sequence")) {
                Type t = named(name, arguments, at);
                return t == Type.ERROR ? Den.ERROR : new Den.TypeDen(t);
            }
            error(name.span(), "undefined name " + text);
            arguments.forEach(this::denote);
            return Den.ERROR;
        }
        record(name, s);
        external(name, s);
        Den den;
        switch (s) {
            case Symbol.Variable v -> den = new Den.Var(v);
            case Symbol.Param p -> den = p.isType() ? new Den.TypeDen(concrete(new ParamType(p)))
                    : new Den.ParamValue(p);
            case Symbol.Constant k -> den = concrete(denotation(k));
            case Symbol.Routine r -> {
                OpRef ref = routineRef(r, arguments, at);
                return ref == null ? Den.ERROR : new Den.Routine(concrete(ref));
            }
            case Symbol.Cluster c -> {
                Type t = named(name, arguments, at);
                return t == Type.ERROR ? Den.ERROR : new Den.TypeDen(t);
            }
        }
        if (bracket == null) {
            return den;
        }
        // name[...] where the name is not a parameterized module
        switch (den) {
            case Den.TypeDen t -> {
                error(at, text + " has no parameters");
                return Den.ERROR;
            }
            case Den.TypeSetDen t -> {
                error(at, "a type set cannot be used here");
                return Den.ERROR;
            }
            case Den.Error err -> {
                arguments.forEach(this::denote);
                return Den.ERROR;
            }
            default -> {
            }
        }
        Type object = den instanceof Den.Var v ? typeOf(v.variable())
                : den instanceof Den.ParamValue p ? p.param().type()
                        : den instanceof Den.Value v ? v.type() : ((Den.Routine) den).ref().type();
        if (arguments.size() != 1) {
            arguments.forEach(this::check);
            error(at, "an element is selected with exactly one index");
            return Den.ERROR;
        }
        Expr.Ident objectExpr = new Expr.Ident(name, name.span());
        out.denotations.put(objectExpr, den);
        out.objects.put(bracket, objectExpr);
        Type index = check(arguments.get(0));
        return value(sugar(bracket, object, "fetch", List.of(object, index), List.of(objectExpr, arguments.get(0))));
    }

    /** The result type of the operation that a piece of sugar stands for. */
    private Type sugar(Node node, Type owner, String operation, List<Type> actual, List<? extends Node> nodes) {
        OpRef op = operation(owner, operation, List.of(), node.span());
        if (op == null) {
            return Type.ERROR;
        }
        out.operations.put(node, op);
        arguments(op, actual, nodes, node.span());
        if (op.type().isIter() || op.type().results().size() != 1) {
            error(node.span(), op + " does not return one value");
            return Type.ERROR;
        }
        return op.type().results().get(0);
    }

    private Type binary(Expr.Binary b) {
        Type left = check(b.left());
        Type right = check(b.right());
        Type bool = boolType();
        if (b.op().isConditional()) {
            if (!assignable(left, bool)) {
                error(b.left().span(), "the operand of " + b.op().symbol() + " must be of type bool, found " + left);
            }
            if (!assignable(right, bool)) {
                error(b.right().span(), "the operand of " + b.op().symbol() + " must be of type bool, found " + right);
            }
            return bool;
        }
        Type result = sugar(b, left, b.op().operation(), List.of(left, right), List.of(b.left(), b.right()));
        if (b.negated() && !assignable(result, bool)) {
            error(b.opSpan(), "a negated operator needs a result of type bool");
        }
        fold(b, List.of(b.left(), b.right()), b.negated());
        return result;
    }

    /** Computes an operator expression of constants when compiling, as PCLU does (see {@link Constants}). */
    private void fold(Expr e, List<Expr> operands, boolean negate) {
        if (!library) {
            constants().fold(e, out.operation(e), operands, negate);
        }
    }

    /** {@code up(e)} and {@code down(e)}. */
    private Type convert(Expr operand, Span at, boolean up) {
        Type t = check(operand);
        if (cluster == null) {
            error(at, (up ? "up" : "down") + " can only be used inside a cluster");
            return Type.ERROR;
        }
        Type rep = repType(cluster, at);
        Type abstractType = selfType(cluster);
        Type from = up ? rep : abstractType;
        Type to = up ? abstractType : rep;
        if (!assignable(t, from) || t == Type.ANY && from != Type.ANY) {
            error(operand.span(), (up ? "up" : "down") + " needs a value of type " + from + ", found " + t);
        }
        return to;
    }

    private Type recordConstructor(Expr.RecordCons r) {
        Type t = resolveType(r.type(), false);
        SelectorType st = t instanceof SelectorType s && !s.isTagged() ? s : null;
        if (st == null && t != Type.ERROR && extended) {
            // T${a: x, b: y} stands for T$create(struct[a: ta, b: tb]${a: x, b: y})
            List<Type.Field> fields = new ArrayList<>();
            for (Expr.Field f : r.fields()) {
                Type value = check(f.value());
                for (Name n : f.names()) {
                    fields.add(new Type.Field(n.text(), value));
                }
            }
            Type argument = new SelectorType(TypeSpec.SelectorKind.STRUCT, fields);
            return sugar(r, t, "create", List.of(argument), List.of(r));
        }
        if (st == null && t != Type.ERROR) {
            error(r.type().span(), "a constructor with braces needs a record or struct type, found " + t);
        }
        Set<String> seen = new HashSet<>();
        for (Expr.Field f : r.fields()) {
            Type value = check(f.value());
            for (Name n : f.names()) {
                if (!seen.add(n.text())) {
                    error(n.span(), "selector " + n.text() + " appears twice");
                }
                if (st == null) {
                    continue;
                }
                Type field = st.field(n.text());
                if (field == null) {
                    error(n.span(), t + " has no selector " + n.text());
                } else if (!assignable(value, field)) {
                    error(f.value().span(), "selector " + n.text() + " has type " + field + ", found " + value);
                }
            }
        }
        if (st != null) {
            for (Type.Field f : st.fields()) {
                if (!seen.contains(f.name())) {
                    error(r.span(), "the constructor gives no value for selector " + f.name());
                    break;
                }
            }
        }
        return st == null ? Type.ERROR : t;
    }

    private Type arrayConstructor(Expr.ArrayCons a) {
        Type t = resolveType(a.type(), false);
        Type element = Type.ERROR;
        boolean array = isBuiltin(t, "array_");
        if (array || isBuiltin(t, "sequence_")) {
            element = ((ClusterType) t).args().get(0) instanceof Type et ? et : Type.ERROR;
        } else if (t != Type.ERROR && extended) {
            return constructorSugar(a, t);
        } else if (t != Type.ERROR) {
            error(a.type().span(), "a constructor with brackets needs an array or sequence type, found " + t);
            t = Type.ERROR;
        }
        if (a.low() != null) {
            Type low = check(a.low());
            if (!assignable(low, intType())) {
                error(a.low().span(), "the low bound must be of type int, found " + low);
            }
            if (!array && t != Type.ERROR) {
                error(a.low().span(), "a sequence constructor has no low bound");
            }
        }
        for (Expr e : a.elements()) {
            Type et = check(e);
            if (!assignable(et, element)) {
                error(e.span(), "the element must be of type " + element + ", found " + et);
            }
        }
        return t;
    }

    /**
     * After {@code # extend}, a bracket constructor of another type stands for an operation of
     * that type: {@code T$[]} for {@code T$new()}, {@code T$[low:]} for {@code T$create(low)},
     * {@code T$[a, b]} for {@code T$cons(sequence[t]$[a, b])} and {@code T$[low: a, b]} for
     * {@code T$cons2(low, sequence[t]$[a, b])}, where {@code t} is the type of the first element.
     */
    private Type constructorSugar(Expr.ArrayCons a, Type t) {
        List<Type> actual = new ArrayList<>();
        List<Node> nodes = new ArrayList<>();
        if (a.low() != null) {
            actual.add(check(a.low()));
            nodes.add(a.low());
        }
        String operation;
        if (a.elements().isEmpty()) {
            operation = a.low() != null ? "create" : "new";
        } else {
            operation = a.low() != null ? "cons2" : "cons";
            Type element = check(a.elements().get(0));
            for (Expr e : a.elements()) {
                Type et = check(e);
                if (!assignable(et, element)) {
                    error(e.span(), "the element must be of type " + element + ", found " + et);
                }
            }
            actual.add(new ClusterType(builtin("sequence_"), List.of(element)));
            nodes.add(a);
        }
        return sugar(a, t, operation, actual, nodes);
    }

    /**
     * Checks an invocation.
     *
     * @param inFor whether this is the invocation of a for statement, which must be an iterator
     * @return the result types, or {@code null} if the invoked routine is unknown
     */
    private List<Type> invoke(Expr.Invoke i, boolean inFor) {
        Den target = denote(i.target());
        ApplyType type = null;
        String what = "the routine";
        switch (target) {
            case Den.Routine r -> {
                type = r.ref().type();
                what = r.ref().toString();
            }
            case Den.Var v -> type = typeOf(v.variable()) instanceof ApplyType a ? a : null;
            case Den.Value v -> type = v.type() instanceof ApplyType a ? a : null;
            case Den.ParamValue p -> type = concrete(p.param().type()) instanceof ApplyType a ? a : null;
            default -> {
            }
        }
        if (type == null) {
            if (!(target instanceof Den.Error) && !(target instanceof Den.Var v && typeOf(v.variable()) == Type.ERROR)) {
                error(i.target().span(), "this is not a procedure or iterator and cannot be invoked");
            }
            i.arguments().forEach(this::check);
            return null;
        }
        if (type.isIter() && !inFor) {
            error(i.span(), "an iterator can only be invoked by a for statement");
        } else if (!type.isIter() && inFor) {
            error(i.span(), "a for statement needs an iterator, " + what + " is a procedure");
        }
        List<Type> formal = type.args();
        if (formal.size() != i.arguments().size()) {
            i.arguments().forEach(this::check);
            error(i.span(), what + " takes " + formal.size() + " argument" + (formal.size() == 1 ? "" : "s")
                    + ", not " + i.arguments().size());
        } else {
            for (int k = 0; k < formal.size(); k++) {
                Type actual = check(i.arguments().get(k));
                if (!assignable(actual, formal.get(k))) {
                    error(i.arguments().get(k).span(), "argument " + (k + 1) + " of " + what + " must be of type "
                            + formal.get(k) + ", found " + actual);
                }
            }
        }
        for (Type.Signal sig : type.signals()) {
            raise(sig.name(), sig.types(), false, i.span(), target instanceof Den.Routine r ? r.ref() : null);
        }
        return type.results();
    }
}
