package org.clu.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.clu.LanguageOptions;
import org.clu.diag.Diagnostics;
import org.clu.lex.Lexer;
import org.clu.lex.Token;
import org.clu.source.SourceText;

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
        Object edits = f.request("textDocument/formatting",
                Json.object("textDocument", doc, "options", Json.object("tabSize", 4, "insertSpaces", true)));
        assertTrue(edits instanceof List<?>, name + ": formatting " + edits);
        check(edits, lines, name);
        if (!((List<?>) edits).isEmpty()) {
            assertEquals(tokens(text), tokens(apply(text, lines, (List<?>) edits)), name + ": formatting");
        }
        Object folds = f.request("textDocument/foldingRange", Json.object("textDocument", doc));
        int previous = -1;
        for (Object o : (List<?>) folds) {
            Map<?, ?> m = (Map<?, ?>) o;
            int start = ((Number) m.get("startLine")).intValue();
            int end = ((Number) m.get("endLine")).intValue();
            assertTrue(previous < start && start < end && end < lines.lineCount(), name + ": folding " + m);
            previous = start;
        }
        check(f.request("textDocument/documentLink", Json.object("textDocument", doc)), lines, name);
        int step = Math.max(1, text.length() / POSITIONS);
        int position = 0;
        for (int offset = 0; offset <= text.length(); offset += step, position++) {
            Map<String, Object> params = Json.object("textDocument", doc, "position", lines.position(offset),
                    "context", Json.object("includeDeclaration", true));
            for (String method : List.of("textDocument/hover", "textDocument/definition", "textDocument/references",
                    "textDocument/documentHighlight", "textDocument/typeDefinition",
                    "textDocument/linkedEditingRange")) {
                Object answer = f.request(method, params);
                if (method.equals("textDocument/linkedEditingRange")) {
                    assertTrue(answer == null || answer instanceof Map<?, ?> m && m.get("ranges") instanceof List<?> r
                            && r.size() >= 2, name + ": linked editing " + answer);
                    if (answer instanceof Map<?, ?> m) {
                        for (Object r : (List<?>) m.get("ranges")) {
                            check(Json.object("range", r), lines, name);
                        }
                    }
                } else if (method.equals("textDocument/typeDefinition")) {
                    assertTrue(answer == null || answer instanceof List<?> l && !l.isEmpty(),
                            name + ": type definition " + answer);
                } else if (!method.equals("textDocument/definition")) {
                    check(answer, lines, name);
                }
            }
            Object selection = f.request("textDocument/selectionRange",
                    Json.object("textDocument", doc, "positions", List.of(lines.position(offset))));
            assertTrue(selection instanceof List<?> l && l.size() == 1, name + ": selection " + selection);
            check(selection, lines, name);
            Object prepared = f.request("textDocument/prepareCallHierarchy", params);
            assertTrue(prepared == null || prepared instanceof List<?> l && l.size() == 1, name + ": " + prepared);
            if (prepared != null) {
                Map<?, ?> item = (Map<?, ?>) Json.parse(Json.write(((List<?>) prepared).get(0)));
                for (String method : List.of("callHierarchy/incomingCalls", "callHierarchy/outgoingCalls")) {
                    Object calls = f.request(method, Json.object("item", item));
                    assertTrue(calls instanceof List<?>, name + ": " + method + ": " + calls);
                    for (Object call : (List<?>) calls) {
                        assertTrue(call instanceof Map<?, ?> m && m.get("fromRanges") instanceof List<?> r
                                && !r.isEmpty(), name + ": " + method + ": " + call);
                    }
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

    /** Applies text edits, in order and not overlapping, to a text. */
    private static String apply(String text, LineMap lines, List<?> edits) {
        StringBuilder sb = new StringBuilder(text);
        for (int i = edits.size() - 1; i >= 0; i--) {
            Map<?, ?> range = (Map<?, ?>) ((Map<?, ?>) edits.get(i)).get("range");
            sb.replace(lines.offset((Map<?, ?>) range.get("start")), lines.offset((Map<?, ?>) range.get("end")),
                    (String) ((Map<?, ?>) edits.get(i)).get("newText"));
        }
        return sb.toString();
    }

    /** The tokens of a text as kind and text; comments without trailing white space. */
    private static List<String> tokens(String text) {
        List<String> list = new ArrayList<>();
        for (Token t : Lexer.lex(new SourceText("t", text), new LanguageOptions(64), new Diagnostics())) {
            list.add(t.kind() + " " + text.substring(t.start(), t.end()).stripTrailing());
        }
        return list;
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
            if (m.get("parent") instanceof Map<?, ?> parent) {
                check(parent, lines, name);
            }
        }
    }
}
