package org.clu.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Completion and signature help on small programs; {@code @} marks the cursor. */
class CompletionTest {

    static final String PROGRAM = """
            % A counter that counts up.
            counter = cluster is create, bump, value, get_count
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

                get_count = proc (c: cvt) returns (int)
                    return (c.n)
                end get_count
            end counter

            point = record[x, y: int]
            shape = oneof[circle: int, square: point]

            % Twice a number.
            twice = proc (n: int) returns (int)
                return (2 * n)
            end twice

            biggest = proc [t: type] (a: array[t]) returns (t)
                    where t has lt: proctype (t, t) returns (bool)
                best: t := a[array[t]$low(a)]
                for e: t in array[t]$elements(a) do
                    if best < e then best := e end
                    end
                return (best)
            end biggest

            start_up = proc ()
                po: stream := stream$primary_output()
                c: counter := counter$create()
                p: point := point${x: 1, y: 2}
                s: shape := shape$make_circle(3)
                @@
                later: int := 0
            end start_up
            """;

    @TempDir
    Path dir;

    /** The answer to a request at the cursor, with the line {@code @@} replaced by {@code line}. */
    private Object ask(String method, String line) {
        String text = PROGRAM.replace("@@", line);
        int offset = text.indexOf('@');
        text = text.substring(0, offset) + text.substring(offset + 1);
        Workspace w = new Workspace();
        w.configure(List.of(new Workspace.Folder(dir, 32, List.of())), 32);
        String uri = Uris.uri(dir.resolve("main.clu"));
        w.documents().put(new Documents.Document(uri, 1, text));
        Features f = new Features(w);
        return f.request(method, Json.object("textDocument", Json.object("uri", uri), "position",
                new LineMap(text).position(offset)));
    }

    private List<String> labels(String line) {
        List<?> items = (List<?>) ask("textDocument/completion", line);
        return items.stream().map(i -> (String) ((Map<?, ?>) i).get("label")).toList();
    }

    private Map<?, ?> item(String line, String label) {
        List<?> items = (List<?>) ask("textDocument/completion", line);
        return (Map<?, ?>) items.stream().filter(i -> label.equals(((Map<?, ?>) i).get("label"))).findFirst()
                .orElse(null);
    }

    @Test
    void operationsOfBuiltinTypes() {
        List<String> l = labels("x: int := int$@");
        assertTrue(l.containsAll(List.of("add", "parse", "unparse", "from_to")), l.toString());
        assertFalse(l.contains("start_up"), l.toString());
        assertTrue(labels("stream$pu@").contains("putl"));
        assertTrue(labels("a: array[int] := array[int]$@").containsAll(List.of("addh", "elements", "fill")));
    }

    @Test
    void operationsOfClusters() {
        assertEquals(List.of("create", "bump", "value", "get_count"),
                labels("counter$@").stream().sorted((a, b) -> PROGRAM.indexOf(a + " =") - PROGRAM.indexOf(b + " ="))
                        .toList());
        Map<?, ?> create = item("counter$@", "create");
        assertEquals("counter$create = proc () returns (cvt)", create.get("detail"));
    }

    @Test
    void operationsOfSelectorTypes() {
        List<String> l = labels("point$@");
        assertTrue(l.containsAll(List.of("get_x", "set_y", "equal", "copy", "r_gets_r")), l.toString());
        l = labels("shape$@");
        assertTrue(l.containsAll(List.of("make_circle", "is_square", "value_circle", "o2v")), l.toString());
        Map<?, ?> get = item("point$@", "get_x");
        assertEquals("proctype (record[x: int, y: int]) returns (int)", get.get("detail"));
    }

    @Test
    void fieldsAfterAPeriod() {
        assertEquals(List.of("x", "y"), labels("p.@"));
        assertEquals(List.of("x", "y"), labels("p.x := p.@"));
        assertEquals(List.of("count"), labels("i: int := c.@"));
    }

    @Test
    void fieldsInConstructorsAndTags() {
        assertEquals(List.of("x", "y"), labels("q: point := point${@"));
        assertEquals(List.of("circle", "square"), labels("""
                tagcase s
                      tag @
                    end"""));
    }

