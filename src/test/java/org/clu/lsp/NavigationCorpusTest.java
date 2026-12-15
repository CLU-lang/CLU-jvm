package org.clu.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

import org.clu.ast.Definition;
import org.clu.ast.Name;
import org.clu.ast.Node;
import org.clu.ast.NodeFinder;
import org.clu.ast.Walker;
import org.clu.sema.Analysis;
import org.clu.sema.Library;
import org.junit.jupiter.api.Test;

/**
 * Navigation over every golden source: the outline lists every definition, hover answers at
 * every name that has a symbol, and go to definition of such a name lands on a name with the same
 * spelling. The test also counts the names that have no symbol, by where they stand: signal
 * names, tags, field names, the operations of selector types and of {@code has} clauses, and
 * directives have none by design.
 */
class NavigationCorpusTest {

    @Test
    void everyNameLeadsToItsDeclaration() {
        List<String> failures = new ArrayList<>();
        Map<String, Integer> withoutSymbol = new TreeMap<>();
        int names = 0;
        for (LspTesting.Source s : LspTesting.goldenSources()) {
            String text = LspTesting.read(s.file());
            Workspace w = LspTesting.open(s, text);
            String uri = Uris.uri(s.file());
            Workspace.Result r = w.result(uri);
            Analysis a = r.main();
            Features f = new Features(w);
            LineMap lines = w.documents().get(uri).lines();
            Map<String, Object> doc = Json.object("uri", uri);

            long definitions = a.parse().unit().definitions().stream().filter(d -> !(d instanceof Definition.Directive)).count();
            List<?> outline = (List<?>) f.request("textDocument/documentSymbol", Json.object("textDocument", doc));
            if (outline.size() != definitions) {
                failures.add(s.name() + ": outline has " + outline.size() + " entries for " + definitions + " definitions");
            }
            List<Name> all = new ArrayList<>();
            Walker.walk(a.parse().unit(), n -> {
                if (n instanceof Name name && name.span().length() > 0) {
                    all.add(name);
                }
            });
            for (Name name : all) {
                names++;
                if (a.symbol(name) == null) {
                    List<Node> path = NodeFinder.path(a.parse().unit(), name.span().start());
                    Node parent = path.size() > 1 ? path.get(path.size() - 2) : null;
                    String where = parent == null ? "-" : parent.getClass().getName().replaceFirst(".*\\.", "")
                            .replace('$', '.');
                    withoutSymbol.merge(where, 1, Integer::sum);
                    continue;
                }
                Map<String, Object> params = Json.object("textDocument", doc, "position",
                        lines.position(name.span().start()));
                if (f.request("textDocument/hover", params) == null) {
                    failures.add(s.name() + ": no hover for " + name + " at " + lines.position(name.span().start()));
                }
                Object d = f.request("textDocument/definition", params);
                if (!(d instanceof Map<?, ?> loc)) {
                    failures.add(s.name() + ": no definition for " + name + " at " + lines.position(name.span().start()));
                    continue;
                }
                String target = textAt(w, uri, loc);
                // The built-in types that are reserved words are specified by clusters with a trailing _.
                String spelled = target.toLowerCase(Locale.ROOT);
                if (!spelled.equals(name.text()) && !spelled.equals(name.text() + "_")) {
                    failures.add(s.name() + ": definition of " + name + " lands on '" + target + "'");
                }
            }
        }
        System.out.println("navigation: " + names + " names; without a symbol, by parent node: " + withoutSymbol);
        assertEquals(List.of(), failures.subList(0, Math.min(40, failures.size())), failures.size() + " failures");
    }

    /** The text at a location. */
    private static String textAt(Workspace w, String uri, Map<?, ?> loc) {
        String target = (String) loc.get("uri");
        String text;
        if (target.equals(uri)) {
            text = w.documents().get(uri).text();
        } else if (target.startsWith("clu-library:/")) {
            text = Library.resourceText(target.substring("clu-library:/".length()));
        } else {
            Path p = Uris.path(target);
            text = LspTesting.read(p);
        }
        LineMap m = new LineMap(text);
        Map<?, ?> range = (Map<?, ?>) loc.get("range");
        return text.substring(m.offset((Map<?, ?>) range.get("start")), m.offset((Map<?, ?>) range.get("end")));
    }
}
