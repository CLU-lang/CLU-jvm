package org.clu.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The call hierarchy. In the texts, {@code @} marks the cursor and <code>{|</code> ...
 * <code>|}</code> the ranges of the calls the answer must have.
 */
class CallHierarchyTest {

    @TempDir
    Path dir;

    private Workspace workspace;
    private Features features;
    private String uri;
    private String mainText;
    private int cursor;

    /** The marked ranges of all files, as {@code file:line:start-end}, sorted. */
    private final TreeSet<String> expected = new TreeSet<>();

    /** A text with its markers removed, the cursor and the marked ranges. */
    private record Marked(String text, int cursor, List<int[]> ranges) {
        static Marked of(String marked) {
            StringBuilder b = new StringBuilder();
            List<int[]> ranges = new ArrayList<>();
            int cursor = -1;
            int start = -1;
            for (int i = 0; i < marked.length(); i++) {
                if (marked.startsWith("{|", i)) {
                    start = b.length();
                    i++;
                } else if (marked.startsWith("|}", i)) {
                    ranges.add(new int[] { start, b.length() });
                    i++;
                } else if (marked.charAt(i) == '@') {
                    cursor = b.length();
                } else {
                    b.append(marked.charAt(i));
                }
            }
            return new Marked(b.toString(), cursor, ranges);
        }
    }

    private void open(String main) {
        open(main, Map.of(), List.of());
    }

