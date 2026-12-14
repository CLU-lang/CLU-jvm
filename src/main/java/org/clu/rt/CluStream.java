package org.clu.rt;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * A CLU stream: text input or output on a file, on the standard streams or on a string.
 * Characters are bytes; a string holds one character per byte.
 */
public final class CluStream {

    private static final int EOF = -1;
    private static final int NONE = -2;

    private final String name;
    private InputStream in;
    private OutputStream out;
    /** Collects the output of a string stream. */
    private ByteArrayOutputStream contents;
    /** A character read ahead by {@link #peekc()}, or {@link #NONE}. */
    private int peeked = NONE;
    private boolean closed;
    private int line = 1;
    /** Streams that get a copy of everything read from or written to this one. */
    private final List<CluStream> scripts = new ArrayList<>();
    /** Whether output is flushed after every operation. */
    private boolean unbuffered;

    private CluStream(String name, InputStream in, OutputStream out) {
        this.name = name;
        this.in = in;
        this.out = out;
    }

    public static CluStream reading(String name, InputStream in) {
        return new CluStream(name, in, null);
    }

    public static CluStream writing(String name, OutputStream out) {
        return new CluStream(name, null, out);
    }

    /** A stream that reads the characters of a string. */
    public static CluStream ofString(String s) {
        return new CluStream("", new java.io.ByteArrayInputStream(s.getBytes(StandardCharsets.ISO_8859_1)), null);
    }

    /** A stream that collects its output, see {@link #contents()}. */
    public static CluStream toString_() {
        CluStream s = new CluStream("", null, null);
        s.contents = new ByteArrayOutputStream();
        s.out = s.contents;
        return s;
    }

    public String name() {
        return name;
    }

    public boolean canRead() {
        return !closed && in != null;
    }

    public boolean canWrite() {
        return !closed && out != null;
    }

    public boolean isClosed() {
        return closed;
    }

    /** Whether this stream reads the characters of a string. */
    public boolean isStringInput() {
        return in instanceof java.io.ByteArrayInputStream;
    }

    /** Whether this stream collects its output in a string. */
    public boolean isStringOutput() {
        return contents != null;
    }

    // ---------------------------------------------------------------- scripts

    /** The streams this one is scripted to, and theirs, starting with this one. */
    private void allScripts(List<CluStream> into) {
        into.add(this);
        for (CluStream s : scripts) {
            s.allScripts(into);
        }
    }

    /**
     * Makes {@code target} get a copy of what is read from or written to this stream. Signals
     * {@code script_failed} if {@code target} cannot be written or if that would make a cycle.
     */
    public void addScript(CluStream target) {
        if (target.closed || target.out == null) {
            throw new CluSignal("script_failed");
        }
        List<CluStream> mine = new ArrayList<>();
        allScripts(mine);
        List<CluStream> theirs = new ArrayList<>();
        target.allScripts(theirs);
        if (theirs.contains(this) || mine.contains(target)) {
            throw new CluSignal("script_failed");
        }
        scripts.add(target);
    }

    public void removeScript(CluStream target) {
        scripts.remove(target);
    }

    public void unscript() {
        scripts.clear();
    }

    public List<CluStream> scripts() {
        return List.copyOf(scripts);
    }

    private void script(String s) {
        for (CluStream target : scripts) {
            try {
                target.puts(s);
            } catch (CluSignal e) {
                if (!e.name.equals("not_possible")) {
                    throw e;
                }
            }
        }
    }

    private void script(int c) {
        if (!scripts.isEmpty()) {
            script(String.valueOf((char) c));
        }
    }

    // ---------------------------------------------------------------- flags

    public boolean isOutputBuffered() {
        return canWrite() && !unbuffered;
    }

    public void setOutputBuffered(boolean flag) {
        if (contents != null) {
            throw notPossible("output is always buffered");
        }
        if (!canWrite()) {
            throw notPossible("cannot write to this stream");
        }
        if (!flag) {
            flush();
        }
        unbuffered = !flag;
    }

    private void written() {
        if (unbuffered) {
            flush();
        }
    }

    public int lineNumber() {
        return line;
    }

    private static CluSignal notPossible(String why) {
        return new CluSignal("not_possible", why);
    }

    private int read() {
        if (!canRead()) {
            throw notPossible("cannot read from this stream");
        }
        if (peeked != NONE) {
            int c = peeked;
            peeked = NONE;
            return c;
        }
        try {
            return in.read();
        } catch (IOException e) {
            throw notPossible(String.valueOf(e.getMessage()));
        }
    }

    /** The next character without consuming it; signals {@code end_of_file} at the end. */
    public int peekc() {
        int c = read();
        peeked = c;
        if (c == EOF) {
            throw new CluSignal("end_of_file");
        }
        return c;
    }

