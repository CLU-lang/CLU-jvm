package org.clu.ast;

import java.util.List;

import org.clu.source.Span;

/** A type specification as written in the source. */
public sealed interface TypeSpec extends Node {

    /** The types that are reserved words without parameters. */
    enum BuiltinKind {
        ANY, BOOL, CHAR, CVT, INT, NULL, REAL, STRING, TYPE;

        public String spelling() {
            return name().toLowerCase(java.util.Locale.ROOT);
        }
    }

    /** The selector type generators. */
    enum SelectorKind {
        RECORD, STRUCT, ONEOF, VARIANT;

        public String spelling() {
            return name().toLowerCase(java.util.Locale.ROOT);
        }
    }

    /** {@code int}, {@code bool}, {@code cvt}, ... */
    record Builtin(BuiltinKind kind, Span span) implements TypeSpec {
    }

    /**
     * A type named by an identifier or by {@code array}, {@code sequence} or {@code rep}, with
     * optional parameters: {@code t}, {@code array[int]}, {@code table[string, int]}.
     *
     * @param name       the type or type generator; {@code array}, {@code sequence} and
     *                   {@code rep} appear as names with that text
     * @param parameters the actual parameters; a parameter that is a type is a
     *                   {@link Expr.TypeExpr} or, if it is a plain identifier, an
     *                   {@link Expr.Ident}
     */
    record Named(Name name, List<Expr> parameters, Span span) implements TypeSpec {
    }

    /** {@code record[a, b: int, c: string]} and the other selector types. */
    record Selector(SelectorKind kind, List<FieldSpec> fields, Span span) implements TypeSpec {
    }

    /** A user-defined selector type {@code name[a: int]}; only the compiler's own mode has them. */
    record NamedSelector(Name name, List<FieldSpec> fields, Span span) implements TypeSpec {
    }

    /** {@code proctype (int) returns (int) signals (e)} or the {@code itertype} form. */
    record Apply(boolean isIter, List<TypeSpec> arguments, List<TypeSpec> results,
            List<ExceptionSpec> signals, Span span) implements TypeSpec {
    }

    /** A type that could not be parsed. */
    record Bad(Span span) implements TypeSpec {
    }

    /** {@code a, b: int} inside a selector type. */
    record FieldSpec(List<Name> names, TypeSpec type, Span span) implements Node {
    }

    /** {@code name} or {@code name(type, ...)} in a {@code signals} list. */
    record ExceptionSpec(Name name, List<TypeSpec> types, Span span) implements Node {
    }
}
