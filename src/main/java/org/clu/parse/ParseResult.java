package org.clu.parse;

import java.util.List;

import org.clu.ast.CompilationUnit;
import org.clu.diag.Diagnostic;
import org.clu.diag.Severity;
import org.clu.lex.Token;
import org.clu.source.SourceText;

/**
 * The result of parsing one source text.
 *
 * @param source      the text
 * @param tokens      all tokens in source order, including comments and illegal characters
 * @param unit        the syntax tree; it exists even if there are errors
 * @param diagnostics the lexical and syntactic problems, in the order they were found
 */
public record ParseResult(SourceText source, List<Token> tokens, CompilationUnit unit,
        List<Diagnostic> diagnostics) {

    public boolean hasErrors() {
        return diagnostics.stream().anyMatch(d -> d.severity() == Severity.ERROR);
    }
}