    public int getc() {
        int c = read();
        if (c == EOF) {
            peeked = EOF;
            throw new CluSignal("end_of_file");
        }
        if (c == '\n') {
            line++;
        }
        script(c);
        return c;
    }

    public boolean empty() {
        int c = read();
        peeked = c;
        return c == EOF;
    }

    /**
     * Reads up to, and not including, the first character that is in {@code terminators}.
     * Signals {@code end_of_file} if there is nothing left to read.
     */
    public String gets(String terminators) {
        int c = read();
        if (c == EOF) {
            peeked = EOF;
            throw new CluSignal("end_of_file");
        }
        StringBuilder b = new StringBuilder();
        while (c != EOF && terminators.indexOf(c) < 0) {
            if (c == '\n') {
                line++;
            }
            b.append((char) c);
            c = read();
        }
        peeked = c;
        String s = b.toString();
        if (!scripts.isEmpty()) {
            script(s);
        }
        return s;
    }

    /** Reads a line and consumes the line end. */
    public String getl() {
        String s = gets("\n");
        int c = read();
        if (c == '\n') {
            line++;
            script(c);
        } else {
            peeked = c;
        }
        return s;
    }

    public void putc(int c) {
        if (!canWrite()) {
            throw notPossible("cannot write to this stream");
        }
        try {
            out.write(c);
        } catch (IOException e) {
            throw notPossible(String.valueOf(e.getMessage()));
        }
        script(c);
        written();
    }

    public void puts(String s) {
        if (!canWrite()) {
            throw notPossible("cannot write to this stream");
        }
        try {
            for (int i = 0; i < s.length(); i++) {
                out.write(s.charAt(i));
            }
        } catch (IOException e) {
            throw notPossible(String.valueOf(e.getMessage()));
        }
        if (!scripts.isEmpty()) {
            script(s);
        }
        written();
    }

    public void putl(String s) {
        puts(s);
        putc('\n');
    }

    public void putspace(long count) {
        if (count < 0) {
            throw new CluSignal("negative_field_width");
        }
        for (long i = 0; i < count; i++) {
            putc(' ');
        }
    }

    public void putleft(String s, long width) {
        if (width < 0) {
            throw new CluSignal("negative_field_width");
        }
        puts(s);
        putspace(Math.max(0, width - s.length()));
    }

    public void putright(String s, long width) {
        if (width < 0) {
            throw new CluSignal("negative_field_width");
        }
        putspace(Math.max(0, width - s.length()));
        puts(s);
    }

    /** Writes {@code s} padded to {@code width} with zeros before its first digit or period. */
    public void putzero(String s, long width) {
        if (width < 0) {
            throw new CluSignal("negative_field_width");
        }
        long diff = width - s.length();
        boolean inserted = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (!inserted && (c == '.' || c >= '0' && c <= '9')) {
                inserted = true;
                for (; diff > 0; diff--) {
                    putc('0');
                }
            }
            putc(c);
        }
        if (!inserted) {
            for (; diff > 0; diff--) {
                putc('0');
            }
        }
    }

    /** Starts over: a string output stream becomes empty, a string input stream is read again. */
    public void reset() {
        if (contents != null) {
            contents.reset();
        } else if (in instanceof java.io.ByteArrayInputStream bytes) {
            bytes.reset();
            peeked = NONE;
            line = 1;
        } else if (closed) {
            throw notPossible("stream is closed");
        }
    }

    /** What has been written to a string stream. */
    public String contents() {
        if (contents == null) {
            throw notPossible("not a string output stream");
        }
        return new String(contents.toByteArray(), StandardCharsets.ISO_8859_1);
    }

    public void flush() {
        if (out != null && !closed) {
            try {
                out.flush();
            } catch (IOException e) {
                throw notPossible(String.valueOf(e.getMessage()));
            }
        }
    }

    /**
     * Closes the stream without flushing it; what is still buffered is lost. Errors are ignored.
     */
    public void abort() {
        if (closed) {
            return;
        }
        closed = true;
        scripts.clear();
        try {
            if (in != null) {
                in.close();
            }
        } catch (IOException e) {
            // aborting cannot fail
        }
    }

    /** Closes the stream. The standard streams are only flushed. */
    public void close(boolean standard) {
        if (closed) {
            return;
        }
        flush();
        if (standard) {
            return;
        }
        closed = true;
        try {
            if (in != null) {
                in.close();
            }
            if (out != null && contents == null) {
                out.close();
            }
        } catch (IOException e) {
            throw notPossible(String.valueOf(e.getMessage()));
        }
    }
}
