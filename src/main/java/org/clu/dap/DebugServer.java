package org.clu.dap;

import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.clu.ast.Definition;
import org.clu.cli.Main;
import org.clu.interp.Activation;
import org.clu.interp.Debugging;
import org.clu.interp.Interpreter;
import org.clu.lsp.Json;
import org.clu.lsp.Transport;
import org.clu.rt.CluSignal;
import org.clu.rt.World;
import org.clu.sema.Analysis;
import org.clu.sema.Symbol;
import org.clu.source.SourceText;

/**
 * A debug adapter for the debug adapter protocol: it runs one program on the interpreter in
 * debug mode, in this process, and pauses it at breakpoints, after steps, on request and where
 * a failure arises. {@code docs/debugger.md} describes the design.
 *
 * <p>A reader thread answers the requests; the program runs on a thread of its own and waits
 * on {@link #lock} while it is paused. Only then does the reader look at its activations.
 */
public final class DebugServer implements Debugging {

    /** Ends a program that the client terminates; no handler of the program catches it. */
    private static final class Terminated extends Error {
        private static final long serialVersionUID = 1L;

        Terminated() {
            super(null, null, false, false);
        }
    }

    private enum Mode {
        RUN, INTO, OVER, OUT
    }

    private static final int THREAD = 1;
    /**
     * The stack of the thread that runs the program, as on the command line. The system
     * property {@code clu.stackSize} (bytes) changes it, for tests only.
     */
    private static long stackSize() {
        return Long.getLong("clu.stackSize", 1L << 30);
    }

    private final Transport transport;
    private final PrintStream log;
    /** Whether the program uses the standard streams of this process (it runs in a terminal). */
    private final boolean terminal;
    /** Ends the process when a terminated program does not stop; {@code null} in tests. */
    private final Runnable halt;
    private final AtomicInteger seq = new AtomicInteger(1);
    private final Object lock = new Object();

    // ---------------------------------------------------------------- the program
    private Thread program;
    private World world;
    private boolean noDebug;
    private boolean stopOnEntry;
    /** Completed with true when the program is checked, with false if it has errors. */
    private final CompletableFuture<Boolean> prepared = new CompletableFuture<>();
    private final CountDownLatch configured = new CountDownLatch(1);
    private final CountDownLatch finished = new CountDownLatch(1);
    private volatile boolean terminating;
    private volatile boolean done;

    // ---------------------------------------------------------------- breakpoints
    /** The statement lines of the program's units, by the key of their path. */
    private final Map<String, Lines> lines = new HashMap<>();
    /** The lines with breakpoints, by source text; replaced as a whole. */
    private volatile Map<SourceText, Set<Integer>> breakpoints = Map.of();
    private volatile boolean failureFilter = true;
    private volatile boolean signalFilter;

    // ---------------------------------------------------------------- stepping (program thread)
    private volatile boolean pauseRequested;
    private Mode mode = Mode.RUN;
    /** For a step: the activation it started in, the depth of its routine, and that routine's caller. */
    private Activation base;
    private int baseDepth;
    private Activation baseCaller;
    /** The statement reported last, to stop once per line. */
    private Activation lastTop;
    private int lastLine;
    private int lastOffset;

    // ---------------------------------------------------------------- while paused (under lock)
    private Activation stopped;
    private Mode resume;
    private final List<Activation> frames = new ArrayList<>();
    private final Values values = new Values();
    private String exceptionId;
    private String exceptionText;
    private final Map<Integer, SourceText> sourcesByReference = new HashMap<>();
    private final Map<SourceText, Integer> references = new IdentityHashMap<>();

    private DebugServer(InputStream in, OutputStream out, PrintStream log, boolean terminal, Runnable halt) {
        this.transport = new Transport(in, out);
        this.log = log;
        this.terminal = terminal;
        this.halt = halt;
    }

    /**
     * Serves the protocol until the client disconnects or the input ends.
     *
     * @param terminal whether the program uses the standard streams of this process; else its
     *                 output goes to the client as {@code output} events
     * @param halt     ends the process if a terminated program does not stop within a second,
     *                 or {@code null}
     * @return the exit status of this process
     */
    public static int run(InputStream in, OutputStream out, PrintStream log, boolean terminal, Runnable halt) {
        return new DebugServer(in, out, log, terminal, halt).serve();
    }

