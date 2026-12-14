package org.clu.ir;

import java.util.ArrayList;
import java.util.List;

import org.clu.sema.Library;
import org.clu.sema.OpRef;
import org.clu.sema.Symbol;
import org.clu.sema.Type;

/**
 * Writes the code of a {@link Ir.Generic} operation for one type: {@code equal},
 * {@code similar}, {@code similar1}, {@code copy}, {@code fill_copy}, {@code print},
 * {@code encode} and {@code decode} of arrays, sequences, records, structs, oneofs and variants,
 * which invoke these operations of the types of their elements or fields, and {@code print} of
 * the basic types and of streams, which invokes the operations of {@code pstream}, a cluster
 * written in CLU.
 *
 * <p>The code does what the interpreter's objects for these operations do. The text they print
 * and the parts of encoding and decoding that need no other operation are methods of the
 * runtime that both back ends use ({@code Forms}, {@code Codec}).
 *
 * <p>The operations that return a {@code date}, a cluster written in CLU, are written here too:
 * a method of the runtime gives the six fields, {@code date$create} makes the date.
 */
final class Generics {

    private final Lower lower;
    private final ProgramIndex index;
    private final Ir.Generic g;
    private final Ir.Origin at;
    private final boolean wide;
    private final Ir.Kind intKind;
    private final Type intType;
    private final Type boolType;
    private final Type stringType;
    private final Type pstream;
    private final Type istream;
    private int temps;

    Generics(Lower lower, ProgramIndex index, Ir.Generic g, Ir.Origin at) {
        this.lower = lower;
        this.index = index;
        this.g = g;
        this.at = at;
        this.wide = index.options().intBits() == 64;
        this.intType = library("int_");
        this.intKind = index.kind(intType);
        this.boolType = library("bool_");
        this.stringType = library("string_");
        this.pstream = library("pstream");
        this.istream = library("istream");
    }

    private static Type library(String cluster) {
        Symbol.Cluster c = Library.get().cluster(cluster);
        if (c == null) {
            throw new IllegalStateException("the library has no cluster " + cluster);
        }
        return new Type.ClusterType(c, List.of());
    }

    // ---------------------------------------------------------------- signatures

    /** The type of the operation {@code name} of {@code owner}, as its callers see it. */
    private Type.ApplyType signature(Type owner, String name) {
        if (owner == null) {
            Symbol.Routine r = Library.get().routine(name);
            if (r == null) {
                throw new IllegalStateException("the library has no routine " + name);
            }
            return (Type.ApplyType) r.signature();
        }
        if (owner instanceof Type.ClusterType ct) {
            Symbol.Routine r = ct.cluster().routine(name);
            if (r == null) {
                throw new IllegalStateException("type " + owner + " has no operation " + name);
            }
            return (Type.ApplyType) Type.substitute(r.signature(),
                    ProgramIndex.bindings(ct.cluster().params(), ct.args()), ct);
        }
        List<Type.Signal> encodeSignals = List.of(new Type.Signal("not_possible", List.of(stringType)));
        List<Type.Signal> decodeSignals = List.of(new Type.Signal("end_of_file", List.of()),
                new Type.Signal("not_possible", List.of(stringType)));
        return switch (name) {
            case "equal", "similar", "similar1" -> proc(List.of(owner, owner), List.of(boolType), List.of());
            case "copy", "copy1" -> proc(List.of(owner), List.of(owner), List.of());
            case "print" -> proc(List.of(owner, pstream), List.of(), List.of());
            case "encode" -> proc(List.of(owner, istream), List.of(), encodeSignals);
            case "decode" -> proc(List.of(istream), List.of(owner), decodeSignals);
            default -> throw new IllegalStateException("no generic operation " + owner + "$" + name);
        };
    }

    private static Type.ApplyType proc(List<Type> args, List<Type> results, List<Type.Signal> signals) {
        return new Type.ApplyType(false, args, results, signals);
    }

    // ---------------------------------------------------------------- the function

