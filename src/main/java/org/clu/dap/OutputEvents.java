package org.clu.dap;

import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.function.BiConsumer;

/**
 * A stream of the program whose text goes to the client as {@code output} events. It is
 * buffered: the text is sent when it is flushed, when the buffer is full, and at a line end if
 * nothing was sent for a while. The bytes are decoded as UTF-8; a character cut in two by a
 * flush waits for its rest.
 */
final class OutputEvents extends OutputStream {

    private static final int SIZE = 8192;
    private static final long PAUSE_NANOS = 100_000_000L;

    private final String category;
    private final BiConsumer<String, String> sink;
    /** Flushed before this stream sends, so that both streams keep their order. */
    private final OutputStream before;
    private final ByteArrayOutputStream buffer = new ByteArrayOutputStream();
    private final CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPLACE)
            .onUnmappableCharacter(CodingErrorAction.REPLACE);
    private byte[] rest = new byte[0];
    private long last = System.nanoTime();

    /**
     * @param category the category of the events, {@code stdout} or {@code stderr}
     * @param sink     takes the category and the text
     * @param before   a stream to flush first, or {@code null}
     */
    OutputEvents(String category, BiConsumer<String, String> sink, OutputStream before) {
        this.category = category;
        this.sink = sink;
        this.before = before;
    }

    @Override
    public synchronized void write(int b) {
        buffer.write(b);
        if (buffer.size() >= SIZE || b == '\n' && System.nanoTime() - last > PAUSE_NANOS) {
            flush();
        }
    }

    @Override
    public synchronized void write(byte[] b, int off, int len) {
        buffer.write(b, off, len);
        if (buffer.size() >= SIZE) {
            flush();
        }
    }

    @Override
    public synchronized void flush() {
        if (buffer.size() == 0) {
            return;
        }
        if (before != null) {
            try {
                before.flush();
            } catch (java.io.IOException e) {
                // the other stream reports nothing
            }
        }
        byte[] bytes = buffer.toByteArray();
        buffer.reset();
        byte[] all = new byte[rest.length + bytes.length];
        System.arraycopy(rest, 0, all, 0, rest.length);
        System.arraycopy(bytes, 0, all, rest.length, bytes.length);
        ByteBuffer in = ByteBuffer.wrap(all);
        CharBuffer out = CharBuffer.allocate(all.length);
        decoder.decode(in, out, false);
        rest = new byte[in.remaining()];
        in.get(rest);
        out.flip();
        last = System.nanoTime();
        if (out.hasRemaining()) {
            sink.accept(category, out.toString());
        }
    }

    @Override
    public synchronized void close() {
        flush();
        if (rest.length > 0) {
            sink.accept(category, new String(rest, StandardCharsets.UTF_8));
            rest = new byte[0];
        }
    }
}