    private int serve() {
        try {
            while (true) {
                String body = transport.read();
                if (body == null) {
                    break;
                }
                Object message;
                try {
                    message = Json.parse(body);
                } catch (Json.JsonException e) {
                    log.println("clu-dap: malformed message: " + e.getMessage());
                    continue;
                }
                if (message instanceof Map<?, ?> m && "request".equals(m.get("type"))) {
                    if (!request(m)) {
                        break;
                    }
                }
            }
        } catch (IOException e) {
            log.println("clu-dap: " + e.getMessage());
        }
        if (program != null && !done) {
            terminate();
        }
        return 0;
    }

    // ---------------------------------------------------------------- messages

    private void send(Map<String, Object> message) {
        message.put("seq", seq.getAndIncrement());
        try {
            transport.write(Json.write(message));
        } catch (IOException e) {
            log.println("clu-dap: cannot write: " + e.getMessage());
        }
    }

    private void event(String name, Map<String, Object> body) {
        Map<String, Object> m = Json.object("type", "event", "event", name);
        if (body != null) {
            m.put("body", body);
        }
        send(m);
    }

    private void respond(Map<?, ?> request, Map<String, Object> body) {
        Map<String, Object> m = Json.object("type", "response", "request_seq", request.get("seq"), "success", true,
                "command", request.get("command"));
        if (body != null) {
            m.put("body", body);
        }
        send(m);
    }

    private void fail(Map<?, ?> request, String message) {
        send(Json.object("type", "response", "request_seq", request.get("seq"), "success", false,
                "command", request.get("command"), "message", message,
                "body", Json.object("error", Json.object("id", 1, "format", message, "showUser", true))));
    }

    /** Text for the client's console. */
    private void output(String category, String text) {
        event("output", Json.object("category", category, "output", text));
    }

    /** @return false after {@code disconnect} */
    private boolean request(Map<?, ?> r) {
        Map<?, ?> args = r.get("arguments") instanceof Map<?, ?> a ? a : Map.of();
        String command = String.valueOf(r.get("command"));
        try {
            switch (command) {
                case "initialize" -> respond(r, capabilities());
                case "launch" -> launch(r, args);
                case "setBreakpoints" -> respond(r, setBreakpoints(args));
                case "setExceptionBreakpoints" -> {
                    List<?> filters = args.get("filters") instanceof List<?> l ? l : List.of();
                    failureFilter = filters.contains("failure");
                    signalFilter = filters.contains("signal");
                    respond(r, null);
                }
                case "configurationDone" -> {
                    configured.countDown();
                    respond(r, null);
                }
                case "threads" -> respond(r, Json.object("threads",
                        List.of(Json.object("id", THREAD, "name", "main"))));
                case "stackTrace" -> stackTrace(r, args);
                case "scopes" -> scopes(r, args);
                case "variables" -> variables(r, args);
                case "evaluate" -> evaluate(r, args);
                case "source" -> source(r, args);
                case "exceptionInfo" -> exceptionInfo(r);
                case "continue" -> resume(r, Mode.RUN, Json.object("allThreadsContinued", true));
                case "next" -> resume(r, Mode.OVER, null);
                case "stepIn" -> resume(r, Mode.INTO, null);
                case "stepOut" -> resume(r, Mode.OUT, null);
                case "pause" -> {
                    pauseRequested = true;
                    respond(r, null);
                }
                case "terminate" -> {
                    respond(r, null);
                    terminate();
                }
                case "disconnect" -> {
                    if (program != null && !done) {
                        terminate();
                    }
                    respond(r, null);
                    return false;
                }
                default -> fail(r, "unsupported request: " + command);
            }
        } catch (RuntimeException e) {
            log.println("clu-dap: " + command + ": " + e);
            fail(r, "internal error: " + e);
        }
        return true;
    }

    private static Map<String, Object> capabilities() {
        return Json.object(
                "supportsConfigurationDoneRequest", true,
                "supportsTerminateRequest", true,
                "supportsEvaluateForHovers", true,
                "supportsExceptionInfoRequest", true,
                "exceptionBreakpointFilters", List.of(
                        Json.object("filter", "failure", "label", "Failures", "default", true,
                                "description", "Stop where a failure arises, even if a caller handles it"),
                        Json.object("filter", "signal", "label", "Signal statements", "default", false,
                                "description", "Stop at every signal statement of the program")));
    }

