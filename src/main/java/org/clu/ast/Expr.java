package org.clu.ast;

import java.util.List;

import org.clu.source.Span;

/**
 * An expression. Syntactic sugar is kept as written: {@code a + b}, {@code a[i]} and {@code r.x}
 * are not yet calls of operations. Parentheses are not represented.
 */
public sealed interface Expr extends Node {

    record IntLit(long value, Span span) implements Expr {
    }

    record RealLit(double value, Span span) implements Expr {
    }

    record CharLit(char value, Span span) implements Expr {
    }

    /** A string literal; every character of the value is below 256. */
    record StringLit(String value, Span span) implements Expr {
    }

    record BoolLit(boolean value, Span span) implements Expr {
    }

    record NilLit(Span span) implements Expr {
    }

    /** A plain identifier: a variable, a constant, a routine or a type. */
    record Ident(Name name, Span span) implements Expr {
    }

    /** A type specification used as an expression, for example as an actual parameter. */
    record TypeExpr(TypeSpec type, Span span) implements Expr {
    }

    /**
     * {@code name[e, ...]} not followed by {@code $}: either the element fetch {@code a[i]} or an
     * instantiation such as {@code sort[int]}. Which one is decided by what the name denotes.
     */
    record BracketRef(Name name, List<Expr> arguments, Span span) implements Expr {
    }

    /** An operation of a type: {@code int$unparse}, {@code array[t]$fetch}, {@code t$op[int]}. */
    record Op(TypeSpec type, Name name, List<Expr> parameters, Span span) implements Expr {
    }

    /** {@code t${a: e, b, c: e}} */
    record RecordCons(TypeSpec type, List<Field> fields, Span span) implements Expr {
    }

    /** {@code names: value} in a record constructor. */
    record Field(List<Name> names, Expr value, Span span) implements Node {
    }

    /**
     * {@code t$[e, ...]} or {@code t$[low: e, ...]}.
     *
     * @param low the low bound, or {@code null}
     */
    record ArrayCons(TypeSpec type, Expr low, List<Expr> elements, Span span) implements Expr {
    }

    /** {@code object.selector} */
    record Get(Expr object, Name selector, Span span) implements Expr {
    }

    /** {@code object[index]} where the object is not a plain identifier. */
    record Fetch(Expr object, Expr index, Span span) implements Expr {
    }

    /** {@code target(arguments)} */
    record Invoke(Expr target, List<Expr> arguments, Span span) implements Expr {
    }

    /** {@code force[t]}, a procedure of type {@code proctype (any) returns (t) signals (wrong_type)}. */
    record Force(TypeSpec type, Span span) implements Expr {
    }

    /** {@code up(e)} */
    record Up(Expr operand, Span span) implements Expr {
    }

    /** {@code down(e)} */
    record Down(Expr operand, Span span) implements Expr {
    }

    /** {@code ~e} */
    record Not(Expr operand, Span span) implements Expr {
    }

    /** {@code -e} */
    record Minus(Expr operand, Span span) implements Expr {
    }

    /**
     * {@code left op right}.
     *
     * @param negated  whether the operator was written with a leading {@code ~}, as in {@code ~=}
     * @param opSpan   the range of the operator
     */
    record Binary(BinaryOp op, boolean negated, Expr left, Expr right, Span opSpan, Span span) implements Expr {
    }

    /** An expression that could not be parsed. */
    record Bad(Span span) implements Expr {
    }
}
