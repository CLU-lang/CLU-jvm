package org.clu.rt;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/**
 * A CLU istream: a file of binary words, read or written by the {@code encode} and
 * {@code decode} operations of the types.
 *
 * <p>The file is a sequence of 8-byte words, least significant byte first. An int is one word,
 * in two's complement. A string is its size, as an int, followed by its bytes and zero bytes up
 * to the end of the word. The format does not depend on the width of int; with a 32-bit int,
 * reading a word whose value is not an int signals {@code not_possible("bad format")}. A word
 * that the file ends in the middle of is not there: reading it signals {@code end_of_file}.
 *
 * <p>As in the reference implementation, what is written is buffered until the istream is
 * flushed or closed; a program that ends without closing an istream loses that part.
 */
public final class CluIstream {

    private static final int WORD = 8;
    private static final int BUFFER = 2048;

    private enum Mode { READ, WRITE, CLOSED }

    private final String name;
    private final Path path;
    private FileChannel channel;
    private Mode mode;
    /** Reading: the bytes read and not yet used, between position and limit. */
    private final ByteBuffer buffer = ByteBuffer.allocate(BUFFER).order(ByteOrder.LITTLE_ENDIAN);

    private CluIstream(String name, Path path, FileChannel channel, Mode mode) {
        this.name = name;
        this.path = path;
        this.channel = channel;
        this.mode = mode;
        if (mode == Mode.READ) {
            buffer.limit(0);
        }
    }

    /**
     * Opens a file for {@code "read"}, {@code "write"} (truncating it) or {@code "append"}.
     *
     * @param name the file name, as the program gave it
     * @param path the file
     */
    public static CluIstream open(String name, Path path, String access) {
        Mode mode;
        StandardOpenOption[] options;
        switch (access) {
            case "read" -> {
                mode = Mode.READ;
                options = new StandardOpenOption[] { StandardOpenOption.READ };
            }
            case "write" -> {
                mode = Mode.WRITE;
                options = new StandardOpenOption[] { StandardOpenOption.WRITE, StandardOpenOption.CREATE,
                        StandardOpenOption.TRUNCATE_EXISTING };
            }
            case "append" -> {
                mode = Mode.WRITE;
                options = new StandardOpenOption[] { StandardOpenOption.WRITE, StandardOpenOption.CREATE,
                        StandardOpenOption.APPEND };
            }
            default -> throw new CluSignal("not_possible", "bad access mode");
        }
        try {
            return new CluIstream(name, path, FileChannel.open(path, options), mode);
        } catch (IOException e) {
            throw new CluSignal("not_possible", "No such file or directory");
        }
    }

    public String name() {
        return name;
    }

    public Path path() {
        return path;
    }

    public boolean canRead() {
        return mode == Mode.READ;
    }

    public boolean canWrite() {
        return mode == Mode.WRITE;
    }

    public boolean isClosed() {
        return mode == Mode.CLOSED;
    }

    private static CluSignal notPossible(String why) {
        return new CluSignal("not_possible", why);
    }

    private static CluSignal badFormat() {
        return notPossible("bad format");
    }

    private static CluSignal ioError(IOException e) {
        String why = e.getMessage();
        return notPossible(why == null ? "input/output error" : why);
    }

    private void requireRead() {
        if (mode != Mode.READ) {
            throw notPossible("cannot read from this istream");
        }
    }

    private void requireWrite() {
        if (mode != Mode.WRITE) {
            throw notPossible("cannot write to this istream");
        }
    }

    // ---------------------------------------------------------------- reading

    /** Makes at least {@code n} bytes available, if the file has them; returns whether it has. */
    private boolean available(int n) {
        if (buffer.remaining() >= n) {
            return true;
        }
        buffer.compact();
        try {
            while (buffer.position() < n) {
                if (channel.read(buffer) < 0) {
                    break;
                }
            }
        } catch (IOException e) {
            buffer.flip();
            throw ioError(e);
        }
        buffer.flip();
        return buffer.remaining() >= n;
    }

