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
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.clu.LanguageOptions;
import org.clu.ast.Definition;
import org.clu.ast.Expr;
import org.clu.cli.Main;
import org.clu.interp.Activation;
import org.clu.interp.Debugging;
import org.clu.interp.Interpreter;
import org.clu.interp.Probe;
import org.clu.lsp.ExpressionCompletion;
import org.clu.lsp.Json;
import org.clu.lsp.Transport;
import org.clu.rt.CluSignal;
import org.clu.rt.World;
import org.clu.sema.Analysis;
import org.clu.sema.Snippet;
import org.clu.sema.Symbol;
import org.clu.sema.Type;
import org.clu.source.SourceText;

/**
 * A debug adapter for the debug adapter protocol: it runs one program on the interpreter in
 * debug mode, in this process, and pauses it at breakpoints, after steps, on request and where
 * a failure arises. {@code docs/debugger.md} describes the design.
 *
 * <p>A reader thread reads the requests; the program runs on a thread of its own and waits
 * on {@link #lock} while it is paused. The requests that look at the paused program, such as
 * {@code variables} and {@code evaluate}, are handed to the program thread, which answers them
 * in order while it waits: only it touches the activations and the objects of the program, and
 * an evaluation runs the program's code there, as if the paused routine had invoked it.
 */
public final class DebugServer implements Debugging {

    /** Ends a program that the client terminates; no handler of the program catches it. */
    private static final class Terminated extends Error {
        private static final long serialVersionUID = 1L;

        Terminated() {
            super(null, null, false, false);
        }
    }

    /**
     * Ends an evaluation that takes too long, that the client cancels, or that runs code of
     * the program where it may not (when the mouse hovers over a name).
     */
    private static final class Aborted extends Error {
        private static final long serialVersionUID = 1L;

        Aborted(String message) {
            super(message, null, false, false);
        }
    }

    /** An evaluation that did not give a value; the message is for the user. */
    private static final class Failed extends Exception {
        private static final long serialVersionUID = 1L;

        Failed(String message) {
            super(message, null, false, false);
        }
    }

    /**
     * How long the expressions of watches, of the console and of changed variables may run: 10
     * seconds. The system property {@code clu.evaluationMillis} changes it, for tests only.
     */
    private static long evaluationNanos() {
        return TimeUnit.MILLISECONDS.toNanos(Long.getLong("clu.evaluationMillis", 10_000));
    }
    /** How long an expression under the mouse may run. */
    private static final long HOVER_NANOS = TimeUnit.SECONDS.toNanos(1);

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
    /** The options the program is checked with; expressions are parsed with them. */
    private volatile LanguageOptions options = LanguageOptions.DEFAULT;
    /** The units of the program, the main unit first. */
    private volatile List<Analysis> units = List.of();
    /** Whether the client counts the columns of a line from 1. */
    private volatile boolean columnsStartAt1 = true;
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
    /** The breakpoints by source text and line; replaced as a whole. */
    private volatile Map<SourceText, Map<Integer, List<Breakpoint>>> breakpoints = Map.of();
    /** The translations of the expressions of breakpoints, per routine instance (program thread). */
    private final Map<Snippet, List<Probe>> probes = new IdentityHashMap<>();
    /** The function breakpoints by routine; replaced as a whole. */
    private volatile Map<Symbol.Routine, List<FunctionBreakpoint>> functionBreakpoints = Map.of();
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

    // ---------------------------------------------------------------- evaluations (program thread)
    /** Whether the program thread evaluates an expression; its steps do not stop then. */
    private boolean evaluating;
    /** When the evaluation must end ({@link System#nanoTime}), or 0. */
    private long deadline;
    /** Whether the evaluation may not run code of the program. */
    private boolean noCode;
    /** The request whose evaluation the client cancelled, or 0. */
    private volatile int cancelled;
    /** The request being answered by the program thread, or 0. */
    private volatile int answering;

