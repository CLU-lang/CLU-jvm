package org.clu.ast;

import java.util.List;

import org.clu.source.Span;

/** A statement. */
public sealed interface Stmt extends Node {

    /** {@code a, b: int} */
    record Decl(List<Name> names, TypeSpec type, Span span) implements Node {
    }

    /** The equates and statements between two delimiters, for example between {@code then} and {@code end}. */
    record Body(List<Equate> equates, List<Stmt> statements, Span span) implements Node {
    }

    /** {@code x: int} as a statement. */
    record DeclStmt(Decl decl, Span span) implements Stmt {
    }

    /** {@code a: int, b: string := e}; the expression yields one value per declared variable. */
    record DeclInit(List<Decl> decls, Expr value, Span span) implements Stmt {
    }

    /** {@code a, b := e1, e2} or {@code a, b := e} */
    record Assign(List<Name> targets, List<Expr> values, Span span) implements Stmt {
    }

    /** {@code a[i] := e} or {@code r.x := e} */
    record SugarAssign(Expr target, Expr value, Span span) implements Stmt {
    }

    /** An invocation used as a statement. */
    record InvokeStmt(Expr invocation, Span span) implements Stmt {
    }

    /**
     * {@code if ... then ... elseif ... else ... end}.
     *
     * @param otherwise the {@code else} body, or {@code null}
     */
    record If(List<IfArm> arms, Body otherwise, Span span) implements Stmt {
    }

    record IfArm(Expr test, Body body, Span span) implements Node {
    }

    record While(Expr test, Body body, Span span) implements Stmt {
    }

    /**
     * {@code for vars in call do ... end}.
     *
     * @param decls   newly declared loop variables; empty if the loop uses existing variables
     * @param targets existing variables; empty if the loop declares its variables
     * @param call    the iterator invocation
     */
    record For(List<Decl> decls, List<Name> targets, Expr call, Body body, Span span) implements Stmt {
    }

    /**
     * {@code tagcase e tag ... others: ... end}.
     *
     * @param others the {@code others} body, or {@code null}
     */
    record TagCase(Expr subject, List<TagArm> arms, Body others, Span span) implements Stmt {
    }

    /**
     * {@code tag a, b (x: t): body}.
     *
     * @param variable the declared variable, or {@code null}
     */
    record TagArm(List<Name> tags, Decl variable, Body body, Span span) implements Node {
    }

    record Return(List<Expr> values, Span span) implements Stmt {
    }

    record Yield(List<Expr> values, Span span) implements Stmt {
    }

    record Signal(Name name, List<Expr> arguments, Span span) implements Stmt {
    }

    record Exit(Name name, List<Expr> arguments, Span span) implements Stmt {
    }

    record Break(Span span) implements Stmt {
    }

    record Continue(Span span) implements Stmt {
    }

    /** {@code begin ... end} */
    record Begin(Body body, Span span) implements Stmt {
    }

    /**
     * {@code statement except when ... others ... end}.
     *
     * @param others the {@code others} arm, or {@code null}
     */
    record Except(Stmt statement, List<Handler> handlers, OthersArm others, Span span) implements Stmt {
    }

    /**
     * {@code when a, b (x: int): body}, {@code when a (*): body} or {@code when a: body}.
     *
     * @param anyArguments whether the arm was written with {@code (*)}
     * @param decls        the declared variables for the exception results; empty otherwise
     */
    record Handler(List<Name> names, boolean anyArguments, List<Decl> decls, Body body, Span span)
            implements Node {
    }

    /**
     * {@code others (name: string): body}.
     *
     * @param variable the variable for the exception name, or {@code null}
     */
    record OthersArm(Decl variable, Body body, Span span) implements Node {
    }

    /** {@code statement resignal a, b} */
    record Resignal(Stmt statement, List<Name> names, Span span) implements Stmt {
    }

    /** A statement that could not be parsed. */
    record Bad(Span span) implements Stmt {
    }
}
