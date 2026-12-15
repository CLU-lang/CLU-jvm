package org.clu.ir;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The increments {@code c := c + 1} of a routine that cannot overflow, so the generator can add
 * without the overflow check.
 *
 * <p>The check matters more than its own cost: in a loop like
 * <pre>
 *     count := 0
 *     for v: int in array[int]$elements(a) do
 *         if p(v) then count := count + 1 end
 *         end
 * </pre>
 * the JIT turns the unchecked increment into a conditional move, but the checked one stays a
 * branch, which costs whenever the condition is hard to predict.
 *
 * <p>An increment counts as safe when all of this holds for a loop L and a local variable c:
 * <ul>
 * <li>L runs at most T times: an {@code elements} or {@code indexes} loop over an array or
 *     sequence, or a {@code chars} loop over a string, all of which take the size once, at the
 *     start (T = 2^31 - 1), or {@code for v in int$from_to(a, b)} with a constant a
 *     (T = maxint - a + 1);</li>
 * <li>the statement before L in the same block that assigns c is {@code c := k} with a
 *     constant k, and k + T is at most maxint;</li>
 * <li>in the body of L, every assignment to c is {@code c := c + 1} or {@code c := 1 + c},
 *     none is inside a loop nested in L, and no path through one iteration of the body passes
 *     more than one of them (an {@code except} statement counts the increments of its body and
 *     of a handler together).</li>
 * </ul>
 * Then c is at most k + j - 1 before the j-th increment, j &lt;= T, so c + 1 &lt;= maxint. An own
 * variable never counts: a call in the loop could change it.
 */
public final class Counters {

    /** {@link #increments}: the statement assigns the variable in another way. */
    private static final int OTHER = -1;

    private static final BigInteger INT_MAX = BigInteger.valueOf(Integer.MAX_VALUE);
    private static final BigInteger LONG_MAX = BigInteger.valueOf(Long.MAX_VALUE);

    private final Set<Ir.Prim> safe = Collections.newSetFromMap(new IdentityHashMap<>());
    /** Every assignment of the routine, to notice one that occurs twice in its tree. */
    private final Map<Ir.Assign, Integer> seen = new IdentityHashMap<>();
    private boolean shared;

    private Counters() {
    }

    /** The additions of {@code body} that cannot overflow; compared by identity. */
    public static Set<Ir.Prim> safeIncrements(Ir.Stmt body) {
        Counters c = new Counters();
        c.walk(body);
        // an IR node in two places could be safe in one and not in the other
        return c.shared ? Set.of() : c.safe;
    }

    // ---------------------------------------------------------------- finding the loops

    private void walk(Ir.Stmt s) {
        switch (s) {
            case Ir.Block b -> {
                List<Ir.Stmt> list = b.statements();
                for (int i = 0; i < list.size(); i++) {
                    Ir.Stmt t = list.get(i);
                    BigInteger trips = trips(t);
                    if (trips != null) {
                        loop(list, i, t, trips);
                    }
                    walk(t);
                }
            }
            case Ir.Assign a -> {
                if (seen.put(a, 1) != null) {
                    shared = true;
                }
            }
            case Ir.If i -> {
                i.bodies().forEach(this::walk);
                if (i.otherwise() != null) {
                    walk(i.otherwise());
                }
            }
            case Ir.While w -> walk(w.body());
            case Ir.ForRange f -> walk(f.body());
            case Ir.ForChars f -> walk(f.body());
            case Ir.ForElements f -> walk(f.body());
            case Ir.ForIter f -> walk(f.body());
            case Ir.TagCase t -> {
                t.arms().forEach(arm -> walk(arm.body()));
                if (t.others() != null) {
                    walk(t.others());
                }
            }
            case Ir.Except x -> {
                walk(x.body());
                x.handlers().forEach(h -> walk(h.body()));
                if (x.others() != null) {
                    walk(x.others());
                }
            }
            case Ir.Resignal r -> walk(r.body());
            case Ir.Declare d -> {
            }
            case Ir.MultiAssign m -> {
            }
            case Ir.Eval e -> {
            }
            case Ir.Return r -> {
            }
            case Ir.Yield y -> {
            }
            case Ir.Signal g -> {
            }
            case Ir.Exit x -> {
            }
            case Ir.Break b -> {
            }
            case Ir.Continue c -> {
            }
        }
    }

