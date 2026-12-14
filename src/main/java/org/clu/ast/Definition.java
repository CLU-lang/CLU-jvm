package org.clu.ast;

import java.util.List;

import org.clu.source.Span;

/** A definition at the top level of a source file. */
public sealed interface Definition extends Node permits Definition.Routine, Definition.Cluster,
        Definition.Directive, Equate {

    /**
     * A procedure or iterator.
     *
     * @param name       the routine name
     * @param isIter     whether this is an iterator
     * @param parameters the declarations between {@code [} and {@code ]}
     * @param arguments  the formal arguments
     * @param results    the {@code returns} or {@code yields} types
     * @param signals    the {@code signals} list
     * @param where      the restrictions on the parameters
     * @param equates    the equates at the start of the body
     * @param owns       the own variables
     * @param body       the statements
     * @param endName    the name after the final {@code end}, or {@code null} if it is missing
     * @param header     the range from the name to the end of the heading
     */
    record Routine(Name name, boolean isIter, List<Stmt.Decl> parameters, List<Stmt.Decl> arguments,
            List<TypeSpec> results, List<TypeSpec.ExceptionSpec> signals, List<Equate.Restriction> where,
            List<Equate> equates, List<Own> owns, List<Stmt> body, Name endName, Span header, Span span)
            implements Definition {
    }

    /**
     * {@code own a, b: int} or {@code own a: int := e}.
     *
     * @param value the initial value, or {@code null}
     */
    record Own(List<Stmt.Decl> decls, Expr value, Span span) implements Node {
    }

    /**
     * A cluster.
     *
     * @param operations the names listed after {@code is}
     * @param routines   the routines, in source order
     * @param endName    the name after the final {@code end}, or {@code null} if it is missing
     * @param header     the range from the name to the end of the heading
     */
    record Cluster(Name name, List<Stmt.Decl> parameters, List<Name> operations,
            List<Equate.Restriction> where, List<Equate> equates, List<Own> owns, List<Routine> routines,
            Name endName, Span header, Span span) implements Definition {
    }

    /**
     * A compiler directive: {@code # include "file"}, {@code # extend}, {@code # normal}.
     *
     * @param name     the directive name
     * @param argument the file name of an include, or {@code null}
     */
    record Directive(Name name, String argument, Span span) implements Definition {
    }
}
