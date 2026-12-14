package org.clu.lex;

import org.clu.source.Span;

/**
 * A token.
 *
 * @param kind  the kind of token
 * @param span  the range of the token in the source text
 * @param value the value of the token: the lower-case name of an {@link TokenKind#IDENT}, the
 *              {@link Long} of an {@link TokenKind#INT_LIT}, the {@link Double} of a
 *              {@link TokenKind#REAL_LIT}, the {@link Character} of a {@link TokenKind#CHAR_LIT},
 *              the decoded {@link String} of a {@link TokenKind#STRING_LIT}; {@code null} for all
 *              other kinds and for a literal that is malformed
 */
public record Token(TokenKind kind, Span span, Object value) {

    public boolean is(TokenKind k) {
        return kind == k;
    }

    public int start() {
        return span.start();
    }

    public int end() {
        return span.end();
    }

    /** The name of an identifier, in lower case. */
    public String name() {
        return (String) value;
    }
}