    Ir.Function function() {
        Type.ApplyType type = signature(g.owner(), g.name());
        List<Ir.Var> params = new ArrayList<>();
        for (Type t : type.args()) {
            params.add(temp("arg", t));
        }
        Ir.Stmt body = body(params);
        if (!g.signals().isEmpty()) {
            body = new Ir.Resignal(body, g.signals(), at);
        }
        List<Ir.Kind> results = type.results().stream().map(index::kind).toList();
        return new Ir.Function(null, g.toString(), params, results, List.of(), body, at.source(), false);
    }

    private Ir.Stmt body(List<Ir.Var> p) {
        String name = g.name();
        if (DATES.contains(g.toString())) {
            return date(p);
        }
        switch (g.owner()) {
            case Type.ClusterType ct -> {
                String c = ct.cluster().name();
                if (c.equals("array_") || c.equals("sequence_")) {
                    Type element = (Type) ct.args().get(0);
                    return c.equals("array_") ? array(name, element, p) : sequence(name, element, p);
                }
                if (name.equals("print")) {
                    return printBasic(c, local(p.get(0)), local(p.get(1)));
                }
            }
            case Type.SelectorType st -> {
                return st.isTagged() ? tagged(st, name, p) : fields(st, name, p);
            }
            default -> {
            }
        }
        throw new IllegalStateException("no generic operation " + g);
    }

    // ---------------------------------------------------------------- dates

    /** The operations that return a {@code date}, a cluster written in CLU. */
    static final java.util.Set<String> DATES = java.util.Set.of("now", "_local_time", "file_date",
            "stream$get_date", "istream$get_date");

    /**
     * An operation that returns a {@code date}: a method of the runtime gives its six fields,
     * {@code date$create} makes the date.
     */
    private Ir.Stmt date(List<Ir.Var> p) {
        List<Ir.Kind> six = java.util.Collections.nCopies(6, intKind);
        Ir.CallStatic fields = switch (g.toString()) {
            case "now" -> runtime("Sys", "now", six);
            case "_local_time" -> runtime("Sys", "localTime", six, local(p.get(0)), local(p.get(1)));
            case "file_date" -> runtime("Sys", "fileDate", six, RuntimeCalls.text(local(p.get(0))), local(p.get(1)));
            case "stream$get_date" -> runtime("Streams", "date", six, local(p.get(0)));
            case "istream$get_date" -> runtime("Istreams", "fileDate", six, local(p.get(0)));
            default -> throw new IllegalStateException("no date operation " + g);
        };
        List<Ir.Var> vars = new ArrayList<>();
        List<Ir.Expr> values = new ArrayList<>();
        for (String n : List.of("day", "month", "year", "hour", "minute", "second")) {
            Ir.Var v = temp(n, intType);
            vars.add(v);
            values.add(local(v));
        }
        Type date = library("date");
        return block(new Ir.MultiAssign(vars, fields, at), ret(op(date, "create", values.toArray(Ir.Expr[]::new))));
    }

    // ---------------------------------------------------------------- building blocks

    private Ir.Var temp(String name, Type t) {
        return new Ir.Var(name + temps++, t, index.kind(t));
    }

    private static Ir.Local local(Ir.Var v) {
        return new Ir.Local(v);
    }

    /** An invocation of the operation {@code name} of {@code owner}. */
    private Ir.Expr op(Type owner, String name, Ir.Expr... args) {
        Symbol.Routine r = owner instanceof Type.ClusterType ct ? ct.cluster().routine(name) : null;
        return lower.invoke(new OpRef(owner, name, r, List.of(), signature(owner, name)), List.of(args));
    }

    private Ir.CallStatic runtime(String owner, String method, List<Ir.Kind> results, Object... args) {
        return RuntimeCalls.call(owner, method, results, args);
    }

    private Ir.Stmt eval(Ir.Expr e) {
        return new Ir.Eval(e, at);
    }

    private Ir.Stmt ret(Ir.Expr e) {
        return new Ir.Return(List.of(e), at);
    }