    // ---------------------------------------------------------------- while paused
    /** The paused activation, and the requests for the program thread (under lock). */
    private Activation stopped;
    private Mode resume;
    private final ArrayDeque<Runnable> tasks = new ArrayDeque<>();
    /** The stack and the values of the paused program (program thread). */
    private final List<Activation> frames = new ArrayList<>();
    private final Values values = new Values();
    private String exceptionId;
    private String exceptionText;
    private final Map<Integer, SourceText> sourcesByReference = new ConcurrentHashMap<>();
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
                case "initialize" -> {
                    columnsStartAt1 = !Boolean.FALSE.equals(args.get("columnsStartAt1"));
                    respond(r, capabilities());
                }
                case "launch" -> launch(r, args);
                case "setBreakpoints" -> respond(r, setBreakpoints(args));
                case "setFunctionBreakpoints" -> respond(r, setFunctionBreakpoints(args));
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
                case "stackTrace" -> whilePaused(r, () -> stackTrace(r, args));
                case "scopes" -> whilePaused(r, () -> scopes(r, args));
                case "variables" -> whilePaused(r, () -> variables(r, args));
                case "evaluate" -> whilePaused(r, () -> evaluate(r, args));
                case "setVariable" -> whilePaused(r, () -> setVariable(r, args));
                case "completions" -> completions(r, args);
                case "cancel" -> {
                    if (args.get("requestId") instanceof Number n && n.intValue() != 0) {
                        cancelled = n.intValue();
                    }
                    respond(r, null);
                }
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
                "supportsConditionalBreakpoints", true,
                "supportsHitConditionalBreakpoints", true,
                "supportsLogPoints", true,
                "supportsFunctionBreakpoints", true,
                "supportsCompletionsRequest", true,
                "completionTriggerCharacters", List.of(".", "$"),
                "supportsSetVariable", true,
                "supportsCancelRequest", true,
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
                options = p.options();
                units = List.copyOf(p.program().units());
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
        List<Map<?, ?>> requested = new ArrayList<>();
        if (args.get("breakpoints") instanceof List<?> list) {
            for (Object o : list) {
                if (o instanceof Map<?, ?> b && b.get("line") instanceof Number) {
                    requested.add(b);
                }
            }
        } else if (args.get("lines") instanceof List<?> list) {
            for (Object o : list) {
                if (o instanceof Number n) {
                    requested.add(Map.of("line", n));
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
        Map<Integer, List<Breakpoint>> set = new HashMap<>();
        for (Map<?, ?> b : requested) {
            int line = ((Number) b.get("line")).intValue();
            int at = known == null ? -1 : known.resolve(line);
            if (at < 0) {
                result.add(Json.object("verified", false, "line", line, "message",
                        known == null ? "not a file of the program" : "no statement at or after this line"));
                continue;
            }
            Breakpoint bp;
            try {
                bp = breakpoint(known, at, text(b.get("condition")), text(b.get("hitCondition")),
                        text(b.get("logMessage")));
            } catch (IllegalArgumentException e) {
                result.add(Json.object("verified", false, "line", at, "message", e.getMessage()));
                continue;
            }
            set.computeIfAbsent(at, k -> new ArrayList<>()).add(bp);
            result.add(Json.object("verified", true, "line", at));
        }
        if (known != null) {
            Map<SourceText, Map<Integer, List<Breakpoint>>> copy = new IdentityHashMap<>(breakpoints);
            if (set.isEmpty()) {
                copy.remove(known.source());
            } else {
                copy.put(known.source(), Map.copyOf(set));
            }
            breakpoints = copy;
        }
        return Json.object("breakpoints", result);
    }

    /**
     * A breakpoint on a routine of the program: it stops at the first statement of every
     * instance, or only of the instance named, such as {@code sort[int]} or {@code box[int]$get}.
     *
     * @param instance the name of the instance without white space, or {@code null} for all
     */
    private record FunctionBreakpoint(String name, String instance, Breakpoint breakpoint) {
    }

    private Map<String, Object> setFunctionBreakpoints(Map<?, ?> args) {
        List<Object> result = new ArrayList<>();
        Map<Symbol.Routine, List<FunctionBreakpoint>> set = new IdentityHashMap<>();
        List<?> requested = args.get("breakpoints") instanceof List<?> l ? l : List.of();
        for (Object o : requested) {
            String name = o instanceof Map<?, ?> b ? text(b.get("name")) : null;
            if (name == null) {
                result.add(Json.object("verified", false, "message", "no routine named"));
                continue;
            }
            Map<?, ?> b = (Map<?, ?>) o;
            try {
                Lines[] in = new Lines[1];
                String instance = name.replaceAll("\\s+", "");
                Symbol.Routine routine = routineNamed(instance, in);
                int first = in[0].first(routine);
                if (first < 0) {
                    throw new IllegalArgumentException(routine.name() + " has no statements");
                }
                Breakpoint bp = breakpoint(in[0], routine, first, text(b.get("condition")),
                        text(b.get("hitCondition")), null);
                set.computeIfAbsent(routine, k -> new ArrayList<>())
                        .add(new FunctionBreakpoint(name.strip(), instance.contains("[") ? instance : null, bp));
                SourceText text = in[0].source();
                Path path = Path.of(text.name()).toAbsolutePath().normalize();
                result.add(Json.object("verified", true,
                        "source", Json.object("name", path.getFileName().toString(), "path", path.toString()),
                        "line", text.position(routine.node().span().start()).line()));
            } catch (IllegalArgumentException e) {
                result.add(Json.object("verified", false, "message", e.getMessage()));
            }
        }
        Map<Symbol.Routine, List<FunctionBreakpoint>> copy = new IdentityHashMap<>();
        set.forEach((k, v) -> copy.put(k, List.copyOf(v)));
        functionBreakpoints = copy;
        return Json.object("breakpoints", result);
    }

    /**
     * The routine of the program that a function breakpoint names: {@code p}, {@code c$op},
     * each with actual parameters if wanted.
     *
     * @param name the name without white space
     * @param in   receives the statement lines of the unit that defines it
     * @throws IllegalArgumentException with a message for the user if there is none
     */
    private Symbol.Routine routineNamed(String name, Lines[] in) {
        int depth = 0;
        int dollar = -1;
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c == '[') {
                depth++;
            } else if (c == ']') {
                depth--;
            } else if (c == '$' && depth == 0 && dollar < 0) {
                dollar = i;
            }
            if (depth < 0) {
                break;
            }
        }
        if (depth != 0) {
            throw new IllegalArgumentException("the brackets in " + name + " do not match");
        }
        String clusterPart = dollar < 0 ? null : name.substring(0, dollar);
        String routinePart = dollar < 0 ? name : name.substring(dollar + 1);
        String cluster = clusterPart == null ? null : base(clusterPart);
        String routine = base(routinePart);
        if (routine.isEmpty() || cluster != null && cluster.isEmpty()) {
            throw new IllegalArgumentException(name + " is not the name of a routine; write p or cluster$op");
        }
        for (Lines known : lines.values()) {
            for (Symbol.Routine r : known.analysis().routines()) {
                boolean match = cluster == null ? r.owner() == null && r.name().equals(routine)
                        : r.owner() != null && r.owner().typeName().equals(cluster) && r.name().equals(routine);
                if (!match) {
                    continue;
                }
                if (routinePart.contains("[") && r.params().isEmpty()) {
                    throw new IllegalArgumentException(r.name() + " has no parameters");
                }
                if (clusterPart != null && clusterPart.contains("[") && r.owner().params().isEmpty()) {
                    throw new IllegalArgumentException(cluster + " has no parameters");
                }
                in[0] = known;
                return r;
            }
            if (cluster == null) {
                for (Symbol.Cluster k : known.analysis().clusters()) {
                    if (k.typeName().equals(routine)) {
                        throw new IllegalArgumentException(routine + " is a cluster; name one of its operations, such as "
                                + routine + "$" + k.routines().keySet().iterator().next());
                    }
                }
            }
        }
        throw new IllegalArgumentException("the program has no routine " + (cluster == null ? routine
                : cluster + "$" + routine));
    }

