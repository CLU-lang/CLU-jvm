package org.clu.interp;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

import org.clu.ast.Definition;
import org.clu.ast.Equate;
import org.clu.ast.Expr;
import org.clu.ast.Name;
import org.clu.ast.Stmt;
import org.clu.ir.ProgramIndex;
import org.clu.rt.CluNull;
import org.clu.rt.CluRoutine;
import org.clu.rt.Reals;
import org.clu.sema.Analysis;
import org.clu.sema.Den;
import org.clu.sema.OpRef;
import org.clu.sema.Symbol;
import org.clu.sema.Type;
import org.clu.sema.TypeArg;
import org.clu.source.SourceText;

/**
 * Translates the syntax tree of one routine instance into executable nodes.
 *
 * <p>The translation is done per instance: all type parameters have actual values, so every
 * type is known, every operation is bound to its implementation, and variables of the types
 * int, bool, char and real get unboxed slots.
 */
final class Lowerer {

    private final Interpreter in;
    private final Analysis analysis;
    private final Map<Symbol.Param, TypeArg> bindings;
    /** The representation type of the enclosing cluster instance, or {@code null}. */
    private final Type rep;
    private final ClusterInstance cluster;
    private final Nodes.Owns owns;
    private final Map<Symbol.Variable, Nodes.Target> variables = new IdentityHashMap<>();
    private int primCount;
    private int refCount;
    private int ownPrim;
    private int ownRef;
    /** Guards against equates that refer to themselves. */
    private int equateDepth;
    /**
     * The include file of the equate whose value is being translated, or {@code null} while
     * translating text of the analyzed file. Spans of literals refer to this text.
     */
    private SourceText equateSource;

    Lowerer(Interpreter in, Analysis analysis, Map<Symbol.Param, TypeArg> bindings, Type rep,
            ClusterInstance cluster, Nodes.Owns owns) {
        this.in = in;
        this.analysis = analysis;
        this.bindings = bindings;
        this.rep = rep;
        this.cluster = cluster;
        this.owns = owns;
        this.debug = in.debugFor(analysis);
    }

    /** In debug mode for the program's own code: the stack that statements report to. */
    private final Debug debug;
    /** The routine instance being translated; {@code null} for a cluster's own variables. */
    private UserRoutine currentRoutine;

    // ---------------------------------------------------------------- routines and clusters

    /** The code of a routine instance. */
    UserRoutine.Code routine(UserRoutine r) {
        current = r.symbol;
        currentRoutine = r;
        Definition.Routine node = r.symbol.node();
        Nodes.Layout layout = r.layout;
        int i = 0;
        for (Stmt.Decl d : node.arguments()) {
            for (Name n : d.names()) {
                Symbol.Variable v = (Symbol.Variable) analysis.symbol(n);
                variables.put(v, new Nodes.Target(layout.prim()[i], layout.slots()[i], null));
                i++;
            }
        }
        primCount = layout.primCount();
        refCount = layout.refCount();
        S ownInit = owns(node.owns());
        S body = block(node.body());
        return new UserRoutine.Code(ownInit, body, primCount, refCount, variables);
    }

    /**
     * Translates an expression of a debugger for a routine instance whose code exists: the
     * expression reads the variables of the instance's frames and own variables.
     *
     * @param formal the type of the place the value goes to, or {@code null}
     * @throws IllegalStateException if the expression reads a variable that has no storage,
     *                               because the routine never uses it
     */
    E snippet(UserRoutine r, Expr e, Type formal) {
        current = r.symbol;
        variables.putAll(r.loaded().variables());
        snippet = true;
        return formal == null ? expr(e) : coerce(e, formal);
    }

    /** Whether an expression of a debugger is translated: no variable gets new storage. */
    private boolean snippet;

    /** Allocates the own variables of a cluster instance and returns their initialization. */
    S clusterOwns(Definition.Cluster node) {
        return owns(node.owns());
    }

    int primCount() {
        return primCount;
    }

    int refCount() {
        return refCount;
    }

    private S owns(List<Definition.Own> list) {
        // allocate all own variables first: the storage must exist before any code runs
        for (Definition.Own o : list) {
            for (Stmt.Decl d : o.decls()) {
                for (Name n : d.names()) {
                    Symbol.Variable v = (Symbol.Variable) analysis.symbol(n);
                    boolean prim = in.isPrim(conc(v.type()));
                    Nodes.Target t = new Nodes.Target(prim, prim ? ownPrim++ : ownRef++, owns);
                    variables.put(v, t);
                    if (cluster != null && owns == cluster.owns) {
                        cluster.variables.put(v, t);
                    }
                }
            }
        }
        owns.p = new long[ownPrim];
        owns.o = new Object[ownRef];
        List<S> init = new ArrayList<>();
        for (Definition.Own o : list) {
            if (o.value() != null) {
                init.add(initialize(o.decls(), o.value()));
            }
        }
        return new Nodes.Block(init.toArray(new S[0]));
    }

