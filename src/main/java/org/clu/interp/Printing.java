package org.clu.interp;

import java.util.List;
import java.util.function.Consumer;

import org.clu.rt.CluArray;
import org.clu.rt.CluRoutine;
import org.clu.rt.CluSeq;
import org.clu.rt.Forms;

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

    void printChar(long c, Object ps) {
        text(ps, Forms.charForm((char) c));
    }

    /** A string; only the first {@code 16 * max_width + 4} characters, then {@code ...}. */
    void printString(String s, Object ps) {
        text(ps, Forms.stringForm(s, maxWidth(ps)));
    }

    /** {@code [low: e1, e2]}, with {@code [low..high: ...]} if the array is cut off. */
    void printArray(CluArray a, Object ps, Consumer<Object> element) {
        int size = a.size();
        text(ps, Forms.arrayHead(a, maxWidth(ps)));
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