    /** A name without its actual parameters. */
    private static String base(String name) {
        int bracket = name.indexOf('[');
        return bracket < 0 ? name : name.substring(0, bracket);
    }

    /** A text of the client, {@code null} if it is missing or blank. */
    private static String text(Object o) {
        return o instanceof String s && !s.isBlank() ? s : null;
    }

    /**
     * A breakpoint on a line with statements; its expressions are checked where the first
     * statement on the line starts.
     *
     * @throws IllegalArgumentException with a message for the user if something is wrong
     */
    private Breakpoint breakpoint(Lines known, int line, String condition, String hitCondition, String logMessage) {
        int offset = known.offset(line);
        Symbol.Routine routine = known.routineAt(offset);
        if (routine == null && (condition != null || logMessage != null)) {
            throw new IllegalArgumentException("no routine at this line");
        }
        return breakpoint(known, routine, offset, condition, hitCondition, logMessage);
    }

    /**
     * A breakpoint whose expressions are checked in {@code routine} where the statement at
     * {@code offset} starts.
     *
     * @throws IllegalArgumentException with a message for the user if something is wrong
     */
    private Breakpoint breakpoint(Lines known, Symbol.Routine routine, int offset, String condition,
            String hitCondition, String logMessage) {
        Expression test = null;
        Breakpoint.Hits hits = null;
        List<Object> message = null;
        if (condition != null || logMessage != null) {
            Analysis analysis = known.analysis();
            List<Symbol> visible = Visible.symbols(analysis, routine.node(), offset);
            boolean parameterized = !routine.params().isEmpty()
                    || routine.owner() != null && !routine.owner().params().isEmpty();
            if (condition != null) {
                test = new Expression(true, parameterized,
                        instance -> Snippet.check(condition, options, analysis, routine, visible, instance));
                Snippet generic = test.generic();
                if (!test.perInstance() && generic.error() != null) {
                    throw new IllegalArgumentException("condition: " + generic.error());
                }
                if (!test.perInstance() && !generic.isBool()) {
                    throw new IllegalArgumentException(Expression.notBool(generic));
                }
            }
            if (logMessage != null) {
                message = Breakpoint.message(logMessage, text -> new Expression(false, parameterized,
                        instance -> Snippet.check(text, options, analysis, routine, visible, instance)));
            }
        }
        if (hitCondition != null) {
            hits = Breakpoint.Hits.parse(hitCondition);
            if (hits == null) {
                throw new IllegalArgumentException(
                        "the hit count must be a number, after one of ==, >, >=, <, <= or % if wanted");
            }
        }
        return new Breakpoint(test, hits, message);
    }