    // ---------------------------------------------------------------- launch

    private void launch(Map<?, ?> r, Map<?, ?> args) {
        if (program != null) {
            fail(r, "the program is already launched");
            return;
        }
        if (!(args.get("program") instanceof String file) || file.isBlank()) {
            fail(r, "the launch configuration names no program");
            return;
        }
        noDebug = Boolean.TRUE.equals(args.get("noDebug"));
        stopOnEntry = Boolean.TRUE.equals(args.get("stopOnEntry"));
        Path cwd = args.get("cwd") instanceof String c && !c.isBlank() ? Path.of(c)
                : Path.of(file).toAbsolutePath().getParent();
        List<String> command = new ArrayList<>(strings(args.get("cluOptions")));
        command.add(file);
        command.addAll(strings(args.get("args")));
        InputStream input;
        if (terminal) {
            input = System.in;
        } else if (args.get("stdin") instanceof String s && !s.isBlank()) {
            try {
                input = Files.newInputStream(cwd.resolve(s));
            } catch (IOException e) {
                fail(r, "cannot read the input file " + s + ": " + e.getMessage());
                return;
            }
        } else {
            input = InputStream.nullInputStream();
        }
        program = new Thread(null, () -> runProgram(command, input, cwd), "clu-program", stackSize());
        program.setDaemon(true);
        program.start();
        boolean ok = prepared.join();
        if (!ok) {
            fail(r, "the program has errors");
            return;
        }
        respond(r, null);
        event("initialized", null);
    }

    private static List<String> strings(Object o) {
        List<String> list = new ArrayList<>();
        if (o instanceof List<?> l) {
            for (Object x : l) {
                list.add(String.valueOf(x));
            }
        }
        return list;
    }

    /** The program thread: checks the program, waits for the configuration, runs it. */
    private void runProgram(List<String> command, InputStream input, Path cwd) {
        int status = 3;
        OutputStream diagnostics = new OutputEvents("stderr", this::output, null);
        PrintStream err = new PrintStream(terminal ? new Tee(diagnostics, System.err) : diagnostics, true,
                StandardCharsets.UTF_8);
        try {
            status = Main.prepare(command.toArray(String[]::new), err, p -> {
                for (Analysis a : p.program().units()) {
                    lines.put(key(a.parse().source().name()), new Lines(a));
                }
                prepared.complete(true);
                try {
                    configured.await();
                } catch (InterruptedException e) {
                    return 0;
                }
                if (terminating) {
                    return 0;
                }
                OutputStream out;
                OutputStream errOut;
                if (terminal) {
                    out = new java.io.BufferedOutputStream(new FileOutputStream(FileDescriptor.out), 1 << 16);
                    errOut = new FileOutputStream(FileDescriptor.err);
                } else {
                    OutputEvents o = new OutputEvents("stdout", this::output, null);
                    out = o;
                    errOut = new OutputEvents("stderr", this::output, o);
                }
                world = new World(input, out, errOut, cwd.toAbsolutePath(), p.programArgs());
                if (stopOnEntry && !noDebug) {
                    mode = Mode.INTO;
                    base = null;
                }
                CluSignal.preload();
                try {
                    return new Interpreter(p.program(), world, p.options(), noDebug ? null : this).run();
                } catch (Terminated t) {
                    return 0;
                } finally {
                    flushProgramOutput();
                    try {
                        out.close();
                        errOut.close();
                    } catch (IOException e) {
                        // nothing more to show
                    }
                }
            });
        } catch (Terminated t) {
            status = 0;
        } catch (RuntimeException | Error e) {
            err.println("clu: internal error: " + e);
            log.println("clu-dap: internal error: " + e);
        } finally {
            err.flush();
            done = true;
            boolean wasPrepared = prepared.isDone() && prepared.getNow(false);
            prepared.complete(false);
            if (wasPrepared) {
                event("exited", Json.object("exitCode", status));
            }
            event("terminated", null);
            finished.countDown();
        }
    }

    /** Writes to two streams. */
    private static final class Tee extends OutputStream {
        private final OutputStream a;
        private final OutputStream b;

