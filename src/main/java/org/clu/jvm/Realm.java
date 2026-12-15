package org.clu.jvm;

import java.lang.classfile.ClassFile;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.clu.ir.Ir;
import org.clu.ir.IrVerifier;
import org.clu.ir.Lower;
import org.clu.ir.ProgramIndex;
import org.clu.ir.Uses;
import org.clu.sema.Symbol;
import org.clu.sema.Type;

/**
 * One view of a program from which the back end generates classes: the analysis of its units,
 * with the translations made from it.
 *
 * <p>A program has one realm, or two when it uses compiled units. The first realm has the units
 * given as source and only the interfaces of the compiled units; it is all a program needs as
 * long as the classes of the compiled units are there. The second realm has the sources of all
 * units and is made only when a class of a compiled unit must be generated after all. The realms
 * meet only in class names: the code of one realm invokes the classes of the other by name, and
 * a class name stands for the same code in both.
 */
final class Realm {

    private final JvmProgram program;
    private final ProgramIndex index;
    /** The translations of the routine instances. */
    private final Map<Ir.Instance, Ir.Function> lowered = new HashMap<>();
    private final Map<Ir.Instance, String> classNames = new HashMap<>();
    private final Map<Ir.Holder, String> holderNames = new HashMap<>();
    /** The own variables of each home and their initialization. */
    private final Map<Ir.Holder, Lower.Owns> owns = new HashMap<>();
    private final Map<Object, String> valueNames = new HashMap<>();
    private final Map<Ir.Generic, String> genericNames = new HashMap<>();
    private final Map<Ir.Generic, Ir.Function> genericFunctions = new HashMap<>();
    /** The keys of code that belongs to no routine instance: the methods of routine values and generic operations. */
    private final Map<Ir.Function, String> functionKeys = new IdentityHashMap<>();

    Realm(JvmProgram program, ProgramIndex index) {
        this.program = program;
        this.index = index;
    }

    ProgramIndex index() {
        return index;
    }

    JvmProgram.Options options() {
        return program.options();
    }

    ClassFile classFile() {
        return program.classFile();
    }

    // ---------------------------------------------------------------- routine instances

    /** The name of the class of a routine instance. */
    String classFor(Ir.Instance instance) {
        String name = classNames.get(instance);
        if (name == null) {
            name = program.define(key(instance), instance, this);
            classNames.put(instance, name);
        }
        return name;
    }

    String key(Ir.Instance instance) {
        Symbol.Routine r = instance.routine();
        boolean isLibrary = r.owner() != null ? r.owner().isLibrary() : index.isLibrary(r);
        return Names.key(instance, isLibrary);
    }

