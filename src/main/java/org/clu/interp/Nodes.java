package org.clu.interp;

import org.clu.rt.Cancelled;
import org.clu.rt.CluAny;
import org.clu.rt.CluArray;
import org.clu.rt.CluOneof;
import org.clu.rt.CluRecord;
import org.clu.rt.CluRoutine;
import org.clu.rt.CluSeq;
import org.clu.rt.CluSignal;

/** The executable nodes that are not specific to a built-in type. */
final class Nodes {

    private Nodes() {
    }

    static final E[] NO_ARGS = new E[0];

    // ---------------------------------------------------------------- constants and variables

    static final class ConstL extends E.Prim {
        private final long value;

        ConstL(long value) {
            this.value = value;
        }

        @Override
        long execL(Frame f) {
            return value;
        }
    }

    static final class ConstO extends E.Ref {
        private final Object value;

        ConstO(Object value) {
            this.value = value;
        }

        @Override
        Object exec(Frame f) {
            return value;
        }
    }

    static final class LoadL extends E.Prim {
        private final int slot;

        LoadL(int slot) {
            this.slot = slot;
        }

        @Override
        long execL(Frame f) {
            return f.p[slot];
        }
    }

    static final class LoadO extends E.Ref {
        private final int slot;

        LoadO(int slot) {
            this.slot = slot;
        }

        @Override
        Object exec(Frame f) {
            return f.o[slot];
        }
    }

    /**
     * A read of a variable declared without a value whose objects are not primitive: it signals
     * {@code failure("uninitialized variable")} while the variable has not been assigned. The
     * back end on the JVM checks the same variables.
     */
    static final class LoadChecked extends E.Ref {
        private final int slot;

        LoadChecked(int slot) {
            this.slot = slot;
        }

        @Override
        Object exec(Frame f) {
            return assigned(f.o[slot]);
        }
    }

    /**
     * A read of a variable declared without a value whose objects are a cluster represented by
     * int, bool, char or real: until it is assigned it reads as zero, as on the JVM, where such
     * a variable is a primitive.
     */
    static final class LoadOrZero extends E.Ref {
        private final int slot;

        LoadOrZero(int slot) {
            this.slot = slot;
        }

        @Override
        Object exec(Frame f) {
            Object v = f.o[slot];
            return v == null ? ZERO : v;
        }
    }

    private static final Long ZERO = 0L;

    static Object assigned(Object value) {
        if (value == null) {
            throw CluSignal.failure("uninitialized variable");
        }
        return value;
    }

    /** The own variables of a routine or cluster instance. */
    static final class Owns {
        long[] p = new long[0];
        Object[] o = new Object[0];
    }

    static final class OwnLoadL extends E.Prim {
        private final Owns owns;
        private final int slot;

        OwnLoadL(Owns owns, int slot) {
            this.owns = owns;
            this.slot = slot;
        }

        @Override
        long execL(Frame f) {
            return owns.p[slot];
        }
    }

    static final class OwnLoadO extends E.Ref {
        private final Owns owns;
        private final int slot;

        OwnLoadO(Owns owns, int slot) {
            this.owns = owns;
            this.slot = slot;
        }

        @Override
        Object exec(Frame f) {
            return owns.o[slot];
        }
    }

    /** A read of an own variable declared without a value, see {@link LoadChecked}. */
    static final class OwnLoadChecked extends E.Ref {
        private final Owns owns;
        private final int slot;

        OwnLoadChecked(Owns owns, int slot) {
            this.owns = owns;
            this.slot = slot;
        }

        @Override
        Object exec(Frame f) {
            return assigned(owns.o[slot]);
        }
    }

    /** A read of an own variable declared without a value, see {@link LoadOrZero}. */
    static final class OwnLoadOrZero extends E.Ref {
        private final Owns owns;
        private final int slot;

        OwnLoadOrZero(Owns owns, int slot) {
            this.owns = owns;
            this.slot = slot;
        }

        @Override
        Object exec(Frame f) {
            Object v = owns.o[slot];
            return v == null ? ZERO : v;
        }
    }

