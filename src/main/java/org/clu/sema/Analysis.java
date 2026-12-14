package org.clu.sema;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

import org.clu.ast.Expr;
import org.clu.ast.Name;
import org.clu.ast.Node;
import org.clu.ast.TypeSpec;
import org.clu.diag.Diagnostic;
import org.clu.diag.Severity;
import org.clu.parse.ParseResult;

/**
 * The result of the static analysis of one source text: what every name refers to, the type of
 * every expression, and the operation behind every piece of syntactic sugar. The tables are
 * keyed by the identity of the syntax tree nodes.
 */
public final class Analysis {

    private final ParseResult parse;
    final List<Diagnostic> diagnostics = new ArrayList<>();
    final Map<Expr, Den> denotations = new IdentityHashMap<>();
    final Map<Node, OpRef> operations = new IdentityHashMap<>();
    final Map<Name, Symbol> symbols = new IdentityHashMap<>();
    final Map<TypeSpec, Type> types = new IdentityHashMap<>();
    final Map<Expr.BracketRef, Expr.Ident> objects = new IdentityHashMap<>();
    final List<Symbol.Routine> routines = new ArrayList<>();
    final List<Symbol.Cluster> clusters = new ArrayList<>();
    final List<ParseResult> includes = new ArrayList<>();

    Analysis(ParseResult parse) {
        this.parse = parse;
    }

    public ParseResult parse() {
        return parse;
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
        return denotations.get(e);
    }

    /**
     * The operation that a node stands for: the operator of a {@link Expr.Binary},
     * {@link Expr.Not} or {@link Expr.Minus}, the {@code get_} operation of a {@link Expr.Get},
     * the {@code fetch} of a {@link Expr.Fetch} or {@link Expr.BracketRef}, the {@code set_} or
     * {@code store} of a sugared assignment.
     */
    public OpRef operation(Node node) {
        return operations.get(node);
    }

    /**
     * The object of an element selection written as {@code name[index]}: an identifier
     * expression for the name, analyzed like any other expression. {@code null} if the bracket
     * expression is an instantiation and not an element selection.
     */
    public Expr.Ident object(Expr.BracketRef selection) {
        return objects.get(selection);
    }

    /** The symbol that an occurrence of a name declares or refers to, or {@code null}. */
    public Symbol symbol(Name name) {
        return symbols.get(name);
    }

    /** The type a type specification denotes, or {@code null}. */
    public Type type(TypeSpec spec) {
        return types.get(spec);
    }

    /** All routines defined in the text, operations of clusters included. */
    public List<Symbol.Routine> routines() {
        return Collections.unmodifiableList(routines);
    }

    public List<Symbol.Cluster> clusters() {
        return Collections.unmodifiableList(clusters);
    }
}