    // ---------------------------------------------------------------- the hooks (program thread)

    @Override
    public void step(Activation top, String signal) {
        if (terminating) {
            throw new Terminated();
        }
        if (evaluating) {
            checkEvaluation();
            return;
        }
        Map<SourceText, Map<Integer, List<Breakpoint>>> bps = breakpoints;
        Map<Symbol.Routine, List<FunctionBreakpoint>> fbs = functionBreakpoints;
        boolean pause = pauseRequested;
        if (mode == Mode.RUN && !pause && bps.isEmpty() && (signal == null || !signalFilter)
                && (fbs.isEmpty() || !top.atEntry())) {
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
            return;
        }
        if (signal != null && signalFilter) {
            pause(top, "exception", "signal", "signal " + signal);
            return;
        }
        boolean entered = top.atEntry() && !top.isLoopBody() && fbs.containsKey(top.routine())
                && hitFunction(top, fbs.get(top.routine()));
        boolean atLine = fresh && bps.containsKey(source) && bps.get(source).containsKey(line)
                && hit(top, "the breakpoint at line " + line, bps.get(source).get(line));
        if (entered || atLine) {
            pause(top, entered ? "function breakpoint" : "breakpoint", null, null);
        } else if (fresh && stepDone(top)) {
            pause(top, base == null && stopOnEntry ? "entry" : "step", null, null);
        }
    }

