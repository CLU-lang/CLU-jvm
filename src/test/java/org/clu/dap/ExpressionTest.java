package org.clu.dap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Expressions in the debugger: evaluation in the scope of a frame, conditions, hit counts and
 * log messages of breakpoints, and changed variables.
 */
class ExpressionTest {

    @TempDir
    Path dir;

    private static final String LOOP = """
            start_up = proc ()
                po: stream := stream$primary_output()
                total: int := 0
                for i: int in int$from_to(1, 5) do
                    total := total + i
                    end
                stream$putl(po, "total " || int$unparse(total))
            end start_up
            """;

    private static final String VALUES = """
            point = cluster is make, get_x, mirror
                rep = record[x, y: int]
                make = proc (x, y: int) returns (cvt)
                    return (rep${x: x, y: y})
                end make
                get_x = proc (p: cvt) returns (int)
                    return (p.x)
                end get_x
                mirror = proc (p: cvt) returns (cvt)
                    q: rep := rep${x: p.y, y: p.x}
                    return (q)
                end mirror
            end point

            limit = 10

            start_up = proc ()
                big = 100
                po: stream := stream$primary_output()
                p: point := point$make(1, 2)
                a: array[int] := array[int]$[5, 6, 7]
                s: string := "abc"
                r: record[n: int, t: string] := record[n: int, t: string]${n: 1, t: "t"}
                v: any := 3
                total: int := sum(a)
                m: point := point$mirror(p)
                stream$putl(po, int$unparse(total) || " " || int$unparse(a[1]) || " " || s || " "
                    || int$unparse(r.n))
            end start_up

            sum = proc (a: array[int]) returns (int)
                t: int := 0
                for x: int in array[int]$elements(a) do
                    t := t + x
                    end
                return (t)
            end sum

            fails = proc (a: array[int]) returns (int)
                return (a[10])
            end fails

            forever = proc () returns (int)
                while true do
                    end
                return (0)
            end forever

            shout = proc (s: string) returns (int)
                stream$putl(stream$primary_output(), s)
                return (string$size(s))
            end shout
            """;

    // ---------------------------------------------------------------- helpers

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

    private record Launch(DapSession session, List<?> breakpoints) {
    }

    /** Starts a session up to configurationDone with the given breakpoints. */
    private Launch launch(String text, Map<?, ?>... breakpoints) throws IOException {
        Path file = dir.resolve("prog.clu");
        Files.writeString(file, text, StandardCharsets.UTF_8);
        DapSession s = new DapSession();
        s.request("initialize", Json.object("adapterID", "clu", "linesStartAt1", true, "columnsStartAt1", true));
        s.request("launch", Json.object("program", file.toString()));
        s.event("initialized");
        Map<?, ?> set = s.request("setBreakpoints", Json.object("source", Json.object("path", file.toString()),
                "breakpoints", List.of(breakpoints)));
        s.request("setExceptionBreakpoints", Json.object("filters", List.of("failure")));
        s.request("configurationDone", null);
        return new Launch(s, (List<?>) set.get("breakpoints"));
    }

    private static Map<String, Object> at(int line, Object... more) {
        Map<String, Object> m = Json.object("line", line);
        m.putAll(Json.object(more));
        return m;
    }

    private static String stopped(DapSession s) {
        return (String) s.event("stopped").get("reason");
    }

    private static void go(DapSession s) throws IOException {
        s.request("continue", Json.object("threadId", 1));
    }

    private static Map<?, ?> frame(DapSession s, int index) throws IOException {
        List<?> frames = (List<?>) s.request("stackTrace", Json.object("threadId", 1)).get("stackFrames");
        return (Map<?, ?>) frames.get(index);
    }

    /** The local variables of the top frame, by name. */
    private static Map<String, Map<?, ?>> locals(DapSession s) throws IOException {
        frame(s, 0);
        Object ref = null;
        for (Object o : (List<?>) s.request("scopes", Json.object("frameId", 1)).get("scopes")) {
            if ("Locals".equals(((Map<?, ?>) o).get("name"))) {
                ref = ((Map<?, ?>) o).get("variablesReference");
            }
        }
        return children(s, ref);
    }

    private static Map<String, Map<?, ?>> children(DapSession s, Object reference) throws IOException {
        Map<String, Map<?, ?>> m = new LinkedHashMap<>();
        for (Object o : (List<?>) s.request("variables", Json.object("variablesReference", reference))
                .get("variables")) {
            Map<?, ?> v = (Map<?, ?>) o;
            m.put((String) v.get("name"), v);
        }
        return m;
    }

