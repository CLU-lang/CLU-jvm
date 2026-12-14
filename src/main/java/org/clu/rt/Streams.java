package org.clu.rt;

import java.io.IOException;
import java.nio.file.Files;
import java.time.LocalDateTime;
import java.time.ZoneId;

/**
 * The operations of {@code stream}, for both back ends. No stream is a terminal: the terminal
 * operations behave as the reference implementation does for files.
 */
public final class Streams {

    private Streams() {
    }

    private static CluSignal notPossible(String why) {
        return new CluSignal("not_possible", why);
    }

    public static CluStream primaryOutput(World w) {
        return w.output;
    }

    public static CluStream primaryInput(World w) {
        return w.input;
    }

    public static CluStream errorOutput(World w) {
        return w.error;
    }

    /** {@code stream$open} for the text of a file name. */
    public static CluStream open(World w, String fileName, String mode) {
        return w.open(fileName, mode);
    }

    public static void reset(CluStream s) {
        s.reset();
    }

    /** The text of the file name of a stream, for {@code get_name}. */
    public static String name(CluStream s) {
        return s.name();
    }

    public static boolean canRead(CluStream s) {
        return s.canRead();
    }

    public static boolean canWrite(CluStream s) {
        return s.canWrite();
    }

    public static char getc(CluStream s) {
        return (char) s.getc();
    }

    public static char peekc(CluStream s) {
        return (char) s.peekc();
    }

    public static boolean empty(CluStream s) {
        return s.empty();
    }

    /** {@code pending}: whether a character can be read without waiting. */
    public static boolean pending(CluStream s) {
        return !s.empty();
    }

    public static void putc(CluStream s, char c) {
        s.putc(c);
    }

    /** {@code getl}; reading the primary input first writes out the primary output. */
    public static String getl(World w, CluStream s) {
        if (s == w.input) {
            w.output.flush();
        }
        return s.getl();
    }

    /** {@code gets}; reading the primary input first writes out the primary output. */
    public static String gets(World w, CluStream s, String terminators) {
        if (s == w.input) {
            w.output.flush();
        }
        return s.gets(terminators);
    }

    /** {@code gets_image} and {@code getbuf}. */
    public static String getsImage(CluStream s, String terminators) {
        return s.gets(terminators);
    }

    public static void putl(CluStream s, String line) {
        s.putl(line);
    }

    public static void puts(CluStream s, String text) {
        s.puts(text);
    }

    public static void putzero(CluStream s, String text, long width) {
        s.putzero(text, width);
    }

    public static void putleft(CluStream s, String text, long width) {
        s.putleft(text, width);
    }

    public static void putright(CluStream s, String text, long width) {
        s.putright(text, width);
    }

    public static void putspace(CluStream s, long count) {
        s.putspace(count);
    }

    public static void flush(CluStream s) {
        s.flush();
    }

    public static void close(World w, CluStream s) {
        s.close(w.isStandard(s));
    }

    public static void abort(World w, CluStream s) {
        s.abort();
        w.files.remove(s);
    }

    public static boolean isClosed(CluStream s) {
        return s.isClosed();
    }

    public static long lineNumber(CluStream s) {
        return s.lineNumber();
    }

    public static CluStream createInput(String text) {
        return CluStream.ofString(text);
    }

    public static CluStream createOutput() {
        return CluStream.toString_();
    }

    public static String contents(CluStream s) {
        return s.contents();
    }

    /** {@code equal} and {@code similar}: the same stream. */
    public static boolean same(CluStream a, CluStream b) {
        return a == b;
    }

    public static void addScript(CluStream s, CluStream target) {
        s.addScript(target);
    }

    public static void removeScript(CluStream s, CluStream target) {
        s.removeScript(target);
    }

    public static void unscript(CluStream s) {
        s.unscript();
    }

    /** The streams {@code stream$scripts} yields, in order. */
    public static CluSeq scripts(CluStream s) {
        return new CluSeq(s.scripts().toArray());
    }

    /** The streams {@code stream$_open_streams} yields, in order. */
    public static CluSeq openStreams(World w) {
        return new CluSeq(w.openStreams().toArray());
    }

    /** {@code set_lineno} has no effect. */
    public static void setLineNumber(CluStream s, long line) {
    }

    /** {@code get_line_length} and {@code get_page_length}: no stream has a limit. */
    public static long noLimit(CluStream s) {
        throw new CluSignal("no_limit");
    }

    /**
     * The date of a stream, for {@code get_date}: the time of the last change of its file, or
     * the current time for a standard stream, as day, month, year, hour, minute and second.
     */
    public static long[] date(World w, CluStream s) {
        if (s.isClosed() || s.isStringInput() || s.isStringOutput()) {
            throw notPossible("cannot get date");
        }
        LocalDateTime d = LocalDateTime.now();
        try {
            if (!w.isStandard(s)) {
                d = LocalDateTime.ofInstant(Files.getLastModifiedTime(w.resolve(s.name())).toInstant(),
                        ZoneId.systemDefault());
            }
        } catch (IOException | java.nio.file.InvalidPathException e) {
            // the file is gone: its date is unknown, use the current one
        }
        return Sys.fields(d);
    }

    /** {@code set_date} is never possible. */
    public static void setDate(CluStream s, Object date) {
        throw notPossible("cannot set date");
    }

    public static boolean isTerminal(CluStream s) {
        return false;
    }

    public static boolean display(CluStream s, String text) {
        if (!s.canWrite()) {
            throw notPossible("cannot write to this stream");
        }
        return false;
    }

    public static void modifyDisplay(CluStream s, String terminators) {
        throw notPossible("not a terminal stream");
    }

    public static String getPrompt(CluStream s) {
        return "";
    }

    public static void setPrompt(CluStream s, String prompt) {
    }

    public static String getRescan(CluStream s) {
        return "";
    }

    public static void setRescan(CluStream s, String text) {
        throw notPossible("cannot rescan on this stream");
    }

    public static boolean getInputBuffered(CluStream s) {
        return s.canRead();
    }

    public static void setInputBuffered(CluStream s, boolean flag) {
        if (!s.canRead()) {
            throw notPossible("cannot read from this stream");
        }
        if (!flag) {
            throw notPossible("input is always buffered");
        }
    }

    public static boolean getOutputBuffered(CluStream s) {
        return s.isOutputBuffered();
    }

    public static void setOutputBuffered(CluStream s, boolean flag) {
        s.setOutputBuffered(flag);
    }

    public static boolean getEofFlag(CluStream s) {
        return !s.canWrite();
    }

    public static void setEofFlag(CluStream s, boolean flag) {
        boolean readOnly = !s.canWrite();
        if (readOnly && !flag) {
            throw notPossible("cannot disable eof on this stream");
        }
        if (!readOnly && flag) {
            throw notPossible("cannot enable eof on this stream");
        }
    }

    /** {@code _reset} has no effect. */
    public static void resetAll() {
    }

    public static void closeAll(World w) {
        w.closeAll();
    }
}
