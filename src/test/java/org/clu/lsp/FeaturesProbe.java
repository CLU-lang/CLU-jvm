package org.clu.lsp;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;

/** Asks the features of the server about a text at many positions; none may fail. */
final class FeaturesProbe {

    /** Positions per text. */
    private static final int POSITIONS = 25;
    /**
     * Every n-th position is also asked for completion, signature help and renaming, which
     * analyze the text again.
     */
    private static final int EDITING_STEP = 4;

    private FeaturesProbe() {
    }

    static void probe(Workspace w, String uri, String text, String name) {
        Features f = new Features(w);
        LineMap lines = w.documents().get(uri).lines();
        Map<String, Object> doc = Json.object("uri", uri);
        check(f.request("textDocument/documentSymbol", Json.object("textDocument", doc)), lines, name);
        Object tokens = f.request("textDocument/semanticTokens/full", Json.object("textDocument", doc));
        List<?> data = (List<?>) ((Map<?, ?>) tokens).get("data");
        assertTrue(data.size() % 5 == 0, name + ": semantic tokens");
        for (Object n : data) {
            assertTrue(((Number) n).intValue() >= 0, name + ": semantic tokens " + data);
        }
        int step = Math.max(1, text.length() / POSITIONS);
        int position = 0;
        for (int offset = 0; offset <= text.length(); offset += step, position++) {
            Map<String, Object> params = Json.object("textDocument", doc, "position", lines.position(offset),
                    "context", Json.object("includeDeclaration", true));
            for (String method : List.of("textDocument/hover", "textDocument/definition", "textDocument/references",
                    "textDocument/documentHighlight")) {
                Object answer = f.request(method, params);
                if (!method.equals("textDocument/definition")) {
                    check(answer, lines, name);
                }
            }
            if (position % EDITING_STEP == 1) {
                Object items = f.request("textDocument/completion", params);
                assertTrue(items instanceof List<?>, name + ": " + items);
                for (Object item : (List<?>) items) {
                    assertTrue(item instanceof Map<?, ?> m && m.get("label") instanceof String l && !l.isEmpty()
                            && !l.contains(Completion.MARKER), name + ": " + item);
                }
                Object help = f.request("textDocument/signatureHelp", params);
                assertTrue(help == null || help instanceof Map<?, ?> m && m.get("signatures") instanceof List<?>,
                        name + ": " + help);
                for (String method : List.of("textDocument/prepareRename", "textDocument/rename")) {
                    Map<String, Object> rename = Json.object("textDocument", doc, "position", lines.position(offset),
                            "newName", "zq_probe");
                    try {
                        Object answer = f.request(method, rename);
                        assertTrue(answer instanceof Map<?, ?>, name + ": " + method + ": " + answer);
                    } catch (Server.ResponseError e) {
                        assertTrue(e.getMessage() != null && !e.getMessage().isEmpty(), name + ": " + method);
                    }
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
