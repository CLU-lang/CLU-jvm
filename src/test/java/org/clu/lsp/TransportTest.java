package org.clu.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.Test;

class TransportTest {

    private static Transport reading(String text) {
        return new Transport(new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)), new ByteArrayOutputStream());
    }

    @Test
    void readsSeveralMessagesAndExtraHeaders() throws IOException {
        Transport t = reading("Content-Length: 2\r\n\r\n{}Content-Type: application/vscode-jsonrpc; charset=utf-8\r\n"
                + "content-length: 4\r\n\r\n[1,2]");
        assertEquals("{}", t.read());
        assertEquals("[1,2", t.read());
    }

    @Test
    void countsBytesNotCharacters() throws IOException {
        String body = "\"\u00e4\u20ac\"";
        int bytes = body.getBytes(StandardCharsets.UTF_8).length;
        Transport t = reading("Content-Length: " + bytes + "\r\n\r\n" + body);
        assertEquals(body, t.read());
        assertNull(t.read());
    }

    @Test
    void readsBytesThatComeOneByOne() throws IOException {
        byte[] data = "Content-Length: 3\r\n\r\nabc".getBytes(StandardCharsets.US_ASCII);
        InputStream slow = new InputStream() {
            private int i;

            @Override
            public int read() {
                return i < data.length ? data[i++] : -1;
            }

            @Override
            public int read(byte[] b, int off, int len) {
                if (i >= data.length) {
                    return -1;
                }
                b[off] = data[i++];
                return 1;
            }
        };
        assertEquals("abc", new Transport(slow, new ByteArrayOutputStream()).read());
    }

    @Test
    void endsCleanlyOnlyBetweenMessages() throws IOException {
        assertNull(reading("").read());
        assertThrows(IOException.class, () -> reading("Content-Length: 5\r\n\r\nab").read());
        assertThrows(IOException.class, () -> reading("Content-Length: 5\r\n").read());
        assertThrows(IOException.class, () -> reading("Content-Type: x\r\n\r\n{}").read());
    }

    @Test
    void writesHeaderAndBody() throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        new Transport(new ByteArrayInputStream(new byte[0]), out).write("\"\u00e4\"");
        assertEquals("Content-Length: 4\r\n\r\n\"\u00e4\"", out.toString(StandardCharsets.UTF_8));
    }
}
