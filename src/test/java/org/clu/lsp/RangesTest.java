package org.clu.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.clu.LanguageOptions;
import org.clu.parse.ParseResult;
import org.clu.parse.Parser;
import org.clu.source.SourceText;
import org.junit.jupiter.api.Test;

/** Folding ranges and selection ranges. In the selection tests, {@code @} marks the cursor. */
class RangesTest {

    private static ParseResult parse(String text) {
        return Parser.parse(new SourceText("t.clu", text), new LanguageOptions(32));
    }

    /** The folding ranges as {@code start-end}, with {@code c} after a comment block. */
    private static List<String> folds(String text) {
        List<String> result = new ArrayList<>();
        for (Object o : Ranges.folding(parse(text), new LineMap(text))) {
            Map<?, ?> m = (Map<?, ?>) Json.parse(Json.write(o));
            result.add(((Number) m.get("startLine")).intValue() + "-" + ((Number) m.get("endLine")).intValue()
                    + ("comment".equals(m.get("kind")) ? "c" : ""));
        }
        return result;
    }

    private static String lines(String... lines) {
        return String.join("\n", lines) + "\n";
    }

    @Test
    void routineLoopAndIfArms() {
        String text = lines(
                "% A comment block",
                "% of two lines.",
                "sum = proc (a: array[int]) returns (int)",
                "    s: int := 0",
                "    for x: int in array[int]$elements(a) do",
                "        if x > 0 then",
                "            s := s + x",
                "        elseif x < -10 then",
                "            s := s - 1",
                "        else",
                "            s := s",
                "        end",
                "    end",
                "    return(s)",
                "end sum");
        assertEquals(List.of("0-1c", "2-13", "4-11", "5-6", "7-8", "9-10"), folds(text));
    }

    @Test
    void tagcaseAndExceptFoldByArm() {
        String text = lines(
                "f = proc (o: oneof[a: int, b: string])",
                "    tagcase o",
                "        tag a (n: int):",
                "            stream$putl(stream$primary_output(), int$unparse(n))",
                "        others:",
                "            return",
                "    end",
                "    x: int := int$parse(\"12\")",
                "    except when bad:",
                "               x := 0",
                "           when overflow:",
                "               x := 1",
                "    end",
                "end f");
        assertEquals(List.of("0-12", "2-3", "4-5", "8-9", "10-11"), folds(text));
    }

    @Test
    void clusterWithOperations() {
        String text = lines(
                "point = cluster is create, get_x",
                "    rep = record[x, y: int]",
                "    create = proc (x, y: int) returns (cvt)",
                "        return(rep${x: x, y: y})",
                "    end create",
                "    get_x = proc (p: cvt) returns (int)",
                "        return(p.x)",
                "    end get_x",
                "end point");
        assertEquals(List.of("0-7", "2-3", "5-6"), folds(text));
    }

    @Test
    void equatesWhileBeginAndOneLiners() {
        String text = lines(
                "g = proc ()",
                "    table = sequence[int]$[1,",
                "                           2,",
                "                           3]",
                "    i: int := 0",
                "    while i < 3 do i := i + 1 end",
                "    while i < 6 do",
                "        begin",
                "            i := i + 1",
                "        end",
                "    end",
                "    if i > 9 then i := 0 end",
                "end g");
        assertEquals(List.of("0-11", "1-3", "6-9", "7-8"), folds(text));
    }

    @Test
    void commentBlocksNeedTwoLinesOfTheirOwn() {
        String text = lines(
                "% one",
                "x = 3 % trailing",
                "% two",
                "% three",
                "y = 4");
        assertEquals(List.of("2-3c"), folds(text));
    }

    @Test
    void brokenTextStillFolds() {
        String text = lines(
                "f = proc ()",
                "    if x then",
                "        y := ",
                "    end",
                "end f",
                "g = proc (",
                "end g");
        List<String> folds = folds(text);
        assertTrue(folds.contains("0-3"), folds.toString());
    }

    // ---------------------------------------------------------------- selection

    /** The texts of the selection steps at the cursor, from the innermost out. */
    private static List<String> steps(String marked) {
        int cursor = marked.indexOf('@');
        String text = marked.substring(0, cursor) + marked.substring(cursor + 1);
        LineMap lines = new LineMap(text);
        Map<?, ?> range = (Map<?, ?>) Json.parse(Json.write(Ranges.selection(parse(text), lines, cursor)));
        List<String> steps = new ArrayList<>();
        while (range != null) {
            Map<?, ?> r = (Map<?, ?>) range.get("range");
            int start = lines.offset((Map<?, ?>) r.get("start"));
            int end = lines.offset((Map<?, ?>) r.get("end"));
            steps.add(text.substring(start, end));
            range = (Map<?, ?>) range.get("parent");
        }
        return steps;
    }

    private static final String ROUTINE = "f = proc (a: int) returns (int)\n    return(a + 1 * a)\nend f";