    // ---------------------------------------------------------------- types and variables

    /** A type with the actual parameters of this instance. */
    private Type conc(Type t) {
        return Type.substitute(t, bindings, rep);
    }

    private boolean prim(Type t) {
        return in.isPrim(conc(t));
    }

    private Nodes.Target target(Symbol.Variable v) {
        Nodes.Target t = variables.get(v);
        if (t == null && v.storage() == Symbol.Variable.Storage.OWN && cluster != null) {
            t = cluster.variables.get(v);
        }
        if (t == null) {
            if (snippet) {
                throw new IllegalStateException(v.name() + " has no value: the routine never uses it");
            }
            boolean prim = prim(v.type());
            t = new Nodes.Target(prim, prim ? primCount++ : refCount++, null);
            variables.put(v, t);
        }
        return t;
    }

    private Nodes.Target target(Name declaredOrUsed) {
        return target((Symbol.Variable) analysis.symbol(declaredOrUsed));
    }

    /** Reads a variable for an expression. */
    private E read(Symbol.Variable v) {
        Nodes.Target t = target(v);
        if (!v.declaredWithoutValue() || t.prim()) {
            return load(t);
        }
        // as the back end on the JVM: a variable whose objects are primitive there reads as
        // zero until it is assigned, every other one must be assigned before it is read
        boolean zero = primitiveRep(v.type());
        if (t.owns() != null) {
            return zero ? new Nodes.OwnLoadOrZero(t.owns(), t.slot()) : new Nodes.OwnLoadChecked(t.owns(), t.slot());
        }
        return zero ? new Nodes.LoadOrZero(t.slot()) : new Nodes.LoadChecked(t.slot());
    }

    /** Whether the type is a cluster represented, directly or through other clusters, by int, bool, char or real. */
    private boolean primitiveRep(Type type) {
        Type t = conc(type);
        for (int depth = 0; depth <= 32; depth++) {
            if (in.isPrim(t)) {
                return true;
            }
            if (!(t instanceof Type.ClusterType ct) || ct.cluster().rep() == null) {
                return false;
            }
            t = ProgramIndex.rep(ct);
        }
        return false;
    }

    private E load(Nodes.Target t) {
        if (t.owns() != null) {
            return t.prim() ? new Nodes.OwnLoadL(t.owns(), t.slot()) : new Nodes.OwnLoadO(t.owns(), t.slot());
        }
        return t.prim() ? new Nodes.LoadL(t.slot()) : new Nodes.LoadO(t.slot());
    }

    private S store(Nodes.Target t, E value) {
        if (t.owns() != null) {
            return new Nodes.StoreOwn(t, value);
        }
        return t.prim() ? new Nodes.StoreL(t.slot(), value) : new Nodes.StoreO(t.slot(), value);
    }

    /** The static type of an expression in this instance. */
    private Type typeOf(Expr e) {
        Den den = analysis.denotation(e);
        return switch (den) {
            case Den.Value v -> conc(v.type());
            case Den.Var v -> conc(v.variable().type());
            case Den.ParamValue p -> conc(p.param().type());
            case Den.Routine r -> conc(r.ref().type());
            case null, default -> throw new IllegalStateException("expression has no type: " + e);
        };
    }

    /** An expression whose value goes to a place of type {@code formal}. */
    private E coerce(Expr e, Type formal) {
        E node = expr(e);
        if (conc(formal) == Type.ANY) {
            Type actual = typeOf(e);
            if (actual != Type.ANY) {
                return new Nodes.ToAny(node, actual);
            }
        }
        return node;
    }

    // ---------------------------------------------------------------- statements

    private S block(List<Stmt> statements) {
        if (statements.size() == 1) {
            return statement(statements.get(0));
        }
        S[] nodes = new S[statements.size()];
        for (int i = 0; i < nodes.length; i++) {
            nodes[i] = statement(statements.get(i));
        }
        return new Nodes.Block(nodes);
    }

    private S body(Stmt.Body body) {
        return body == null ? Nodes.NOTHING : block(body.statements());
    }

