package org.clu.ir;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

import org.clu.ast.Definition;
import org.clu.ast.Expr;
import org.clu.ast.Name;
import org.clu.ast.Stmt;
import org.clu.rt.CluNull;
import org.clu.rt.CluSignal;
import org.clu.rt.Ints;
import org.clu.rt.Reals;
import org.clu.sema.Analysis;
import org.clu.sema.Den;
import org.clu.sema.OpRef;
import org.clu.sema.Symbol;
import org.clu.sema.Type;
import org.clu.sema.TypeArg;
import org.clu.source.SourceText;
import org.clu.source.Span;

/**
 * Translates the syntax tree of one routine instance into the intermediate representation.
 *
 * <p>All type parameters have actual values, so every type is known and every operation is bound
 * to a routine instance written in CLU or to an operation implemented in Java.
 */
public final class Lower {

    private final ProgramIndex index;
    /** The operations of the library that are invocations of the runtime. */
    private final RuntimeCalls runtime;
    private final Ir.Instance instance;
    private final Symbol.Routine routine;
    private final Analysis analysis;
    private final Map<Symbol.Param, TypeArg> bindings;
    /** The representation type of the enclosing cluster instance, or {@code null}. */
    private final Type rep;
    private final Type.ApplyType signature;
    private final SourceText source;
    private final Map<Symbol.Variable, Ir.Var> variables = new IdentityHashMap<>();
    /** Guards against equates that refer to themselves. */
    private int equateDepth;
    /**
     * The include file of the equate whose value is being translated, or {@code null} while
     * translating text of the analyzed file. Spans of literals refer to this text.
     */
    private SourceText equateSource;
    /** The number of for statements over iterators written in CLU translated so far. */
    private int sites;
    /** Where the own variables this code can see live: those of the routine and of its cluster. */
    private final Map<Symbol.Variable, Ir.Own> owns = new IdentityHashMap<>();

    private Lower(ProgramIndex index, Ir.Instance instance) {
        this.index = index;
        this.runtime = new RuntimeCalls(index);
        this.instance = instance;
        this.routine = instance.routine();
        this.analysis = index.analysis(routine);
        Map<Symbol.Param, TypeArg> b = new java.util.HashMap<>();
        Type r = null;
        if (routine.owner() != null) {
            b.putAll(ProgramIndex.bindings(routine.owner().params(), instance.clusterArgs()));
            r = Type.substitute(routine.owner().rep(), b, null);
        }
        b.putAll(ProgramIndex.bindings(routine.params(), instance.routineArgs()));
        this.bindings = b;
        this.rep = r;
        this.signature = (Type.ApplyType) Type.substitute(routine.signature(), bindings, rep);
        this.source = routine.unit() != null ? routine.unit() : analysis.parse().source();
        Symbol.Cluster c = routine.owner();
        if (c != null) {
            ownFields(c.node().owns(), index.analysis(c), new Ir.Holder(c, instance.clusterArgs(), null));
        }
        ownFields(routine.node().owns(), analysis, new Ir.Holder(null, List.of(), instance));
    }

    /** The text that the code of {@link Ir.Generic} operations is attributed to. */
    static final SourceText GENERATED = new SourceText("library", "\n");

    /** A translator for the code of a {@link Ir.Generic} operation, which belongs to no routine. */
    private Lower(ProgramIndex index) {
        this.index = index;
        this.runtime = new RuntimeCalls(index);
        this.instance = null;
        this.routine = null;
        this.analysis = null;
        this.bindings = Map.of();
        this.rep = null;
        this.signature = null;
        this.source = GENERATED;
    }

    /** The code of a {@link Ir.Generic} operation for its type. */
    public static Ir.Function generic(ProgramIndex index, Ir.Generic g) {
        Lower lower = new Lower(index);
        return new Generics(lower, index, g, new Ir.Origin(GENERATED, new Span(0, 0))).function();
    }

    /** An invocation of an operation with arguments already translated; see {@link Generics}. */
    Ir.Expr invoke(OpRef ref, List<Ir.Expr> args) {
        return callWith(ref, args);
    }

    /** A translator for the initialization of the own variables of a cluster instance. */
    private Lower(ProgramIndex index, Symbol.Cluster cluster, List<TypeArg> clusterArgs) {
        this.index = index;
        this.runtime = new RuntimeCalls(index);
        this.instance = null;
        this.routine = null;
        this.analysis = index.analysis(cluster);
        this.bindings = ProgramIndex.bindings(cluster.params(), clusterArgs);
        this.rep = Type.substitute(cluster.rep(), bindings, null);
        this.signature = null;
        this.source = cluster.unit() != null ? cluster.unit() : analysis.parse().source();
        ownFields(cluster.node().owns(), analysis, new Ir.Holder(cluster, clusterArgs, null));
    }

    /** Assigns a field of {@code holder} to each own variable declared in {@code list}. */
    private void ownFields(List<Definition.Own> list, Analysis a, Ir.Holder holder) {
        int n = 0;
        for (Definition.Own o : list) {
            for (Stmt.Decl d : o.decls()) {
                for (Name name : d.names()) {
                    Symbol.Variable v = (Symbol.Variable) a.symbol(name);
                    owns.put(v, new Ir.Own(holder, v.name() + "$" + n++));
                }
            }
        }
    }

    /**
     * The own variables of a home and the code that initializes them, which runs once, when a
     * routine of the home is first invoked.
     */
    public record Owns(Ir.Holder holder, List<Ir.Var> vars, Ir.Function init) {
    }

    /** Translates the declarations of the own variables of a home. */
    public static Owns owns(ProgramIndex index, Ir.Holder holder) {
        Lower lower = holder.routine() != null ? new Lower(index, holder.routine())
                : new Lower(index, holder.cluster(), holder.clusterArgs());
        return lower.ownInit(holder);
    }

    private Owns ownInit(Ir.Holder holder) {
        List<Definition.Own> list = holder.routine() != null ? routine.node().owns() : holder.cluster().node().owns();
        List<Ir.Var> vars = new ArrayList<>();
        List<Ir.Stmt> init = new ArrayList<>();
        Span span = null;
        for (Definition.Own o : list) {
            span = span == null ? o.span() : span;
            List<Symbol.Variable> declared = declared(o.decls());
            for (Symbol.Variable v : declared) {
                vars.add(var(v));
            }
            if (o.value() != null) {
                init.add(assign(declared, List.of(o.value()), o.span()));
            }
        }
        String name = (holder.routine() != null ? name(holder.routine())
                : new Type.ClusterType(holder.cluster(), holder.clusterArgs()).toString()) + " (own variables)";
        Ir.Stmt body = new Ir.Block(init, origin(span));
        return new Owns(holder, vars, new Ir.Function(holder.routine(), name, List.of(), List.of(), List.of(), body,
                source, false));
    }

