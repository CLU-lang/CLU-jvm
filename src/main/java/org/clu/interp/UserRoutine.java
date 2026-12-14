package org.clu.interp;

import java.util.Map;

import org.clu.rt.Cancelled;
import org.clu.rt.CluRoutine;
import org.clu.rt.CluSignal;
import org.clu.sema.Symbol;
import org.clu.sema.Type;
import org.clu.sema.TypeArg;

/**
 * A routine defined in CLU together with the actual parameters of the routine and of its
 * cluster. Every such instance has its own code and its own own variables.
 */
final class UserRoutine extends CluRoutine {

    /** The executable form of a routine. */
    record Code(S ownInit, S body, int primCount, int refCount) {
    }

    final Interpreter interpreter;
    final Symbol.Routine symbol;
    final Map<Symbol.Param, TypeArg> bindings;
    /** The instance of the routine's cluster, or {@code null}. */
    final ClusterInstance cluster;
    final Nodes.Layout layout;
    /** The representation type of the cluster instance, or {@code null}. */
    final Type rep;
    final Nodes.Owns owns = new Nodes.Owns();
    private final String name;
    private final boolean needsResult;
    private Code code;
    private boolean ready;

    UserRoutine(Interpreter interpreter, Symbol.Routine symbol, Map<Symbol.Param, TypeArg> bindings,
            ClusterInstance cluster, Type rep, Nodes.Layout layout, String name) {
        this.rep = rep;
        this.interpreter = interpreter;
        this.symbol = symbol;
        this.bindings = bindings;
        this.cluster = cluster;
        this.layout = layout;
        this.name = name;
        this.needsResult = !symbol.isIter() && layout.results() > 0;
    }

    @Override
    public String name() {
        return name;
    }

    private Code code() {
        Code c = code;
        if (c == null) {
            c = interpreter.lower(this);
            code = c;
        }
        return c;
    }

    Frame newFrame() {
        Code c = code();
        return new Frame(c.primCount(), c.refCount());
    }

    /** Executes the routine in a frame that holds the arguments. */
    void run(Frame f) {
        Code c = code();
        if (!ready) {
            initialize(c);
        }
        Cancelled.check();
        try {
            int status = c.body().exec(f);
            if (needsResult && status != S.RETURN) {
                throw CluSignal.failure("no return values");
            }
        } catch (CluSignal s) {
            if (s.owner != f && !s.isFailure()) {
                // an exception of an invoked routine that was not handled here
                throw CluSignal.failure(s.name);
            }
            throw s;
        } catch (StackOverflowError e) {
            throw CluSignal.failure("stack overflow");
        }
    }

    /** Initializes the own variables of the cluster and of the routine, in that order. */
    private void initialize(Code c) {
        ready = true;
        if (cluster != null) {
            cluster.initialize();
        }
        c.ownInit().exec(new Frame(c.primCount(), c.refCount()));
    }

    private Frame frameFor(Object[] args) {
        Frame f = newFrame();
        int[] slots = layout.slots();
        boolean[] prim = layout.prim();
        for (int i = 0; i < args.length; i++) {
            if (prim[i]) {
                f.p[slots[i]] = (Long) args[i];
            } else {
                f.o[slots[i]] = args[i];
            }
        }
        return f;
    }

    @Override
    public Object call(Object[] args) {
        Frame f = frameFor(args);
        run(f);
        return layout.resultPrim() ? (Object) f.rl : f.ro;
    }

    @Override
    public void iterate(Object[] args, LoopBody body) {
        Frame f = frameFor(args);
        f.body = body;
        run(f);
    }
}
