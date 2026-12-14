package org.clu.jvm;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.ArrayList;
import java.util.List;

import org.clu.ir.Ir;
import org.clu.ir.Lower;
import org.clu.rt.CluRoutine;
import org.clu.rt.Reals;
import org.clu.sema.Type;

/**
 * A routine instance written in CLU as the interpreter's operations see it. Operations that the
 * back end takes from the interpreter, such as {@code array[t]$similar} or {@code print}, invoke
 * routines of the program through such objects, which run the generated code: every routine
 * instance exists once, with one set of own variables.
 *
 * <p>Arguments and results are boxed the interpreter's way: int, bool, char and real as a
 * {@code Long}.
 */
final class CompiledRoutine extends CluRoutine {

    private final JvmProgram program;
    private final Ir.Instance instance;
    private final List<Ir.Kind> params = new ArrayList<>();
    private final List<Ir.Kind> results = new ArrayList<>();
    private final boolean iter;
    private Class<?> owner;
    private MethodHandle handle;

    CompiledRoutine(JvmProgram program, Ir.Instance instance) {
        this.program = program;
        this.instance = instance;
        Type.ApplyType signature = Lower.signature(instance);
        for (Type t : signature.args()) {
            params.add(program.index().kind(t));
        }
        for (Type t : signature.results()) {
            results.add(program.index().kind(t));
        }
        this.iter = signature.isIter();
    }

    @Override
    public String name() {
        return Lower.name(instance);
    }

    private void link() {
        if (handle != null) {
            return;
        }
        try {
            owner = program.loader().loadClass(program.classFor(instance));
            Class<?>[] types = new Class<?>[params.size()];
            for (int i = 0; i < types.length; i++) {
                types[i] = javaType(params.get(i));
            }
            Class<?> result = results.isEmpty() ? void.class : javaType(results.get(0));
            handle = MethodHandles.publicLookup().findStatic(owner, instance.routine().name(),
                    MethodType.methodType(result, types));
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("cannot link " + name(), e);
        }
    }

    private static Class<?> javaType(Ir.Kind kind) {
        return switch (kind) {
            case INT -> int.class;
            case LONG -> long.class;
            case BOOL -> boolean.class;
            case CHAR -> char.class;
            case REAL -> float.class;
            case REF -> Object.class;
        };
    }

    @Override
    public Object call(Object[] args) {
        if (iter) {
            return super.call(args);
        }
        link();
        Object[] a = new Object[args.length];
        for (int i = 0; i < args.length; i++) {
            a[i] = unbox(args[i], params.get(i));
        }
        Object r;
        try {
            r = handle.invokeWithArguments(a);
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable t) {
            throw new IllegalStateException(t);
        }
        program.throwPending();
        if (results.isEmpty()) {
            return null;
        }
        Object first = box(r, results.get(0));
        if (results.size() == 1) {
            return first;
        }
        Object[] all = new Object[results.size()];
        all[0] = first;
        try {
            for (int i = 1; i < all.length; i++) {
                all[i] = box(owner.getField("r" + i).get(null), results.get(i));
            }
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
        return all;
    }

    /** A value boxed the interpreter's way as the Java object for its kind. */
    private static Object unbox(Object value, Ir.Kind kind) {
        return switch (kind) {
            case INT -> (int) (long) (Long) value;
            case LONG -> value;
            case BOOL -> (long) (Long) value != 0;
            case CHAR -> (char) (long) (Long) value;
            case REAL -> Reals.of((Long) value);
            case REF -> value;
        };
    }

    /** The Java object for a kind boxed the interpreter's way. */
    private static Object box(Object value, Ir.Kind kind) {
        return switch (kind) {
            case INT -> (long) (Integer) value;
            case LONG -> value;
            case BOOL -> (Boolean) value ? 1L : 0L;
            case CHAR -> (long) (Character) value;
            case REAL -> Reals.bits((Float) value);
            case REF -> value;
        };
    }
}
