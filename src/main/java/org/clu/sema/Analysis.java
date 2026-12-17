package org.clu.sema;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.clu.ast.Expr;
import org.clu.ast.Name;
import org.clu.ast.Node;
import org.clu.ast.TypeSpec;
import org.clu.diag.Diagnostic;
import org.clu.diag.Severity;
import org.clu.parse.ParseResult;
import org.clu.source.SourceText;

/**
 * The result of the static analysis of one source text: what every name refers to, the type of
 * every expression, and the operation behind every piece of syntactic sugar. The tables are
 * keyed by the identity of the syntax tree nodes.
 */
public final class Analysis {

    private final ParseResult parse;
    final List<Diagnostic> diagnostics = new ArrayList<>();
    /** The form of the library the unit is analyzed with; {@code null} for a unit of the library. */
    Library library;
    final Map<Expr, Den> denotations = new IdentityHashMap<>();
    final Map<Node, OpRef> operations = new IdentityHashMap<>();
    final Map<Name, Symbol> symbols = new IdentityHashMap<>();
    final Map<TypeSpec, Type> types = new IdentityHashMap<>();
    final Map<Expr.BracketRef, Expr.Ident> objects = new IdentityHashMap<>();
    final Map<Name, List<Object>> exceptionSources = new IdentityHashMap<>();
    final List<Symbol.Routine> routines = new ArrayList<>();
    final List<Symbol.Cluster> clusters = new ArrayList<>();
    final List<ParseResult> includes = new ArrayList<>();

    /**
     * The analysis of a text checked in the context of another one, such as an expression that
     * a debugger evaluates; what it does not record itself is looked up there. {@code null} for
     * the analysis of a compilation unit.
     */
    private final Analysis parent;

    Analysis(ParseResult parse) {
        this(parse, null);
    }

    Analysis(ParseResult parse, Analysis parent) {
        this.parse = parse;
        this.parent = parent;
        if (parent != null) {
            this.library = parent.library;
        }
    }

    public ParseResult parse() {
        return parse;
    }

    /** The form of the library the unit is analyzed with: the full library unless a program chose its front. */
    public Library library() {
        return library != null ? library : Library.get();
    }

    /**
     * The files brought in by {@code # include}, in the order of the directives. Their lexical
     * and syntactic problems are among {@link #diagnostics()}.
     */
    public List<ParseResult> includes() {
        return Collections.unmodifiableList(includes);
    }

    /**
     * The problems found by the analysis, including those in include files (they carry their
     * {@link Diagnostic#source()}); the problems of the analyzed text itself found by lexer and
     * parser are in {@link #parse()}.
     */
    public List<Diagnostic> diagnostics() {
        return Collections.unmodifiableList(diagnostics);
    }

    /** Whether the text has a lexical, syntactic or semantic error. */
    public boolean hasErrors() {
        return parse.hasErrors() || diagnostics.stream().anyMatch(d -> d.severity() == Severity.ERROR);
    }

    /** What an expression denotes, or {@code null} if the expression was not analyzed. */
    public Den denotation(Expr e) {
        Den d = denotations.get(e);
        return d == null && parent != null ? parent.denotation(e) : d;
    }

    /**
     * The operation that a node stands for: the operator of a {@link Expr.Binary},
     * {@link Expr.Not} or {@link Expr.Minus}, the {@code get_} operation of a {@link Expr.Get},
     * the {@code fetch} of a {@link Expr.Fetch} or {@link Expr.BracketRef}, the {@code set_} or
     * {@code store} of a sugared assignment.
     */
    public OpRef operation(Node node) {
        OpRef r = operations.get(node);
        return r == null && parent != null ? parent.operation(node) : r;
    }

    /**
     * The object of an element selection written as {@code name[index]}: an identifier
     * expression for the name, analyzed like any other expression. {@code null} if the bracket
     * expression is an instantiation and not an element selection.
     */
    public Expr.Ident object(Expr.BracketRef selection) {
        Expr.Ident id = objects.get(selection);
        return id == null && parent != null ? parent.object(selection) : id;
    }

    /** The symbol that an occurrence of a name declares or refers to, or {@code null}. */
    public Symbol symbol(Name name) {
        Symbol s = symbols.get(name);
        return s == null && parent != null ? parent.symbol(name) : s;
    }