        Tee(OutputStream a, OutputStream b) {
            this.a = a;
            this.b = b;
        }

        @Override
        public void write(int c) throws IOException {
            a.write(c);
            b.write(c);
        }

        @Override
        public void write(byte[] bytes, int off, int len) throws IOException {
            a.write(bytes, off, len);
            b.write(bytes, off, len);
        }

        @Override
        public void flush() throws IOException {
            a.flush();
            b.flush();
        }
    }

    private void flushProgramOutput() {
        World w = world;
        if (w != null) {
            try {
                w.flush();
                w.error.flush();
            } catch (RuntimeException e) {
                // nothing more to show
            }
        }
    }

    /** Stops the program at its next statement, or ends the process if it does not get there. */
    private void terminate() {
        terminating = true;
        configured.countDown();
        synchronized (lock) {
            lock.notifyAll();
        }
        Thread t = program;
        if (t == null) {
            return;
        }
        try {
            if (!finished.await(1, TimeUnit.SECONDS)) {
                t.interrupt();
                if (!finished.await(500, TimeUnit.MILLISECONDS) && halt != null) {
                    flushProgramOutput();
                    halt.run();
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    // ---------------------------------------------------------------- breakpoints

    /** A key for a file name: the absolute path, without case on Windows. */
    static String key(String file) {
        String k = Path.of(file).toAbsolutePath().normalize().toString();
        return java.io.File.separatorChar == '\\' ? k.toLowerCase(Locale.ROOT) : k;
    }

    private Map<String, Object> setBreakpoints(Map<?, ?> args) {
        String path = args.get("source") instanceof Map<?, ?> s && s.get("path") instanceof String p ? p : null;
        List<Integer> requested = new ArrayList<>();
        if (args.get("breakpoints") instanceof List<?> list) {
            for (Object o : list) {
                if (o instanceof Map<?, ?> b && b.get("line") instanceof Number n) {
                    requested.add(n.intValue());
                }
            }
        } else if (args.get("lines") instanceof List<?> list) {
            for (Object o : list) {
                if (o instanceof Number n) {
                    requested.add(n.intValue());
                }
            }
        }
        Lines known = null;
        if (path != null) {
            try {
                known = lines.get(key(path));
            } catch (RuntimeException e) {
                known = null;
            }
        }
        List<Object> result = new ArrayList<>();
        Set<Integer> resolved = new TreeSet<>();
        for (int line : requested) {
            int at = known == null ? -1 : known.resolve(line);
            if (at < 0) {
                result.add(Json.object("verified", false, "line", line, "message",
                        known == null ? "not a file of the program" : "no statement at or after this line"));
            } else {
                resolved.add(at);
                result.add(Json.object("verified", true, "line", at));
            }
        }
        if (known != null) {
            Map<SourceText, Set<Integer>> copy = new IdentityHashMap<>(breakpoints);
            if (resolved.isEmpty()) {
                copy.remove(known.source());
            } else {
                copy.put(known.source(), Set.copyOf(resolved));
            }
            breakpoints = copy;
        }
        return Json.object("breakpoints", result);
    }

    // ---------------------------------------------------------------- the hooks (program thread)

    @Override
    public void step(Activation top, String signal) {
        if (terminating) {
            throw new Terminated();
        }
        Map<SourceText, Set<Integer>> bps = breakpoints;
        boolean pause = pauseRequested;
        if (mode == Mode.RUN && !pause && bps.isEmpty() && (signal == null || !signalFilter)) {
            lastTop = null;
            return;
        }
        SourceText source = top.source();
        int line = source.position(top.offset()).line();
        boolean fresh = lastTop == null || !top.sameFrame(lastTop) || line != lastLine
                || top.offset() <= lastOffset;
        lastTop = top;
        lastLine = line;
        lastOffset = top.offset();
        if (pause) {
            pause(top, "pause", null, null);
        } else if (signal != null && signalFilter) {
            pause(top, "exception", "signal", "signal " + signal);
        } else if (fresh && bps.containsKey(source) && bps.get(source).contains(line)) {
            pause(top, "breakpoint", null, null);
        } else if (fresh && stepDone(top)) {
            pause(top, base == null && stopOnEntry ? "entry" : "step", null, null);
        }
    }

    @Override
    public void failure(Activation top, CluSignal failure) {
        if (terminating) {
            throw new Terminated();
        }
        if (failureFilter) {
            pause(top, "exception", "failure", "failure: " + failure.failureText());
        }
    }

    private boolean stepDone(Activation top) {
        return switch (mode) {
            case RUN -> false;
            case INTO -> true;
            case OVER -> base == null || top.sameFrame(base) || returned(top);
            case OUT -> base == null || returned(top);
        };
    }

    /** Whether the routine of the step has returned, or yielded to its caller's loop body. */
    private boolean returned(Activation top) {
        return top.depth() < baseDepth || baseCaller != null && top.sameFrame(baseCaller);
    }

    private void pause(Activation top, String reason, String id, String text) {
        flushProgramOutput();
        synchronized (lock) {
            pauseRequested = false;
            stopOnEntry = false;
            stopped = top;
            resume = null;
            frames.clear();
            values.clear();
            exceptionId = id;
            exceptionText = text;
            Map<String, Object> body = Json.object("reason", reason, "threadId", THREAD, "allThreadsStopped", true);
            if (text != null) {
                body.put("text", text);
                body.put("description", "Paused on " + text);
            }
            event("stopped", body);
            while (resume == null && !terminating) {
                try {
                    lock.wait();
                } catch (InterruptedException e) {
                    terminating = true;
                }
            }
            stopped = null;
            frames.clear();
            values.clear();
            if (terminating) {
                throw new Terminated();
            }
            mode = resume;
            base = top;
            Activation routine = top;
            while (routine.isLoopBody()) {
                Activation below = routine.caller();
                while (below != null && !below.sameFrame(routine)) {
                    below = below.caller();
                }
                if (below == null) {
                    break;
                }
                routine = below;
            }
            baseDepth = routine.depth();
            baseCaller = routine.caller();
            lastTop = top;
        }
    }

    // ---------------------------------------------------------------- requests while paused

    private void resume(Map<?, ?> r, Mode m, Map<String, Object> body) {
        synchronized (lock) {
            if (stopped == null) {
                fail(r, "the program is not paused");
                return;
            }
            resume = m;
            lock.notifyAll();
        }
        respond(r, body);
    }

    private void stackTrace(Map<?, ?> r, Map<?, ?> args) {
        synchronized (lock) {
            if (stopped == null) {
                fail(r, "the program is not paused");
                return;
            }
            if (frames.isEmpty()) {
                for (Activation a = stopped; a != null; a = a.caller()) {
                    frames.add(a);
                }
            }
            int start = args.get("startFrame") instanceof Number n ? Math.max(0, n.intValue()) : 0;
            int levels = args.get("levels") instanceof Number n && n.intValue() > 0 ? n.intValue() : frames.size();
            List<Object> list = new ArrayList<>();
            for (int i = start; i < frames.size() && i < start + levels; i++) {
                list.add(frame(i + 1, frames.get(i)));
            }
            respond(r, Json.object("stackFrames", list, "totalFrames", frames.size()));
        }
    }

    private Map<String, Object> frame(int id, Activation a) {
        SourceText text = a.source();
        int offset = a.offset() >= 0 ? a.offset() : a.routine().node().span().start();
        Map<String, Object> source;
        if (a.isLibrary()) {
            Integer ref = references.get(text);
            if (ref == null) {
                ref = references.size() + 1;
                references.put(text, ref);
                sourcesByReference.put(ref, text);
            }
            source = Json.object("name", Path.of(text.name()).getFileName().toString(), "sourceReference", ref,
                    "presentationHint", "deemphasize");
        } else {
            Path path = Path.of(text.name()).toAbsolutePath().normalize();
            source = Json.object("name", path.getFileName().toString(), "path", path.toString());
        }
        Map<String, Object> f = Json.object("id", id, "name", a.name(), "source", source,
                "line", text.position(offset).line(), "column", 1);
        if (a.isLibrary()) {
            f.put("presentationHint", "subtle");
        }
        return f;
    }

    private Activation frameOf(Map<?, ?> args) {
        int id = args.get("frameId") instanceof Number n ? n.intValue() : 1;
        if (frames.isEmpty() && stopped != null) {
            for (Activation a = stopped; a != null; a = a.caller()) {
                frames.add(a);
            }
        }
        return id >= 1 && id <= frames.size() ? frames.get(id - 1) : null;
    }

    private void scopes(Map<?, ?> r, Map<?, ?> args) {
        synchronized (lock) {
            Activation a = stopped == null ? null : frameOf(args);
            if (a == null) {
                fail(r, "no such frame");
                return;
            }
            List<Object> scopes = new ArrayList<>();
            List<Visible.Variable> locals = Visible.locals(a.analysis(), a.routine().node(), a.offset());
            scopes.add(Json.object("name", "Locals", "presentationHint", "locals",
                    "variablesReference", values.add((s, c) -> show(a, locals)), "expensive", false));
            List<Visible.Variable> owns = Visible.owns(a.analysis(), a.routine().node(), clusterOf(a));
            if (!owns.isEmpty()) {
                scopes.add(Json.object("name", "Own", "variablesReference", values.add((s, c) -> show(a, owns)),
                        "expensive", false));
            }
            respond(r, Json.object("scopes", scopes));
        }
    }

    private static Definition.Cluster clusterOf(Activation a) {
        Symbol.Cluster owner = a.routine().owner();
        return owner == null ? null : owner.node();
    }

    private List<Map<String, Object>> show(Activation a, List<Visible.Variable> variables) {
        List<Map<String, Object>> list = new ArrayList<>();
        for (Visible.Variable v : variables) {
            list.add(values.variable(v.name(), a.concrete(v.symbol().type()), a.value(v.symbol())));
        }
        return list;
    }

    private void variables(Map<?, ?> r, Map<?, ?> args) {
        synchronized (lock) {
            int ref = args.get("variablesReference") instanceof Number n ? n.intValue() : 0;
            Values.Container c = stopped == null ? null : values.get(ref);
            if (c == null) {
                respond(r, Json.object("variables", List.of()));
                return;
            }
            Integer start = args.get("start") instanceof Number n ? n.intValue() : null;
            Integer count = args.get("count") instanceof Number n ? n.intValue() : null;
            respond(r, Json.object("variables", c.children(start, count)));
        }
    }

    private void evaluate(Map<?, ?> r, Map<?, ?> args) {
        synchronized (lock) {
            String expression = args.get("expression") instanceof String s ? s.trim() : "";
            Activation a = stopped == null ? null : frameOf(args);
            if (a == null) {
                fail(r, "the program is not paused");
                return;
            }
            List<Visible.Variable> all = new ArrayList<>(
                    Visible.locals(a.analysis(), a.routine().node(), a.offset()));
            all.addAll(Visible.owns(a.analysis(), a.routine().node(), clusterOf(a)));
            for (Visible.Variable v : all) {
                if (v.name().equals(expression)) {
                    Map<String, Object> var = values.variable(v.name(), a.concrete(v.symbol().type()),
                            a.value(v.symbol()));
                    Map<String, Object> body = Json.object("result", var.get("value"), "type", var.get("type"),
                            "variablesReference", var.get("variablesReference"));
                    if (var.get("indexedVariables") != null) {
                        body.put("indexedVariables", var.get("indexedVariables"));
                    }
                    respond(r, body);
                    return;
                }
            }
            fail(r, expression.matches("[A-Za-z][A-Za-z0-9_]*")
                    ? "no variable " + expression + " is visible here"
                    : "only names of variables can be evaluated");
        }
    }

    private void source(Map<?, ?> r, Map<?, ?> args) {
        int ref = args.get("sourceReference") instanceof Number n ? n.intValue() : 0;
        SourceText text;
        synchronized (lock) {
            text = sourcesByReference.get(ref);
        }
        if (text == null) {
            fail(r, "no such source");
            return;
        }
        respond(r, Json.object("content", text.text(), "mimeType", "text/x-clu"));
    }

    private void exceptionInfo(Map<?, ?> r) {
        synchronized (lock) {
            if (stopped == null || exceptionId == null) {
                fail(r, "the program is not paused on an exception");
                return;
            }
            respond(r, Json.object("exceptionId", exceptionId, "description", exceptionText, "breakMode",
                    "failure".equals(exceptionId) ? "unhandled" : "always"));
        }
    }
}