    private Ir.Stmt assign(Ir.Var v, Ir.Expr e) {
        return new Ir.Assign(v, e, at);
    }

    private Ir.Stmt block(Ir.Stmt... statements) {
        return new Ir.Block(List.of(statements), at);
    }

    private Ir.Stmt when(Ir.Expr test, Ir.Stmt then) {
        return new Ir.If(List.of(test), List.of(then), null, at);
    }

    private Ir.Stmt when(Ir.Expr test, Ir.Stmt then, Ir.Stmt otherwise) {
        return new Ir.If(List.of(test), List.of(then), otherwise, at);
    }

    private static Ir.Expr bool(boolean b) {
        return new Ir.Const(b, Ir.Kind.BOOL);
    }

    private static Ir.Expr string(String s) {
        return new Ir.Const(s, Ir.Kind.REF);
    }

    private Ir.Expr integer(long v) {
        return intKind == Ir.Kind.LONG ? new Ir.Const(v, Ir.Kind.LONG) : new Ir.Const((int) v, Ir.Kind.INT);
    }

    private Ir.Expr intEqual(Ir.Expr a, Ir.Expr b) {
        return new Ir.Prim(Ir.Op.EQ, List.of(a, b), Ir.Kind.BOOL);
    }

    private static Ir.Expr not(Ir.Expr e) {
        return new Ir.Not(e);
    }

    // pstream

    private Ir.Stmt text(Ir.Expr ps, Ir.Expr s) {
        return eval(op(pstream, "text", ps, s));
    }

    private Ir.Stmt text(Ir.Expr ps, String s) {
        return text(ps, string(s));
    }

    private Ir.Expr start(Ir.Expr ps, String s) {
        return op(pstream, "start", ps, string(s));
    }

    private Ir.Stmt stop(Ir.Expr ps, String s) {
        return eval(op(pstream, "stop", ps, string(s)));
    }

    private Ir.Expr pause(Ir.Expr ps) {
        return op(pstream, "pause", ps, string(","));
    }

    // istream

    private Ir.Stmt putInt(Ir.Expr ist, Ir.Expr v) {
        return eval(runtime("Codec", "putInt", List.of(), ist, v));
    }

    // ---------------------------------------------------------------- arrays

    private Ir.Expr arrayOp(Ir.AggOp op, Type element, Ir.Kind result, Ir.Expr... args) {
        return new Ir.Agg(op, 0, ProgramIndex.primStorage(element), index.kind(element), List.of(args), result);
    }

    private Ir.Expr fetch(Type element, Ir.Expr a, Ir.Expr i) {
        return arrayOp(Ir.AggOp.A_FETCH, element, index.kind(element), a, i);
    }

    private Ir.Stmt addh(Type element, Ir.Expr a, Ir.Expr v) {
        return eval(arrayOp(Ir.AggOp.A_ADDH, element, null, a, v));
    }

    private Ir.Expr create(Type element, Ir.Expr low) {
        return arrayOp(Ir.AggOp.A_CREATE, element, Ir.Kind.REF, low);
    }

    /** {@code for v in elements(subject)}: an array or sequence. */
    private Ir.Stmt forElements(Ir.Var v, Ir.Expr subject, boolean array, Type element, Ir.Stmt body) {
        return new Ir.ForElements(v, subject, array, false, ProgramIndex.primStorage(element), body, at);
    }

    /** {@code for i in indexes(subject)}. */
    private Ir.Stmt forIndexes(Ir.Var i, Ir.Expr subject, boolean array, Ir.Stmt body) {
        return new Ir.ForElements(i, subject, array, true, false, body, at);
    }