    private void open(String main, Map<String, String> others, List<String> libraries) {
        try {
            for (Map.Entry<String, String> e : others.entrySet()) {
                Marked m = Marked.of(e.getValue());
                Path p = dir.resolve(e.getKey());
                Files.createDirectories(p.getParent());
                Files.writeString(p, m.text(), StandardCharsets.ISO_8859_1);
                expect(e.getKey(), m);
            }
            Marked m = Marked.of(main);
            Files.writeString(dir.resolve("main.clu"), m.text(), StandardCharsets.ISO_8859_1);
            expect("main.clu", m);
            cursor = m.cursor();
            mainText = m.text();
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
        workspace = new Workspace();
        workspace.configure(List.of(new Workspace.Folder(dir, 32, libraries.stream().map(dir::resolve).toList())), 32);
        uri = Uris.uri(dir.resolve("main.clu"));
        workspace.documents().put(new Documents.Document(uri, 1, mainText));
        features = new Features(workspace);
    }

    private void expect(String file, Marked m) {
        LineMap lines = new LineMap(m.text());
        for (int[] r : m.ranges()) {
            Map<String, Object> s = lines.position(r[0]);
            Map<String, Object> e = lines.position(r[1]);
            expected.add(file + ":" + s.get("line") + ":" + s.get("character") + "-" + e.get("character"));
        }
    }

    /** The item at the cursor, sent through JSON as the client would. */
    private Map<?, ?> prepare() {
        Object answer = features.request("textDocument/prepareCallHierarchy", Json.object("textDocument",
                Json.object("uri", uri), "position", new LineMap(mainText).position(cursor)));
        if (answer == null) {
            return null;
        }
        List<?> items = (List<?>) Json.parse(Json.write(answer));
        assertEquals(1, items.size());
        return (Map<?, ?>) items.get(0);
    }

    private List<?> calls(String method, Map<?, ?> item) {
        return (List<?>) Json.parse(Json.write(features.request(method, Json.object("item", item))));
    }

    /** The names of the callers or callees, in the order of the answer. */
    private static List<String> names(List<?> calls, String key) {
        List<String> names = new ArrayList<>();
        for (Object o : calls) {
            names.add((String) ((Map<?, ?>) ((Map<?, ?>) o).get(key)).get("name"));
        }
        return names;
    }

    /**
     * The ranges of the calls, in the form of {@link #expected}. The ranges of incoming calls are
     * in the caller's file; those of outgoing calls are in the file of the item.
     */
    private TreeSet<String> ranges(List<?> calls, String key, Map<?, ?> item) {
        TreeSet<String> result = new TreeSet<>();
        for (Object o : calls) {
            Map<?, ?> c = (Map<?, ?>) o;
            String u = (String) (key.equals("from") ? (Map<?, ?>) c.get("from") : item).get("uri");
            for (Object r : (List<?>) c.get("fromRanges")) {
                result.add(file(u) + ":" + range((Map<?, ?>) r));
            }
        }
        return result;
    }

    private String file(String u) {
        return Features.isLibraryUri(u) ? "library" : dir.relativize(Uris.path(u)).toString().replace('\\', '/');
    }

    private static String range(Map<?, ?> r) {
        Map<?, ?> s = (Map<?, ?>) r.get("start");
        Map<?, ?> e = (Map<?, ?>) r.get("end");
        return s.get("line") + ":" + s.get("character") + "-" + e.get("character");
    }

    private void incoming(List<String> callers) {
        Map<?, ?> item = prepare();
        assertNotNull(item);
        List<?> calls = calls("callHierarchy/incomingCalls", item);
        assertEquals(callers, names(calls, "from"));
        assertEquals(expected, ranges(calls, "from", item));
    }

    private void outgoing(List<String> callees) {
        Map<?, ?> item = prepare();
        assertNotNull(item);
        List<?> calls = calls("callHierarchy/outgoingCalls", item);
        assertEquals(callees, names(calls, "to"));
        assertEquals(expected, ranges(calls, "to", item));
    }

    // ---------------------------------------------------------------- prepare

    static final String PROGRAM = """
            square = proc (n: int) returns (int)
                return (n * n)
            end square

            apply = proc (f: proctype (int) returns (int), x: int) returns (int)
                return (f(x))
            end apply

            start_up = proc ()
                po: stream := stream$primary_output()
                stream$putl(po, int$unparse(square(3) + apply(square, 4)))
            end start_up
            """;

    @Test
    void prepareOnADeclarationGivesTheRoutine() {
        open(PROGRAM.replace("square = proc", "squ@are = proc"));
        Map<?, ?> item = prepare();
        assertEquals("square", item.get("name"));
        assertEquals(12, ((Number) item.get("kind")).intValue());
        assertEquals("proc (n: int) returns (int)", item.get("detail"));
        assertEquals("main.clu", file((String) item.get("uri")));
        assertEquals("0:0-10", range((Map<?, ?>) item.get("range")));
        assertEquals(2, ((Number) ((Map<?, ?>) ((Map<?, ?>) item.get("range")).get("end")).get("line")).intValue());
        assertEquals("0:0-6", range((Map<?, ?>) item.get("selectionRange")));
    }

    @Test
    void prepareOnACallGivesTheCalledRoutine() {
        open(PROGRAM.replace("int$unparse(square(3)", "int$unparse(sq@uare(3)"));
        assertEquals("square", prepare().get("name"));
    }

    @Test
    void prepareInsideABodyGivesTheRoutineAroundIt() {
        open(PROGRAM.replace("po: stream", "p@o: stream"));
        assertEquals("start_up", prepare().get("name"));
    }

    @Test
    void prepareOutsideARoutineGivesNothing() {
        open("% a comment@\n" + PROGRAM);
        assertNull(prepare());
    }

    @Test
    void prepareOnAnOperationOfABuiltInTypeGivesIt() {
        open(PROGRAM.replace("int$unparse", "int$unp@arse"));
        Map<?, ?> item = prepare();
        assertEquals("int$unparse", item.get("name"));
        assertEquals(6, ((Number) item.get("kind")).intValue());
        assertEquals("library", file((String) item.get("uri")));
    }

    // ---------------------------------------------------------------- incoming

    @Test
    void incomingCallsAreGroupedByCaller() {
        open("""
                sq@uare = proc (n: int) returns (int)
                    return (n * n)
                end square

                apply = proc (f: proctype (int) returns (int), x: int) returns (int)
                    return (f(x))
                end apply

                quad = proc (n: int) returns (int)
                    return ({|square|}({|square|}(n)))
                end quad

                start_up = proc ()
                    po: stream := stream$primary_output()
                    stream$putl(po, int$unparse({|square|}(3) + apply({|square|}, 4) + quad(2)))
                end start_up
                """);
        incoming(List.of("quad", "start_up"));
    }

    @Test
    void aRecursiveRoutineCallsItself() {
        open("""
                fa@ct = proc (n: int) returns (int)
                    if n <= 1 then return (1) end
                    return (n * {|fact|}(n - 1))
                end fact

                start_up = proc ()
                    x: int := {|fact|}(5)
                end start_up
                """);
        incoming(List.of("fact", "start_up"));
    }

    @Test
    void aCallInAnOwnDeclarationOfAClusterIsACallFromTheCluster() {
        open("""
                ze@ro = proc () returns (int)
                    return (0)
                end zero

                counter = cluster is next
                    rep = int
                    own n: int := {|zero|}()
                    next = proc () returns (int)
                        n := n + 1
                        return (n)
                    end next
                end counter
                """);
        incoming(List.of("counter"));
    }

    @Test
    void aRoutineInATableOfRoutinesIsCalledFromTheEquate() {
        open("""
                kel@vin = proc (x: real) returns (real)
                    return (x + 273.15)
                end kelvin

                conv = struct[letter: char, func: proctype (real) returns (real)]

                convs = sequence[conv]$[
                    conv${letter: 'K', func: {|kelvin|}}
                ]

                start_up = proc ()
                    for c: conv in sequence[conv]$elements(convs) do
                        x: real := c.func(1.0)
                    end
                end start_up
                """);
        incoming(List.of("convs"));
        Map<?, ?> from = (Map<?, ?>) ((Map<?, ?>) calls("callHierarchy/incomingCalls", prepare()).get(0)).get("from");
        assertEquals(14, ((Number) from.get("kind")).intValue());
        assertEquals(List.of("kelvin"), names(calls("callHierarchy/outgoingCalls", from), "to"));
    }

    @Test
    void anOperationIsCalledThroughItsNameAndItsOperator() {
        open("""
                point = cluster is create, add, get_x
                    rep = record[x, y: int]
                    create = proc (x, y: int) returns (cvt)
                        return (rep${x: x, y: y})
                    end create
                    a@dd = proc (p, q: cvt) returns (cvt)
                        return (rep${x: p.x + q.x, y: p.y + q.y})
                    end add
                    get_x = proc (p: cvt) returns (int)
                        return (p.x)
                    end get_x
                end point

                start_up = proc ()
                    p: point := point$create(1, 2)
                    q: point := p {|+|} p
                    r: point := point${|add|}(q, p)
                end start_up
                """);
        incoming(List.of("start_up"));
    }

    @Test
    void callersInOtherProgramsOfALibraryUnitAreFound() {
        open("""
                start_up = proc ()
                    x: int := {|tw@ice|}(2) + {|twice|}(3)
                end start_up
                """,
                Map.of("lib/mk.clu", """
                        twice = proc (n: int) returns (int)
                            return (n + n)
                        end twice
                        """, "other.clu", """
                        start_up = proc ()
                            y: int := {|twice|}(4)
                        end start_up
                        """), List.of("lib/mk.clu"));
        Map<?, ?> item = prepare();
        List<?> calls = calls("callHierarchy/incomingCalls", item);
        assertEquals(List.of("start_up", "start_up"), names(calls, "from"));
        assertEquals(expected, ranges(calls, "from", item));
    }

    @Test
    void anItemWhoseRoutineIsGoneHasNoCalls() {
        open(PROGRAM.replace("square = proc", "squ@are = proc"));
        Map<?, ?> item = prepare();
        workspace.documents().put(new Documents.Document(uri, 2, "start_up = proc ()\nend start_up\n"));
        assertEquals(List.of(), calls("callHierarchy/incomingCalls", item));
        assertEquals(List.of(), calls("callHierarchy/outgoingCalls", item));
    }

    // ---------------------------------------------------------------- outgoing

    @Test
    void outgoingCallsLeaveOutTheBuiltInTypes() {
        open("""
                square = proc (n: int) returns (int)
                    return (n * n)
                end square

                apply = proc (f: proctype (int) returns (int), x: int) returns (int)
                    return (f(x))
                end apply

                st@art_up = proc ()
                    po: stream := stream$primary_output()
                    stream$putl(po, int$unparse({|square|}(3) + {|apply|}({|square|}, 4)))
                    stream$putl(po, {|trim_both|}("  x  "))
                end start_up
                """);
        outgoing(List.of("square", "apply", "trim_both"));
    }

    @Test
    void outgoingCallsIncludeOperatorsOfClustersAndIterators() {
        open("""
                point = cluster is create, add
                    rep = record[x, y: int]
                    create = proc (x, y: int) returns (cvt)
                        return (rep${x: x, y: y})
                    end create
                    add = proc (p, q: cvt) returns (cvt)
                        return (rep${x: p.x + q.x, y: p.y + q.y})
                    end add
                end point

                upto = iter (n: int) yields (int)
                    for i: int in int$from_to(1, n) do
                        yield (i)
                    end
                end upto

                start_up = proc ()
                    p: point := point${|create|}(1, 2)
                    for i: int in {|upto|}(3) do
                        p := p {|+|} p
                    end
                    @
                end start_up
                """);
        outgoing(List.of("point$create", "upto", "point$add"));
    }

    @Test
    void prepareOnAClusterNameGivesNothing() {
        open(PROGRAM + """

                counter = cluster is next
                    rep = int
                    next = proc () returns (int)
                        return (1)
                    end next
                end counter
                """);
        assertNull(prepareAt("counter = cluster"));
    }

    /** The item at the start of a text of the main document. */
    private Map<?, ?> prepareAt(String at) {
        cursor = mainText.indexOf(at);
        return prepare();
    }

    @Test
    void outgoingCallsOfAnItemFromTheIncomingCallsWork() {
        open("""
                ze@ro = proc () returns (int)
                    return (0)
                end zero

                counter = cluster is next
                    rep = int
                    own n: int := zero()
                    next = proc () returns (int)
                        n := n + 1
                        return (n)
                    end next
                end counter
                """);
        Map<?, ?> item = prepare();
        Map<?, ?> from = (Map<?, ?>) ((Map<?, ?>) calls("callHierarchy/incomingCalls", item).get(0)).get("from");
        assertEquals("counter", from.get("name"));
        assertEquals(5, ((Number) from.get("kind")).intValue());
        List<?> out = calls("callHierarchy/outgoingCalls", from);
        assertEquals(List.of("zero"), names(out, "to"));
    }
}
