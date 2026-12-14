package org.clu.sema;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.clu.LanguageOptions;
import org.clu.ast.Expr;
import org.clu.ast.Name;
import org.clu.ast.TypeSpec;
import org.clu.rt.CluSignal;
import org.clu.rt.Ints;
import org.clu.rt.Reals;
import org.clu.source.Span;

/**
 * Evaluates the value of an equate when the program is compiled, as the reference compiler
 * does. The value must be a constant: literals, other equates, routines, and invocations of the
 * operations of null, bool, int, real, char, string, sequence, oneof and struct whose arguments
 * are constants. A variable, a parameter in an argument, any other invocation, a record, array
 * or variant constructor, up and down are errors, and so is an invocation that signals.
 *
 * <p>The evaluated values are only used to find these errors; a program computes its equates
 * when it runs, with the same arithmetic ({@link Ints}, {@link Reals}).
 */
final class Constants {

    /** Not a constant whose value is known: already reported, or allowed without a value. */
    private static final Object UNKNOWN = new Object();
    private static final Object NIL = new Object();

    private record Tagged(String tag, Object value) {
    }

    /** A routine as a value; routines are compared by what they denote. */
    private record Routine(String name) {
    }

    /** What the evaluation needs from the checker. */
    interface Context {
        /** Reports an error. */
        void error(Span at, String message);

        /** Makes sure the equate is checked and evaluated (it may come later in the text). */
        void resolve(Symbol.Constant equate);
    }

    private final Analysis out;
    private final Ints ints;
    private final LanguageOptions options;
    private final Context context;
    private final Map<Symbol.Constant, Object> values = new IdentityHashMap<>();

    Constants(Analysis out, LanguageOptions options, Context context) {
        this.out = out;
        this.ints = new Ints(options);
        this.options = options;
        this.context = context;
    }

    /** Evaluates the value of an equate whose denotation has been computed. */
    void evaluate(Symbol.Constant equate) {
        Expr value = equate.node().value();
        Object v;
        if (value instanceof Expr.Ident id && out.symbols.get(id.name()) instanceof Symbol.Param) {
            v = UNKNOWN; // an equate may stand for a parameter
        } else {
            v = eval(value);
        }
        values.put(equate, v);
    }

    private void error(Span at, String message) {
        context.error(at, message);
    }

    /** The values of operator expressions whose operands are constants. */
    private final Map<Expr, Object> folded = new IdentityHashMap<>();
    /** Operator expressions of constants that signal; already reported. */
    private final Map<Expr, Boolean> signaled = new IdentityHashMap<>();
    /** Whether the last {@link #applyValues} reported an exception. */
    private boolean lastSignaled;

    /**
     * Computes an operator expression ({@code a + b}, {@code -a}, {@code ~a}) whose operands are
     * literals, equates with a value of a built-in type, or operator expressions computed in
     * this way, as PCLU does when it compiles any expression. An exception that it signals is
     * an error. Called by the checker for each operator expression, inner ones first.
     */
    void fold(Expr e, OpRef op, List<Expr> operands, boolean negate) {
        if (op == null) {
            return;
        }
        List<Object> values = new ArrayList<>();
        for (Expr x : operands) {
            Object v = operand(x);
            if (!scalar(v)) {
                return;
            }
            values.add(v);
        }
        lastSignaled = false;
        Object v = applyValues(op, values, e.span(), false);
        if (lastSignaled) {
            signaled.put(e, true);
        } else if (scalar(v)) {
            folded.put(e, negate && v instanceof Boolean b ? !b : v);
        }
    }

    private static boolean scalar(Object v) {
        return v instanceof Long || v instanceof Float || v instanceof Character || v instanceof String
                || v instanceof Boolean || v == NIL;
    }

