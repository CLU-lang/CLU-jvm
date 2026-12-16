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
     * An operation of the library that has no CLU body, as the target of a routine value: an
     * operation of a built-in type, of a selector type or of a routine type, a routine of no
     * type, or {@code force[t]}. The method of the routine value invokes it as the code of an
     * invocation does.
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

    /**
     * The home of a set of own variables: the instance of a cluster ({@code routine} is
     * {@code null}) or a routine instance. Every home exists once per program.
     */
    public record Holder(Symbol.Cluster cluster, List<TypeArg> clusterArgs, Instance routine) {

        public Holder {
            clusterArgs = List.copyOf(clusterArgs);
        }
    }

    /** Where an own variable lives: a field of the class of its home. */
    public record Own(Holder holder, String field) {
    }

    /** A local variable or argument of a routine instance, or an own variable. */
    public static final class Var {

        private final String name;
        private final Type type;
        private final Kind kind;
        private final Own own;
        private final boolean checked;

        public Var(String name, Type type, Kind kind) {
            this(name, type, kind, null, false);
        }

        public Var(String name, Type type, Kind kind, Own own) {
            this(name, type, kind, own, false);
        }

        public Var(String name, Type type, Kind kind, Own own, boolean checked) {
            if (checked && kind != Kind.REF) {
                throw new IllegalArgumentException("only a variable of kind REF is checked: " + name);
            }
            this.name = name;
            this.type = type;
            this.kind = kind;
            this.own = own;
            this.checked = checked;
        }

        /**
         * Whether a read of the variable checks that it was assigned: a variable of kind
         * {@code REF} that is declared without a value starts as Java {@code null}, and reading
         * it then signals {@code failure("uninitialized variable")}. Variables of the other kinds
         * read as zero, as in PCLU.
         */
        public boolean checked() {
            return checked;
        }

        /** Where the variable lives if it is an own variable; {@code null} for a local variable. */
        public Own own() {
            return own;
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
     * A routine as a value: an object with the method {@code call} (a procedure) or
     * {@code iter} (an iterator) of the interface for its kinds. There is one object for each
     * {@code target}, so values of the same routine are identical.
     *
     * @param target  the routine: an {@link Instance} written in CLU or a {@link BuiltinRef}
     * @param wrapper the code of the method: it invokes the routine with its arguments and
     *                passes on its results and exceptions
     */
    public record RoutineValue(Object target, Function wrapper) implements Expr {

        @Override
        public Kind kind() {
            return Kind.REF;
        }
    }

    /**
     * An invocation of a procedure value.
     *
     * @param target  the value
     * @param type    the type of the value, with actual parameters
     * @param params  the kinds of the arguments
     * @param results the kinds of the results, in order
     */
    public record CallValue(Expr target, Type.ApplyType type, List<Expr> args, List<Kind> params, List<Kind> results)
            implements Expr {

        public CallValue {
            args = List.copyOf(args);
            params = List.copyOf(params);
            results = List.copyOf(results);
        }

        @Override
        public Kind kind() {
            return results.size() == 1 ? results.get(0) : null;
        }
    }

    /** How a value is passed to or returned from a method of the runtime. */
    public enum Pass {
        /**
         * As the JVM type of its kind ({@code int} or {@code long}, {@code boolean}, {@code char},
         * {@code float}, an object); an int widens to a {@code long} parameter, and a
         * {@code long} result narrows to an int.
         */
        VALUE,
        /** As the {@code long} an array or sequence of a basic type stores. */
        LONG,
        /** Boxed the interpreter's way: int, bool, char and real as a {@link Long}. */
        BOXED
    }

    /**
     * An invocation of a public static method of the runtime ({@code org.clu.rt}), which
     * implements an operation of the library for both back ends. The class has one such method
     * of this name with this number of arguments. A parameter of type
     * {@link org.clu.rt.World} is not an argument: the generator passes the environment of the
     * program. A method that signals throws a {@link org.clu.rt.CluSignal}. A method with several
     * results returns them as a {@code long[]}.
     *
     * @param owner   the simple name of the class
     * @param method  the name of the method
     * @param args    the arguments
     * @param passes  how each argument is passed
     * @param results the kinds of the results
     * @param result  how the result is returned
     */
    public record CallStatic(String owner, String method, List<Expr> args, List<Pass> passes, List<Kind> results,
            Pass result) implements Expr {

        public CallStatic {
            args = List.copyOf(args);
            passes = List.copyOf(passes);
            results = List.copyOf(results);
            if (args.size() != passes.size()) {
                throw new IllegalArgumentException(args.size() + " arguments, " + passes.size() + " passes");
            }
        }

        @Override
        public Kind kind() {
            return results.size() == 1 ? results.get(0) : null;
        }
    }

    /**
     * An operation of the library that invokes operations of the types its type has as
     * parameters or fields, such as {@code array[t]$similar}, which invokes {@code t$similar},
     * or {@code record[a: t]$print}. The lowering writes its code for each type it is used
     * with ({@link Lower#generic}); it is a procedure of its own, which signals as a routine
     * written in CLU does.
     *
     * @param owner the type, with all parameters bound
     * @param name  the name of the operation
     */
    public record Generic(Type owner, String name) {

        /** The exceptions the operation signals, other than failure. */
        public List<String> signals() {
            return switch (name) {
                case "encode" -> List.of("not_possible");
                case "decode" -> List.of("end_of_file", "not_possible");
                case "fill_copy" -> List.of("negative_size");
                case "get_date", "file_date" -> List.of("not_possible");
                default -> List.of();
            };
        }

        @Override
        public String toString() {
            return owner == null ? name : owner + "$" + name;
        }
    }

    /**
     * An invocation of a {@link Generic} operation.
     *
     * @param results the kinds of the results, in order: none or one
     */
    public record CallGeneric(Generic op, List<Expr> args, List<Kind> results) implements Expr {

        public CallGeneric {
            args = List.copyOf(args);
            results = List.copyOf(results);
        }

        @Override
        public Kind kind() {
            return results.size() == 1 ? results.get(0) : null;
        }
    }

    /**
     * An operation of {@code int}, {@code bool}, {@code char}, {@code real} or {@code string}
     * that the generator translates inline or into an invocation of a typed method of the
     * runtime. The operation applies to the kind of its first argument: {@link Op#ADD} adds ints
     * with an int, longs with a long and reals with a float operand.
     */
    public enum Op {
        // arithmetic of int and real; the operands have the kind of the result
        ADD(2), SUB(2), MUL(2), DIV(2), MOD(2), POWER(2), NEG(1), ABS(1), MIN(2), MAX(2),
        // comparisons of int, bool, char, real and string
        EQ(2), LT(2), LE(2), GE(2), GT(2),
        // the operations of bool that evaluate both operands
        AND(2), OR(2),
        // conversions
        INT_PARSE(1), INT_UNPARSE(1), I2R(1), R2I(1), TRUNC(1), EXPONENT(1), MANTISSA(1), REAL_PARSE(1),
        REAL_UNPARSE(1), E_FORM(3), F_FORM(3), G_FORM(3), I2C(1), C2I(1),
        // string
        SIZE(1), FETCH(2), CONCAT(2), APPEND(2), C2S(1), EMPTY(1), SUBSTR(3), REST(2), INDEXS(2), INDEXC(2),
        // output to a stream; these have no result
        PUTS(2), PUTL(2), PUTC(2);

        private final int arity;

        Op(int arity) {
            this.arity = arity;
        }

        /** The number of arguments. */
        public int arity() {
            return arity;
        }
    }

    /** An operation of the basic types; see {@link Op}. {@code kind} is {@code null} for one without result. */
    public record Prim(Op op, List<Expr> args, Kind kind) implements Expr {

        public Prim {
            args = List.copyOf(args);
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

    /**
     * An operation of an array, sequence, record, struct, oneof or variant that the generator
     * translates inline. Values of these types are shared with the interpreter: arrays and
     * sequences store their elements as {@code long} or as objects, records and oneofs store
     * their values as objects, with the boxing of the interpreter (see {@link Agg}).
     */
    public enum AggOp {
        /** {@code array$fetch(a, i)} */
        A_FETCH(2),
        /** {@code array$store(a, i, v)} */
        A_STORE(3),
        A_SIZE(1), A_LOW(1), A_HIGH(1), A_EMPTY(1),
        /** {@code array$addh(a, v)} */
        A_ADDH(2),
        /** {@code array$addl(a, v)} */
        A_ADDL(2),
        A_REMH(1), A_REML(1), A_TOP(1), A_BOTTOM(1),
        /** {@code array$new()} */
        A_NEW(0),
        /** {@code array$create(low)} */
        A_CREATE(1),
        /** {@code sequence$fetch(s, i)} */
        S_FETCH(2),
        S_SIZE(1),
        /** {@code sequence$new()} */
        S_NEW(0),
        /** {@code get_f(r)}: {@code field} is the position of the selector */
        R_GET(1),
        /** {@code set_f(r, v)} */
        R_SET(2),
        /** {@code make_t(v)}: {@code field} is the tag */
        O_MAKE(1),
        /** {@code is_t(o)} */
        O_IS(1),
        /** {@code value_t(o)}, which signals {@code wrong_tag} */
        O_VALUE(1),
        /** {@code change_t(o, v)} */
        O_CHANGE(2);

        private final int arity;

        AggOp(int arity) {
            this.arity = arity;
        }

        public int arity() {
            return arity;
        }
    }

    /**
     * An operation of an aggregate type; see {@link AggOp}.
     *
     * @param field   the position of the selector for the operations of records and oneofs; 0
     *                otherwise
     * @param prim    whether the array or sequence stores its elements as {@code long}; false
     *                for the other types
     * @param element the kind of an element, field or tagged value
     * @param kind    the kind of the result; {@code null} for an operation without result
     */
    public record Agg(AggOp op, int field, boolean prim, Kind element, List<Expr> args, Kind kind) implements Expr {

        public Agg {
            args = List.copyOf(args);
        }
    }

    /**
     * {@code array[t]$[low: elements]}: the elements are computed in order and added at the
     * high end, as with {@code create(low)} and {@code addh}.
     *
     * @param low     the low bound; {@code null} for 1
     * @param prim    whether the array stores its elements as {@code long}
     */
    public record NewArray(boolean prim, Expr low, List<Expr> elements) implements Expr {

        public NewArray {
            elements = List.copyOf(elements);
        }

        @Override
        public Kind kind() {
            return Kind.REF;
        }
    }

    /** {@code sequence[t]$[elements]} */
    public record NewSeq(boolean prim, List<Expr> elements) implements Expr {

        public NewSeq {
            elements = List.copyOf(elements);
        }

        @Override
        public Kind kind() {
            return Kind.REF;
        }
    }

    /**
     * {@code r${f: v, ...}}: the values are computed in the order of the source text.
     *
     * @param values the values, in source order
     * @param source for each field in selector order: the position of its value in
     *               {@code values}
     */
    public record NewRecord(List<Expr> values, List<Integer> source) implements Expr {

        public NewRecord {
            values = List.copyOf(values);
            source = List.copyOf(source);
        }

        @Override
        public Kind kind() {
            return Kind.REF;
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

    /**
     * A declaration without initialization: no code, but it places the variables, which belong to
     * the block of the declaration. A variable declared before a loop and used only in its body
     * keeps its value from one iteration to the next.
     */
    public record Declare(List<Var> vars, Origin origin) implements Stmt {

        public Declare {
            vars = List.copyOf(vars);
        }
    }

    /** {@code target := value} */
    public record Assign(Var target, Expr value, Origin origin) implements Stmt {
    }

    /**
     * Assignment of the results of one invocation to several variables.
     *
     * @param call a {@link CallUser}, {@link CallStatic} or {@link CallValue}
     *             with as many results as targets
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

    /**
     * {@code for c: char in string$chars(string)}: the string is computed once; strings do not
     * change.
     */
    public record ForChars(Var var, Expr string, Stmt body, Origin origin) implements Stmt {
    }

    /**
     * {@code for v in array[t]$elements(a)}, {@code array[t]$indexes(a)} and the same iterators
     * of {@code sequence[t]}. The bounds are fixed when the loop starts; {@code elements} of an
     * array fails if the body has removed the element it is about to fetch.
     *
     * @param array   whether the subject is an array; else a sequence
     * @param indexes whether the loop yields the indexes; else the elements
     * @param prim    whether the subject stores its elements as {@code long}
     */
    public record ForElements(Var var, Expr subject, boolean array, boolean indexes, boolean prim, Stmt body,
            Origin origin) implements Stmt {
    }

    /** One arm of a tagcase statement; {@code variable} may be {@code null}. */
    public record TagArm(Var variable, Stmt body) {
    }

    /**
     * {@code tagcase subject ... end}.
     *
     * @param armOfTag for each tag: the position of its arm in {@code arms}, or -1 for the
     *                 others arm
     * @param others   the others arm, or {@code null} if there is none
     */
    public record TagCase(Expr subject, List<Integer> armOfTag, List<TagArm> arms, Stmt others, Origin origin)
            implements Stmt {

        public TagCase {
            armOfTag = List.copyOf(armOfTag);
            arms = List.copyOf(arms);
        }
    }

    /** {@code return} with no values, one value or several. */
    public record Return(List<Expr> values, Origin origin) implements Stmt {

        public Return {
            values = List.copyOf(values);
        }
    }

    public record Break(Origin origin) implements Stmt {
    }

    /**
     * {@code signal name(values)}: the routine ends with the exception. No handler of the routine
     * itself handles it.
     */
    public record Signal(String name, List<Expr> values, Origin origin) implements Stmt {

        public Signal {
            values = List.copyOf(values);
        }
    }

    /** {@code exit name(values)}: the exception goes to a handler of the routine. */
    public record Exit(String name, List<Expr> values, Origin origin) implements Stmt {

        public Exit {
            values = List.copyOf(values);
        }
    }

    /**
     * One arm of an except statement: {@code when names (variables): body}.
     *
     * @param anyArguments whether the arm was written with {@code (*)}: the exception results
     *                     are ignored
     * @param variables    the variables that receive the exception results
     */
    public record Handler(List<String> names, boolean anyArguments, List<Var> variables, Stmt body) {

        public Handler {
            names = List.copyOf(names);
            variables = List.copyOf(variables);
        }
    }

    /**
     * {@code body except when ... others (othersVar): others end}.
     *
     * @param othersVar the variable of the others arm that receives the exception name, or
     *                  {@code null}
     * @param others    the body of the others arm, or {@code null} if there is none
     */
    public record Except(Stmt body, List<Handler> handlers, Var othersVar, Stmt others, Origin origin)
            implements Stmt {

        public Except {
            handlers = List.copyOf(handlers);
        }
    }

    /** {@code body resignal names}: the named exceptions become exceptions of the routine. */
    public record Resignal(Stmt body, List<String> names, Origin origin) implements Stmt {

        public Resignal {
            names = List.copyOf(names);
        }
    }

    public record Continue(Origin origin) implements Stmt {
    }

    /**
     * {@code for vars in iterator(args) do body end} over an iterator written in CLU or over an
     * iterator value.
     *
     * @param declared whether the variables are declared by the for statement; else they are
     *                 variables of the routine that keep their last values after the loop
     * @param iterator the iterator instance, or {@code null} for an iterator value
     * @param target   the iterator value, or {@code null}
     * @param type     the type of the iterator, with actual parameters
     * @param site     the number of the for statement in its routine, unique in the routine
     */
    public record ForIter(List<Var> vars, boolean declared, Instance iterator, Expr target, Type.ApplyType type,
            List<Expr> args, Stmt body, int site, Origin origin) implements Stmt {

        public ForIter {
            vars = List.copyOf(vars);
            args = List.copyOf(args);
        }
    }

    /** {@code yield(values)} in an iterator. */
    public record Yield(List<Expr> values, Origin origin) implements Stmt {

        public Yield {
            values = List.copyOf(values);
        }
    }

    // ---------------------------------------------------------------- routines

    /**
     * The code of a routine instance.
     *
     * @param name    a readable name of the instance, such as {@code stack[int]$push}
     * @param params  the arguments, in order
     * @param results the kinds of the results; none for an iterator
     * @param yields  the kinds of the values an iterator yields; none for a procedure
     * @param body    the statements of the routine
     * @param source  the text of the unit that defines the routine
     * @param iter    whether the routine is an iterator
     * @param instance the routine instance; {@code null} for code that belongs to no routine
     *                instance, such as the initialization of own variables or the method of a
     *                routine value
     */
    public record Function(Instance instance, String name, List<Var> params, List<Kind> results, List<Kind> yields,
            Stmt body, SourceText source, boolean iter) {

        public Function {
            params = List.copyOf(params);
            results = List.copyOf(results);
            yields = List.copyOf(yields);
        }

        public boolean isIter() {
            return iter;
        }
    }
}
