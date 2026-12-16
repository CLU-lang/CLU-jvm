package org.clu.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Formatting through the protocol: the whole document, a range, library documents and errors. */
class FormattingTest {

    private static final String MESSY = """
            start_up = proc ()
              po: stream := stream$primary_output()
                    if true then
                stream$putl(po, "yes")
                        end
                end start_up
            """;

    @TempDir
    Path dir;

    private Map<String, Object> options() {
        return Json.object("intBits", 32, "folders",
                List.of(Json.object("uri", Uris.uri(dir), "intBits", 32, "libraries", List.of())));
    }

    private static Map<String, Object> params(String uri) {
        return Json.object("textDocument", Json.object("uri", uri),
                "options", Json.object("tabSize", 4, "insertSpaces", true));
    }

    /** Applies text edits, given as protocol objects, to a text. */
    private static String apply(String text, List<?> edits) {
        LineMap lines = new LineMap(text);
        StringBuilder sb = new StringBuilder(text);
        for (int i = edits.size() - 1; i >= 0; i--) {
            Map<?, ?> e = (Map<?, ?>) edits.get(i);
            Map<?, ?> range = (Map<?, ?>) e.get("range");
            sb.replace(lines.offset((Map<?, ?>) range.get("start")), lines.offset((Map<?, ?>) range.get("end")),
                    (String) e.get("newText"));
        }
        return sb.toString();
    }

    @Test
    void theServerOffersFormatting() throws Exception {
        try (LspSession s = new LspSession()) {
            Map<?, ?> capabilities = (Map<?, ?>) s.initialize(options()).get("capabilities");
            assertEquals(true, capabilities.get("documentFormattingProvider"));
            assertEquals(true, capabilities.get("documentRangeFormattingProvider"));
        }
    }

    @Test
    void aDocumentIsFormattedInTheProjectLayout() throws Exception {
        try (LspSession s = new LspSession()) {
            s.initialize(options());
            String uri = Uris.uri(dir.resolve("main.clu"));
            s.open(uri, MESSY);
            List<?> edits = (List<?>) s.request("textDocument/formatting", params(uri));
            assertEquals("""
                    start_up = proc ()
                        po: stream := stream$primary_output()
                        if true then
                            stream$putl(po, "yes")
                        end
                    end start_up
                    """, apply(MESSY, edits));
            assertEquals(5, edits.size());
        }
    }

    @Test
    void rangeFormattingChangesOnlyTheLinesInTheRange() throws Exception {
        try (LspSession s = new LspSession()) {
            s.initialize(options());
            String uri = Uris.uri(dir.resolve("main.clu"));
            s.open(uri, MESSY);
            Map<String, Object> p = params(uri);
            // Lines 2 and 3; the range ends at the start of line 4, which is not included.
            p.put("range", Json.object("start", Json.object("line", 2, "character", 5),
                    "end", Json.object("line", 4, "character", 0)));
            List<?> edits = (List<?>) s.request("textDocument/rangeFormatting", p);
            assertEquals("""
                    start_up = proc ()
                      po: stream := stream$primary_output()
                        if true then
                            stream$putl(po, "yes")
                                end
                        end start_up
                    """, apply(MESSY, edits));
        }
    }

    @Test
    void aDocumentWithSyntaxErrorsIsLeftAloneWithAWarning() throws Exception {
        try (LspSession s = new LspSession()) {
            s.initialize(options());
            String uri = Uris.uri(dir.resolve("main.clu"));
            s.open(uri, MESSY.replace("end start_up", ""));
            assertEquals(List.of(), s.request("textDocument/formatting", params(uri)));
            Map<?, ?> m = s.await(x -> "window/showMessage".equals(x.get("method")));
            Map<?, ?> params = (Map<?, ?>) m.get("params");
            assertEquals(2L, ((Number) params.get("type")).longValue());
            assertTrue(((String) params.get("message")).contains("syntax errors"), params.toString());
        }
    }

    @Test
    void libraryDocumentsAreNotFormatted() throws Exception {
        try (LspSession s = new LspSession()) {
            s.initialize(options());
            assertEquals(List.of(), s.request("textDocument/formatting", params("clu-library:/builtin.spc")));
        }
    }
}
