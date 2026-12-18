package org.clu.dap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.clu.lsp.Json;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Function breakpoints: they stop at the first statement of a routine, in every instance or in one. */
class FunctionBreakpointTest {

    @TempDir
    Path dir;

    private static final String PROGRAM = """
            start_up = proc ()
                po: stream := stream$primary_output()
                for i: int in int$from_to(1, 3) do
                    stream$putl(po, int$unparse(twice(i)))
                    end
                if same[bool](true) then stream$putl(po, "yes") end
                stream$putl(po, int$unparse(same[int](7)))
                b: box[int] := box[int]$make(20)
                stream$putl(po, int$unparse(box[int]$get(b)))
                c: box[bool] := box[bool]$make(false)
                if box[bool]$get(c) then stream$putl(po, "no") end
                empty()
            end start_up

            twice = proc (n: int) returns (int)
                m: int
                m := 2 * n
                return (m)
            end twice

            same = proc [t: type] (x: t) returns (t)
                return (x)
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

            empty = proc ()
            end empty
            """;

    private static int line(String part) {
        String[] lines = PROGRAM.split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
            if (lines[i].contains(part)) {
                return i + 1;
            }
        }
        throw new AssertionError("no line with " + part);
    }

    private static Map<?, ?> top(DapSession s) throws IOException {
        List<?> frames = (List<?>) s.request("stackTrace", Json.object("threadId", 1)).get("stackFrames");
        return (Map<?, ?>) frames.get(0);
    }

    private static String value(DapSession s, String expression) throws IOException {
        Map<?, ?> body = s.request("evaluate", Json.object("expression", expression, "frameId", 1,
                "context", "watch"));
        return (String) body.get("result");
    }

    @Test
    void functionBreakpointsStopWhereTheRoutineBegins() throws IOException {
        Path file = dir.resolve("prog.clu");
        Files.writeString(file, PROGRAM, StandardCharsets.UTF_8);
        try (DapSession s = new DapSession()) {
            Map<?, ?> init = s.request("initialize", Json.object("adapterID", "clu"));
            assertEquals(true, init.get("supportsFunctionBreakpoints"));
            s.request("launch", Json.object("program", file.toString()));
            s.event("initialized");
            List<?> set = (List<?>) s.request("setFunctionBreakpoints", Json.object("breakpoints", List.of(
                    Json.object("name", "twice", "condition", "n >= 2"),
                    Json.object("name", "same [ int ]"),
                    Json.object("name", "box$get"),
                    Json.object("name", "box"),
                    Json.object("name", "nothing"),
                    Json.object("name", "empty"),
                    Json.object("name", "twice[int]"),
                    Json.object("name", "twice", "condition", "q > 1"),
                    Json.object("name", "box[int$make"))))
                    .get("breakpoints");
            s.request("configurationDone", null);
            for (int i = 0; i < 3; i++) {
                assertEquals(true, ((Map<?, ?>) set.get(i)).get("verified"), () -> set.toString());
            }
            assertEquals(line("twice = proc"), DapSession.intOrNull(((Map<?, ?>) set.get(0)).get("line")));
            assertEquals(file.toAbsolutePath().normalize().toString(),
                    ((Map<?, ?>) ((Map<?, ?>) set.get(0)).get("source")).get("path"));
            String[] unverified = { "is a cluster; name one of its operations", "the program has no routine nothing",
                "empty has no statements", "twice has no parameters", "condition:", "do not match" };
            for (int i = 0; i < unverified.length; i++) {
                Map<?, ?> bp = (Map<?, ?>) set.get(3 + i);
                assertEquals(false, bp.get("verified"));
                assertTrue(String.valueOf(bp.get("message")).contains(unverified[i]), bp.toString());
            }

            // the condition is checked at the first statement: the declaration reports nothing
            for (String n : List.of("2", "3")) {
                assertEquals("function breakpoint", s.event("stopped").get("reason"));
                Map<?, ?> f = top(s);
                assertEquals("twice", f.get("name"));
                assertEquals(line("m := 2 * n"), DapSession.intOrNull(f.get("line")));
                assertEquals(n, value(s, "n"));
                s.request("continue", Json.object("threadId", 1));
            }
            // same[bool] runs first, but only same[int] is named
            assertEquals("function breakpoint", s.event("stopped").get("reason"));
            assertEquals("same[int]", top(s).get("name"));
            assertEquals("7", value(s, "x"));
            s.request("continue", Json.object("threadId", 1));
            // box$get stops in every instance, box$make in none
            for (String name : List.of("box[int]$get", "box[bool]$get")) {
                assertEquals("function breakpoint", s.event("stopped").get("reason"));
                Map<?, ?> f = top(s);
                assertEquals(name, f.get("name"));
                assertEquals(line("return (b.item)"), DapSession.intOrNull(f.get("line")));
                s.request("continue", Json.object("threadId", 1));
            }
            assertEquals(0, DapSession.intOrNull(s.event("exited").get("exitCode")));
            assertEquals("2\n4\n6\nyes\n7\n20\n", s.stdout());
            assertFalse(s.console().contains("cannot be evaluated"), s.console());
        }
    }

    @Test
    void aFunctionBreakpointCountsHitsAndSaysWhyItsConditionFails() throws IOException {
        Path file = dir.resolve("prog.clu");
        Files.writeString(file, PROGRAM, StandardCharsets.UTF_8);
        try (DapSession s = new DapSession()) {
            s.request("initialize", Json.object("adapterID", "clu"));
            s.request("launch", Json.object("program", file.toString()));
            s.event("initialized");
            s.request("setFunctionBreakpoints", Json.object("breakpoints", List.of(
                    Json.object("name", "twice", "hitCondition", "3"),
                    Json.object("name", "same", "condition", "x > 5"))));
            s.request("configurationDone", null);
            assertEquals("function breakpoint", s.event("stopped").get("reason"));
            assertEquals("3", value(s, "n"));
            s.request("continue", Json.object("threadId", 1));
            // the condition is wrong for bool: the program stops and says why
            assertEquals("function breakpoint", s.event("stopped").get("reason"));
            assertEquals("same[bool]", top(s).get("name"));
            assertTrue(s.console().contains("The condition of the function breakpoint on same cannot be evaluated"),
                    s.console());
            s.request("continue", Json.object("threadId", 1));
            assertEquals("function breakpoint", s.event("stopped").get("reason"));
            assertEquals("same[int]", top(s).get("name"));
            s.request("continue", Json.object("threadId", 1));
            assertEquals(0, DapSession.intOrNull(s.event("exited").get("exitCode")));
        }
    }
}