    private List<Symbol.Variable> declared(List<Stmt.Decl> decls) {
        List<Symbol.Variable> list = new ArrayList<>();
        for (Stmt.Decl d : decls) {
            for (Name n : d.names()) {
                list.add((Symbol.Variable) analysis.symbol(n));
            }
        }
        return list;
    }

    /** {@code decls := value} */
    private S initialize(List<Stmt.Decl> decls, Expr value) {
        List<Symbol.Variable> vars = declared(decls);
        if (vars.size() == 1) {
            Symbol.Variable v = vars.get(0);
            return store(target(v), coerce(value, v.type()));
        }
        return multiAssign(vars, value);
    }

    /** {@code a, b := invocation} */
    private S multiAssign(List<Symbol.Variable> vars, Expr value) {
        Nodes.Target[] targets = new Nodes.Target[vars.size()];
        Object[] anyTypes = new Object[vars.size()];
        List<Type> results = ((Den.Multi) analysis.denotation(value)).types();
        for (int i = 0; i < targets.length; i++) {
            targets[i] = target(vars.get(i));
            Type result = conc(results.get(i));
            if (conc(vars.get(i).type()) == Type.ANY && result != Type.ANY) {
                anyTypes[i] = result;
            }
        }
        return new Nodes.MultiAssign(targets, expr(value), anyTypes);
    }

    private S statement(Stmt s) {
        S code = translate(s);
        if (debug == null || currentRoutine == null) {
            return code;
        }
        return switch (s) {
            // no code, or the statements inside report themselves
            case Stmt.DeclStmt d -> code;
            case Stmt.Begin b -> code;
            case Stmt.Except x -> code;
            case Stmt.Resignal r -> code;
            // the test reports itself on every pass
            case Stmt.While w -> code;
            case Stmt.Signal g -> new Nodes.Step(debug, s.span().start(), g.name().text(), code);
            default -> new Nodes.Step(debug, s.span().start(), null, code);
        };
    }

    /** In debug mode, a test that reports the statement or arm at {@code offset} each time. */
    private E test(E test, int offset) {
        return debug == null || currentRoutine == null ? test : new Nodes.StepTest(debug, offset, test);
    }

    private S translate(Stmt s) {
        switch (s) {
            case Stmt.DeclStmt d -> {
                return Nodes.NOTHING;
            }
            case Stmt.DeclInit d -> {
                return initialize(d.decls(), d.value());
            }
            case Stmt.Assign a -> {
                List<Symbol.Variable> vars = new ArrayList<>();
                for (Name n : a.targets()) {
                    vars.add((Symbol.Variable) analysis.symbol(n));
                }
                if (vars.size() == 1) {
                    return store(target(vars.get(0)), coerce(a.values().get(0), vars.get(0).type()));
                }
                if (a.values().size() == 1) {
                    return multiAssign(vars, a.values().get(0));
                }
                Nodes.Target[] targets = new Nodes.Target[vars.size()];
                E[] values = new E[vars.size()];
                for (int i = 0; i < targets.length; i++) {
                    targets[i] = target(vars.get(i));
                    values[i] = coerce(a.values().get(i), vars.get(i).type());
                }
                return new Nodes.ParallelAssign(targets, values);
            }
            case Stmt.SugarAssign a -> {
                OpRef op = analysis.operation(a);
                List<Expr> args = switch (a.target()) {
                    case Expr.Get g -> List.of(g.object(), a.value());
                    case Expr.Fetch f -> List.of(f.object(), f.index(), a.value());
                    case Expr.BracketRef r -> List.of(analysis.object(r), r.arguments().get(0), a.value());
                    default -> throw new IllegalStateException("bad assignment target");
                };
                return new Nodes.Eval(call(op, args));
            }
            case Stmt.InvokeStmt i -> {
                return new Nodes.Eval(expr(i.invocation()));
            }
            case Stmt.If i -> {
                E[] tests = new E[i.arms().size()];
                S[] bodies = new S[tests.length];
                for (int k = 0; k < tests.length; k++) {
                    tests[k] = expr(i.arms().get(k).test());
                    if (k > 0) {
                        tests[k] = test(tests[k], i.arms().get(k).span().start());
                    }
                    bodies[k] = body(i.arms().get(k).body());
                }
                return new Nodes.If(tests, bodies, body(i.otherwise()));
            }
            case Stmt.While w -> {
                return new Nodes.While(test(expr(w.test()), w.span().start()), body(w.body()));
            }
            case Stmt.For f -> {
                return forStatement(f);
            }
            case Stmt.TagCase t -> {
                return tagCase(t);
            }
            case Stmt.Return r -> {
                return returnStatement(r);
            }
            case Stmt.Yield y -> {
                List<Type> yields = current.signature().results();
                E[] values = new E[y.values().size()];
                for (int i = 0; i < values.length; i++) {
                    values[i] = coerce(y.values().get(i), yields.get(i));
                }
                return new Nodes.Yield(values);
            }
            case Stmt.Signal g -> {
                Type.Signal declared = current == null ? null : current.signature().signal(g.name().text());
                return signal(g.name().text(), g.arguments(), declared, false);
            }
            case Stmt.Exit x -> {
                return signal(x.name().text(), x.arguments(), null, true);
            }
            case Stmt.Break b -> {
                return Nodes.BREAK_S;
            }
            case Stmt.Continue c -> {
                return Nodes.CONTINUE_S;
            }
            case Stmt.Begin b -> {
                return body(b.body());
            }
            case Stmt.Except x -> {
                S statement = statement(x.statement());
                Nodes.Handler[] handlers = new Nodes.Handler[x.handlers().size()];
                for (int i = 0; i < handlers.length; i++) {
                    Stmt.Handler h = x.handlers().get(i);
                    String[] names = h.names().stream().map(Name::text).toArray(String[]::new);
                    List<Symbol.Variable> vars = declared(h.decls());
                    Nodes.Target[] targets = new Nodes.Target[vars.size()];
                    for (int k = 0; k < targets.length; k++) {
                        targets[k] = target(vars.get(k));
                    }
                    handlers[i] = new Nodes.Handler(names, h.anyArguments(), targets, body(h.body()));
                }
                S others = null;
                Nodes.Target othersName = null;
                if (x.others() != null) {
                    if (x.others().variable() != null) {
                        othersName = target(x.others().variable().names().get(0));
                    }
                    others = body(x.others().body());
                }
                return new Nodes.Except(statement, handlers, others, othersName);
            }
            case Stmt.Resignal r -> {
                String[] names = r.names().stream().map(Name::text).toArray(String[]::new);
                return new Nodes.Resignal(statement(r.statement()), names);
            }
            case Stmt.Bad b -> throw new IllegalStateException("the program has syntax errors");
        }
    }

