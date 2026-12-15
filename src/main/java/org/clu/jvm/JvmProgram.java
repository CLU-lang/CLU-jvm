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
import java.lang.reflect.AccessFlag;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.clu.LanguageOptions;
import org.clu.ir.Ir;
import org.clu.ir.IrVerifier;
import org.clu.ir.Lower;
import org.clu.ir.ProgramIndex;
import org.clu.ir.Unsupported;
import org.clu.rt.World;
import org.clu.sema.Program;
import org.clu.sema.Symbol;

/**
 * A program translated to JVM classes: the registry of its classes and its class loader.
 *
 * <p>Every class has a canonical key ({@link Names}), and its name is made from the key. A class
 * is defined when the JVM first needs it: taken from the compiled units if they have it, or
 * generated from the analysis of the program that has its code ({@link Realm}). The registry
 * remembers what each class is made of when another class first names it; a class that only a
 * compiled class names is made from its key alone ({@link KeyReader}).
 *
 * <p>The generated code needs nothing of the interpreter: the operations of the library are
 * generated code or static methods of the runtime ({@code org.clu.rt}), which the interpreter
 * shares. The environment of the program (the standard streams, files and the command line) is
 * a {@link World} in the class {@code clu.Env} of the program.
 */
public final class JvmProgram {

    /** The largest code of a method that HotSpot compiles. */
    public static final int HUGE_METHOD_LIMIT = 8000;

    /**
     * How a program is translated.
     *
     * @param language    the language options
     * @param cancellable whether the code checks for an interrupt of its thread in loops and
     *                    invocations, so that a program that does not end can be stopped; the
     *                    checks cost a hot loop up to three times its time, so the default is
     *                    {@code false} (property {@code clu.jvm.cancellable}), and only a host
     *                    that stops programs it keeps running, such as a test, turns them on
     * @param verify      whether every generated class is checked by the class-file verifier
     *                    before it is defined
     * @param dump        a directory to write the generated classes to, or {@code null}
     * @param decode      whether every class is made from its key, as if only a compiled class had
     *                    named it, instead of from what the class that names it registered: a
     *                    test of {@link KeyReader}
     * @param bundled     whether the classes of the library modules written in CLU are taken as
     *                    the build compiled them ({@link BundledLibrary}) instead of being generated
     */
    public record Options(LanguageOptions language, boolean cancellable, boolean verify, Path dump,
            boolean decode, boolean bundled, boolean cutEvery) {

        public static Options of(LanguageOptions language) {
            String dump = System.getProperty("clu.jvm.dump");
            return new Options(language,
                    Boolean.getBoolean("clu.jvm.cancellable"),
                    Boolean.getBoolean("clu.jvm.verify"),
                    dump == null ? null : Path.of(dump), Boolean.getBoolean("clu.jvm.decode"),
                    !"false".equals(System.getProperty("clu.jvm.bundled")),
                    "every".equals(System.getProperty("clu.cut")));
        }

        public Options withCancellable(boolean c) {
            return new Options(language, c, verify, dump, decode, bundled, cutEvery);
        }

        public Options withVerify(boolean v) {
            return new Options(language, cancellable, v, dump, decode, bundled, cutEvery);
        }

        public Options withDecode(boolean d) {
            return new Options(language, cancellable, verify, dump, d, bundled, cutEvery);
        }

        /** Writes the class files the program loads to {@code d} ({@code null}: none). */
        public Options withDump(Path d) {
            return new Options(language, cancellable, verify, d, decode, bundled, cutEvery);
        }

        public Options withBundled(boolean b) {
            return new Options(language, cancellable, verify, dump, decode, b, cutEvery);
        }

        /** Moves every statement to a method of its own, to test cutting. */
        public Options withCutEvery(boolean c) {
            return new Options(language, cancellable, verify, dump, decode, bundled, c);
        }
    }

    /** The interface of routine values with these kinds. */
    record Iface(boolean iter, List<Ir.Kind> params, List<Ir.Kind> results) {
    }

    /** The abstract base class of the bodies of loops that take values of these kinds. */
    record BaseSpec(List<Ir.Kind> kinds) {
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

    /** What a class is made from, and the realm that registered it. */
    private record Entry(Realm realm, Object spec) {
    }

    private final Options options;
    /** The environment of the program, which the class {@code clu.Env} holds for the generated code. */
    private final World world;
    private final CluLoader loader;
    /** The classes compiled ahead of time. */
    private final ClassPath classPath;
    /** The units given as source with the interfaces of the compiled units. */
    private final Realm front;
    /** The sources of all units, analyzed when first needed; {@code null} if the front has them all. */
    private final Supplier<Program> fullProgram;
    private Realm full;
    /** The key of each class name. */
    private final Map<String, String> keys = new HashMap<>();
    /** What each class is made from, as far as known. */
    private final Map<String, Entry> entries = new HashMap<>();
    /** The class-file context, which knows the superclasses of the generated classes. */
    private final ClassFile classFile;
    /** The first error of a translation while the program runs. */
    private RuntimeException failure;

