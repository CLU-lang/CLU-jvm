package org.clu.interp;

import java.util.Map;

import org.clu.rt.Cancelled;
import org.clu.rt.CluRoutine;
import org.clu.rt.CluSignal;
import org.clu.sema.Analysis;
import org.clu.sema.Symbol;
import org.clu.sema.Type;
import org.clu.sema.TypeArg;

/**
 * A routine defined in CLU together with the actual parameters of the routine and of its
 * cluster. Every such instance has its own code and its own own variables.
 */
final class UserRoutine extends CluRoutine {

    /** The executable form of a routine. */
    record Code(S ownInit, S body, int primCount, int refCount, Map<Symbol.Variable, Nodes.Target> variables) {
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

    private Analysis analysis;

    /** The analysis of the unit that defines the routine. */
    Analysis analysis() {
        Analysis a = analysis;
        if (a == null) {
            a = interpreter.analysisOf(symbol);
            analysis = a;
        }
        return a;
    }

    /** The code if the routine has been translated, else {@code null}. */
    Code loaded() {
        return code;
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
        Debug debug = interpreter.debug;
        if (debug != null) {
            runDebug(c, f, debug);
            return;
        }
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

    /** {@link #run} in debug mode: the activation is on the stack, failures are reported. */
    private void runDebug(Code c, Frame f, Debug debug) {
        Activation a = debug.push(this, f, false);
        try {
            int status = c.body().exec(f);
            if (needsResult && status != S.RETURN) {
                throw CluSignal.failure("no return values");
            }
        } catch (CluSignal s) {
            CluSignal out = s.owner != f && !s.isFailure() ? CluSignal.failure(s.name) : s;
            if (out.isFailure()) {
                debug.failure(out);
            }
            throw out;
        } catch (StackOverflowError e) {
            CluSignal out = CluSignal.failure("stack overflow");
            debug.overflow(out, a);
            throw out;
        } finally {
            debug.pop(a);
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
