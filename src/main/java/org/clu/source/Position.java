package org.clu.source;

/**
 * A position in a source text.
 *
 * @param line   line number, starting at 1
 * @param column column number in characters, starting at 1
 */
public record Position(int line, int column) {

    @Override
    public String toString() {
        return line + ":" + column;
    }
}