    /** Where a value is stored: a slot of the frame or of some own variables. */
    record Target(boolean prim, int slot, Owns owns, Object anyType) {

        Target(boolean prim, int slot, Owns owns) {
            this(prim, slot, owns, null);
        }

        /** This target, for a variable of type any that takes values of the type {@code type}. */
        Target toAny(Object type) {
            return new Target(prim, slot, owns, type);
        }

        void storeBoxed(Frame f, Object v) {
            if (anyType != null) {
                v = new CluAny(anyType, v);
            }
            if (owns != null) {
                if (prim) {
                    owns.p[slot] = (Long) v;
                } else {
                    owns.o[slot] = v;
                }
            } else if (prim) {
                f.p[slot] = (Long) v;
            } else {
                f.o[slot] = v;
            }
        }
    }

    static final class StoreL extends S {
        private final int slot;
        private final E value;

        StoreL(int slot, E value) {
            this.slot = slot;
            this.value = value;
        }

        @Override
        int exec(Frame f) {
            f.p[slot] = value.execL(f);
            return NORMAL;
        }
    }

    static final class StoreO extends S {
        private final int slot;
        private final E value;

        StoreO(int slot, E value) {
            this.slot = slot;
            this.value = value;
        }

        @Override
        int exec(Frame f) {
            f.o[slot] = value.exec(f);
            return NORMAL;
        }
    }

    /** An assignment to an own variable. */
    static final class StoreOwn extends S {
        private final Target target;
        private final E value;

        StoreOwn(Target target, E value) {
            this.target = target;
            this.value = value;
        }

        @Override
        int exec(Frame f) {
            if (target.prim()) {
                target.owns().p[target.slot()] = value.execL(f);
            } else {
                target.owns().o[target.slot()] = value.exec(f);
            }
            return NORMAL;
        }
    }

    /** {@code a, b := e1, e2}: all values are computed before any is assigned. */
    static final class ParallelAssign extends S {
        private final Target[] targets;
        private final E[] values;

        ParallelAssign(Target[] targets, E[] values) {
            this.targets = targets;
            this.values = values;
        }

        @Override
        int exec(Frame f) {
            Object[] v = new Object[values.length];
            for (int i = 0; i < v.length; i++) {
                v[i] = values[i].exec(f);
            }
            for (int i = 0; i < v.length; i++) {
                targets[i].storeBoxed(f, v[i]);
            }
            return NORMAL;
        }
    }

    /** {@code a, b := f()}: the invocation yields an {@code Object[]}. */
    static final class MultiAssign extends S {
        private final Target[] targets;
        private final E call;
        /** For every target: the type to record if the target is of type any, else null. */
        private final Object[] anyTypes;

        MultiAssign(Target[] targets, E call, Object[] anyTypes) {
            this.targets = targets;
            this.call = call;
            this.anyTypes = anyTypes;
        }

        @Override
        int exec(Frame f) {
            Object[] v = (Object[]) call.exec(f);
            for (int i = 0; i < targets.length; i++) {
                Object value = anyTypes[i] == null ? v[i] : new CluAny(anyTypes[i], v[i]);
                targets[i].storeBoxed(f, value);
            }
            return NORMAL;
        }
    }

    /** An expression evaluated for its effect. */
    static final class Eval extends S {
        private final E e;

        Eval(E e) {
            this.e = e;
        }

        @Override
        int exec(Frame f) {
            e.exec(f);
            return NORMAL;
        }
    }

    // ---------------------------------------------------------------- conversions

    /** Converts a value to type any, remembering its type. */
    static final class ToAny extends E.Ref {
        private final E e;
        private final Object type;

        ToAny(E e, Object type) {
            this.e = e;
            this.type = type;
        }

        @Override
        Object exec(Frame f) {
            return new CluAny(type, e.exec(f));
        }
    }

    /** {@code force[t](x)} */
    static final class Force extends E.Ref {
        private final E e;
        private final Object type;

        Force(E e, Object type) {
            this.e = e;
            this.type = type;
        }

        @Override
        Object exec(Frame f) {
            return force(e.exec(f), type);
        }
    }