    JvmProgram(Program front, Supplier<Program> fullProgram, ClassPath classPath, World world, Options options) {
        this.world = world;
        this.options = options;
        this.classPath = options.bundled()
                ? classPath.withLibrary(BundledLibrary.forWidth(options.language().intBits()))
                : classPath;
        this.fullProgram = fullProgram;
        this.front = new Realm(this, new ProgramIndex(front, options.language()));
        this.loader = new CluLoader(this, JvmProgram.class.getClassLoader());
        ClassHierarchyResolver generated = desc -> {
            String name = desc.packageName().isEmpty() ? desc.displayName()
                    : desc.packageName() + "." + desc.displayName();
            if (name.equals(Gen.SIG_CLASS) || name.equals(Gen.ENV_CLASS)) {
                return ClassHierarchyResolver.ClassHierarchyInfo.ofClass(ConstantDescs.CD_Object);
            }
            return name.startsWith(Names.INSTANCE_PACKAGE) ? hierarchy(name) : null;
        };
        this.classFile = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(generated.orElse(
                ClassHierarchyResolver.defaultResolver().orElse(
                        ClassHierarchyResolver.ofResourceParsing(JvmProgram.class.getClassLoader())))));
    }

    /**
     * Translates and runs a program whose units are all given as source.
     *
     * @param program a program unit with its library units, without errors, with an
     *                implementation for every module and with a procedure {@code start_up}
     * @return the exit status: 0, or {@link org.clu.rt.Execution#EXIT_FAILURE} after an unhandled exception
     * @throws Unsupported if the program uses a construct the back end does not translate yet
     */
    public static int run(Program program, World world, Options options) {
        return new JvmProgram(program, null, ClassPath.EMPTY, world, options).run();
    }

    /**
     * Runs a program that uses compiled units.
     *
     * @param front     the units given as source, the program among them unless it is compiled,
     *                  analyzed with the interfaces of the compiled units
     * @param full      the analysis of the sources of all units, the compiled ones included;
     *                  invoked only when a class must be generated from a compiled unit
     * @param classPath the compiled units, the program among them if it is compiled
     */
    public static int run(Program front, Supplier<Program> full, ClassPath classPath, World world, Options options) {
        return new JvmProgram(front, full, classPath, world, options).run();
    }