    /** The routine whose body is being translated; {@code null} for a cluster's own variables. */
    private Symbol.Routine current;

    private S signal(String name, List<Expr> arguments, Type.Signal declared, boolean exit) {
        E[] args = new E[arguments.size()];
        for (int i = 0; i < args.length; i++) {
            args[i] = declared != null && i < declared.types().size()
                    ? coerce(arguments.get(i), declared.types().get(i)) : expr(arguments.get(i));
        }
        return new Nodes.Signal(name, args, exit);
    }

    private S returnStatement(Stmt.Return r) {
        if (r.values().isEmpty()) {
            return new Nodes.ReturnNone();
        }
        List<Type> results = current.signature().results();
        if (results.size() == 1) {
            E value = coerce(r.values().get(0), results.get(0));
            return prim(results.get(0)) ? new Nodes.ReturnL(value) : new Nodes.ReturnO(value);
        }
        E[] values = new E[results.size()];
        for (int i = 0; i < values.length; i++) {
            values[i] = coerce(r.values().get(i), results.get(i));
        }
        return new Nodes.ReturnMulti(values);
    }

    private S tagCase(Stmt.TagCase t) {
        Type.SelectorType type = (Type.SelectorType) typeOf(t.subject());
        int n = type.fields().size();
        S[] arms = new S[n];
        Nodes.Target[] targets = new Nodes.Target[n];
        for (Stmt.TagArm arm : t.arms()) {
            Nodes.Target variable = arm.variable() == null ? null : target(arm.variable().names().get(0));
            S body = body(arm.body());
            for (Name tag : arm.tags()) {
                for (int i = 0; i < n; i++) {
                    if (type.fields().get(i).name().equals(tag.text())) {
                        arms[i] = body;
                        targets[i] = variable;
                    }
                }
            }
        }
        return new Nodes.TagCase(expr(t.subject()), arms, targets, body(t.others()));
    }