    private static String local(DapSession s, String name) throws IOException {
        return (String) locals(s).get(name).get("value");
    }

    /** Evaluates in a frame (from 1); the response, successful or not. */
    private static Map<?, ?> eval(DapSession s, String expression, int frame, String context) throws IOException {
        return s.call("evaluate", Json.object("expression", expression, "frameId", frame, "context", context));
    }

    /** The result of an evaluation in the top frame that must succeed. */
    private static String value(DapSession s, String expression) throws IOException {
        Map<?, ?> r = eval(s, expression, 1, "watch");
        assertEquals(true, r.get("success"), () -> expression + ": " + r.get("message"));
        return (String) ((Map<?, ?>) r.get("body")).get("result");
    }

    /** The message of an evaluation in the top frame that must fail. */
    private static String error(DapSession s, String expression, String context) throws IOException {
        Map<?, ?> r = eval(s, expression, 1, context);
        assertEquals(false, r.get("success"), () -> expression + " gave " + r.get("body"));
        return (String) r.get("message");
    }

    private static boolean verified(Launch l, int index) {
        return Boolean.TRUE.equals(((Map<?, ?>) l.breakpoints().get(index)).get("verified"));
    }

    private static String message(Launch l, int index) {
        return String.valueOf(((Map<?, ?>) l.breakpoints().get(index)).get("message"));
    }

    private static int exitCode(DapSession s) {
        return DapSession.intOrNull(s.event("exited").get("exitCode"));
    }

    /** The values of {@code i} at the stops of a breakpoint in {@link #LOOP}. */
    private List<String> stopsAt(Map<?, ?> breakpoint) throws IOException {
        Launch l = launch(LOOP, breakpoint);
        List<String> seen = new ArrayList<>();
        try (DapSession s = l.session()) {
            assertTrue(verified(l, 0), () -> message(l, 0));
            while (true) {
                Map<?, ?> m = s.await(e -> "event".equals(e.get("type"))
                        && ("stopped".equals(e.get("event")) || "terminated".equals(e.get("event"))));
                if ("terminated".equals(m.get("event"))) {
                    break;
                }
                seen.add(local(s, "i"));
                go(s);
            }
            assertTrue(s.stdout().contains("total 15"), s.stdout());
        }
        return seen;
    }

    // ---------------------------------------------------------------- evaluation

    @Test
    void expressionsSeeWhatTheStatementSees() throws IOException {
        Launch l = launch(VALUES, at(line(VALUES, "total: int := sum(a)")));
        try (DapSession s = l.session()) {
            assertEquals("breakpoint", stopped(s));
            assertEquals("116", value(s, "a[2] + big + limit"));
            assertEquals("18", value(s, "sum(a)"));
            assertEquals("1", value(s, "point$get_x(p)"));
            assertEquals("\"abcd\"", value(s, "s || \"d\""));
            assertEquals("1", value(s, "r.n"));
            assertEquals("true", value(s, "a[1] < a[3] cand s = \"abc\""));
            assertEquals("3", value(s, "v"));
            assertTrue(error(s, "total", "watch").contains("total"));
            assertFalse(error(s, "s + 1", "watch").isEmpty());
            assertFalse(error(s, "a[", "watch").isEmpty());
            assertFalse(error(s, "int", "watch").isEmpty());
            assertEquals("signals bounds", error(s, "a[7]", "repl"));
            go(s);
            assertEquals(0, exitCode(s));
            assertTrue(s.stdout().contains("18 5 abc 1"), s.stdout());
        }
    }

    @Test
    void resultsHaveChildrenAndTypes() throws IOException {
        Launch l = launch(VALUES, at(line(VALUES, "total: int := sum(a)")));
        try (DapSession s = l.session()) {
            stopped(s);
            Map<?, ?> r = (Map<?, ?>) eval(s, "array[int]$fill(1, 5, 7)", 1, "repl").get("body");
            assertEquals("array[int]", r.get("type"));
            assertEquals(5, DapSession.intOrNull(r.get("indexedVariables")));
            assertEquals("7", children(s, r.get("variablesReference")).get("[5]").get("value"));
            Map<?, ?> any = (Map<?, ?>) eval(s, "v", 1, "watch").get("body");
            assertEquals("any (int)", any.get("type"));
        }
    }

