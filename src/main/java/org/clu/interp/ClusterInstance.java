package org.clu.interp;

import java.util.IdentityHashMap;
import java.util.Map;

import org.clu.sema.Symbol;
import org.clu.sema.Type;
import org.clu.sema.TypeArg;

/** A cluster with actual parameters: the home of the cluster's own variables. */
final class ClusterInstance {

    final Symbol.Cluster symbol;
    final Map<Symbol.Param, TypeArg> bindings;
    final Nodes.Owns owns = new Nodes.Owns();
    final Map<Symbol.Variable, Nodes.Target> variables = new IdentityHashMap<>();
    /** The representation type with the actual parameters. */
    Type rep;
    /** The initialization of the own variables and the size of the frame it needs. */
    S init = Nodes.NOTHING;
    int primCount;
    int refCount;
    private boolean ready;

    ClusterInstance(Symbol.Cluster symbol, Map<Symbol.Param, TypeArg> bindings) {
        this.symbol = symbol;
        this.bindings = bindings;
    }

    /** Runs the initializations of the own variables, once. */
    void initialize() {
        if (!ready) {
            ready = true;
            init.exec(new Frame(primCount, refCount));
        }
    }
}
