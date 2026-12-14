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
            case Ir.Return r -> {
                if (!r.values().isEmpty() && r.values().size() != function.results().size()) {
                    throw error("return with " + r.values().size() + " values from a routine with "
                            + function.results().size() + " results");
                }
                for (int i = 0; i < r.values().size(); i++) {
                    expect(function.results().get(i), r.values().get(i), "returned value " + (i + 1));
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
            case Ir.CallBuiltin c -> {
                if (c.args().size() != c.argKinds().size()) {
                    throw error(c.ref() + " with " + c.args().size() + " arguments for " + c.argKinds().size());
                }
                for (int i = 0; i < c.args().size(); i++) {
                    expect(c.argKinds().get(i), c.args().get(i), "argument " + (i + 1) + " of " + c.ref());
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
        }
        return e.kind();
    }
}