    static Object force(Object v, Object type) {
        if (v instanceof CluAny any && any.type().equals(type)) {
            return any.value();
        }
        throw new CluSignal("wrong_type");
    }

    /** {@code a cand b} */
    static final class Cand extends E.Prim {
        private final E a;
        private final E b;

        Cand(E a, E b) {
            this.a = a;
            this.b = b;
        }

        @Override
        long execL(Frame f) {
            return a.execL(f) != 0 && b.execL(f) != 0 ? 1 : 0;
        }
    }

    /** {@code a cor b} */
    static final class Cor extends E.Prim {
        private final E a;
        private final E b;

        Cor(E a, E b) {
            this.a = a;
            this.b = b;
        }

        @Override
        long execL(Frame f) {
            return a.execL(f) != 0 || b.execL(f) != 0 ? 1 : 0;
        }
    }

    /** Negates a bool, for {@code ~=} and the other negated operators. */
    static final class NotL extends E.Prim {
        private final E e;

        NotL(E e) {
            this.e = e;
        }

        @Override
        long execL(Frame f) {
            return e.execL(f) == 0 ? 1 : 0;
        }
    }

    // ---------------------------------------------------------------- invocations

    /** How the arguments of a routine are placed in its frame, and where its result is. */
    record Layout(int[] slots, boolean[] prim, int primCount, int refCount, int results, boolean resultPrim) {
    }

    /** An invocation of a procedure defined in CLU. */
    static final class CallUser extends E {
        private final UserRoutine callee;
        private final E[] args;
        private final int[] slots;
        private final boolean[] prim;
        private final boolean resultPrim;

        CallUser(UserRoutine callee, E[] args) {
            this.callee = callee;
            this.args = args;
            this.slots = callee.layout.slots();
            this.prim = callee.layout.prim();
            this.resultPrim = callee.layout.resultPrim();
        }

        private Frame call(Frame f) {
            Frame nf = callee.newFrame();
            for (int i = 0; i < args.length; i++) {
                if (prim[i]) {
                    nf.p[slots[i]] = args[i].execL(f);
                } else {
                    nf.o[slots[i]] = args[i].exec(f);
                }
            }
            callee.run(nf);
            return nf;
        }

        @Override
        Object exec(Frame f) {
            Frame nf = call(f);
            return resultPrim ? (Object) nf.rl : nf.ro;
        }

        @Override
        long execL(Frame f) {
            Frame nf = call(f);
            return resultPrim ? nf.rl : (Long) nf.ro;
        }
    }

    /** An invocation of a routine object with boxed arguments. */
    static final class CallBoxed extends E.Ref {
        private final CluRoutine callee;
        private final E[] args;

        CallBoxed(CluRoutine callee, E[] args) {
            this.callee = callee;
            this.args = args;
        }

        @Override
        Object exec(Frame f) {
            Object[] a = new Object[args.length];
            for (int i = 0; i < a.length; i++) {
                a[i] = args[i].exec(f);
            }
            return callee.call(a);
        }
    }

    /** An invocation of a computed procedure value. */
    static final class CallIndirect extends E.Ref {
        private final E target;
        private final E[] args;

        CallIndirect(E target, E[] args) {
            this.target = target;
            this.args = args;
        }

        @Override
        Object exec(Frame f) {
            CluRoutine callee = (CluRoutine) target.exec(f);
            Object[] a = new Object[args.length];
            for (int i = 0; i < a.length; i++) {
                a[i] = args[i].exec(f);
            }
            return callee.call(a);
        }
    }

    // ---------------------------------------------------------------- control flow

    /** A statement of the program's own code in debug mode: reports it, then runs it. */
    static final class Step extends S {
        private final Debug debug;
        private final int offset;
        /** The exception of a signal statement, else {@code null}. */
        private final String signal;
        private final S statement;

        Step(Debug debug, int offset, String signal, S statement) {
            this.debug = debug;
            this.offset = offset;
            this.signal = signal;
            this.statement = statement;
        }