    private S forStatement(Stmt.For f) {
        List<Symbol.Variable> vars = new ArrayList<>();
        if (!f.decls().isEmpty()) {
            vars.addAll(declared(f.decls()));
        } else {
            for (Name n : f.targets()) {
                vars.add((Symbol.Variable) analysis.symbol(n));
            }
        }
        Nodes.Target[] targets = new Nodes.Target[vars.size()];
        for (int i = 0; i < targets.length; i++) {
            targets[i] = target(vars.get(i));
        }
        Expr.Invoke invoke = (Expr.Invoke) f.call();
        Den den = analysis.denotation(invoke.target());
        // loop variables of type any convert the values of other types
        Type.ApplyType iterType = den instanceof Den.Routine r ? (Type.ApplyType) conc(r.ref().type())
                : (Type.ApplyType) typeOf(invoke.target());
        boolean converts = false;
        for (int i = 0; i < targets.length; i++) {
            Type yielded = conc(iterType.results().get(i));
            if (conc(vars.get(i).type()) == Type.ANY && yielded != Type.ANY) {
                targets[i] = targets[i].toAny(yielded);
                converts = true;
            }
        }
        if (!(den instanceof Den.Routine routine)) {
            // an iterator held in a variable
            Type.ApplyType type = (Type.ApplyType) typeOf(invoke.target());
            return new Nodes.ForIter(null, expr(invoke.target()), arguments(invoke.arguments(), type.args()), targets,
                    body(f.body()), loopDebug(), currentRoutine);
        }
        OpRef ref = routine.ref();
        Type owner = ref.owner() == null ? null : conc(ref.owner());
        List<Expr> a = invoke.arguments();
        boolean plain = targets.length == 1 && targets[0].owns() == null && !converts;
        if (plain && owner instanceof Type.ClusterType ct && ct.cluster().isLibrary()) {
            Nodes.Target t = targets[0];
            String operation = ct.cluster().name() + "$" + ref.name();
            switch (operation) {
                case "int_$from_to":
                    if (t.prim()) {
                        return new Nodes.ForRange(t.slot(), expr(a.get(0)), expr(a.get(1)), null, body(f.body()));
                    }
                    break;
                case "int_$from_to_by":
                    if (t.prim()) {
                        return new Nodes.ForRange(t.slot(), expr(a.get(0)), expr(a.get(1)), expr(a.get(2)),
                                body(f.body()));
                    }
                    break;
                case "array_$elements":
                    if (t.prim() == in.isPrim((Type) ct.args().get(0))) {
                        return new Nodes.ForArray(t, expr(a.get(0)), false, body(f.body()));
                    }
                    break;
                case "array_$indexes":
                    if (t.prim()) {
                        return new Nodes.ForArray(t, expr(a.get(0)), true, body(f.body()));
                    }
                    break;
                case "sequence_$elements":
                    if (t.prim() == in.isPrim((Type) ct.args().get(0))) {
                        return new Nodes.ForSeq(t, expr(a.get(0)), false, body(f.body()));
                    }
                    break;
                case "sequence_$indexes":
                    if (t.prim()) {
                        return new Nodes.ForSeq(t, expr(a.get(0)), true, body(f.body()));
                    }
                    break;
                case "string_$chars":
                    if (t.prim()) {
                        return new Nodes.ForChars(t.slot(), expr(a.get(0)), body(f.body()));
                    }
                    break;
                default:
                    break;
            }
        }
        CluRoutine iterator = resolve(ref);
        return new Nodes.ForIter(iterator, null, arguments(a, ref.type().args()), targets, body(f.body()),
                loopDebug(), currentRoutine);
    }

    /** The stack for the activations of loop bodies over iterators, in debug mode. */
    private Debug loopDebug() {
        return currentRoutine == null ? null : in.debug;
    }

    // ---------------------------------------------------------------- expressions

    private E[] arguments(List<Expr> exprs, List<Type> formals) {
        E[] args = new E[exprs.size()];
        for (int i = 0; i < args.length; i++) {
            args[i] = coerce(exprs.get(i), formals.get(i));
        }
        return args;
    }

    private CluRoutine resolve(OpRef ref) {
        Type owner = ref.owner() == null ? null : conc(ref.owner());
        List<TypeArg> typeArgs = new ArrayList<>();
        for (TypeArg a : ref.typeArgs()) {
            typeArgs.add(Type.substituteArg(a, bindings, rep));
        }
        if (owner == null && ref.routine() == null && ref.name().equals("force")) {
            return in.builtins().force((Type) typeArgs.get(0));
        }
        return in.resolve(owner, ref.name(), ref.routine(), typeArgs);
    }

