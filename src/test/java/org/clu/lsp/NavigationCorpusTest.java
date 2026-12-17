package org.clu.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
import org.clu.ast.Stmt;
import org.clu.ast.TypeSpec;
import org.clu.ast.Walker;
import org.clu.sema.Analysis;
import org.clu.sema.Library;
import org.clu.sema.Symbol;
import org.clu.sema.Type;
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

    /**
     * Type definition at every declared variable of every golden source whose type is a
     * cluster, a selector type, a type parameter or {@code cvt}: the answer leads to names, and
     * for a cluster type without parameters to the cluster.
     */
    @Test
    void everyDeclaredVariableHasATypeDefinition() {
        List<String> failures = new ArrayList<>();
        int variables = 0;
        int locations = 0;
        for (LspTesting.Source s : LspTesting.goldenSources()) {
            String text = LspTesting.read(s.file());
            Workspace w = LspTesting.open(s, text);
            String uri = Uris.uri(s.file());
            Analysis a = w.result(uri).main();
            Features f = new Features(w);
            LineMap lines = w.documents().get(uri).lines();
            List<Name> declared = new ArrayList<>();
            Walker.walk(a.parse().unit(), n -> {
                if (n instanceof Stmt.Decl d) {
                    declared.addAll(d.names());
                }
            });
            for (Name name : declared) {
                if (!(a.symbol(name) instanceof Symbol.Variable v)) {
                    continue;
                }
                Type type = v.type();
                if (!(type instanceof Type.ClusterType || type instanceof Type.SelectorType
                        || type instanceof Type.ParamType || type == Type.CVT)) {
                    continue;
                }
                variables++;
                Object answer = f.request("textDocument/typeDefinition", Json.object("textDocument",
                        Json.object("uri", uri), "position", lines.position(name.span().start())));
                if (!(answer instanceof List<?> list) || list.isEmpty()) {
                    failures.add(s.name() + ": no type definition for " + name + ": " + type);
                    continue;
                }
                for (Object o : list) {
                    locations++;
                    String target = textAt(w, uri, (Map<?, ?>) o);
                    if (!target.matches("[A-Za-z][A-Za-z0-9_]*")) {
                        failures.add(s.name() + ": type definition of " + name + " lands on '" + target + "'");
                    }
                }
                if (type instanceof Type.ClusterType ct && ct.args().isEmpty()) {
                    String first = textAt(w, uri, (Map<?, ?>) list.get(0)).toLowerCase(Locale.ROOT);
                    if (!first.equals(ct.cluster().name())) {
                        failures.add(s.name() + ": type definition of " + name + " lands on '" + first + "', not "
                                + ct.cluster().name());
                    }
                }
            }
        }
        System.out.println("type definition: " + variables + " variables, " + locations + " locations");
        assertTrue(variables > 1000, "too few variables: " + variables);
        assertEquals(List.of(), failures.subList(0, Math.min(40, failures.size())), failures.size() + " failures");
    }

    /**
     * Find references at every field, tag and exception name of every golden source: the answer
     * contains the name itself; a field or tag finds a field name in a type; a when arm name
     * other than failure finds more than itself. The test also measures the requests.
     */
    @Test
    void everyFieldTagAndExceptionFindsItsKin() {
        List<String> failures = new ArrayList<>();
        List<String> misses = new ArrayList<>();
        int fields = 0;
        int handlers = 0;
        int others = 0;
        List<Long> nanos = new ArrayList<>();
        for (LspTesting.Source s : LspTesting.goldenSources()) {
            String text = LspTesting.read(s.file());
            Workspace w = LspTesting.open(s, text);
            String uri = Uris.uri(s.file());
            Analysis a = w.result(uri).main();
            Features f = new Features(w);
            LineMap lines = w.documents().get(uri).lines();
            Map<String, Object> doc = Json.object("uri", uri);
            for (Labels.Occurrence o : Labels.occurrences(a)) {
                if (o.text() != a.parse().source()) {
                    continue;
                }
                Map<String, Object> position = lines.position(o.span().start());
                long t0 = System.nanoTime();
                List<?> all = (List<?>) f.request("textDocument/references", Json.object("textDocument", doc,
                        "position", position, "context", Json.object("includeDeclaration", true)));
                nanos.add(System.nanoTime() - t0);
                Map<String, Object> own = Json.object("uri", uri, "range",
                        lines.range(o.span().start(), o.span().end()));
                String where = s.name() + ":" + position.get("line") + ":" + position.get("character") + " "
                        + text.substring(o.span().start(), o.span().end());
                if (!all.contains(own)) {
                    failures.add(where + ": the answer lacks the name itself: " + all);
                    continue;
                }
                List<Node> path = NodeFinder.path(a.parse().unit(), o.span().start());
                Node parent = path.size() > 1 ? path.get(path.size() - 2) : null;
                if (parent instanceof Stmt.Handler) {
                    if (text.startsWith("failure", o.span().start())) {
                        continue;
                    }
                    handlers++;
                    if (all.size() < 2) {
                        misses.add(where + ": a when arm with nothing else");
                    }
                } else if (parent instanceof Stmt.Signal || parent instanceof Stmt.Exit || parent instanceof Stmt.Resignal
                        || parent instanceof TypeSpec.ExceptionSpec) {
                    others++;
                } else {
                    fields++;
                    List<?> uses = (List<?>) f.request("textDocument/references", Json.object("textDocument", doc,
                            "position", position, "context", Json.object("includeDeclaration", false)));
                    if (uses.size() == all.size()) {
                        misses.add(where + ": a field or tag without a field name in a type");
                    }
                }
            }
        }
        nanos.sort(null);
        System.out.println("labels: " + fields + " fields and tags, " + handlers + " when arm names, " + others
                + " other exception names; " + misses.size() + " misses; references take " + nanos.get(nanos.size() / 2)
                / 1000 + " us (median), " + nanos.get(nanos.size() * 99 / 100) / 1000 + " us (99 %), "
                + nanos.get(nanos.size() - 1) / 1000 + " us (max)");
        misses.stream().limit(40).forEach(m -> System.out.println("  miss: " + m));
        assertEquals(List.of(), failures.subList(0, Math.min(40, failures.size())), failures.size() + " failures");
        assertTrue(misses.size() * 100 <= fields + handlers, misses.size() + " misses");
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