    /** The most iterations of a loop with a known bound, or {@code null}. */
    private static BigInteger trips(Ir.Stmt s) {
        return switch (s) {
            case Ir.ForElements f -> INT_MAX;
            case Ir.ForChars f -> INT_MAX;
            case Ir.ForRange f when f.by() == null && f.from() instanceof Ir.Const c ->
                    max(f.var().kind()).subtract(value(c)).add(BigInteger.ONE);
            default -> null;
        };
    }

    /** Marks the safe increments of the counters of the loop at {@code list[at]}. */
    private void loop(List<Ir.Stmt> list, int at, Ir.Stmt loop, BigInteger trips) {
        List<Ir.Assign> incs = new ArrayList<>();
        increments(body(loop), incs);
        for (Ir.Assign inc : incs) {
            Ir.Var c = inc.target();
            if (c.own() != null || c == loopVar(loop) || increments(body(loop), c) != 1) {
                continue;
            }
            BigInteger k = initial(list, at, c);
            if (k != null && k.add(trips).compareTo(max(c.kind())) <= 0) {
                safe.add((Ir.Prim) inc.value());
            }
        }
    }

    /** The constant assigned to {@code c} by the last statement before {@code list[at]} that assigns it. */
    private static BigInteger initial(List<Ir.Stmt> list, int at, Ir.Var c) {
        for (int i = at - 1; i >= 0; i--) {
            Ir.Stmt s = list.get(i);
            if (s instanceof Ir.Assign a && a.target() == c) {
                return a.value() instanceof Ir.Const k && k.kind() == c.kind() ? value(k) : null;
            }
            if (increments(s, c) != 0) {
                return null;
            }
        }
        return null;
    }

    private static Ir.Stmt body(Ir.Stmt loop) {
        return switch (loop) {
            case Ir.ForElements f -> f.body();
            case Ir.ForChars f -> f.body();
            case Ir.ForRange f -> f.body();
            default -> throw new IllegalArgumentException(loop.toString());
        };
    }

    private static Ir.Var loopVar(Ir.Stmt loop) {
        return switch (loop) {
            case Ir.ForElements f -> f.var();
            case Ir.ForChars f -> f.var();
            case Ir.ForRange f -> f.var();
            default -> throw new IllegalArgumentException(loop.toString());
        };
    }

    // ---------------------------------------------------------------- counting the increments

    /** Whether {@code a} is {@code c := c + 1} or {@code c := 1 + c} for a variable c of kind int. */
    private static boolean isIncrement(Ir.Assign a) {
        Ir.Var c = a.target();
        if ((c.kind() != Ir.Kind.INT && c.kind() != Ir.Kind.LONG)
                || !(a.value() instanceof Ir.Prim p) || p.op() != Ir.Op.ADD) {
            return false;
        }
        Ir.Expr x = p.args().get(0);
        Ir.Expr y = p.args().get(1);
        return (isVar(x, c) && isOne(y)) || (isOne(x) && isVar(y, c));
    }

    private static boolean isVar(Ir.Expr e, Ir.Var c) {
        return e instanceof Ir.Local l && l.var() == c;
    }

    private static boolean isOne(Ir.Expr e) {
        return e instanceof Ir.Const k && (k.kind() == Ir.Kind.INT || k.kind() == Ir.Kind.LONG)
                && value(k).equals(BigInteger.ONE);
    }

