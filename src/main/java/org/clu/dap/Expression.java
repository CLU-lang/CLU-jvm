package org.clu.dap;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Function;

import org.clu.interp.Activation;
import org.clu.sema.Snippet;
import org.clu.sema.Symbol;
import org.clu.sema.TypeArg;

/**
 * An expression of a breakpoint, a condition or a part of a log message, checked in the scope
 * of the first statement on its line.
 *
 * <p>In a routine with parameters, or in an operation of a cluster with parameters, an
 * expression may be wrong for every instance and right for some: {@code x + 1} with
 * {@code x: t} needs an {@code add} operation that the {@code where} clause does not require,
 * but {@code int} has one. Such an expression is checked again for each instance the program
 * comes to, and is wrong only where it does not fit.
 */
final class Expression {

    private final boolean condition;
    private final Function<Map<Symbol.Param, TypeArg>, Snippet> check;
    private final Snippet generic;
    private final boolean perInstance;
    /** The expression checked for each instance; changed by the program thread only. */
    private final Map<Map<Symbol.Param, TypeArg>, Snippet> instances = new HashMap<>();

    /**
     * @param condition     whether the expression is a condition, which must be of type bool
     * @param parameterized whether the routine or its cluster has parameters
     * @param check         checks the expression for an instance, given its actual
     *                      parameters, or for every instance, given none
     */
    Expression(boolean condition, boolean parameterized, Function<Map<Symbol.Param, TypeArg>, Snippet> check) {
        this.condition = condition;
        this.check = check;
        this.generic = check.apply(Map.of());
        this.perInstance = parameterized && !generic.syntaxError() && problem(generic) != null;
    }

    /**
     * The expression checked for every instance, which tells what is wrong with it if it is
     * not {@link #perInstance checked per instance}.
     */
    Snippet generic() {
        return generic;
    }

    /** Whether the expression is checked for each instance, as it is wrong for some. */
    boolean perInstance() {
        return perInstance;
    }

    /**
     * The expression checked for the routine instance of an activation.
     *
     * @throws IllegalStateException with a message for the user if it is wrong there
     */
    Snippet in(Activation a) {
        if (!perInstance) {
            return generic;
        }
        Snippet s = instances.computeIfAbsent(Map.copyOf(a.bindings()), check);
        String problem = problem(s);
        if (problem != null) {
            throw new IllegalStateException(problem);
        }
        return s;
    }

    /** What is wrong with a checked expression, or {@code null}. */
    private String problem(Snippet s) {
        if (s.error() != null) {
            return s.error();
        }
        return condition && !s.isBool() ? notBool(s) : null;
    }

    /** The message for a condition that is not of type bool. */
    static String notBool(Snippet s) {
        return "the condition must be of type bool, found " + s.type();
    }
}