    @Test
    void expressionsInClusterOperationsAndCallers() throws IOException {
        Launch l = launch(VALUES, at(line(VALUES, "return (q)")));
        try (DapSession s = l.session()) {
            assertEquals("breakpoint", stopped(s));
            assertEquals("point$mirror", frame(s, 0).get("name"));
            assertEquals("4", value(s, "q.x + p.y"));
            assertEquals("2", value(s, "point$get_x(up(q))"));
            Map<?, ?> caller = eval(s, "a[1] + total", 2, "watch");
            assertEquals("23", ((Map<?, ?>) caller.get("body")).get("result"));
            go(s);
            assertEquals(0, exitCode(s));
        }
    }

    @Test
    void underTheMouseNoCodeRuns() throws IOException {
        Launch l = launch(VALUES, at(line(VALUES, "m: point := point$mirror(p)")));
        try (DapSession s = l.session()) {
            stopped(s);
            assertEquals("6", ((Map<?, ?>) eval(s, "a[2]", 1, "hover").get("body")).get("result"));
            assertEquals("1", ((Map<?, ?>) eval(s, "r.n", 1, "hover").get("body")).get("result"));
            assertFalse(error(s, "sum(a)", "hover").isEmpty());
            assertFalse(error(s, "total + 1", "hover").isEmpty());
        }
    }

    @Test
    void evaluationsDoNotStop() throws IOException {
        Launch l = launch(VALUES, at(line(VALUES, "total: int := sum(a)")), at(line(VALUES, "t := t + x")));
        try (DapSession s = l.session()) {
            assertEquals("breakpoint", stopped(s));
            assertEquals("18", value(s, "sum(a)"));
            // a failure inside an evaluation is its result, not a stop
            assertTrue(error(s, "fails(a)", "repl").contains("bounds"));
            assertEquals("5", value(s, "shout(\"hello\")"));
            assertTrue(s.stdout().contains("hello\n"), s.stdout());
            assertFalse(s.hasEvent("stopped"));
            // the program's own call stops at the breakpoint in sum
            go(s);
            assertEquals("breakpoint", stopped(s));
            assertEquals("sum", frame(s, 0).get("name"));
        }
    }

    @Test
    void endlessEvaluationsEnd() throws IOException {
        System.setProperty("clu.evaluationMillis", "300");
        try {
            Launch l = launch(VALUES, at(line(VALUES, "total: int := sum(a)")));
            try (DapSession s = l.session()) {
                stopped(s);
                assertTrue(error(s, "forever()", "repl").contains("too long"));
                assertEquals("18", value(s, "sum(a)"));
                go(s);
                assertEquals(0, exitCode(s));
            }
        } finally {
            System.clearProperty("clu.evaluationMillis");
        }
    }

    @Test
    void evaluationNeedsAPausedProgram() throws IOException {
        Launch l = launch(LOOP);
        try (DapSession s = l.session()) {
            s.event("terminated");
            Map<?, ?> r = s.call("evaluate", Json.object("expression", "1", "context", "repl"));
            assertEquals(false, r.get("success"));
        }
    }

    // ---------------------------------------------------------------- breakpoints

    @Test
    void conditionsChooseTheStops() throws IOException {
        assertEquals(List.of("3"), stopsAt(at(line(LOOP, "total := total + i"), "condition", "i = 3")));
        assertEquals(List.of("4", "5"), stopsAt(at(line(LOOP, "total := total + i"), "condition", "total > 5")));
    }

    @Test
    void hitCountsChooseTheStops() throws IOException {
        int line = line(LOOP, "total := total + i");
        assertEquals(List.of("4", "5"), stopsAt(at(line, "hitCondition", "4")));
        assertEquals(List.of("2"), stopsAt(at(line, "hitCondition", "== 2")));
        assertEquals(List.of("2", "4"), stopsAt(at(line, "hitCondition", "%2")));
        assertEquals(List.of("1", "2"), stopsAt(at(line, "hitCondition", "<3")));
        // hits count only where the condition holds
        assertEquals(List.of("4"), stopsAt(at(line, "condition", "i > 2", "hitCondition", "==2")));
    }