    /** The value of an operand of an operator expression, if it is a constant. */
    private Object operand(Expr x) {
        switch (x) {
            case Expr.IntLit i -> {
                return i.value();
            }
            case Expr.RealLit r -> {
                return (float) r.value();
            }
            case Expr.CharLit c -> {
                return c.value();
            }
            case Expr.StringLit s -> {
                return s.value();
            }
            case Expr.BoolLit b -> {
                return b.value();
            }
            case Expr.NilLit n -> {
                return NIL;
            }
            case Expr.Ident id -> {
                return out.symbols.get(id.name()) instanceof Symbol.Constant k ? values.getOrDefault(k, UNKNOWN)
                        : UNKNOWN;
            }
            default -> {
                return folded.getOrDefault(x, UNKNOWN);
            }
        }
    }

    private Object eval(Expr e) {
        if (folded.containsKey(e)) {
            return folded.get(e);
        }
        if (signaled.containsKey(e)) {
            return UNKNOWN;
        }
        switch (e) {
            case Expr.IntLit i -> {
                return i.value();
            }
            case Expr.RealLit r -> {
                return (float) r.value();
            }
            case Expr.CharLit c -> {
                return c.value();
            }
            case Expr.StringLit s -> {
                return s.value();
            }
            case Expr.BoolLit b -> {
                return b.value();
            }
            case Expr.NilLit n -> {
                return NIL;
            }
            case Expr.Ident id -> {
                return name(id.name());
            }
            case Expr.Op op -> {
                return routine(e);
            }
            case Expr.Force f -> {
                return routine(e);
            }
            case Expr.BracketRef b -> {
                if (out.denotations.get(e) instanceof Den.Routine) {
                    return routine(e);
                }
                OpRef op = out.operations.get(e);
                Expr.Ident object = out.objects.get(b);
                if (op == null || object == null || b.arguments().size() != 1) {
                    return UNKNOWN;
                }
                return apply(op, List.of(object, b.arguments().get(0)), e.span());
            }
            case Expr.Get g -> {
                return sugar(e, List.of(g.object()));
            }
            case Expr.Fetch f -> {
                return sugar(e, List.of(f.object(), f.index()));
            }
            case Expr.Not n -> {
                return sugar(e, List.of(n.operand()));
            }
            case Expr.Minus m -> {
                return sugar(e, List.of(m.operand()));
            }
            case Expr.Binary b -> {
                if (b.op().isConditional()) {
                    return conditional(b);
                }
                return sugar(e, List.of(b.left(), b.right()));
            }
            case Expr.Invoke i -> {
                Den target = out.denotations.get(i.target());
                if (target instanceof Den.Routine r) {
                    return apply(r.ref(), i.arguments(), e.span());
                }
                List<Object> args = args(i.arguments());
                if (args != null && target != null && !(target instanceof Den.Error)) {
                    error(e.span(), "this invocation is not allowed in a constant");
                }
                return UNKNOWN;
            }
            case Expr.ArrayCons a -> {
                if (!(type(e) instanceof Type.ClusterType ct && ct.cluster().name().equals("sequence_"))) {
                    if (type(e) != null) {
                        error(e.span(), "an array constructor is not allowed in a constant");
                    }
                    return UNKNOWN;
                }
                return args(a.elements()) == null ? UNKNOWN : args(a.elements());
            }
            case Expr.RecordCons r -> {
                if (!(type(e) instanceof Type.SelectorType st && st.kind() == TypeSpec.SelectorKind.STRUCT)) {
                    if (type(e) != null) {
                        error(e.span(), "a record constructor is not allowed in a constant");
                    }
                    return UNKNOWN;
                }
                Map<String, Object> fields = new LinkedHashMap<>();
                boolean known = true;
                for (Expr.Field f : r.fields()) {
                    Object v = eval(f.value());
                    known &= v != UNKNOWN;
                    for (Name n : f.names()) {
                        fields.put(n.text(), v);
                    }
                }
                return known ? fields : UNKNOWN;
            }
            case Expr.Up u -> {
                error(e.span(), "up is not allowed in a constant");
                return UNKNOWN;
            }
            case Expr.Down d -> {
                error(e.span(), "down is not allowed in a constant");
                return UNKNOWN;
            }
            case Expr.TypeExpr t -> {
                return UNKNOWN;
            }
            case Expr.Bad b -> {
                return UNKNOWN;
            }
        }
    }

