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
import java.lang.classfile.Opcode;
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
import org.clu.ir.Uses;
import org.clu.sema.Type;

/**
 * Generates the class of one routine instance from its intermediate representation.
 *
 * <p>The class has one public static method with the routine's name. Its first result is the
 * method's result; further results go to the static fields {@code r1}, {@code r2}, ... of the
 * class, which the caller reads right after the invocation. Operations implemented in Java that
 * the generator does not translate inline are invoked through the interpreter's objects for them,
 * which the class fetches from its loader when it is initialized.
 *
 * <p>Signals: a routine that signals stores the exception in the static field {@code pending}
 * of the program's class {@code clu.Sig} and returns; after invoking a routine that can signal,
 * the caller tests that field. Inside a method, an exception travels as a thrown
 * {@link org.clu.rt.CluSignal} from where it arises to the handler of the innermost except or
 * resignal statement around it, through the exception table; the JIT compiler turns such a
 * throw into a jump. Operations implemented in Java throw their exceptions the same way.
 */
final class Gen {

    static final ClassDesc CD_STRING = ClassDesc.of("java.lang.String");
    static final ClassDesc CD_LONG_BOX = ClassDesc.of("java.lang.Long");
    static final ClassDesc CD_ROUTINE = ClassDesc.of("org.clu.rt.CluRoutine");
    static final ClassDesc CD_SIGNAL = ClassDesc.of("org.clu.rt.CluSignal");
    static final ClassDesc CD_NULL = ClassDesc.of("org.clu.rt.CluNull");
    static final ClassDesc CD_REALS = ClassDesc.of("org.clu.rt.Reals");
    static final ClassDesc CD_LOADER = ClassDesc.of("org.clu.jvm.CluLoader");
    static final ClassDesc CD_CANCELLED = ClassDesc.of("org.clu.rt.Cancelled");
    static final ClassDesc CD_STACK_OVERFLOW = ClassDesc.of("java.lang.StackOverflowError");
    static final ClassDesc CD_ARITHMETIC = ClassDesc.of("java.lang.ArithmeticException");
    static final ClassDesc CD_MATH = ClassDesc.of("java.lang.Math");
    static final ClassDesc CD_INTEGER = ClassDesc.of("java.lang.Integer");
    static final ClassDesc CD_INTS = ClassDesc.of("org.clu.rt.Ints");
    static final ClassDesc CD_STRINGS = ClassDesc.of("org.clu.rt.Strings");
    static final ClassDesc CD_STREAM = ClassDesc.of("org.clu.rt.CluStream");
    static final ClassDesc CD_CLASS = ClassDesc.of("java.lang.Class");
    static final ClassDesc CD_ARRAY = ClassDesc.of("org.clu.rt.CluArray");
    static final ClassDesc CD_SEQ = ClassDesc.of("org.clu.rt.CluSeq");
    static final ClassDesc CD_RECORD = ClassDesc.of("org.clu.rt.CluRecord");
    static final ClassDesc CD_ONEOF = ClassDesc.of("org.clu.rt.CluOneof");
    static final ClassDesc CD_ARRAY_OPS = ClassDesc.of("org.clu.rt.ArrayOps");
    static final ClassDesc CD_CLASS_LOADER = ClassDesc.of("java.lang.ClassLoader");
    /** The class of a program that holds its pending exception. */
    static final String SIG_CLASS = "clu.Sig";
    static final ClassDesc CD_SIG = ClassDesc.of(SIG_CLASS);
    static final String ENV_CLASS = "clu.Env";
    static final ClassDesc CD_ENV = ClassDesc.of(ENV_CLASS);
    static final ClassDesc CD_WORLD = ClassDesc.of("org.clu.rt.World");

    /** What the generated class is for. */
    private enum Mode {
        /** a procedure: one static method */
        ROUTINE,
        /** an iterator specialized to one body class: one static method that returns a status */
        CLONE,
        /** the body of a for statement over an iterator: an object with the method {@code yield} */
        BODY,
        /** the home of own variables: their fields and the method {@code init}, which runs once */
        HOLDER
    }

    /*
     * The status that the method yield of a body returns to the iterator, which returns it at
     * once to the for statement unless it is CONTINUE. An iterator returns CONTINUE when it ends.
     */
    /** Go on with the next iteration. */
    static final int CONTINUE = 0;
    /** The body executed {@code break}. */
    static final int BREAK = 1;
    /** The body executed {@code return}; the values are in the fields {@code rv0}, ... */
    static final int RETURN = 2;
    /** An exception left the body; it is in the field {@code sig}, to be thrown at the for statement. */
    static final int THROW = 3;
    /**
     * The body yielded to the body of the loop over its own iterator, which returned the
     * status in the field {@code ps}: the iterator returns that status.
     */
    static final int PROPAGATE = 4;
    /** The body executed {@code signal}: the routine ends with the exception in the field {@code sig}. */
    static final int SIGNAL = 5;

    private final JvmProgram program;
    private final Mode mode;
    private final Ir.Function function;
    private final ClassDesc self;
    /** CLONE: the class of the body the iterator yields to. */
    private final ClassDesc bodyType;
    /** CLONE: the name of that class. */
    private final String bodyClass;
    /** CLONE: the slot of the body argument. */
    private int bodySlot;
    /** BODY: the body class. */
    private final JvmProgram.BodySpec body;
    /** The routine value whose class this is, or {@code null}. */
    private final Ir.RoutineValue value;
    /** HOLDER: the own variables and their initialization. */
    private final Lower.Owns owns;
    /** The constants the class uses: the field name of each constant number. */
    private final Map<Integer, String> constantFields = new LinkedHashMap<>();
    private final Map<Ir.Var, Integer> slots = new IdentityHashMap<>();
    /** The targets of {@code break} and {@code continue} of the enclosing loops, innermost first. */
    private final Deque<Label[]> loops = new ArrayDeque<>();
    /**
     * Where {@code signal failure(...)} throws the pending exception: outside every handler of
     * the routine, which must not handle it; {@code null} until it is needed.
     */
    private Label failureExit;
    private CodeBuilder cb;

    /** A generator for the class of a procedure instance. */
    Gen(JvmProgram program, Ir.Function function, String className) {
        this(program, Mode.ROUTINE, function, className, null, null, null, null);
    }

    /** A generator for an iterator instance specialized to the body class {@code bodyClass}. */
    Gen(JvmProgram program, Ir.Function iterator, String className, String bodyClass) {
        this(program, Mode.CLONE, iterator, className, bodyClass, null, null, null);
    }

    /** A generator for the body class of a for statement over an iterator. */
    Gen(JvmProgram program, JvmProgram.BodySpec body, String className) {
        this(program, Mode.BODY, body.owner(), className, null, body, null, null);
    }

    /** A generator for the home of own variables. */
    Gen(JvmProgram program, Lower.Owns owns, String className) {
        this(program, Mode.HOLDER, owns.init(), className, null, null, null, owns);
    }

    /**
     * A generator for the class of a routine value. The method of an iterator value takes any
     * body that extends the base class for the kinds of its values.
     */
    Gen(JvmProgram program, Ir.RoutineValue value, String className) {
        this(program, value.wrapper().isIter() ? Mode.CLONE : Mode.ROUTINE, value.wrapper(), className,
                value.wrapper().isIter() ? program.base(value.wrapper().yields()) : null, null, value, null);
    }

    private Gen(JvmProgram program, Mode mode, Ir.Function function, String className, String bodyClass,
            JvmProgram.BodySpec body, Ir.RoutineValue value, Lower.Owns owns) {
        this.program = program;
        this.mode = mode;
        this.function = function;
        this.self = ClassDesc.of(className);
        this.bodyClass = bodyClass;
        this.bodyType = bodyClass == null ? null : ClassDesc.of(bodyClass);
        this.body = body;
        this.value = value;
        this.owns = owns;
    }

    /** An abstract base class of body classes: a constructor and the abstract method {@code yield}. */
    static byte[] baseClass(JvmProgram program, String className, List<Ir.Kind> kinds) {
        ClassDesc self = ClassDesc.of(className);
        return program.classFile().build(self, clb -> {
            clb.withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_ABSTRACT | ClassFile.ACC_SUPER);
            clb.withMethodBody("<init>", MethodTypeDesc.of(CD_void), ClassFile.ACC_PROTECTED, b -> {
                b.aload(0);
                b.invokespecial(CD_Object, "<init>", MethodTypeDesc.of(CD_void));
                b.return_();
            });
            clb.withMethod("yield", methodType(kinds, List.of(Ir.Kind.INT)),
                    ClassFile.ACC_PUBLIC | ClassFile.ACC_ABSTRACT, mb -> {
                    });
        });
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

