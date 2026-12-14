package org.clu.jvm;

import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassHierarchyResolver;
import java.lang.classfile.ClassModel;
import java.lang.classfile.MethodModel;
import java.lang.classfile.attribute.CodeAttribute;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.clu.LanguageOptions;
import org.clu.interp.Interpreter;
import org.clu.ir.Ir;
import org.clu.ir.IrVerifier;
import org.clu.ir.Lower;
import org.clu.ir.ProgramIndex;
import org.clu.ir.Unsupported;
import org.clu.ir.Uses;
import org.clu.rt.World;
import org.clu.sema.Program;
import org.clu.sema.Symbol;

/**
 * A program translated to JVM classes: the registry of its classes, its constants and its class
 * loader.
 *
 * <p>Operations that the back end does not translate itself are taken from an interpreter for
 * the same program, which also provides the environment (the standard streams, files and the
 * command line) and the handling of the end of the program.
 */
public final class JvmProgram {

    /** The largest code of a method that HotSpot compiles. */
    public static final int HUGE_METHOD_LIMIT = 8000;

    /**
     * How a program is translated.
     *
     * @param language    the language options
     * @param cancellable whether the code checks for an interrupt of its thread in loops and
     *                    invocations, so that a program that does not end can be stopped
     * @param verify      whether every generated class is checked by the class-file verifier
     *                    before it is defined
     * @param dump        a directory to write the generated classes to, or {@code null}
     */
    public record Options(LanguageOptions language, boolean cancellable, boolean verify, Path dump) {

        public static Options of(LanguageOptions language) {
            String dump = System.getProperty("clu.jvm.dump");
            return new Options(language, true, Boolean.getBoolean("clu.jvm.verify"),
                    dump == null ? null : Path.of(dump));
        }

        public Options withVerify(boolean v) {
            return new Options(language, cancellable, v, dump);
        }
    }

    private final ProgramIndex index;
    private final Options options;
    /** The environment of the program, which the class {@code clu.Env} holds for the generated code. */
    private final World world;
    private final Interpreter interpreter;
    private final CluLoader loader;
    /** The routine instance of each generated class, by class name. */
    private final Map<String, Ir.Instance> instances = new HashMap<>();
    private final Map<Ir.Instance, String> classNames = new HashMap<>();
    /** The key of each class name, to detect hash collisions. */
    private final Map<String, String> keys = new HashMap<>();
    /** The translations of the routine instances. */
    private final Map<Ir.Instance, Ir.Function> lowered = new HashMap<>();
    /** The body classes of for statements over iterators written in CLU, by class name. */
    private final Map<String, BodySpec> bodies = new HashMap<>();
    /** The iterator instances specialized to one body class, by class name. */
    private final Map<String, CloneSpec> clones = new HashMap<>();
    /** The abstract base classes of body classes: the kinds of the values they take, by class name. */
    private final Map<String, List<Ir.Kind>> bases = new HashMap<>();
    /** The homes of own variables, by class name. */
    private final Map<String, Ir.Holder> holders = new HashMap<>();
    private final Map<Ir.Holder, String> holderNames = new HashMap<>();
    /** The own variables of each home and their initialization. */
    private final Map<Ir.Holder, Lower.Owns> owns = new HashMap<>();
    /** The routine values, by class name. */
    private final Map<String, Ir.RoutineValue> values = new HashMap<>();
    private final Map<Object, String> valueNames = new HashMap<>();
    /** The operations of the library written for each type they are used with, by class name. */
    private final Map<String, Ir.Generic> generics = new HashMap<>();
    private final Map<Ir.Generic, String> genericNames = new HashMap<>();
    private final Map<Ir.Generic, Ir.Function> genericFunctions = new HashMap<>();
    /** The interfaces of routine values, by class name. */
    private final Map<String, Iface> interfaces = new HashMap<>();
    /** The keys of code that belongs to no routine instance: the methods of routine values. */
    private final Map<Ir.Function, String> functionKeys = new java.util.IdentityHashMap<>();
    /** The field {@code pending} of the class {@code clu.Sig} of the program, once it is needed. */
    private java.lang.reflect.Field pending;
    /** The class-file context, which knows the superclasses of the generated classes. */
    private final ClassFile classFile;
    private final List<Object> constants = new ArrayList<>();
    private final Map<Object, Integer> constantIndex = new HashMap<>();
    /** The first error of a translation while the program runs. */
    private RuntimeException failure;