    private Type type(Expr e) {
        return out.denotations.get(e) instanceof Den.Value v ? v.type() : null;
    }

    private Object routine(Expr e) {
        return out.denotations.get(e) instanceof Den.Routine r ? new Routine(r.ref().toString()) : UNKNOWN;
    }

    private Object name(Name name) {
        Symbol s = out.symbols.get(name);
        switch (s) {
            case Symbol.Constant k -> {
                if (!values.containsKey(k)) {
                    context.resolve(k);
                }
                return values.getOrDefault(k, UNKNOWN);
            }
            case Symbol.Variable v -> {
                error(name.span(), "the variable " + name.text() + " cannot be used in a constant");
                return UNKNOWN;
            }
            case Symbol.Param p -> {
                error(name.span(), "the parameter " + name.text() + " cannot be used in a constant expression");
                return UNKNOWN;
            }
            case Symbol.Routine r -> {
                return new Routine(r.name());
            }
            case null, default -> {
                return UNKNOWN;
            }
        }
    }

    private Object conditional(Expr.Binary b) {
        Object left = eval(b.left());
        if (!(left instanceof Boolean l)) {
            return UNKNOWN;
        }
        boolean cand = b.op().operation().equals("cand");
        if (cand ? !l : l) {
            return left;
        }
        Object right = eval(b.right());
        return right instanceof Boolean ? right : UNKNOWN;
    }

    private Object sugar(Expr e, List<Expr> operands) {
        OpRef op = out.operations.get(e);
        if (op == null) {
            operands.forEach(this::eval);
            return UNKNOWN;
        }
        return apply(op, operands, e.span());
    }

    /** The values of the expressions, or {@code null} if one is not known. */
    private List<Object> args(List<Expr> exprs) {
        List<Object> values = new ArrayList<>();
        boolean known = true;
        for (Expr x : exprs) {
            Object v = eval(x);
            known &= v != UNKNOWN;
            values.add(v);
        }
        return known ? values : null;
    }

    private Object apply(OpRef op, List<Expr> argExprs, Span at) {
        return applyValues(op, args(argExprs), at, true);
    }

    /**
     * Applies an operation to argument values ({@code null} if one is not known). Reports an
     * exception it signals, and, if {@code strict}, an operation that a constant cannot use.
     */
    private Object applyValues(OpRef op, List<Object> args, Span at, boolean strict) {
        String name = op.name();
        Object result = UNKNOWN;
        boolean legal = !(name.equals("encode") || name.equals("decode") || name.equals("print"));
        if (legal) {
            try {
                result = switch (op.owner()) {
                    case Type.ClusterType ct -> switch (ct.cluster().name()) {
                        case "null_" -> args == null ? UNKNOWN : name.equals("copy") ? NIL : Boolean.TRUE;
                        case "bool_" -> args == null ? UNKNOWN : boolOp(name, args);
                        case "int_" -> intOp(name, args);
                        case "real_" -> args == null ? UNKNOWN : realOp(name, args);
                        case "char_" -> args == null ? UNKNOWN : charOp(name, args);
                        case "string_" -> stringOp(name, args);
                        case "sequence_" -> sequenceOp(name, args);
                        default -> null;
                    };
                    case Type.SelectorType st when st.kind() == TypeSpec.SelectorKind.ONEOF -> oneofOp(name, args);
                    case Type.SelectorType st when st.kind() == TypeSpec.SelectorKind.STRUCT -> structOp(name, args);
                    case Type.ApplyType a -> args == null ? UNKNOWN : args.size() == 1 ? args.get(0)
                            : Boolean.valueOf(Objects.equals(args.get(0), args.get(1)));
                    case null, default -> null;
                };
            } catch (ClassCastException | IndexOutOfBoundsException wrongType) {
                return UNKNOWN; // the operands do not fit the operation: a type error, reported already
            } catch (CluSignal s) {
                lastSignaled = true;
                error(at, strict ? "the constant cannot be computed: " + op + " signals " + s.name
                        : "this expression of constants signals " + s.name + " (" + op + ")");
                return UNKNOWN;
            }
            if (result != null) {
                return result;
            }
        }
        if (strict) {
            error(at, "an invocation of " + op + " is not allowed in a constant");
        }
        return UNKNOWN;
    }

