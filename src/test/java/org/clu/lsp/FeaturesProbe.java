package org.clu.lsp;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;

/** Asks the features of the server about a text at many positions; none may fail. */
final class FeaturesProbe {

    /** Positions per text. */
    private static final int POSITIONS = 25;

    private FeaturesProbe() {
    }

    static void probe(Workspace w, String uri, String text, String name) {
        Features f = new Features(w);
        LineMap lines = w.documents().get(uri).lines();
        Map<String, Object> doc = Json.object("uri", uri);
        check(f.request("textDocument/documentSymbol", Json.object("textDocument", doc)), lines, name);
        int step = Math.max(1, text.length() / POSITIONS);
        for (int offset = 0; offset <= text.length(); offset += step) {
            Map<String, Object> params = Json.object("textDocument", doc, "position", lines.position(offset),
                    "context", Json.object("includeDeclaration", true));
            for (String method : List.of("textDocument/hover", "textDocument/definition", "textDocument/references",
                    "textDocument/documentHighlight")) {
                Object answer = f.request(method, params);
                if (!method.equals("textDocument/definition")) {
                    check(answer, lines, name);
                }
            }
        }
    }

    /** Checks the ranges of an answer about the document itself: inside the text and in order. */
    @SuppressWarnings("unchecked")
    private static void check(Object answer, LineMap lines, String name) {
        if (answer instanceof List<?> list) {
            list.forEach(x -> check(x, lines, name));
        } else if (answer instanceof Map<?, ?> m) {
            if (m.get("uri") != null) {
                return; // a location, possibly in another file
            }
            for (String key : List.of("range", "selectionRange")) {
                if (m.get(key) instanceof Map<?, ?> range) {
                    Map<String, Object> start = (Map<String, Object>) range.get("start");
                    Map<String, Object> end = (Map<String, Object>) range.get("end");
                    assertTrue(lines.offset(start) <= lines.offset(end), name + ": " + m);
                    assertTrue(((Number) end.get("line")).intValue() < lines.lineCount(), name + ": " + m);
                }
            }
            if (m.get("children") instanceof List<?> children) {
                check(children, lines, name);
            }
        }
    }
}