    @Test
    void logpointsWriteAndGoOn() throws IOException {
        Launch l = launch(LOOP, at(line(LOOP, "total := total + i"), "logMessage",
                "i={i} total={total} {\"text\" || int$unparse(i)} {{x}}"));
        try (DapSession s = l.session()) {
            assertTrue(verified(l, 0), () -> message(l, 0));
            assertEquals(0, exitCode(s));
            assertFalse(s.hasEvent("stopped"));
            assertTrue(s.console().contains("i=1 total=0 text1 {x}\n"), s.console());
            assertTrue(s.console().contains("i=5 total=10 text5 {x}\n"), s.console());
        }
    }

    @Test
    void wrongBreakpointsAreNotVerified() throws IOException {
        int line = line(LOOP, "total := total + i");
        Launch l = launch(LOOP, at(line, "condition", "i + 1"), at(line, "condition", "j = 1"),
                at(line, "hitCondition", "often"), at(line, "logMessage", "i={i"),
                at(line, "logMessage", "{nothing}"), at(line, "condition", "i = 2"));
        try (DapSession s = l.session()) {
            assertTrue(message(l, 0).contains("bool"), message(l, 0));
            assertTrue(message(l, 1).contains("j"), message(l, 1));
            assertTrue(message(l, 2).contains("hit count"), message(l, 2));
            assertTrue(message(l, 3).contains("{"), message(l, 3));
            assertTrue(message(l, 4).contains("nothing"), message(l, 4));
            for (int i = 0; i < 5; i++) {
                assertFalse(verified(l, i));
            }
            assertTrue(verified(l, 5));
            assertEquals("breakpoint", stopped(s));
            assertEquals("2", local(s, "i"));
        }
    }

    @Test
    void aConditionThatFailsStops() throws IOException {
        Launch l = launch(LOOP, at(line(LOOP, "total := total + i"), "condition", "10 / (3 - i) > 100"));
        try (DapSession s = l.session()) {
            assertEquals("breakpoint", stopped(s));
            assertEquals("3", local(s, "i"));
            assertTrue(s.console().contains("zero_divide"), s.console());
        }
    }

    private static final String GENERIC = """
            start_up = proc ()
                po: stream := stream$primary_output()
                stream$putl(po, show[int](42))
                stream$putl(po, show[real](2.5))
            end start_up

            show = proc [t: type] (x: t) returns (string)
                    where t has unparse: proctype (t) returns (string)
                for k: int in int$from_to(1, 1) do
                    twice = 2
                    k := k * twice
                    end
                return (t$unparse(x))
            end show
            """;

    @Test
    void expressionsInEveryInstanceOfAGenericRoutine() throws IOException {
        Launch l = launch(GENERIC, at(line(GENERIC, "k := k * twice"), "logMessage",
                "{t$unparse(x)} {k * twice}"), at(line(GENERIC, "return (t$unparse(x))")));
        try (DapSession s = l.session()) {
            assertTrue(verified(l, 0), () -> message(l, 0));
            assertEquals("breakpoint", stopped(s));
            assertEquals("show[int]", frame(s, 0).get("name"));
            assertEquals("\"42\"", value(s, "t$unparse(x)"));
            // checked for the instance: t is int here, whatever the where clause requires
            assertEquals("43", value(s, "x + 1"));
            assertEquals("int", ((Map<?, ?>) eval(s, "x", 1, "watch").get("body")).get("type"));
            assertFalse(error(s, "twice", "watch").isEmpty());
            go(s);
            assertEquals("breakpoint", stopped(s));
            assertEquals("show[real]", frame(s, 0).get("name"));
            assertEquals("\"2.500000e+00\"", value(s, "t$unparse(x)"));
            assertTrue(error(s, "x + 1", "watch").contains("real$add"));
            assertEquals(value(s, "5.0"), value(s, "x * 2.0"));
            go(s);
            assertEquals(0, exitCode(s));
            assertTrue(s.console().contains("42 2\n"), s.console());
            assertTrue(s.console().contains("2.500000e+00 2\n"), s.console());
        }
    }

    private static final String INSTANCES = """
            start_up = proc ()
                po: stream := stream$primary_output()
                for i: int in int$from_to(1, 5) do
                    stream$putl(po, int$unparse(same[int](i)))
                    end
                if same[bool](true) then stream$putl(po, "yes") end
                b: box[int] := box[int]$make(20)
                stream$putl(po, int$unparse(box[int]$get(b)))
            end start_up

            same = proc [t: type] (x: t) returns (t)
                y: t := x
                return (y)
            end same

            box = cluster [t: type] is make, get
                rep = record[item: t]
                make = proc (x: t) returns (cvt)
                    return (rep${item: x})
                end make
                get = proc (b: cvt) returns (t)
                    return (b.item)
                end get
            end box
            """;