    /** Collects the increments in {@code s} that are not inside a nested loop. */
    private static void increments(Ir.Stmt s, List<Ir.Assign> out) {
        switch (s) {
            case Ir.Block b -> b.statements().forEach(t -> increments(t, out));
            case Ir.Assign a -> {
                if (isIncrement(a)) {
                    out.add(a);
                }
            }
            case Ir.If i -> {
                i.bodies().forEach(t -> increments(t, out));
                if (i.otherwise() != null) {
                    increments(i.otherwise(), out);
                }
            }
            case Ir.TagCase t -> {
                t.arms().forEach(arm -> increments(arm.body(), out));
                if (t.others() != null) {
                    increments(t.others(), out);
                }
            }
            case Ir.Except x -> {
                increments(x.body(), out);
                x.handlers().forEach(h -> increments(h.body(), out));
                if (x.others() != null) {
                    increments(x.others(), out);
                }
            }
            case Ir.Resignal r -> increments(r.body(), out);
            default -> {
            }
        }
    }

    /**
     * The most increments of {@code c} on one path through {@code s}, or {@link #OTHER} if
     * {@code s} assigns {@code c} in another way or inside a loop.
     */
    private static int increments(Ir.Stmt s, Ir.Var c) {
        return switch (s) {
            case Ir.Block b -> {
                int n = 0;
                for (Ir.Stmt t : b.statements()) {
                    int k = increments(t, c);
                    if (k == OTHER) {
                        yield OTHER;
                    }
                    n += k;
                }
                yield n;
            }
            case Ir.Assign a -> a.target() != c ? 0 : isIncrement(a) ? 1 : OTHER;
            case Ir.MultiAssign m -> m.targets().contains(c) ? OTHER : 0;
            case Ir.Declare d -> d.vars().contains(c) ? OTHER : 0;
            case Ir.If i -> {
                List<Ir.Stmt> arms = new ArrayList<>(i.bodies());
                if (i.otherwise() != null) {
                    arms.add(i.otherwise());
                }
                yield most(arms, c);
            }
            case Ir.TagCase t -> {
                List<Ir.Stmt> arms = new ArrayList<>();
                for (Ir.TagArm arm : t.arms()) {
                    if (arm.variable() == c) {
                        yield OTHER;
                    }
                    arms.add(arm.body());
                }
                if (t.others() != null) {
                    arms.add(t.others());
                }
                yield most(arms, c);
            }
            case Ir.Except x -> {
                if (x.othersVar() == c || x.handlers().stream().anyMatch(h -> h.variables().contains(c))) {
                    yield OTHER;
                }
                int body = increments(x.body(), c);
                List<Ir.Stmt> handlers = new ArrayList<>();
                x.handlers().forEach(h -> handlers.add(h.body()));
                if (x.others() != null) {
                    handlers.add(x.others());
                }
                int handler = most(handlers, c);
                // the body can count and then raise the exception that a handler counts again
                yield body == OTHER || handler == OTHER ? OTHER : body + handler;
            }
            case Ir.Resignal r -> increments(r.body(), c);
            case Ir.While w -> nested(w.body(), c);
            case Ir.ForRange f -> f.var() == c ? OTHER : nested(f.body(), c);
            case Ir.ForChars f -> f.var() == c ? OTHER : nested(f.body(), c);
            case Ir.ForElements f -> f.var() == c ? OTHER : nested(f.body(), c);
            case Ir.ForIter f -> f.vars().contains(c) ? OTHER : nested(f.body(), c);
            case Ir.Eval e -> 0;
            case Ir.Return r -> 0;
            case Ir.Yield y -> 0;
            case Ir.Signal g -> 0;
            case Ir.Exit x -> 0;
            case Ir.Break b -> 0;
            case Ir.Continue k -> 0;
        };
    }

    /** A loop nested in the counting loop may not assign the counter at all. */
    private static int nested(Ir.Stmt body, Ir.Var c) {
        return increments(body, c) == 0 ? 0 : OTHER;
    }

    private static int most(List<Ir.Stmt> arms, Ir.Var c) {
        int n = 0;
        for (Ir.Stmt arm : arms) {
            int k = increments(arm, c);
            if (k == OTHER) {
                return OTHER;
            }
            n = Math.max(n, k);
        }
        return n;
    }

    private static BigInteger max(Ir.Kind kind) {
        return kind == Ir.Kind.LONG ? LONG_MAX : INT_MAX;
    }

    private static BigInteger value(Ir.Const k) {
        return BigInteger.valueOf(((Number) k.value()).longValue());
    }
}
