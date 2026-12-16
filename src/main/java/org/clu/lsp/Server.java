package org.clu.lsp;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * The CLU language server: the language server protocol over a pair of streams.
 *
 * <p>A reader thread decodes the messages and hands them to one worker thread, which does all the
 * work in the order the messages came; the worker owns all state. The analysis after a change
 * waits a short time, so that typing does not start one analysis per key; a request that needs
 * the analysis of a document gets it at once.
 */
public final class Server {

    /** Error codes of JSON-RPC and the protocol. */
    static final int PARSE_ERROR = -32700;
    static final int INVALID_REQUEST = -32600;
    static final int METHOD_NOT_FOUND = -32601;
    static final int INVALID_PARAMS = -32602;
    static final int INTERNAL_ERROR = -32603;
    static final int SERVER_NOT_INITIALIZED = -32002;
    static final int REQUEST_CANCELLED = -32800;

    /** An error answer to a request. */
    static final class ResponseError extends RuntimeException {
        private static final long serialVersionUID = 1L;
        final int code;

        ResponseError(int code, String message) {
            super(message);
            this.code = code;
        }
    }

    /** The stack of the worker thread: the front end recurses over deeply nested text. */
    private static final long STACK_SIZE = 256L << 20;

    private final Transport transport;
    private final PrintStream log;
    private final long delayMillis;
    private final ScheduledThreadPoolExecutor worker;
    private final Workspace workspace = new Workspace();
    private final Features features = new Features(workspace, this::showWarning);
    private final Set<Object> cancelled = ConcurrentHashMap.newKeySet();
    private final CountDownLatch done = new CountDownLatch(1);
    private volatile int exitStatus = 1;

    // State of the worker thread.
    private boolean initialized;
    private boolean shutdown;
    private final Set<String> dirty = new LinkedHashSet<>();
    private ScheduledFuture<?> pending;
    /** For each open document, the URIs its last diagnostics went to. */
    private final Map<String, Set<String>> published = new HashMap<>();

    Server(InputStream in, OutputStream out, PrintStream log, long delayMillis) {
        this.transport = new Transport(in, out);
        this.log = log;
        this.delayMillis = delayMillis;
        this.worker = new ScheduledThreadPoolExecutor(1, r -> {
            Thread t = new Thread(null, r, "clu-lsp-worker", STACK_SIZE);
            t.setDaemon(true);
            return t;
        });
        this.worker.setRemoveOnCancelPolicy(true);
    }

    /**
     * Serves the protocol until the client sends {@code exit} or the input ends.
     *
     * @return the exit status: 0 after {@code shutdown} and {@code exit}, else 1
     */
    public static int run(InputStream in, OutputStream out, PrintStream log) {
        return new Server(in, out, log, 150).serve(in);
    }

