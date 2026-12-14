package org.clu.ir;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Checks the invariants of the intermediate representation of a routine instance, so that an
 * error of the translation is found before code is generated from it.
 */
public final class IrVerifier {

    private final Ir.Function function;
    private final Set<Ir.Instance> callees = new LinkedHashSet<>();
    private int loops;

    private IrVerifier(Ir.Function function) {
        this.function = function;
    }

    /**
     * Checks a routine instance.
     *
     * @throws IllegalStateException if an invariant does not hold
     */
    public static void verify(Ir.Function function) {
        new IrVerifier(function).stmt(function.body());
    }

    /** The routine instances that a routine instance invokes. */
    public static List<Ir.Instance> callees(Ir.Function function) {
        IrVerifier v = new IrVerifier(function);
        v.stmt(function.body());
        return new ArrayList<>(v.callees);
    }

    private IllegalStateException error(String message) {
        return new IllegalStateException("invalid intermediate code in " + function.name() + ": " + message);
    }

    private void expect(Ir.Kind want, Ir.Expr e, String what) {
        Ir.Kind got = expr(e);
        if (got != want) {
            throw error(what + " is " + got + ", expected " + want);
        }
    }

    private void stmt(Ir.Stmt s) {
        switch (s) {
            case Ir.Block b -> b.statements().forEach(this::stmt);
            case Ir.Assign a -> expect(a.target().kind(), a.value(), "the value assigned to " + a.target());
            case Ir.MultiAssign m -> {
                List<Ir.Kind> results = switch (m.call()) {
                    case Ir.CallUser c -> c.results();
                    case Ir.CallBuiltin c -> c.results();
                    case Ir.CallStatic c -> c.results();
                    case Ir.CallValue c -> c.results();
                    default -> throw error("several values from something that is not an invocation");
                };
                expr(m.call());
                if (results.size() != m.targets().size()) {
                    throw error(m.targets().size() + " targets for " + results.size() + " results");
                }
                for (int i = 0; i < results.size(); i++) {
                    if (results.get(i) != m.targets().get(i).kind()) {
                        throw error("result " + (i + 1) + " is " + results.get(i) + ", its target "
                                + m.targets().get(i).kind());
                    }
                }
            }
            case Ir.Eval e -> expr(e.value());
            case Ir.If i -> {
                if (i.tests().size() != i.bodies().size() || i.tests().isEmpty()) {
                    throw error("if with " + i.tests().size() + " tests and " + i.bodies().size() + " bodies");
                }
                i.tests().forEach(t -> expect(Ir.Kind.BOOL, t, "a test"));
                i.bodies().forEach(this::stmt);
                if (i.otherwise() != null) {
                    stmt(i.otherwise());
                }
            }
            case Ir.While w -> {
                expect(Ir.Kind.BOOL, w.test(), "a test");
                loops++;
                stmt(w.body());
                loops--;
            }
            case Ir.ForRange f -> {
                Ir.Kind k = f.var().kind();
                if (k != Ir.Kind.INT && k != Ir.Kind.LONG) {
                    throw error("a counted loop over " + k);
                }
                expect(k, f.from(), "the start");
                expect(k, f.to(), "the end");
                if (f.by() != null) {
                    expect(k, f.by(), "the step");
                }
                loops++;
                stmt(f.body());
                loops--;
            }
            case Ir.ForChars f -> {
                if (f.var().kind() != Ir.Kind.CHAR) {
                    throw error("a loop over the characters of a string with a variable of kind " + f.var().kind());
                }
                expect(Ir.Kind.REF, f.string(), "the string");
                loops++;
                stmt(f.body());
                loops--;
            }
            case Ir.ForElements f -> {
                expect(Ir.Kind.REF, f.subject(), "the subject of an element loop");
                Ir.Kind k = f.var().kind();
                if (f.indexes() && k != Ir.Kind.INT && k != Ir.Kind.LONG) {
                    throw error("a loop over the indexes with a variable of kind " + k);
                }
                loops++;
                stmt(f.body());
                loops--;
            }
            case Ir.TagCase t -> {
                expect(Ir.Kind.REF, t.subject(), "the subject of a tagcase");
                for (int a : t.armOfTag()) {
                    // -1: the others arm, or nothing if there is none
                    if (a < -1 || a >= t.arms().size()) {
                        throw error("a tag with arm " + a + " of " + t.arms().size());
                    }
                }
                for (Ir.TagArm arm : t.arms()) {
                    stmt(arm.body());
                }
                if (t.others() != null) {
                    stmt(t.others());
                }
            }
            case Ir.Return r -> {
                if (!r.values().isEmpty() && r.values().size() != function.results().size()) {
                    throw error("return with " + r.values().size() + " values from a routine with "
                            + function.results().size() + " results");
                }
                for (int i = 0; i < r.values().size(); i++) {
                    expect(function.results().get(i), r.values().get(i), "returned value " + (i + 1));
                }
            }
            case Ir.Signal g -> g.values().forEach(this::expr);
            case Ir.Exit x -> x.values().forEach(this::expr);
            case Ir.Except x -> {
                stmt(x.body());
                for (Ir.Handler h : x.handlers()) {
                    if (h.names().isEmpty()) {
                        throw error("a handler without names");
                    }
                    if (h.anyArguments() && !h.variables().isEmpty()) {
                        throw error("a handler with (*) and variables");
                    }
                    stmt(h.body());
                }
                if (x.othersVar() != null && x.othersVar().kind() != Ir.Kind.REF) {
                    throw error("the variable of an others arm is " + x.othersVar().kind());
                }
                if (x.othersVar() != null && x.others() == null) {
                    throw error("a variable for an others arm that does not exist");
                }
                if (x.others() != null) {
                    stmt(x.others());
                }
            }
            case Ir.Resignal r -> {
                if (r.names().isEmpty()) {
                    throw error("resignal without names");
                }
                stmt(r.body());
            }
            case Ir.ForIter f -> {
                if ((f.iterator() == null) == (f.target() == null)) {
                    throw error("a for statement needs either an iterator or an iterator value");
                }
                if (f.iterator() != null) {
                    callees.add(f.iterator());
                    if (!f.iterator().routine().isIter()) {
                        throw error("a for statement over " + f.iterator().routine().name() + ", which is no iterator");
                    }
                } else {
                    expect(Ir.Kind.REF, f.target(), "an iterator value");
                }
                if (!f.type().isIter()) {
                    throw error("a for statement over a value of type " + f.type());
                }
                f.args().forEach(this::expr);
                loops++;
                stmt(f.body());
                loops--;
            }
            case Ir.Yield y -> {
                if (!function.isIter()) {
                    throw error("yield outside an iterator");
                }
                if (y.values().size() != function.yields().size()) {
                    throw error("yield with " + y.values().size() + " values from an iterator that yields "
                            + function.yields().size());
                }
                for (int i = 0; i < y.values().size(); i++) {
                    expect(function.yields().get(i), y.values().get(i), "yielded value " + (i + 1));
                }
            }
            case Ir.Break b -> {
                if (loops == 0) {
                    throw error("break outside a loop");
                }
            }
            case Ir.Continue c -> {
                if (loops == 0) {
                    throw error("continue outside a loop");
                }
            }
        }
    }