    private int run() {
        String name;
        Symbol.Routine start = front.index().startUp();
        if (start != null) {
            Ir.Instance main = new Ir.Instance(start, List.of(), List.of());
            precheck(main);
            name = front.classFor(main);
        } else {
            name = register("u.start_up");
        }
        MethodHandle entry;
        try {
            loader.loadClass(Gen.ENV_CLASS).getField("world").set(null, world);
            Class<?> c = loader.loadClass(name);
            entry = MethodHandles.publicLookup().findStatic(c, "start_up", MethodType.methodType(void.class));
        } catch (ReflectiveOperationException | LinkageError e) {
            throw failure != null ? failure : new IllegalStateException(e);
        }
        int status = org.clu.rt.Execution.run(world, () -> {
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
     * are first invoked, and those of compiled units are not translated here.
     */
    private void precheck(Ir.Instance main) {
        Deque<Ir.Instance> work = new ArrayDeque<>();
        work.add(main);
        while (!work.isEmpty() && front.loweredCount() < 2000) {
            Ir.Instance inst = work.poll();
            if (front.isLowered(inst) || !front.hasBody(inst)) {
                continue;
            }
            Ir.Function f = front.function(inst);
            List<Ir.Instance> callees = new ArrayList<>(IrVerifier.callees(f));
            for (Ir.Holder h = Lower.entryHolder(front.index(), inst); h != null; h = Lower.clusterHolder(h)) {
                callees.addAll(IrVerifier.callees(front.owns(h).init()));
            }
            for (Ir.Instance callee : callees) {
                if (!front.isLowered(callee)) {
                    work.add(callee);
                }
            }
        }
    }

    Options options() {
        return options;
    }

    ClassFile classFile() {
        return classFile;
    }

    Realm front() {
        return front;
    }

    /** The classes compiled ahead of time: of the compiled units and of the library. */
    ClassPath classPath() {
        return classPath;
    }

    // ---------------------------------------------------------------- names

    /**
     * Registers what the class of a key is made from, unless it is known already, and returns the
     * name of the class.
     */
    String define(String key, Object spec, Realm realm) {
        String name = register(key);
        if (!options.decode() || spec instanceof Ir.RoutineValue) {
            entries.putIfAbsent(name, new Entry(realm, spec));
        }
        return name;
    }

    /** The class name of a key, checked against the names of the other keys. */
    String register(String key) {
        String name = Names.className(key);
        String other = keys.putIfAbsent(name, key);
        if (other != null && !other.equals(key)) {
            throw new IllegalStateException("two classes with the name " + name + ": " + key + " and " + other);
        }
        return name;
    }

    /** The key of a class name. */
    String keyOf(String className) {
        String key = keys.get(className);
        if (key == null) {
            key = Names.key(className);
            if (key == null) {
                key = classPath.hashedKey(className);
            }
            if (key == null) {
                throw new IllegalStateException("no key for the class " + className);
            }
            keys.put(className, key);
        }
        return key;
    }

    /** The names of the classes registered so far and their keys. */
    Map<String, String> keys() {
        return keys;
    }

    /** What a class is made from, if a class that names it registered it. */
    Object registered(String className) {
        Entry e = entries.get(className);
        return e == null ? null : e.spec();
    }

    // ---------------------------------------------------------------- realms

    /** The realm that has the sources of all units. */
    private Realm full() {
        if (fullProgram == null) {
            return front;
        }
        if (full == null) {
            Program p = fullProgram.get();
            full = p == front.index().program() ? front : new Realm(this, new ProgramIndex(p, options.language()));
        }
        return full;
    }

    /**
     * What a class is made from, and the realm that can make it: the realm that registered it if
     * it has the code, otherwise a realm that has it, which reads the key.
     */
    Object[] entry(String className) {
        Entry e = entries.get(className);
        if (e == null || !e.realm().canGenerate(e.spec())) {
            String key = keyOf(className);
            Realm realm = front;
            Object spec = null;
            try {
                spec = front.decode(key);
            } catch (IllegalStateException ex) {
                if (fullProgram == null) {
                    throw ex;
                }
            }
            if (spec == null || !front.canGenerate(spec)) {
                realm = full();
                spec = realm.decode(key);
            }
            e = new Entry(realm, spec);
            entries.put(className, e);
        }
        return new Object[] { e.realm(), e.spec() };
    }

    /** The superclass of a class of the program, for the stack maps of the classes that use it. */
    private ClassHierarchyResolver.ClassHierarchyInfo hierarchy(String className) {
        byte[] compiled = classPath.find(className);
        if (compiled != null) {
            ClassModel model = ClassFile.of().parse(compiled);
            if (model.flags().has(AccessFlag.INTERFACE)) {
                return ClassHierarchyResolver.ClassHierarchyInfo.ofInterface();
            }
            return ClassHierarchyResolver.ClassHierarchyInfo.ofClass(
                    model.superclass().map(c -> c.asSymbol()).orElse(ConstantDescs.CD_Object));
        }
        return switch (entry(className)[1]) {
            case BodySpec body -> ClassHierarchyResolver.ClassHierarchyInfo.ofClass(ClassDesc.of(body.base()));
            case Iface i -> ClassHierarchyResolver.ClassHierarchyInfo.ofInterface();
            default -> ClassHierarchyResolver.ClassHierarchyInfo.ofClass(ConstantDescs.CD_Object);
        };
    }

    // ---------------------------------------------------------------- classes

    /** The class with the given name, or {@code null} if there is none. */
    byte[] generate(String className) {
        if (className.equals(Gen.SIG_CLASS)) {
            return Gen.signalClass();
        }
        if (className.equals(Gen.ENV_CLASS)) {
            return Gen.envClass();
        }
        if (!className.startsWith(Names.INSTANCE_PACKAGE)) {
            return null;
        }
        byte[] compiled = classPath.find(className);
        if (compiled != null) {
            return compiled;
        }
        try {
            return translate(className);
        } catch (RuntimeException e) {
            if (failure == null) {
                failure = e;
            }
            throw e;
        }
    }

    /** Generates a class of the program and checks it. */
    byte[] translate(String className) {
        Object[] e = entry(className);
        Realm realm = (Realm) e[0];
        byte[] bytes = Cuts.fit(classFile, className, cuts -> realm.generate(className, e[1], cuts),
                options.cutEvery());
        check(className, bytes);
        return bytes;
    }

    /** Checks the size of the methods of a generated class, verifies it and writes it out if asked to. */
    private void check(String className, byte[] bytes) {
        ClassModel model = classFile.parse(bytes);
        for (MethodModel m : model.methods()) {
            if (m.code().orElse(null) instanceof CodeAttribute code && code.codeLength() > HUGE_METHOD_LIMIT) {
                throw new IllegalStateException("method " + className + "." + m.methodName().stringValue()
                        + " has " + code.codeLength() + " bytes of code");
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
