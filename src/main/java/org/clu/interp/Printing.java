package org.clu.interp;

import java.util.List;
import java.util.function.Consumer;

import org.clu.rt.CluArray;
import org.clu.rt.CluRoutine;
import org.clu.rt.CluSeq;

/**
 * The print operations of the built-in types. They write to a {@code pstream}, the library
 * cluster written in CLU, through its operations {@code text}, {@code textc}, {@code start},
 * {@code stop} and {@code pause}, which take care of indentation and of cutting off output
 * that is too deep or too wide. The output is that of the reference implementation.
 */
final class Printing {

    private final Interpreter in;
    private CluRoutine text;
    private CluRoutine start;
    private CluRoutine stop;
    private CluRoutine pause;
    private CluRoutine maxWidth;

    Printing(Interpreter in) {
        this.in = in;
    }

    private CluRoutine op(String name) {
        return in.libraryOperation("pstream", name);
    }

    void text(Object ps, String s) {
        if (text == null) {
            text = op("text");
        }
        text.call(new Object[] { ps, s });
    }

    private boolean call(CluRoutine r, Object ps, String s) {
        return (Long) r.call(new Object[] { ps, s }) != 0;
    }

    /** Starts a new level; false if nothing more is printed at this level. */
    boolean start(Object ps, String s) {
        if (start == null) {
            start = op("start");
        }
        return call(start, ps, s);
    }

    void stop(Object ps, String s) {
        if (stop == null) {
            stop = op("stop");
        }
        call(stop, ps, s);
    }

    /** Separates two items of a level; false if the rest of the level is cut off. */
    boolean pause(Object ps, String s) {
        if (pause == null) {
            pause = op("pause");
        }
        return call(pause, ps, s);
    }

    private long maxWidth(Object ps) {
        if (maxWidth == null) {
            maxWidth = op("get_max_width");
        }
        return (Long) maxWidth.call(new Object[] { ps });
    }

    /**
     * Appends the printed form of a character: printable ASCII stands for itself, except the
     * quote and the backslash; control characters are written as {@code \n}, {@code \t},
     * {@code \p}, {@code \b}, {@code \r}, {@code \v} or {@code \^X}, delete as {@code \^?}; a
     * character with the eighth bit set gets the prefix {@code \&} if its lower seven bits are
     * printable and is written as {@code \!X} otherwise.
     */
    private static void escape(StringBuilder b, int c, char quote) {
        boolean meta = (c & 0x80) != 0;
        int low = c & 0x7f;
        if (low == 0x7f) {
            b.append(meta ? "\\!" : "\\^").append('?');
        } else if (low == quote || low == '\\') {
            b.append(meta ? "\\&" : "\\").append((char) low);
        } else if (low >= ' ') {
            b.append(meta ? "\\&" : "").append((char) low);
        } else if (meta) {
            b.append("\\!").append((char) (low + 0x40));
        } else {
            switch (low) {
                case '\n' -> b.append("\\n");
                case '\t' -> b.append("\\t");
                case '\f' -> b.append("\\p");
                case '\b' -> b.append("\\b");
                case '\r' -> b.append("\\r");
                case 0x0B -> b.append("\\v");
                default -> b.append("\\^").append((char) (low + 0x40));
            }
        }
    }

    void printChar(long c, Object ps) {
        StringBuilder b = new StringBuilder("'");
        escape(b, (int) c, '\'');
        text(ps, b.append('\'').toString());
    }

    /** A string; only the first {@code 16 * max_width + 4} characters, then {@code ...}. */
    void printString(String s, Object ps) {
        long limit = maxWidth(ps) * 16 + 4;
        StringBuilder b = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) {
            if (i >= limit) {
                b.append("...");
                break;
            }
            escape(b, s.charAt(i), '"');
        }
        text(ps, b.append('"').toString());
    }

    /** {@code [low: e1, e2]}, with {@code [low..high: ...]} if the array is cut off. */
    void printArray(CluArray a, Object ps, Consumer<Object> element) {
        int size = a.size();
        String head = "[" + a.low();
        if (size >= maxWidth(ps)) {
            head += ".." + a.high();
        }
        text(ps, head);
        if (start(ps, ": ") && size != 0) {
            for (int i = 0; i < size; i++) {
                if (i != 0 && !pause(ps, ",")) {
                    break;
                }
                element.accept(a.at(i));
            }
        }
        stop(ps, "]");
    }

    /** {@code [e1, e2]}. */
    void printSequence(CluSeq s, Object ps, Consumer<Object> element) {
        if (start(ps, "[") && s.size() != 0) {
            for (int i = 0; i < s.size(); i++) {
                if (i != 0 && !pause(ps, ",")) {
                    break;
                }
                element.accept(s.at(i));
            }
        }
        stop(ps, "]");
    }

    /** A record or struct: {@code {a: 1, b: 2}}, the fields in alphabetical order. */
    void printFields(List<String> names, Object[] values, Object ps, List<Consumer<Object>> printers) {
        if (start(ps, "{")) {
            for (int i = 0; i < values.length; i++) {
                if (i != 0 && !pause(ps, ",")) {
                    break;
                }
                text(ps, names.get(i));
                text(ps, ": ");
                printers.get(i).accept(values[i]);
            }
        }
        stop(ps, "}");
    }

    /** A oneof or variant: {@code <tag: value>}. */
    void printTagged(String tag, Object value, Object ps, Consumer<Object> printer) {
        if (start(ps, "<")) {
            text(ps, tag);
            text(ps, ": ");
            printer.accept(value);
        }
        stop(ps, ">");
    }
}
