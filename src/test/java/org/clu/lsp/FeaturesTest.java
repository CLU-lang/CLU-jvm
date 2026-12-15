package org.clu.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FeaturesTest {

    static final String PROGRAM = """
            % A counter that counts up.
            counter = cluster is create, bump, value
                rep = record[n: int]

                create = proc () returns (cvt)
                    return (rep${n: 0})
                end create

                bump = proc (c: cvt)
                    c.n := c.n + 1
                end bump

                value = proc (c: cvt) returns (int)
                    return (c.n)
                end value
            end counter

            % Twice a number.
            twice = proc (n: int) returns (int)
                return (2 * n)
            end twice

            start_up = proc ()
                po: stream := stream$primary_output()
                c: counter := counter$create()
                counter$bump(c)
                x: int := twice(counter$value(c))
                x := x + 1
                a: array[int] := array[int]$[1, 2]
                array[int]$addh(a, x)
                stream$putl(po, int$unparse(a[1] + x))
            end start_up
            """;

    @TempDir
    Path dir;
    LspSession s;
    String uri;

    @BeforeEach
    void open() throws Exception {
        s = new LspSession();
        s.initialize(Json.object("folders", List.of(Json.object("uri", Uris.uri(dir)))));
        uri = Uris.uri(dir.resolve("main.clu"));
        s.open(uri, PROGRAM);
        assertEquals(List.of(), s.diagnostics(uri, 1));
    }

    @AfterEach
    void close() throws Exception {
        s.shutdown();
        s.close();
    }

    /** The position of the {@code nth} occurrence (from 1) of {@code needle} in the program, plus {@code shift}. */
    static Map<String, Object> at(String needle, int nth, int shift) {
        int offset = -1;
        for (int i = 0; i < nth; i++) {
            offset = PROGRAM.indexOf(needle, offset + 1);
        }
        assertTrue(offset >= 0, needle);
        return new LineMap(PROGRAM).position(offset + shift);
    }

    static int lineOf(String needle) {
        return (Integer) new LineMap(PROGRAM).position(PROGRAM.indexOf(needle)).get("line");
    }

    Object ask(String method, Map<String, Object> position) throws Exception {
        return s.request(method, Json.object("textDocument", Json.object("uri", uri), "position", position,
                "context", Json.object("includeDeclaration", true)));
    }

    String hover(String needle, int nth, int shift) throws Exception {
        Object h = ask("textDocument/hover", at(needle, nth, shift));
        if (h == null) {
            return null;
        }
        return (String) ((Map<?, ?>) ((Map<?, ?>) h).get("contents")).get("value");
    }

    static int line(Object location) {
        Map<?, ?> range = (Map<?, ?>) ((Map<?, ?>) location).get("range");
        return ((Number) ((Map<?, ?>) range.get("start")).get("line")).intValue();
    }

    @Test
    void outline() throws Exception {
        List<?> symbols = (List<?>) s.request("textDocument/documentSymbol",
                Json.object("textDocument", Json.object("uri", uri)));
        assertEquals(List.of("counter", "twice", "start_up"), symbols.stream().map(x -> ((Map<?, ?>) x).get("name")).toList());
        Map<?, ?> counter = (Map<?, ?>) symbols.get(0);
        assertEquals("cluster is create, bump, value", counter.get("detail"));
        List<?> children = (List<?>) counter.get("children");
        assertEquals(List.of("rep", "create", "bump", "value"), children.stream().map(x -> ((Map<?, ?>) x).get("name")).toList());
        assertEquals(8L, ((Map<?, ?>) children.get(0)).get("kind"));
        assertEquals(6L, ((Map<?, ?>) children.get(1)).get("kind"));
        assertEquals("proc (n: int) returns (int)", ((Map<?, ?>) symbols.get(1)).get("detail"));
    }

    @Test
    void hoverShowsDeclarationsHeadingsAndComments() throws Exception {
        String h = hover("twice(counter", 1, 1);
        assertTrue(h.contains("twice = proc (n: int) returns (int)"), h);
        assertTrue(h.contains("Twice a number."), h);
        h = hover("x := x + 1", 1, 5);
        assertTrue(h.contains("x: int") && h.contains("variable"), h);
        h = hover("counter$create", 1, 9);
        assertTrue(h.contains("counter$create = proc () returns (cvt)"), h);
        assertTrue(h.contains("operation of counter"), h);
        h = hover("counter = cluster", 1, 0);
        assertTrue(h.contains("counter = cluster is create, bump, value") && h.contains("A counter that counts up."), h);
    }

    @Test
    void hoverShowsTheOperationBehindAnOperator() throws Exception {
        String h = hover("x := x + 1", 1, 7);
        assertTrue(h.contains("int$add"), h);
        h = hover("c.n + 1", 1, 2);
        assertTrue(h.contains("get_n"), h);
        h = hover("$addh", 1, 2);
        assertTrue(h.contains("array$addh = proc (a: at, elt: t)") && h.contains("array[int]$addh: proctype (array[int], int)"), h);
        h = hover("po: stream", 1, 5);
        assertTrue(h.contains("stream = cluster") && h.contains("library type"), h);
        assertNull(hover("% Twice", 1, 3));
    }

    @Test
    void definition() throws Exception {
        Object d = ask("textDocument/definition", at("twice(counter", 1, 2));
        assertEquals(uri, ((Map<?, ?>) d).get("uri"));
        assertEquals(lineOf("twice = proc"), line(d));
        d = ask("textDocument/definition", at("counter$bump", 1, 10));
        assertEquals(lineOf("bump = proc"), line(d));
        d = ask("textDocument/definition", at("x + 1", 1, 0));
        assertEquals(lineOf("x: int := twice"), line(d));
        d = ask("textDocument/definition", at("$addh", 1, 2));
        String lib = (String) ((Map<?, ?>) d).get("uri");
        assertEquals("clu-library:/builtin.spc", lib);
        String text = (String) s.request("clu/libraryText", Json.object("uri", lib));
        String line = text.split("\n", -1)[line(d)];
        assertTrue(line.contains("addh = proc"), line);
    }

    @Test
    void definitionAndHoverInsideTheLibrary() throws Exception {
        String lib = "clu-library:/builtin.spc";
        String text = (String) s.request("clu/libraryText", Json.object("uri", lib));
        int offset = text.indexOf("addh = proc (a: at");
        Object h = s.request("textDocument/hover", Json.object("textDocument", Json.object("uri", lib),
                "position", new LineMap(text).position(offset + 1)));
        String value = (String) ((Map<?, ?>) ((Map<?, ?>) h).get("contents")).get("value");
        assertTrue(value.contains("array$addh = proc (a: at, elt: t)"), value);
    }

    @Test
    void referencesAndHighlights() throws Exception {
        List<?> refs = (List<?>) ask("textDocument/references", at("x: int := twice", 1, 0));
        assertEquals(5, refs.size(), refs.toString());
        refs = (List<?>) ask("textDocument/references", at("twice = proc", 1, 0));
        assertEquals(3, refs.size(), refs.toString()); // the declaration, the call and end twice
        refs = (List<?>) ask("textDocument/references", at("bump = proc", 1, 0));
        assertEquals(4, refs.size(), refs.toString()); // in the is list, the declaration, end bump, the call
        List<?> highlights = (List<?>) ask("textDocument/documentHighlight", at("x := x + 1", 1, 0));
        assertEquals(5, highlights.size(), highlights.toString());
        long writes = highlights.stream().filter(x -> ((Map<?, ?>) x).get("kind").equals(3L)).count();
        assertEquals(2, writes, highlights.toString());
    }
}