    private Ir.Kind expr(Ir.Expr e) {
        switch (e) {
            case Ir.Const c -> {
                boolean ok = switch (c.kind()) {
                    case INT -> c.value() instanceof Integer;
                    case LONG -> c.value() instanceof Long;
                    case BOOL -> c.value() instanceof Boolean;
                    case CHAR -> c.value() instanceof Character;
                    case REAL -> c.value() instanceof Float;
                    case REF -> c.value() != null;
                };
                if (!ok) {
                    throw error("constant " + c.value() + " of kind " + c.kind());
                }
            }
            case Ir.Local l -> {
                // nothing to check
            }
            case Ir.CallUser c -> {
                callees.add(c.callee());
                c.args().forEach(this::expr);
            }
            case Ir.CallValue c -> {
                expect(Ir.Kind.REF, c.target(), "a procedure value");
                if (c.args().size() != c.params().size()) {
                    throw error("a procedure value with " + c.args().size() + " arguments for " + c.params().size());
                }
                for (int i = 0; i < c.args().size(); i++) {
                    expect(c.params().get(i), c.args().get(i), "argument " + (i + 1) + " of a procedure value");
                }
            }
            case Ir.RoutineValue v -> {
                // the wrapper is checked as code of its own; its callees are callees of this code
                verify(v.wrapper());
                callees.addAll(callees(v.wrapper()));
            }
            case Ir.CallBuiltin c -> {
                if (c.args().size() != c.argKinds().size()) {
                    throw error(c.ref() + " with " + c.args().size() + " arguments for " + c.argKinds().size());
                }
                for (int i = 0; i < c.args().size(); i++) {
                    expect(c.argKinds().get(i), c.args().get(i), "argument " + (i + 1) + " of " + c.ref());
                }
            }
            case Ir.CallGeneric c -> {
                if (c.results().size() > 1) {
                    throw error(c.op() + " with several results");
                }
                for (int i = 0; i < c.args().size(); i++) {
                    if (expr(c.args().get(i)) == null) {
                        throw error("argument " + (i + 1) + " of " + c.op() + " has no value");
                    }
                }
            }
            case Ir.CallStatic c -> {
                for (int i = 0; i < c.args().size(); i++) {
                    Ir.Expr a = c.args().get(i);
                    expr(a);
                    if (a.kind() == null) {
                        throw error("argument " + (i + 1) + " of " + c.owner() + "." + c.method() + " has no value");
                    }
                    if (c.passes().get(i) == Ir.Pass.LONG && a.kind() == Ir.Kind.REF) {
                        throw error("an object passed as a long to " + c.owner() + "." + c.method());
                    }
                }
            }
            case Ir.Cand c -> {
                expect(Ir.Kind.BOOL, c.left(), "an operand of cand");
                expect(Ir.Kind.BOOL, c.right(), "an operand of cand");
            }
            case Ir.Cor c -> {
                expect(Ir.Kind.BOOL, c.left(), "an operand of cor");
                expect(Ir.Kind.BOOL, c.right(), "an operand of cor");
            }
            case Ir.Not n -> expect(Ir.Kind.BOOL, n.operand(), "the operand of not");
            case Ir.Prim p -> prim(p);
            case Ir.Agg a -> agg(a);
            case Ir.NewArray a -> {
                if (a.low() != null) {
                    integer(a.low(), "the low bound of an array constructor");
                }
                a.elements().forEach(x -> element(a.prim(), x, "an element of an array constructor"));
            }
            case Ir.NewSeq q -> q.elements().forEach(x -> element(q.prim(), x, "an element of a sequence constructor"));
            case Ir.NewRecord r -> {
                r.values().forEach(this::expr);
                for (int at : r.source()) {
                    if (at < 0 || at >= r.values().size()) {
                        throw error("a record field with value " + at + " of " + r.values().size());
                    }
                }
            }
        }
        return e.kind();
    }