    /** The class {@code clu.Sig} of a program: one static field {@code pending}. */
    static byte[] signalClass() {
        return ClassFile.of().build(CD_SIG, clb -> {
            clb.withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_FINAL | ClassFile.ACC_SUPER);
            clb.withField("pending", CD_SIGNAL, ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC);
        });
    }

    /** The class {@code clu.Env} of a program: one static field {@code world}, its environment. */
    static byte[] envClass() {
        return ClassFile.of().build(CD_ENV, clb -> {
            clb.withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_FINAL | ClassFile.ACC_SUPER);
            clb.withField("world", CD_WORLD, ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC);
        });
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
        if (mode == Mode.BODY) {
            return generateBody();
        }
        if (mode == Mode.HOLDER) {
            return generateHolder();
        }
        if (value != null) {
            return generateValue();
        }
        List<Ir.Kind> params = new ArrayList<>();
        for (Ir.Var v : function.params()) {
            params.add(v.kind());
        }
        MethodTypeDesc type = mode == Mode.CLONE ? cloneType(params, bodyType)
                : methodType(params, function.results());
        String methodName = function.instance() != null ? function.instance().routine().name() : GENERIC_METHOD;
        // the method is generated first: it decides which constants the class needs
        return program.classFile().build(self, clb -> {
            clb.withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_FINAL | ClassFile.ACC_SUPER);
            clb.with(java.lang.classfile.attribute.SourceFileAttribute.of(sourceFileName()));
            clb.withMethodBody(methodName, type, ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, b -> {
                start(b);
                body(params.size());
            });
            for (int i = 1; i < function.results().size(); i++) {
                clb.withField("r" + i, desc(function.results().get(i)), ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC);
            }
            constants(clb, null);
        });
    }

    /**
     * The home of own variables: a static field for each, the flag {@code ready} and the method
     * {@code init}, which initializes the variables the first time it runs. The home of the own
     * variables of a routine first initializes those of its cluster.
     */
    private byte[] generateHolder() {
        String clusterHolder = program.clusterHolder(owns.holder());
        return program.classFile().build(self, clb -> {
            clb.withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_FINAL | ClassFile.ACC_SUPER);
            clb.with(java.lang.classfile.attribute.SourceFileAttribute.of(sourceFileName()));
            for (Ir.Var v : owns.vars()) {
                clb.withField(v.own().field(), desc(v.kind()), ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC);
            }
            clb.withField("ready", CD_boolean, ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC);
            clb.withMethodBody("init", MethodTypeDesc.of(CD_void), ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, b -> {
                start(b);
                Label go = b.newLabel();
                b.getstatic(self, "ready", CD_boolean);
                b.ifeq(go);
                b.return_();
                b.labelBinding(go);
                b.iconst_1();
                b.putstatic(self, "ready", CD_boolean);
                if (clusterHolder != null) {
                    b.invokestatic(ClassDesc.of(clusterHolder), "init", MethodTypeDesc.of(CD_void));
                }
                body(0);
            });
            constants(clb, null);
        });
    }

    /**
     * The class of a routine value: it implements the interface for the kinds of the routine,
     * and its one object is in the field {@code INSTANCE}.
     */
    private byte[] generateValue() {
        boolean iter = function.isIter();
        List<Ir.Kind> params = function.params().stream().map(Ir.Var::kind).toList();
        List<Ir.Kind> results = iter ? function.yields() : function.results();
        ClassDesc iface = ClassDesc.of(program.iface(iter, params, results));
        MethodTypeDesc type = program.valueMethodType(iter, params, results);
        return program.classFile().build(self, clb -> {
            clb.withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_FINAL | ClassFile.ACC_SUPER);
            clb.withInterfaceSymbols(iface);
            clb.with(java.lang.classfile.attribute.SourceFileAttribute.of(sourceFileName()));
            clb.withField("INSTANCE", self, ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC | ClassFile.ACC_FINAL);
            clb.withMethodBody("<init>", MethodTypeDesc.of(CD_void), ClassFile.ACC_PRIVATE, b -> {
                b.aload(0);
                b.invokespecial(CD_Object, "<init>", MethodTypeDesc.of(CD_void));
                b.return_();
            });
            clb.withMethodBody(iter ? "iter" : "call", type, ClassFile.ACC_PUBLIC | ClassFile.ACC_FINAL, b -> {
                start(b);
                body(params.size());
            });
            constants(clb, b -> {
                b.new_(self);
                b.dup();
                b.invokespecial(self, "<init>", MethodTypeDesc.of(CD_void));
                b.putstatic(self, "INSTANCE", self);
            });
        });
    }

    /** The interface of routine values of some kinds: one abstract method {@code call} or {@code iter}. */
    static byte[] interfaceClass(JvmProgram program, String className, boolean iter, List<Ir.Kind> params,
            List<Ir.Kind> results) {
        ClassDesc self = ClassDesc.of(className);
        MethodTypeDesc type = program.valueMethodType(iter, params, results);
        return program.classFile().build(self, clb -> {
            clb.withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_INTERFACE | ClassFile.ACC_ABSTRACT);
            clb.withMethod(iter ? "iter" : "call", type, ClassFile.ACC_PUBLIC | ClassFile.ACC_ABSTRACT, mb -> {
            });
        });
    }

    /** The method type of an iterator specialized to a body class: its arguments, then the body. */
    static MethodTypeDesc cloneType(List<Ir.Kind> args, ClassDesc body) {
        ClassDesc[] params = new ClassDesc[args.size() + 1];
        for (int i = 0; i < args.size(); i++) {
            params[i] = desc(args.get(i));
        }
        params[args.size()] = body;
        return MethodTypeDesc.of(CD_int, params);
    }

    /**
     * The class of the body of a for statement: the shared variables of the routine, the body
     * of the enclosing loop if it yields to it, the exception or values it leaves the loop with,
     * and the method {@code yield}, which runs the body once with the values of the iterator.
     */
    private byte[] generateBody() {
        MethodTypeDesc type = methodType(body.yields(), List.of(Ir.Kind.INT));
        ClassDesc base = ClassDesc.of(body.base());
        return program.classFile().build(self, clb -> {
            clb.withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_FINAL | ClassFile.ACC_SUPER);
            clb.withSuperclass(base);
            clb.with(java.lang.classfile.attribute.SourceFileAttribute.of(sourceFileName()));
            clb.withMethodBody("<init>", MethodTypeDesc.of(CD_void), ClassFile.ACC_PUBLIC, b -> {
                b.aload(0);
                b.invokespecial(base, "<init>", MethodTypeDesc.of(CD_void));
                b.return_();
            });
            clb.withMethodBody("yield", type, ClassFile.ACC_PUBLIC | ClassFile.ACC_FINAL, b -> {
                start(b);
                body(body.yields().size());
            });
            for (Ir.Var v : body.shared()) {
                clb.withField(body.field(v), desc(v.kind()), ClassFile.ACC_PUBLIC);
            }
            if (body.hasUp()) {
                clb.withField("up", CD_Object, ClassFile.ACC_PUBLIC);
            }
            clb.withField("sig", CD_SIGNAL, ClassFile.ACC_PUBLIC);
            clb.withField("ps", CD_int, ClassFile.ACC_PUBLIC);
            for (int i = 0; i < function.results().size(); i++) {
                clb.withField("rv" + i, desc(function.results().get(i)), ClassFile.ACC_PUBLIC);
            }
            constants(clb, null);
        });
    }

    /**
     * Starts the code of the method. The class-file library runs the code of a method a second
     * time with a new builder when a jump turns out to be too long for its instruction, so no
     * state of an earlier run may survive.
     */
    private void start(CodeBuilder b) {
        cb = b;
        slots.clear();
        loops.clear();
        failureExit = null;
    }

    /**
     * The fields of the constants of the class and the initializer that sets them.
     *
     * @param more more code for the initializer, or {@code null}
     */
    private void constants(java.lang.classfile.ClassBuilder clb, java.util.function.Consumer<CodeBuilder> more) {
            for (String field : constantFields.values()) {
                clb.withField(field, CD_ROUTINE, ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC | ClassFile.ACC_FINAL);
            }
            if (!constantFields.isEmpty() || more != null) {
                clb.withMethodBody("<clinit>", MethodTypeDesc.of(CD_void), ClassFile.ACC_STATIC, b -> {
                    if (more != null) {
                        more.accept(b);
                    }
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
    }

    private String sourceFileName() {
        String name = function.source().name();
        int slash = Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\'));
        return slash >= 0 ? name.substring(slash + 1) : name;
    }

    // ---------------------------------------------------------------- method body

    private void body(int paramCount) {
        if (mode == Mode.BODY) {
            bodyMethod();
            return;
        }
        Label start = cb.newLabel();
        Label end = cb.newLabel();
        for (int i = 0; i < paramCount; i++) {
            slots.put(function.params().get(i), cb.parameterSlot(i));
        }
        if (mode == Mode.CLONE) {
            bodySlot = cb.parameterSlot(paramCount);
        }
        // every other variable starts as zero or nil: the verifier demands that locals are
        // assigned before use, and the interpreter gives an unassigned variable that value too
        List<Ir.Var> locals = new ArrayList<>();
        collect(function.body(), locals);
        for (Ir.Var v : locals) {
            if (!slots.containsKey(v) && v.own() == null) {
                int slot = cb.allocateLocal(typeKind(v.kind()));
                slots.put(v, slot);
                zero(v.kind());
                store(v);
            }
        }
        cb.labelBinding(start);
        if (mode != Mode.HOLDER && value == null && function.instance() != null) {
            // the first invocation initializes the own variables of the routine and its cluster
            String holder = program.entryHolder(function.instance());
            if (holder != null) {
                Label ready = cb.newLabel();
                cb.getstatic(ClassDesc.of(holder), "ready", CD_boolean);
                cb.ifne(ready);
                cb.invokestatic(ClassDesc.of(holder), "init", MethodTypeDesc.of(CD_void));
                cb.labelBinding(ready);
            }
        }
        if (program.options().cancellable()) {
            cb.invokestatic(CD_CANCELLED, "check", MethodTypeDesc.of(CD_void));
        }
        stmt(function.body());
        if (mode == Mode.CLONE) {
            // the iterator ends
            cb.iconst_0();
            cb.ireturn();
        } else if (function.results().isEmpty()) {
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
        // the exact arithmetic of int throws this exception for overflow
        Label arithmetic = cb.newBoundLabel();
        cb.pop();
        failure("overflow");
        cb.exceptionCatch(start, end, signal, CD_SIGNAL);
        cb.exceptionCatch(start, end, overflow, CD_STACK_OVERFLOW);
        cb.exceptionCatch(start, end, arithmetic, CD_ARITHMETIC);
        if (failureExit != null) {
            cb.labelBinding(failureExit);
            takePending();
            cb.athrow();
        }
        for (var e : slots.entrySet()) {
            cb.localVariable(e.getValue(), e.getKey().name(), desc(e.getKey().kind()), start, end);
        }
    }

    /**
     * The method {@code yield} of a body class. It copies the shared variables from the fields
     * into locals, assigns the values of the iterator to the loop variables and runs the body.
     * Every way out copies the locals back and returns a status; an exception that leaves the
     * body is kept in the field {@code sig}, because the handlers of the iterator must not see
     * it.
     */
    private void bodyMethod() {
        Ir.ForIter site = body.site();
        for (Ir.Var v : body.shared()) {
            int slot = cb.allocateLocal(typeKind(v.kind()));
            slots.put(v, slot);
            cb.aload(0);
            cb.getfield(self, body.field(v), desc(v.kind()));
            store(v);
        }
        for (int i = 0; i < site.vars().size(); i++) {
            Ir.Var v = site.vars().get(i);
            cb.loadLocal(typeKind(v.kind()), cb.parameterSlot(i));
            store(v);
        }
        for (Ir.Var v : Uses.count(site.body()).keySet()) {
            if (!slots.containsKey(v)) {
                slots.put(v, cb.allocateLocal(typeKind(v.kind())));
                zero(v.kind());
                store(v);
            }
        }
        Label start = cb.newBoundLabel();
        // an empty range is not allowed in the exception table
        cb.nop();
        Label breakExit = cb.newLabel();
        Label continueExit = cb.newLabel();
        loops.push(new Label[] { breakExit, continueExit });
        stmt(site.body());
        loops.pop();
        Label end = cb.newBoundLabel();
        exitBody(CONTINUE);
        cb.labelBinding(breakExit);
        exitBody(BREAK);
        cb.labelBinding(continueExit);
        exitBody(CONTINUE);
        // an exception that leaves the body goes to the for statement
        Label signal = cb.newBoundLabel();
        Label keep = cb.newLabel();
        cb.goto_(keep);
        Label overflow = cb.newBoundLabel();
        cb.pop();
        cb.loadConstant("stack overflow");
        cb.invokestatic(CD_SIGNAL, "failure", MethodTypeDesc.of(CD_SIGNAL, CD_STRING));
        cb.goto_(keep);
        Label arithmetic = cb.newBoundLabel();
        cb.pop();
        cb.new_(CD_SIGNAL);
        cb.dup();
        cb.loadConstant("overflow");
        cb.invokespecial(CD_SIGNAL, "<init>", MethodTypeDesc.of(CD_void, CD_STRING));
        cb.labelBinding(keep);
        cb.aload(0);
        cb.swap();
        cb.putfield(self, "sig", CD_SIGNAL);
        exitBody(THROW);
        cb.exceptionCatch(start, end, signal, CD_SIGNAL);
        cb.exceptionCatch(start, end, overflow, CD_STACK_OVERFLOW);
        cb.exceptionCatch(start, end, arithmetic, CD_ARITHMETIC);
        for (var e : slots.entrySet()) {
            cb.localVariable(e.getValue(), e.getKey().name(), desc(e.getKey().kind()), start, end);
        }
    }

    /** Leaves the method yield of a body: copies the shared variables back and returns a status. */
    private void exitBody(int status) {
        for (Ir.Var v : body.shared()) {
            cb.aload(0);
            load(v);
            cb.putfield(self, body.field(v), desc(v.kind()));
        }
        cb.loadConstant(status);
        cb.ireturn();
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
            case Ir.ForChars f -> {
                out.add(f.var());
                collect(f.body(), out);
            }
            case Ir.Except x -> {
                collect(x.body(), out);
                for (Ir.Handler h : x.handlers()) {
                    out.addAll(h.variables());
                    collect(h.body(), out);
                }
                if (x.othersVar() != null) {
                    out.add(x.othersVar());
                }
                if (x.others() != null) {
                    collect(x.others(), out);
                }
            }
            case Ir.Resignal r -> collect(r.body(), out);
            case Ir.ForElements f -> {
                out.add(f.var());
                collect(f.body(), out);
            }
            case Ir.TagCase t -> {
                for (Ir.TagArm arm : t.arms()) {
                    if (arm.variable() != null) {
                        out.add(arm.variable());
                    }
                    collect(arm.body(), out);
                }
                if (t.others() != null) {
                    collect(t.others(), out);
                }
            }
            case Ir.ForIter f -> {
                out.addAll(f.vars());
                collect(f.body(), out);
            }
            case Ir.Yield y -> {
                // assigns nothing
            }
            case Ir.Signal g -> {
                // assigns nothing
            }
            case Ir.Exit x -> {
                // assigns nothing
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
                    branch(i.tests().get(k), false, next);
                    stmt(i.bodies().get(k));
                    if (k < i.tests().size() - 1 || i.otherwise() != null) {
                        cb.goto_(end);
                    }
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
                branch(w.test(), false, end);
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
            case Ir.ForChars f -> {
                line(f);
                forChars(f);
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
            case Ir.Signal g -> {
                line(g);
                signal(g);
            }
            case Ir.Exit x -> {
                line(x);
                // the exception goes to the handler of the innermost statement around it that
                // handles its name
                newSignal(x.name(), x.values());
                cb.athrow();
            }
            case Ir.Except x -> {
                line(x);
                except(x);
            }
            case Ir.Resignal r -> {
                line(r);
                resignal(r);
            }
            case Ir.ForElements f -> {
                line(f);
                forElements(f);
            }
            case Ir.TagCase t -> {
                line(t);
                tagCase(t);
            }
            case Ir.ForIter f -> {
                line(f);
                forIter(f);
            }
            case Ir.Yield y -> {
                line(y);
                yieldStmt(y);
            }
        }
    }

    // ---------------------------------------------------------------- signals

    /** Creates a {@code CluSignal} with the given name and boxed values and leaves it on the stack. */
    private void newSignal(String name, List<Ir.Expr> values) {
        cb.new_(CD_SIGNAL);
        cb.dup();
        cb.loadConstant(name);
        cb.loadConstant(values.size());
        cb.anewarray(CD_Object);
        for (int i = 0; i < values.size(); i++) {
            cb.dup();
            cb.loadConstant(i);
            expr(values.get(i));
            box(values.get(i).kind());
            cb.aastore();
        }
        cb.invokespecial(CD_SIGNAL, "<init>", MethodTypeDesc.of(CD_void, CD_STRING, CD_Object.arrayType()));
    }

    /** Leaves the pending exception on the stack and clears it. */
    private void takePending() {
        cb.getstatic(CD_SIG, "pending", CD_SIGNAL);
        cb.aconst_null();
        cb.putstatic(CD_SIG, "pending", CD_SIGNAL);
    }

    /** Ends the routine with the exception on the stack: it becomes the pending exception. */
    private void returnSignal() {
        if (mode == Mode.BODY) {
            cb.aload(0);
            cb.swap();
            cb.putfield(self, "sig", CD_SIGNAL);
            exitBody(SIGNAL);
            return;
        }
        cb.putstatic(CD_SIG, "pending", CD_SIGNAL);
        if (mode == Mode.CLONE) {
            cb.iconst_0();
            cb.ireturn();
        } else if (function.results().isEmpty()) {
            cb.return_();
        } else if (packsResults()) {
            cb.aconst_null();
            cb.areturn();
        } else {
            Ir.Kind k = function.results().get(0);
            zero(k);
            cb.return_(typeKind(k));
        }
    }

    /** Whether the method returns its results in an array: a procedure value with several results. */
    private boolean packsResults() {
        return value != null && function.results().size() > 1;
    }

    /**
     * {@code signal name(values)}. A failure is a real Java exception, thrown outside the
     * handlers of the routine; any other exception becomes pending and the routine returns.
     */
    private void signal(Ir.Signal g) {
        newSignal(g.name(), g.values());
        if (g.name().equals("failure") && mode != Mode.BODY) {
            cb.putstatic(CD_SIG, "pending", CD_SIGNAL);
            if (failureExit == null) {
                failureExit = cb.newLabel();
            }
            cb.goto_(failureExit);
        } else {
            returnSignal();
        }
    }

    /**
     * Generates a statement protected by a handler. The handler code starts with the exception
     * on the stack; an overflow of the exact arithmetic arrives as an {@code ArithmeticException}
     * and is replaced by the exception {@code overflow}. Handlers of statements inside the body
     * come first in the exception table, because their statements are generated first.
     *
     * @return the label of the code after the statement, not yet bound; the handler code
     *         continues at the current position
     */
    private Label protect(Ir.Stmt body) {
        Label start = cb.newBoundLabel();
        // an empty range is not allowed in the exception table
        cb.nop();
        stmt(body);
        Label end = cb.newBoundLabel();
        Label join = cb.newLabel();
        cb.goto_(join);
        Label arithmetic = cb.newBoundLabel();
        cb.pop();
        cb.new_(CD_SIGNAL);
        cb.dup();
        cb.loadConstant("overflow");
        cb.invokespecial(CD_SIGNAL, "<init>", MethodTypeDesc.of(CD_void, CD_STRING));
        Label handler = cb.newBoundLabel();
        cb.exceptionCatch(start, end, handler, CD_SIGNAL);
        cb.exceptionCatch(start, end, arithmetic, CD_ARITHMETIC);
        return join;
    }

    /** Jumps to {@code target} if the exception in the local {@code slot} has the name {@code name}. */
    private void ifName(int slot, String name, Label target) {
        cb.aload(slot);
        cb.getfield(CD_SIGNAL, "name", CD_STRING);
        cb.loadConstant(name);
        cb.invokevirtual(CD_STRING, "equals", MethodTypeDesc.of(CD_boolean, CD_Object));
        cb.ifne(target);
    }

    private void except(Ir.Except x) {
        Label join = protect(x.body());
        int exception = cb.allocateLocal(TypeKind.REFERENCE);
        cb.astore(exception);
        Label[] arms = new Label[x.handlers().size()];
        for (int i = 0; i < arms.length; i++) {
            arms[i] = cb.newLabel();
            for (String name : x.handlers().get(i).names()) {
                ifName(exception, name, arms[i]);
            }
        }
        if (x.others() != null) {
            if (x.othersVar() != null) {
                cb.aload(exception);
                cb.getfield(CD_SIGNAL, "name", CD_STRING);
                store(x.othersVar());
            }
            stmt(x.others());
            cb.goto_(join);
        } else {
            cb.aload(exception);
            cb.athrow();
        }
        for (int i = 0; i < arms.length; i++) {
            Ir.Handler h = x.handlers().get(i);
            cb.labelBinding(arms[i]);
            if (!h.anyArguments()) {
                List<Ir.Var> vars = h.variables();
                cb.aload(exception);
                cb.loadConstant(vars.size());
                cb.invokevirtual(CD_SIGNAL, "results", MethodTypeDesc.of(CD_Object.arrayType(), CD_int));
                for (int k = 0; k < vars.size(); k++) {
                    cb.dup();
                    cb.loadConstant(k);
                    cb.aaload();
                    unbox(vars.get(k).kind());
                    store(vars.get(k));
                }
                cb.pop();
            }
            stmt(h.body());
            cb.goto_(join);
        }
        cb.labelBinding(join);
    }

    private void resignal(Ir.Resignal r) {
        Label join = protect(r.body());
        int exception = cb.allocateLocal(TypeKind.REFERENCE);
        cb.astore(exception);
        Label match = cb.newLabel();
        for (String name : r.names()) {
            ifName(exception, name, match);
        }
        cb.aload(exception);
        cb.athrow();
        cb.labelBinding(match);
        cb.aload(exception);
        returnSignal();
        cb.labelBinding(join);
    }

    private void cancelCheck() {
        if (program.options().cancellable()) {
            cb.invokestatic(CD_CANCELLED, "check", MethodTypeDesc.of(CD_void));
        }
    }

    private void ret(Ir.Return r) {
        List<Ir.Expr> values = r.values();
        if (mode == Mode.CLONE) {
            // the iterator ends
            cb.iconst_0();
            cb.ireturn();
            return;
        }
        if (mode == Mode.BODY) {
            if (values.isEmpty() && !function.results().isEmpty()) {
                failure("no return values");
                return;
            }
            int[] temps = new int[values.size()];
            for (int i = 0; i < values.size(); i++) {
                Ir.Kind k = function.results().get(i);
                expr(values.get(i));
                temps[i] = cb.allocateLocal(typeKind(k));
                cb.storeLocal(typeKind(k), temps[i]);
            }
            for (int i = 0; i < values.size(); i++) {
                Ir.Kind k = function.results().get(i);
                cb.aload(0);
                cb.loadLocal(typeKind(k), temps[i]);
                cb.putfield(self, "rv" + i, desc(k));
            }
            exitBody(RETURN);
            return;
        }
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
        if (packsResults()) {
            cb.loadConstant(values.size());
            cb.anewarray(CD_Object);
            for (int i = 0; i < values.size(); i++) {
                cb.dup();
                cb.loadConstant(i);
                expr(values.get(i));
                box(function.results().get(i));
                cb.aastore();
            }
            cb.areturn();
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

    /** {@code for c: char in string$chars(s)}: a counted loop over the characters. */
    private void forChars(Ir.ForChars f) {
        int string = cb.allocateLocal(TypeKind.REFERENCE);
        int length = cb.allocateLocal(TypeKind.INT);
        int i = cb.allocateLocal(TypeKind.INT);
        string(f.string());
        cb.dup();
        cb.astore(string);
        cb.invokevirtual(CD_STRING, "length", MethodTypeDesc.of(CD_int));
        cb.istore(length);
        cb.iconst_0();
        cb.istore(i);
        Label top = cb.newBoundLabel();
        Label next = cb.newLabel();
        Label end = cb.newLabel();
        cb.iload(i);
        cb.iload(length);
        cb.if_icmpge(end);
        cancelCheck();
        cb.aload(string);
        cb.iload(i);
        cb.invokevirtual(CD_STRING, "charAt", MethodTypeDesc.of(CD_char, CD_int));
        store(f.var());
        loops.push(new Label[] { end, next });
        stmt(f.body());
        loops.pop();
        cb.labelBinding(next);
        cb.iinc(i, 1);
        cb.goto_(top);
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
            case Ir.CallStatic c -> {
                callStatic(c);
                for (int i = 0; i < m.targets().size(); i++) {
                    if (i < m.targets().size() - 1) {
                        cb.dup();
                    }
                    cb.loadConstant(i);
                    cb.laload();
                    fromLong(c.results().get(i));
                    store(m.targets().get(i));
                }
            }
            case Ir.CallValue c -> {
                callValue(c);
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
        if (v.own() != null) {
            cb.putstatic(ClassDesc.of(program.holder(v.own().holder())), v.own().field(), desc(v.kind()));
            return;
        }
        cb.storeLocal(typeKind(v.kind()), slot(v));
    }

    private void load(Ir.Var v) {
        if (v.own() != null) {
            cb.getstatic(ClassDesc.of(program.holder(v.own().holder())), v.own().field(), desc(v.kind()));
            return;
        }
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
            case Ir.CallValue c -> {
                callValue(c);
                if (c.results().size() == 1) {
                    pop(c.results().get(0));
                } else if (c.results().size() > 1) {
                    cb.pop();
                }
            }
            case Ir.CallStatic c -> {
                callStatic(c);
                if (c.results().size() == 1) {
                    pop(c.results().get(0));
                } else if (c.results().size() > 1) {
                    cb.pop();
                }
            }
            case Ir.CallGeneric c -> {
                callGeneric(c);
                if (!c.results().isEmpty()) {
                    pop(c.results().get(0));
                }
            }
            case Ir.Prim p when p.kind() == null -> prim(p);
            case Ir.Agg a when a.kind() == null -> agg(a);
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
            case Ir.CallStatic c -> {
                if (c.results().size() != 1) {
                    throw new IllegalStateException(c.owner() + "." + c.method() + " has no single value");
                }
                callStatic(c);
            }
            case Ir.CallGeneric c -> {
                if (c.results().size() != 1) {
                    throw new IllegalStateException("the invocation of " + c.op() + " has no value");
                }
                callGeneric(c);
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
            case Ir.Prim p -> {
                if (p.kind() == null) {
                    throw new IllegalStateException(p.op() + " has no value");
                }
                prim(p);
            }
            case Ir.Agg a -> {
                if (a.kind() == null) {
                    throw new IllegalStateException(a.op() + " has no value");
                }
                agg(a);
            }
            case Ir.NewArray a -> newArray(a);
            case Ir.NewSeq q -> newSeq(q);
            case Ir.NewRecord r -> newRecord(r);
            case Ir.CallValue c -> {
                if (c.results().size() != 1) {
                    throw new IllegalStateException("the invocation of a procedure value has no single value");
                }
                callValue(c);
            }
            case Ir.RoutineValue v -> {
                ClassDesc type = ClassDesc.of(program.value(v));
                cb.getstatic(type, "INSTANCE", type);
            }
        }
    }

    /**
     * Invokes a procedure value through the interface for its kinds. Several results come back
     * in an array, boxed the interpreter's way.
     */
    private void callValue(Ir.CallValue c) {
        ClassDesc iface = ClassDesc.of(program.iface(false, c.params(), c.results()));
        expr(c.target());
        cb.checkcast(iface);
        for (Ir.Expr a : c.args()) {
            expr(a);
        }
        cb.invokeinterface(iface, "call", program.valueMethodType(false, c.params(), c.results()));
        checkPending(c.type());
    }

    // ---------------------------------------------------------------- arrays, sequences, records, oneofs

    /** Turns a value of a primitive kind on the stack into the {@code long} an array stores. */
    private void toLong(Ir.Kind kind) {
        switch (kind) {
            case INT, BOOL, CHAR -> cb.i2l();
            case LONG -> {
                // a long already
            }
            case REAL -> cb.invokestatic(CD_REALS, "bits", MethodTypeDesc.of(CD_long, CD_float));
            case REF -> throw new IllegalStateException("an object in an array of longs");
        }
    }

    /** Turns a {@code long} from an array into a value of the given kind. */
    private void fromLong(Ir.Kind kind) {
        switch (kind) {
            case INT, BOOL -> cb.l2i();
            case CHAR -> {
                cb.l2i();
                cb.i2c();
            }
            case LONG -> {
                // a long already
            }
            case REAL -> cb.invokestatic(CD_REALS, "of", MethodTypeDesc.of(CD_float, CD_long));
            case REF -> throw new IllegalStateException("an object from an array of longs");
        }
    }

    /** Evaluates an expression and leaves it on the stack as an object of the given class. */
    private void object(Ir.Expr e, ClassDesc type) {
        expr(e);
        cb.checkcast(type);
    }

    /** Evaluates a value that goes into an array: as a long or boxed. */
    private void element(boolean prim, Ir.Expr e, Ir.Kind kind) {
        expr(e);
        if (prim) {
            toLong(kind);
        } else {
            box(kind);
        }
    }

    private boolean wide() {
        return program.options().language().intBits() == 64;
    }

    /** Turns a {@code long} bound of an array into the representation of {@code int}. */
    private void longResult(Ir.Kind kind) {
        if (kind == Ir.Kind.INT) {
            cb.l2i();
        }
    }

    private void agg(Ir.Agg a) {
        List<Ir.Expr> args = a.args();
        Ir.Kind ek = a.element();
        boolean prim = a.prim();
        switch (a.op()) {
            case A_FETCH -> {
                object(args.get(0), CD_ARRAY);
                wideInt(args.get(1));
                if (prim) {
                    cb.invokevirtual(CD_ARRAY, "fetchL", MethodTypeDesc.of(CD_long, CD_long));
                    fromLong(ek);
                } else {
                    cb.invokevirtual(CD_ARRAY, "fetchO", MethodTypeDesc.of(CD_Object, CD_long));
                    unbox(ek);
                }
            }
            case A_STORE -> {
                object(args.get(0), CD_ARRAY);
                wideInt(args.get(1));
                element(prim, args.get(2), ek);
                if (prim) {
                    cb.invokevirtual(CD_ARRAY, "storeL", MethodTypeDesc.of(CD_void, CD_long, CD_long));
                } else {
                    cb.invokevirtual(CD_ARRAY, "storeO", MethodTypeDesc.of(CD_void, CD_long, CD_Object));
                }
            }
            case A_SIZE -> {
                object(args.get(0), CD_ARRAY);
                cb.invokevirtual(CD_ARRAY, "size", MethodTypeDesc.of(CD_int));
                intResult(a.kind());
            }
            case A_LOW -> {
                object(args.get(0), CD_ARRAY);
                cb.invokevirtual(CD_ARRAY, "low", MethodTypeDesc.of(CD_long));
                longResult(a.kind());
            }
            case A_HIGH -> {
                object(args.get(0), CD_ARRAY);
                cb.loadConstant(wide() ? 1 : 0);
                cb.invokestatic(CD_ARRAY_OPS, "high", MethodTypeDesc.of(CD_long, CD_ARRAY, CD_boolean));
                longResult(a.kind());
            }
            case A_EMPTY -> {
                object(args.get(0), CD_ARRAY);
                cb.invokestatic(CD_ARRAY_OPS, "isEmpty", MethodTypeDesc.of(CD_boolean, CD_ARRAY));
            }
            case A_ADDH, A_ADDL -> {
                object(args.get(0), CD_ARRAY);
                element(prim, args.get(1), ek);
                cb.loadConstant(wide() ? 1 : 0);
                String name = (a.op() == Ir.AggOp.A_ADDH ? "addh" : "addl") + (prim ? "L" : "O");
                cb.invokestatic(CD_ARRAY_OPS, name, MethodTypeDesc.of(CD_void, CD_ARRAY, prim ? CD_long : CD_Object,
                        CD_boolean));
            }
            case A_REMH, A_REML, A_TOP, A_BOTTOM -> {
                object(args.get(0), CD_ARRAY);
                String name = switch (a.op()) {
                    case A_REMH -> "remh";
                    case A_REML -> "reml";
                    case A_TOP -> "top";
                    default -> "bottom";
                };
                if (prim) {
                    cb.invokevirtual(CD_ARRAY, name + "L", MethodTypeDesc.of(CD_long));
                    fromLong(ek);
                } else {
                    cb.invokevirtual(CD_ARRAY, name, MethodTypeDesc.of(CD_Object));
                    unbox(ek);
                }
            }
            case A_NEW -> {
                cb.new_(CD_ARRAY);
                cb.dup();
                cb.loadConstant(prim ? 1 : 0);
                cb.invokespecial(CD_ARRAY, "<init>", MethodTypeDesc.of(CD_void, CD_boolean));
            }
            case A_CREATE -> {
                int low = cb.allocateLocal(TypeKind.LONG);
                wideInt(args.get(0));
                cb.lstore(low);
                cb.new_(CD_ARRAY);
                cb.dup();
                cb.loadConstant(prim ? 1 : 0);
                cb.lload(low);
                cb.iconst_0();
                cb.invokespecial(CD_ARRAY, "<init>", MethodTypeDesc.of(CD_void, CD_boolean, CD_long, CD_int));
            }
            case S_FETCH -> {
                object(args.get(0), CD_SEQ);
                wideInt(args.get(1));
                if (prim) {
                    cb.invokevirtual(CD_SEQ, "fetchL", MethodTypeDesc.of(CD_long, CD_long));
                    fromLong(ek);
                } else {
                    cb.invokevirtual(CD_SEQ, "fetchO", MethodTypeDesc.of(CD_Object, CD_long));
                    unbox(ek);
                }
            }
            case S_SIZE -> {
                object(args.get(0), CD_SEQ);
                cb.invokevirtual(CD_SEQ, "size", MethodTypeDesc.of(CD_int));
                intResult(a.kind());
            }
            case S_NEW -> {
                cb.loadConstant(prim ? 1 : 0);
                cb.invokestatic(CD_SEQ, "empty", MethodTypeDesc.of(CD_SEQ, CD_boolean));
            }
            case R_GET -> {
                object(args.get(0), CD_RECORD);
                cb.getfield(CD_RECORD, "fields", CD_Object.arrayType());
                cb.loadConstant(a.field());
                cb.aaload();
                unbox(ek);
            }
            case R_SET -> {
                object(args.get(0), CD_RECORD);
                cb.getfield(CD_RECORD, "fields", CD_Object.arrayType());
                cb.loadConstant(a.field());
                expr(args.get(1));
                box(ek);
                cb.aastore();
            }
            case O_MAKE -> {
                int value = cb.allocateLocal(TypeKind.REFERENCE);
                expr(args.get(0));
                box(ek);
                cb.astore(value);
                cb.new_(CD_ONEOF);
                cb.dup();
                cb.loadConstant(a.field());
                cb.aload(value);
                cb.invokespecial(CD_ONEOF, "<init>", MethodTypeDesc.of(CD_void, CD_int, CD_Object));
            }
            case O_IS -> {
                object(args.get(0), CD_ONEOF);
                cb.loadConstant(a.field());
                cb.invokestatic(CD_ARRAY_OPS, "isTag", MethodTypeDesc.of(CD_boolean, CD_ONEOF, CD_int));
            }
            case O_VALUE -> {
                object(args.get(0), CD_ONEOF);
                cb.loadConstant(a.field());
                cb.invokestatic(CD_ARRAY_OPS, "value", MethodTypeDesc.of(CD_Object, CD_ONEOF, CD_int));
                unbox(ek);
            }
            case O_CHANGE -> {
                object(args.get(0), CD_ONEOF);
                cb.loadConstant(a.field());
                expr(args.get(1));
                box(ek);
                cb.invokestatic(CD_ARRAY_OPS, "change", MethodTypeDesc.of(CD_void, CD_ONEOF, CD_int, CD_Object));
            }
        }
    }

    /**
     * {@code array[t]$[low: elements]}: the low bound first, then each element in order, added
     * at the high end with the check of {@code addh}.
     */
    private void newArray(Ir.NewArray a) {
        int low = cb.allocateLocal(TypeKind.LONG);
        int array = cb.allocateLocal(TypeKind.REFERENCE);
        if (a.low() == null) {
            cb.lconst_1();
        } else {
            wideInt(a.low());
        }
        cb.lstore(low);
        cb.new_(CD_ARRAY);
        cb.dup();
        cb.loadConstant(a.prim() ? 1 : 0);
        cb.lload(low);
        cb.loadConstant(a.elements().size());
        cb.invokespecial(CD_ARRAY, "<init>", MethodTypeDesc.of(CD_void, CD_boolean, CD_long, CD_int));
        cb.astore(array);
        for (Ir.Expr e : a.elements()) {
            cb.aload(array);
            element(a.prim(), e, e.kind());
            cb.loadConstant(wide() ? 1 : 0);
            cb.invokestatic(CD_ARRAY_OPS, a.prim() ? "addhL" : "addhO",
                    MethodTypeDesc.of(CD_void, CD_ARRAY, a.prim() ? CD_long : CD_Object, CD_boolean));
        }
        cb.aload(array);
    }

    /** {@code sequence[t]$[elements]} */
    private void newSeq(Ir.NewSeq q) {
        int store = cb.allocateLocal(TypeKind.REFERENCE);
        cb.loadConstant(q.elements().size());
        if (q.prim()) {
            cb.newarray(TypeKind.LONG);
        } else {
            cb.anewarray(CD_Object);
        }
        cb.astore(store);
        for (int i = 0; i < q.elements().size(); i++) {
            Ir.Expr e = q.elements().get(i);
            cb.aload(store);
            cb.loadConstant(i);
            element(q.prim(), e, e.kind());
            if (q.prim()) {
                cb.lastore();
            } else {
                cb.aastore();
            }
        }
        ClassDesc storeType = q.prim() ? CD_long.arrayType() : CD_Object.arrayType();
        cb.new_(CD_SEQ);
        cb.dup();
        cb.aload(store);
        cb.invokespecial(CD_SEQ, "<init>", MethodTypeDesc.of(CD_void, storeType));
    }

    /** A record or struct constructor: the values in source order, then the record. */
    private void newRecord(Ir.NewRecord r) {
        int[] temps = new int[r.values().size()];
        for (int i = 0; i < temps.length; i++) {
            Ir.Expr v = r.values().get(i);
            expr(v);
            box(v.kind());
            temps[i] = cb.allocateLocal(TypeKind.REFERENCE);
            cb.astore(temps[i]);
        }
        int fields = cb.allocateLocal(TypeKind.REFERENCE);
        cb.loadConstant(r.source().size());
        cb.anewarray(CD_Object);
        cb.astore(fields);
        for (int k = 0; k < r.source().size(); k++) {
            cb.aload(fields);
            cb.loadConstant(k);
            cb.aload(temps[r.source().get(k)]);
            cb.aastore();
        }
        cb.new_(CD_RECORD);
        cb.dup();
        cb.aload(fields);
        cb.invokespecial(CD_RECORD, "<init>", MethodTypeDesc.of(CD_void, CD_Object.arrayType()));
    }

    /**
     * {@code for v in elements(a)} or {@code indexes(a)} of an array or sequence: the bounds are
     * fixed when the loop starts.
     */
    private void forElements(Ir.ForElements f) {
        ClassDesc type = f.array() ? CD_ARRAY : CD_SEQ;
        int subject = cb.allocateLocal(TypeKind.REFERENCE);
        int low = cb.allocateLocal(TypeKind.LONG);
        int size = cb.allocateLocal(TypeKind.INT);
        int k = cb.allocateLocal(TypeKind.INT);
        object(f.subject(), type);
        cb.astore(subject);
        if (f.array()) {
            cb.aload(subject);
            cb.invokevirtual(CD_ARRAY, "low", MethodTypeDesc.of(CD_long));
        } else {
            cb.lconst_1();
        }
        cb.lstore(low);
        cb.aload(subject);
        cb.invokevirtual(type, "size", MethodTypeDesc.of(CD_int));
        cb.istore(size);
        cb.iconst_0();
        cb.istore(k);
        Label top = cb.newBoundLabel();
        Label next = cb.newLabel();
        Label end = cb.newLabel();
        cb.iload(k);
        cb.iload(size);
        cb.if_icmpge(end);
        cancelCheck();
        Ir.Kind vk = f.var().kind();
        if (f.indexes()) {
            cb.lload(low);
            cb.iload(k);
            cb.i2l();
            cb.ladd();
            longResult(vk);
        } else if (f.array()) {
            cb.aload(subject);
            cb.lload(low);
            cb.iload(k);
            cb.i2l();
            cb.ladd();
            if (f.prim()) {
                cb.invokestatic(CD_ARRAY_OPS, "elementL", MethodTypeDesc.of(CD_long, CD_ARRAY, CD_long));
                fromLong(vk);
            } else {
                cb.invokestatic(CD_ARRAY_OPS, "elementO", MethodTypeDesc.of(CD_Object, CD_ARRAY, CD_long));
                unbox(vk);
            }
        } else {
            cb.aload(subject);
            cb.iload(k);
            if (f.prim()) {
                cb.invokevirtual(CD_SEQ, "atL", MethodTypeDesc.of(CD_long, CD_int));
                fromLong(vk);
            } else {
                cb.invokevirtual(CD_SEQ, "atO", MethodTypeDesc.of(CD_Object, CD_int));
                unbox(vk);
            }
        }
        store(f.var());
        loops.push(new Label[] { end, next });
        stmt(f.body());
        loops.pop();
        cb.labelBinding(next);
        cb.iinc(k, 1);
        cb.goto_(top);
        cb.labelBinding(end);
    }

    // ---------------------------------------------------------------- iterators

    /**
     * {@code yield(values)}. In an iterator, the values go to the method yield of its body; in
     * a body of a loop inside an iterator, to the body of the loop over the iterator, in the
     * field {@code up}. A status other than CONTINUE ends the iterator at once.
     */
    private void yieldStmt(Ir.Yield y) {
        List<Ir.Kind> kinds = argKinds(y.values());
        MethodTypeDesc type = methodType(kinds, List.of(Ir.Kind.INT));
        Label next = cb.newLabel();
        if (mode == Mode.CLONE) {
            cb.aload(bodySlot);
            for (Ir.Expr v : y.values()) {
                expr(v);
            }
            cb.invokevirtual(bodyType, "yield", type);
            cb.dup();
            cb.ifeq(next);
            cb.ireturn();
            cb.labelBinding(next);
            cb.pop();
            return;
        }
        if (mode != Mode.BODY || !body.hasUp()) {
            throw new IllegalStateException("yield outside an iterator in " + function.name());
        }
        ClassDesc up = ClassDesc.of(body.upBase());
        cb.aload(0);
        cb.getfield(self, "up", CD_Object);
        cb.checkcast(up);
        for (Ir.Expr v : y.values()) {
            expr(v);
        }
        cb.invokevirtual(up, "yield", type);
        cb.dup();
        cb.ifeq(next);
        int status = cb.allocateLocal(TypeKind.INT);
        cb.istore(status);
        cb.aload(0);
        cb.iload(status);
        cb.putfield(self, "ps", CD_int);
        exitBody(PROPAGATE);
        cb.labelBinding(next);
        cb.pop();
    }

    /**
     * Whether a for statement in an iterator passes on every value to the body of the iterator,
     * as in {@code for x: t in it(...) do yield(x) end}: then the inner iterator can yield to
     * that body directly.
     */
    private boolean forwards(Ir.ForIter f, List<Ir.Kind> yields) {
        if (mode != Mode.CLONE || !f.declared() || !yields.equals(function.yields())) {
            return false;
        }
        Ir.Stmt s = f.body();
        while (s instanceof Ir.Block b && b.statements().size() == 1) {
            s = b.statements().get(0);
        }
        if (!(s instanceof Ir.Yield y) || y.values().size() != f.vars().size()) {
            return false;
        }
        for (int i = 0; i < f.vars().size(); i++) {
            if (!(y.values().get(i) instanceof Ir.Local l) || l.var() != f.vars().get(i)) {
                return false;
            }
        }
        return true;
    }

    /** Throws the pending exception of an invoked routine that can signal. */
    private void checkPending(Type.ApplyType signature) {
        if (!signature.signals().isEmpty()) {
            Label ok = cb.newLabel();
            cb.getstatic(CD_SIG, "pending", CD_SIGNAL);
            cb.ifnull(ok);
            takePending();
            cb.athrow();
            cb.labelBinding(ok);
        }
    }

    /**
     * {@code for vars in iterator(args) do body end} over an iterator written in CLU. The body is
     * an object of a class made for this statement, which holds the variables the body shares
     * with the routine while the loop runs; the iterator is specialized to that class. The
     * status the iterator returns says how the loop ended.
     */
    private void forIter(Ir.ForIter f) {
        Type.ApplyType signature = f.iterator() != null ? Lower.signature(f.iterator()) : f.type();
        List<Ir.Kind> params = kinds(signature.args());
        List<Ir.Kind> yields = kinds(signature.results());
        List<Ir.Kind> varKinds = f.vars().stream().map(Ir.Var::kind).toList();
        if (!params.equals(argKinds(f.args())) || !yields.equals(varKinds)) {
            throw new IllegalStateException("for statement over " + signature + " with "
                    + argKinds(f.args()) + " -> " + varKinds + " for " + params + " -> " + yields);
        }
        if (forwards(f, yields)) {
            iterate(f, params, yields, bodyClass, () -> cb.aload(bodySlot));
            Label done = cb.newLabel();
            cb.dup();
            cb.ifeq(done);
            cb.ireturn();
            cb.labelBinding(done);
            cb.pop();
            checkPending(signature);
            return;
        }
        JvmProgram.BodySpec spec = program.body(function, f);
        String name = Names.className(spec.key());
        ClassDesc type = ClassDesc.of(name);
        int b = cb.allocateLocal(TypeKind.REFERENCE);
        cb.new_(type);
        cb.dup();
        cb.invokespecial(type, "<init>", MethodTypeDesc.of(CD_void));
        cb.astore(b);
        if (spec.hasUp()) {
            cb.aload(b);
            if (mode == Mode.CLONE) {
                cb.aload(bodySlot);
            } else {
                cb.aload(0);
                cb.getfield(self, "up", CD_Object);
            }
            cb.putfield(type, "up", CD_Object);
        }
        for (Ir.Var v : spec.shared()) {
            cb.aload(b);
            load(v);
            cb.putfield(type, spec.field(v), desc(v.kind()));
        }
        Label start = cb.newLabel();
        iterate(f, params, yields, name, () -> {
            cb.labelBinding(start);
            cb.aload(b);
        });
        Label end = cb.newBoundLabel();
        int status = cb.allocateLocal(TypeKind.INT);
        cb.istore(status);
        copyFrom(spec, b, type);
        Label after = cb.newLabel();
        Label normal = cb.newLabel();
        Label returned = cb.newLabel();
        Label thrown = cb.newLabel();
        Label propagated = cb.newLabel();
        Label signalled = cb.newLabel();
        cb.iload(status);
        cb.tableswitch(CONTINUE, SIGNAL, normal, List.of(
                java.lang.classfile.instruction.SwitchCase.of(CONTINUE, normal),
                java.lang.classfile.instruction.SwitchCase.of(BREAK, after),
                java.lang.classfile.instruction.SwitchCase.of(RETURN, returned),
                java.lang.classfile.instruction.SwitchCase.of(THROW, thrown),
                java.lang.classfile.instruction.SwitchCase.of(PROPAGATE, propagated),
                java.lang.classfile.instruction.SwitchCase.of(SIGNAL, signalled)));
        // the iterator may itself have thrown: the variables the body changed are copied back
        // before the exception goes on to the handlers of this routine
        Label copyBack = cb.newBoundLabel();
        int exception = cb.allocateLocal(TypeKind.REFERENCE);
        cb.astore(exception);
        copyFrom(spec, b, type);
        cb.aload(exception);
        cb.athrow();
        cb.exceptionCatchAll(start, end, copyBack);
        cb.labelBinding(normal);
        checkPending(signature);
        cb.goto_(after);
        cb.labelBinding(returned);
        switch (mode) {
            case ROUTINE -> returnFields(b, type);
            case CLONE -> {
                cb.iconst_0();
                cb.ireturn();
            }
            case BODY -> {
                for (int i = 0; i < function.results().size(); i++) {
                    ClassDesc d = desc(function.results().get(i));
                    cb.aload(0);
                    cb.aload(b);
                    cb.getfield(type, "rv" + i, d);
                    cb.putfield(self, "rv" + i, d);
                }
                exitBody(RETURN);
            }
        }
        cb.labelBinding(thrown);
        cb.aload(b);
        cb.getfield(type, "sig", CD_SIGNAL);
        cb.athrow();
        cb.labelBinding(propagated);
        switch (mode) {
            case ROUTINE -> cb.goto_(after);
            case CLONE -> {
                cb.aload(b);
                cb.getfield(type, "ps", CD_int);
                cb.ireturn();
            }
            case BODY -> {
                cb.aload(0);
                cb.aload(b);
                cb.getfield(type, "ps", CD_int);
                cb.putfield(self, "ps", CD_int);
                exitBody(PROPAGATE);
            }
        }
        cb.labelBinding(signalled);
        cb.aload(b);
        cb.getfield(type, "sig", CD_SIGNAL);
        if (mode == Mode.BODY) {
            returnSignal();
        } else {
            // the routine ends with the exception; a failure goes past all its handlers
            Label failed = cb.newLabel();
            cb.dup();
            cb.getfield(CD_SIGNAL, "name", CD_STRING);
            cb.loadConstant("failure");
            cb.invokevirtual(CD_STRING, "equals", MethodTypeDesc.of(CD_boolean, CD_Object));
            cb.ifne(failed);
            returnSignal();
            cb.labelBinding(failed);
            cb.putstatic(CD_SIG, "pending", CD_SIGNAL);
            if (failureExit == null) {
                failureExit = cb.newLabel();
            }
            cb.goto_(failureExit);
        }
        cb.labelBinding(after);
    }

    /**
     * Invokes the iterator of a for statement with its arguments and a body, which
     * {@code pushBody} puts on the stack, and leaves the status on the stack. A known iterator
     * is a clone specialized to the class of the body; an iterator value is invoked through
     * its interface.
     */
    private void iterate(Ir.ForIter f, List<Ir.Kind> params, List<Ir.Kind> yields, String bodyClassName,
            Runnable pushBody) {
        if (f.iterator() != null) {
            ClassDesc clone = ClassDesc.of(program.clone(f.iterator(), bodyClassName));
            for (Ir.Expr a : f.args()) {
                expr(a);
            }
            pushBody.run();
            cb.invokestatic(clone, f.iterator().routine().name(), cloneType(params, ClassDesc.of(bodyClassName)));
            return;
        }
        ClassDesc iface = ClassDesc.of(program.iface(true, params, yields));
        expr(f.target());
        cb.checkcast(iface);
        for (Ir.Expr a : f.args()) {
            expr(a);
        }
        pushBody.run();
        cb.invokeinterface(iface, "iter", program.valueMethodType(true, params, yields));
    }

    /** Copies the shared variables from the fields of the body in the local {@code b}. */
    private void copyFrom(JvmProgram.BodySpec spec, int b, ClassDesc type) {
        for (Ir.Var v : spec.shared()) {
            cb.aload(b);
            cb.getfield(type, spec.field(v), desc(v.kind()));
            store(v);
        }
    }

    /** Returns from a procedure with the values a body left in its fields {@code rv0}, ... */
    private void returnFields(int b, ClassDesc type) {
        List<Ir.Kind> results = function.results();
        if (results.isEmpty()) {
            cb.return_();
            return;
        }
        for (int i = 1; i < results.size(); i++) {
            cb.aload(b);
            cb.getfield(type, "rv" + i, desc(results.get(i)));
            cb.putstatic(self, "r" + i, desc(results.get(i)));
        }
        cb.aload(b);
        cb.getfield(type, "rv0", desc(results.get(0)));
        cb.return_(typeKind(results.get(0)));
    }

    /** {@code tagcase}: a table switch on the tag. */
    private void tagCase(Ir.TagCase t) {
        int subject = cb.allocateLocal(TypeKind.REFERENCE);
        object(t.subject(), CD_ONEOF);
        cb.astore(subject);
        Label end = cb.newLabel();
        Label others = t.others() != null ? cb.newLabel() : end;
        Label[] arms = new Label[t.arms().size()];
        for (int i = 0; i < arms.length; i++) {
            arms[i] = cb.newLabel();
        }
        List<java.lang.classfile.instruction.SwitchCase> cases = new ArrayList<>();
        for (int tag = 0; tag < t.armOfTag().size(); tag++) {
            int arm = t.armOfTag().get(tag);
            cases.add(java.lang.classfile.instruction.SwitchCase.of(tag, arm < 0 ? others : arms[arm]));
        }
        cb.aload(subject);
        cb.getfield(CD_ONEOF, "tag", CD_int);
        if (cases.isEmpty()) {
            cb.pop();
            cb.goto_(others);
        } else {
            cb.tableswitch(0, cases.size() - 1, others, cases);
        }
        for (int i = 0; i < arms.length; i++) {
            Ir.TagArm arm = t.arms().get(i);
            cb.labelBinding(arms[i]);
            if (arm.variable() != null) {
                cb.aload(subject);
                cb.getfield(CD_ONEOF, "value", CD_Object);
                unbox(arm.variable().kind());
                store(arm.variable());
            }
            stmt(arm.body());
            cb.goto_(end);
        }
        if (t.others() != null) {
            cb.labelBinding(others);
            stmt(t.others());
        }
        cb.labelBinding(end);
    }

    // ---------------------------------------------------------------- conditions

    /** Jumps to {@code target} if the bool expression {@code e} has the value {@code when}. */
    private void branch(Ir.Expr e, boolean when, Label target) {
        switch (e) {
            case Ir.Const c when c.kind() == Ir.Kind.BOOL -> {
                if ((Boolean) c.value() == when) {
                    cb.goto_(target);
                }
            }
            case Ir.Not n -> branch(n.operand(), !when, target);
            case Ir.Cand c -> {
                if (when) {
                    Label skip = cb.newLabel();
                    branch(c.left(), false, skip);
                    branch(c.right(), true, target);
                    cb.labelBinding(skip);
                } else {
                    branch(c.left(), false, target);
                    branch(c.right(), false, target);
                }
            }
            case Ir.Cor c -> {
                if (when) {
                    branch(c.left(), true, target);
                    branch(c.right(), true, target);
                } else {
                    Label skip = cb.newLabel();
                    branch(c.left(), true, skip);
                    branch(c.right(), false, target);
                    cb.labelBinding(skip);
                }
            }
            case Ir.Prim p when isComparison(p.op()) -> compare(p, when, target);
            default -> {
                expr(e);
                if (when) {
                    cb.ifne(target);
                } else {
                    cb.ifeq(target);
                }
            }
        }
    }

    private static boolean isComparison(Ir.Op op) {
        return switch (op) {
            case EQ, LT, LE, GE, GT -> true;
            default -> false;
        };
    }

    /** Evaluates a comparison and jumps to {@code target} if its value is {@code when}. */
    private void compare(Ir.Prim p, boolean when, Label target) {
        Ir.Kind k = p.args().get(0).kind();
        Ir.Op op = p.op();
        if (k == Ir.Kind.REF) {
            string(p.args().get(0));
            string(p.args().get(1));
            if (op == Ir.Op.EQ) {
                cb.invokevirtual(CD_STRING, "equals", MethodTypeDesc.of(CD_boolean, CD_Object));
                cb.branch(when ? Opcode.IFNE : Opcode.IFEQ, target);
                return;
            }
            cb.invokevirtual(CD_STRING, "compareTo", MethodTypeDesc.of(CD_int, CD_STRING));
            cb.branch(zeroTest(op, when), target);
            return;
        }
        expr(p.args().get(0));
        expr(p.args().get(1));
        switch (k) {
            case INT, CHAR, BOOL -> cb.branch(intTest(op, when), target);
            case LONG -> {
                cb.lcmp();
                cb.branch(zeroTest(op, when), target);
            }
            case REAL -> {
                // a comparison with NaN is false: fcmpg gives 1 for it, fcmpl -1
                if (op == Ir.Op.LT || op == Ir.Op.LE) {
                    cb.fcmpg();
                } else {
                    cb.fcmpl();
                }
                cb.branch(zeroTest(op, when), target);
            }
            default -> throw new IllegalStateException("comparison of " + k);
        }
    }

    /** The jump of a comparison of an int with zero that is taken if the comparison is {@code when}. */
    private static Opcode zeroTest(Ir.Op op, boolean when) {
        return switch (op) {
            case EQ -> when ? Opcode.IFEQ : Opcode.IFNE;
            case LT -> when ? Opcode.IFLT : Opcode.IFGE;
            case LE -> when ? Opcode.IFLE : Opcode.IFGT;
            case GE -> when ? Opcode.IFGE : Opcode.IFLT;
            case GT -> when ? Opcode.IFGT : Opcode.IFLE;
            default -> throw new IllegalStateException(op.toString());
        };
    }

    /** The jump of a comparison of two ints that is taken if the comparison is {@code when}. */
    private static Opcode intTest(Ir.Op op, boolean when) {
        return switch (op) {
            case EQ -> when ? Opcode.IF_ICMPEQ : Opcode.IF_ICMPNE;
            case LT -> when ? Opcode.IF_ICMPLT : Opcode.IF_ICMPGE;
            case LE -> when ? Opcode.IF_ICMPLE : Opcode.IF_ICMPGT;
            case GE -> when ? Opcode.IF_ICMPGE : Opcode.IF_ICMPLT;
            case GT -> when ? Opcode.IF_ICMPGT : Opcode.IF_ICMPLE;
            default -> throw new IllegalStateException(op.toString());
        };
    }

    // ---------------------------------------------------------------- operations of the basic types

    /** Whether the verifier knows the value of an expression to be a {@code String}. */
    private static boolean isString(Ir.Expr e) {
        return switch (e) {
            case Ir.Const c -> c.value() instanceof String;
            case Ir.Prim p -> switch (p.op()) {
                case CONCAT, APPEND, C2S, SUBSTR, REST, INT_UNPARSE, REAL_UNPARSE, E_FORM, F_FORM, G_FORM -> true;
                default -> false;
            };
            default -> false;
        };
    }

    /** Evaluates an expression whose value is a string, as a {@code String}. */
    private void string(Ir.Expr e) {
        expr(e);
        if (!isString(e)) {
            cb.checkcast(CD_STRING);
        }
    }

    /** Evaluates an int expression as a {@code long}. */
    private void wideInt(Ir.Expr e) {
        expr(e);
        if (e.kind() == Ir.Kind.INT) {
            cb.i2l();
        }
    }

    /** Turns an int on the stack into the representation of {@code int} of the given kind. */
    private void intResult(Ir.Kind kind) {
        if (kind == Ir.Kind.LONG) {
            cb.i2l();
        }
    }

    private void invoke(ClassDesc owner, String name, ClassDesc result, ClassDesc... params) {
        cb.invokestatic(owner, name, MethodTypeDesc.of(result, params));
    }

    private void prim(Ir.Prim p) {
        List<Ir.Expr> a = p.args();
        Ir.Kind k = a.get(0).kind();
        switch (p.op()) {
            case ADD, SUB, MUL, DIV, MOD, POWER, MIN, MAX -> {
                expr(a.get(0));
                expr(a.get(1));
                binary(p.op(), k);
            }
            case NEG -> {
                expr(a.get(0));
                switch (k) {
                    case INT -> invoke(CD_MATH, "negateExact", CD_int, CD_int);
                    case LONG -> invoke(CD_MATH, "negateExact", CD_long, CD_long);
                    default -> cb.fneg();
                }
            }
            case ABS -> {
                expr(a.get(0));
                switch (k) {
                    case INT -> invoke(CD_MATH, "absExact", CD_int, CD_int);
                    case LONG -> invoke(CD_MATH, "absExact", CD_long, CD_long);
                    default -> invoke(CD_REALS, "abs", CD_float, CD_float);
                }
            }
            case EQ, LT, LE, GE, GT -> {
                Label no = cb.newLabel();
                Label end = cb.newLabel();
                compare(p, false, no);
                cb.iconst_1();
                cb.goto_(end);
                cb.labelBinding(no);
                cb.iconst_0();
                cb.labelBinding(end);
            }
            case AND, OR -> {
                expr(a.get(0));
                expr(a.get(1));
                if (p.op() == Ir.Op.AND) {
                    cb.iand();
                } else {
                    cb.ior();
                }
            }
            case INT_PARSE -> {
                string(a.get(0));
                if (p.kind() == Ir.Kind.LONG) {
                    invoke(CD_INTS, "parse64", CD_long, CD_STRING);
                } else {
                    invoke(CD_INTS, "parse32", CD_int, CD_STRING);
                }
            }
            case INT_UNPARSE -> {
                expr(a.get(0));
                if (k == Ir.Kind.LONG) {
                    invoke(CD_LONG_BOX, "toString", CD_STRING, CD_long);
                } else {
                    invoke(CD_INTEGER, "toString", CD_STRING, CD_int);
                }
            }
            case I2R -> {
                expr(a.get(0));
                if (k == Ir.Kind.LONG) {
                    cb.l2f();
                } else {
                    cb.i2f();
                }
            }
            case R2I, TRUNC -> {
                expr(a.get(0));
                String name = (p.op() == Ir.Op.R2I ? "r2i" : "trunc") + (p.kind() == Ir.Kind.LONG ? "64" : "32");
                invoke(CD_REALS, name, desc(p.kind()), CD_float);
            }
            case EXPONENT -> {
                expr(a.get(0));
                invoke(CD_REALS, "exponent", CD_long, CD_float);
                if (p.kind() == Ir.Kind.INT) {
                    cb.l2i();
                }
            }
            case MANTISSA -> {
                expr(a.get(0));
                invoke(CD_REALS, "mantissa", CD_float, CD_float);
            }
            case REAL_PARSE -> {
                string(a.get(0));
                invoke(CD_REALS, "parse", CD_float, CD_STRING);
            }
            case REAL_UNPARSE -> {
                expr(a.get(0));
                invoke(CD_REALS, "unparse", CD_STRING, CD_float);
            }
            case E_FORM, F_FORM, G_FORM -> {
                expr(a.get(0));
                wideInt(a.get(1));
                wideInt(a.get(2));
                String name = switch (p.op()) {
                    case E_FORM -> "eForm";
                    case F_FORM -> "fForm";
                    default -> "gForm";
                };
                invoke(CD_REALS, name, CD_STRING, CD_float, CD_long, CD_long);
            }
            case I2C -> {
                wideInt(a.get(0));
                invoke(CD_STRINGS, "i2c", CD_char, CD_long);
            }
            case C2I -> {
                expr(a.get(0));
                intResult(p.kind());
            }
            case SIZE -> {
                string(a.get(0));
                cb.invokevirtual(CD_STRING, "length", MethodTypeDesc.of(CD_int));
                intResult(p.kind());
            }
            case FETCH -> {
                string(a.get(0));
                expr(a.get(1));
                invoke(CD_STRINGS, "fetch", CD_char, CD_STRING, desc(a.get(1).kind()));
            }
            case CONCAT -> {
                string(a.get(0));
                string(a.get(1));
                cb.invokevirtual(CD_STRING, "concat", MethodTypeDesc.of(CD_STRING, CD_STRING));
            }
            case APPEND -> {
                string(a.get(0));
                expr(a.get(1));
                invoke(CD_STRINGS, "append", CD_STRING, CD_STRING, CD_char);
            }
            case C2S -> {
                expr(a.get(0));
                invoke(CD_STRINGS, "c2s", CD_STRING, CD_char);
            }
            case EMPTY -> {
                string(a.get(0));
                cb.invokevirtual(CD_STRING, "isEmpty", MethodTypeDesc.of(CD_boolean));
            }
            case SUBSTR -> {
                string(a.get(0));
                wideInt(a.get(1));
                wideInt(a.get(2));
                invoke(CD_STRINGS, "substr", CD_STRING, CD_STRING, CD_long, CD_long);
            }
            case REST -> {
                string(a.get(0));
                wideInt(a.get(1));
                invoke(CD_STRINGS, "rest", CD_STRING, CD_STRING, CD_long);
            }
            case INDEXS -> {
                string(a.get(0));
                string(a.get(1));
                invoke(CD_STRINGS, "indexs", CD_int, CD_STRING, CD_STRING);
                intResult(p.kind());
            }
            case INDEXC -> {
                expr(a.get(0));
                string(a.get(1));
                invoke(CD_STRINGS, "indexc", CD_int, CD_char, CD_STRING);
                intResult(p.kind());
            }
            case PUTS, PUTL -> {
                expr(a.get(0));
                cb.checkcast(CD_STREAM);
                string(a.get(1));
                cb.invokevirtual(CD_STREAM, p.op() == Ir.Op.PUTS ? "puts" : "putl",
                        MethodTypeDesc.of(CD_void, CD_STRING));
            }
            case PUTC -> {
                expr(a.get(0));
                cb.checkcast(CD_STREAM);
                expr(a.get(1));
                cb.invokevirtual(CD_STREAM, "putc", MethodTypeDesc.of(CD_void, CD_int));
            }
        }
    }

    /** An arithmetic operation of int (exact: overflow throws an {@code ArithmeticException}) or real. */
    private void binary(Ir.Op op, Ir.Kind k) {
        switch (k) {
            case INT, LONG -> {
                ClassDesc t = desc(k);
                switch (op) {
                    case ADD -> invoke(CD_MATH, "addExact", t, t, t);
                    case SUB -> invoke(CD_MATH, "subtractExact", t, t, t);
                    case MUL -> invoke(CD_MATH, "multiplyExact", t, t, t);
                    case DIV -> invoke(CD_INTS, k == Ir.Kind.LONG ? "div64" : "div32", t, t, t);
                    case MOD -> invoke(CD_INTS, k == Ir.Kind.LONG ? "mod64" : "mod32", t, t, t);
                    case POWER -> invoke(CD_INTS, k == Ir.Kind.LONG ? "power64" : "power32", t, t, t);
                    case MIN -> invoke(CD_MATH, "min", t, t, t);
                    case MAX -> invoke(CD_MATH, "max", t, t, t);
                    default -> throw new IllegalStateException(op.toString());
                }
            }
            case REAL -> {
                switch (op) {
                    case ADD -> cb.fadd();
                    case SUB -> cb.fsub();
                    case MUL -> cb.fmul();
                    case DIV -> invoke(CD_REALS, "div", CD_float, CD_float, CD_float);
                    case POWER -> invoke(CD_REALS, "power", CD_float, CD_float, CD_float);
                    case MIN -> invoke(CD_REALS, "min", CD_float, CD_float, CD_float);
                    case MAX -> invoke(CD_REALS, "max", CD_float, CD_float, CD_float);
                    default -> throw new IllegalStateException(op + " of real");
                }
            }
            default -> throw new IllegalStateException(op + " of " + k);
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
        if (!signature.signals().isEmpty()) {
            // the callee may have signalled: throw its exception to the handler around the call
            Label ok = cb.newLabel();
            cb.getstatic(CD_SIG, "pending", CD_SIGNAL);
            cb.ifnull(ok);
            takePending();
            cb.athrow();
            cb.labelBinding(ok);
        }
    }

    /** The name of the method of the class of a {@link Ir.Generic} operation. */
    static final String GENERIC_METHOD = "op";

    /** Invokes a {@link Ir.Generic} operation: the static method of its class. */
    private void callGeneric(Ir.CallGeneric c) {
        Ir.Function f = program.genericFunction(c.op());
        List<Ir.Kind> params = f.params().stream().map(Ir.Var::kind).toList();
        if (!params.equals(argKinds(c.args())) || !f.results().equals(c.results())) {
            throw new IllegalStateException("invocation of " + c.op() + " with " + argKinds(c.args()) + " -> "
                    + c.results() + " for " + params + " -> " + f.results());
        }
        for (Ir.Expr a : c.args()) {
            expr(a);
        }
        cb.invokestatic(ClassDesc.of(program.generic(c.op())), GENERIC_METHOD, methodType(params, f.results()));
        if (!c.op().signals().isEmpty()) {
            // the operation may have signalled: throw its exception to the handler around the call
            Label ok = cb.newLabel();
            cb.getstatic(CD_SIG, "pending", CD_SIGNAL);
            cb.ifnull(ok);
            takePending();
            cb.athrow();
            cb.labelBinding(ok);
        }
    }

    private static List<Ir.Kind> argKinds(List<Ir.Expr> args) {
        List<Ir.Kind> list = new ArrayList<>();
        for (Ir.Expr a : args) {
            list.add(a.kind());
        }
        return list;
    }

    /** The methods of the runtime that {@link Ir.CallStatic} invokes, by class, name and number of arguments. */
    private static final Map<String, java.lang.reflect.Method> RUNTIME_METHODS =
            new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * The public static method {@code org.clu.rt.owner.name} with {@code arity} arguments, not
     * counting a parameter of type {@code World}.
     */
    static java.lang.reflect.Method runtimeMethod(String owner, String name, int arity) {
        return RUNTIME_METHODS.computeIfAbsent(owner + "." + name + "/" + arity, k -> {
            Class<?> c;
            try {
                c = Class.forName("org.clu.rt." + owner, false, Gen.class.getClassLoader());
            } catch (ClassNotFoundException e) {
                throw new IllegalStateException("no runtime class " + owner, e);
            }
            java.lang.reflect.Method found = null;
            for (java.lang.reflect.Method m : c.getMethods()) {
                if (!m.getName().equals(name) || !java.lang.reflect.Modifier.isStatic(m.getModifiers())) {
                    continue;
                }
                int n = 0;
                for (Class<?> p : m.getParameterTypes()) {
                    if (p != org.clu.rt.World.class) {
                        n++;
                    }
                }
                if (n != arity) {
                    continue;
                }
                if (found != null) {
                    throw new IllegalStateException("two methods " + k + " in the runtime");
                }
                found = m;
            }
            if (found == null) {
                throw new IllegalStateException("no method " + k + " in the runtime");
            }
            return found;
        });
    }

    private static ClassDesc classDesc(Class<?> c) {
        return ClassDesc.ofDescriptor(c.descriptorString());
    }

    /**
     * Invokes a method of the runtime. Its result is left on the stack as a value of the kind of
     * the result, a {@code long[]} if there are several, nothing if there is none.
     */
    private void callStatic(Ir.CallStatic c) {
        java.lang.reflect.Method m = runtimeMethod(c.owner(), c.method(), c.args().size());
        Class<?>[] params = m.getParameterTypes();
        int arg = 0;
        for (Class<?> p : params) {
            if (p == org.clu.rt.World.class) {
                cb.getstatic(CD_ENV, "world", CD_WORLD);
                continue;
            }
            Ir.Expr a = c.args().get(arg);
            Ir.Pass pass = c.passes().get(arg);
            arg++;
            expr(a);
            switch (pass) {
                case LONG -> {
                    toLong(a.kind());
                    expectParam(c, p, long.class);
                }
                case BOXED -> {
                    box(a.kind());
                    expectParam(c, p, Object.class);
                }
                case VALUE -> {
                    Ir.Kind k = a.kind();
                    if (p == long.class && k == Ir.Kind.INT) {
                        cb.i2l();
                    } else if (p.isPrimitive()) {
                        expectParam(c, p, javaType(k));
                    } else if (k != Ir.Kind.REF) {
                        throw new IllegalStateException(c.owner() + "." + c.method() + " takes " + p.getName()
                                + " for a value of kind " + k);
                    } else if (p != Object.class) {
                        cb.checkcast(classDesc(p));
                    }
                }
            }
        }
        ClassDesc[] descs = new ClassDesc[params.length];
        for (int i = 0; i < params.length; i++) {
            descs[i] = classDesc(params[i]);
        }
        Class<?> r = m.getReturnType();
        cb.invokestatic(classDesc(m.getDeclaringClass()), m.getName(), MethodTypeDesc.of(classDesc(r), descs));
        if (c.results().size() > 1) {
            if (r != long[].class) {
                throw new IllegalStateException(c.owner() + "." + c.method() + " does not return a long[]");
            }
            return;
        }
        if (c.results().isEmpty()) {
            if (r != void.class) {
                pop(r == long.class || r == double.class ? Ir.Kind.LONG : Ir.Kind.INT);
            }
            return;
        }
        Ir.Kind k = c.results().get(0);
        switch (c.result()) {
            case LONG -> {
                if (r != long.class) {
                    throw new IllegalStateException(c.owner() + "." + c.method() + " does not return a long");
                }
                fromLong(k);
            }
            case BOXED -> unbox(k);
            case VALUE -> {
                if (r == long.class && k == Ir.Kind.INT) {
                    cb.l2i();
                } else if (r == int.class && k == Ir.Kind.LONG) {
                    cb.i2l();
                } else if (r.isPrimitive() ? r != javaType(k) : k != Ir.Kind.REF) {
                    throw new IllegalStateException(c.owner() + "." + c.method() + " returns " + r.getName()
                            + " for a value of kind " + k);
                }
            }
        }
    }

    private static void expectParam(Ir.CallStatic c, Class<?> param, Class<?> want) {
        if (param != want) {
            throw new IllegalStateException(c.owner() + "." + c.method() + " takes " + param.getName()
                    + " where " + want.getName() + " is passed");
        }
    }

    /** The Java type of a value of a kind. */
    private static Class<?> javaType(Ir.Kind k) {
        return switch (k) {
            case INT -> int.class;
            case LONG -> long.class;
            case BOOL -> boolean.class;
            case CHAR -> char.class;
            case REAL -> float.class;
            case REF -> Object.class;
        };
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