    /** Whether this realm has the body of a routine instance, so that it can translate it. */
    boolean hasBody(Ir.Instance instance) {
        return index.hasBody(instance.routine());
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

    /** Whether a routine instance was translated already. */
    boolean isLowered(Ir.Instance instance) {
        return lowered.containsKey(instance);
    }

    int loweredCount() {
        return lowered.size();
    }

    /** The key of the code of a routine instance, a routine value or a generic operation. */
    String functionKey(Ir.Function f) {
        String key = functionKeys.get(f);
        return key != null ? key : key(f.instance());
    }

    // ---------------------------------------------------------------- iterators

    /** The body class of a for statement over an iterator written in CLU. */
    JvmProgram.BodySpec body(Ir.Function owner, Ir.ForIter site) {
        String key = "b." + functionKey(owner) + "#" + site.site();
        List<Ir.Kind> yields = kinds((site.iterator() != null ? Lower.signature(site.iterator()) : site.type())
                .results());
        boolean hasUp = owner.isIter() && Uses.containsYield(site.body());
        JvmProgram.BodySpec spec = new JvmProgram.BodySpec(owner, site, Uses.shared(owner, site), hasUp, base(yields),
                hasUp ? base(owner.yields()) : null, yields, key);
        program.define(key, spec, this);
        return spec;
    }

    /** The name of the class of an iterator instance specialized to a body class. */
    String clone(Ir.Instance iterator, String bodyClass) {
        return program.define("c." + key(iterator) + "|" + program.keyOf(bodyClass),
                new JvmProgram.CloneSpec(iterator, bodyClass), this);
    }

    /** The name of the abstract base class of bodies that take values of these kinds. */
    String base(List<Ir.Kind> kinds) {
        return program.define("y." + letters(kinds), new JvmProgram.BaseSpec(List.copyOf(kinds)), this);
    }

    /** Kinds as letters: i, l, b, c, re (real) and r (object). */
    static String letters(List<Ir.Kind> kinds) {
        StringBuilder b = new StringBuilder();
        for (Ir.Kind k : kinds) {
            b.append(k.name().toLowerCase(Locale.ROOT).charAt(0)).append(k == Ir.Kind.REAL ? "e" : "");
        }
        return b.toString();
    }

    // ---------------------------------------------------------------- own variables

    /** The name of the class of a home of own variables. */
    String holder(Ir.Holder h) {
        String name = holderNames.get(h);
        if (name == null) {
            String key = h.routine() != null ? "o." + key(h.routine())
                    : "o." + Names.clusterKey(h.cluster(), h.clusterArgs(), h.cluster().isLibrary());
            name = program.define(key, h, this);
            holderNames.put(h, name);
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

    // ---------------------------------------------------------------- routine values

    /** The name of the class of a routine value. */
    String value(Ir.RoutineValue v) {
        String name = valueNames.get(v.target());
        if (name == null) {
            String key = "v." + switch (v.target()) {
                case Ir.Instance inst -> key(inst);
                case Ir.BuiltinRef ref -> Names.builtinKey(ref.owner(), ref.name(), ref.typeArgs());
                default -> throw new IllegalStateException("a routine value of " + v.target());
            };
            name = program.define(key, v, this);
            valueNames.put(v.target(), name);
            functionKeys.put(v.wrapper(), key);
        }
        return name;
    }

    /** The name of the interface of routine values with these kinds. */
    String iface(boolean iter, List<Ir.Kind> params, List<Ir.Kind> results) {
        return program.define("p." + (iter ? "i." : "p.") + letters(params) + "." + letters(results),
                new JvmProgram.Iface(iter, List.copyOf(params), List.copyOf(results)), this);
    }

    /**
     * The type of the method of routine values with these kinds: {@code call} takes the
     * arguments and returns the result, or an array of the results if there are several;
     * {@code iter} takes the arguments and a body and returns the status of the loop.
     */
    MethodTypeDesc valueMethodType(boolean iter, List<Ir.Kind> params, List<Ir.Kind> results) {
        if (iter) {
            return Gen.cloneType(params, ClassDesc.of(base(results)));
        }
        if (results.size() > 1) {
            MethodTypeDesc t = Gen.methodType(params, List.of());
            return t.changeReturnType(ConstantDescs.CD_Object.arrayType());
        }
        return Gen.methodType(params, results);
    }

    // ---------------------------------------------------------------- generic operations

    /** The name of the class of a {@link Ir.Generic} operation. */
    String generic(Ir.Generic g) {
        String name = genericNames.get(g);
        if (name == null) {
            name = program.define(genericKey(g), g, this);
            genericNames.put(g, name);
        }
        return name;
    }

    static String genericKey(Ir.Generic g) {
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

    private List<Ir.Kind> kinds(List<Type> types) {
        List<Ir.Kind> list = new ArrayList<>();
        for (Type t : types) {
            list.add(index.kind(t));
        }
        return list;
    }

    // ---------------------------------------------------------------- classes

    /**
     * Whether this realm can generate the class of a spec: it has the code the class is made
     * from. A realm that has only the interface of a compiled unit cannot generate the classes
     * of its routines.
     */
    boolean canGenerate(Object spec) {
        return switch (spec) {
            case Ir.Instance inst -> hasBody(inst);
            case JvmProgram.CloneSpec clone -> hasBody(clone.iterator());
            case Ir.Holder h -> h.routine() != null ? hasBody(h.routine()) : !h.cluster().isSpecification();
            default -> true;
        };
    }

    /** Generates the class of a spec. */
    byte[] generate(String className, Object spec, Cuts cuts) {
        return switch (spec) {
            case Ir.Instance inst -> new Gen(this, function(inst), className).cuts(cuts).generate();
            case JvmProgram.BodySpec body -> new Gen(this, body, className).cuts(cuts).generate();
            case JvmProgram.CloneSpec clone -> new Gen(this, function(clone.iterator()), className, clone.body())
                    .cuts(cuts).generate();
            case JvmProgram.BaseSpec base -> Gen.baseClass(this, className, base.kinds());
            case Ir.Holder h -> new Gen(this, owns(h), className).cuts(cuts).generate();
            case Ir.Generic g -> new Gen(this, genericFunction(g), className).cuts(cuts).generate();
            case Ir.RoutineValue v -> new Gen(this, v, className).cuts(cuts).generate();
            case JvmProgram.Iface i -> Gen.interfaceClass(this, className, i.iter(), i.params(), i.results());
            default -> throw new IllegalStateException("no class for " + spec);
        };
    }

    /**
     * What the class of a key is made from, found from the key alone: the routine instance, the
     * body of a for statement and so on, with the symbols of this realm.
     */
    Object decode(String key) {
        if (key.startsWith("b.")) {
            int hash = key.lastIndexOf('#');
            String owner = key.substring(2, hash);
            int site = Integer.parseInt(key.substring(hash + 1));
            Ir.Function f = switch (decode(owner)) {
                case Ir.Instance inst -> function(inst);
                case Ir.Generic g -> genericFunction(g);
                case Ir.RoutineValue v -> v.wrapper();
                default -> throw new IllegalStateException("no code for " + owner);
            };
            for (Ir.ForIter s : Uses.forStatements(f.body())) {
                if (s.site() == site) {
                    return body(f, s);
                }
            }
            throw new IllegalStateException("no for statement " + site + " in " + owner);
        }
        if (key.startsWith("c.")) {
            String rest = key.substring(2);
            int n = KeyReader.instanceLength(index, rest);
            if (n >= rest.length() || rest.charAt(n) != '|') {
                throw new IllegalStateException("cannot read the key " + key);
            }
            Ir.Instance iterator = KeyReader.instance(index, rest.substring(0, n));
            String body = program.register(rest.substring(n + 1));
            return new JvmProgram.CloneSpec(iterator, body);
        }
        if (key.startsWith("v.")) {
            Object v = program.registered(Names.className(key));
            if (v instanceof Ir.RoutineValue) {
                return v;
            }
            throw new IllegalStateException("the routine value " + key + " cannot be made from its key");
        }
        return KeyReader.spec(index, key);
    }
}