    private void integer(Ir.Expr e, String what) {
        Ir.Kind k = expr(e);
        if (k != Ir.Kind.INT && k != Ir.Kind.LONG) {
            throw error(what + " is " + k);
        }
    }

    /** Checks a value that goes into an array or sequence that stores longs or objects. */
    private void element(boolean prim, Ir.Expr e, String what) {
        Ir.Kind k = expr(e);
        if (k == null || prim && k == Ir.Kind.REF) {
            throw error(what + " is " + k + (prim ? " for an array of longs" : ""));
        }
    }

    private void agg(Ir.Agg a) {
        if (a.args().size() != a.op().arity()) {
            throw error(a.op() + " with " + a.args().size() + " arguments");
        }
        if (a.prim() && a.element() == Ir.Kind.REF) {
            throw error(a.op() + " stores longs but has elements of kind REF");
        }
        Ir.Kind result = switch (a.op()) {
            case A_FETCH, S_FETCH -> {
                expect(Ir.Kind.REF, a.args().get(0), "the subject of " + a.op());
                integer(a.args().get(1), "the index of " + a.op());
                yield a.element();
            }
            case A_STORE -> {
                expect(Ir.Kind.REF, a.args().get(0), "the subject of " + a.op());
                integer(a.args().get(1), "the index of " + a.op());
                expect(a.element(), a.args().get(2), "the value of " + a.op());
                yield null;
            }
            case A_SIZE, A_LOW, A_HIGH, S_SIZE -> {
                expect(Ir.Kind.REF, a.args().get(0), "the subject of " + a.op());
                yield a.kind() == Ir.Kind.INT || a.kind() == Ir.Kind.LONG ? a.kind() : Ir.Kind.INT;
            }
            case A_EMPTY, O_IS -> {
                expect(Ir.Kind.REF, a.args().get(0), "the subject of " + a.op());
                yield Ir.Kind.BOOL;
            }
            case A_ADDH, A_ADDL, R_SET, O_CHANGE -> {
                expect(Ir.Kind.REF, a.args().get(0), "the subject of " + a.op());
                expect(a.element(), a.args().get(1), "the value of " + a.op());
                yield null;
            }
            case A_REMH, A_REML, A_TOP, A_BOTTOM, R_GET, O_VALUE -> {
                expect(Ir.Kind.REF, a.args().get(0), "the subject of " + a.op());
                yield a.element();
            }
            case A_NEW, S_NEW -> Ir.Kind.REF;
            case A_CREATE -> {
                integer(a.args().get(0), "the low bound of " + a.op());
                yield Ir.Kind.REF;
            }
            case O_MAKE -> {
                expect(a.element(), a.args().get(0), "the value of " + a.op());
                yield Ir.Kind.REF;
            }
        };
        if (result != a.kind()) {
            throw error("the result of " + a.op() + " is " + a.kind() + ", expected " + result);
        }
    }

