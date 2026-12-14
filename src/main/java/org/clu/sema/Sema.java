package org.clu.sema;

import org.clu.LanguageOptions;
import org.clu.parse.ParseResult;
import org.clu.source.SourceResolver;

/** The static analysis: name resolution and type checking. */
public final class Sema {

    private Sema() {
    }

    /**
     * Analyzes a parsed source text. The analysis works on any tree, also on one with syntax
     * errors; what could not be parsed is skipped.
     */
    public static Analysis analyze(ParseResult parse) {
        return analyze(parse, LanguageOptions.DEFAULT, SourceResolver.FILES);
    }

    /**
     * Analyzes a parsed source text whose {@code # include} directives are resolved with
     * {@code resolver}; the included files are parsed with {@code options}.
     */
    public static Analysis analyze(ParseResult parse, LanguageOptions options, SourceResolver resolver) {
        Analysis analysis = new Analysis(parse);
        Scope global = new Scope(Library.get().scope, Scope.Level.GLOBAL);
        Checker checker = new Checker(analysis, global, false, false);
        checker.allowIncludes(parse.source(), resolver, options);
        checker.collect(parse.unit());
        checker.checkAll();
        checker.checkEquates(parse.unit());
        return analysis;
    }
}