    private Ir.Stmt array(String name, Type element, List<Ir.Var> p) {
        Type type = p.isEmpty() ? null : p.get(0).type();
        switch (name) {
            case "similar", "similar1" -> {
                // the same bounds and similar (or equal) elements
                Ir.Expr a = local(p.get(0));
                Ir.Expr b = local(p.get(1));
                Ir.Expr sameBounds = new Ir.Cand(
                        intEqual(arrayOp(Ir.AggOp.A_LOW, element, intKind, a), arrayOp(Ir.AggOp.A_LOW, element, intKind, b)),
                        intEqual(arrayOp(Ir.AggOp.A_SIZE, element, intKind, a),
                                arrayOp(Ir.AggOp.A_SIZE, element, intKind, b)));
                Ir.Var i = temp("i", intType);
                String same = name.equals("similar") ? "similar" : "equal";
                return block(
                        when(not(sameBounds), ret(bool(false))),
                        forIndexes(i, a, true, when(not(op(element, same, fetch(element, a, local(i)),
                                fetch(element, b, local(i)))), ret(bool(false)))),
                        ret(bool(true)));
            }
            case "copy" -> {
                Ir.Expr a = local(p.get(0));
                Ir.Var r = temp("copy", type);
                Ir.Var e = temp("element", element);
                return block(
                        assign(r, create(element, arrayOp(Ir.AggOp.A_LOW, element, intKind, a))),
                        forElements(e, a, true, element, addh(element, local(r), op(element, "copy", local(e)))),
                        ret(local(r)));
            }
            case "fill_copy" -> {
                // fill_copy(low, size, elt)
                Type arrayType = signature(g.owner(), name).results().get(0);
                Ir.Var r = temp("copy", arrayType);
                Ir.Var k = temp("k", intType);
                return block(
                        assign(r, runtime("ArrayOps", "forFill", List.of(Ir.Kind.REF), local(p.get(0)), local(p.get(1)),
                                ProgramIndex.primStorage(element), wide)),
                        new Ir.ForRange(k, integer(1), local(p.get(1)), null,
                                addh(element, local(r), op(element, "copy", local(p.get(2)))), at),
                        ret(local(r)));
            }
            case "print" -> {
                Ir.Expr a = local(p.get(0));
                Ir.Expr ps = local(p.get(1));
                Ir.Var width = temp("width", intType);
                return block(
                        assign(width, op(pstream, "get_max_width", ps)),
                        text(ps, runtime("Forms", "arrayHead", List.of(Ir.Kind.REF), a, local(width))),
                        printItems(ps, ": ", a, true, element),
                        stop(ps, "]"));
            }
            case "encode" -> {
                Ir.Expr a = local(p.get(0));
                Ir.Expr ist = local(p.get(1));
                Ir.Var e = temp("element", element);
                return block(
                        putInt(ist, arrayOp(Ir.AggOp.A_LOW, element, intKind, a)),
                        putInt(ist, arrayOp(Ir.AggOp.A_SIZE, element, intKind, a)),
                        forElements(e, a, true, element, eval(op(element, "encode", local(e), ist))));
            }
            case "decode" -> {
                Ir.Expr ist = local(p.get(0));
                Type arrayType = g.owner();
                Ir.Var low = temp("low", intType);
                Ir.Var size = temp("size", intType);
                Ir.Var r = temp("array", arrayType);
                Ir.Var k = temp("k", intType);
                return block(
                        new Ir.MultiAssign(List.of(low, size),
                                runtime("Codec", "arrayHeader", List.of(intKind, intKind), ist, wide), at),
                        assign(r, create(element, local(low))),
                        new Ir.ForRange(k, integer(1), local(size), null,
                                addh(element, local(r), op(element, "decode", ist)), at),
                        ret(local(r)));
            }
            default -> throw new IllegalStateException("no generic operation " + g);
        }
    }

    /**
     * The items of an array or sequence after the text before them: if {@code start} lets the
     * level begin and there are items, each item, the items after the first one only as long as
     * {@code pause} lets them follow.
     */
    private Ir.Stmt printItems(Ir.Expr ps, String open, Ir.Expr subject, boolean array, Type element) {
        Ir.Var first = temp("first", boolType);
        Ir.Var e = temp("element", element);
        Ir.Expr size = array ? arrayOp(Ir.AggOp.A_SIZE, element, intKind, subject)
                : new Ir.Agg(Ir.AggOp.S_SIZE, 0, ProgramIndex.primStorage(element), index.kind(element),
                        List.of(subject), intKind);
        Ir.Stmt loop = forElements(e, subject, array, element, block(
                when(new Ir.Cand(not(local(first)), not(pause(ps))), new Ir.Break(at)),
                assign(first, bool(false)),
                eval(op(element, "print", local(e), ps))));
        return when(new Ir.Cand(start(ps, open), not(intEqual(size, integer(0)))),
                block(assign(first, bool(true)), loop));
    }