    /**
     * The kinds of the arguments and of the result of an operation, such as {@code "SI>C"}:
     * {@code I} is int ({@link Ir.Kind#INT} or {@link Ir.Kind#LONG}, the same in all places),
     * {@code R} real, {@code B} bool, {@code C} char, {@code S} string; {@code N} is int or real,
     * {@code X} int, real, bool, char or string, the same in all places; {@code -} no value.
     */
    private static String signature(Ir.Op op) {
        return switch (op) {
            case ADD, SUB, MUL, DIV, POWER, MIN, MAX -> "NN>N";
            case NEG, ABS -> "N>N";
            case MOD -> "II>I";
            case EQ, LT, LE, GE, GT -> "XX>B";
            case AND, OR -> "BB>B";
            case INT_PARSE -> "S>I";
            case INT_UNPARSE -> "I>S";
            case I2R -> "I>R";
            case R2I, TRUNC, EXPONENT -> "R>I";
            case MANTISSA -> "R>R";
            case REAL_PARSE -> "S>R";
            case REAL_UNPARSE -> "R>S";
            case E_FORM, F_FORM, G_FORM -> "RII>S";
            case I2C -> "I>C";
            case C2I -> "C>I";
            case SIZE -> "S>I";
            case FETCH -> "SI>C";
            case CONCAT -> "SS>S";
            case APPEND -> "SC>S";
            case C2S -> "C>S";
            case EMPTY -> "S>B";
            case SUBSTR -> "SII>S";
            case REST -> "SI>S";
            case INDEXS -> "SS>I";
            case INDEXC -> "CS>I";
            case PUTS, PUTL -> "SS>-";
            case PUTC -> "SC>-";
        };
    }

    private void prim(Ir.Prim p) {
        if (p.args().size() != p.op().arity()) {
            throw error(p.op() + " with " + p.args().size() + " arguments");
        }
        String sig = signature(p.op());
        Ir.Kind[] bound = new Ir.Kind[128];
        for (int i = 0; i <= p.args().size(); i++) {
            char c = i < p.args().size() ? sig.charAt(i) : sig.charAt(sig.length() - 1);
            Ir.Kind k = i < p.args().size() ? expr(p.args().get(i)) : p.kind();
            boolean ok = switch (c) {
                case 'I' -> k == Ir.Kind.INT || k == Ir.Kind.LONG;
                case 'N' -> k == Ir.Kind.INT || k == Ir.Kind.LONG || k == Ir.Kind.REAL;
                case 'X' -> k != null;
                case 'R' -> k == Ir.Kind.REAL;
                case 'B' -> k == Ir.Kind.BOOL;
                case 'C' -> k == Ir.Kind.CHAR;
                case 'S' -> k == Ir.Kind.REF;
                case '-' -> k == null;
                default -> false;
            };
            if (ok && (c == 'I' || c == 'N' || c == 'X')) {
                if (bound[c] == null) {
                    bound[c] = k;
                } else {
                    ok = bound[c] == k;
                }
            }
            if (!ok) {
                throw error((i < p.args().size() ? "argument " + (i + 1) : "the result") + " of " + p.op() + " is "
                        + k);
            }
        }
    }
}
