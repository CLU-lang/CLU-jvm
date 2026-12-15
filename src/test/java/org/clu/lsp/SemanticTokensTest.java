package org.clu.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Semantic tokens on small programs. */
class SemanticTokensTest {

    static final String EXTRA = """

            shape = oneof[circle: int, square: string]

            area = proc (s: shape) returns (int) signals (bad)
                tagcase s
                  tag circle (r: int): return (3 * r * r)
                  others: signal bad
                  end
            end area
            """;

    @TempDir
    Path dir;

    private String text;

    /** A token decoded to absolute positions. */
    record Tok(int line, int character, int length, String type, List<String> modifiers) {
    }

    private List<Tok> tokens(String source, Map<String, Object> range) {
        text = source;
        Workspace w = new Workspace();
        w.configure(List.of(new Workspace.Folder(dir, 32, List.of())), 32);
        String uri = Uris.uri(dir.resolve("main.clu"));
        w.documents().put(new Documents.Document(uri, 1, source));
        Features f = new Features(w);
        Map<String, Object> params = range == null ? Json.object("textDocument", Json.object("uri", uri))
                : Json.object("textDocument", Json.object("uri", uri), "range", range);
        Map<?, ?> answer = (Map<?, ?>) f.request(range == null ? "textDocument/semanticTokens/full"
                : "textDocument/semanticTokens/range", params);
        List<?> data = (List<?>) answer.get("data");
        Map<?, ?> legend = (Map<?, ?>) SemanticTokens.legend();
        List<?> types = (List<?>) legend.get("tokenTypes");
        List<?> modifiers = (List<?>) legend.get("tokenModifiers");
        List<Tok> tokens = new ArrayList<>();
        int line = 0;
        int character = 0;
        for (int i = 0; i < data.size(); i += 5) {
            int dl = ((Number) data.get(i)).intValue();
            int dc = ((Number) data.get(i + 1)).intValue();
            line += dl;
            character = dl == 0 ? character + dc : dc;
            int bits = ((Number) data.get(i + 4)).intValue();
            List<String> mods = new ArrayList<>();
            for (int b = 0; b < modifiers.size(); b++) {
                if ((bits & (1 << b)) != 0) {
                    mods.add((String) modifiers.get(b));
                }
            }
            tokens.add(new Tok(line, character, ((Number) data.get(i + 2)).intValue(),
                    (String) types.get(((Number) data.get(i + 3)).intValue()), mods));
        }
        return tokens;
    }

    /** The token on the name after {@code @} in the first place where {@code marker} occurs. */
    private static Tok at(List<Tok> tokens, String source, String marker) {
        String plain = marker.replace("@", "");
        int offset = source.indexOf(plain);
        assertTrue(offset >= 0, marker);
        offset += marker.indexOf('@');
        LineMap lines = new LineMap(source);
        int line = lines.line(offset);
        int character = lines.character(offset);
        for (Tok t : tokens) {
            if (t.line() == line && t.character() == character) {
                return t;
            }
        }
        return null;
    }

    private static String describe(Tok t) {
        return t == null ? "none" : t.type() + (t.modifiers().isEmpty() ? "" : " " + String.join(" ", t.modifiers()));
    }

    @Test
    void namesByWhatTheyDenote() {
        String source = RenameTest.PROGRAM + EXTRA;
        List<Tok> tokens = tokens(source, null);
        Map<String, String> expected = new java.util.LinkedHashMap<>();
        expected.put("@counter = cluster", "type declaration");
        expected.put("c: @counter :=", "type");
        expected.put("counter$@create()", "method");
        expected.put("is @create, bump", "method");
        expected.put("@rep = record", "type declaration");
        expected.put("own @made", "variable declaration static");
        expected.put("@made := made", "variable static modification");
        expected.put("@limit = 10", "variable declaration readonly");
        expected.put("twice(@limit)", "variable readonly");
        expected.put("@twice = proc", "function declaration");
        expected.put("+ @twice(limit)", "function");
        expected.put("proc (@n: int) returns (int)\n    return (2", "parameter declaration");
        expected.put("proc [@t: type]", "typeParameter declaration");
        expected.put("array[@t]", "typeParameter");
        expected.put("po: @stream", "type defaultLibrary");
        expected.put("stream$@putl", "method defaultLibrary");
        expected.put("@total: int", "variable declaration");
        expected.put("@Total := total", "variable modification");
        expected.put("p.@x", "property");
        expected.put("point${@x: 1", "property");
        expected.put("record[@x, y: int]", "property");
        expected.put("oneof[@circle", "enumMember");
        expected.put("tag @circle", "enumMember");
        expected.put("signals (@bad)", "event");
        expected.put("signal @bad", "event");
        expected.put("biggest[counter](@cs)", "variable");
        StringBuilder wrong = new StringBuilder();
        for (Map.Entry<String, String> e : expected.entrySet()) {
            String actual = describe(at(tokens, source, e.getKey()));
            if (!actual.equals(e.getValue())) {
                wrong.append(e.getKey().replace("\n", "\\n")).append(": ").append(actual).append(" instead of ")
                        .append(e.getValue()).append('\n');
            }
        }
        assertEquals("", wrong.toString());
    }

    @Test
    void reservedWordsCommentsAndUnknownNamesHaveNoToken() {
        String source = RenameTest.PROGRAM + "\nbroken = proc ()\n    x := nowhere\nend broken\n";
        List<Tok> tokens = tokens(source, null);
        assertNull(at(tokens, source, "@% A counter"));
        assertNull(at(tokens, source, "@proc ()"));
        assertNull(at(tokens, source, "x := @nowhere"));
    }

    @Test
    void tokensAreOrderedAndInsideTheirLines() {
        String source = RenameTest.PROGRAM + EXTRA;
        List<Tok> tokens = tokens(source, null);
        LineMap lines = new LineMap(source);
        int lastLine = -1;
        int lastEnd = 0;
        for (Tok t : tokens) {
            assertTrue(t.line() > lastLine || t.character() >= lastEnd, t.toString());
            int start = lines.offset(t.line(), t.character());
            String name = source.substring(start, start + t.length());
            assertTrue(name.matches("[A-Za-z_][A-Za-z0-9_]*"), name);
            lastLine = t.line();
            lastEnd = t.character() + t.length();
        }
    }

    @Test
    void aRangeGivesTheTokensInIt() {
        String source = RenameTest.PROGRAM;
        LineMap lines = new LineMap(source);
        int line = lines.line(source.indexOf("twice = proc"));
        List<Tok> tokens = tokens(source, Json.object("start", Json.object("line", line, "character", 0),
                "end", Json.object("line", line + 1, "character", 0)));
        // int is a reserved word; the grammar colors it.
        assertEquals(List.of("twice", "n"), tokens.stream()
                .map(t -> source.substring(lines.offset(t.line(), t.character()),
                        lines.offset(t.line(), t.character()) + t.length()))
                .toList());
        assertTrue(text != null);
    }
}
