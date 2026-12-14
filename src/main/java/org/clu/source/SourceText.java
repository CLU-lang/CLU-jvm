package org.clu.source;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

/**
 * An immutable source text with a name and a line table.
 *
 * <p>CLU characters are 8 bits wide. A text read from a file is decoded as ISO-8859-1, so that
 * every byte of the file is one character of the text and offsets are byte offsets. A text that
 * comes from an editor is used as it is.
 */
public final class SourceText {

    private final String name;
    private final String text;
    private final int[] lineStarts;

    public SourceText(String name, String text) {
        this.name = name;
        this.text = text;
        int[] starts = new int[16];
        int n = 1;
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) == '\n') {
                if (n == starts.length) {
                    starts = Arrays.copyOf(starts, n * 2);
                }
                starts[n++] = i + 1;
            }
        }
        this.lineStarts = Arrays.copyOf(starts, n);
    }

    /** Reads a file, one character per byte. */
    public static SourceText read(Path file) throws IOException {
        return new SourceText(file.toString(), new String(Files.readAllBytes(file), StandardCharsets.ISO_8859_1));
    }

    public String name() {
        return name;
    }

    public String text() {
        return text;
    }

    public int length() {
        return text.length();
    }

    public int lineCount() {
        return lineStarts.length;
    }

    /** Offset of the first character of a line; lines start at 1. */
    public int lineStart(int line) {
        return lineStarts[line - 1];
    }

    public Position position(int offset) {
        int i = Arrays.binarySearch(lineStarts, offset);
        int line = i >= 0 ? i : -i - 2;
        return new Position(line + 1, offset - lineStarts[line] + 1);
    }

    /** The offset of a position; the column is clamped to the end of the text. */
    public int offset(Position position) {
        return Math.min(lineStarts[position.line() - 1] + position.column() - 1, text.length());
    }

    public String slice(Span span) {
        return text.substring(span.start(), span.end());
    }
}