        @Override
        int exec(Frame f) {
            debug.step(offset, signal);
            return statement.exec(f);
        }
    }

    /** The test of a while statement or an elseif arm in debug mode: reported each time. */
    static final class StepTest extends E.Prim {
        private final Debug debug;
        private final int offset;
        private final E test;

        StepTest(Debug debug, int offset, E test) {
            this.debug = debug;
            this.offset = offset;
            this.test = test;
        }

        @Override
        long execL(Frame f) {
            debug.step(offset, null);
            return test.execL(f);
        }
    }

    static final class Block extends S {
        private final S[] statements;

        Block(S[] statements) {
            this.statements = statements;
        }

        @Override
        int exec(Frame f) {
            for (S s : statements) {
                int status = s.exec(f);
                if (status != NORMAL) {
                    return status;
                }
            }
            return NORMAL;
        }
    }

    static final S NOTHING = new S() {
        @Override
        int exec(Frame f) {
            return NORMAL;
        }
    };

    static final S BREAK_S = new S() {
        @Override
        int exec(Frame f) {
            return BREAK;
        }
    };

    static final S CONTINUE_S = new S() {
        @Override
        int exec(Frame f) {
            return CONTINUE;
        }
    };

    static final class If extends S {
        private final E[] tests;
        private final S[] bodies;
        private final S otherwise;

        If(E[] tests, S[] bodies, S otherwise) {
            this.tests = tests;
            this.bodies = bodies;
            this.otherwise = otherwise;
        }

        @Override
        int exec(Frame f) {
            for (int i = 0; i < tests.length; i++) {
                if (tests[i].execL(f) != 0) {
                    return bodies[i].exec(f);
                }
            }
            return otherwise.exec(f);
        }
    }

    static final class While extends S {
        private final E test;
        private final S body;

        While(E test, S body) {
            this.test = test;
            this.body = body;
        }

        @Override
        int exec(Frame f) {
            while (test.execL(f) != 0) {
                Cancelled.check();
                int status = body.exec(f);
                if (status == BREAK) {
                    break;
                }
                if (status == RETURN) {
                    return RETURN;
                }
            }
            return NORMAL;
        }
    }

    /** {@code for i in int$from_to_by(from, to, by)}, also used for {@code int$from_to}. */
    static final class ForRange extends S {
        private final int slot;
        private final E from;
        private final E to;
        private final E by;
        private final S body;

        ForRange(int slot, E from, E to, E by, S body) {
            this.slot = slot;
            this.from = from;
            this.to = to;
            this.by = by;
            this.body = body;
        }

        @Override
        int exec(Frame f) {
            long i = from.execL(f);
            long last = to.execL(f);
            long step = by == null ? 1 : by.execL(f);
            // a step of zero yields the start value forever
            while (step > 0 ? i <= last : step < 0 ? i >= last : true) {
                Cancelled.check();
                f.p[slot] = i;
                int status = body.exec(f);
                if (status == BREAK) {
                    break;
                }
                if (status == RETURN) {
                    return RETURN;
                }
                long next = i + step;
                // stop instead of wrapping around at the ends of the range of long
                if (step > 0 ? next < i : step < 0 && next > i) {
                    break;
                }
                i = next;
            }
            return NORMAL;
        }
    }

    /** {@code for x in array[t]$elements(a)} and {@code for i in array[t]$indexes(a)}. */
    static final class ForArray extends S {
        private final Target target;
        private final E array;
        private final boolean indexes;
        private final S body;

        ForArray(Target target, E array, boolean indexes, S body) {
            this.target = target;
            this.array = array;
            this.indexes = indexes;
            this.body = body;
        }

        @Override
        int exec(Frame f) {
            CluArray a = (CluArray) array.exec(f);
            long low = a.low();
            int size = a.size();
            for (int k = 0; k < size; k++) {
                if (indexes) {
                    f.p[target.slot()] = low + k;
                } else {
                    // the array may have changed in the loop body
                    long index = low + k;
                    if (index < a.low() || index > a.high()) {
                        throw CluSignal.failure("array bounds exception");
                    }
                    if (target.prim()) {
                        f.p[target.slot()] = a.fetchL(index);
                    } else {
                        f.o[target.slot()] = a.fetch(index);
                    }
                }
                int status = body.exec(f);
                if (status == BREAK) {
                    break;
                }
                if (status == RETURN) {
                    return RETURN;
                }
            }
            return NORMAL;
        }
    }