    @Override
    public void failure(Activation top, CluSignal failure) {
        if (terminating) {
            throw new Terminated();
        }
        if (failureFilter && !evaluating) {
            pause(top, "exception", "failure", "failure: " + failure.failureText());
        }
    }

    /**
     * Whether a breakpoint on the line stops the program, after the conditions are evaluated
     * and the hits are counted. Writes the messages of logpoints. A condition that cannot be
     * evaluated stops the program, with a message.
     */
    private boolean hit(Activation top, String which, List<Breakpoint> list) {
        boolean stop = false;
        for (Breakpoint bp : list) {
            if (bp.condition != null) {
                try {
                    Object value = evaluate(probe(top, bp.condition), top, 0, false);
                    if (value instanceof Long l && l == 0) {
                        continue;
                    }
                } catch (Failed e) {
                    output("console", "The condition of " + which + " cannot be evaluated: "
                            + e.getMessage() + "\n");
                    stop = true;
                    continue;
                }
            }
            bp.count++;
            if (bp.hits != null && !bp.hits.test(bp.count)) {
                continue;
            }
            if (bp.message == null) {
                stop = true;
            } else {
                output("console", logMessage(top, bp.message) + "\n");
            }
        }
        return stop;
    }

    /** Whether a function breakpoint on the routine just entered stops the program. */
    private boolean hitFunction(Activation top, List<FunctionBreakpoint> list) {
        boolean stop = false;
        String instance = null;
        for (FunctionBreakpoint fb : list) {
            if (fb.instance() != null) {
                if (instance == null) {
                    instance = top.name().replaceAll("\\s+", "");
                }
                if (!fb.instance().equals(instance)) {
                    continue;
                }
            }
            stop |= hit(top, "the function breakpoint on " + fb.name(), List.of(fb.breakpoint()));
        }
        return stop;
    }

    /** The text of a log message, with the values of its expressions. */
    private String logMessage(Activation top, List<Object> parts) {
        StringBuilder b = new StringBuilder();
        for (Object part : parts) {
            if (part instanceof Expression x) {
                try {
                    Probe probe = probe(top, x);
                    Object value = evaluate(probe, top, 0, false);
                    b.append(value instanceof String text && isString(probe.type()) ? text
                            : values.summary(probe.type(), value));
                } catch (Failed e) {
                    b.append('<').append(e.getMessage()).append('>');
                }
            } else {
                b.append(part);
            }
        }
        return b.toString();
    }

    private static boolean isString(Type t) {
        return t instanceof Type.ClusterType ct && ct.cluster().isLibrary() && ct.cluster().name().equals("string_");
    }

    /** The translation of an expression of a breakpoint for the routine instance of {@code a}. */
    private Probe probe(Activation a, Expression expression) throws Failed {
        Snippet s;
        try {
            s = expression.in(a);
        } catch (IllegalStateException e) {
            throw new Failed(e.getMessage());
        }
        List<Probe> list = probes.computeIfAbsent(s, k -> new ArrayList<>());
        for (Probe p : list) {
            if (p.fits(a)) {
                return p;
            }
        }
        try {
            Probe p = Probe.of(a, s, null);
            list.add(p);
            return p;
        } catch (IllegalStateException e) {
            throw new Failed(e.getMessage());
        }
    }

