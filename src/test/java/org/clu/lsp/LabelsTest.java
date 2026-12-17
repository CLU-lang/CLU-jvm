package org.clu.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
 * Find references and highlighting of fields, tags and exception names. In the texts, {@code @}
 * marks the cursor and <code>{|</code> ... <code>|}</code> the ranges the answer must have.
 */
class LabelsTest {

    @TempDir
    Path dir;

    private Workspace workspace;
    private Features features;
    private String uri;
    private int cursor;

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

    /** The marked ranges of all files, as {@code file:line:start-end}, sorted. */
    private final TreeSet<String> expected = new TreeSet<>();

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
            workspace = new Workspace();
            workspace.configure(List.of(new Workspace.Folder(dir, 32, libraries.stream().map(dir::resolve).toList())),
                    32);
            uri = Uris.uri(dir.resolve("main.clu"));
            workspace.documents().put(new Documents.Document(uri, 1, m.text()));
            features = new Features(workspace);
            this.mainText = m.text();
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    private String mainText;

    private void expect(String file, Marked m) {
        LineMap lines = new LineMap(m.text());
        for (int[] r : m.ranges()) {
            Map<String, Object> s = lines.position(r[0]);
            Map<String, Object> e = lines.position(r[1]);
            expected.add(file + ":" + s.get("line") + ":" + s.get("character") + "-" + e.get("character"));
        }
    }

    private Map<String, Object> params(Object... more) {
        Map<String, Object> p = new LinkedHashMap<>(Json.object("textDocument", Json.object("uri", uri), "position",
                new LineMap(mainText).position(cursor)));
        for (int i = 0; i < more.length; i += 2) {
            p.put((String) more[i], more[i + 1]);
        }
        return p;
    }

    /** The answer to find references at the cursor, in the form of {@link #expected}. */
    private TreeSet<String> references(boolean declaration) {
        List<?> refs = (List<?>) features.request("textDocument/references",
                params("context", Json.object("includeDeclaration", declaration)));
        TreeSet<String> result = new TreeSet<>();
        for (Object o : refs) {
            Map<?, ?> loc = (Map<?, ?>) o;
            String u = (String) loc.get("uri");
            String file = Features.isLibraryUri(u) ? "library"
                    : dir.relativize(Uris.path(u)).toString().replace('\\', '/');
            result.add(file + ":" + range((Map<?, ?>) loc.get("range")));
        }
        return result;
    }

    private static String range(Map<?, ?> r) {
        Map<?, ?> s = (Map<?, ?>) r.get("start");
        Map<?, ?> e = (Map<?, ?>) r.get("end");
        return s.get("line") + ":" + s.get("character") + "-" + e.get("character");
    }

    /** The answer to highlighting at the cursor, as {@code line:start-end:kind}, sorted. */
    private TreeSet<String> highlights() {
        List<?> hs = (List<?>) features.request("textDocument/documentHighlight", params());
        TreeSet<String> result = new TreeSet<>();
        for (Object o : hs) {
            Map<?, ?> h = (Map<?, ?>) o;
            result.add(range((Map<?, ?>) h.get("range")) + ":" + (((Number) h.get("kind")).intValue() == 3 ? "w" : "r"));
        }
        return result;
    }

    private void check(String main) {
        open(main, Map.of(), List.of());
        assertEquals(expected, references(true));
    }

    // ---------------------------------------------------------------- fields and tags

    static final String FIELDS = """
            point = record[{|x|}, y: int]
            other = record[x: int]
            start_up = proc ()
                p: point := point${{|x|}: 1, y: 2}
                p.{|x|} := p.{|@x|} + point$get_{|x|}(p)
                point$set_{|x|}(p, 3)
                q: other := other${x: 4}
                q.x := q.x + p.y
            end start_up
            """;

    @Test
    void aRecordFieldIsFoundInTheTypeAndEveryUseButNotInAnotherType() {
        check(FIELDS);
    }

    @Test
    void highlightsMarkWritesAndReads() {
        open(FIELDS, Map.of(), List.of());
        assertEquals(new TreeSet<>(List.of("0:15-16:w", "3:23-24:w", "4:6-7:w", "4:13-14:r", "4:27-28:r",
                "5:14-15:w")), highlights());
    }

    @Test
    void declarationsCanBeLeftOut() {
        open(FIELDS, Map.of(), List.of());
        TreeSet<String> refs = references(false);
        assertEquals(expected.size() - 1, refs.size(), refs.toString());
        assertTrue(!refs.contains("main.clu:0:15-16"), refs.toString());
    }

    @Test
    void theFieldsOfARepAreFoundInsideTheCluster() {
        check("""
                counter = cluster is create, bump
                    rep = record[{|n|}: int]
                    create = proc () returns (cvt)
                        return (rep${{|n|}: 0})
                    end create
                    bump = proc (c: cvt)
                        c.{|n|} := c.{|@n|} + 1
                    end bump
                end counter
                start_up = proc ()
                    counter$bump(counter$create())
                end start_up
                """);
    }