    /** {@code for x in sequence[t]$elements(s)} and {@code for i in sequence[t]$indexes(s)}. */
    static final class ForSeq extends S {
        private final Target target;
        private final E seq;
        private final boolean indexes;
        private final S body;

        ForSeq(Target target, E seq, boolean indexes, S body) {
            this.target = target;
            this.seq = seq;
            this.indexes = indexes;
            this.body = body;
        }

        @Override
        int exec(Frame f) {
            CluSeq s = (CluSeq) seq.exec(f);
            int size = s.size();
            for (int k = 0; k < size; k++) {
                if (indexes) {
                    f.p[target.slot()] = k + 1;
                } else if (target.prim()) {
                    f.p[target.slot()] = s.isPrim() ? s.atL(k) : (Long) s.atO(k);
                } else {
                    f.o[target.slot()] = s.at(k);
                }
                int status = body.exec(f);
                if (status == BREAK) {
                    break;
                }
                if (status == RETURN) {
                    return RETURN;
                }
            }
            return NORMAL;
        }
    }

    /** {@code for c in string$chars(s)} */
    static final class ForChars extends S {
        private final int slot;
        private final E string;
        private final S body;

        ForChars(int slot, E string, S body) {
            this.slot = slot;
            this.string = string;
            this.body = body;
        }

        @Override
        int exec(Frame f) {
            String s = (String) string.exec(f);
            for (int k = 0; k < s.length(); k++) {
                f.p[slot] = s.charAt(k);
                int status = body.exec(f);
                if (status == BREAK) {
                    break;
                }
                if (status == RETURN) {
                    return RETURN;
                }
            }
            return NORMAL;
        }
    }

    /** A for statement over any iterator: the body runs as a callback of the iterator. */
    static final class ForIter extends S {
        /** The iterator if it is known when the program is loaded, else {@code null}. */
        private final CluRoutine iterator;
        /** The expression that computes the iterator, if it is not known. */
        private final E target;
        private final E[] args;
        private final Target[] variables;
        private final S body;
        /** In debug mode: the stack, and the routine that contains the statement; else null. */
        private final Debug debug;
        private final UserRoutine owner;

        ForIter(CluRoutine iterator, E target, E[] args, Target[] variables, S body, Debug debug,
                UserRoutine owner) {
            this.iterator = iterator;
            this.target = target;
            this.args = args;
            this.variables = variables;
            this.body = body;
            this.debug = debug;
            this.owner = owner;
        }

        @Override
        int exec(Frame f) {
            CluRoutine it = iterator != null ? iterator : (CluRoutine) target.exec(f);
            Object[] a = new Object[args.length];
            for (int i = 0; i < a.length; i++) {
                a[i] = args[i].exec(f);
            }
            Loop loop = new Loop(f);
            try {
                it.iterate(a, loop);
            } catch (BodyEscape e) {
                if (e.loop == loop) {
                    throw e.signal;
                }
                throw e;
            }
            return loop.status == RETURN ? RETURN : NORMAL;
        }

        private final class Loop extends CluRoutine.LoopBody {
            private final Frame f;
            int status;

            Loop(Frame f) {
                this.f = f;
            }

            @Override
            public boolean yield(Object values) {
                if (variables.length == 1) {
                    variables[0].storeBoxed(f, values);
                } else if (variables.length > 1) {
                    Object[] v = (Object[]) values;
                    for (int i = 0; i < variables.length; i++) {
                        variables[i].storeBoxed(f, v[i]);
                    }
                }
                int st;
                Activation a = debug == null ? null : debug.push(owner, f, true);
                try {
                    st = body.exec(f);
                } catch (CluSignal s) {
                    if (a != null) {
                        debug.escape(a);
                    }
                    throw new BodyEscape(this, s);
                } finally {
                    if (a != null) {
                        debug.pop(a);
                    }
                }
                if (st == BREAK || st == RETURN) {
                    status = st;
                    return false;
                }
                return true;
            }
        }
    }

