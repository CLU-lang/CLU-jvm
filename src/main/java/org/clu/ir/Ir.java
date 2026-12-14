package org.clu.ir;

import java.util.List;

import org.clu.sema.Symbol;
import org.clu.sema.Type;
import org.clu.sema.TypeArg;
import org.clu.source.SourceText;
import org.clu.source.Span;

/**
 * The intermediate representation of the bytecode back end: a typed tree for one routine
 * instance, with all type parameters bound, every name resolved to a variable or a routine and
 * every operation bound to its implementation.
 *
 * <p>The tree is immutable, apart from the variables, which are identified by object identity.
 */
public final class Ir {

    private Ir() {
    }

    /** How a value is represented on the JVM. */
    public enum Kind {
        /** {@code int} with a 32-bit {@code int}. */
        INT,
        /** {@code int} with a 64-bit {@code int}. */
        LONG,
        BOOL,
        CHAR,
        /** {@code real}: single precision. */
        REAL,
        /** Every other value: an object. */
        REF;

        /** Whether values of this kind take two local variable slots and two stack entries. */
        public boolean isWide() {
            return this == LONG;
        }
    }

    /** Where a piece of the tree comes from: a source text and a span in it. */
    public record Origin(SourceText source, Span span) {

        /** The line of the start of the span, counted from 1. */
        public int line() {
            return source.position(span.start()).line();
        }
    }

    /** A routine instance: a routine together with the actual parameters of its cluster and its own. */
    public record Instance(Symbol.Routine routine, List<TypeArg> clusterArgs, List<TypeArg> routineArgs) {

        public Instance {
            clusterArgs = List.copyOf(clusterArgs);
            routineArgs = List.copyOf(routineArgs);
        }
    }

    /**
     * An operation that is implemented in Java: an operation of a built-in type, of a selector
     * type or of a routine type, or a routine of the library that has no CLU body.
     *
     * @param owner    the type, with actual parameters; {@code null} for a routine of no type
     * @param name     the operation name
     * @param typeArgs the actual parameters of the operation itself
     */
    public record BuiltinRef(Type owner, String name, List<TypeArg> typeArgs) {

        public BuiltinRef {
            typeArgs = List.copyOf(typeArgs);
        }

        @Override
        public String toString() {
            String params = typeArgs.isEmpty() ? "" : "[" + Type.join(typeArgs) + "]";
            return (owner == null ? "" : owner + "$") + name + params;
        }
    }

    /** A local variable or argument of a routine instance. */
    public static final class Var {

        private final String name;
        private final Type type;
        private final Kind kind;

        public Var(String name, Type type, Kind kind) {
            this.name = name;
            this.type = type;
            this.kind = kind;
        }

        public String name() {
            return name;
        }

        /** The CLU type, with the actual parameters of the instance. */
        public Type type() {
            return type;
        }

        public Kind kind() {
            return kind;
        }

        @Override
        public String toString() {
            return name;
        }
    }

    // ---------------------------------------------------------------- expressions

    public sealed interface Expr {

        /** The kind of the value; {@code null} for an invocation that returns no single value. */
        Kind kind();
    }

    /**
     * A constant.
     *
     * @param value an {@code Integer} ({@link Kind#INT}), {@code Long} ({@link Kind#LONG}),
     *              {@code Boolean}, {@code Character}, {@code Float} or, for {@link Kind#REF},
     *              a {@code String} or the null object
     */
    public record Const(Object value, Kind kind) implements Expr {
    }

    /** The value of a variable. */
    public record Local(Var var) implements Expr {

        @Override
        public Kind kind() {
            return var.kind();
        }
    }

    /**
     * An invocation of a routine instance written in CLU.
     *
     * @param results the kinds of the results, in order
     */
    public record CallUser(Instance callee, List<Expr> args, List<Kind> results) implements Expr {

        public CallUser {
            args = List.copyOf(args);
            results = List.copyOf(results);
        }

        @Override
        public Kind kind() {
            return results.size() == 1 ? results.get(0) : null;
        }
    }

    /**
     * An invocation of an operation implemented in Java.
     *
     * @param argKinds the kinds of the formal arguments
     * @param results  the kinds of the results, in order
     */
    public record CallBuiltin(BuiltinRef ref, List<Expr> args, List<Kind> argKinds, List<Kind> results)
            implements Expr {

        public CallBuiltin {
            args = List.copyOf(args);
            argKinds = List.copyOf(argKinds);
            results = List.copyOf(results);
        }

        @Override
        public Kind kind() {
            return results.size() == 1 ? results.get(0) : null;
        }
    }

    /** {@code left cand right} */
    public record Cand(Expr left, Expr right) implements Expr {

        @Override
        public Kind kind() {
            return Kind.BOOL;
        }
    }

    /** {@code left cor right} */
    public record Cor(Expr left, Expr right) implements Expr {

        @Override
        public Kind kind() {
            return Kind.BOOL;
        }
    }

    /** The negation of a bool, as in {@code a ~= b}. */
    public record Not(Expr operand) implements Expr {

        @Override
        public Kind kind() {
            return Kind.BOOL;
        }
    }

    // ---------------------------------------------------------------- statements

    public sealed interface Stmt {

        Origin origin();
    }

    public record Block(List<Stmt> statements, Origin origin) implements Stmt {

        public Block {
            statements = List.copyOf(statements);
        }
    }

    /** {@code target := value} */
    public record Assign(Var target, Expr value, Origin origin) implements Stmt {
    }

    /**
     * Assignment of the results of one invocation to several variables.
     *
     * @param call a {@link CallUser} or {@link CallBuiltin} with as many results as targets
     */
    public record MultiAssign(List<Var> targets, Expr call, Origin origin) implements Stmt {

        public MultiAssign {
            targets = List.copyOf(targets);
        }
    }

    /** An invocation whose results, if any, are discarded. */
    public record Eval(Expr value, Origin origin) implements Stmt {
    }

    /** {@code if tests[0] then bodies[0] elseif ... else otherwise end}; {@code otherwise} may be {@code null}. */
    public record If(List<Expr> tests, List<Stmt> bodies, Stmt otherwise, Origin origin) implements Stmt {

        public If {
            tests = List.copyOf(tests);
            bodies = List.copyOf(bodies);
        }
    }

    public record While(Expr test, Stmt body, Origin origin) implements Stmt {
    }

    /**
     * {@code for v: int in int$from_to(from, to)} or {@code int$from_to_by(from, to, by)}.
     *
     * @param by the step; {@code null} for 1
     */
    public record ForRange(Var var, Expr from, Expr to, Expr by, Stmt body, Origin origin) implements Stmt {
    }

    /** {@code return} with no values, one value or several. */
    public record Return(List<Expr> values, Origin origin) implements Stmt {

        public Return {
            values = List.copyOf(values);
        }
    }

    public record Break(Origin origin) implements Stmt {
    }

    public record Continue(Origin origin) implements Stmt {
    }

    // ---------------------------------------------------------------- routines

    /**
     * The code of a routine instance.
     *
     * @param name    a readable name of the instance, such as {@code stack[int]$push}
     * @param params  the arguments, in order
     * @param results the kinds of the results
     * @param body    the statements of the routine
     * @param source  the text of the unit that defines the routine
     */
    public record Function(Instance instance, String name, List<Var> params, List<Kind> results, Stmt body,
            SourceText source) {

        public Function {
            params = List.copyOf(params);
            results = List.copyOf(results);
        }
    }
}