    @Test
    void visibleNamesAndKeywords() {
        List<String> l = labels("@");
        assertTrue(l.containsAll(List.of("po", "c", "p", "s", "twice", "counter", "point", "biggest", "stream",
                "if", "for", "end", "true")), l.toString());
        assertFalse(l.contains("later"), "declared after the cursor");
        assertFalse(l.contains("n"), "a parameter of another routine");
        Map<?, ?> twice = item("@", "twice");
        assertEquals("twice = proc (n: int) returns (int)", twice.get("detail"));
        assertTrue(((Map<?, ?>) twice.get("documentation")).get("value").toString().contains("Twice a number."));
        assertTrue(l.indexOf("po") < l.indexOf("twice") && l.indexOf("twice") < l.indexOf("stream"),
                "nearer names first: " + l);
    }

    @Test
    void namesInsideARoutineWithParameters() {
        String text = PROGRAM.replace("best: t := a[array[t]$low(a)]", "best: t := a[array[t]$low(@)]");
        List<String> l = labelsOf(text);
        assertTrue(l.containsAll(List.of("a", "t")), l.toString());
        assertFalse(l.contains("best"), "declared by this statement");
        text = PROGRAM.replace("if best < e then", "if best < @ then");
        assertTrue(labelsOf(text).containsAll(List.of("a", "best", "e")));
    }

    @Test
    void operationsRequiredOfTypeParameters() {
        String text = PROGRAM.replace("if best < e then", "if t$@ then");
        assertEquals(List.of("lt"), labelsOf(text));
    }

    @Test
    void operationsInsideTheirCluster() {
        String text = PROGRAM.replace("c.n := c.n + 1", "c.n := c.@ + 1");
        assertEquals(List.of("n"), labelsOf(text));
        text = PROGRAM.replace("return (rep${n: 0})", "return (rep$@)");
        assertTrue(labelsOf(text).containsAll(List.of("get_n", "set_n")));
    }

    @Test
    void nothingInCommentsAndStrings() {
        assertEquals(List.of(), labels("% int$@"));
        assertEquals(List.of(), labels("stream$putl(po, \"int$@\")"));
    }

    private List<String> labelsOf(String text) {
        int offset = text.indexOf('@');
        String clean = text.replace("@@", "").replace("@", "");
        Workspace w = new Workspace();
        w.configure(List.of(new Workspace.Folder(dir, 32, List.of())), 32);
        String uri = Uris.uri(dir.resolve("main.clu"));
        w.documents().put(new Documents.Document(uri, 1, clean));
        Features f = new Features(w);
        List<?> items = (List<?>) f.request("textDocument/completion", Json.object("textDocument",
                Json.object("uri", uri), "position", new LineMap(clean).position(offset)));
        return items.stream().map(i -> (String) ((Map<?, ?>) i).get("label")).toList();
    }

    // ---------------------------------------------------------------- signature help

    private Map<?, ?> help(String line) {
        return (Map<?, ?>) ask("textDocument/signatureHelp", line);
    }

    private static String label(Map<?, ?> help) {
        return (String) ((Map<?, ?>) ((List<?>) help.get("signatures")).get(0)).get("label");
    }

    private static long active(Map<?, ?> help) {
        return ((Number) help.get("activeParameter")).longValue();
    }

    @Test
    void signatureOfAnUnfinishedCall() {
        Map<?, ?> h = help("x: int := twice(@");
        assertNotNull(h);
        assertEquals("twice(n: int) returns (int)", label(h));
        assertEquals(0, active(h));
        Map<?, ?> sig = (Map<?, ?>) ((List<?>) h.get("signatures")).get(0);
        assertTrue(((Map<?, ?>) sig.get("documentation")).get("value").toString().contains("Twice a number."));
    }

    @Test
    void activeArgument() {
        Map<?, ?> h = help("stream$putl(po, @");
        assertTrue(label(h).startsWith("stream$putl("), label(h));
        assertEquals(1, active(h));
        h = help("stream$putl(po, int$unparse(twice(3)) || @)");
        assertEquals(1, active(h));
        h = help("stream$putl(po, int$unparse(@))");
        assertTrue(label(h).startsWith("int$unparse("), label(h));
        assertEquals(0, active(h));
    }

    @Test
    void parametersOfOperationsAreBound() {
        Map<?, ?> h = help("a: array[int] := array[int]$new()\n    array[int]$addh(a, @");
        assertTrue(label(h).contains("array[int]"), label(h));
        assertEquals(1, active(h));
        List<?> parameters = (List<?>) ((Map<?, ?>) ((List<?>) h.get("signatures")).get(0)).get("parameters");
        assertEquals(2, parameters.size());
    }

    @Test
    void noSignatureOutsideCalls() {
        assertNull(help("x: int := (1 + @"));
        assertNull(help("x: int := 1 @"));
        assertNull(help("% twice(@"));
    }
}