    /** Every recorded occurrence of a name, declarations included, with its symbol. */
    public Map<Name, Symbol> names() {
        return Collections.unmodifiableMap(symbols);
    }

    /**
     * The source of an exception that has no operation behind it, such as an exception of a
     * procedure value; see {@link #exceptionSources(Name)}.
     */
    public static final Object UNKNOWN_SOURCE = new Object() {
        @Override
        public String toString() {
            return "unknown";
        }
    };

    /**
     * Where the exception or exit that a name of a when arm or resignal statement stands for
     * comes from: the operations ({@link OpRef}) that signal it, the {@code Stmt.Exit}
     * statements, and {@link #UNKNOWN_SOURCE} for an exception of a procedure value; failure
     * has no sources.
     */
    public List<Object> exceptionSources(Name name) {
        return Collections.unmodifiableList(exceptionSources.getOrDefault(name, List.of()));
    }

    /** Every node that stands for an operation, with the operation; see {@link #operation(Node)}. */
    public Map<Node, OpRef> operations() {
        return Collections.unmodifiableMap(operations);
    }

    /** The type a type specification denotes, or {@code null}. */
    public Type type(TypeSpec spec) {
        Type t = types.get(spec);
        return t == null && parent != null ? parent.type(spec) : t;
    }

    /** All routines defined in the text, operations of clusters included. */
    public List<Symbol.Routine> routines() {
        return Collections.unmodifiableList(routines);
    }

    public List<Symbol.Cluster> clusters() {
        return Collections.unmodifiableList(clusters);
    }

    /**
     * The units whose modules the text refers to, other than itself and the library: the source
     * texts of the units that define the modules it names, the types of its expressions and the
     * operations it invokes.
     */
    public Set<SourceText> referencedUnits() {
        Set<SourceText> units = Collections.newSetFromMap(new IdentityHashMap<>());
        Set<Object> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Symbol s : symbols.values()) {
            module(s, units);
        }
        for (Type t : types.values()) {
            type(t, units, seen);
        }
        for (OpRef r : operations.values()) {
            opRef(r, units, seen);
        }
        for (Den d : denotations.values()) {
            switch (d) {
                case Den.Value v -> type(v.type(), units, seen);
                case Den.Routine r -> opRef(r.ref(), units, seen);
                case Den.TypeDen t -> type(t.type(), units, seen);
                case Den.Multi m -> m.types().forEach(t -> type(t, units, seen));
                default -> {
                }
            }
        }
        units.remove(parse.source());
        for (Analysis a : library().sources()) {
            units.remove(a.parse().source());
        }
        for (Analysis a : library().specifications()) {
            units.remove(a.parse().source());
        }
        return units;
    }

    private static void module(Symbol s, Set<SourceText> units) {
        Symbol top = s instanceof Symbol.Routine r && r.owner() != null ? r.owner() : s;
        boolean library = top instanceof Symbol.Cluster c && c.isLibrary();
        if (top.unit() != null && !library) {
            units.add(top.unit());
        }
    }

    private static void opRef(OpRef r, Set<SourceText> units, Set<Object> seen) {
        if (r.routine() != null) {
            module(r.routine(), units);
        }
        if (r.owner() != null) {
            type(r.owner(), units, seen);
        }
        r.typeArgs().forEach(a -> arg(a, units, seen));
        if (r.type() != null) {
            type(r.type(), units, seen);
        }
    }

    private static void arg(TypeArg a, Set<SourceText> units, Set<Object> seen) {
        if (a instanceof Type t) {
            type(t, units, seen);
        }
    }

    private static void type(Type t, Set<SourceText> units, Set<Object> seen) {
        if (t == null || !seen.add(t)) {
            return;
        }
        switch (t) {
            case Type.ClusterType ct -> {
                module(ct.cluster(), units);
                ct.args().forEach(a -> arg(a, units, seen));
            }
            case Type.SelectorType st -> st.fields().forEach(f -> type(f.type(), units, seen));
            case Type.ApplyType at -> {
                at.args().forEach(x -> type(x, units, seen));
                at.results().forEach(x -> type(x, units, seen));
                at.signals().forEach(g -> g.types().forEach(x -> type(x, units, seen)));
            }
            default -> {
            }
        }
    }
}