    /**
     * Evaluates an expression on the program thread. Its steps do not stop; it ends early when
     * the client terminates the program or cancels the request, when it runs past its time,
     * when the client asks to pause (while a condition is evaluated), and when it runs code of
     * the program though {@code noCode} forbids it.
     *
     * @param nanos how long it may run, 0 for no limit
     * @return the value, as the interpreter keeps it
     */
    private Object evaluate(Probe probe, Activation a, long nanos, boolean noCode) throws Failed {
        evaluating = true;
        deadline = nanos == 0 ? 0 : System.nanoTime() + nanos;
        this.noCode = noCode;
        try {
            return probe.evaluate(a);
        } catch (CluSignal e) {
            throw new Failed(e.isFailure() ? "failure: " + e.failureText() : "signals " + e.name);
        } catch (Aborted e) {
            throw new Failed(e.getMessage());
        } catch (StackOverflowError e) {
            throw new Failed("stack overflow");
        } catch (NullPointerException e) {
            throw new Failed("a variable has no value yet");
        } catch (RuntimeException e) {
            throw new Failed(e.getMessage() != null ? e.getMessage() : e.toString());
        } finally {
            evaluating = false;
            deadline = 0;
            this.noCode = false;
            flushProgramOutput();
        }
    }

    /** At a step of an evaluation: ends it if it must end. */
    private void checkEvaluation() {
        if (noCode) {
            throw new Aborted("the expression runs code of the program");
        }
        if (answering != 0 && cancelled == answering) {
            throw new Aborted("cancelled");
        }
        if (deadline != 0 && System.nanoTime() - deadline > 0) {
            throw new Aborted("the evaluation takes too long");
        }
        if (pauseRequested) {
            pauseRequested = false;
            throw new Aborted("interrupted");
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
            tasks.clear();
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
        }
        // answer the requests that look at the paused program, until it goes on
        while (true) {
            Runnable task;
            synchronized (lock) {
                while (resume == null && !terminating && tasks.isEmpty()) {
                    try {
                        lock.wait();
                    } catch (InterruptedException e) {
                        terminating = true;
                    }
                }
                task = terminating ? null : tasks.poll();
                if (task == null) {
                    break;
                }
            }
            task.run();
        }
        synchronized (lock) {
            stopped = null;
            frames.clear();
            values.clear();
            if (terminating) {
                tasks.clear();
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

    /**
     * Hands a request to the program thread, which answers it while the program is paused. A
     * request that comes while the program runs fails.
     */
    private void whilePaused(Map<?, ?> r, Runnable answer) {
        int id = r.get("seq") instanceof Number n ? n.intValue() : 0;
        synchronized (lock) {
            if (stopped == null) {
                fail(r, "the program is not paused");
                return;
            }
            tasks.add(() -> {
                answering = id;
                try {
                    answer.run();
                } catch (Terminated t) {
                    fail(r, "the program is terminated");
                    throw t;
                } catch (RuntimeException e) {
                    log.println("clu-dap: " + r.get("command") + ": " + e);
                    fail(r, "internal error: " + e);
                } finally {
                    answering = 0;
                }
            });
            lock.notifyAll();
        }
    }

    private void stackTrace(Map<?, ?> r, Map<?, ?> args) {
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

    private Map<String, Object> frame(int id, Activation a) {
        SourceText text = a.source();
        int offset = a.offset() >= 0 ? a.offset() : a.routine().node().span().start();
        Map<String, Object> source;
        if (a.isLibrary()) {
            Integer ref;
            synchronized (references) {
                ref = references.get(text);
                if (ref == null) {
                    ref = references.size() + 1;
                    references.put(text, ref);
                    sourcesByReference.put(ref, text);
                }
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
        Activation a = frameOf(args);
        if (a == null) {
            fail(r, "no such frame");
            return;
        }
        values.within(a);
        List<Object> scopes = new ArrayList<>();
        List<Visible.Variable> locals = Visible.locals(a.analysis(), a.routine().node(), a.offset());
        scopes.add(Json.object("name", "Locals", "presentationHint", "locals",
                "variablesReference", values.add(scope(a, locals)), "expensive", false));
        List<Visible.Variable> owns = Visible.owns(a.analysis(), a.routine().node(), clusterOf(a));
        if (!owns.isEmpty()) {
            scopes.add(Json.object("name", "Own", "variablesReference", values.add(scope(a, owns)),
                    "expensive", false));
        }
        respond(r, Json.object("scopes", scopes));
    }

    /** The variables of a scope; those with storage may change. */
    private Values.Container scope(Activation a, List<Visible.Variable> variables) {
        return new Values.Container() {
            @Override
            public List<Map<String, Object>> children(Integer start, Integer count) {
                return show(a, variables);
            }

            @Override
            public Values.Slot slot(String name) {
                for (Visible.Variable v : variables) {
                    if (v.name().equals(name) && a.has(v.symbol())) {
                        return new Values.Slot(a.concrete(v.symbol().type()), value -> a.set(v.symbol(), value));
                    }
                }
                return null;
            }
        };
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
        int ref = args.get("variablesReference") instanceof Number n ? n.intValue() : 0;
        Values.Container c = values.get(ref);
        if (c == null) {
            respond(r, Json.object("variables", List.of()));
            return;
        }
        values.within(values.owner(ref));
        Integer start = args.get("start") instanceof Number n ? n.intValue() : null;
        Integer count = args.get("count") instanceof Number n ? n.intValue() : null;
        respond(r, Json.object("variables", c.children(start, count)));
    }

    /**
     * Evaluates an expression in the scope of a frame. Under the mouse, only names and the
     * selection of components and elements are evaluated, and no code of the program runs.
     */
    private void evaluate(Map<?, ?> r, Map<?, ?> args) {
        String expression = args.get("expression") instanceof String s ? s.strip() : "";
        boolean hover = "hover".equals(args.get("context"));
        Activation a = frameOf(args);
        if (a == null) {
            fail(r, "no such frame");
            return;
        }
        if (expression.isEmpty()) {
            fail(r, "no expression");
            return;
        }
        Snippet snippet = check(a, expression);
        if (snippet.error() != null) {
            fail(r, snippet.error());
            return;
        }
        if (hover && !selection(snippet.expression())) {
            fail(r, "only names and selections are shown under the mouse");
            return;
        }
        Object value;
        Probe probe;
        try {
            probe = Probe.of(a, snippet, null);
            value = evaluate(probe, a, hover ? HOVER_NANOS : evaluationNanos(), hover);
        } catch (IllegalStateException e) {
            fail(r, e.getMessage());
            return;
        } catch (Failed e) {
            fail(r, e.getMessage());
            return;
        }
        values.within(a);
        respond(r, result(values.variable(expression, probe.type(), value), "result"));
    }

    /**
     * The proposals for an expression typed in the console, in the scope of a frame of the
     * paused program. While the program runs there are none.
     */
    private void completions(Map<?, ?> r, Map<?, ?> args) {
        synchronized (lock) {
            if (stopped == null) {
                respond(r, Json.object("targets", List.of()));
                return;
            }
        }
        whilePaused(r, () -> {
            Activation a = frameOf(args);
            String text = args.get("text") instanceof String t ? t : "";
            int column = args.get("column") instanceof Number n ? n.intValue() : text.length() + 1;
            int line = args.get("line") instanceof Number n ? n.intValue() : 1;
            if (a == null) {
                respond(r, Json.object("targets", List.of()));
                return;
            }
            int cursor = lineStart(text, line) + column - (columnsStartAt1 ? 1 : 0);
            ExpressionCompletion.Place place = new ExpressionCompletion.Place(a.analysis(), a.routine(), a.offset(),
                    Visible.symbols(a.analysis(), a.routine().node(), a.offset()), a.bindings(), a::concrete, units);
            List<Object> targets = new ArrayList<>();
            // Without start and length, the client replaces the word before the cursor.
            for (ExpressionCompletion.Proposal p : ExpressionCompletion.complete(text, cursor, options, place)) {
                Map<String, Object> t = Json.object("label", p.label(), "type", p.type(), "sortText", p.sort());
                if (p.detail() != null) {
                    t.put("detail", p.detail());
                }
                targets.add(t);
            }
            respond(r, Json.object("targets", targets));
        });
    }

    /** Where line {@code line} (counted from 1) of a text starts. */
    private static int lineStart(String text, int line) {
        int start = 0;
        for (int i = 1; i < line; i++) {
            int nl = text.indexOf('\n', start);
            if (nl < 0) {
                return text.length();
            }
            start = nl + 1;
        }
        return start;
    }

    /** The body of a response from a variable of the protocol; the value goes into {@code key}. */
    private static Map<String, Object> result(Map<String, Object> var, String key) {
        Map<String, Object> body = Json.object(key, var.get("value"), "type", var.get("type"),
                "variablesReference", var.get("variablesReference"));
        if (var.get("indexedVariables") != null) {
            body.put("indexedVariables", var.get("indexedVariables"));
        }
        return body;
    }

    /**
     * An expression checked in the scope of the statement where {@code a} stands, for the
     * routine instance of {@code a}.
     */
    private Snippet check(Activation a, String expression) {
        return Snippet.check(expression, options, a.analysis(), a.routine(),
                Visible.symbols(a.analysis(), a.routine().node(), a.offset()), a.bindings());
    }

    /** Whether an expression only names something and selects components or elements of it. */
    private static boolean selection(Expr e) {
        return switch (e) {
            case Expr.Ident id -> true;
            case Expr.Get g -> selection(g.object());
            case Expr.Fetch f -> selection(f.object()) && selection(f.index());
            case Expr.BracketRef b -> b.arguments().stream().allMatch(DebugServer::selection);
            case Expr.IntLit i -> true;
            case Expr.CharLit c -> true;
            case Expr.StringLit s -> true;
            case Expr.BoolLit b -> true;
            case Expr.Minus m -> m.operand() instanceof Expr.IntLit;
            default -> false;
        };
    }

    /** Changes a variable, an element of an array or a component of a record to the value of an expression. */
    private void setVariable(Map<?, ?> r, Map<?, ?> args) {
        int ref = args.get("variablesReference") instanceof Number n ? n.intValue() : 0;
        String name = args.get("name") instanceof String s ? s : "";
        String text = args.get("value") instanceof String s ? s.strip() : "";
        Values.Container c = values.get(ref);
        Activation a = values.owner(ref);
        Values.Slot slot = c == null || a == null ? null : c.slot(name);
        if (slot == null) {
            fail(r, name + " cannot be changed");
            return;
        }
        Snippet snippet = check(a, text);
        if (snippet.error() != null) {
            fail(r, snippet.error());
            return;
        }
        Type from = a.concrete(snippet.type());
        if (slot.type() != Type.ANY && !from.equals(slot.type())) {
            fail(r, "the value must be of type " + slot.type() + ", found " + from);
            return;
        }
        Object value;
        try {
            Probe probe = Probe.of(a, snippet, slot.type());
            value = evaluate(probe, a, evaluationNanos(), false);
            slot.store().accept(value);
        } catch (IllegalStateException e) {
            fail(r, e.getMessage());
            return;
        } catch (Failed e) {
            fail(r, e.getMessage());
            return;
        } catch (CluSignal e) {
            fail(r, "signals " + e.name);
            return;
        }
        values.within(a);
        respond(r, result(values.variable(name, slot.type(), value), "value"));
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
