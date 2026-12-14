package org.clu.ast;

import org.clu.source.Span;

/**
 * An occurrence of an identifier.
 *
 * @param text the identifier in lower case; CLU identifiers are case-insensitive. The spelling
 *             in the source is the text at {@code span}.
 * @param span the range of the identifier
 */
public record Name(String text, Span span) implements Node {

    @Override
    public String toString() {
        return text;
    }
}