    /**
     * The home whose initialization a routine instance runs when it is first invoked: that of
     * its own variables, which first initializes those of its cluster, or that of its cluster;
     * {@code null} if there are no own variables.
     */
    public static Ir.Holder entryHolder(ProgramIndex index, Ir.Instance instance) {
        Symbol.Routine r = instance.routine();
        if (hasVariables(r.node().owns())) {
            return new Ir.Holder(null, List.of(), instance);
        }
        if (r.owner() != null && hasVariables(r.owner().node().owns())) {
            return new Ir.Holder(r.owner(), instance.clusterArgs(), null);
        }
        return null;
    }

    /** The home of the own variables of the cluster of a routine holder, or {@code null}. */
    public static Ir.Holder clusterHolder(Ir.Holder holder) {
        Ir.Instance inst = holder.routine();
        if (inst == null || inst.routine().owner() == null || !hasVariables(inst.routine().owner().node().owns())) {
            return null;
        }
        return new Ir.Holder(inst.routine().owner(), inst.clusterArgs(), null);
    }

    private static boolean hasVariables(List<Definition.Own> list) {
        for (Definition.Own o : list) {
            for (Stmt.Decl d : o.decls()) {
                if (!d.names().isEmpty()) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Translates a routine instance. */
    public static Ir.Function function(ProgramIndex index, Ir.Instance instance) {
        return new Lower(index, instance).function();
    }

    /** The type of a routine instance: its heading with the actual parameters and with {@code cvt} replaced. */
    public static Type.ApplyType signature(Ir.Instance instance) {
        Symbol.Routine r = instance.routine();
        Map<Symbol.Param, TypeArg> b = new java.util.HashMap<>();
        Type rep = null;
        if (r.owner() != null) {
            b.putAll(ProgramIndex.bindings(r.owner().params(), instance.clusterArgs()));
            rep = Type.substitute(r.owner().rep(), b, null);
        }
        b.putAll(ProgramIndex.bindings(r.params(), instance.routineArgs()));
        return (Type.ApplyType) Type.substitute(r.signature(), b, rep);
    }

    /** A readable name of a routine instance, such as {@code stack[int]$push}. */
    public static String name(Ir.Instance instance) {
        StringBuilder b = new StringBuilder();
        Symbol.Routine r = instance.routine();
        if (r.owner() != null) {
            b.append(new Type.ClusterType(r.owner(), instance.clusterArgs())).append('$');
        }
        b.append(r.name());
        if (!instance.routineArgs().isEmpty()) {
            b.append('[').append(Type.join(instance.routineArgs())).append(']');
        }
        return b.toString();
    }

    private Ir.Function function() {
        Definition.Routine node = routine.node();
        List<Ir.Var> params = new ArrayList<>();
        for (Stmt.Decl d : node.arguments()) {
            for (Name n : d.names()) {
                params.add(var((Symbol.Variable) analysis.symbol(n)));
            }
        }
        List<Ir.Kind> results = routine.isIter() ? List.of() : kinds(signature.results());
        List<Ir.Kind> yields = routine.isIter() ? kinds(signature.results()) : List.of();
        Ir.Stmt body = block(node.body(), node.span());
        return new Ir.Function(instance, name(instance), params, results, yields, body, source, routine.isIter());
    }

    // ---------------------------------------------------------------- types and variables

    private Type conc(Type t) {
        return Type.substitute(t, bindings, rep);
    }

    private Ir.Kind kind(Type t) {
        return index.kind(conc(t));
    }

    private List<Ir.Kind> kinds(List<Type> types) {
        List<Ir.Kind> list = new ArrayList<>();
        for (Type t : types) {
            list.add(kind(t));
        }
        return list;
    }

    private Ir.Var var(Symbol.Variable v) {
        Ir.Var var = variables.get(v);
        if (var == null) {
            Ir.Own own = null;
            if (v.storage() == Symbol.Variable.Storage.OWN) {
                own = owns.get(v);
                if (own == null) {
                    throw new IllegalStateException("own variable " + v.name() + " has no home");
                }
            }
            Type t = conc(v.type());
            var = new Ir.Var(v.name(), t, index.kind(t), own);
            variables.put(v, var);
        }
        return var;
    }

    private Ir.Var var(Name declaredOrUsed) {
        return var((Symbol.Variable) analysis.symbol(declaredOrUsed));
    }

    private Ir.Origin origin(Span span) {
        return new Ir.Origin(source, span);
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
    private Ir.Expr coerce(Expr e, Type formal) {
        Ir.Expr value = expr(e);
        if (conc(formal) == Type.ANY) {
            return toAny(value, typeOf(e));
        }
        return value;
    }

    /** A value of type {@code actual} converted to type {@code any}, which remembers the type. */
    private static Ir.Expr toAny(Ir.Expr value, Type actual) {
        if (actual == Type.ANY) {
            return value;
        }
        return new Ir.CallStatic("Anys", "make", List.of(new Ir.Const(TypeKeys.of(actual), Ir.Kind.REF), value),
                List.of(Ir.Pass.VALUE, Ir.Pass.BOXED), List.of(Ir.Kind.REF), Ir.Pass.VALUE);
    }

    /** {@code force[target](value)}: the value of an {@code any} object converted from type {@code target}. */
    private Ir.Expr force(Ir.Expr value, Type target) {
        if (target == Type.ANY) {
            return value;
        }
        return new Ir.CallStatic("Anys", "force", List.of(value, new Ir.Const(TypeKeys.of(target), Ir.Kind.REF)),
                List.of(Ir.Pass.VALUE, Ir.Pass.VALUE), List.of(index.kind(target)), Ir.Pass.BOXED);
    }

    /**
     * Variables that take values of the types {@code values}. A variable of type {@code any}
     * that takes a value of another type is replaced by a temporary variable of that type, and
     * an assignment that converts the value is added to {@code conversions}.
     */
    private List<Ir.Var> anyTargets(List<Ir.Var> vars, List<Type> values, List<Ir.Stmt> conversions,
            Ir.Origin origin) {
        List<Ir.Var> targets = new ArrayList<>();
        for (int i = 0; i < vars.size(); i++) {
            Ir.Var v = vars.get(i);
            Type t = conc(values.get(i));
            if (v.type() == Type.ANY && t != Type.ANY) {
                Ir.Var temp = new Ir.Var(v.name() + "$value", t, index.kind(t));
                targets.add(temp);
                conversions.add(new Ir.Assign(v, toAny(new Ir.Local(temp), t), origin));
            } else {
                targets.add(v);
            }
        }
        return targets;
    }

    // ---------------------------------------------------------------- statements

    private Ir.Stmt block(List<Stmt> statements, Span span) {
        if (statements.size() == 1) {
            return statement(statements.get(0));
        }
        List<Ir.Stmt> list = new ArrayList<>();
        for (Stmt s : statements) {
            list.add(statement(s));
        }
        return new Ir.Block(list, origin(span));
    }

    private Ir.Stmt body(Stmt.Body body, Span span) {
        return body == null ? new Ir.Block(List.of(), origin(span)) : block(body.statements(), body.span());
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

    private Ir.Stmt assign(List<Symbol.Variable> vars, List<Expr> values, Span span) {
        if (vars.size() == 1) {
            Symbol.Variable v = vars.get(0);
            return new Ir.Assign(var(v), coerce(values.get(0), v.type()), origin(span));
        }
        if (values.size() == 1) {
            // a, b := invocation
            List<Type> results = ((Den.Multi) analysis.denotation(values.get(0))).types();
            List<Ir.Var> vs = new ArrayList<>();
            for (Symbol.Variable v : vars) {
                vs.add(var(v));
            }
            Ir.Origin origin = origin(span);
            List<Ir.Stmt> statements = new ArrayList<>();
            List<Ir.Var> targets = anyTargets(vs, results, statements, origin);
            statements.add(0, new Ir.MultiAssign(targets, expr(values.get(0)), origin));
            return statements.size() == 1 ? statements.get(0) : new Ir.Block(statements, origin);
        }
        // a, b := x, y: all values are computed before any variable changes
        List<Ir.Stmt> list = new ArrayList<>();
        List<Ir.Var> temps = new ArrayList<>();
        for (int i = 0; i < vars.size(); i++) {
            Ir.Var target = var(vars.get(i));
            Ir.Var temp = new Ir.Var(target.name() + "$" + i, target.type(), target.kind());
            temps.add(temp);
            list.add(new Ir.Assign(temp, coerce(values.get(i), vars.get(i).type()), origin(span)));
        }
        for (int i = 0; i < vars.size(); i++) {
            list.add(new Ir.Assign(var(vars.get(i)), new Ir.Local(temps.get(i)), origin(span)));
        }
        return new Ir.Block(list, origin(span));
    }

    private Ir.Stmt statement(Stmt s) {
        switch (s) {
            case Stmt.DeclStmt d -> {
                List<Ir.Var> vars = new ArrayList<>();
                for (Symbol.Variable v : declared(List.of(d.decl()))) {
                    vars.add(var(v));
                }
                return new Ir.Declare(vars, origin(s.span()));
            }
            case Stmt.DeclInit d -> {
                return assign(declared(d.decls()), List.of(d.value()), d.span());
            }
            case Stmt.Assign a -> {
                List<Symbol.Variable> vars = new ArrayList<>();
                for (Name n : a.targets()) {
                    vars.add((Symbol.Variable) analysis.symbol(n));
                }
                return assign(vars, a.values(), a.span());
            }
            case Stmt.SugarAssign a -> {
                OpRef op = analysis.operation(a);
                List<Expr> args = switch (a.target()) {
                    case Expr.Get g -> List.of(g.object(), a.value());
                    case Expr.Fetch f -> List.of(f.object(), f.index(), a.value());
                    case Expr.BracketRef r -> List.of(analysis.object(r), r.arguments().get(0), a.value());
                    default -> throw new IllegalStateException("bad assignment target");
                };
                return new Ir.Eval(call(op, args), origin(a.span()));
            }
            case Stmt.InvokeStmt i -> {
                return new Ir.Eval(expr(i.invocation()), origin(i.span()));
            }
            case Stmt.If i -> {
                List<Ir.Expr> tests = new ArrayList<>();
                List<Ir.Stmt> bodies = new ArrayList<>();
                for (Stmt.IfArm arm : i.arms()) {
                    tests.add(expr(arm.test()));
                    bodies.add(body(arm.body(), arm.span()));
                }
                Ir.Stmt otherwise = i.otherwise() == null ? null : body(i.otherwise(), i.span());
                return new Ir.If(tests, bodies, otherwise, origin(i.span()));
            }
            case Stmt.While w -> {
                return new Ir.While(expr(w.test()), body(w.body(), w.span()), origin(w.span()));
            }
            case Stmt.For f -> {
                return forStatement(f);
            }
            case Stmt.Return r -> {
                List<Ir.Expr> values = new ArrayList<>();
                List<Type> results = routine.signature().results();
                for (int i = 0; i < r.values().size(); i++) {
                    values.add(coerce(r.values().get(i), results.get(i)));
                }
                return new Ir.Return(values, origin(r.span()));
            }
            case Stmt.Break b -> {
                return new Ir.Break(origin(b.span()));
            }
            case Stmt.Continue c -> {
                return new Ir.Continue(origin(c.span()));
            }
            case Stmt.Begin b -> {
                return body(b.body(), b.span());
            }
            case Stmt.TagCase t -> {
                return tagCase(t);
            }
            case Stmt.Yield y -> {
                List<Type> types = signature.results();
                List<Ir.Expr> values = new ArrayList<>();
                for (int i = 0; i < y.values().size(); i++) {
                    values.add(coerce(y.values().get(i), types.get(i)));
                }
                return new Ir.Yield(values, origin(y.span()));
            }
            case Stmt.Signal g -> {
                Type.Signal declared = signature.signal(g.name().text());
                List<Ir.Expr> values = new ArrayList<>();
                for (int i = 0; i < g.arguments().size(); i++) {
                    values.add(declared != null && i < declared.types().size()
                            ? coerce(g.arguments().get(i), declared.types().get(i)) : expr(g.arguments().get(i)));
                }
                return new Ir.Signal(g.name().text(), values, origin(g.span()));
            }
            case Stmt.Exit x -> {
                List<Ir.Expr> values = new ArrayList<>();
                for (Expr a : x.arguments()) {
                    values.add(expr(a));
                }
                return new Ir.Exit(x.name().text(), values, origin(x.span()));
            }
            case Stmt.Except x -> {
                return except(x);
            }
            case Stmt.Resignal r -> {
                return new Ir.Resignal(statement(r.statement()), r.names().stream().map(Name::text).toList(),
                        origin(r.span()));
            }
            case Stmt.Bad b -> throw new IllegalStateException("the program has syntax errors");
        }
    }

    private Ir.Stmt except(Stmt.Except x) {
        Ir.Stmt body = statement(x.statement());
        List<Ir.Handler> handlers = new ArrayList<>();
        for (Stmt.Handler h : x.handlers()) {
            List<Ir.Var> vars = new ArrayList<>();
            // the checker requires the types of the values: a variable of type any takes an any
            for (Symbol.Variable v : declared(h.decls())) {
                vars.add(var(v));
            }
            handlers.add(new Ir.Handler(h.names().stream().map(Name::text).toList(), h.anyArguments(), vars,
                    body(h.body(), h.span())));
        }
        Ir.Var othersVar = null;
        Ir.Stmt others = null;
        if (x.others() != null) {
            if (x.others().variable() != null) {
                othersVar = var(x.others().variable().names().get(0));
            }
            others = body(x.others().body(), x.others().span());
        }
        return new Ir.Except(body, handlers, othersVar, others, origin(x.span()));
    }

    private Ir.Stmt tagCase(Stmt.TagCase t) {
        Type.SelectorType type = (Type.SelectorType) typeOf(t.subject());
        int n = type.fields().size();
        List<Integer> armOfTag = new ArrayList<>(java.util.Collections.nCopies(n, -1));
        List<Ir.TagArm> arms = new ArrayList<>();
        for (Stmt.TagArm arm : t.arms()) {
            Ir.Var variable = null;
            if (arm.variable() != null) {
                variable = var(arm.variable().names().get(0));
            }
            for (Name tag : arm.tags()) {
                for (int i = 0; i < n; i++) {
                    if (type.fields().get(i).name().equals(tag.text())) {
                        // the checker requires the type of the field
                        armOfTag.set(i, arms.size());
                    }
                }
            }
            arms.add(new Ir.TagArm(variable, body(arm.body(), arm.span())));
        }
        Ir.Stmt others = t.others() == null ? null : body(t.others(), t.span());
        return new Ir.TagCase(expr(t.subject()), armOfTag, arms, others, origin(t.span()));
    }

    private Ir.Stmt forStatement(Stmt.For f) {
        List<Symbol.Variable> symbols = new ArrayList<>();
        if (!f.decls().isEmpty()) {
            symbols.addAll(declared(f.decls()));
        } else {
            for (Name n : f.targets()) {
                symbols.add((Symbol.Variable) analysis.symbol(n));
            }
        }
        List<Ir.Var> vars = new ArrayList<>();
        for (Symbol.Variable v : symbols) {
            vars.add(var(v));
        }
        boolean declared = !f.decls().isEmpty();
        Expr.Invoke invoke = (Expr.Invoke) f.call();
        if (analysis.denotation(invoke.target()) instanceof Den.Routine routineDen) {
            OpRef ref = routineDen.ref();
            List<Ir.Expr> args = arguments(invoke.arguments(), ref.type().args());
            return forCall(ref, vars, declared, args, body(f.body(), f.span()), origin(f.span()));
        }
        // an iterator value
        Type.ApplyType type = (Type.ApplyType) typeOf(invoke.target());
        Ir.Origin origin = origin(f.span());
        List<Ir.Stmt> conversions = new ArrayList<>();
        vars = anyTargets(vars, type.results(), conversions, origin);
        Ir.Expr target = expr(invoke.target());
        List<Ir.Expr> args = arguments(invoke.arguments(), type.args());
        return new Ir.ForIter(vars, declared, null, target, type, args,
                converted(conversions, body(f.body(), f.span()), origin), sites++, origin);
    }

    /** A loop body that first converts the values of loop variables of type {@code any}. */
    private static Ir.Stmt converted(List<Ir.Stmt> conversions, Ir.Stmt body, Ir.Origin origin) {
        if (conversions.isEmpty()) {
            return body;
        }
        List<Ir.Stmt> statements = new ArrayList<>(conversions);
        statements.add(body);
        return new Ir.Block(statements, origin);
    }

    /** {@code for vars in ref(args) do body end} over a known iterator. */
    private Ir.Stmt forCall(OpRef ref, List<Ir.Var> vars, boolean declared, List<Ir.Expr> args, Ir.Stmt body,
            Ir.Origin origin) {
        Type owner = ref.owner() == null ? null : conc(ref.owner());
        Type.ApplyType type = (Type.ApplyType) conc(ref.type());
        List<Ir.Stmt> conversions = new ArrayList<>();
        vars = anyTargets(vars, type.results(), conversions, origin);
        body = converted(conversions, body, origin);
        if (vars.size() == 1 && owner instanceof Type.ClusterType ct && ct.cluster().isLibrary()) {
            String cluster = ct.cluster().name();
            String name = ref.name();
            Ir.Var v = vars.get(0);
            if (cluster.equals("int_") && (name.equals("from_to") || name.equals("from_to_by"))) {
                Ir.Expr by = name.equals("from_to_by") ? args.get(2) : null;
                return new Ir.ForRange(v, args.get(0), args.get(1), by, body, origin);
            }
            if ((cluster.equals("array_") || cluster.equals("sequence_"))
                    && (name.equals("elements") || name.equals("indexes"))) {
                boolean prim = ProgramIndex.primStorage((Type) ct.args().get(0));
                return new Ir.ForElements(v, args.get(0), cluster.equals("array_"), name.equals("indexes"), prim,
                        body, origin);
            }
            if (cluster.equals("string_") && name.equals("chars")) {
                return new Ir.ForChars(v, args.get(0), body, origin);
            }
        }
        if (vars.size() == 1) {
            // the other iterators of the library yield the elements of a sequence the runtime makes
            Ir.Expr elements = runtime.iteration(owner instanceof Type.ClusterType ct ? ct : null, ref, args);
            if (elements != null) {
                return new Ir.ForElements(vars.get(0), elements, false, false, false, body, origin);
            }
        }
        Ir.Instance iterator = userRoutine(ref);
        if (iterator != null) {
            return new Ir.ForIter(vars, declared, iterator, null, type, args, body, sites++, origin);
        }
        throw new Unsupported("for statements over this iterator");
    }

    /**
     * The routine instance a reference denotes if it is written in CLU, or {@code null} if it is
     * implemented in Java.
     */
    private Ir.Instance userRoutine(OpRef ref) {
        Type owner = ref.owner() == null ? null : conc(ref.owner());
        List<TypeArg> typeArgs = new ArrayList<>();
        for (TypeArg a : ref.typeArgs()) {
            typeArgs.add(Type.substituteArg(a, bindings, rep));
        }
        if (owner instanceof Type.ClusterType ct) {
            Symbol.Routine r = ref.routine() != null ? ref.routine() : ct.cluster().routine(ref.name());
            return r == null || index.isJava(r) ? null : new Ir.Instance(r, ct.args(), typeArgs);
        }
        if (owner == null && ref.routine() != null && !index.isJava(ref.routine())) {
            return new Ir.Instance(ref.routine(), List.of(), typeArgs);
        }
        return null;
    }

    // ---------------------------------------------------------------- routine values

    /**
     * A routine as a value. Its method invokes the routine with its own arguments and passes on
     * its results, the values it yields and its exceptions.
     */
    private Ir.Expr routineValue(OpRef ref, Span span) {
        if (ref.owner() == null && ref.routine() == null && !ref.name().equals("force")) {
            throw new IllegalStateException("unbound routine " + ref.name());
        }
        Type.ApplyType type = (Type.ApplyType) conc(ref.type());
        Object target = userRoutine(ref);
        if (target == null) {
            List<TypeArg> typeArgs = new ArrayList<>();
            for (TypeArg a : ref.typeArgs()) {
                typeArgs.add(Type.substituteArg(a, bindings, rep));
            }
            target = new Ir.BuiltinRef(ref.owner() == null ? null : conc(ref.owner()), ref.name(), typeArgs);
        }
        Ir.Origin origin = origin(span);
        List<Ir.Var> params = new ArrayList<>();
        List<Ir.Expr> args = new ArrayList<>();
        for (int i = 0; i < type.args().size(); i++) {
            Type t = type.args().get(i);
            Ir.Var p = new Ir.Var("arg" + (i + 1), t, index.kind(t));
            params.add(p);
            args.add(new Ir.Local(p));
        }
        List<Ir.Kind> results = kinds(type.results());
        Ir.Stmt body;
        if (type.isIter()) {
            List<Ir.Var> vars = new ArrayList<>();
            List<Ir.Expr> values = new ArrayList<>();
            for (int i = 0; i < type.results().size(); i++) {
                Type t = type.results().get(i);
                Ir.Var v = new Ir.Var("value" + (i + 1), t, index.kind(t));
                vars.add(v);
                values.add(new Ir.Local(v));
            }
            body = forCall(ref, vars, true, args, new Ir.Yield(values, origin), origin);
        } else {
            Ir.Expr call = callWith(ref, args);
            if (results.isEmpty()) {
                body = new Ir.Eval(call, origin);
            } else if (results.size() == 1) {
                body = new Ir.Return(List.of(call), origin);
            } else {
                List<Ir.Var> temps = new ArrayList<>();
                List<Ir.Expr> values = new ArrayList<>();
                for (int i = 0; i < type.results().size(); i++) {
                    Type t = type.results().get(i);
                    Ir.Var v = new Ir.Var("result" + (i + 1), t, index.kind(t));
                    temps.add(v);
                    values.add(new Ir.Local(v));
                }
                body = new Ir.Block(List.of(new Ir.MultiAssign(temps, call, origin), new Ir.Return(values, origin)),
                        origin);
            }
        }
        List<String> signals = new ArrayList<>();
        for (Type.Signal g : type.signals()) {
            if (!g.name().equals("failure")) {
                signals.add(g.name());
            }
        }
        if (!signals.isEmpty()) {
            body = new Ir.Resignal(body, signals, origin);
        }
        Ir.Function wrapper = new Ir.Function(null, "value of " + target, params,
                type.isIter() ? List.of() : results, type.isIter() ? results : List.of(), body, source, type.isIter());
        return new Ir.RoutineValue(target, wrapper);
    }

    /** An invocation of a procedure value. */
    private Ir.Expr callValue(Expr.Invoke i) {
        Type.ApplyType type = (Type.ApplyType) typeOf(i.target());
        if (type.isIter()) {
            throw new Unsupported("iterator invocation outside a for statement");
        }
        Ir.Expr target = expr(i.target());
        List<Ir.Expr> args = arguments(i.arguments(), type.args());
        return new Ir.CallValue(target, type, args, kinds(type.args()), kinds(type.results()));
    }

    // ---------------------------------------------------------------- expressions

    private List<Ir.Expr> arguments(List<Expr> exprs, List<Type> formals) {
        List<Ir.Expr> args = new ArrayList<>();
        for (int i = 0; i < exprs.size(); i++) {
            args.add(coerce(exprs.get(i), formals.get(i)));
        }
        return args;
    }

    /** An invocation of a known routine. */
    private Ir.Expr call(OpRef ref, List<Expr> argExprs) {
        if (((Type.ApplyType) conc(ref.type())).isIter()) {
            throw new Unsupported("iterator invocation outside a for statement");
        }
        return callWith(ref, arguments(argExprs, ref.type().args()));
    }

    /** An invocation of a known routine with arguments already translated. */
    private Ir.Expr callWith(OpRef ref, List<Ir.Expr> args) {
        Type owner = ref.owner() == null ? null : conc(ref.owner());
        List<TypeArg> typeArgs = new ArrayList<>();
        for (TypeArg a : ref.typeArgs()) {
            typeArgs.add(Type.substituteArg(a, bindings, rep));
        }
        Type.ApplyType type = (Type.ApplyType) conc(ref.type());
        if (type.isIter()) {
            throw new Unsupported("iterator invocation outside a for statement");
        }
        List<Ir.Kind> results = kinds(type.results());
        switch (owner) {
            case Type.ClusterType ct -> {
                Symbol.Routine r = ref.routine() != null ? ref.routine() : ct.cluster().routine(ref.name());
                if (r == null) {
                    throw new IllegalStateException("no operation " + ct + "$" + ref.name());
                }
                if (index.isJava(r)) {
                    if (ct.cluster().isLibrary()) {
                        Ir.Expr generic = generic(ct, ref.name(), args, results);
                        if (generic != null) {
                            return generic;
                        }
                    }
                    if (ct.cluster().isLibrary() && results.size() <= 1) {
                        Ir.Expr agg = collectionOp(ct, ref.name(), args, results.isEmpty() ? null : results.get(0));
                        if (agg != null) {
                            return agg;
                        }
                        Ir.Expr prim = prim(ct.cluster().name() + "$" + ref.name(), args,
                                results.isEmpty() ? null : results.get(0));
                        if (prim != null) {
                            return prim;
                        }
                    }
                    if (ct.cluster().isLibrary()) {
                        Ir.Expr rt = runtime.lower(ct, ref.name(), args, results);
                        if (rt != null) {
                            return rt;
                        }
                        if (Generics.DATES.contains(ct.cluster().name() + "$" + ref.name())) {
                            return new Ir.CallGeneric(new Ir.Generic(ct, ref.name()), args, results);
                        }
                    }
                    throw noTranslation(ct, ref.name());
                }
                return new Ir.CallUser(new Ir.Instance(r, ct.args(), typeArgs), args, results);
            }
            case Type.SelectorType st -> {
                Ir.Expr agg = selectorOp(st, ref.name(), args, results.isEmpty() ? null : results.get(0));
                if (agg != null) {
                    return agg;
                }
                Ir.Expr rt = runtime.selector(st, ref.name(), args, results);
                if (rt != null) {
                    return rt;
                }
                if (GENERIC_SELECTOR_OPS.contains(ref.name())) {
                    return new Ir.CallGeneric(new Ir.Generic(st, ref.name()), args, results);
                }
                throw noTranslation(st, ref.name());
            }
            case Type.ApplyType at -> {
                Ir.Expr rt = runtime.apply(ref.name(), args, results);
                if (rt != null) {
                    return rt;
                }
                throw noTranslation(at, ref.name());
            }
            case null -> {
                if (ref.routine() == null && ref.name().equals("force")) {
                    return force(args.get(0), conc((Type) typeArgs.get(0)));
                }
                if (ref.routine() == null) {
                    throw new IllegalStateException("unbound routine " + ref.name());
                }
                if (index.isJava(ref.routine())) {
                    if (index.isLibrary(ref.routine()) && results.size() == 1) {
                        Ir.Expr prim = prim(ref.name(), args, results.get(0));
                        if (prim != null) {
                            return prim;
                        }
                    }
                    if (index.isLibrary(ref.routine())) {
                        Ir.Expr rt = runtime.lower(null, ref.name(), args, results);
                        if (rt != null) {
                            return rt;
                        }
                        if (Generics.DATES.contains(ref.name())) {
                            return new Ir.CallGeneric(new Ir.Generic(null, ref.name()), args, results);
                        }
                    }
                    throw noTranslation(null, ref.name());
                }
                return new Ir.CallUser(new Ir.Instance(ref.routine(), List.of(), typeArgs), args, results);
            }
            default -> throw new IllegalStateException("type " + owner + " has no operations");
        }
    }

    /** A library operation that the back end does not translate: an error in the back end. */
    private static IllegalStateException noTranslation(Type owner, String name) {
        return new IllegalStateException("the back end has no translation of "
                + (owner == null ? name : owner + "$" + name));
    }

    /** The operations of selector types that invoke operations of the types of their fields. */
    private static final java.util.Set<String> GENERIC_SELECTOR_OPS = java.util.Set.of("equal", "similar", "similar1",
            "copy", "print", "encode", "decode");

    /** The basic types, whose {@code print} writes the text of the value. */
    private static final java.util.Set<String> PRINTED = java.util.Set.of("null_", "bool_", "int_", "real_", "char_",
            "string_", "stream");

    /**
     * An operation of a library cluster that invokes operations of its type parameter, as a
     * {@link Ir.CallGeneric}, or the simpler form it has for some types, or {@code null}.
     */
    private Ir.Expr generic(Type.ClusterType ct, String name, List<Ir.Expr> args, List<Ir.Kind> results) {
        String c = ct.cluster().name();
        boolean isSeq = c.equals("sequence_");
        if (c.equals("array_") || isSeq) {
            Type element = (Type) ct.args().get(0);
            switch (name) {
                case "copy" -> {
                    if (identityCopy(element)) {
                        // the elements are their own copies
                        return isSeq ? args.get(0) : RuntimeCalls.call("ArrayOps", "copy1", results, args.get(0));
                    }
                }
                case "similar", "fill_copy", "print", "encode", "decode" -> {
                }
                case "similar1" -> {
                    if (isSeq) {
                        return null;
                    }
                }
                case "equal" -> {
                    if (!isSeq) {
                        return null;
                    }
                }
                default -> {
                    return null;
                }
            }
            return new Ir.CallGeneric(new Ir.Generic(ct, name), args, results);
        }
        if (name.equals("print") && PRINTED.contains(c)) {
            return new Ir.CallGeneric(new Ir.Generic(ct, name), args, results);
        }
        return null;
    }

    /** Whether {@code copy} of a type returns its argument. */
    private static boolean identityCopy(Type t) {
        return t instanceof Type.ClusterType ct && ct.cluster().isLibrary() && ct.cluster().isSpecification()
                && switch (ct.cluster().name()) {
                    case "int_", "bool_", "char_", "real_", "string_", "null_" -> true;
                    default -> false;
                };
    }

    /**
     * An operation of {@code array[t]} or {@code sequence[t]} as an {@link Ir.Agg}, or
     * {@code null} if the generator does not translate it inline.
     */
    private Ir.Expr collectionOp(Type.ClusterType ct, String name, List<Ir.Expr> args, Ir.Kind result) {
        boolean isArray = ct.cluster().name().equals("array_");
        if (!isArray && !ct.cluster().name().equals("sequence_")) {
            return null;
        }
        Type element = (Type) ct.args().get(0);
        boolean prim = ProgramIndex.primStorage(element);
        Ir.Kind ek = index.kind(element);
        Ir.AggOp op = isArray ? switch (name) {
            case "fetch" -> Ir.AggOp.A_FETCH;
            case "store" -> Ir.AggOp.A_STORE;
            case "size" -> Ir.AggOp.A_SIZE;
            case "low" -> Ir.AggOp.A_LOW;
            case "high" -> Ir.AggOp.A_HIGH;
            case "empty" -> Ir.AggOp.A_EMPTY;
            case "addh" -> Ir.AggOp.A_ADDH;
            case "addl" -> Ir.AggOp.A_ADDL;
            case "remh" -> Ir.AggOp.A_REMH;
            case "reml" -> Ir.AggOp.A_REML;
            case "top" -> Ir.AggOp.A_TOP;
            case "bottom" -> Ir.AggOp.A_BOTTOM;
            case "new" -> Ir.AggOp.A_NEW;
            case "create" -> Ir.AggOp.A_CREATE;
            default -> null;
        } : switch (name) {
            case "fetch" -> Ir.AggOp.S_FETCH;
            case "size" -> Ir.AggOp.S_SIZE;
            case "new" -> Ir.AggOp.S_NEW;
            default -> null;
        };
        if (op == null || op.arity() != args.size()) {
            return null;
        }
        return new Ir.Agg(op, 0, prim, ek, args, result);
    }

    /**
     * An operation of a record, struct, oneof or variant type as an {@link Ir.Agg}, or
     * {@code null} if the generator does not translate it inline.
     */
    private Ir.Expr selectorOp(Type.SelectorType st, String name, List<Ir.Expr> args, Ir.Kind result) {
        int underscore = name.indexOf('_');
        if (underscore < 0) {
            return null;
        }
        String prefix = name.substring(0, underscore + 1);
        String field = name.substring(underscore + 1);
        int position = -1;
        for (int i = 0; i < st.fields().size(); i++) {
            if (st.fields().get(i).name().equals(field)) {
                position = i;
            }
        }
        if (position < 0) {
            return null;
        }
        Ir.AggOp op = !st.isTagged() ? switch (prefix) {
            case "get_" -> Ir.AggOp.R_GET;
            case "set_" -> Ir.AggOp.R_SET;
            default -> null;
        } : switch (prefix) {
            case "make_" -> Ir.AggOp.O_MAKE;
            case "is_" -> Ir.AggOp.O_IS;
            case "value_" -> Ir.AggOp.O_VALUE;
            case "change_" -> Ir.AggOp.O_CHANGE;
            default -> null;
        };
        if (op == null || op.arity() != args.size()) {
            return null;
        }
        Ir.Kind ek = index.kind(st.fields().get(position).type());
        return new Ir.Agg(op, position, false, ek, args, result);
    }

    /** The operations of the basic types that have an {@link Ir.Op}, by {@code cluster$name} or {@code name}. */
    private static final Map<String, Ir.Op> PRIMS = new java.util.HashMap<>();

    /** The operations that return their argument: {@code copy} of the immutable basic types. */
    private static final java.util.Set<String> IDENTITIES = java.util.Set.of("int_$copy", "real_$copy", "bool_$copy",
            "char_$copy", "string_$copy");

    static {
        for (String c : List.of("int_", "real_")) {
            PRIMS.put(c + "$add", Ir.Op.ADD);
            PRIMS.put(c + "$sub", Ir.Op.SUB);
            PRIMS.put(c + "$mul", Ir.Op.MUL);
            PRIMS.put(c + "$div", Ir.Op.DIV);
            PRIMS.put(c + "$power", Ir.Op.POWER);
            PRIMS.put(c + "$minus", Ir.Op.NEG);
            PRIMS.put(c + "$abs", Ir.Op.ABS);
            PRIMS.put(c + "$min", Ir.Op.MIN);
            PRIMS.put(c + "$max", Ir.Op.MAX);
        }
        PRIMS.put("int_$mod", Ir.Op.MOD);
        for (String c : List.of("int_", "real_", "char_", "string_")) {
            PRIMS.put(c + "$lt", Ir.Op.LT);
            PRIMS.put(c + "$le", Ir.Op.LE);
            PRIMS.put(c + "$ge", Ir.Op.GE);
            PRIMS.put(c + "$gt", Ir.Op.GT);
        }
        for (String c : List.of("int_", "real_", "char_", "string_", "bool_")) {
            PRIMS.put(c + "$equal", Ir.Op.EQ);
            PRIMS.put(c + "$similar", Ir.Op.EQ);
        }
        PRIMS.put("bool_$and", Ir.Op.AND);
        PRIMS.put("bool_$or", Ir.Op.OR);
        PRIMS.put("int_$parse", Ir.Op.INT_PARSE);
        PRIMS.put("int_$unparse", Ir.Op.INT_UNPARSE);
        PRIMS.put("real_$i2r", Ir.Op.I2R);
        PRIMS.put("real_$r2i", Ir.Op.R2I);
        PRIMS.put("real_$trunc", Ir.Op.TRUNC);
        PRIMS.put("real_$exponent", Ir.Op.EXPONENT);
        PRIMS.put("real_$mantissa", Ir.Op.MANTISSA);
        PRIMS.put("real_$parse", Ir.Op.REAL_PARSE);
        PRIMS.put("real_$unparse", Ir.Op.REAL_UNPARSE);
        PRIMS.put("e_form", Ir.Op.E_FORM);
        PRIMS.put("f_form", Ir.Op.F_FORM);
        PRIMS.put("g_form", Ir.Op.G_FORM);
        PRIMS.put("char_$i2c", Ir.Op.I2C);
        PRIMS.put("char_$c2i", Ir.Op.C2I);
        PRIMS.put("string_$size", Ir.Op.SIZE);
        PRIMS.put("string_$fetch", Ir.Op.FETCH);
        PRIMS.put("string_$concat", Ir.Op.CONCAT);
        PRIMS.put("string_$append", Ir.Op.APPEND);
        PRIMS.put("string_$c2s", Ir.Op.C2S);
        PRIMS.put("string_$empty", Ir.Op.EMPTY);
        PRIMS.put("string_$substr", Ir.Op.SUBSTR);
        PRIMS.put("string_$rest", Ir.Op.REST);
        PRIMS.put("string_$indexs", Ir.Op.INDEXS);
        PRIMS.put("string_$indexc", Ir.Op.INDEXC);
        PRIMS.put("stream$puts", Ir.Op.PUTS);
        PRIMS.put("stream$putl", Ir.Op.PUTL);
        PRIMS.put("stream$putc", Ir.Op.PUTC);
    }

    /**
     * The operation {@code key} of a basic type as an {@link Ir.Prim}, or as the expression it
     * reduces to, or {@code null} if it has no such form.
     */
    private static Ir.Expr prim(String key, List<Ir.Expr> args, Ir.Kind result) {
        if (result == null) {
            Ir.Op op = PRIMS.get(key);
            return op == Ir.Op.PUTS || op == Ir.Op.PUTL || op == Ir.Op.PUTC ? new Ir.Prim(op, args, null) : null;
        }
        if (IDENTITIES.contains(key)) {
            return args.get(0);
        }
        if (key.equals("bool_$not")) {
            return new Ir.Not(args.get(0));
        }
        Ir.Op op = PRIMS.get(key);
        if (op == null || op.arity() != args.size()) {
            return null;
        }
        return new Ir.Prim(op, args, result);
    }

    private Ir.Expr constant(TypeArg value) {
        if (value instanceof TypeArg.Const c) {
            return switch (c.value()) {
                case Long l -> intConst(l);
                case Boolean b -> new Ir.Const(b, Ir.Kind.BOOL);
                case Character ch -> new Ir.Const(ch, Ir.Kind.CHAR);
                case Double d -> new Ir.Const(Reals.constant((float) (double) d), Ir.Kind.REAL);
                default -> new Ir.Const(c.value(), Ir.Kind.REF);
            };
        }
        throw new IllegalStateException("parameter has no value: " + value);
    }

    private Ir.Const intConst(long value) {
        return index.options().intBits() == 64 ? new Ir.Const(value, Ir.Kind.LONG)
                : new Ir.Const((int) value, Ir.Kind.INT);
    }

    Ir.Expr expr(Expr e) {
        if (e instanceof Expr.RealLit || e instanceof Expr.Minus || e instanceof Expr.Binary) {
            Float constant = realConstant(e, false, 0);
            if (constant != null) {
                return new Ir.Const(Reals.constant(constant), Ir.Kind.REAL);
            }
        }
        if (e instanceof Expr.Minus || e instanceof Expr.Binary) {
            // int arithmetic on constants, such as 2**14 in an equate, is computed once here;
            // an expression whose computation signals is left to signal when the program runs
            Long constant = intConstant(e, 0);
            if (constant != null) {
                return intConst(constant);
            }
        }
        switch (e) {
            case Expr.IntLit i -> {
                return intConst(i.value());
            }
            case Expr.RealLit r -> {
                return new Ir.Const(Reals.constant((float) r.value()), Ir.Kind.REAL);
            }
            case Expr.CharLit c -> {
                return new Ir.Const(c.value(), Ir.Kind.CHAR);
            }
            case Expr.StringLit s -> {
                return new Ir.Const(s.value(), Ir.Kind.REF);
            }
            case Expr.BoolLit b -> {
                return new Ir.Const(b.value(), Ir.Kind.BOOL);
            }
            case Expr.NilLit n -> {
                return new Ir.Const(CluNull.NIL, Ir.Kind.REF);
            }
            case Expr.Ident id -> {
                Symbol symbol = analysis.symbol(id.name());
                if (symbol instanceof Symbol.Constant k) {
                    return equate(k);
                }
                Den den = analysis.denotation(e);
                return switch (den) {
                    case Den.Var v -> new Ir.Local(var(v.variable()));
                    case Den.ParamValue p -> constant(bindings.get(p.param()));
                    case Den.Routine r -> routineValue(r.ref(), e.span());
                    case null, default -> throw new IllegalStateException("not a value: " + id.name().text());
                };
            }
            case Expr.BracketRef r -> {
                if (analysis.denotation(e) instanceof Den.Routine routineDen) {
                    return routineValue(routineDen.ref(), e.span());
                }
                return call(analysis.operation(r), List.of(analysis.object(r), r.arguments().get(0)));
            }
            case Expr.Op op -> {
                if (analysis.denotation(e) instanceof Den.Routine routineDen) {
                    return routineValue(routineDen.ref(), e.span());
                }
                throw new IllegalStateException("an operation that denotes no routine: " + e);
            }
            case Expr.Force f -> {
                return routineValue(((Den.Routine) analysis.denotation(e)).ref(), e.span());
            }
            case Expr.Invoke i -> {
                Den den = analysis.denotation(i.target());
                if (den instanceof Den.Routine r) {
                    return call(r.ref(), i.arguments());
                }
                return callValue(i);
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
                        return new Ir.Cand(expr(b.left()), expr(b.right()));
                    }
                    case COR -> {
                        return new Ir.Cor(expr(b.left()), expr(b.right()));
                    }
                    default -> {
                        Ir.Expr node = call(analysis.operation(b), List.of(b.left(), b.right()));
                        return b.negated() ? new Ir.Not(node) : node;
                    }
                }
            }
            case Expr.TypeExpr t -> throw new IllegalStateException("a type is not a value");
            case Expr.Bad b -> throw new IllegalStateException("the program has syntax errors");
        }
    }

    /** A record or struct constructor, or {@code T${...}} of a type that extends one. */
    private Ir.Expr recordConstructor(Expr.RecordCons r) {
        // all (selector, expression) pairs in source order
        List<String> names = new ArrayList<>();
        List<Integer> valueOf = new ArrayList<>();
        for (int i = 0; i < r.fields().size(); i++) {
            for (Name n : r.fields().get(i).names()) {
                names.add(n.text());
                valueOf.add(i);
            }
        }
        OpRef sugar = analysis.operation(r);
        Type.SelectorType type = sugar != null ? (Type.SelectorType) conc(sugar.type().args().get(0))
                : (Type.SelectorType) conc(analysis.type(r.type()));
        Ir.Expr[] values = new Ir.Expr[r.fields().size()];
        List<Integer> source = new ArrayList<>();
        for (Type.Field field : type.fields()) {
            int at = valueOf.get(names.indexOf(field.name()));
            source.add(at);
            if (values[at] == null) {
                values[at] = coerce(r.fields().get(at).value(), field.type());
            }
        }
        Ir.Expr record = new Ir.NewRecord(List.of(values), source);
        // T${...} after # extend: T$create(struct)
        return sugar == null ? record : callWith(sugar, List.of(record));
    }

    /** An array or sequence constructor, or {@code T$[...]} of a type that extends one. */
    private Ir.Expr arrayConstructor(Expr.ArrayCons a) {
        OpRef sugar = analysis.operation(a);
        if (sugar != null) {
            // T$[...] after # extend: T$new(), T$create(low), T$cons(seq) or T$cons2(low, seq)
            List<Ir.Expr> args = new ArrayList<>();
            if (a.low() != null) {
                args.add(expr(a.low()));
            }
            if (!a.elements().isEmpty()) {
                List<Type> formals = conc(sugar.type()) instanceof Type.ApplyType at ? at.args() : List.of();
                Type seq = formals.isEmpty() ? null : formals.get(formals.size() - 1);
                boolean prim = seq instanceof Type.ClusterType ct && !ct.args().isEmpty()
                        ? ProgramIndex.primStorage((Type) ct.args().get(0))
                        : ProgramIndex.primStorage(typeOf(a.elements().get(0)));
                List<Ir.Expr> elements = new ArrayList<>();
                for (Expr e : a.elements()) {
                    elements.add(expr(e));
                }
                args.add(new Ir.NewSeq(prim, elements));
            }
            return callWith(sugar, args);
        }
        Type.ClusterType type = (Type.ClusterType) conc(analysis.type(a.type()));
        Type element = (Type) type.args().get(0);
        boolean prim = ProgramIndex.primStorage(element);
        List<Ir.Expr> elements = new ArrayList<>();
        for (Expr e : a.elements()) {
            elements.add(coerce(e, element));
        }
        if (type.cluster().name().equals("array_")) {
            return new Ir.NewArray(prim, a.low() == null ? null : expr(a.low()), elements);
        }
        return new Ir.NewSeq(prim, elements);
    }

    /** The value of an equated name: its expression, translated in place. */
    private Ir.Expr equate(Symbol.Constant k) {
        if (k.node().value() == null || equateDepth > 64) {
            throw new IllegalStateException("equate " + k.name() + " has no value");
        }
        SourceText saved = equateSource;
        equateSource = k.source();
        equateDepth++;
        try {
            Float constant = realConstant(k.node().value(), true, 0);
            if (constant != null && analysis.denotation(k.node().value()) instanceof Den.Value v && isReal(v.type())) {
                return new Ir.Const(Reals.constant(constant), Ir.Kind.REAL);
            }
            return expr(k.node().value());
        } finally {
            equateDepth--;
            equateSource = saved;
        }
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
     * computes it, or {@code null} if the expression is not one the compiler evaluates. This is
     * the rule of the interpreter (see its {@code Lowerer}).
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

    /**
     * The value of a constant expression of type int made of literals, equates and operators, or
     * {@code null} if it is not one or its computation signals.
     */
    private Long intConstant(Expr e, int depth) {
        if (depth > 64) {
            return null;
        }
        Ints ops = new Ints(index.options());
        try {
            switch (e) {
                case Expr.IntLit i -> {
                    return i.value();
                }
                case Expr.Minus m -> {
                    Long c = intConstant(m.operand(), depth + 1);
                    return c == null ? null : ops.sub(0, c);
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
        } catch (CluSignal s) {
            return null;
        }
    }
}