    int serve(InputStream in) {
        Thread reader = new Thread(this::readLoop, "clu-lsp-reader");
        reader.setDaemon(true);
        reader.start();
        try {
            done.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        worker.shutdownNow();
        return exitStatus;
    }

    private void readLoop() {
        try {
            while (true) {
                String body = transport.read();
                if (body == null) {
                    log.println("clu-lsp: the input ended");
                    break;
                }
                Object message;
                try {
                    message = Json.parse(body);
                } catch (Json.JsonException e) {
                    log.println("clu-lsp: malformed message: " + e.getMessage());
                    send(error(null, PARSE_ERROR, e.getMessage()));
                    continue;
                }
                if (!(message instanceof Map<?, ?> m)) {
                    send(error(null, INVALID_REQUEST, "a message must be an object"));
                    continue;
                }
                if ("$/cancelRequest".equals(m.get("method")) && m.get("params") instanceof Map<?, ?> p
                        && p.get("id") != null) {
                    cancelled.add(p.get("id"));
                    continue;
                }
                worker.execute(() -> dispatch(m));
            }
        } catch (IOException e) {
            log.println("clu-lsp: cannot read the input: " + e.getMessage());
        } catch (RuntimeException e) {
            log.println("clu-lsp: the reader failed: " + e);
        }
        done.countDown();
    }

    // ---------------------------------------------------------------- dispatch (worker thread)

    private void dispatch(Map<?, ?> message) {
        Object id = message.get("id");
        Object method = message.get("method");
        Map<?, ?> params = message.get("params") instanceof Map<?, ?> p ? p : Map.of();
        if (!(method instanceof String name)) {
            return; // an answer to a request of the server; the server sends none
        }
        boolean request = message.containsKey("id");
        if (!request) {
            try {
                notification(name, params);
            } catch (Throwable t) {
                log.println("clu-lsp: " + name + " failed: " + t);
                logTrace(t);
            }
            return;
        }
        if (cancelled.remove(id)) {
            send(error(id, REQUEST_CANCELLED, "cancelled"));
            return;
        }
        try {
            send(result(id, request(name, params)));
        } catch (ResponseError e) {
            send(error(id, e.code, e.getMessage()));
        } catch (Throwable t) {
            log.println("clu-lsp: " + name + " failed: " + t);
            logTrace(t);
            send(error(id, INTERNAL_ERROR, "the server failed: " + t));
        }
    }

    private Object request(String method, Map<?, ?> params) {
        if (method.equals("initialize")) {
            initialized = true;
            return initialize(params);
        }
        if (!initialized) {
            throw new ResponseError(SERVER_NOT_INITIALIZED, "the server is not initialized");
        }
        if (shutdown) {
            throw new ResponseError(INVALID_REQUEST, "the server is shutting down");
        }
        if (method.equals("shutdown")) {
            shutdown = true;
            return null;
        }
        Object result = features.request(method, params);
        if (result == Features.UNKNOWN) {
            throw new ResponseError(METHOD_NOT_FOUND, "unknown method " + method);
        }
        return result;
    }

    private void notification(String method, Map<?, ?> params) {
        switch (method) {
            case "exit" -> {
                exitStatus = shutdown ? 0 : 1;
                done.countDown();
            }
            case "textDocument/didOpen" -> {
                Map<?, ?> doc = map(params.get("textDocument"));
                String uri = string(doc.get("uri"));
                workspace.documents().put(new Documents.Document(uri, integer(doc.get("version")), string(doc.get("text"))));
                workspace.forget(uri);
                Documents.Document d = workspace.documents().get(uri);
                changed(d.path());
                schedule();
                publish(uri);
            }
            case "textDocument/didChange" -> {
                Map<?, ?> doc = map(params.get("textDocument"));
                String uri = string(doc.get("uri"));
                Documents.Document old = workspace.documents().get(uri);
                if (old == null) {
                    return;
                }
                String text = old.text();
                if (params.get("contentChanges") instanceof List<?> changes) {
                    for (Object c : changes) {
                        Map<?, ?> change = map(c);
                        if (change.get("range") instanceof Map<?, ?> range) {
                            // Only full changes are announced, but an incremental one is applied too.
                            LineMap lines = new LineMap(text);
                            int start = lines.offset(map(range.get("start")));
                            int end = lines.offset(map(range.get("end")));
                            text = text.substring(0, start) + string(change.get("text")) + text.substring(Math.max(start, end));
                        } else {
                            text = string(change.get("text"));
                        }
                    }
                }
                Object version = doc.get("version");
                workspace.documents().put(new Documents.Document(uri,
                        version instanceof Number ? integer(version) : old.version() + 1, text));
                dirty.add(uri);
                changed(old.path());
                schedule();
            }
            case "textDocument/didClose" -> {
                String uri = string(map(params.get("textDocument")).get("uri"));
                Documents.Document d = workspace.documents().remove(uri);
                workspace.forget(uri);
                dirty.remove(uri);
                Set<String> old = published.remove(uri);
                if (old != null) {
                    for (String u : old) {
                        publishDiagnostics(u, null, List.of());
                    }
                }
                if (d != null) {
                    changed(d.path());
                    schedule();
                }
            }
            case "workspace/didChangeWatchedFiles" -> {
                if (params.get("changes") instanceof List<?> changes) {
                    for (Object c : changes) {
                        Path p = Uris.path(string(map(c).get("uri")));
                        if (p != null && workspace.documents().at(p) == null) {
                            changed(p);
                        }
                    }
                    schedule();
                }
            }
            default -> {
                // initialized, didSave, didChangeConfiguration (the client restarts the server
                // when a setting changes), $/setTrace and others need nothing
            }
        }
    }

    /** Marks the open documents whose analysis reads a file as needing a new analysis. */
    private void changed(Path file) {
        for (String uri : workspace.invalidate(file)) {
            dirty.add(uri);
        }
    }

    private void schedule() {
        if (pending != null) {
            pending.cancel(false);
        }
        pending = worker.schedule(this::flush, delayMillis, TimeUnit.MILLISECONDS);
    }

    private void flush() {
        pending = null;
        List<String> uris = new ArrayList<>(dirty);
        dirty.clear();
        for (String uri : uris) {
            if (workspace.documents().get(uri) != null) {
                try {
                    publish(uri);
                } catch (Throwable t) {
                    log.println("clu-lsp: the analysis of " + uri + " failed: " + t);
                    logTrace(t);
                }
            }
        }
    }

    /** Analyzes an open document if needed and publishes its diagnostics. */
    private void publish(String uri) {
        Workspace.Result r = workspace.result(uri);
        if (r == null) {
            return;
        }
        Map<String, List<Map<String, Object>>> byUri = Problems.of(workspace, r);
        Set<String> sent = new LinkedHashSet<>();
        for (Map.Entry<String, List<Map<String, Object>>> e : byUri.entrySet()) {
            String target = e.getKey();
            // Another open document publishes its own diagnostics.
            if (!target.equals(uri) && workspace.documents().get(target) != null) {
                continue;
            }
            publishDiagnostics(target, target.equals(uri) ? r.version() : null, e.getValue());
            sent.add(target);
        }
        Set<String> old = published.put(uri, sent);
        if (old != null) {
            Set<String> gone = new HashSet<>(old);
            gone.removeAll(sent);
            for (String u : gone) {
                if (workspace.documents().get(u) == null) {
                    publishDiagnostics(u, null, List.of());
                }
            }
        }
    }

    /** Shows a warning to the user. */
    private void showWarning(String message) {
        send(Json.object("jsonrpc", "2.0", "method", "window/showMessage",
                "params", Json.object("type", 2, "message", message)));
    }

    private void publishDiagnostics(String uri, Integer version, List<Map<String, Object>> diagnostics) {
        send(Json.object("jsonrpc", "2.0", "method", "textDocument/publishDiagnostics",
                "params", Json.object("uri", uri, "version", version, "diagnostics", diagnostics)));
    }

    // ---------------------------------------------------------------- initialize

    private Object initialize(Map<?, ?> params) {
        Map<?, ?> options = params.get("initializationOptions") instanceof Map<?, ?> m ? m : Map.of();
        int defaultBits = options.get("intBits") instanceof Number n && n.intValue() == 64 ? 64 : 32;
        List<Workspace.Folder> folders = new ArrayList<>();
        if (options.get("folders") instanceof List<?> list) {
            for (Object o : list) {
                Map<?, ?> f = map(o);
                Path path = Uris.path(string(f.get("uri")));
                if (path == null) {
                    continue;
                }
                int bits = f.get("intBits") instanceof Number n && n.intValue() == 64 ? 64 : 32;
                List<Path> libraries = new ArrayList<>();
                if (f.get("libraries") instanceof List<?> libs) {
                    for (Object l : libs) {
                        if (l instanceof String s && !s.isBlank()) {
                            try {
                                libraries.add(path.resolve(s).normalize());
                            } catch (RuntimeException e) {
                                log.println("clu-lsp: bad library path " + s);
                            }
                        }
                    }
                }
                folders.add(new Workspace.Folder(path, bits, libraries));
            }
        } else if (params.get("workspaceFolders") instanceof List<?> list) {
            for (Object o : list) {
                Path path = Uris.path(string(map(o).get("uri")));
                if (path != null) {
                    folders.add(new Workspace.Folder(path, defaultBits, List.of()));
                }
            }
        } else if (params.get("rootUri") instanceof String root && Uris.path(root) != null) {
            folders.add(new Workspace.Folder(Uris.path(root), defaultBits, List.of()));
        }
        workspace.configure(folders, defaultBits);
        Map<String, Object> capabilities = new LinkedHashMap<>();
        capabilities.put("positionEncoding", "utf-16");
        capabilities.put("textDocumentSync", Json.object("openClose", true, "change", 1));
        capabilities.putAll(Features.capabilities());
        String version = Server.class.getPackage().getImplementationVersion();
        return Json.object("capabilities", capabilities,
                "serverInfo", Json.object("name", "clu-jvm", "version", version != null ? version : "dev"));
    }

    // ---------------------------------------------------------------- messages

    private static Map<String, Object> result(Object id, Object result) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("jsonrpc", "2.0");
        m.put("id", id);
        m.put("result", result);
        return m;
    }

    private static Map<String, Object> error(Object id, int code, String message) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("jsonrpc", "2.0");
        m.put("id", id);
        m.put("error", Json.object("code", code, "message", message));
        return m;
    }

    private void send(Map<String, Object> message) {
        try {
            transport.write(Json.write(message));
        } catch (IOException e) {
            log.println("clu-lsp: cannot write: " + e.getMessage());
            done.countDown();
        }
    }

    private void logTrace(Throwable t) {
        StackTraceElement[] trace = t.getStackTrace();
        for (int i = 0; i < Math.min(trace.length, 12); i++) {
            log.println("    at " + trace[i]);
        }
    }

    static Map<?, ?> map(Object o) {
        if (o instanceof Map<?, ?> m) {
            return m;
        }
        throw new ResponseError(INVALID_PARAMS, "an object was expected");
    }

    static String string(Object o) {
        if (o instanceof String s) {
            return s;
        }
        throw new ResponseError(INVALID_PARAMS, "a string was expected");
    }

    static int integer(Object o) {
        if (o instanceof Number n) {
            return n.intValue();
        }
        throw new ResponseError(INVALID_PARAMS, "a number was expected");
    }
}