    @Test
    void theSameTypeWrittenInAnotherUnitIsTheSameType() {
        String lib = """
                origin = proc () returns (record[{|x|}, y: int])
                    return (record[{|x|}, y: int]${{|x|}: 0, y: 0})
                end origin
                """;
        String main = """
                start_up = proc ()
                    p: record[{|x|}, y: int] := origin()
                    p.{|@x|} := 1
                end start_up
                """;
        open(main, Map.of("lib/origin.clu", lib), List.of("lib"));
        assertEquals(expected, references(true));
    }

    @Test
    void theTagsOfAOneofAreFoundInItsOperationsAndInTagcase() {
        check("""
                result = oneof[{|ok|}: int, bad: string]
                start_up = proc ()
                    r: result := result$make_{|ok|}(1)
                    n: int := 0
                    if result$is_{|ok|}(r) then n := result$value_{|ok|}(r) end
                    tagcase r
                        tag {|o@k|}(v: int): n := v
                        tag bad(s: string): n := 0
                    end
                end start_up
                """);
    }

    @Test
    void theTagsOfAVariantAreFoundInChange() {
        check("""
                box = variant[{|full|}: int, empty: null]
                start_up = proc ()
                    b: box := box$make_{|full|}(1)
                    box$change_{|@full|}(b, 2)
                end start_up
                """);
    }

    // ---------------------------------------------------------------- exceptions

    static final String EXCEPTIONS = """
            find = proc (a: array[int], x: int) returns (int) signals ({|not_found|})
                for i: int in array[int]$indexes(a) do
                    if a[i] = x then return (i) end
                end
                signal {|not_found|}
            end find
            look = proc (a: array[int]) returns (int) signals (not_found)
                return (find(a, 1)) resignal {|not_found|}
            end look
            start_up = proc ()
                a: array[int] := array[int]$[1]
                x: int := 0
                x := find(a, 2)
                    except when {|not_found|}: x := 0 end
                x := look(a)
                    except when not_found: x := 0 end
            end start_up
            """;

    @Test
    void aHeadingLeadsToItsSignalsAndToTheHandlersOfItsCallers() {
        check(EXCEPTIONS.replace("signals ({|not_found|})", "signals ({|not_fo@und|})"));
    }

    @Test
    void aResignalJoinsTheExceptionsOfBothRoutines() {
        String text = EXCEPTIONS.replace("signals (not_found)", "signals ({|not_found|})")
                .replace("when not_found: x := 0", "when {|not_found|}: x := 0")
                .replace("resignal {|not_found|}", "resignal {|not_@found|}");
        check(text);
    }

    @Test
    void aHandlerLeadsToEveryRoutineWhoseExceptionItCatches() {
        check("""
                first = proc () signals ({|empty|})
                    signal {|empty|}
                end first
                second = proc () signals ({|empty|})
                    signal {|empty|}
                end second
                third = proc () signals (empty)
                    signal empty
                end third
                start_up = proc ()
                    begin
                        first()
                        second()
                    end except when {|em@pty|}: end
                    third() except when empty: end
                end start_up
                """);
    }

    @Test
    void anExitLeadsToItsWhenArm() {
        check("""
                start_up = proc ()
                    x: int := 3
                    begin
                        if x = 0 then exit {|zero|} end
                        if x < 0 then exit {|ze@ro|} end
                        x := 1
                    end except when {|zero|}: x := 2 end
                    begin
                        exit zero
                    end except when zero: end
                end start_up
                """);
    }

    @Test
    void failureStandsOnlyForItself() {
        check("""
                start_up = proc ()
                    x: int := 0
                    x := int$parse("1") except when {|fail@ure|}(s: string): x := 1 end
                    x := int$parse("2") except when failure(s: string): x := 2 end
                end start_up
                """);
    }

    @Test
    void theHeadingsOfASpecAndItsImplementationAreBothFound() {
        String spec = """
                pick = proc (n: int) returns (int) signals ({|none|})
                    end pick
                """;
        String impl = """
                pick = proc (n: int) returns (int) signals ({|none|})
                    if n = 0 then signal {|none|} end
                    return (n)
                end pick
                """;
        String main = """
                start_up = proc ()
                    x: int := pick(0) except when {|no@ne|}: x := 1 end
                end start_up
                """;
        open(main, Map.of("lib/pick_if.spc", spec, "lib/pick.clu", impl), List.of("lib"));
        assertEquals(expected, references(true));
    }

    @Test
    void anExceptionOfTheBundledLibraryShowsItsHeading() {
        open("""
                start_up = proc ()
                    x: int := 0
                    x := int$parse("12") except when {|bad_@format|}: x := 1 end
                end start_up
                """, Map.of(), List.of());
        TreeSet<String> refs = references(true);
        assertTrue(refs.containsAll(expected), refs.toString());
        assertEquals(expected.size() + 1, refs.size(), refs.toString());
        assertTrue(refs.stream().anyMatch(r -> r.startsWith("library:")), refs.toString());
        assertEquals(expected, references(false));
    }
}
