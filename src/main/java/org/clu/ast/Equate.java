package org.clu.ast;

import java.util.List;

import org.clu.source.Span;

/**
 * {@code name = expression} or {@code name = {t | t has ...}}.
 *
 * @param value   the constant or type, or {@code null} if the right side is a type set
 * @param typeSet the type set, or {@code null}
 */
public record Equate(Name name, Expr value, TypeSet typeSet, Span span) implements Definition {

    /** {@code {t | t has op: type, ... equates}} */
    public record TypeSet(Name parameter, List<OperDecl> operations, List<Equate> equates, Span span)
            implements Node {
    }

    /** {@code op1, op2[int]: proctype (...) ...} in a restriction. */
    public record OperDecl(List<OperName> names, TypeSpec type, Span span) implements Node {
    }

    /** An operation name with optional constant parameters. */
    public record OperName(Name name, List<Expr> parameters, Span span) implements Node {
    }

    /** A restriction of a {@code where} clause. */
    public sealed interface Restriction extends Node {

        Name parameter();
    }

    /** {@code t has op: type, ...} */
    public record Has(Name parameter, List<OperDecl> operations, Span span) implements Restriction {
    }

    /**
     * {@code t in name} or {@code t in {s | s has ...}}.
     *
     * @param typeSetName the named type set, or {@code null}
     * @param typeSet     the type set written in place, or {@code null}
     */
    public record In(Name parameter, Name typeSetName, TypeSet typeSet, Span span) implements Restriction {
    }
}
