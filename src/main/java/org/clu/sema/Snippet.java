package org.clu.sema;

import java.util.List;
import java.util.Map;

import org.clu.LanguageOptions;
import org.clu.ast.Expr;
import org.clu.diag.Diagnostic;
import org.clu.diag.Severity;
import org.clu.parse.Parser;
import org.clu.source.SourceText;

/**
 * An expression checked as if it stood before a statement of a routine: an expression that a
 * debugger evaluates while the routine is paused there, such as a watch or the condition of a
 * breakpoint.
 *
 * <p>The expression sees what the statement sees: the arguments, own variables and equates of
 * the routine and of its cluster, the top-level modules and equates, and the local variables
 * and block equates that the caller passes as visible. Local variables declared elsewhere in
 * the routine are not visible.
 *
 * <p>An expression in a routine with parameters, or in an operation of a cluster with
 * parameters, is checked either for every instance, so that it may use only what the
 * {@code where} clauses require, or for one instance, so that the parameters stand for the
 * actual types and constants of that instance.
 */
public final class Snippet {

    private final Analysis analysis;
    private final Expr expression;
    private final Type type;
    private final String error;
    private final boolean syntaxError;

    private Snippet(Analysis analysis, Expr expression, Type type, String error) {
        this(analysis, expression, type, error, false);
    }

    private Snippet(Analysis analysis, Expr expression, Type type, String error, boolean syntaxError) {
        this.analysis = analysis;
        this.expression = expression;
        this.type = type;
        this.error = error;
        this.syntaxError = syntaxError;
    }

    /**
     * Parses and checks an expression for every instance of the routine.
     *
     * @param unit    the analysis of the unit that defines {@code routine}
     * @param visible the local variables and block equates visible at the statement
     */
    public static Snippet check(String text, LanguageOptions options, Analysis unit, Symbol.Routine routine,
            List<? extends Symbol> visible) {
        return check(text, options, unit, routine, visible, Map.of());
    }

    /**
     * Parses and checks an expression for one instance of the routine.
     *
     * @param unit     the analysis of the unit that defines {@code routine}
     * @param visible  the local variables and block equates visible at the statement
     * @param instance the actual parameters of the routine and of its cluster; empty to check
     *                 for every instance
     */
    public static Snippet check(String text, LanguageOptions options, Analysis unit, Symbol.Routine routine,
            List<? extends Symbol> visible, Map<Symbol.Param, TypeArg> instance) {
        Parser.Expression parsed = Parser.parseExpression(new SourceText("expression", text), options);
        Analysis analysis = new Analysis(parsed.parse(), unit);
        for (Diagnostic d : parsed.parse().diagnostics()) {
            if (d.severity() == Severity.ERROR) {
                return new Snippet(analysis, parsed.expression(), Type.ERROR, d.message(), true);
            }
        }
        if (routine.scope == null) {
            return new Snippet(analysis, parsed.expression(), Type.ERROR, "the routine has no body");
        }
        // the routine's own scope also holds its top-level local variables, visible or not
        Scope inRoutine = new Scope(routine.scope.parent, Scope.Level.ROUTINE);
        inRoutine.putAll(routine.scope,
                s -> !(s instanceof Symbol.Variable v && v.storage() == Symbol.Variable.Storage.LOCAL));
        Scope here = new Scope(inRoutine, Scope.Level.BLOCK);
        for (Symbol s : visible) {
            here.put(s);
        }
        Checker checker = new Checker(analysis, here, false, false);
        checker.options(options);
        Type type = checker.snippet(routine, here, parsed.expression(), instance);
        for (Diagnostic d : analysis.diagnostics()) {
            if (d.severity() == Severity.ERROR) {
                return new Snippet(analysis, parsed.expression(), Type.ERROR, d.message());
            }
        }
        if (type == Type.ERROR) {
            return new Snippet(analysis, parsed.expression(), type, "the expression has no value");
        }
        return new Snippet(analysis, parsed.expression(), type, null);
    }

    /** What the expression's syntax tree is analyzed in; it falls back on the unit's analysis. */
    public Analysis analysis() {
        return analysis;
    }

    public Expr expression() {
        return expression;
    }

    /**
     * The type of the expression, in terms of the routine's parameters or, if it was checked
     * for one instance, of the actual ones; {@link Type#ERROR} on an error.
     */
    public Type type() {
        return type;
    }

    /** What is wrong with the expression, or {@code null}. */
    public String error() {
        return error;
    }

    /** Whether the error is in the syntax of the expression, so that no instance can mend it. */
    public boolean syntaxError() {
        return syntaxError;
    }

    /** Whether the expression is of type bool. */
    public boolean isBool() {
        return type instanceof Type.ClusterType ct && ct.cluster().isLibrary() && ct.cluster().name().equals("bool_")
                && ct.args().isEmpty();
    }

    /** Whether the value of the expression may be assigned to a variable of type {@code to}. */
    public boolean assignableTo(Type to) {
        return error == null && Checker.assignable(type, to);
    }
}
