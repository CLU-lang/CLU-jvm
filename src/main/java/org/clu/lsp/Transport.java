package org.clu.lsp;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * The framing of the language server protocol: every message is a header of lines in ASCII,
 * among them {@code Content-Length}, an empty line, and a body of that many bytes of UTF-8.
 */
public final class Transport {

    /** The largest body that is accepted: 64 MiB. */
    private static final int MAX_BODY = 64 << 20;

    private final InputStream in;
    private final OutputStream out;

    public Transport(InputStream in, OutputStream out) {
        this.in = in;
        this.out = out;
    }

    /**
     * Reads the body of the next message.
     *
     * @return the body, or {@code null} if the stream ended before a message started
     * @throws IOException if the header is malformed or the stream ends inside a message
     */
    public String read() throws IOException {
        int length = -1;
        boolean any = false;
        while (true) {
            String line = headerLine(!any);
            if (line == null) {
                return null;
            }
            any = true;
            if (line.isEmpty()) {
                break;
            }
            int colon = line.indexOf(':');
            if (colon < 0) {
                throw new IOException("malformed header line: " + line);
            }
            String name = line.substring(0, colon).trim().toLowerCase(Locale.ROOT);
            if (name.equals("content-length")) {
                try {
                    length = Integer.parseInt(line.substring(colon + 1).trim());
                } catch (NumberFormatException e) {
                    throw new IOException("bad Content-Length: " + line);
                }
            }
        }
        if (length < 0 || length > MAX_BODY) {
            throw new IOException("missing or bad Content-Length");
        }
        byte[] body = in.readNBytes(length);
        if (body.length < length) {
            throw new EOFException("the stream ended inside a message");
        }
        return new String(body, StandardCharsets.UTF_8);
    }

    /** Reads a header line without its line end; {@code null} at the end of the stream if allowed. */
    private String headerLine(boolean endAllowed) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        while (true) {
            int c = in.read();
            if (c < 0) {
                if (endAllowed && b.size() == 0) {
                    return null;
                }
                throw new EOFException("the stream ended inside a header");
            }
            if (c == '\n') {
                String line = b.toString(StandardCharsets.US_ASCII);
                return line.endsWith("\r") ? line.substring(0, line.length() - 1) : line;
            }
            if (b.size() > 8192) {
                throw new IOException("header line too long");
            }
            b.write(c);
        }
    }

    /** Writes a message with the given body. Safe to call from several threads. */
    public void write(String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        byte[] header = ("Content-Length: " + bytes.length + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII);
        synchronized (out) {
            out.write(header);
            out.write(bytes);
            out.flush();
        }
    }
}
