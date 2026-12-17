package org.clu.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Renaming on small programs; {@code @} marks the cursor. */
class RenameTest {

    static final String PROGRAM = """
            % A counter that counts up.
            counter = cluster is create, bump, value, lt
                rep = record[n: int]
                own made: int := 0

                create = proc () returns (cvt)
                    made := made + 1
                    return (rep${n: 0})
                end create

                bump = proc (c: cvt)
                    c.n := c.n + 1
                end bump

                value = proc (c: cvt) returns (int)
                    return (c.n)
                end value

                lt = proc (a, b: cvt) returns (bool)
                    return (a.n < b.n)
                end lt
            end counter

            point = record[x, y: int]
            limit = 10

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
                counter$bump(c)
                total: int := TOTAL_of(counter$value(c))
                Total := total + twice(limit)
                p: point := point${x: 1, y: 2}
                cs: array[counter] := array[counter]$[c]
                m: counter := biggest[counter](cs)
                stream$putl(po, int$unparse(total + p.x + counter$value(m)))
            end start_up

            total_of = proc (n: int) returns (int)
                k: int := n
                return (k)
            end total_of
            """;

    @TempDir
    Path dir;

    private Workspace workspace;
    private Features features;

    /** The files of a folder: {@code main.clu} with the cursor, and others; the folder's libraries. */
    private String uri(String main, Map<String, String> others, List<String> libraries) {
        try {
            for (Map.Entry<String, String> e : others.entrySet()) {
                Path p = dir.resolve(e.getKey());
                Files.createDirectories(p.getParent());
                Files.writeString(p, e.getValue(), StandardCharsets.ISO_8859_1);
            }
            Files.writeString(dir.resolve("main.clu"), main.replace("@", ""), StandardCharsets.ISO_8859_1);
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
        workspace = new Workspace();
        workspace.configure(List.of(new Workspace.Folder(dir, 32, libraries.stream().map(dir::resolve).toList())), 32);
        String uri = Uris.uri(dir.resolve("main.clu"));
        workspace.documents().put(new Documents.Document(uri, 1, main.replace("@", "")));
        features = new Features(workspace);
        return uri;
    }

    private Map<String, Object> params(String uri, String text, Object... more) {
        int offset = text.indexOf('@');
        Map<String, Object> p = new LinkedHashMap<>(Json.object("textDocument", Json.object("uri", uri), "position",
                new LineMap(text.replace("@", "")).position(offset)));
        for (int i = 0; i < more.length; i += 2) {
            p.put((String) more[i], more[i + 1]);
        }
        return p;
    }

    /** The texts of the files after renaming at the cursor, by file name relative to the folder. */
    private Map<String, String> rename(String main, String newName, Map<String, String> others, List<String> libraries) {
        String uri = uri(main, others, libraries);
        Map<?, ?> edit = (Map<?, ?>) features.request("textDocument/rename", params(uri, main, "newName", newName));
        Map<String, String> result = new LinkedHashMap<>();
        for (Map.Entry<?, ?> e : ((Map<?, ?>) edit.get("changes")).entrySet()) {
            Path p = Uris.path((String) e.getKey());
            String text;
            try {
                text = Files.readString(p, StandardCharsets.ISO_8859_1);
            } catch (IOException x) {
                throw new RuntimeException(x);
            }
            LineMap lines = new LineMap(text);
            List<Map<?, ?>> edits = new ArrayList<>();
            for (Object o : (List<?>) e.getValue()) {
                edits.add((Map<?, ?>) o);
            }
            edits.sort(Comparator.comparingInt(
                    (Map<?, ?> x) -> lines.offset((Map<?, ?>) ((Map<?, ?>) x.get("range")).get("start"))).reversed());
            StringBuilder b = new StringBuilder(text);
            for (Map<?, ?> x : edits) {
                Map<?, ?> range = (Map<?, ?>) x.get("range");
                b.replace(lines.offset((Map<?, ?>) range.get("start")), lines.offset((Map<?, ?>) range.get("end")),
                        (String) x.get("newText"));
            }
            result.put(dir.relativize(p).toString().replace('\\', '/'), b.toString());
        }
        return result;
    }

    private String rename(String main, String newName) {
        return rename(main, newName, Map.of(), List.of()).get("main.clu");
    }

    /** The message of the error that refuses a rename. */
    private String refused(String main, String newName) {
        String uri = uri(main, Map.of(), List.of());
        Server.ResponseError e = assertThrows(Server.ResponseError.class,
                () -> features.request("textDocument/rename", params(uri, main, "newName", newName)));
        return e.getMessage();
    }

    private String refusedPrepare(String main) {
        String uri = uri(main, Map.of(), List.of());
        Server.ResponseError e = assertThrows(Server.ResponseError.class,
                () -> features.request("textDocument/prepareRename", params(uri, main)));
        return e.getMessage();
    }

    private static String at(String marker) {
        assertTrue(PROGRAM.contains(marker.replace("@", "")), marker);
        return PROGRAM.replace(marker.replace("@", ""), marker);
    }

    @Test
    void prepareGivesTheNameAndItsRange() {
        String main = at("Total := @total");
        String uri = uri(main, Map.of(), List.of());
        Map<?, ?> r = (Map<?, ?>) features.request("textDocument/prepareRename", params(uri, main));
        assertEquals("total", r.get("placeholder"));
    }

    @Test
    void localVariableInAnySpelling() {
        String out = rename(at("Total := @total"), "sum");
        assertTrue(out.contains("sum: int := TOTAL_of(counter$value(c))"), out);
        assertTrue(out.contains("sum := sum + twice(limit)"), out);
        assertTrue(out.contains("int$unparse(sum + p.x"), out);
        assertTrue(out.contains("TOTAL_of("), "a different symbol with a similar name stays");
    }

    @Test
    void routinesWithTheirEndName() {
        String out = rename(at("@total_of = proc"), "tally");
        assertTrue(out.contains("total: int := tally(counter$value(c))"), out);
        assertTrue(out.contains("tally = proc (n: int)"), out);
        assertTrue(out.contains("end tally"), out);
    }

    @Test
    void clustersAndTheirOperations() {
        String out = rename(at("c: @counter :="), "tally");
        assertTrue(out.contains("tally = cluster is create"), out);
        assertTrue(out.contains("end tally"), out);
        assertTrue(out.contains("c: tally := tally$create()"), out);
        assertTrue(out.contains("array[tally]$[c]"), out);
        assertTrue(out.contains("biggest[tally](cs)"), out);

        out = rename(at("counter$@bump(c)"), "step");
        assertTrue(out.contains("cluster is create, step, value"), out);
        assertTrue(out.contains("step = proc (c: cvt)"), out);
        assertTrue(out.contains("end step"), out);
        assertTrue(out.contains("counter$step(c)"), out);
    }

    @Test
    void ownVariablesParametersAndEquates() {
        String out = rename(at("made := @made + 1"), "count");
        assertTrue(out.contains("own count: int := 0") && out.contains("count := count + 1"), out);

        out = rename(at("proc [@t: type]"), "elem");
        assertTrue(out.contains("proc [elem: type] (a: array[elem]) returns (elem)"), out);
        assertTrue(out.contains("where elem has lt"), out);
        assertTrue(out.contains("for e: elem in array[elem]$elements(a)"), out);

        out = rename(at("twice(@limit)"), "cap");
        assertTrue(out.contains("cap = 10") && out.contains("twice(cap)"), out);

        out = rename(at("return (2 * @n)"), "x");
        assertTrue(out.contains("twice = proc (x: int) returns (int)\n    return (2 * x)"), out);
        assertTrue(out.contains("total_of = proc (n: int)"), "the argument of another routine stays");
    }

    @Test
    void sameSpellingIsNoChange() {
        String uri = uri(at("Total := @total"), Map.of(), List.of());
        Map<?, ?> edit = (Map<?, ?>) features.request("textDocument/rename",
                params(uri, at("Total := @total"), "newName", "total"));
        assertEquals(Map.of(), edit.get("changes"));
    }

    @Test
    void refusedTargets() {
        assertTrue(refusedPrepare(at("po: @stream")).contains("standard library"));
        assertTrue(refusedPrepare(at("stream$@putl")).contains("standard library"));
        assertTrue(refusedPrepare(at("@rep = record")).contains("rep"));
        assertTrue(refusedPrepare(at("@start_up = proc")).contains("start_up"));
        assertTrue(refusedPrepare(at("if best @< e")).contains("operator"));
        assertTrue(refusedPrepare(at("@% A counter")).contains("no name"));
    }

    @Test
    void refusedNewNames() {
        assertTrue(refused(at("Total := @total"), "9lives").contains("not a name"));
        assertTrue(refused(at("Total := @total"), "if").contains("reserved word"));
        assertTrue(refused(at("Total := @total"), "start_up").contains("special meaning"));
        assertTrue(refused(at("Total := @total"), "a-b").contains("not a name"));
    }

    @Test
    void operationsUsedThroughSugar() {
        String main = """
                pair = cluster is make, add
                    rep = int
                    make = proc (n: int) returns (cvt)
                        return (n)
                    end make
                    @add = proc (a, b: cvt) returns (cvt)
                        return (a + b)
                    end add
                end pair

                start_up = proc ()
                    p: pair := pair$make(1) + pair$make(2)
                end start_up
                """;
        assertTrue(refused(main, "plus").contains("operator or selector at main.clu:12"), refused(main, "plus"));
    }

    @Test
    void conflictsAreRefused() {
        // A declaration with the same name in the same block.
        assertTrue(refused(at("@po: stream"), "c").contains("new problem"), refused(at("@po: stream"), "c"));
        // A global routine that is used where the new name would hide it.
        assertTrue(refused(at("Total := @total"), "twice").contains("would"), refused(at("Total := @total"), "twice"));
        // A global whose new name an inner declaration hides.
        String hidden = refused(at("@twice = proc"), "total");
        assertTrue(hidden.contains("would"), hidden);
        // A type name.
        assertTrue(refused(at("Total := @total"), "int").contains("reserved word"));
        assertTrue(refused(at("Total := @total"), "stream").contains("would"));
        // An operation that a where clause needs elsewhere.
        String message = refused(at("a.n < b.n)\n    end @lt"), "less");
        assertTrue(message.contains("new problem"), message);
    }

    @Test
    void acrossLibraryUnitsAndOtherPrograms() {
        String lib = """
                % Twice a number.
                double = proc (n: int) returns (int)
                    return (2 * n)
                end double
                """;
        String main = """
                start_up = proc ()
                    stream$putl(stream$primary_output(), int$unparse(@double(21)))
                end start_up
                """;
        String other = """
                start_up = proc ()
                    x: int := double(1) + double(2)
                end start_up
                """;
        Map<String, String> out = rename(main, "twice",
                Map.of("lib/math.clu", lib, "other.clu", other), List.of("lib"));
        assertTrue(out.get("main.clu").contains("int$unparse(twice(21))"), out.toString());
        assertTrue(out.get("lib/math.clu").contains("twice = proc (n: int)") && out.get("lib/math.clu").contains("end twice"),
                out.toString());
        assertTrue(out.get("other.clu").contains("twice(1) + twice(2)"), out.toString());
    }

    // ---------------------------------------------------------------- fields, tags and exits

    @Test
    void aRecordFieldIsRenamedInItsTypeAndEveryUse() {
        String main = """
                point = record[x, y: int]
                other = record[x: int]
                start_up = proc ()
                    p: point := point${x: 1, y: 2}
                    p.x := p.@x + 1
                    q: other := other${x: 5}
                    n: int := point$get_x(p) + q.x
                    point$set_x(p, n)
                end start_up
                """;
        assertEquals("""
                point = record[col, y: int]
                other = record[x: int]
                start_up = proc ()
                    p: point := point${col: 1, y: 2}
                    p.col := p.col + 1
                    q: other := other${x: 5}
                    n: int := point$get_col(p) + q.x
                    point$set_col(p, n)
                end start_up
                """, rename(main, "col"));
    }

    @Test
    void prepareGivesTheRangeOfAField() {
        String main = "point = record[x: int]\nstart_up = proc ()\n    p: point := point${x: 1}\n    p.x := point$get_@x(p)\nend start_up\n";
        String uri = uri(main, Map.of(), List.of());
        Map<?, ?> answer = (Map<?, ?>) features.request("textDocument/prepareRename", params(uri, main));
        assertEquals("x", answer.get("placeholder"));
        assertEquals(Json.object("start", Json.object("line", 3, "character", 21),
                "end", Json.object("line", 3, "character", 22)), answer.get("range"));
    }

    @Test
    void theFieldsOfARepAreRenamedInsideTheCluster() {
        String out = rename(at("c.@n := c.n + 1"), "count");
        assertTrue(out.contains("rep = record[count: int]"), out);
        assertTrue(out.contains("return (rep${count: 0})"), out);
        assertTrue(out.contains("c.count := c.count + 1"), out);
        assertTrue(out.contains("return (c.count)"), out);
        assertTrue(out.contains("return (a.count < b.count)"), out);
    }

    @Test
    void theTagsOfAOneofAreRenamedInItsOperationsAndInTagcase() {
        String main = """
                shape = oneof[circle: int, square: int]
                area = proc (s: shape) returns (int)
                    tagcase s
                        tag circle (r: int): return (3 * r * r)
                        tag square (a: int): return (a * a)
                        end
                end area
                start_up = proc ()
                    s: shape := shape$make_@circle(2)
                    if shape$is_circle(s) then s := shape$make_square(shape$value_circle(s)) end
                    n: int := area(s)
                end start_up
                """;
        assertEquals(main.replace("@", "").replace("circle", "round"), rename(main, "round"));
    }

    @Test
    void theTagsOfAVariantAreRenamedInChange() {
        String main = """
                cell = variant[empty: null, full: int]
                start_up = proc ()
                    c: cell := cell$make_empty(nil)
                    cell$change_full(c, 3)
                    tagcase c
                        tag @full (n: int): c := cell$make_full(n + 1)
                        others:
                        end
                end start_up
                """;
        assertEquals(main.replace("@", "").replace("full", "used"), rename(main, "used"));
    }

    @Test
    void aTypeWrittenTwiceIsRefused() {
        String main = """
                start_up = proc ()
                    p: record[x: int] := record[x: int]${x: 1}
                    p.@x := 2
                end start_up
                """;
        String message = refused(main, "z");
        assertTrue(message.contains("more than one place (main.clu:2:15 and main.clu:2:33)"), message);
    }

    @Test
    void aFieldClashIsRefusedByTheCheck() {
        String main = "point = record[x, y: int]\nstart_up = proc ()\n    p: point := point${x: 1, y: 2}\n    p.@x := 3\nend start_up\n";
        assertTrue(refused(main, "y").contains("new problem"));
    }

    @Test
    void aWhereClauseThatNeedsTheFieldIsRefusedByTheCheck() {
        String main = """
                point = record[x: int]
                getx = proc [t: type] (v: t) returns (int)
                        where t has get_x: proctype (t) returns (int)
                    return (t$get_x(v))
                end getx
                start_up = proc ()
                    p: point := point${x: 1}
                    n: int := getx[point](p) + p.@x
                end start_up
                """;
        assertTrue(refused(main, "z").contains("new problem"));
    }

    @Test
    void aFieldOfATypeInALibraryUnitIsRenamedInTheOtherPrograms() {
        String lib = """
                pt = record[a: int]
                mk = proc () returns (pt)
                    return (pt${a: 1})
                end mk
                """;
        String main = """
                start_up = proc ()
                    n: int := mk().@a
                end start_up
                """;
        String other = """
                start_up = proc ()
                    m: int := mk().a + 1
                end start_up
                """;
        Map<String, String> out = rename(main, "b", Map.of("lib/mk.clu", lib, "other.clu", other), List.of("lib/mk.clu"));
        assertEquals(lib.replace("a:", "b:").replace("a: int", "b: int"), out.get("lib/mk.clu"));
        assertEquals(main.replace("@a", "b"), out.get("main.clu"));
        assertEquals(other.replace(".a", ".b"), out.get("other.clu"));
    }

    static final String EXITS = """
            start_up = proc ()
                n: int := 0
                while true do
                    n := n + 1
                    if n > 3 then exit done end
                    if n > 9 then exit done end
                    end except when done: end
                stream$putl(stream$primary_output(), int$unparse(n))
            end start_up
            """;

    @Test
    void anExitIsRenamedWithItsWhenArm() {
        String expected = EXITS.replace("done", "finished");
        assertEquals(expected, rename(EXITS.replace("3 then exit done", "3 then exit @done"), "finished"));
        assertEquals(expected, rename(EXITS.replace("when done", "when @done"), "finished"));
    }

    @Test
    void anExitThatAnInnerArmWouldCatchIsRefused() {
        String main = """
                start_up = proc ()
                    begin
                        begin
                            exit @outer
                        end except when inner: end
                    end except when outer: end
                end start_up
                """;
        assertTrue(refused(main, "inner").contains("would come from somewhere else"));
    }

    @Test
    void anArmThatAlsoCatchesAnExceptionIsRefused() {
        String program = """
                f = proc () signals (oops)
                    signal oops
                end f
                start_up = proc ()
                    begin
                        f()
                        exit oops
                    end except when oops: end
                end start_up
                """;
        assertTrue(refusedPrepare(program.replace("when oops", "when @oops")).contains("only an exit"));
        assertTrue(refusedPrepare(program.replace("exit oops", "exit @oops")).contains("only an exit"));
        assertTrue(refusedPrepare(program.replace("signals (oops)", "signals (@oops)")).contains("only an exit"));
        String value = program.replace("        f()", "        g: proctype () signals (oops) := f\n        g()");
        assertTrue(refusedPrepare(value.replace("when oops", "when @oops")).contains("procedure value"));
    }

    @Test
    void failureIsRefused() {
        assertTrue(refused(EXITS.replace("when done", "when @done"), "failure").contains("special meaning"));
        String main = """
                start_up = proc ()
                    n: int := int$parse("x")
                        except when @failure (s: string): n := 0 end
                end start_up
                """;
        assertTrue(refusedPrepare(main).contains("failure cannot be renamed"));
    }
}