    /** {@code yield(values)} in an iterator. */
    static final class Yield extends S {
        private final E[] values;

        Yield(E[] values) {
            this.values = values;
        }

        @Override
        int exec(Frame f) {
            Object v;
            if (values.length == 1) {
                v = values[0].exec(f);
            } else if (values.length == 0) {
                v = null;
            } else {
                Object[] a = new Object[values.length];
                for (int i = 0; i < a.length; i++) {
                    a[i] = values[i].exec(f);
                }
                v = a;
            }
            return f.body.yield(v) ? NORMAL : RETURN;
        }
    }

    static final class ReturnNone extends S {
        @Override
        int exec(Frame f) {
            return RETURN;
        }
    }

    static final class ReturnL extends S {
        private final E value;

        ReturnL(E value) {
            this.value = value;
        }

        @Override
        int exec(Frame f) {
            f.rl = value.execL(f);
            return RETURN;
        }
    }

    static final class ReturnO extends S {
        private final E value;

        ReturnO(E value) {
            this.value = value;
        }

        @Override
        int exec(Frame f) {
            f.ro = value.exec(f);
            return RETURN;
        }
    }

    static final class ReturnMulti extends S {
        private final E[] values;

        ReturnMulti(E[] values) {
            this.values = values;
        }

        @Override
        int exec(Frame f) {
            Object[] a = new Object[values.length];
            for (int i = 0; i < a.length; i++) {
                a[i] = values[i].exec(f);
            }
            f.ro = a;
            return RETURN;
        }
    }

    /**
     * {@code signal name(args)} and {@code exit name(args)}. A signal belongs to the routine
     * activation and leaves it: no handler of the routine itself handles it. An exit is handled
     * by a handler of the routine.
     */
    static final class Signal extends S {
        private final String name;
        private final E[] args;
        private final boolean exit;

        Signal(String name, E[] args, boolean exit) {
            this.name = name;
            this.args = args;
            this.exit = exit;
        }

        @Override
        int exec(Frame f) {
            Object[] a = new Object[args.length];
            for (int i = 0; i < a.length; i++) {
                a[i] = args[i].exec(f);
            }
            CluSignal s = new CluSignal(name, a);
            if (!exit) {
                s.owner = f;
            }
            throw s;
        }
    }

    /** One arm of an except statement. */
    record Handler(String[] names, boolean anyArguments, Target[] variables, S body) {
    }

    /** {@code statement except when ... others ... end} */
    static final class Except extends S {
        private final S statement;
        private final Handler[] handlers;
        /** The others arm, or {@code null}. */
        private final S others;
        /** The variable of the others arm that receives the exception name, or {@code null}. */
        private final Target othersName;

        Except(S statement, Handler[] handlers, S others, Target othersName) {
            this.statement = statement;
            this.handlers = handlers;
            this.others = others;
            this.othersName = othersName;
        }

        @Override
        int exec(Frame f) {
            try {
                return statement.exec(f);
            } catch (CluSignal s) {
                if (s.owner == f) {
                    // signalled or resignalled by this activation: it leaves the routine
                    throw s;
                }
                for (Handler h : handlers) {
                    for (String name : h.names()) {
                        if (name.equals(s.name)) {
                            if (!h.anyArguments()) {
                                Target[] v = h.variables();
                                Object[] results = s.results(v.length);
                                for (int i = 0; i < v.length; i++) {
                                    v[i].storeBoxed(f, results[i]);
                                }
                            }
                            return h.body().exec(f);
                        }
                    }
                }
                if (others == null) {
                    throw s;
                }
                if (othersName != null) {
                    othersName.storeBoxed(f, s.name);
                }
                return others.exec(f);
            }
        }
    }

    /** {@code statement resignal names}: the named exceptions become exceptions of this routine. */
    static final class Resignal extends S {
        private final S statement;
        private final String[] names;

