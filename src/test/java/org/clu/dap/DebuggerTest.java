package org.clu.dap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.clu.lsp.Json;
import org.clu.rt.Forms;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The debugger over the protocol: breakpoints, steps, the stack, values and the filters. */
class DebuggerTest {

    @TempDir
    Path dir;

    private static final String BASIC = """
            start_up = proc ()
                po: stream := stream$primary_output()
                x: int := 1
                y: int := add2(x)
                stream$putl(po, int$unparse(y))
            end start_up

            add2 = proc (n: int) returns (int)
                m: int := n + 2
                return (m)
            end add2
            """;

    private static final String ITER = """
            start_up = proc ()
                po: stream := stream$primary_output()
                sum: int := 0
                for i: int in upto(3) do
                    sum := sum + i
                    end
                stream$putl(po, int$unparse(sum))
            end start_up

            upto = iter (n: int) yields (int)
                k: int := 1
                while k <= n do
                    yield (k)
                    k := k + 1
                    end
            end upto
            """;

    // ---------------------------------------------------------------- helpers

    private Path write(String name, String text) throws IOException {
        Path p = dir.resolve(name);
        Files.writeString(p, text, StandardCharsets.UTF_8);
        return p;
    }

    /** The line (from 1) of the first line of {@code text} that contains {@code part}. */
    private static int line(String text, String part) {
        String[] lines = text.split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
            if (lines[i].contains(part)) {
                return i + 1;
            }
        }
        throw new AssertionError("no line with " + part);
    }

    private record Launch(DapSession session, Path file, List<?> breakpoints) {
    }

    /** Starts a session up to configurationDone, with breakpoints at the given lines. */
    private Launch launch(String text, Map<String, Object> extra, List<String> filters, int... lines)
            throws IOException {
        Path file = write("prog.clu", text);
        DapSession s = new DapSession();
        s.request("initialize", Json.object("adapterID", "clu", "linesStartAt1", true, "columnsStartAt1", true));
        Map<String, Object> args = Json.object("program", file.toString());
        args.putAll(extra);
        s.request("launch", args);
        s.event("initialized");
        List<Object> bps = new ArrayList<>();
        for (int l : lines) {
            bps.add(Json.object("line", l));
        }
        Map<?, ?> set = s.request("setBreakpoints", Json.object("source", Json.object("path", file.toString()),
                "breakpoints", bps));
        s.request("setExceptionBreakpoints", Json.object("filters", filters));
        s.request("configurationDone", null);
        return new Launch(s, file, (List<?>) set.get("breakpoints"));
    }

    private Launch launch(String text, int... lines) throws IOException {
        return launch(text, Map.of(), List.of("failure"), lines);
    }

    /** Waits for the program to stop; returns the reason. */
    private static String stopped(DapSession s) {
        return (String) s.event("stopped").get("reason");
    }

    private static List<?> frames(DapSession s) throws IOException {
        return (List<?>) s.request("stackTrace", Json.object("threadId", 1)).get("stackFrames");
    }

    private static int topLine(DapSession s) throws IOException {
        return DapSession.intOrNull(((Map<?, ?>) frames(s).get(0)).get("line"));
    }

    private static String topName(DapSession s) throws IOException {
        return (String) ((Map<?, ?>) frames(s).get(0)).get("name");
    }

    /** The variables of a reference, by name. */
    private static Map<String, Map<?, ?>> children(DapSession s, Object reference) throws IOException {
        Map<String, Map<?, ?>> m = new LinkedHashMap<>();
        for (Object o : (List<?>) s.request("variables", Json.object("variablesReference", reference))
                .get("variables")) {
            Map<?, ?> v = (Map<?, ?>) o;
            m.put((String) v.get("name"), v);
        }
        return m;
    }

    /** The scopes of a frame, by name, as variable references. */
    private static Map<String, Object> scopes(DapSession s, int frame) throws IOException {
        frames(s);
        Map<String, Object> m = new LinkedHashMap<>();
        for (Object o : (List<?>) s.request("scopes", Json.object("frameId", frame)).get("scopes")) {
            Map<?, ?> v = (Map<?, ?>) o;
            m.put((String) v.get("name"), v.get("variablesReference"));
        }
        return m;
    }

    /** The local variables of a frame, name to value text. */
    private static Map<String, String> locals(DapSession s, int frame) throws IOException {
        Map<String, String> m = new LinkedHashMap<>();
        children(s, scopes(s, frame).get("Locals")).forEach((k, v) -> m.put(k, (String) v.get("value")));
        return m;
    }

    private static void go(DapSession s, String command) throws IOException {
        s.request(command, Json.object("threadId", 1));
    }

    private static int exitCode(DapSession s) {
        return DapSession.intOrNull(s.event("exited").get("exitCode"));
    }

    // ---------------------------------------------------------------- breakpoints and steps

    @Test
    void breakpointsStopAndSteps() throws IOException {
        Launch l = launch(BASIC, line(BASIC, "y: int := add2"));
        try (DapSession s = l.session()) {
            assertEquals("breakpoint", stopped(s));
            assertEquals(line(BASIC, "y: int := add2"), topLine(s));
            assertEquals("start_up", topName(s));
            assertEquals(Map.of("po", locals(s, 1).get("po"), "x", "1"), locals(s, 1));

            go(s, "stepIn");
            assertEquals("step", stopped(s));
            assertEquals("add2", topName(s));
            assertEquals(line(BASIC, "m: int := n + 2"), topLine(s));
            assertEquals(2, frames(s).size());
            assertEquals(Map.of("n", "1"), locals(s, 1));

            go(s, "next");
            stopped(s);
            assertEquals(line(BASIC, "return (m)"), topLine(s));
            assertEquals("3", locals(s, 1).get("m"));

            go(s, "stepOut");
            stopped(s);
            assertEquals("start_up", topName(s));
            assertEquals(line(BASIC, "stream$putl"), topLine(s));

            go(s, "continue");
            assertEquals(0, exitCode(s));
            s.event("terminated");
            assertEquals("3\n", s.stdout());
        }
    }

    @Test
    void stepOverDoesNotEnterCalls() throws IOException {
        Launch l = launch(BASIC, line(BASIC, "x: int := 1"));
        try (DapSession s = l.session()) {
            stopped(s);
            go(s, "next");
            stopped(s);
            assertEquals(line(BASIC, "y: int := add2"), topLine(s));
            go(s, "next");
            stopped(s);
            assertEquals(line(BASIC, "stream$putl"), topLine(s));
            assertEquals("3", locals(s, 1).get("y"));
        }
    }

    @Test
    void breakpointsMoveToTheNextStatement() throws IOException {
        Launch l = launch(BASIC, line(BASIC, "add2 = proc"), line(BASIC, "end add2") + 5);
        try (DapSession s = l.session()) {
            Map<?, ?> moved = (Map<?, ?>) l.breakpoints().get(0);
            assertEquals(true, moved.get("verified"));
            assertEquals(line(BASIC, "m: int := n + 2"), DapSession.intOrNull(moved.get("line")));
            assertEquals(false, ((Map<?, ?>) l.breakpoints().get(1)).get("verified"));
            Map<?, ?> other = s.request("setBreakpoints", Json.object("source",
                    Json.object("path", dir.resolve("other.clu").toString()), "breakpoints",
                    List.of(Json.object("line", 1))));
            assertEquals(false, ((Map<?, ?>) ((List<?>) other.get("breakpoints")).get(0)).get("verified"));
            stopped(s);
            assertEquals("add2", topName(s));
        }
    }

    @Test
    void stopOnEntry() throws IOException {
        Launch l = launch(BASIC, Map.of("stopOnEntry", true), List.of("failure"));
        try (DapSession s = l.session()) {
            assertEquals("entry", stopped(s));
            assertEquals(line(BASIC, "po: stream"), topLine(s));
            go(s, "continue");
            assertEquals(0, exitCode(s));
        }
    }

    // ---------------------------------------------------------------- iterators and loops

    @Test
    void stepOverInALoopBodyStaysInTheBody() throws IOException {
        Launch l = launch(ITER, line(ITER, "sum := sum + i"));
        try (DapSession s = l.session()) {
            stopped(s);
            List<?> f = frames(s);
            assertEquals(3, f.size());
            assertEquals(List.of("start_up", "upto", "start_up"), f.stream().map(x -> ((Map<?, ?>) x).get("name")).toList());
            assertEquals(line(ITER, "yield (k)"), DapSession.intOrNull(((Map<?, ?>) f.get(1)).get("line")));
            assertEquals(line(ITER, "for i: int"), DapSession.intOrNull(((Map<?, ?>) f.get(2)).get("line")));
            assertEquals("1", locals(s, 1).get("i"));
            assertEquals("1", locals(s, 2).get("k"));
            s.request("setBreakpoints", Json.object("source", Json.object("path", l.file().toString()),
                    "breakpoints", List.of()));
            go(s, "next");
            stopped(s);
            assertEquals(line(ITER, "sum := sum + i"), topLine(s));
            assertEquals("2", locals(s, 1).get("i"));
            go(s, "next");
            stopped(s);
            assertEquals("3", locals(s, 1).get("i"));
            go(s, "next");
            stopped(s);
            assertEquals(line(ITER, "stream$putl"), topLine(s));
            assertEquals("6", locals(s, 1).get("sum"));
        }
    }

    @Test
    void stepIntoAnIteratorAndOutToTheBody() throws IOException {
        Launch l = launch(ITER, line(ITER, "for i: int"));
        try (DapSession s = l.session()) {
            stopped(s);
            go(s, "stepIn");
            stopped(s);
            assertEquals("upto", topName(s));
            assertEquals(line(ITER, "k: int := 1"), topLine(s));
            go(s, "stepOut");
            stopped(s);
            assertEquals("start_up", topName(s));
            assertEquals(line(ITER, "sum := sum + i"), topLine(s));
            assertEquals("1", locals(s, 1).get("i"));
        }
    }

    @Test
    void stepOverAYieldGoesToTheBody() throws IOException {
        Launch l = launch(ITER, line(ITER, "yield (k)"));
        try (DapSession s = l.session()) {
            stopped(s);
            s.request("setBreakpoints", Json.object("source", Json.object("path", l.file().toString()),
                    "breakpoints", List.of()));
            go(s, "next");
            stopped(s);
            assertEquals(line(ITER, "sum := sum + i"), topLine(s));
            assertEquals("1", locals(s, 1).get("i"));
            go(s, "next");
            stopped(s);
            // over the end of the body: the next pass, not the iterator
            assertEquals(line(ITER, "sum := sum + i"), topLine(s));
            assertEquals("2", locals(s, 1).get("i"));
        }
    }

    @Test
    void whileStopsOnEveryTest() throws IOException {
        Launch l = launch(ITER, line(ITER, "while k <= n"));
        try (DapSession s = l.session()) {
            for (int k = 1; k <= 4; k++) {
                assertEquals("breakpoint", stopped(s));
                assertEquals(String.valueOf(k), locals(s, 1).get("k"));
                go(s, "continue");
            }
            assertEquals(0, exitCode(s));
        }
    }

    // ---------------------------------------------------------------- values

    private static final String VALUES = """
            point = cluster is create
                rep = record[x, y: int]
                create = proc (x, y: int) returns (cvt)
                    return (rep${x: x, y: y})
                end create
            end point

            start_up = proc ()
                ai: array[int] := array[int]$[1, 2, 3]
                as: array[string] := array[string]$["a\\n", "b"]
                b: bool := true
                c: char := 'q'
                r: real := 1.5
                s: string := "hi"
                p: point := point$create(1, 2)
                o: oneof[none: null, some: int] := oneof[none: null, some: int]$make_some(5)
                an: any := 7
                q: sequence[int] := sequence[int]$[4, 5]
                cyc: array[any] := array[any]$[]
                array[any]$addh(cyc, cyc)
                n: null := nil
                u: string
                done: int := 0
            end start_up
            """;

    @Test
    void valuesInTheFormOfClu() throws IOException {
        Launch l = launch(VALUES, line(VALUES, "done: int"));
        try (DapSession s = l.session()) {
            stopped(s);
            Map<String, Map<?, ?>> v = children(s, scopes(s, 1).get("Locals"));
            assertEquals("[1, 2, 3]", v.get("ai").get("value"));
            assertEquals("array[int]", v.get("ai").get("type"));
            assertEquals(3, DapSession.intOrNull(v.get("ai").get("indexedVariables")));
            assertEquals("[\"a\\n\", \"b\"]", v.get("as").get("value"));
            assertEquals("true", v.get("b").get("value"));
            assertEquals("'q'", v.get("c").get("value"));
            assertEquals(Forms.realForm(1.5f), v.get("r").get("value"));
            assertEquals("\"hi\"", v.get("s").get("value"));
            assertEquals("point {x: 1, y: 2}", v.get("p").get("value"));
            assertEquals("some: 5", v.get("o").get("value"));
            assertEquals("7", v.get("an").get("value"));
            assertEquals("any (int)", v.get("an").get("type"));
            assertEquals("[4, 5]", v.get("q").get("value"));
            assertEquals("nil", v.get("n").get("value"));
            assertEquals(Values.UNASSIGNED, v.get("u").get("value"));

            Map<String, Map<?, ?>> elements = children(s, v.get("ai").get("variablesReference"));
            assertEquals(List.of("[1]", "[2]", "[3]"), List.copyOf(elements.keySet()));
            Map<?, ?> paged = s.request("variables", Json.object("variablesReference",
                    v.get("ai").get("variablesReference"), "filter", "indexed", "start", 1, "count", 1));
            assertEquals(1, ((List<?>) paged.get("variables")).size());

            Map<?, ?> rep = children(s, v.get("p").get("variablesReference")).get("rep");
            assertEquals("{x: 1, y: 2}", rep.get("value"));
            assertEquals("2", children(s, rep.get("variablesReference")).get("y").get("value"));

            assertEquals("5", children(s, v.get("o").get("variablesReference")).get("some").get("value"));

            Map<?, ?> inner = children(s, v.get("cyc").get("variablesReference")).get("[1]");
            Map<?, ?> again = children(s, inner.get("variablesReference")).get("[1]");
            assertNotNull(again.get("variablesReference"));
        }
    }

    @Test
    void sixtyFourBitIntegers() throws IOException {
        String text = """
                start_up = proc ()
                    big: int := 5000000000
                    done: int := 0
                end start_up
                """;
        Launch l = launch(text, Map.of("cluOptions", List.of("--int-bits=64")), List.of("failure"),
                line(text, "done"));
        try (DapSession s = l.session()) {
            stopped(s);
            assertEquals("5000000000", locals(s, 1).get("big"));
        }
    }

    @Test
    void ownVariables() throws IOException {
        String text = """
                start_up = proc ()
                    count()
                    count()
                end start_up

                count = proc ()
                    own n: int := 0
                    n := n + 1
                end count
                """;
        Launch l = launch(text, line(text, "n := n + 1"));
        try (DapSession s = l.session()) {
            stopped(s);
            Object own = scopes(s, 1).get("Own");
            assertEquals("0", children(s, own).get("n").get("value"));
            go(s, "continue");
            stopped(s);
            assertEquals("1", children(s, scopes(s, 1).get("Own")).get("n").get("value"));
        }
    }

    @Test
    void evaluateNamesUnderTheMouse() throws IOException {
        Launch l = launch(BASIC, line(BASIC, "stream$putl"));
        try (DapSession s = l.session()) {
            stopped(s);
            frames(s);
            Map<?, ?> r = s.request("evaluate", Json.object("expression", "y", "frameId", 1, "context", "hover"));
            assertEquals("3", r.get("result"));
            Map<?, ?> bad = s.call("evaluate", Json.object("expression", "y + 1", "frameId", 1, "context", "hover"));
            assertEquals(false, bad.get("success"));
            Map<?, ?> sum = s.request("evaluate", Json.object("expression", "y + 1", "frameId", 1, "context", "watch"));
            assertEquals("4", sum.get("result"));
        }
    }

    // ---------------------------------------------------------------- the library

    @Test
    void libraryCodeIsNotEnteredButShown() throws IOException {
        String text = """
                start_up = proc ()
                    a: array[int] := array[int]$[3, 1, 2]
                    quicksort[int](a, 1, 3, less)
                    done: int := 0
                end start_up

                less = proc (x, y: int) returns (bool)
                    return (x < y)
                end less
                """;
        Launch l = launch(text, line(text, "return (x < y)"));
        try (DapSession s = l.session()) {
            stopped(s);
            List<?> f = frames(s);
            assertEquals("less", ((Map<?, ?>) f.get(0)).get("name"));
            Map<?, ?> library = (Map<?, ?>) f.get(1);
            Map<?, ?> source = (Map<?, ?>) library.get("source");
            Object ref = source.get("sourceReference");
            assertNotNull(ref);
            String content = (String) s.request("source", Json.object("sourceReference", ref)).get("content");
            assertTrue(content.contains("QuickSort"), content);
            s.request("setBreakpoints", Json.object("source", Json.object("path", l.file().toString()),
                    "breakpoints", List.of()));
            go(s, "stepOut");
            stopped(s);
            assertTrue(List.of("less", "start_up").contains(topName(s)), topName(s));
            assertFalse(((Map<?, ?>) frames(s).get(0)).containsKey("presentationHint"));
        }
    }

    // ---------------------------------------------------------------- failures and signals

    private static final String FAILS = """
            start_up = proc ()
                a: array[int] := array[int]$[1]
                x: int := get(a, 5)
            end start_up

            get = proc (a: array[int], i: int) returns (int)
                return (a[i])
            end get
            """;

    @Test
    void stopsWhereAFailureArises() throws IOException {
        Launch l = launch(FAILS);
        try (DapSession s = l.session()) {
            Map<?, ?> stop = s.event("stopped");
            assertEquals("exception", stop.get("reason"));
            assertTrue(((String) stop.get("text")).startsWith("failure"), String.valueOf(stop.get("text")));
            assertEquals("get", topName(s));
            assertEquals(line(FAILS, "return (a[i])"), topLine(s));
            assertEquals("5", locals(s, 1).get("i"));
            Map<?, ?> info = s.request("exceptionInfo", Json.object("threadId", 1));
            assertEquals("failure", info.get("exceptionId"));
            go(s, "continue");
            assertEquals(255, exitCode(s));
            s.event("terminated");
            assertTrue(s.stderr().contains("failure"), s.stderr());
        }
    }

    @Test
    void stopsOnAStackOverflowFurtherDown() throws IOException {
        String text = """
                start_up = proc ()
                    x: int := deeper(1)
                end start_up

                deeper = proc (n: int) returns (int)
                    return (deeper(n + 1))
                end deeper
                """;
        String old = System.getProperty("clu.stackSize");
        System.setProperty("clu.stackSize", String.valueOf(8L << 20));
        Launch l;
        try {
            l = launch(text);
        } finally {
            if (old == null) {
                System.clearProperty("clu.stackSize");
            } else {
                System.setProperty("clu.stackSize", old);
            }
        }
        try (DapSession s = l.session()) {
            Map<?, ?> stop = s.event("stopped");
            assertEquals("failure: stack overflow", stop.get("text"));
            assertEquals("deeper", topName(s));
            assertTrue(frames(s).size() > 10);
            go(s, "continue");
            assertEquals(255, exitCode(s));
        }
    }

    @Test
    void noStopWithoutTheFailureFilter() throws IOException {
        Launch l = launch(FAILS, Map.of(), List.of());
        try (DapSession s = l.session()) {
            assertEquals(255, exitCode(s));
            assertFalse(s.hasEvent("stopped"));
        }
    }

    @Test
    void signalStatements() throws IOException {
        String text = """
                start_up = proc ()
                    x: int := find(3) except when missing: x := 0 end
                end start_up

                find = proc (n: int) returns (int) signals (missing)
                    signal missing
                end find
                """;
        Launch l = launch(text, Map.of(), List.of("failure", "signal"));
        try (DapSession s = l.session()) {
            Map<?, ?> stop = s.event("stopped");
            assertEquals("exception", stop.get("reason"));
            assertEquals("signal missing", stop.get("text"));
            assertEquals("find", topName(s));
            go(s, "continue");
            assertEquals(0, exitCode(s));
        }
    }

    // ---------------------------------------------------------------- pause, terminate, input

    private static final String ENDLESS = """
            start_up = proc ()
                i: int := 0
                while true do
                    i := i + 1
                    if i > 1000000 then i := 0 end
                    end
            end start_up
            """;

    @Test
    void pauseAnEndlessLoop() throws IOException {
        Launch l = launch(ENDLESS);
        try (DapSession s = l.session()) {
            go(s, "pause");
            assertEquals("pause", stopped(s));
            assertEquals("start_up", topName(s));
            s.request("terminate", null);
            s.event("terminated");
        }
    }

    @Test
    void terminateARunningProgram() throws IOException {
        Launch l = launch(ENDLESS);
        try (DapSession s = l.session()) {
            s.request("terminate", null);
            s.event("terminated");
        }
    }

    @Test
    void inputFromAFile() throws IOException {
        String text = """
                start_up = proc ()
                    pi: stream := stream$primary_input()
                    po: stream := stream$primary_output()
                    stream$putl(po, "got " || stream$getl(pi))
                end start_up
                """;
        write("input.txt", "hello\n");
        Launch l = launch(text, Map.of("stdin", "input.txt"), List.of("failure"));
        try (DapSession s = l.session()) {
            assertEquals(0, exitCode(s));
            s.event("terminated");
            assertEquals("got hello\n", s.stdout());
        }
    }

    @Test
    void outputBeforeAStopIsShown() throws IOException {
        String text = """
                start_up = proc ()
                    po: stream := stream$primary_output()
                    stream$putl(po, "first")
                    stream$putl(po, "second")
                end start_up
                """;
        Launch l = launch(text, line(text, "second"));
        try (DapSession s = l.session()) {
            stopped(s);
            assertEquals("first\n", s.stdout());
            go(s, "continue");
            s.event("terminated");
            assertEquals("first\nsecond\n", s.stdout());
        }
    }

    @Test
    void aProgramWithErrors() throws IOException {
        Path file = write("bad.clu", "start_up = proc ()\n    x: int := \"no\"\nend start_up\n");
        try (DapSession s = new DapSession()) {
            s.request("initialize", Json.object("adapterID", "clu"));
            Map<?, ?> r = s.call("launch", Json.object("program", file.toString()));
            assertEquals(false, r.get("success"));
            s.event("terminated");
            assertTrue(s.stderr().contains("bad.clu"), s.stderr());
        }
    }

    @Test
    void runWithoutDebugging() throws IOException {
        Launch l = launch(BASIC, Map.of("noDebug", true), List.of("failure"), line(BASIC, "x: int := 1"));
        try (DapSession s = l.session()) {
            assertEquals(0, exitCode(s));
            assertFalse(s.hasEvent("stopped"));
        }
    }
}
