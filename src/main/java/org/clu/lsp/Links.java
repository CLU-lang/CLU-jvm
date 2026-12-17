package org.clu.lsp;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.clu.ast.Definition;
import org.clu.lex.Token;
import org.clu.lex.TokenKind;
import org.clu.parse.ParseResult;
import org.clu.source.SourceResolver;

/**
 * Document links: the file name of each {@code # include "file"} links to the file. The library
 * units of the program are named in the editor's settings, not in CLU text, so they have no
 * links. A file that does not exist gets no link; the include already has a diagnostic.
 */
final class Links {

    private Links() {
    }

    static List<Object> links(ParseResult parse, LineMap lines, Documents documents) {
        List<Object> result = new ArrayList<>();
        for (Definition d : parse.unit().definitions()) {
            if (!(d instanceof Definition.Directive x) || !x.name().text().equals("include") || x.argument() == null) {
                continue;
            }
            Token literal = null;
            for (Token t : parse.tokens()) {
                if (t.kind() == TokenKind.STRING_LIT && x.span().start() <= t.start() && t.end() <= x.span().end()) {
                    literal = t;
                    break;
                }
            }
            Path file;
            try {
                file = SourceResolver.includePath(parse.source(), x.argument());
            } catch (RuntimeException e) {
                continue;
            }
            if (literal == null || !Files.isRegularFile(file)) {
                continue;
            }
            result.add(Json.object("range", lines.range(literal.start(), literal.end()),
                    "target", documents.uriOf(file.toAbsolutePath().normalize())));
        }
        return result;
    }
}