        Resignal(S statement, String[] names) {
            this.statement = statement;
            this.names = names;
        }

        @Override
        int exec(Frame f) {
            try {
                return statement.exec(f);
            } catch (CluSignal s) {
                for (String name : names) {
                    if (name.equals(s.name)) {
                        s.owner = f;
                        break;
                    }
                }
                throw s;
            }
        }
    }

    /** {@code tagcase} */
    static final class TagCase extends S {
        private final E subject;
        /** For every tag: the arm that handles it, or {@code null} for the others arm. */
        private final S[] arms;
        /** For every tag: the variable that receives the value, or {@code null}. */
        private final Target[] variables;
        private final S others;

        TagCase(E subject, S[] arms, Target[] variables, S others) {
            this.subject = subject;
            this.arms = arms;
            this.variables = variables;
            this.others = others;
        }

        @Override
        int exec(Frame f) {
            CluOneof v = (CluOneof) subject.exec(f);
            S arm = arms[v.tag];
            if (arm == null) {
                return others.exec(f);
            }
            Target variable = variables[v.tag];
            if (variable != null) {
                variable.storeBoxed(f, v.value);
            }
            return arm.exec(f);
        }
    }

    // ---------------------------------------------------------------- constructors and fields

    /** A record or struct constructor; the field values are in selector order. */
    static final class MakeRecord extends E.Ref {
        /** The expressions in source order. */
        private final E[] values;
        /** For every field, in selector order: the index of its expression. */
        private final int[] source;

        MakeRecord(E[] values, int[] source) {
            this.values = values;
            this.source = source;
        }

        @Override
        Object exec(Frame f) {
            Object[] v = new Object[values.length];
            for (int i = 0; i < v.length; i++) {
                v[i] = values[i].exec(f);
            }
            Object[] fields = new Object[source.length];
            for (int i = 0; i < fields.length; i++) {
                fields[i] = v[source[i]];
            }
            return new CluRecord(fields);
        }
    }

    static final class GetField extends E.Ref {
        private final E object;
        private final int index;

        GetField(E object, int index) {
            this.object = object;
            this.index = index;
        }

        @Override
        Object exec(Frame f) {
            return ((CluRecord) object.exec(f)).fields[index];
        }
    }

    /** {@code array[t]$[low: e1, e2, ...]} */
    static final class MakeArray extends E.Ref {
        private final boolean prim;
        private final E low;
        private final E[] elements;
        private final Builtins ops;

        MakeArray(boolean prim, E low, E[] elements, Builtins ops) {
            this.prim = prim;
            this.low = low;
            this.elements = elements;
            this.ops = ops;
        }

        /**
         * As PCLU, which compiles a constructor as create(low) and addh for each element: the
         * elements are computed in order, and a high bound beyond the int range is a failure
         * when the element that would get it is added.
         */
        @Override
        Object exec(Frame f) {
            long lowBound = low == null ? 1 : low.execL(f);
            CluArray a = new CluArray(prim, lowBound, elements.length);
            for (E e : elements) {
                if (prim) {
                    long v = e.execL(f);
                    ops.checkArray(lowBound, a.size() + 1L);
                    a.addhL(v);
                } else {
                    Object v = e.exec(f);
                    ops.checkArray(lowBound, a.size() + 1L);
                    a.addhO(v);
                }
            }
            return a;
        }
    }

    /** {@code sequence[t]$[e1, e2, ...]} */
    static final class MakeSeq extends E.Ref {
        private final boolean prim;
        private final E[] elements;

        MakeSeq(boolean prim, E[] elements) {
            this.prim = prim;
            this.elements = elements;
        }

        @Override
        Object exec(Frame f) {
            if (prim) {
                long[] p = new long[elements.length];
                for (int i = 0; i < p.length; i++) {
                    p[i] = elements[i].execL(f);
                }
                return new CluSeq(p);
            }
            Object[] o = new Object[elements.length];
            for (int i = 0; i < o.length; i++) {
                o[i] = elements[i].exec(f);
            }
            return new CluSeq(o);
        }
    }
}