    // ---------------------------------------------------------------- sequences

    private Ir.Expr seqFetch(Type element, Ir.Expr s, Ir.Expr i) {
        return new Ir.Agg(Ir.AggOp.S_FETCH, 0, ProgramIndex.primStorage(element), index.kind(element),
                List.of(s, i), index.kind(element));
    }

    private Ir.Expr seqSize(Type element, Ir.Expr s) {
        return new Ir.Agg(Ir.AggOp.S_SIZE, 0, ProgramIndex.primStorage(element), index.kind(element), List.of(s),
                intKind);
    }

    /** The sequence with the elements of an array that has just been filled. */
    private Ir.Expr toSequence(Type element, Ir.Expr array) {
        return runtime("SeqOps", "a2s", List.of(Ir.Kind.REF), array, ProgramIndex.primStorage(element));
    }

    private Ir.Stmt sequence(String name, Type element, List<Ir.Var> p) {
        Type arrayType = new Type.ClusterType(Library.get().cluster("array_"), List.of(element));
        switch (name) {
            case "equal", "similar" -> {
                Ir.Expr a = local(p.get(0));
                Ir.Expr b = local(p.get(1));
                Ir.Var i = temp("i", intType);
                return block(
                        when(not(intEqual(seqSize(element, a), seqSize(element, b))), ret(bool(false))),
                        forIndexes(i, a, false, when(not(op(element, name, seqFetch(element, a, local(i)),
                                seqFetch(element, b, local(i)))), ret(bool(false)))),
                        ret(bool(true)));
            }
            case "copy" -> {
                Ir.Var r = temp("copy", arrayType);
                Ir.Var e = temp("element", element);
                return block(
                        assign(r, create(element, integer(1))),
                        forElements(e, local(p.get(0)), false, element,
                                addh(element, local(r), op(element, "copy", local(e)))),
                        ret(toSequence(element, local(r))));
            }
            case "fill_copy" -> {
                // fill_copy(length, x)
                Ir.Var r = temp("copy", arrayType);
                Ir.Var n = temp("n", intType);
                Ir.Var k = temp("k", intType);
                return block(
                        assign(n, runtime("ArrayOps", "count", List.of(intKind), local(p.get(0)))),
                        assign(r, create(element, integer(1))),
                        new Ir.ForRange(k, integer(1), local(n), null,
                                addh(element, local(r), op(element, "copy", local(p.get(1)))), at),
                        ret(toSequence(element, local(r))));
            }
            case "print" -> {
                Ir.Expr ps = local(p.get(1));
                return block(printItems(ps, "[", local(p.get(0)), false, element), stop(ps, "]"));
            }
            case "encode" -> {
                Ir.Expr s = local(p.get(0));
                Ir.Expr ist = local(p.get(1));
                Ir.Var e = temp("element", element);
                return block(
                        putInt(ist, seqSize(element, s)),
                        forElements(e, s, false, element, eval(op(element, "encode", local(e), ist))));
            }
            case "decode" -> {
                Ir.Expr ist = local(p.get(0));
                Ir.Var r = temp("array", arrayType);
                Ir.Var n = temp("n", intType);
                Ir.Var k = temp("k", intType);
                return block(
                        assign(n, runtime("Codec", "size", List.of(intKind), ist, wide)),
                        assign(r, create(element, integer(1))),
                        new Ir.ForRange(k, integer(1), local(n), null,
                                addh(element, local(r), op(element, "decode", ist)), at),
                        ret(toSequence(element, local(r))));
            }
            default -> throw new IllegalStateException("no generic operation " + g);
        }
    }

