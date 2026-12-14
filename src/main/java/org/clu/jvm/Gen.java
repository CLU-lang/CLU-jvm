package org.clu.jvm;

import static java.lang.constant.ConstantDescs.CD_Object;
import static java.lang.constant.ConstantDescs.CD_boolean;
import static java.lang.constant.ConstantDescs.CD_char;
import static java.lang.constant.ConstantDescs.CD_float;
import static java.lang.constant.ConstantDescs.CD_int;
import static java.lang.constant.ConstantDescs.CD_long;
import static java.lang.constant.ConstantDescs.CD_void;

import java.lang.classfile.ClassFile;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.Label;
import java.lang.classfile.TypeKind;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.clu.ir.Ir;
import org.clu.ir.Lower;
import org.clu.sema.Type;

/**
 * Generates the class of one routine instance from its intermediate representation.
 *
 * <p>The class has one public static method with the routine's name. Its first result is the
 * method's result; further results go to the static fields {@code r1}, {@code r2}, ... of the
 * class, which the caller reads right after the invocation. Operations implemented in Java that
 * the generator does not translate inline are invoked through the interpreter's objects for them,
 * which the class fetches from its loader when it is initialized.
 */
final class Gen {

    static final ClassDesc CD_STRING = ClassDesc.of("java.lang.String");
    static final ClassDesc CD_LONG_BOX = ClassDesc.of("java.lang.Long");
    static final ClassDesc CD_ROUTINE = ClassDesc.of("org.clu.rt.CluRoutine");
    static final ClassDesc CD_SIGNAL = ClassDesc.of("org.clu.rt.CluSignal");
    static final ClassDesc CD_NULL = ClassDesc.of("org.clu.rt.CluNull");
    static final ClassDesc CD_REALS = ClassDesc.of("org.clu.rt.Reals");
    static final ClassDesc CD_LOADER = ClassDesc.of("org.clu.jvm.CluLoader");
    static final ClassDesc CD_CANCELLED = ClassDesc.of("org.clu.interp.Cancelled");
    static final ClassDesc CD_STACK_OVERFLOW = ClassDesc.of("java.lang.StackOverflowError");
    static final ClassDesc CD_CLASS = ClassDesc.of("java.lang.Class");
    static final ClassDesc CD_CLASS_LOADER = ClassDesc.of("java.lang.ClassLoader");