    /** An invocation of a known routine. */
    private E call(OpRef ref, List<Expr> argExprs) {
        if (ref.owner() == null && ref.routine() == null && ref.name().equals("force")) {
            Type target = conc((Type) ref.typeArgs().get(0));
            E value = coerce(argExprs.get(0), Type.ANY);
            return target == Type.ANY ? value : new Nodes.Force(value, target);
        }
        CluRoutine callee = resolve(ref);
        E[] args = arguments(argExprs, ref.type().args());
        if (callee instanceof UserRoutine user) {
            return new Nodes.CallUser(user, args);
        }
        return ((Builtin) callee).node(args);
    }

    private E constant(TypeArg value) {
        if (value instanceof TypeArg.Const c) {
            return switch (c.value()) {
                case Long l -> new Nodes.ConstL(l);
                case Boolean b -> new Nodes.ConstL(b ? 1 : 0);
                case Character ch -> new Nodes.ConstL(ch);
                case Double d -> new Nodes.ConstL(Reals.bits(Reals.constant((float) (double) d)));
                default -> new Nodes.ConstO(c.value());
            };
        }
        throw new IllegalStateException("parameter has no value: " + value);
    }

    // ---------------------------------------------------------------- real constants

    private static boolean isReal(Type t) {
        return t instanceof Type.ClusterType c && c.cluster().isLibrary() && c.cluster().name().equals("real_");
    }

    private boolean isRealOp(Expr target, String name) {
        return analysis.denotation(target) instanceof Den.Routine r && isReal(r.ref().owner())
                && r.ref().name().equals(name);
    }

    /**
     * The value of a constant expression of type real, computed the way the reference compiler
     * computes it, or {@code null} if the expression is not one the compiler evaluates.
     *
     * <p>The compiler evaluates an operator whose operands are constants, and it evaluates the
     * whole right side of an equate, including invocations of operations of real.
     *
     * @param inEquate whether the expression is (part of) the right side of an equate
     */
    private Float realConstant(Expr e, boolean inEquate, int depth) {
        if (depth > 64) {
            return null;
        }
        switch (e) {
            case Expr.RealLit r -> {
                SourceText text = equateSource != null ? equateSource : analysis.parse().source();
                return Float.parseFloat(text.slice(r.span()));
            }
            case Expr.Minus m -> {
                Float c = realConstant(m.operand(), inEquate, depth + 1);
                return c == null ? null : -c;
            }
            case Expr.Ident id -> {
                if (analysis.symbol(id.name()) instanceof Symbol.Constant k && k.node().value() != null
                        && analysis.denotation(e) instanceof Den.Value v && isReal(v.type())) {
                    SourceText saved = equateSource;
                    equateSource = k.source();
                    try {
                        return realConstant(k.node().value(), true, depth + 1);
                    } finally {
                        equateSource = saved;
                    }
                }
                return null;
            }
            case Expr.Binary b -> {
                if (!(analysis.operation(b) instanceof OpRef op) || !isReal(op.owner()) || b.negated()) {
                    return null;
                }
                Float x = realConstant(b.left(), inEquate, depth + 1);
                Float y = x == null ? null : realConstant(b.right(), inEquate, depth + 1);
                return y == null ? null : realOperation(op.name(), x, y);
            }
            case Expr.Invoke i -> {
                if (!inEquate) {
                    return null;
                }
                if (isRealOp(i.target(), "i2r") && i.arguments().size() == 1) {
                    Long n = intConstant(i.arguments().get(0), depth + 1);
                    return n == null ? null : (float) (long) n;
                }
                if (i.arguments().size() == 2 && analysis.denotation(i.target()) instanceof Den.Routine r
                        && isReal(r.ref().owner())) {
                    Float x = realConstant(i.arguments().get(0), true, depth + 1);
                    Float y = x == null ? null : realConstant(i.arguments().get(1), true, depth + 1);
                    return y == null ? null : realOperation(r.ref().name(), x, y);
                }
                if (isRealOp(i.target(), "abs") && i.arguments().size() == 1) {
                    Float x = realConstant(i.arguments().get(0), true, depth + 1);
                    return x == null ? null : Math.abs(x);
                }
                if (isRealOp(i.target(), "minus") && i.arguments().size() == 1) {
                    Float x = realConstant(i.arguments().get(0), true, depth + 1);
                    return x == null ? null : -x;
                }
                return null;
            }
            default -> {
                return null;
            }
        }
    }

