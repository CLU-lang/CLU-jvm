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

    private Lower(ProgramIndex index, Ir.Instance instance) {
        this.index = index;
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
        if (!node.owns().isEmpty() || (routine.owner() != null && !routine.owner().node().owns().isEmpty())) {
            throw new Unsupported("own variables");
        }
        List<Ir.Var> params = new ArrayList<>();
        for (Stmt.Decl d : node.arguments()) {
            for (Name n : d.names()) {
                params.add(var((Symbol.Variable) analysis.symbol(n)));
            }
        }
        List<Ir.Kind> results = routine.isIter() ? List.of() : kinds(signature.results());
        List<Ir.Kind> yields = routine.isIter() ? kinds(signature.results()) : List.of();
        Ir.Stmt body = block(node.body(), node.span());
        return new Ir.Function(instance, name(instance), params, results, yields, body, source);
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
            if (v.storage() == Symbol.Variable.Storage.OWN) {
                throw new Unsupported("own variables");
            }
            Type t = conc(v.type());
            var = new Ir.Var(v.name(), t, index.kind(t));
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
        if (conc(formal) == Type.ANY && typeOf(e) != Type.ANY) {
            throw new Unsupported("conversion to any");
        }
        return expr(e);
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
            List<Ir.Var> targets = new ArrayList<>();
            for (int i = 0; i < vars.size(); i++) {
                if (conc(vars.get(i).type()) == Type.ANY && conc(results.get(i)) != Type.ANY) {
                    throw new Unsupported("conversion to any");
                }
                targets.add(var(vars.get(i)));
            }
            return new Ir.MultiAssign(targets, expr(values.get(0)), origin(span));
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
                for (Symbol.Variable v : declared(List.of(d.decl()))) {
                    var(v);
                }
                return new Ir.Block(List.of(), origin(s.span()));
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
            for (Symbol.Variable v : declared(h.decls())) {
                if (conc(v.type()) == Type.ANY) {
                    throw new Unsupported("conversion to any");
                }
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
                        armOfTag.set(i, arms.size());
                        if (variable != null && variable.type() == Type.ANY
                                && conc(type.fields().get(i).type()) != Type.ANY) {
                            throw new Unsupported("conversion to any");
                        }
                    }
                }
            }
            arms.add(new Ir.TagArm(variable, body(arm.body(), arm.span())));
        }
        Ir.Stmt others = t.others() == null ? null : body(t.others(), t.span());
        return new Ir.TagCase(expr(t.subject()), armOfTag, arms, others, origin(t.span()));
    }

    private Ir.Stmt forStatement(Stmt.For f) {
        List<Symbol.Variable> vars = new ArrayList<>();
        if (!f.decls().isEmpty()) {
            vars.addAll(declared(f.decls()));
        } else {
            for (Name n : f.targets()) {
                vars.add((Symbol.Variable) analysis.symbol(n));
            }
        }
        Expr.Invoke invoke = (Expr.Invoke) f.call();
        if (vars.size() == 1 && analysis.denotation(invoke.target()) instanceof Den.Routine routineDen) {
            OpRef ref = routineDen.ref();
            Type owner = ref.owner() == null ? null : conc(ref.owner());
            if (owner instanceof Type.ClusterType ct && ct.cluster().isLibrary() && ct.cluster().name().equals("int_")
                    && (ref.name().equals("from_to") || ref.name().equals("from_to_by"))) {
                List<Expr> a = invoke.arguments();
                Ir.Var v = var(vars.get(0));
                Ir.Expr by = ref.name().equals("from_to_by") ? expr(a.get(2)) : null;
                return new Ir.ForRange(v, expr(a.get(0)), expr(a.get(1)), by, body(f.body(), f.span()),
                        origin(f.span()));
            }
            if (owner instanceof Type.ClusterType ct && ct.cluster().isLibrary()
                    && (ct.cluster().name().equals("array_") || ct.cluster().name().equals("sequence_"))
                    && (ref.name().equals("elements") || ref.name().equals("indexes"))) {
                boolean prim = ProgramIndex.primStorage((Type) ct.args().get(0));
                Ir.Var v = var(vars.get(0));
                if (v.type() == Type.ANY && ref.name().equals("elements") && ct.args().get(0) != Type.ANY) {
                    throw new Unsupported("conversion to any");
                }
                return new Ir.ForElements(v, expr(invoke.arguments().get(0)), ct.cluster().name().equals("array_"),
                        ref.name().equals("indexes"), prim, body(f.body(), f.span()), origin(f.span()));
            }
            if (owner instanceof Type.ClusterType ct && ct.cluster().isLibrary() && ct.cluster().name().equals("string_")
                    && ref.name().equals("chars")) {
                return new Ir.ForChars(var(vars.get(0)), expr(invoke.arguments().get(0)), body(f.body(), f.span()),
                        origin(f.span()));
            }
        }
        if (analysis.denotation(invoke.target()) instanceof Den.Routine routineDen) {
            Ir.Instance iterator = userRoutine(routineDen.ref());
            if (iterator != null) {
                Type.ApplyType type = (Type.ApplyType) conc(routineDen.ref().type());
                List<Ir.Var> loopVars = new ArrayList<>();
                for (int i = 0; i < vars.size(); i++) {
                    Ir.Var v = var(vars.get(i));
                    if (v.type() == Type.ANY && conc(type.results().get(i)) != Type.ANY) {
                        throw new Unsupported("conversion to any");
                    }
                    loopVars.add(v);
                }
                List<Ir.Expr> args = arguments(invoke.arguments(), routineDen.ref().type().args());
                int site = sites++;
                return new Ir.ForIter(loopVars, !f.decls().isEmpty(), iterator, args, body(f.body(), f.span()), site,
                        origin(f.span()));
            }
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
            return r == null || r.isSpecification() ? null : new Ir.Instance(r, ct.args(), typeArgs);
        }
        if (owner == null && ref.routine() != null && !ref.routine().isSpecification()) {
            return new Ir.Instance(ref.routine(), List.of(), typeArgs);
        }
        return null;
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
                if (r.isSpecification()) {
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
                    return new Ir.CallBuiltin(new Ir.BuiltinRef(ct, ref.name(), typeArgs), args, kinds(type.args()),
                            results);
                }
                return new Ir.CallUser(new Ir.Instance(r, ct.args(), typeArgs), args, results);
            }
            case Type.SelectorType st -> {
                Ir.Expr agg = selectorOp(st, ref.name(), args, results.isEmpty() ? null : results.get(0));
                if (agg != null) {
                    return agg;
                }
                return new Ir.CallBuiltin(new Ir.BuiltinRef(st, ref.name(), typeArgs), args, kinds(type.args()),
                        results);
            }
            case Type.ApplyType at -> {
                return new Ir.CallBuiltin(new Ir.BuiltinRef(at, ref.name(), typeArgs), args, kinds(type.args()),
                        results);
            }
            case null -> {
                if (ref.routine() == null) {
                    throw new Unsupported(ref.name().equals("force") ? "force" : "unbound routine " + ref.name());
                }
                if (ref.routine().isSpecification()) {
                    if (index.isLibrary(ref.routine()) && results.size() == 1) {
                        Ir.Expr prim = prim(ref.name(), args, results.get(0));
                        if (prim != null) {
                            return prim;
                        }
                    }
                    return new Ir.CallBuiltin(new Ir.BuiltinRef(null, ref.name(), typeArgs), args,
                            kinds(type.args()), results);
                }
                return new Ir.CallUser(new Ir.Instance(ref.routine(), List.of(), typeArgs), args, results);
            }
            default -> throw new IllegalStateException("type " + owner + " has no operations");
        }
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
                    case Den.Routine r -> throw new Unsupported("procedure values");
                    case null, default -> throw new IllegalStateException("not a value: " + id.name().text());
                };
            }
            case Expr.BracketRef r -> {
                if (analysis.denotation(e) instanceof Den.Routine) {
                    throw new Unsupported("procedure values");
                }
                return call(analysis.operation(r), List.of(analysis.object(r), r.arguments().get(0)));
            }
            case Expr.Op op -> throw new Unsupported("procedure values");
            case Expr.Force f -> throw new Unsupported("force");
            case Expr.Invoke i -> {
                Den den = analysis.denotation(i.target());
                if (den instanceof Den.Routine r) {
                    return call(r.ref(), i.arguments());
                }
                throw new Unsupported("invocation of a procedure value");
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
