package org.clu.lsp;

import java.util.Arrays;
import java.util.Map;

/**
 * Converts between character offsets in a text and positions of the language server protocol:
 * a line, counted from 0, and a character in it, counted in UTF-16 units from 0. A Java
 * {@code char} is one UTF-16 unit, so a character is a {@code char} index in the line.
 *
 * <p>The protocol ends a line at {@code \n}, at {@code \r\n} and at a lone {@code \r}, while
 * {@link org.clu.source.SourceText} counts only {@code \n}. This map therefore keeps its own table
 * of lines.
 */
public final class LineMap {

    private final String text;
    /** Offset of the first character of each line. */
    private final int[] starts;
    /** Offset of the end of each line, before its line break. */
    private final int[] ends;

    public LineMap(String text) {
        this.text = text;
        int[] s = new int[16];
        int[] e = new int[16];
        int n = 0;
        int start = 0;
        int i = 0;
        while (true) {
            int end;
            int next;
            if (i >= text.length()) {
                end = text.length();
                next = -1;
            } else {
                char c = text.charAt(i);
                if (c == '\n') {
                    end = i;
                    next = i + 1;
                } else if (c == '\r') {
                    end = i;
                    next = i + 1 < text.length() && text.charAt(i + 1) == '\n' ? i + 2 : i + 1;
                } else {
                    i++;
                    continue;
                }
            }
            if (n == s.length) {
                s = Arrays.copyOf(s, n * 2);
                e = Arrays.copyOf(e, n * 2);
            }
            s[n] = start;
            e[n] = end;
            n++;
            if (next < 0) {
                break;
            }
            start = next;
            i = next;
        }
        this.starts = Arrays.copyOf(s, n);
        this.ends = Arrays.copyOf(e, n);
    }

    public String text() {
        return text;
    }

    public int lineCount() {
        return starts.length;
    }

    /**
     * The offset of a position. A line past the last line means the end of the text, and a
     * character past the end of its line means the end of the line.
     */
    public int offset(int line, int character) {
        if (line < 0) {
            return 0;
        }
        if (line >= starts.length) {
            return text.length();
        }
        int c = Math.max(0, character);
        return Math.min(starts[line] + c, ends[line]);
    }

    /** The line of an offset; an offset inside a line break belongs to the line it ends. */
    public int line(int offset) {
        int o = Math.max(0, Math.min(offset, text.length()));
        int i = Arrays.binarySearch(starts, o);
        return i >= 0 ? i : -i - 2;
    }

    /** The character of an offset in its line. */
    public int character(int offset) {
        int o = Math.max(0, Math.min(offset, text.length()));
        int line = line(o);
        return Math.min(o, ends[line]) - starts[line];
    }

    /** The protocol position {@code {line, character}} of an offset. */
    public Map<String, Object> position(int offset) {
        return Json.object("line", line(offset), "character", character(offset));
    }

    /** The protocol range {@code {start, end}} of two offsets. */
    public Map<String, Object> range(int start, int end) {
        return Json.object("start", position(start), "end", position(end));
    }

    /** The offset of a protocol position {@code {line, character}}. */
    public int offset(Map<?, ?> position) {
        return offset(intOf(position.get("line")), intOf(position.get("character")));
    }

    private static int intOf(Object o) {
        if (o instanceof Number n) {
            long v = n.longValue();
            return (int) Math.max(Integer.MIN_VALUE, Math.min(Integer.MAX_VALUE, v));
        }
        return 0;
    }
}