    // ---------------------------------------------------------------- records and structs

    private Ir.Expr get(Type.SelectorType st, int field, Ir.Expr r) {
        Ir.Kind k = index.kind(st.fields().get(field).type());
        return new Ir.Agg(Ir.AggOp.R_GET, field, false, k, List.of(r), k);
    }

    private Ir.Expr newRecord(List<Ir.Expr> values) {
        List<Integer> source = new ArrayList<>();
        for (int i = 0; i < values.size(); i++) {
            source.add(i);
        }
        return new Ir.NewRecord(values, source);
    }

    private Ir.Stmt fields(Type.SelectorType st, String name, List<Ir.Var> p) {
        int n = st.fields().size();
        switch (name) {
            case "equal", "similar", "similar1" -> {
                // equal of a struct, similar and similar1 of records and structs: field by field
                String same = name.equals("similar") ? "similar" : "equal";
                List<Ir.Stmt> body = new ArrayList<>();
                for (int i = 0; i < n; i++) {
                    Type t = st.fields().get(i).type();
                    body.add(when(not(op(t, same, get(st, i, local(p.get(0))), get(st, i, local(p.get(1))))),
                            ret(bool(false))));
                }
                body.add(ret(bool(true)));
                return new Ir.Block(body, at);
            }
            case "copy" -> {
                List<Ir.Expr> values = new ArrayList<>();
                for (int i = 0; i < n; i++) {
                    values.add(op(st.fields().get(i).type(), "copy", get(st, i, local(p.get(0)))));
                }
                return ret(newRecord(values));
            }
            case "print" -> {
                // {a: 1, b: 2}: each field after the first only as long as pause lets it follow
                Ir.Expr ps = local(p.get(1));
                Ir.Stmt rest = null;
                for (int i = n - 1; i >= 0; i--) {
                    Ir.Stmt field = block(
                            text(ps, st.fields().get(i).name()),
                            text(ps, ": "),
                            eval(op(st.fields().get(i).type(), "print", get(st, i, local(p.get(0))), ps)));
                    if (rest != null) {
                        field = block(field, when(pause(ps), rest));
                    }
                    rest = field;
                }
                return block(when(start(ps, "{"), rest == null ? block() : rest), stop(ps, "}"));
            }
            case "encode" -> {
                Ir.Expr ist = local(p.get(1));
                List<Ir.Stmt> body = new ArrayList<>();
                body.add(putInt(ist, integer(n)));
                for (int i = 0; i < n; i++) {
                    body.add(eval(op(st.fields().get(i).type(), "encode", get(st, i, local(p.get(0))), ist)));
                }
                return new Ir.Block(body, at);
            }
            case "decode" -> {
                Ir.Expr ist = local(p.get(0));
                List<Ir.Expr> values = new ArrayList<>();
                for (int i = 0; i < n; i++) {
                    values.add(op(st.fields().get(i).type(), "decode", ist));
                }
                return block(
                        eval(runtime("Codec", "fields", List.of(), ist, integer(n), wide)),
                        ret(newRecord(values)));
            }
            default -> throw new IllegalStateException("no generic operation " + g);
        }
    }

    // ---------------------------------------------------------------- oneofs and variants

    /** {@code tagcase subject}, with an arm for each tag whose variable has the value. */
    private Ir.Stmt tagcase(Type.SelectorType st, Ir.Expr subject, java.util.function.BiFunction<Integer, Ir.Var,
            Ir.Stmt> arm) {
        List<Integer> armOfTag = new ArrayList<>();
        List<Ir.TagArm> arms = new ArrayList<>();
        for (int k = 0; k < st.fields().size(); k++) {
            Ir.Var v = temp("value", st.fields().get(k).type());
            armOfTag.add(k);
            arms.add(new Ir.TagArm(v, arm.apply(k, v)));
        }
        return new Ir.TagCase(subject, armOfTag, arms, null, at);
    }

