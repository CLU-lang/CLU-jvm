package org.clu.ir;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Where the variables of a routine instance are used. */
public final class Uses {

    // variables are equal only to themselves; the order is the order of first occurrence
    private final Map<Ir.Var, Integer> counts = new LinkedHashMap<>();
    private boolean yields;
    private final List<Ir.ForIter> fors = new ArrayList<>();

    private Uses() {
    }

    /**
     * The for statements over iterators written in CLU in a statement, in the order of the
     * text, an outer one before the ones in its body.
     */
    public static List<Ir.ForIter> forStatements(Ir.Stmt s) {
        Uses u = new Uses();
        u.stmt(s);
        return u.fors;
    }

    /**
     * How often each local variable is read or written in a statement, counting the variables
     * of for statements and handlers as one use each. Own variables are not counted: they are
     * fields, which every piece of code reaches directly.
     */
    public static Map<Ir.Var, Integer> count(Ir.Stmt s) {
        Uses u = new Uses();
        u.stmt(s);
        return u.counts;
    }

    /** Whether a statement contains a {@code yield}. */
    public static boolean containsYield(Ir.Stmt s) {
        Uses u = new Uses();
        u.stmt(s);
        return u.yields;
    }

    /**
     * The variables of a routine that the body of one of its for statements over an iterator
     * written in CLU shares with the rest of the routine, in order of their first use in the
     * body: the arguments of the routine and the variables used both inside and outside the
     * body. The body works on copies of them.
     */
    public static List<Ir.Var> shared(Ir.Function f, Ir.ForIter site) {
        Map<Ir.Var, Integer> total = count(f.body());
        Uses inner = new Uses();
        site.vars().forEach(inner::use);
        inner.stmt(site.body());
        List<Ir.Var> params = f.params();
        return inner.counts.keySet().stream()
                .filter(v -> params.contains(v) || total.getOrDefault(v, 0) > inner.counts.get(v))
                .toList();
    }

    private void use(Ir.Var v) {
        if (v.own() == null) {
            counts.merge(v, 1, Integer::sum);
        }
    }

    private void stmt(Ir.Stmt s) {
        switch (s) {
            case Ir.Block b -> b.statements().forEach(this::stmt);
            case Ir.Declare d -> d.vars().forEach(this::use);
            case Ir.Assign a -> {
                expr(a.value());
                use(a.target());
            }
            case Ir.MultiAssign m -> {
                expr(m.call());
                m.targets().forEach(this::use);
            }
            case Ir.Eval e -> expr(e.value());
            case Ir.If i -> {
                i.tests().forEach(this::expr);
                i.bodies().forEach(this::stmt);
                if (i.otherwise() != null) {
                    stmt(i.otherwise());
                }
            }
            case Ir.While w -> {
                expr(w.test());
                stmt(w.body());
            }
            case Ir.ForRange f -> {
                use(f.var());
                expr(f.from());
                expr(f.to());
                if (f.by() != null) {
                    expr(f.by());
                }
                stmt(f.body());
            }
            case Ir.ForChars f -> {
                use(f.var());
                expr(f.string());
                stmt(f.body());
            }
            case Ir.ForElements f -> {
                use(f.var());
                expr(f.subject());
                stmt(f.body());
            }
            case Ir.ForIter f -> {
                fors.add(f);
                f.vars().forEach(this::use);
                if (f.target() != null) {
                    expr(f.target());
                }
                f.args().forEach(this::expr);
                stmt(f.body());
            }
            case Ir.TagCase t -> {
                expr(t.subject());
                for (Ir.TagArm arm : t.arms()) {
                    if (arm.variable() != null) {
                        use(arm.variable());
                    }
                    stmt(arm.body());
                }
                if (t.others() != null) {
                    stmt(t.others());
                }
            }
            case Ir.Return r -> r.values().forEach(this::expr);
            case Ir.Yield y -> {
                yields = true;
                y.values().forEach(this::expr);
            }
            case Ir.Signal g -> g.values().forEach(this::expr);
            case Ir.Exit x -> x.values().forEach(this::expr);
            case Ir.Except x -> {
                stmt(x.body());
                for (Ir.Handler h : x.handlers()) {
                    h.variables().forEach(this::use);
                    stmt(h.body());
                }
                if (x.othersVar() != null) {
                    use(x.othersVar());
                }
                if (x.others() != null) {
                    stmt(x.others());
                }
            }
            case Ir.Resignal r -> stmt(r.body());
            case Ir.Break b -> {
                // uses nothing
            }
            case Ir.Continue c -> {
                // uses nothing
            }
        }
    }

    private void expr(Ir.Expr e) {
        switch (e) {
            case Ir.Const c -> {
                // uses nothing
            }
            case Ir.Local l -> use(l.var());
            case Ir.CallUser c -> c.args().forEach(this::expr);
            case Ir.CallStatic c -> c.args().forEach(this::expr);
            case Ir.CallGeneric c -> c.args().forEach(this::expr);
            case Ir.CallValue c -> {
                expr(c.target());
                c.args().forEach(this::expr);
            }
            case Ir.RoutineValue v -> {
                // the wrapper is code of its own
            }
            case Ir.Prim p -> p.args().forEach(this::expr);
            case Ir.Cand c -> {
                expr(c.left());
                expr(c.right());
            }
            case Ir.Cor c -> {
                expr(c.left());
                expr(c.right());
            }
            case Ir.Not n -> expr(n.operand());
            case Ir.Agg a -> a.args().forEach(this::expr);
            case Ir.NewArray a -> {
                if (a.low() != null) {
                    expr(a.low());
                }
                a.elements().forEach(this::expr);
            }
            case Ir.NewSeq q -> q.elements().forEach(this::expr);
            case Ir.NewRecord r -> r.values().forEach(this::expr);
        }
    }
}
