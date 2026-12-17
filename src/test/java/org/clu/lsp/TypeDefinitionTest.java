package org.clu.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Go to type definition. In the texts, {@code @} marks the cursor and <code>{|</code> ...
 * <code>|}</code> the names the answer must lead to, in order.
 */
class TypeDefinitionTest {

    @TempDir
    Path dir;

    private static final String POINT = """
            point = cluster is create, x
                rep = record[x, y: int]
                create = proc (x, y: int) returns (cvt)
                    return(rep${x: x, y: y})
                    end create
                x = proc (p: cvt) returns (int)
                    return(p.x)
                    end x
                end point
            """;

    /**
     * The answer at the cursor: each location as the text of its range in the main file, or as
     * {@code library:name} for a location in the bundled library; {@code null} for no answer.
     */
    private List<String> at(String marked, List<String> expected) throws IOException {
        int cursor = marked.indexOf('@');
        String text = marked.substring(0, cursor) + marked.substring(cursor + 1);
        Path main = dir.resolve("main.clu");
        Files.writeString(main, text, StandardCharsets.ISO_8859_1);
        Workspace w = new Workspace();
        w.configure(List.of(new Workspace.Folder(dir, 32, List.of())), 32);
        String uri = Uris.uri(main);
        w.documents().put(new Documents.Document(uri, 1, text));
        LineMap lines = new LineMap(text);
        Object answer = new Features(w).request("textDocument/typeDefinition",
                Json.object("textDocument", Json.object("uri", uri), "position", lines.position(cursor)));
        if (answer == null) {
            assertNull(expected);
            return null;
        }
        List<String> result = new ArrayList<>();
        for (Object o : (List<?>) Json.parse(Json.write(answer))) {
            Map<?, ?> m = (Map<?, ?>) o;
            Map<?, ?> r = (Map<?, ?>) m.get("range");
            String u = (String) m.get("uri");
            if (u.equals(uri)) {
                result.add(text.substring(lines.offset((Map<?, ?>) r.get("start")),
                        lines.offset((Map<?, ?>) r.get("end"))) + "@" + ((Map<?, ?>) r.get("start")).get("line"));
            } else {
                result.add("library:" + u.substring(u.lastIndexOf('/') + 1));
            }
        }
        assertEquals(expected, result);
        return result;
    }

    private static String program(String body) {
        return POINT + "start_up = proc ()\n" + body + "    end start_up\n";
    }

    @Test
    void aVariableLeadsToItsCluster() throws IOException {
        at(program("    @p: point := point$create(1, 2)\n"), List.of("point@0"));
        at(program("    p: point := point$create(1, 2)\n    q: point := @p\n"), List.of("point@0"));
    }

    @Test
    void theProgramsOwnTypesInsideABuiltInType() throws IOException {
        at(program("    @a: array[point] := array[point]$new()\n"), List.of("point@0"));
        at(program("    @a: array[int] := array[int]$new()\n"), List.of("library:builtin.spc"));
        at(program("    @t: table[string, point] := table[string, point]$create(17, hash, string$equal)\n"),
                List.of("library:table.clu", "point@0"));
    }

    @Test
    void repAndCvtLeadToTheRepEquate() throws IOException {
        at(POINT.replace("x = proc (p: cvt)", "x = proc (@p: cvt)"), List.of("rep@1"));
        at(POINT.replace("return(p.x)", "r: rep := p\n        return(@r.x)"), List.of("rep@1"));
    }

    @Test
    void aTypeParameterAndAnEquateThatNamesAType() throws IOException {
        at("""
                first = proc [t: type] (a: array[t]) returns (t)
                    @x: t := a[1]
                    return(x)
                    end first
                """, List.of("t@0"));
        at(program("    pts = array[point]\n    @a: pts := pts$new()\n"), List.of("point@0"));
        at(program("    pts = array[point]\n    a: @pts := pts$new()\n"), List.of("point@0"));
    }

    @Test
    void theResultOfACall() throws IOException {
        at(program("    n: int := point$cre@ate(1, 2).x\n"), null);
        at(program("    n: int := point$create(1, 2)@ .x\n"), List.of("point@0"));
    }
}
