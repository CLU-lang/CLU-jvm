package org.clu.lsp;

import java.io.IOException;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.io.PrintStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;

/**
 * A client for tests: runs a server in this JVM on piped streams, sends requests and
 * notifications, and collects what the server sends.
 */
final class LspSession implements AutoCloseable {

    private static final long TIMEOUT_SECONDS = 30;

    private final PipedOutputStream toServer = new PipedOutputStream();
    private final PipedInputStream fromServer = new PipedInputStream(1 << 20);
    private final Transport client;
    private final Thread serverThread;
    private final Thread readerThread;
    private final BlockingQueue<Map<?, ?>> messages = new LinkedBlockingQueue<>();
    private final List<Map<?, ?>> notifications = new ArrayList<>();
    private final AtomicInteger nextId = new AtomicInteger(1);
    private final ByteArrayOutputStream logBytes = new ByteArrayOutputStream();
    private volatile Integer exitStatus;

    LspSession() throws IOException {
        PipedInputStream serverIn = new PipedInputStream(toServer, 1 << 20);
        PipedOutputStream serverOut = new PipedOutputStream(fromServer);
        client = new Transport(fromServer, toServer);
        PrintStream log = new PrintStream(logBytes, true, StandardCharsets.UTF_8);
        Server server = new Server(serverIn, serverOut, log, 10);
        serverThread = new Thread(() -> {
            exitStatus = server.serve(serverIn);
            try {
                serverOut.close();
            } catch (IOException e) {
                // the reader ends anyway
            }
        }, "test-server");
        serverThread.setDaemon(true);
        serverThread.start();
        readerThread = new Thread(() -> {
            try {
                String body;
                while ((body = client.read()) != null) {
                    messages.add((Map<?, ?>) Json.parse(body));
                }
            } catch (IOException e) {
                // the server closed its output
            }
        }, "test-client-reader");
        readerThread.setDaemon(true);
        readerThread.start();
    }

    /** Starts the protocol with {@code initialize} and {@code initialized}. */
    Map<?, ?> initialize(Map<String, Object> initializationOptions) throws IOException {
        Map<?, ?> result = (Map<?, ?>) request("initialize",
                Json.object("processId", null, "rootUri", null, "capabilities", Map.of(),
                        "initializationOptions", initializationOptions));
        notify("initialized", Map.of());
        return result;
    }

    void notify(String method, Object params) throws IOException {
        client.write(Json.write(Json.object("jsonrpc", "2.0", "method", method, "params", params)));
    }

    /** Sends a request and returns its result; fails if the answer is an error. */
    Object request(String method, Object params) throws IOException {
        Map<?, ?> answer = call(method, params);
        if (answer.containsKey("error")) {
            throw new AssertionError(method + " failed: " + answer.get("error"));
        }
        return answer.get("result");
    }

    /** Sends a request and returns the whole answer. */
    Map<?, ?> call(String method, Object params) throws IOException {
        long id = nextId.getAndIncrement();
        client.write(Json.write(Json.object("jsonrpc", "2.0", "id", id, "method", method, "params", params)));
        return await(m -> Long.valueOf(id).equals(m.get("id")) && !m.containsKey("method"));
    }

    /** Sends a message as it is. */
    void send(String body) throws IOException {
        client.write(body);
    }

    /** Waits for the next message that matches; notifications before it are kept. */
    Map<?, ?> await(Predicate<Map<?, ?>> wanted) {
        for (Map<?, ?> n : notifications) {
            if (wanted.test(n)) {
                notifications.remove(n);
                return n;
            }
        }
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(TIMEOUT_SECONDS);
        while (true) {
            Map<?, ?> m;
            try {
                m = messages.poll(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
            } catch (InterruptedException e) {
                throw new AssertionError(e);
            }
            if (m == null) {
                throw new AssertionError("no message came; the server logged:\n" + log());
            }
            if (wanted.test(m)) {
                return m;
            }
            notifications.add(m);
        }
    }

    /** Waits for diagnostics of a document; with a version, for those of that version. */
    List<?> diagnostics(String uri, Integer version) {
        Map<?, ?> m = await(n -> "textDocument/publishDiagnostics".equals(n.get("method"))
                && uri.equals(((Map<?, ?>) n.get("params")).get("uri"))
                && (version == null || version.equals(intOrNull(((Map<?, ?>) n.get("params")).get("version")))));
        return (List<?>) ((Map<?, ?>) m.get("params")).get("diagnostics");
    }

    private static Integer intOrNull(Object o) {
        return o instanceof Number n ? n.intValue() : null;
    }

    void open(String uri, String text) throws IOException {
        notify("textDocument/didOpen", Json.object("textDocument",
                Json.object("uri", uri, "languageId", "clu", "version", 1, "text", text)));
    }

    void change(String uri, int version, String text) throws IOException {
        notify("textDocument/didChange", Json.object("textDocument", Json.object("uri", uri, "version", version),
                "contentChanges", List.of(Json.object("text", text))));
    }

    /** Ends the protocol with {@code shutdown} and {@code exit}; returns the exit status. */
    int shutdown() throws IOException, InterruptedException {
        request("shutdown", null);
        notify("exit", null);
        serverThread.join(TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS));
        return exitStatus;
    }

    Integer exitStatus() throws InterruptedException {
        serverThread.join(TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS));
        return exitStatus;
    }

    String log() {
        return logBytes.toString(StandardCharsets.UTF_8);
    }

    @Override
    public void close() throws IOException {
        toServer.close();
    }
}