    private JvmProgram(Program program, World world, Options options) {
        this.world = world;
        this.index = new ProgramIndex(program, options.language());
        this.options = options;
        this.interpreter = new Interpreter(program, world, options.language());
        this.loader = new CluLoader(this, JvmProgram.class.getClassLoader());
        ClassHierarchyResolver generated = desc -> {
            String name = desc.packageName().isEmpty() ? desc.displayName()
                    : desc.packageName() + "." + desc.displayName();
            BodySpec body = bodies.get(name);
            if (body != null) {
                return ClassHierarchyResolver.ClassHierarchyInfo.ofClass(ClassDesc.of(body.base()));
            }
            if (interfaces.containsKey(name)) {
                return ClassHierarchyResolver.ClassHierarchyInfo.ofInterface();
            }
            if (bases.containsKey(name) || clones.containsKey(name) || instances.containsKey(name)
                    || holders.containsKey(name) || values.containsKey(name) || generics.containsKey(name)
                    || name.equals(Gen.SIG_CLASS)
                    || name.equals(Gen.ENV_CLASS)) {
                return ClassHierarchyResolver.ClassHierarchyInfo.ofClass(ConstantDescs.CD_Object);
            }
            return null;
        };
        this.classFile = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(generated.orElse(
                ClassHierarchyResolver.defaultResolver().orElse(
                        ClassHierarchyResolver.ofResourceParsing(JvmProgram.class.getClassLoader())))));
        // the operations of the interpreter that invoke routines written in CLU, such as
        // array[t]$similar, invoke the generated code
        interpreter.runCompiledRoutines((r, clusterArgs, routineArgs) ->
                new CompiledRoutine(this, new Ir.Instance(r, clusterArgs, routineArgs)));
    }

    /** The interface of routine values with these kinds. */
    record Iface(boolean iter, List<Ir.Kind> params, List<Ir.Kind> results) {
    }

    /**
     * The body class of a for statement over an iterator written in CLU.
     *
     * @param owner    the routine instance that contains the for statement
     * @param site     the for statement
     * @param shared   the variables of the routine that the body uses, which the class holds as
     *                 fields while the loop runs
     * @param hasUp    whether the body yields to the body of the loop over its own routine, which
     *                 it holds in the field {@code up}
     * @param base     the name of the abstract superclass, which declares {@code yield}
     * @param upBase   the name of the base class of the body in {@code up}, or {@code null}
     * @param yields   the kinds of the values the iterator yields to the body
     * @param key      the canonical key of the class
     */
    record BodySpec(Ir.Function owner, Ir.ForIter site, List<Ir.Var> shared, boolean hasUp, String base,
            String upBase, List<Ir.Kind> yields, String key) {

        /** The name of the field of a shared variable. */
        String field(Ir.Var v) {
            int i = shared.indexOf(v);
            if (i < 0) {
                throw new IllegalStateException(v + " is not shared with the body of " + key);
            }
            return v.name() + "$" + i;
        }
    }

    /** An iterator instance specialized to the body class {@code body}. */
    record CloneSpec(Ir.Instance iterator, String body) {
    }

    /**
     * Translates and runs a program.
     *
     * @param program a program unit with its library units, without errors, with an
     *                implementation for every module and with a procedure {@code start_up}
     * @return the exit status: 0, or {@link Interpreter#EXIT_FAILURE} after an unhandled exception
     * @throws Unsupported if the program uses a construct the back end does not translate yet
     */
    public static int run(Program program, World world, Options options) {
        return new JvmProgram(program, world, options).run();
    }

    private int run() {
        Symbol.Routine start = index.startUp();
        if (start == null) {
            throw new IllegalStateException("the program has no procedure start_up");
        }
        Ir.Instance main = new Ir.Instance(start, List.of(), List.of());
        precheck(main);
        String name = classFor(main);
        MethodHandle entry;
        try {
            loader.loadClass(Gen.ENV_CLASS).getField("world").set(null, world);
            Class<?> c = loader.loadClass(name);
            entry = MethodHandles.publicLookup().findStatic(c, "start_up", MethodType.methodType(void.class));
        } catch (ReflectiveOperationException | LinkageError e) {
            throw failure != null ? failure : new IllegalStateException(e);
        }
        int status = interpreter.execute(() -> {
            try {
                entry.invokeExact();
            } catch (RuntimeException | Error e) {
                throw e;
            } catch (Throwable t) {
                throw new IllegalStateException(t);
            }
        });
        if (failure != null) {
            throw failure;
        }
        return status;
    }

    /**
     * Translates the routine instances that can be reached from the main routine before the
     * program starts, so that a construct the back end cannot translate is found before the
     * program writes anything. Instances made by polymorphic recursion are translated when they
     * are first invoked.
     */
    private void precheck(Ir.Instance main) {
        Deque<Ir.Instance> work = new ArrayDeque<>();
        work.add(main);
        while (!work.isEmpty() && lowered.size() < 2000) {
            Ir.Instance inst = work.poll();
            if (lowered.containsKey(inst)) {
                continue;
            }
            Ir.Function f = Lower.function(index, inst);
            IrVerifier.verify(f);
            lowered.put(inst, f);
            List<Ir.Instance> callees = new ArrayList<>(IrVerifier.callees(f));
            for (Ir.Holder h = Lower.entryHolder(index, inst); h != null; h = Lower.clusterHolder(h)) {
                callees.addAll(IrVerifier.callees(owns(h).init()));
            }
            for (Ir.Instance callee : callees) {
                if (!lowered.containsKey(callee)) {
                    work.add(callee);
                }
            }
        }
    }

    ProgramIndex index() {
        return index;
    }

    Options options() {
        return options;
    }

    /** The name of the class of a routine instance. */
    String classFor(Ir.Instance instance) {
        String name = classNames.get(instance);
        if (name != null) {
            return name;
        }
        name = register(key(instance));
        classNames.put(instance, name);
        instances.put(name, instance);
        return name;
    }

    private String key(Ir.Instance instance) {
        Symbol.Routine r = instance.routine();
        boolean isLibrary = r.owner() != null ? r.owner().isLibrary() : index.isLibrary(r);
        return Names.key(instance, isLibrary);
    }

    /** The class name of a key, checked against the names of the other keys. */
    private String register(String key) {
        String name = Names.className(key);
        String other = keys.putIfAbsent(name, key);
        if (other != null && !other.equals(key)) {
            throw new IllegalStateException("two classes with the name " + name + ": " + key + " and " + other);
        }
        return name;
    }

    /** The translation of a routine instance. */
    Ir.Function function(Ir.Instance instance) {
        Ir.Function f = lowered.get(instance);
        if (f == null) {
            f = Lower.function(index, instance);
            IrVerifier.verify(f);
            lowered.put(instance, f);
        }
        return f;
    }

    /** The key of the code of a routine instance or of a routine value. */
    private String functionKey(Ir.Function f) {
        String key = functionKeys.get(f);
        return key != null ? key : key(f.instance());
    }

    /** The body class of a for statement over an iterator written in CLU. */
    BodySpec body(Ir.Function owner, Ir.ForIter site) {
        String name = register("b." + functionKey(owner) + "#" + site.site());
        BodySpec spec = bodies.get(name);
        if (spec == null) {
            List<Ir.Kind> yields = kinds((site.iterator() != null ? Lower.signature(site.iterator()) : site.type())
                    .results());
            boolean hasUp = owner.isIter() && Uses.containsYield(site.body());
            spec = new BodySpec(owner, site, Uses.shared(owner, site), hasUp, base(yields),
                    hasUp ? base(owner.yields()) : null, yields, keys.get(name));
            bodies.put(name, spec);
        }
        return spec;
    }

    BodySpec bodySpec(String className) {
        return bodies.get(className);
    }

    /** The name of the class of an iterator instance specialized to a body class. */
    String clone(Ir.Instance iterator, String bodyClass) {
        String name = register("c." + key(iterator) + "|" + keys.get(bodyClass));
        clones.putIfAbsent(name, new CloneSpec(iterator, bodyClass));
        return name;
    }

    /** The name of the abstract base class of bodies that take values of these kinds. */
    String base(List<Ir.Kind> kinds) {
        String name = register("y." + letters(kinds));
        bases.putIfAbsent(name, List.copyOf(kinds));
        return name;
    }

    /** Kinds as letters: i, l, b, c, re (real) and r (object). */
    private static String letters(List<Ir.Kind> kinds) {
        StringBuilder b = new StringBuilder();
        for (Ir.Kind k : kinds) {
            b.append(k.name().toLowerCase(java.util.Locale.ROOT).charAt(0)).append(k == Ir.Kind.REAL ? "e" : "");
        }
        return b.toString();
    }

    /** The name of the class of a home of own variables. */
    String holder(Ir.Holder h) {
        String name = holderNames.get(h);
        if (name == null) {
            String key = h.routine() != null ? "o." + key(h.routine())
                    : "o." + Names.clusterKey(h.cluster(), h.clusterArgs(), h.cluster().isLibrary());
            name = register(key);
            holderNames.put(h, name);
            holders.put(name, h);
        }
        return name;
    }

    /** The own variables of a home and their initialization. */
    Lower.Owns owns(Ir.Holder h) {
        Lower.Owns o = owns.get(h);
        if (o == null) {
            o = Lower.owns(index, h);
            IrVerifier.verify(o.init());
            owns.put(h, o);
        }
        return o;
    }

    /**
     * The class of the home a routine instance initializes when it is first invoked, or
     * {@code null} if neither it nor its cluster has own variables.
     */
    String entryHolder(Ir.Instance instance) {
        Ir.Holder h = Lower.entryHolder(index, instance);
        return h == null ? null : holder(h);
    }

    /** The class of the home of the own variables of the cluster of a routine's home, or {@code null}. */
    String clusterHolder(Ir.Holder h) {
        Ir.Holder c = Lower.clusterHolder(h);
        return c == null ? null : holder(c);
    }

    /** The name of the class of a routine value. */
    String value(Ir.RoutineValue v) {
        String name = valueNames.get(v.target());
        if (name == null) {
            String key = "v." + switch (v.target()) {
                case Ir.Instance inst -> key(inst);
                case Ir.BuiltinRef ref -> Names.builtinKey(ref.owner(), ref.name(), ref.typeArgs());
                default -> throw new IllegalStateException("a routine value of " + v.target());
            };
            name = register(key);
            valueNames.put(v.target(), name);
            values.put(name, v);
            functionKeys.put(v.wrapper(), key);
        }
        return name;
    }

    /** The name of the class of a {@link Ir.Generic} operation. */
    String generic(Ir.Generic g) {
        String name = genericNames.get(g);
        if (name == null) {
            name = register(genericKey(g));
            genericNames.put(g, name);
            generics.put(name, g);
        }
        return name;
    }

    private static String genericKey(Ir.Generic g) {
        return "g." + Names.builtinKey(g.owner(), g.name(), List.of());
    }

    /** The code of a {@link Ir.Generic} operation. */
    Ir.Function genericFunction(Ir.Generic g) {
        Ir.Function f = genericFunctions.get(g);
        if (f == null) {
            f = Lower.generic(index, g);
            IrVerifier.verify(f);
            genericFunctions.put(g, f);
            functionKeys.put(f, genericKey(g));
        }
        return f;
    }

    /** The name of the interface of routine values with these kinds. */
    String iface(boolean iter, List<Ir.Kind> params, List<Ir.Kind> results) {
        String name = register("p." + (iter ? "i." : "p.") + letters(params) + "." + letters(results));
        interfaces.putIfAbsent(name, new Iface(iter, List.copyOf(params), List.copyOf(results)));
        return name;
    }

    /**
     * The type of the method of routine values with these kinds: {@code call} takes the
     * arguments and returns the result, or an array of the results if there are several;
     * {@code iter} takes the arguments and a body and returns the status of the loop.
     */
    java.lang.constant.MethodTypeDesc valueMethodType(boolean iter, List<Ir.Kind> params, List<Ir.Kind> results) {
        if (iter) {
            return Gen.cloneType(params, ClassDesc.of(base(results)));
        }
        if (results.size() > 1) {
            java.lang.constant.MethodTypeDesc t = Gen.methodType(params, List.of());
            return t.changeReturnType(ConstantDescs.CD_Object.arrayType());
        }
        return Gen.methodType(params, results);
    }

    /** The class loader of the program. */
    CluLoader loader() {
        return loader;
    }

    /** Throws the pending exception of the program, if there is one, and clears it. */
    void throwPending() {
        try {
            if (pending == null) {
                pending = loader.loadClass(Gen.SIG_CLASS).getField("pending");
            }
            Object s = pending.get(null);
            if (s != null) {
                pending.set(null, null);
                throw (org.clu.rt.CluSignal) s;
            }
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private List<Ir.Kind> kinds(List<org.clu.sema.Type> types) {
        List<Ir.Kind> list = new ArrayList<>();
        for (org.clu.sema.Type t : types) {
            list.add(index.kind(t));
        }
        return list;
    }

    ClassFile classFile() {
        return classFile;
    }

    /** The number of a constant of the program, which {@link CluLoader#constant} returns. */
    int constant(Ir.BuiltinRef ref) {
        Integer i = constantIndex.get(ref);
        if (i == null) {
            i = constants.size();
            constants.add(interpreter.builtin(ref.owner(), ref.name(), ref.typeArgs()));
            constantIndex.put(ref, i);
        }
        return i;
    }

    Object constant(int index) {
        return constants.get(index);
    }

    /** Generates the class with the given name, or returns {@code null} if there is none. */
    byte[] generate(String className) {
        if (className.equals(Gen.SIG_CLASS)) {
            return Gen.signalClass();
        }
        if (className.equals(Gen.ENV_CLASS)) {
            return Gen.envClass();
        }
        try {
            byte[] bytes;
            if (instances.get(className) instanceof Ir.Instance inst) {
                bytes = new Gen(this, function(inst), className).generate();
            } else if (bodies.get(className) instanceof BodySpec body) {
                bytes = new Gen(this, body, className).generate();
            } else if (clones.get(className) instanceof CloneSpec clone) {
                bytes = new Gen(this, function(clone.iterator()), className, clone.body()).generate();
            } else if (bases.get(className) instanceof List<Ir.Kind> kinds) {
                bytes = Gen.baseClass(this, className, kinds);
            } else if (holders.get(className) instanceof Ir.Holder h) {
                bytes = new Gen(this, owns(h), className).generate();
            } else if (generics.get(className) instanceof Ir.Generic g) {
                bytes = new Gen(this, genericFunction(g), className).generate();
            } else if (values.get(className) instanceof Ir.RoutineValue v) {
                bytes = new Gen(this, v, className).generate();
            } else if (interfaces.get(className) instanceof Iface i) {
                bytes = Gen.interfaceClass(this, className, i.iter(), i.params(), i.results());
            } else {
                return null;
            }
            check(className, bytes);
            return bytes;
        } catch (RuntimeException e) {
            if (failure == null) {
                failure = e;
            }
            throw e;
        }
    }

    /** Checks the size of the methods of a generated class, verifies it and writes it out if asked to. */
    private void check(String className, byte[] bytes) {
        ClassModel model = classFile.parse(bytes);
        for (MethodModel m : model.methods()) {
            if (m.code().orElse(null) instanceof CodeAttribute code && code.codeLength() > HUGE_METHOD_LIMIT) {
                throw new Unsupported("method " + className + "." + m.methodName().stringValue() + " has "
                        + code.codeLength() + " bytes of code; methods are not cut yet");
            }
        }
        if (options.verify()) {
            List<VerifyError> errors = classFile.verify(bytes);
            if (!errors.isEmpty()) {
                StringBuilder b = new StringBuilder("generated class " + className + " does not verify:");
                errors.forEach(e -> b.append('\n').append(e.getMessage()));
                throw new IllegalStateException(b.toString());
            }
        }
        if (options.dump() != null) {
            try {
                Path file = options.dump().resolve(className.replace('.', '/') + ".class");
                Files.createDirectories(file.getParent());
                Files.write(file, bytes);
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        }
    }
}