    private static Float realOperation(String name, float x, float y) {
        switch (name) {
            case "add":
                return x + y;
            case "sub":
                return x - y;
            case "mul":
                return x * y;
            case "div":
                return y == 0.0f ? null : x / y;
            case "power": {
                double p = Math.pow(x, y);
                return Double.isNaN(p) ? null : (float) p;
            }
            case "min":
                return x <= y ? x : y;
            case "max":
                return x >= y ? x : y;
            default:
                return null;
        }
    }

    /** The value of a constant expression of type int made of literals, equates and operators. */
    private Long intConstant(Expr e, int depth) {
        if (depth > 64) {
            return null;
        }
        try {
            switch (e) {
                case Expr.IntLit i -> {
                    return i.value();
                }
                case Expr.Minus m -> {
                    Long c = intConstant(m.operand(), depth + 1);
                    return c == null ? null : in.builtins().sub(0, c);
                }
                case Expr.Ident id -> {
                    if (analysis.symbol(id.name()) instanceof Symbol.Constant k && k.node().value() != null) {
                        return intConstant(k.node().value(), depth + 1);
                    }
                    return null;
                }
                case Expr.Binary b -> {
                    Long x = intConstant(b.left(), depth + 1);
                    Long y = x == null ? null : intConstant(b.right(), depth + 1);
                    if (y == null || b.negated()) {
                        return null;
                    }
                    Builtins ops = in.builtins();
                    return switch (b.op()) {
                        case ADD -> ops.add(x, y);
                        case SUB -> ops.sub(x, y);
                        case MUL -> ops.mul(x, y);
                        case DIV -> ops.div(x, y);
                        case MOD -> ops.mod(x, y);
                        case POWER -> ops.power(x, y);
                        default -> null;
                    };
                }
                default -> {
                    return null;
                }
            }
        } catch (org.clu.rt.CluSignal s) {
            return null;
        }
    }

    E expr(Expr e) {
        if (e instanceof Expr.RealLit || e instanceof Expr.Minus || e instanceof Expr.Binary) {
            Float constant = realConstant(e, false, 0);
            if (constant != null) {
                return new Nodes.ConstL(Reals.bits(Reals.constant(constant)));
            }
        }
        switch (e) {
            case Expr.IntLit i -> {
                return new Nodes.ConstL(i.value());
            }
            case Expr.RealLit r -> {
                return new Nodes.ConstL(Reals.bits(Reals.constant((float) r.value())));
            }
            case Expr.CharLit c -> {
                return new Nodes.ConstL(c.value());
            }
            case Expr.StringLit s -> {
                return new Nodes.ConstO(s.value());
            }
            case Expr.BoolLit b -> {
                return new Nodes.ConstL(b.value() ? 1 : 0);
            }
            case Expr.NilLit n -> {
                return new Nodes.ConstO(CluNull.NIL);
            }
            case Expr.Ident id -> {
                Symbol symbol = analysis.symbol(id.name());
                if (symbol instanceof Symbol.Constant k) {
                    return equate(k);
                }
                Den den = analysis.denotation(e);
                return switch (den) {
                    case Den.Var v -> read(v.variable());
                    case Den.ParamValue p -> constant(bindings.get(p.param()));
                    case Den.Routine r -> new Nodes.ConstO(resolve(r.ref()));
                    case null, default -> throw new IllegalStateException("not a value: " + id.name().text());
                };
            }
            case Expr.BracketRef r -> {
                if (analysis.denotation(e) instanceof Den.Routine routine) {
                    return new Nodes.ConstO(resolve(routine.ref()));
                }
                return call(analysis.operation(r), List.of(analysis.object(r), r.arguments().get(0)));
            }
            case Expr.Op op -> {
                return new Nodes.ConstO(resolve(((Den.Routine) analysis.denotation(e)).ref()));
            }
            case Expr.Force f -> {
                return new Nodes.ConstO(resolve(((Den.Routine) analysis.denotation(e)).ref()));
            }
            case Expr.Invoke i -> {
                Den den = analysis.denotation(i.target());
                if (den instanceof Den.Routine routine) {
                    return call(routine.ref(), i.arguments());
                }
                Type.ApplyType type = (Type.ApplyType) typeOf(i.target());
                return new Nodes.CallIndirect(expr(i.target()), arguments(i.arguments(), type.args()));
            }
            case Expr.RecordCons r -> {
                return recordConstructor(r);
            }
            case Expr.ArrayCons a -> {
                return arrayConstructor(a);
            }
            case Expr.Get g -> {
                return call(analysis.operation(g), List.of(g.object()));
            }
            case Expr.Fetch f -> {
                return call(analysis.operation(f), List.of(f.object(), f.index()));
            }
            case Expr.Up u -> {
                return expr(u.operand());
            }
            case Expr.Down d -> {
                return expr(d.operand());
            }
            case Expr.Not n -> {
                return call(analysis.operation(n), List.of(n.operand()));
            }
            case Expr.Minus m -> {
                return call(analysis.operation(m), List.of(m.operand()));
            }
            case Expr.Binary b -> {
                switch (b.op()) {
                    case CAND -> {
                        return new Nodes.Cand(expr(b.left()), expr(b.right()));
                    }
                    case COR -> {
                        return new Nodes.Cor(expr(b.left()), expr(b.right()));
                    }
                    default -> {
                        E node = call(analysis.operation(b), List.of(b.left(), b.right()));
                        return b.negated() ? new Nodes.NotL(node) : node;
                    }
                }
            }
            case Expr.TypeExpr t -> throw new IllegalStateException("a type is not a value");
            case Expr.Bad b -> throw new IllegalStateException("the program has syntax errors");
        }
    }