    private Ir.Stmt tagged(Type.SelectorType st, String name, List<Ir.Var> p) {
        int n = st.fields().size();
        switch (name) {
            case "equal", "similar", "similar1" -> {
                // the same tag and equal (or similar) values
                String same = name.equals("similar") ? "similar" : "equal";
                Ir.Expr b = local(p.get(1));
                return tagcase(st, local(p.get(0)), (k, v) -> {
                    Type t = st.fields().get(k).type();
                    Ir.Kind kind = index.kind(t);
                    Ir.Expr isK = new Ir.Agg(Ir.AggOp.O_IS, k, false, kind, List.of(b), Ir.Kind.BOOL);
                    Ir.Expr valueK = new Ir.Agg(Ir.AggOp.O_VALUE, k, false, kind, List.of(b), kind);
                    return when(isK, ret(op(t, same, local(v), valueK)), ret(bool(false)));
                });
            }
            case "copy" -> {
                return tagcase(st, local(p.get(0)), (k, v) -> {
                    Type t = st.fields().get(k).type();
                    return ret(new Ir.Agg(Ir.AggOp.O_MAKE, k, false, index.kind(t),
                            List.of(op(t, "copy", local(v))), Ir.Kind.REF));
                });
            }
            case "print" -> {
                Ir.Expr ps = local(p.get(1));
                return block(
                        when(start(ps, "<"), tagcase(st, local(p.get(0)), (k, v) -> block(
                                text(ps, st.fields().get(k).name()),
                                text(ps, ": "),
                                eval(op(st.fields().get(k).type(), "print", local(v), ps))))),
                        stop(ps, ">"));
            }
            case "encode" -> {
                Ir.Expr ist = local(p.get(1));
                return tagcase(st, local(p.get(0)), (k, v) -> block(
                        putInt(ist, integer(k + 1)),
                        eval(op(st.fields().get(k).type(), "encode", local(v), ist))));
            }
            case "decode" -> {
                Ir.Expr ist = local(p.get(0));
                Ir.Var tag = temp("tag", intType);
                List<Ir.Expr> tests = new ArrayList<>();
                List<Ir.Stmt> bodies = new ArrayList<>();
                for (int k = 0; k < n; k++) {
                    Type t = st.fields().get(k).type();
                    tests.add(intEqual(local(tag), integer(k)));
                    bodies.add(ret(new Ir.Agg(Ir.AggOp.O_MAKE, k, false, index.kind(t), List.of(op(t, "decode", ist)),
                            Ir.Kind.REF)));
                }
                return block(
                        assign(tag, runtime("Codec", "tag", List.of(intKind), ist, integer(n), wide)),
                        new Ir.If(tests, bodies, null, at));
            }
            default -> throw new IllegalStateException("no generic operation " + g);
        }
    }

    // ---------------------------------------------------------------- the basic types and streams

    private Ir.Stmt printBasic(String cluster, Ir.Expr x, Ir.Expr ps) {
        List<Ir.Kind> text = List.of(Ir.Kind.REF);
        return switch (cluster) {
            case "null_" -> text(ps, "nil");
            case "bool_" -> text(ps, runtime("Forms", "boolForm", text, x));
            case "int_" -> text(ps, runtime("Forms", "intForm", text, x));
            case "real_" -> text(ps, runtime("Forms", "realForm", text, x));
            case "char_" -> text(ps, runtime("Forms", "charForm", text, x));
            case "string_" -> text(ps, runtime("Forms", "stringForm", text, x, op(pstream, "get_max_width", ps)));
            case "stream" -> {
                Type fileName = library("file_name");
                Ir.Expr name = op(fileName, "parse", runtime("Streams", "name", text, x));
                yield block(
                        text(ps, runtime("Forms", "streamHead", text, x)),
                        when(runtime("Forms", "isInternal", List.of(Ir.Kind.BOOL), x),
                                text(ps, "(internal)"),
                                eval(op(fileName, "print", name, ps))),
                        text(ps, "]"));
            }
            default -> throw new IllegalStateException("no generic operation " + g);
        };
    }
}