    private static CluSignal signal(String name) {
        return new CluSignal(name);
    }

    private static boolean b(Object v) {
        return (Boolean) v;
    }

    private static long i(Object v) {
        return (Long) v;
    }

    private static float r(Object v) {
        return (Float) v;
    }

    private static char c(Object v) {
        return (Character) v;
    }

    private static String s(Object v) {
        return (String) v;
    }

    @SuppressWarnings("unchecked")
    private static List<Object> q(Object v) {
        return (List<Object>) v;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> m(Object v) {
        return (Map<String, Object>) v;
    }

    /** The result of comparing two values with lt, le, ge, gt or (any other name) equality. */
    private static Boolean compare(String op, int cmp) {
        return switch (op) {
            case "lt" -> cmp < 0;
            case "le" -> cmp <= 0;
            case "ge" -> cmp >= 0;
            case "gt" -> cmp > 0;
            default -> cmp == 0;
        };
    }

    private Object boolOp(String op, List<Object> a) {
        return switch (op) {
            case "not" -> !b(a.get(0));
            case "copy" -> a.get(0);
            case "and" -> b(a.get(0)) && b(a.get(1));
            case "or" -> b(a.get(0)) || b(a.get(1));
            default -> b(a.get(0)) == b(a.get(1));
        };
    }

    /** {@code null}: not allowed in a constant. */
    private Object intOp(String op, List<Object> a) {
        if (op.equals("from_to") || op.equals("from_to_by")) {
            return null;
        }
        if (a == null) {
            return UNKNOWN;
        }
        if (op.equals("parse")) {
            return ints.parse(s(a.get(0)));
        }
        long x = i(a.get(0));
        return switch (op) {
            case "unparse" -> Long.toString(x);
            case "minus" -> ints.minus(x);
            case "abs" -> ints.abs(x);
            case "copy" -> x;
            case "add" -> ints.add(x, i(a.get(1)));
            case "sub" -> ints.sub(x, i(a.get(1)));
            case "mul" -> ints.mul(x, i(a.get(1)));
            case "div" -> ints.div(x, i(a.get(1)));
            case "mod" -> ints.mod(x, i(a.get(1)));
            case "power" -> ints.power(x, i(a.get(1)));
            case "min" -> Math.min(x, i(a.get(1)));
            case "max" -> Math.max(x, i(a.get(1)));
            default -> compare(op, Long.compare(x, i(a.get(1))));
        };
    }

    /**
     * The real operations. A result that is infinite or not a number signals overflow, as the
     * manual says; PCLU writes such a constant as {@code inf} or {@code nan} into the C code it
     * generates, which then does not compile.
     */
    private Object realOp(String op, List<Object> a) {
        Object v = realOp1(op, a);
        if (v instanceof Float f && (f.isInfinite() || f.isNaN())) {
            throw signal("overflow");
        }
        return v;
    }

    private Object realOp1(String op, List<Object> a) {
        switch (op) {
            case "i2r" -> {
                return (float) i(a.get(0));
            }
            case "parse" -> {
                return Reals.parse(s(a.get(0)));
            }
            default -> {
            }
        }
        float x = r(a.get(0));
        return switch (op) {
            case "r2i" -> Reals.toInt(x, options.intMin(), options.intMax());
            case "trunc" -> {
                if (x > (float) options.intMax()) {
                    throw signal("overflow");
                }
                yield Reals.toInt(x, options.intMin(), options.intMax());
            }
            case "unparse" -> Reals.unparse(x);
            case "exponent" -> Reals.exponent(x);
            case "minus" -> -x;
            case "abs" -> x >= 0 ? x : -x;
            case "mantissa" -> Reals.mantissa(x);
            case "copy" -> x;
            case "add" -> x + r(a.get(1));
            case "sub" -> x - r(a.get(1));
            case "mul" -> x * r(a.get(1));
            case "div" -> {
                if (r(a.get(1)) == 0.0f) {
                    throw signal("zero_divide");
                }
                yield x / r(a.get(1));
            }
            case "power" -> {
                double p = Math.pow(x, r(a.get(1)));
                if (Double.isNaN(p)) {
                    throw signal("overflow");
                }
                yield (float) p;
            }
            case "min" -> x <= r(a.get(1)) ? x : r(a.get(1));
            case "max" -> x >= r(a.get(1)) ? x : r(a.get(1));
            default -> compare(op, x < r(a.get(1)) ? -1 : x > r(a.get(1)) ? 1 : x == r(a.get(1)) ? 0 : 2);
        };
    }

    private Object charOp(String op, List<Object> a) {
        if (op.equals("i2c")) {
            long n = i(a.get(0));
            if (n < 0 || n > 255) {
                throw signal("illegal_char");
            }
            return (char) n;
        }
        char x = c(a.get(0));
        return switch (op) {
            case "c2i" -> (long) x;
            case "copy" -> x;
            default -> compare(op, Character.compare(x, c(a.get(1))));
        };
    }

    /** The index of a string or sequence position: {@code bounds} unless 1 &lt;= i &lt;= size + extra. */
    private static int index(long i, int size, int extra) {
        if (i < 1 || i > size + extra) {
            throw signal("bounds");
        }
        return (int) i;
    }

    private Object stringOp(String op, List<Object> a) {
        if (op.equals("s2ac") || op.equals("ac2s") || op.equals("chars")) {
            return null;
        }
        if (a == null) {
            return UNKNOWN;
        }
        switch (op) {
            case "c2s" -> {
                return String.valueOf(c(a.get(0)));
            }
            case "indexc" -> {
                return (long) s(a.get(1)).indexOf(c(a.get(0))) + 1;
            }
            case "copy" -> {
                return a.get(0);
            }
            case "sc2s" -> {
                StringBuilder b = new StringBuilder();
                q(a.get(0)).forEach(ch -> b.append(c(ch)));
                return b.toString();
            }
            default -> {
            }
        }
        String x = s(a.get(0));
        switch (op) {
            case "size" -> {
                return (long) x.length();
            }
            case "empty" -> {
                return x.isEmpty();
            }
            case "s2sc" -> {
                List<Object> chars = new ArrayList<>();
                for (char ch : x.toCharArray()) {
                    chars.add(ch);
                }
                return chars;
            }
            case "fetch" -> {
                return x.charAt(index(i(a.get(1)), x.length(), 0) - 1);
            }
            case "indexs" -> {
                String in = s(a.get(1));
                return in.isEmpty() ? 0L : (long) in.indexOf(x) + 1;
            }
            case "append" -> {
                return x + c(a.get(1));
            }
            case "rest" -> {
                return x.substring(index(i(a.get(1)), x.length(), 1) - 1);
            }
            case "substr" -> {
                int from = index(i(a.get(1)), x.length(), 1) - 1;
                long length = i(a.get(2));
                if (length < 0) {
                    throw signal("negative_size");
                }
                return x.substring(from, from + (int) Math.min(length, x.length() - from));
            }
            case "concat" -> {
                return x + s(a.get(1));
            }
            default -> {
                return compare(op, x.compareTo(s(a.get(1))));
            }
        }
    }

    private Object sequenceOp(String op, List<Object> a) {
        if (op.equals("a2s") || op.equals("s2a") || op.equals("elements") || op.equals("indexes")) {
            return null;
        }
        if (a == null) {
            return UNKNOWN;
        }
        switch (op) {
            case "new" -> {
                return List.of();
            }
            case "copy" -> {
                return a.get(0);
            }
            case "e2s" -> {
                return List.of(a.get(0));
            }
            case "fill", "fill_copy" -> {
                long n = i(a.get(0));
                if (n < 0) {
                    throw signal("negative_size");
                }
                List<Object> filled = new ArrayList<>();
                for (long k = 0; k < n; k++) {
                    filled.add(a.get(1));
                }
                return filled;
            }
            case "equal", "similar" -> {
                return a.get(0).equals(a.get(1));
            }
            default -> {
            }
        }
        List<Object> x = q(a.get(0));
        List<Object> r = new ArrayList<>(x);
        switch (op) {
            case "size" -> {
                return (long) x.size();
            }
            case "empty" -> {
                return x.isEmpty();
            }
            case "bottom" -> {
                return x.get(index(1, x.size(), 0) - 1);
            }
            case "top" -> {
                return x.get(index(x.size(), x.size(), 0) - 1);
            }
            case "remh" -> {
                r.remove(index(x.size(), x.size(), 0) - 1);
                return r;
            }
            case "reml" -> {
                r.remove(index(1, x.size(), 0) - 1);
                return r;
            }
            case "fetch" -> {
                return x.get(index(i(a.get(1)), x.size(), 0) - 1);
            }
            case "rest" -> {
                return new ArrayList<>(x.subList(index(i(a.get(1)), x.size(), 1) - 1, x.size()));
            }
            case "addh" -> {
                r.add(a.get(1));
                return r;
            }
            case "addl" -> {
                r.add(0, a.get(1));
                return r;
            }
            case "replace" -> {
                r.set(index(i(a.get(1)), x.size(), 0) - 1, a.get(2));
                return r;
            }
            case "concat" -> {
                r.addAll(q(a.get(1)));
                return r;
            }
            case "subseq" -> {
                int from = index(i(a.get(1)), x.size(), 1) - 1;
                long length = i(a.get(2));
                if (length < 0) {
                    throw signal("negative_size");
                }
                return new ArrayList<>(x.subList(from, from + (int) Math.min(length, x.size() - from)));
            }
            default -> {
                return null;
            }
        }
    }

    private Object oneofOp(String op, List<Object> a) {
        if (op.equals("o2v") || op.equals("v2o")) {
            return null;
        }
        if (a == null) {
            return UNKNOWN;
        }
        if (op.startsWith("make_")) {
            return new Tagged(op.substring(5), a.get(0));
        }
        if (op.equals("copy")) {
            return a.get(0);
        }
        Tagged x = (Tagged) a.get(0);
        if (op.startsWith("is_")) {
            return x.tag().equals(op.substring(3));
        }
        if (op.startsWith("value_")) {
            if (!x.tag().equals(op.substring(6))) {
                throw signal("wrong_tag");
            }
            return x.value();
        }
        return x.equals(a.get(1));
    }

    private Object structOp(String op, List<Object> a) {
        if (op.equals("s2r") || op.equals("r2s")) {
            return null;
        }
        if (a == null) {
            return UNKNOWN;
        }
        if (op.equals("copy")) {
            return a.get(0);
        }
        Map<String, Object> x = m(a.get(0));
        if (op.startsWith("get_")) {
            return x.getOrDefault(op.substring(4), UNKNOWN);
        }
        if (op.startsWith("replace_")) {
            Map<String, Object> r = new LinkedHashMap<>(x);
            r.put(op.substring(8), a.get(1));
            return r;
        }
        return x.equals(a.get(1));
    }
}
