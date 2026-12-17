package org.clu.dap;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;

import org.clu.lsp.Json;
import org.clu.lsp.Transport;

/**
 * A client for tests: runs a debug server in this JVM on piped streams, sends requests and
 * collects the responses and events.
 */
final class DapSession implements AutoCloseable {

    private static final long TIMEOUT_SECONDS = 60;

    private final QueuePipe toServer = new QueuePipe();
    private final QueuePipe fromServer = new QueuePipe();
    private final Transport client;
    private final BlockingQueue<Map<?, ?>> messages = new LinkedBlockingQueue<>();
    private final List<Map<?, ?>> kept = new ArrayList<>();
    private final AtomicInteger seq = new AtomicInteger(1);
    private final ByteArrayOutputStream logBytes = new ByteArrayOutputStream();
    /** The text of all output events so far, by category. */
    private final StringBuilder stdout = new StringBuilder();
    private final StringBuilder stderr = new StringBuilder();
    private final StringBuilder console = new StringBuilder();

    DapSession() throws IOException {
        InputStream serverIn = toServer.in;
        OutputStream serverOut = fromServer.out;
        client = new Transport(fromServer.in, toServer.out);
        PrintStream log = new PrintStream(logBytes, true, StandardCharsets.UTF_8);
        Thread server = new Thread(() -> {
            DebugServer.run(serverIn, serverOut, log, false, null);
            try {
                fromServer.out.close();
            } catch (IOException e) {
                // the reader ends anyway
            }
        }, "test-dap-server");
        server.setDaemon(true);
        server.start();
        Thread reader = new Thread(() -> {
            try {
                String body;
                while ((body = client.read()) != null) {
                    Map<?, ?> m = (Map<?, ?>) Json.parse(body);
                    if ("output".equals(m.get("event"))) {
                        Map<?, ?> b = (Map<?, ?>) m.get("body");
                        synchronized (stdout) {
                            ("stdout".equals(b.get("category")) ? stdout
                                    : "console".equals(b.get("category")) ? console : stderr).append(b.get("output"));
                        }
                    }
                    messages.add(m);
                }
            } catch (IOException e) {
                // the server closed its output
            }
        }, "test-dap-reader");
        reader.setDaemon(true);
        reader.start();
    }

    /** Sends a request and returns its response, successful or not. */
    Map<?, ?> call(String command, Object arguments) throws IOException {
        int s = seq.getAndIncrement();
        client.write(Json.write(Json.object("seq", s, "type", "request", "command", command, "arguments",
                arguments == null ? Map.of() : arguments)));
        return await(m -> "response".equals(m.get("type")) && Integer.valueOf(s).equals(intOrNull(m.get("request_seq"))));
    }

    /** Sends a request and returns the body of its response; fails if it did not succeed. */
    Map<?, ?> request(String command, Object arguments) throws IOException {
        Map<?, ?> response = call(command, arguments);
        if (!Boolean.TRUE.equals(response.get("success"))) {
            throw new AssertionError(command + " failed: " + response.get("message") + "\n" + log());
        }
        Object body = response.get("body");
        return body instanceof Map<?, ?> b ? b : Map.of();
    }

    /** Waits for an event. */
    Map<?, ?> event(String name) {
        Map<?, ?> m = await(e -> "event".equals(e.get("type")) && name.equals(e.get("event")));
        Object body = m.get("body");
        return body instanceof Map<?, ?> b ? b : Map.of();
    }

    /** Whether an event has come, without waiting. */
    boolean hasEvent(String name) {
        drain();
        for (Map<?, ?> m : kept) {
            if ("event".equals(m.get("type")) && name.equals(m.get("event"))) {
                return true;
            }
        }
        return false;
    }

    private void drain() {
        Map<?, ?> m;
        while ((m = messages.poll()) != null) {
            kept.add(m);
        }
    }

    Map<?, ?> await(Predicate<Map<?, ?>> wanted) {
        for (Map<?, ?> n : kept) {
            if (wanted.test(n)) {
                kept.remove(n);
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
                throw new AssertionError("no message came; the server logged:\n" + log() + "\nkept: " + kept);
            }
            if (wanted.test(m)) {
                return m;
            }
            kept.add(m);
        }
    }

    static Integer intOrNull(Object o) {
        return o instanceof Number n ? n.intValue() : null;
    }

    String stdout() {
        synchronized (stdout) {
            return stdout.toString();
        }
    }

    String stderr() {
        synchronized (stdout) {
            return stderr.toString();
        }
    }

    /** The text of the output events of the debugger itself, such as those of logpoints. */
    String console() {
        synchronized (stdout) {
            return console.toString();
        }
    }

    String log() {
        return logBytes.toString(StandardCharsets.UTF_8);
    }

    @Override
    public void close() throws IOException {
        try {
            call("disconnect", Map.of());
        } catch (IOException | AssertionError e) {
            // already gone
        }
        toServer.out.close();
    }
}