    @Test
    void selectionGrowsFromAnExpressionToTheDocument() {
        String marked = "% head\n" + ROUTINE.replace("1 * a", "@1 * a") + "\n";
        List<String> steps = steps(marked);
        String text = marked.replace("@", "");
        assertEquals("1", steps.get(0));
        assertEquals("1 * a", steps.get(1));
        assertEquals("a + 1 * a", steps.get(2));
        assertTrue(steps.contains(ROUTINE), steps.toString());
        assertEquals(text, steps.get(steps.size() - 1));
        for (int i = 1; i < steps.size(); i++) {
            assertTrue(steps.get(i).contains(steps.get(i - 1)) && steps.get(i).length() > steps.get(i - 1).length(),
                    steps.toString());
        }
    }

    @Test
    void selectionInACommentStartsWithTheComment() {
        List<String> steps = steps("% the h@ead\n" + ROUTINE + "\n");
        assertEquals("% the head", steps.get(0));
        assertEquals(2, steps.size(), steps.toString());
    }

    @Test
    void selectionAtTheEndOfANameStartsWithTheName() {
        List<String> steps = steps(ROUTINE.replace("return(a +", "return(a@ +") + "\n");
        assertEquals("a", steps.get(0));
        assertEquals("a + 1 * a", steps.get(1));
    }

    // ---------------------------------------------------------------- linked editing

    /** The texts and lines of the linked ranges at the cursor, or {@code null}. */
    private static List<String> linked(String marked) {
        int cursor = marked.indexOf('@');
        String text = marked.substring(0, cursor) + marked.substring(cursor + 1);
        LineMap lines = new LineMap(text);
        Map<String, Object> answer = Ranges.linked(parse(text), lines, cursor);
        if (answer == null) {
            return null;
        }
        Map<?, ?> m = (Map<?, ?>) Json.parse(Json.write(answer));
        assertEquals(Ranges.WORD, m.get("wordPattern"));
        List<String> result = new ArrayList<>();
        for (Object o : (List<?>) m.get("ranges")) {
            Map<?, ?> r = (Map<?, ?>) o;
            result.add(text.substring(lines.offset((Map<?, ?>) r.get("start")), lines.offset((Map<?, ?>) r.get("end")))
                    + "@" + ((Map<?, ?>) r.get("start")).get("line"));
        }
        return result;
    }

    private static final String CLUSTER = lines(
            "Point = cluster is create, get_x",
            "    rep = record[x, y: int]",
            "    create = proc (x, y: int) returns (cvt)",
            "        return(rep${x: x, y: y})",
            "        end create",
            "    get_x = proc (p: cvt) returns (int)",
            "        return(p.x)",
            "        end get_x",
            "    end Point",
            "sum = proc (a: int) returns (int)",
            "    return(a)",
            "    end sum");

    @Test
    void linkedEditingOfHeadingAndEnd() {
        assertEquals(List.of("sum@9", "sum@11"), linked(CLUSTER.replace("sum = proc", "s@um = proc")));
        assertEquals(List.of("sum@9", "sum@11"), linked(CLUSTER.replace("end sum", "end sum@")));
        assertEquals(List.of("Point@0", "Point@8"), linked(CLUSTER.replace("end Point", "end @Point")));
    }

    @Test
    void linkedEditingOfAnOperationIncludesTheIsList() {
        assertEquals(List.of("get_x@5", "get_x@7", "get_x@0"), linked(CLUSTER.replace("    get_x = proc", "    get@_x = proc")));
        assertEquals(List.of("create@2", "create@4", "create@0"), linked(CLUSTER.replace("is create", "is cr@eate")));
    }

    @Test
    void noLinkedEditingWithoutASecondPlace() {
        assertEquals(null, linked(CLUSTER.replace("end sum", "end Sum").replace("sum = proc", "su@m = proc")));
        assertEquals(null, linked(lines("f = proc ()", "    end").replace("f = proc", "@f = proc")));
        assertEquals(null, linked(CLUSTER.replace("return(a)", "return(@a)")));
    }

    @Test
    void theRequestsAnswerForEveryPosition() {
        Workspace w = new Workspace();
        String uri = "untitled:t";
        String text = ROUTINE + "\n";
        w.documents().put(new Documents.Document(uri, 1, text));
        Features f = new Features(w);
        LineMap lines = new LineMap(text);
        Object folds = f.request("textDocument/foldingRange", Json.object("textDocument", Json.object("uri", uri)));
        assertEquals(1, ((List<?>) folds).size());
        Object answer = f.request("textDocument/selectionRange", Json.object("textDocument", Json.object("uri", uri),
                "positions", List.of(lines.position(0), lines.position(text.indexOf("1 *")))));
        assertEquals(2, ((List<?>) answer).size());
        assertEquals(List.of(), f.request("textDocument/documentLink",
                Json.object("textDocument", Json.object("uri", uri))));
    }
}