    @Test
    void breakpointsInGenericRoutinesAreCheckedPerInstance() throws IOException {
        Launch l = launch(INSTANCES, at(line(INSTANCES, "return (y)"), "condition", "y > 3"),
                at(line(INSTANCES, "y: t := x"), "logMessage", "x={x + 10}"),
                at(line(INSTANCES, "return (b.item)")),
                at(line(INSTANCES, "return (rep${item: x})"), "condition", "x >"));
        try (DapSession s = l.session()) {
            // wrong for every instance, right for int
            assertTrue(verified(l, 0), () -> message(l, 0));
            assertTrue(verified(l, 1), () -> message(l, 1));
            // no instance mends a syntax error
            assertFalse(verified(l, 3));
            assertTrue(message(l, 3).startsWith("condition:"), message(l, 3));
            assertEquals("breakpoint", stopped(s));
            assertEquals("same[int]", frame(s, 0).get("name"));
            assertEquals("4", local(s, "y"));
            assertEquals("5", value(s, "y + 1"));
            go(s);
            assertEquals("breakpoint", stopped(s));
            assertEquals("5", local(s, "y"));
            go(s);
            // y > 3 has no meaning for bool: the program stops and says why
            assertEquals("breakpoint", stopped(s));
            assertEquals("same[bool]", frame(s, 0).get("name"));
            assertTrue(s.console().contains("cannot be evaluated: type bool has no operation gt"), s.console());
            go(s);
            assertEquals("breakpoint", stopped(s));
            assertEquals("box[int]$get", frame(s, 0).get("name"));
            // the representation and the operations of the cluster instance
            assertEquals("21", value(s, "b.item + 1"));
            assertEquals("40", value(s, "rep$get_item(rep${item: b.item * 2})"));
            assertEquals("10", value(s, "get(make(9)) + 1"));
            go(s);
            assertEquals(0, exitCode(s));
            assertTrue(s.console().contains("x=11\n"), s.console());
            assertTrue(s.console().contains("x=15\n"), s.console());
            assertTrue(s.console().contains("x=<type bool has no operation add>\n"), s.console());
        }
    }

    // ---------------------------------------------------------------- changing variables

    @Test
    void variablesElementsAndComponentsChange() throws IOException {
        Launch l = launch(VALUES, at(line(VALUES, "total: int := sum(a)")));
        try (DapSession s = l.session()) {
            stopped(s);
            Map<String, Map<?, ?>> locals = locals(s);
            Object scope = null;
            frame(s, 0);
            for (Object o : (List<?>) s.request("scopes", Json.object("frameId", 1)).get("scopes")) {
                if ("Locals".equals(((Map<?, ?>) o).get("name"))) {
                    scope = ((Map<?, ?>) o).get("variablesReference");
                }
            }
            Map<?, ?> changed = s.request("setVariable", Json.object("variablesReference", scope, "name", "s",
                    "value", "s || \"xyz\""));
            assertEquals("\"abcxyz\"", changed.get("value"));
            Map<?, ?> wrong = s.call("setVariable", Json.object("variablesReference", scope, "name", "s",
                    "value", "5"));
            assertEquals(false, wrong.get("success"));
            assertTrue(String.valueOf(wrong.get("message")).contains("string"));
            Map<?, ?> any = s.request("setVariable", Json.object("variablesReference", scope, "name", "v",
                    "value", "\"now a string\""));
            assertEquals("any (string)", any.get("type"));
            locals = locals(s);
            Object array = locals.get("a").get("variablesReference");
            assertEquals("50", s.request("setVariable", Json.object("variablesReference", array, "name", "[1]",
                    "value", "a[1] * 10")).get("value"));
            Object record = locals(s).get("r").get("variablesReference");
            assertEquals("42", s.request("setVariable", Json.object("variablesReference", record, "name", "n",
                    "value", "41 + r.n")).get("value"));
            assertEquals("[50, 6, 7]", local(s, "a"));
            go(s);
            assertEquals(0, exitCode(s));
            assertTrue(s.stdout().contains("63 50 abcxyz 42"), s.stdout());
        }
    }
}
