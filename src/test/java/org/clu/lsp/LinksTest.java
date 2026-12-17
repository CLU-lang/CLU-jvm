package org.clu.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Document links on the file names of includes. */
class LinksTest {

    @TempDir
    Path dir;

    /** The links of a document as {@code text -> file name}. */
    private List<String> links(String text) throws IOException {
        Path main = dir.resolve("main.clu");
        Files.writeString(main, text, StandardCharsets.ISO_8859_1);
        Workspace w = new Workspace();
        w.configure(List.of(new Workspace.Folder(dir, 32, List.of())), 32);
        String uri = Uris.uri(main);
        w.documents().put(new Documents.Document(uri, 1, text));
        LineMap lines = new LineMap(text);
        List<String> result = new ArrayList<>();
        for (Object o : (List<?>) new Features(w).request("textDocument/documentLink",
                Json.object("textDocument", Json.object("uri", uri)))) {
            Map<?, ?> m = (Map<?, ?>) Json.parse(Json.write(o));
            Map<?, ?> r = (Map<?, ?>) m.get("range");
            String linked = text.substring(lines.offset((Map<?, ?>) r.get("start")),
                    lines.offset((Map<?, ?>) r.get("end")));
            result.add(linked + " -> " + Uris.path((String) m.get("target")).getFileName());
        }
        return result;
    }

    @Test
    void includesLinkToTheirFiles() throws IOException {
        Files.writeString(dir.resolve("defs.equ"), "n = 3\n");
        Files.writeString(dir.resolve("more.equ"), "m = 4\n");
        Path sub = Files.createDirectories(dir.resolve("sub"));
        Files.writeString(sub.resolve("far.equ"), "k = 5\n");
        String absolute = sub.resolve("far.equ").toString().replace('\\', '/');
        String text = "# include \"defs\"\n# include \"more.equ\"\n# include \"missing\"\n# include \"" + absolute
                + "\"\n# extend\nstart_up = proc ()\nend start_up\n";
        assertEquals(List.of("\"defs\" -> defs.equ", "\"more.equ\" -> more.equ", "\"" + absolute + "\" -> far.equ"),
                links(text));
    }

    @Test
    void noIncludesNoLinks() throws IOException {
        assertEquals(List.of(), links("start_up = proc ()\nend start_up\n"));
    }
}
