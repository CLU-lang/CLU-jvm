package org.clu.dap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.clu.lsp.Json;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Completion in the console: the names, operations and fields that an expression can use where the program is paused. */
class ConsoleCompletionTest {

    @TempDir
    Path dir;

    private static final String PROGRAM = """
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
                secret = proc () returns (int)
                    return (0)
                end secret
            end point

            limit = 10

            start_up = proc ()
                big = 100
                po: stream := stream$primary_output()
                p: point := point$make(1, 2)
                a: array[int] := array[int]$[5, 6, 7]
                r: record[n: int, t: string] := record[n: int, t: string]${n: 1, t: "t"}
                total: int := same[int](a[1])
                m: point := point$mirror(p)
                stream$putl(po, int$unparse(total + r.n))
            end start_up

            same = proc [t: type] (x: t) returns (t)
                y: t := x
                return (y)
            end same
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

    private DapSession launch(int... lines) throws IOException {
        Path file = dir.resolve("prog.clu");
        Files.writeString(file, PROGRAM, StandardCharsets.UTF_8);
        DapSession s = new DapSession();
        Map<?, ?> init = s.request("initialize", Json.object("adapterID", "clu", "columnsStartAt1", true));
        assertEquals(true, init.get("supportsCompletionsRequest"));
        assertEquals(List.of(".", "$"), init.get("completionTriggerCharacters"));
        s.request("launch", Json.object("program", file.toString()));
        s.event("initialized");
        List<Object> bps = new java.util.ArrayList<>();
        for (int l : lines) {
            bps.add(Json.object("line", l));
        }
        s.request("setBreakpoints", Json.object("source", Json.object("path", file.toString()), "breakpoints", bps));
        s.request("configurationDone", null);
        return s;
    }

    /** The proposals for {@code text} with the cursor at its end, by label. */
    private static Map<String, Map<?, ?>> complete(DapSession s, String text) throws IOException {
        Map<?, ?> body = s.request("completions", Json.object("frameId", 1, "text", text,
                "column", text.length() + 1));
        Map<String, Map<?, ?>> m = new LinkedHashMap<>();
        for (Object o : (List<?>) body.get("targets")) {
            Map<?, ?> t = (Map<?, ?>) o;
            m.put((String) t.get("label"), t);
        }
        return m;
    }

    @Test
    void proposesWhatTheStatementSees() throws IOException {
        try (DapSession s = launch(line("total: int := same[int](a[1])"), line("return (y)"), line("return (q)"))) {
            assertEquals("breakpoint", s.event("stopped").get("reason"));
            s.request("stackTrace", Json.object("threadId", 1));

            Map<String, Map<?, ?>> names = complete(s, "");
            for (String name : List.of("p", "a", "r", "po", "big", "limit", "same", "point", "int", "true")) {
                assertTrue(names.containsKey(name), name + " in " + names.keySet());
            }
            // declared at or after the statement
            assertFalse(names.containsKey("total"));
            assertFalse(names.containsKey("m"));
            assertEquals("variable", names.get("a").get("type"));
            assertEquals("array[int]", names.get("a").get("detail"));
            assertEquals("keyword", names.get("true").get("type"));
            // nearer names first
            assertTrue(String.valueOf(names.get("a").get("sortText"))
                    .compareTo(String.valueOf(names.get("same").get("sortText"))) < 0);

            Map<String, Map<?, ?>> ops = complete(s, "point$");
            assertTrue(ops.keySet().containsAll(List.of("make", "get_x", "mirror")), ops.keySet().toString());
            assertFalse(ops.containsKey("secret"), "not exported");
            assertEquals("method", ops.get("make").get("type"));

            Map<String, Map<?, ?>> fields = complete(s, "r.");
            assertEquals(List.of("n", "t"), List.copyOf(fields.keySet()));
            assertEquals("n: int", fields.get("n").get("detail"));
            // after a word, before the cursor; brackets still open
            assertTrue(complete(s, "int$unparse(r.n").containsKey("n"));
            assertTrue(complete(s, "a[1] + int$ad").containsKey("add"));
            assertTrue(complete(s, "p.").containsKey("x"), "get_x makes a field x");
            assertTrue(complete(s, "array[int]$").containsKey("addh"));
            // nothing inside a literal
            assertTrue(complete(s, "\"abc").isEmpty());
            s.request("continue", Json.object("threadId", 1));

            // in the instance for int, t is int
            assertEquals("breakpoint", s.event("stopped").get("reason"));
            s.request("stackTrace", Json.object("threadId", 1));
            assertEquals("int", complete(s, "").get("y").get("detail"));
            assertTrue(complete(s, "t$").containsKey("add"));
            s.request("continue", Json.object("threadId", 1));

            // inside the cluster: the representation and the operations that are not exported
            assertEquals("breakpoint", s.event("stopped").get("reason"));
            s.request("stackTrace", Json.object("threadId", 1));
            assertEquals(List.of("x", "y"), List.copyOf(complete(s, "q.").keySet()));
            assertTrue(complete(s, "p.").containsKey("y"), "p is cvt: its representation");
            assertTrue(complete(s, "point$").containsKey("secret"));
            assertTrue(complete(s, "rep$").containsKey("set_x"));
            s.request("continue", Json.object("threadId", 1));
            assertEquals(0, DapSession.intOrNull(s.event("exited").get("exitCode")));
        }
    }

    @Test
    void proposesNothingWhileTheProgramRuns() throws IOException {
        try (DapSession s = launch()) {
            Map<?, ?> body = s.request("completions", Json.object("text", "a", "column", 2));
            assertEquals(List.of(), body.get("targets"));
            s.event("exited");
        }
    }
}