    /** The value of an equated name: its expression, translated in place. */
    private E equate(Symbol.Constant k) {
        Equate node = k.node();
        if (node.value() == null || equateDepth > 64) {
            throw new IllegalStateException("equate " + k.name() + " has no value");
        }
        SourceText saved = equateSource;
        equateSource = k.source();
        equateDepth++;
        try {
            Float constant = realConstant(node.value(), true, 0);
            if (constant != null && analysis.denotation(node.value()) instanceof Den.Value v
                    && isReal(v.type())) {
                return new Nodes.ConstL(Reals.bits(Reals.constant(constant)));
            }
            return expr(node.value());
        } finally {
            equateDepth--;
            equateSource = saved;
        }
    }

    private E recordConstructor(Expr.RecordCons r) {
        // One value per (selector, expression) pair, in source order: in a, b: e the
        // expression e is evaluated once for each selector (Reference Manual 10.6.3).
        OpRef sugar = analysis.operation(r);
        Type.SelectorType type = sugar != null ? (Type.SelectorType) conc(sugar.type().args().get(0))
                : (Type.SelectorType) conc(analysis.type(r.type()));
        List<String> names = new ArrayList<>();
        List<E> values = new ArrayList<>();
        for (Expr.Field f : r.fields()) {
            for (Name n : f.names()) {
                names.add(n.text());
                values.add(coerce(f.value(), type.field(n.text())));
            }
        }
        int[] source = new int[type.fields().size()];
        for (int k = 0; k < source.length; k++) {
            source[k] = names.indexOf(type.fields().get(k).name());
        }
        E record = new Nodes.MakeRecord(values.toArray(new E[0]), source);
        if (sugar == null) {
            return record;
        }
        // T${...} after # extend: T$create(struct)
        CluRoutine callee = resolve(sugar);
        E[] args = { record };
        return callee instanceof UserRoutine user ? new Nodes.CallUser(user, args) : ((Builtin) callee).node(args);
    }

    private E arrayConstructor(Expr.ArrayCons a) {
        OpRef sugar = analysis.operation(a);
        if (sugar != null) {
            // T$[...] after # extend: T$new(), T$create(low), T$cons(seq) or T$cons2(low, seq)
            List<E> args = new ArrayList<>();
            if (a.low() != null) {
                args.add(expr(a.low()));
            }
            if (!a.elements().isEmpty()) {
                boolean prim = in.isPrim(typeOf(a.elements().get(0)));
                E[] elements = new E[a.elements().size()];
                for (int i = 0; i < elements.length; i++) {
                    elements[i] = expr(a.elements().get(i));
                }
                args.add(new Nodes.MakeSeq(prim, elements));
            }
            CluRoutine callee = resolve(sugar);
            E[] array = args.toArray(new E[0]);
            return callee instanceof UserRoutine user ? new Nodes.CallUser(user, array)
                    : ((Builtin) callee).node(array);
        }
        Type.ClusterType type = (Type.ClusterType) conc(analysis.type(a.type()));
        Type element = (Type) type.args().get(0);
        boolean prim = in.isPrim(element);
        E[] elements = new E[a.elements().size()];
        for (int i = 0; i < elements.length; i++) {
            elements[i] = coerce(a.elements().get(i), element);
        }
        if (type.cluster().name().equals("array_")) {
            return new Nodes.MakeArray(prim, a.low() == null ? null : expr(a.low()), elements, in.builtins());
        }
        return new Nodes.MakeSeq(prim, elements);
    }
}