    /**
     * The class-file context. The stack maps need the class hierarchy of the runtime classes,
     * which is read from the loader of the back end.
     */
    static final ClassFile CLASS_FILE = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(
            java.lang.classfile.ClassHierarchyResolver.defaultResolver().orElse(
                    java.lang.classfile.ClassHierarchyResolver.ofResourceParsing(Gen.class.getClassLoader()))));

    private final JvmProgram program;
    private final Ir.Function function;
    private final ClassDesc self;
    /** The constants the class uses: the field name of each constant number. */
    private final Map<Integer, String> constantFields = new LinkedHashMap<>();
    private final Map<Ir.Var, Integer> slots = new IdentityHashMap<>();
    /** The targets of {@code break} and {@code continue} of the enclosing loops, innermost first. */
    private final Deque<Label[]> loops = new ArrayDeque<>();
    private CodeBuilder cb;

    Gen(JvmProgram program, Ir.Function function, String className) {
        this.program = program;
        this.function = function;
        this.self = ClassDesc.of(className);
    }

    static ClassDesc desc(Ir.Kind kind) {
        return switch (kind) {
            case INT -> CD_int;
            case LONG -> CD_long;
            case BOOL -> CD_boolean;
            case CHAR -> CD_char;
            case REAL -> CD_float;
            case REF -> CD_Object;
        };
    }

    static TypeKind typeKind(Ir.Kind kind) {
        return switch (kind) {
            case INT -> TypeKind.INT;
            case LONG -> TypeKind.LONG;
            case BOOL -> TypeKind.BOOLEAN;
            case CHAR -> TypeKind.CHAR;
            case REAL -> TypeKind.FLOAT;
            case REF -> TypeKind.REFERENCE;
        };
    }

    /** The method type of a routine with these argument and result kinds. */
    static MethodTypeDesc methodType(List<Ir.Kind> args, List<Ir.Kind> results) {
        ClassDesc[] params = new ClassDesc[args.size()];
        for (int i = 0; i < params.length; i++) {
            params[i] = desc(args.get(i));
        }
        return MethodTypeDesc.of(results.isEmpty() ? CD_void : desc(results.get(0)), params);
    }

    private List<Ir.Kind> kinds(List<Type> types) {
        List<Ir.Kind> list = new ArrayList<>();
        for (Type t : types) {
            list.add(program.index().kind(t));
        }
        return list;
    }

    byte[] generate() {
        List<Ir.Kind> params = new ArrayList<>();
        for (Ir.Var v : function.params()) {
            params.add(v.kind());
        }
        MethodTypeDesc type = methodType(params, function.results());
        String methodName = function.instance().routine().name();
        // the method is generated first: it decides which constants the class needs
        return CLASS_FILE.build(self, clb -> {
            clb.withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_FINAL | ClassFile.ACC_SUPER);
            clb.with(java.lang.classfile.attribute.SourceFileAttribute.of(sourceFileName()));
            clb.withMethodBody(methodName, type, ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, b -> {
                cb = b;
                body(params.size());
            });
            for (int i = 1; i < function.results().size(); i++) {
                clb.withField("r" + i, desc(function.results().get(i)), ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC);
            }
            for (String field : constantFields.values()) {
                clb.withField(field, CD_ROUTINE, ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC | ClassFile.ACC_FINAL);
            }
            if (!constantFields.isEmpty()) {
                clb.withMethodBody("<clinit>", MethodTypeDesc.of(CD_void), ClassFile.ACC_STATIC, b -> {
                    for (var e : constantFields.entrySet()) {
                        b.loadConstant(self);
                        b.invokevirtual(CD_CLASS, "getClassLoader", MethodTypeDesc.of(CD_CLASS_LOADER));
                        b.checkcast(CD_LOADER);
                        b.loadConstant(e.getKey());
                        b.invokevirtual(CD_LOADER, "constant", MethodTypeDesc.of(CD_Object, CD_int));
                        b.checkcast(CD_ROUTINE);
                        b.putstatic(self, e.getValue(), CD_ROUTINE);
                    }
                    b.return_();
                });
            }
        });
    }

    private String sourceFileName() {
        String name = function.source().name();
        int slash = Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\'));
        return slash >= 0 ? name.substring(slash + 1) : name;
    }

    // ---------------------------------------------------------------- method body

    private void body(int paramCount) {
        Label start = cb.newLabel();
        Label end = cb.newLabel();
        for (int i = 0; i < paramCount; i++) {
            slots.put(function.params().get(i), cb.parameterSlot(i));
        }
        // every other variable starts as zero or nil: the verifier demands that locals are
        // assigned before use, and the interpreter gives an unassigned variable that value too
        List<Ir.Var> locals = new ArrayList<>();
        collect(function.body(), locals);
        for (Ir.Var v : locals) {
            if (!slots.containsKey(v)) {
                int slot = cb.allocateLocal(typeKind(v.kind()));
                slots.put(v, slot);
                zero(v.kind());
                store(v);
            }
        }
        cb.labelBinding(start);
        if (program.options().cancellable()) {
            cb.invokestatic(CD_CANCELLED, "check", MethodTypeDesc.of(CD_void));
        }
        stmt(function.body());
        if (function.results().isEmpty()) {
            cb.return_();
        } else {
            failure("no return values");
        }
        cb.labelBinding(end);
        // an exception of an invoked routine that is not handled here becomes a failure
        Label signal = cb.newBoundLabel();
        cb.dup();
        cb.getfield(CD_SIGNAL, "name", CD_STRING);
        cb.loadConstant("failure");
        cb.invokevirtual(CD_STRING, "equals", MethodTypeDesc.of(CD_boolean, CD_Object));
        Label isFailure = cb.newLabel();
        cb.ifne(isFailure);
        cb.getfield(CD_SIGNAL, "name", CD_STRING);
        cb.invokestatic(CD_SIGNAL, "failure", MethodTypeDesc.of(CD_SIGNAL, CD_STRING));
        cb.athrow();
        cb.labelBinding(isFailure);
        cb.athrow();
        Label overflow = cb.newBoundLabel();
        cb.pop();
        failure("stack overflow");
        cb.exceptionCatch(start, end, signal, CD_SIGNAL);
        cb.exceptionCatch(start, end, overflow, CD_STACK_OVERFLOW);
        for (var e : slots.entrySet()) {
            cb.localVariable(e.getValue(), e.getKey().name(), desc(e.getKey().kind()), start, end);
        }
    }

    /** Throws {@code failure(message)}. */
    private void failure(String message) {
        cb.loadConstant(message);
        cb.invokestatic(CD_SIGNAL, "failure", MethodTypeDesc.of(CD_SIGNAL, CD_STRING));
        cb.athrow();
    }

    /** Collects the variables a statement assigns, in order of appearance. */
    private static void collect(Ir.Stmt s, List<Ir.Var> out) {
        switch (s) {
            case Ir.Block b -> b.statements().forEach(x -> collect(x, out));
            case Ir.Assign a -> out.add(a.target());
            case Ir.MultiAssign m -> out.addAll(m.targets());
            case Ir.If i -> {
                i.bodies().forEach(x -> collect(x, out));
                if (i.otherwise() != null) {
                    collect(i.otherwise(), out);
                }
            }
            case Ir.While w -> collect(w.body(), out);
            case Ir.ForRange f -> {
                out.add(f.var());
                collect(f.body(), out);
            }
            case Ir.Eval e -> {
                // assigns nothing
            }
            case Ir.Return r -> {
                // assigns nothing
            }
            case Ir.Break b -> {
                // assigns nothing
            }
            case Ir.Continue c -> {
                // assigns nothing
            }
        }
    }

    // ---------------------------------------------------------------- statements

    private void line(Ir.Stmt s) {
        cb.lineNumber(s.origin().line());
    }

    private void stmt(Ir.Stmt s) {
        switch (s) {
            case Ir.Block b -> b.statements().forEach(this::stmt);
            case Ir.Assign a -> {
                line(a);
                expr(a.value());
                store(a.target());
            }
            case Ir.MultiAssign m -> {
                line(m);
                multiAssign(m);
            }
            case Ir.Eval e -> {
                line(e);
                discard(e.value());
            }
            case Ir.If i -> {
                line(i);
                Label end = cb.newLabel();
                for (int k = 0; k < i.tests().size(); k++) {
                    Label next = cb.newLabel();
                    expr(i.tests().get(k));
                    cb.ifeq(next);
                    stmt(i.bodies().get(k));
                    cb.goto_(end);
                    cb.labelBinding(next);
                }
                if (i.otherwise() != null) {
                    stmt(i.otherwise());
                }
                cb.labelBinding(end);
            }
            case Ir.While w -> {
                line(w);
                Label test = cb.newBoundLabel();
                Label end = cb.newLabel();
                expr(w.test());
                cb.ifeq(end);
                cancelCheck();
                loops.push(new Label[] { end, test });
                stmt(w.body());
                loops.pop();
                cb.goto_(test);
                cb.labelBinding(end);
            }
            case Ir.ForRange f -> {
                line(f);
                forRange(f);
            }
            case Ir.Return r -> {
                line(r);
                ret(r);
            }
            case Ir.Break b -> {
                line(b);
                cb.goto_(loops.peek()[0]);
            }
            case Ir.Continue c -> {
                line(c);
                cb.goto_(loops.peek()[1]);
            }
        }
    }

    private void cancelCheck() {
        if (program.options().cancellable()) {
            cb.invokestatic(CD_CANCELLED, "check", MethodTypeDesc.of(CD_void));
        }
    }

    private void ret(Ir.Return r) {
        List<Ir.Expr> values = r.values();
        if (values.isEmpty()) {
            if (!function.results().isEmpty()) {
                failure("no return values");
            } else {
                cb.return_();
            }
            return;
        }
        if (values.size() == 1) {
            expr(values.get(0));
            cb.return_(typeKind(function.results().get(0)));
            return;
        }
        // compute all values before any result field changes: computing one may invoke this
        // routine again
        int[] temps = new int[values.size()];
        for (int i = 0; i < values.size(); i++) {
            Ir.Kind k = function.results().get(i);
            expr(values.get(i));
            temps[i] = cb.allocateLocal(typeKind(k));
            cb.storeLocal(typeKind(k), temps[i]);
        }
        for (int i = 1; i < values.size(); i++) {
            Ir.Kind k = function.results().get(i);
            cb.loadLocal(typeKind(k), temps[i]);
            cb.putstatic(self, "r" + i, desc(k));
        }
        Ir.Kind first = function.results().get(0);
        cb.loadLocal(typeKind(first), temps[0]);
        cb.return_(typeKind(first));
    }

    /**
     * {@code for v in int$from_to(from, to)}: the end and the step are computed once, before the
     * first iteration; assignments to the variable in the body do not change the iteration.
     */
    private void forRange(Ir.ForRange f) {
        boolean wide = f.var().kind() == Ir.Kind.LONG;
        TypeKind tk = wide ? TypeKind.LONG : TypeKind.INT;
        int counter = cb.allocateLocal(tk);
        int last = cb.allocateLocal(tk);
        expr(f.from());
        cb.storeLocal(tk, counter);
        expr(f.to());
        cb.storeLocal(tk, last);
        Label end = cb.newLabel();
        Label next = cb.newLabel();
        if (f.by() == null) {
            // the loop leaves before the increment when the counter reaches the end, so the
            // counter cannot overflow
            cb.loadLocal(tk, counter);
            cb.loadLocal(tk, last);
            compareGreater(wide, end);
            Label top = cb.newBoundLabel();
            cancelCheck();
            cb.loadLocal(tk, counter);
            store(f.var());
            loops.push(new Label[] { end, next });
            stmt(f.body());
            loops.pop();
            cb.labelBinding(next);
            cb.loadLocal(tk, counter);
            cb.loadLocal(tk, last);
            if (wide) {
                cb.lcmp();
                cb.ifeq(end);
                cb.loadLocal(tk, counter);
                cb.lconst_1();
                cb.ladd();
            } else {
                cb.if_icmpeq(end);
                cb.loadLocal(tk, counter);
                cb.iconst_1();
                cb.iadd();
            }
            cb.storeLocal(tk, counter);
            cb.goto_(top);
            cb.labelBinding(end);
            return;
        }
        // a general step: the next value is computed with 64 bits (or checked for wrapping
        // around with 64-bit int), and the loop stops when it passes the end
        int step = cb.allocateLocal(tk);
        expr(f.by());
        cb.storeLocal(tk, step);
        Label test = cb.newBoundLabel();
        // step > 0 ? counter <= last : step < 0 ? counter >= last : true
        Label positive = cb.newLabel();
        Label body = cb.newLabel();
        cb.loadLocal(tk, step);
        signum(wide);
        Label negative = cb.newLabel();
        cb.ifgt(positive);
        cb.loadLocal(tk, step);
        signum(wide);
        cb.iflt(negative);
        cb.goto_(body);
        cb.labelBinding(positive);
        cb.loadLocal(tk, counter);
        cb.loadLocal(tk, last);
        compareGreater(wide, end);
        cb.goto_(body);
        cb.labelBinding(negative);
        cb.loadLocal(tk, last);
        cb.loadLocal(tk, counter);
        compareGreater(wide, end);
        cb.labelBinding(body);
        cancelCheck();
        cb.loadLocal(tk, counter);
        store(f.var());
        loops.push(new Label[] { end, next });
        stmt(f.body());
        loops.pop();
        cb.labelBinding(next);
        if (wide) {
            // next = counter + step; stop if it wrapped around
            int n = cb.allocateLocal(TypeKind.LONG);
            cb.loadLocal(tk, counter);
            cb.loadLocal(tk, step);
            cb.ladd();
            cb.lstore(n);
            Label up = cb.newLabel();
            Label store = cb.newLabel();
            cb.loadLocal(tk, step);
            cb.lconst_0();
            cb.lcmp();
            cb.ifgt(up);
            cb.loadLocal(tk, step);
            cb.lconst_0();
            cb.lcmp();
            cb.ifeq(store);
            // step < 0: wrapped if next > counter
            cb.lload(n);
            cb.loadLocal(tk, counter);
            cb.lcmp();
            cb.ifgt(end);
            cb.goto_(store);
            cb.labelBinding(up);
            cb.lload(n);
            cb.loadLocal(tk, counter);
            cb.lcmp();
            cb.iflt(end);
            cb.labelBinding(store);
            cb.lload(n);
            cb.storeLocal(tk, counter);
        } else {
            // the next value as a long; past the range of int it has passed the end
            int n = cb.allocateLocal(TypeKind.LONG);
            cb.loadLocal(tk, counter);
            cb.i2l();
            cb.loadLocal(tk, step);
            cb.i2l();
            cb.ladd();
            cb.lstore(n);
            cb.lload(n);
            cb.l2i();
            cb.i2l();
            cb.lload(n);
            cb.lcmp();
            cb.ifne(end);
            cb.lload(n);
            cb.l2i();
            cb.storeLocal(tk, counter);
        }
        cb.goto_(test);
        cb.labelBinding(end);
    }

    /** Replaces the value on the stack by an int that has its sign. */
    private void signum(boolean wide) {
        if (wide) {
            cb.lconst_0();
            cb.lcmp();
        }
    }

    /** Jumps to {@code target} if the first value is greater than the second. */
    private void compareGreater(boolean wide, Label target) {
        if (wide) {
            cb.lcmp();
            cb.ifgt(target);
        } else {
            cb.if_icmpgt(target);
        }
    }

    private void multiAssign(Ir.MultiAssign m) {
        switch (m.call()) {
            case Ir.CallUser c -> {
                callUser(c);
                store(m.targets().get(0));
                String owner = program.classFor(c.callee());
                for (int i = 1; i < m.targets().size(); i++) {
                    cb.getstatic(ClassDesc.of(owner), "r" + i, desc(c.results().get(i)));
                    store(m.targets().get(i));
                }
            }
            case Ir.CallBuiltin c -> {
                callBuiltin(c);
                cb.checkcast(CD_Object.arrayType());
                for (int i = 0; i < m.targets().size(); i++) {
                    if (i < m.targets().size() - 1) {
                        cb.dup();
                    }
                    cb.loadConstant(i);
                    cb.aaload();
                    unbox(c.results().get(i));
                    store(m.targets().get(i));
                }
            }
            default -> throw new IllegalStateException("several values from " + m.call());
        }
    }

    // ---------------------------------------------------------------- variables

    private void store(Ir.Var v) {
        cb.storeLocal(typeKind(v.kind()), slot(v));
    }

    private void load(Ir.Var v) {
        cb.loadLocal(typeKind(v.kind()), slot(v));
    }

    private int slot(Ir.Var v) {
        Integer s = slots.get(v);
        if (s == null) {
            s = cb.allocateLocal(typeKind(v.kind()));
            slots.put(v, s);
        }
        return s;
    }

    private void zero(Ir.Kind kind) {
        switch (kind) {
            case INT, BOOL, CHAR -> cb.iconst_0();
            case LONG -> cb.lconst_0();
            case REAL -> cb.fconst_0();
            case REF -> cb.getstatic(CD_NULL, "NIL", CD_NULL);
        }
    }

    // ---------------------------------------------------------------- expressions

    /** Evaluates an expression and drops its value. */
    private void discard(Ir.Expr e) {
        switch (e) {
            case Ir.CallUser c -> {
                callUser(c);
                if (!c.results().isEmpty()) {
                    pop(c.results().get(0));
                }
            }
            case Ir.CallBuiltin c -> {
                callBuiltin(c);
                if (c.results().size() == 1) {
                    pop(c.results().get(0));
                } else if (c.results().size() > 1) {
                    cb.pop();
                }
            }
            default -> {
                expr(e);
                pop(e.kind());
            }
        }
    }

    private void pop(Ir.Kind kind) {
        if (kind.isWide()) {
            cb.pop2();
        } else {
            cb.pop();
        }
    }

    private void expr(Ir.Expr e) {
        switch (e) {
            case Ir.Const c -> constant(c);
            case Ir.Local l -> load(l.var());
            case Ir.CallUser c -> {
                if (c.results().isEmpty()) {
                    throw new IllegalStateException("the invocation of " + c.callee() + " has no value");
                }
                callUser(c);
            }
            case Ir.CallBuiltin c -> {
                callBuiltin(c);
                if (c.results().size() != 1) {
                    throw new IllegalStateException("the invocation of " + c.ref() + " has no single value");
                }
            }
            case Ir.Cand c -> {
                Label no = cb.newLabel();
                Label end = cb.newLabel();
                expr(c.left());
                cb.ifeq(no);
                expr(c.right());
                cb.goto_(end);
                cb.labelBinding(no);
                cb.iconst_0();
                cb.labelBinding(end);
            }
            case Ir.Cor c -> {
                Label yes = cb.newLabel();
                Label end = cb.newLabel();
                expr(c.left());
                cb.ifne(yes);
                expr(c.right());
                cb.goto_(end);
                cb.labelBinding(yes);
                cb.iconst_1();
                cb.labelBinding(end);
            }
            case Ir.Not n -> {
                expr(n.operand());
                cb.iconst_1();
                cb.ixor();
            }
        }
    }

    private void constant(Ir.Const c) {
        switch (c.kind()) {
            case INT -> cb.loadConstant((Integer) c.value());
            case LONG -> cb.loadConstant((Long) c.value());
            case BOOL -> cb.loadConstant((Boolean) c.value() ? 1 : 0);
            case CHAR -> cb.loadConstant((int) (Character) c.value());
            case REAL -> cb.loadConstant((Float) c.value());
            case REF -> {
                if (c.value() instanceof String s) {
                    cb.loadConstant(s);
                } else if (c.value() == org.clu.rt.CluNull.NIL) {
                    cb.getstatic(CD_NULL, "NIL", CD_NULL);
                } else {
                    throw new IllegalStateException("constant " + c.value());
                }
            }
        }
    }

    private void callUser(Ir.CallUser c) {
        Type.ApplyType signature = Lower.signature(c.callee());
        List<Ir.Kind> params = kinds(signature.args());
        List<Ir.Kind> results = kinds(signature.results());
        if (!params.equals(argKinds(c.args())) || !results.equals(c.results())) {
            throw new IllegalStateException("invocation of " + Lower.name(c.callee()) + " with " + argKinds(c.args())
                    + " -> " + c.results() + " for " + params + " -> " + results);
        }
        for (Ir.Expr a : c.args()) {
            expr(a);
        }
        String owner = program.classFor(c.callee());
        cb.invokestatic(ClassDesc.of(owner), c.callee().routine().name(), methodType(params, results));
    }

    private static List<Ir.Kind> argKinds(List<Ir.Expr> args) {
        List<Ir.Kind> list = new ArrayList<>();
        for (Ir.Expr a : args) {
            list.add(a.kind());
        }
        return list;
    }

    /**
     * Invokes an operation implemented in Java through the interpreter's object for it. The
     * arguments are boxed the interpreter's way; the result is left on the stack: unboxed if it
     * is a single value, an {@code Object[]} if there are several, nothing if there is none.
     */
    private void callBuiltin(Ir.CallBuiltin c) {
        int index = program.constant(c.ref());
        String field = constantFields.computeIfAbsent(index, i -> "c" + i);
        cb.getstatic(self, field, CD_ROUTINE);
        cb.loadConstant(c.args().size());
        cb.anewarray(CD_Object);
        for (int i = 0; i < c.args().size(); i++) {
            cb.dup();
            cb.loadConstant(i);
            expr(c.args().get(i));
            box(c.argKinds().get(i));
            cb.aastore();
        }
        cb.invokevirtual(CD_ROUTINE, "call", MethodTypeDesc.of(CD_Object, CD_Object.arrayType()));
        if (c.results().size() == 1) {
            unbox(c.results().get(0));
        } else if (c.results().isEmpty()) {
            cb.pop();
        }
    }

    /** Boxes a value the interpreter's way: int, bool, char and real as a {@code Long}. */
    private void box(Ir.Kind kind) {
        switch (kind) {
            case INT, BOOL, CHAR -> {
                cb.i2l();
                cb.invokestatic(CD_LONG_BOX, "valueOf", MethodTypeDesc.of(CD_LONG_BOX, CD_long));
            }
            case LONG -> cb.invokestatic(CD_LONG_BOX, "valueOf", MethodTypeDesc.of(CD_LONG_BOX, CD_long));
            case REAL -> {
                cb.invokestatic(CD_REALS, "bits", MethodTypeDesc.of(CD_long, CD_float));
                cb.invokestatic(CD_LONG_BOX, "valueOf", MethodTypeDesc.of(CD_LONG_BOX, CD_long));
            }
            case REF -> {
                // as it is
            }
        }
    }

    /** Unboxes a value boxed the interpreter's way. */
    private void unbox(Ir.Kind kind) {
        if (kind == Ir.Kind.REF) {
            return;
        }
        cb.checkcast(CD_LONG_BOX);
        cb.invokevirtual(CD_LONG_BOX, "longValue", MethodTypeDesc.of(CD_long));
        switch (kind) {
            case INT, BOOL -> cb.l2i();
            case CHAR -> {
                cb.l2i();
                cb.i2c();
            }
            case REAL -> cb.invokestatic(CD_REALS, "of", MethodTypeDesc.of(CD_float, CD_long));
            default -> {
                // a long already
            }
        }
    }
}