    /** Whether no word is left to read. */
    public boolean empty() {
        requireRead();
        return !available(WORD);
    }

    private long getWord() {
        if (!available(WORD)) {
            throw new CluSignal("end_of_file");
        }
        return buffer.getLong();
    }

    /** Reads an int; {@code intBits} is the width of int. */
    public long geti(int intBits) {
        requireRead();
        long v = getWord();
        if (intBits == 32 && v != (int) v) {
            throw badFormat();
        }
        return v;
    }

    /** Reads a string. */
    public String getbv(int intBits) {
        long size = geti(intBits);
        if (size < 0 || size > Integer.MAX_VALUE - WORD) {
            throw badFormat();
        }
        int n = (int) size;
        byte[] bytes = new byte[Math.min(n, 1 << 16)];
        int got = 0;
        while (got < n) {
            int chunk = Math.min(n - got, BUFFER);
            if (!available(chunk)) {
                throw new CluSignal("end_of_file");
            }
            if (got + chunk > bytes.length) {
                bytes = java.util.Arrays.copyOf(bytes, (int) Math.min(n, 2L * (got + chunk)));
            }
            buffer.get(bytes, got, chunk);
            got += chunk;
        }
        int padding = (WORD - n % WORD) % WORD;
        if (padding > 0) {
            if (!available(padding)) {
                throw new CluSignal("end_of_file");
            }
            buffer.position(buffer.position() + padding);
        }
        return new String(bytes, 0, n, StandardCharsets.ISO_8859_1);
    }

    // ---------------------------------------------------------------- writing

    private void putWord(long v) {
        if (buffer.remaining() < WORD) {
            write();
        }
        buffer.putLong(v);
    }

    /** Writes an int. */
    public void puti(long v) {
        requireWrite();
        putWord(v);
    }

    /** Writes a string. */
    public void putbv(String s) {
        requireWrite();
        putWord(s.length());
        byte[] bytes = s.getBytes(StandardCharsets.ISO_8859_1);
        int done = 0;
        while (done < bytes.length) {
            if (!buffer.hasRemaining()) {
                write();
            }
            int chunk = Math.min(bytes.length - done, buffer.remaining());
            buffer.put(bytes, done, chunk);
            done += chunk;
        }
        int padding = (WORD - bytes.length % WORD) % WORD;
        for (int i = 0; i < padding; i++) {
            buffer.put((byte) 0);
        }
    }

    private void write() {
        buffer.flip();
        try {
            while (buffer.hasRemaining()) {
                channel.write(buffer);
            }
        } catch (IOException e) {
            throw ioError(e);
        } finally {
            buffer.clear();
        }
    }

    // ---------------------------------------------------------------- the stream

    /** Writes what is buffered; nothing for an istream that is read or closed. */
    public void flush() {
        if (mode == Mode.WRITE) {
            write();
        }
    }

    /** Starts over at the beginning of the file; what is buffered for writing is dropped. */
    public void reset() {
        if (mode == Mode.CLOSED) {
            return;
        }
        try {
            channel.position(0);
        } catch (IOException e) {
            throw ioError(e);
        }
        if (mode == Mode.READ) {
            buffer.limit(0);
        } else {
            buffer.clear();
        }
    }

    public void close() {
        try {
            if (mode == Mode.WRITE) {
                write();
            }
            if (mode != Mode.CLOSED) {
                channel.close();
            }
        } catch (IOException e) {
            throw ioError(e);
        } finally {
            mode = Mode.CLOSED;
        }
    }

    /** Closes without writing what is buffered. */
    public void abort() {
        try {
            if (mode != Mode.CLOSED) {
                channel.close();
            }
        } catch (IOException e) {
            // nothing to report
        } finally {
            mode = Mode.CLOSED;
        }
    }
}
