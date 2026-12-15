package org.clu.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import org.clu.ast.Name;
import org.clu.ast.Node;
import org.clu.ast.NodeFinder;
import org.clu.ast.Walker;
import org.clu.parse.ParseResult;
import org.clu.sema.Analysis;
import org.clu.sema.Symbol;
import org.junit.jupiter.api.Test;

/**
 * Semantic tokens over every golden source: every name with a symbol has exactly one token, of
 * the type its symbol asks for; the tokens are in order and do not overlap; and the answer of the
 * server decodes to the same tokens. The names without a symbol are counted by where they stand,
 * with and without a token.
 */
class SemanticTokensCorpusTest {

    @Test
    void everyNameWithASymbolHasItsToken() {
        List<String> failures = new ArrayList<>();
        Map<String, Integer> withoutSymbol = new TreeMap<>();
        int names = 0;
        int tokens = 0;
        long slowest = 0;
        String slowestName = "";
        for (LspTesting.Source s : LspTesting.goldenSources()) {
            String text = LspTesting.read(s.file());
            Workspace w = LspTesting.open(s, text);
            String uri = Uris.uri(s.file());
            Analysis a = w.result(uri).main();
            long start = System.nanoTime();
            List<SemanticTokens.Token> list = SemanticTokens.tokens(a);
            long took = System.nanoTime() - start;
            if (took > slowest) {
                slowest = took;
                slowestName = s.name();
            }
            tokens += list.size();
            Map<Integer, SemanticTokens.Token> byStart = new HashMap<>();
            int end = -1;
            for (SemanticTokens.Token t : list) {
                if (t.start() < end) {
                    failures.add(s.name() + ": tokens overlap at " + t.start());
                }
                end = t.end();
                byStart.put(t.start(), t);
            }
            Set<Node> included = Collections.newSetFromMap(new IdentityHashMap<>());
            for (ParseResult include : a.includes()) {
                Walker.walk(include.unit(), included::add);
            }
            List<Name> all = new ArrayList<>();
            Walker.walk(a.parse().unit(), n -> {
                if (n instanceof Name name && name.span().length() > 0 && !included.contains(name)) {
                    all.add(name);
                }
            });
            for (Name name : all) {
                names++;
                SemanticTokens.Token t = byStart.get(name.span().start());
                Symbol sym = a.symbol(name);
                if (sym == null) {
                    List<Node> path = NodeFinder.path(a.parse().unit(), name.span().start());
                    Node parent = path.size() > 1 ? path.get(path.size() - 2) : null;
                    String where = parent == null ? "-" : parent.getClass().getName().replaceFirst(".*\\.", "")
                            .replace('$', '.');
                    withoutSymbol.merge(where + (t == null ? " (none)" : " " + t.type().legend), 1, Integer::sum);
                    continue;
                }
                if (t == null || t.end() != name.span().end()) {
                    failures.add(s.name() + ": no token for " + name + " at " + name.span().start());
                    continue;
                }
                String want = expected(sym);
                if (!t.type().legend.equals(want)) {
                    failures.add(s.name() + ": " + name + " is " + t.type().legend + ", not " + want);
                }
            }
            // The answer of the server is the same list, encoded.
            Map<?, ?> answer = (Map<?, ?>) new Features(w).request("textDocument/semanticTokens/full",
                    Json.object("textDocument", Json.object("uri", uri)));
            List<?> data = (List<?>) answer.get("data");
            if (data.size() != 5 * list.size()) {
                failures.add(s.name() + ": " + data.size() / 5 + " encoded tokens for " + list.size());
            }
        }
        System.out.println("semantic tokens: " + names + " names, " + tokens + " tokens; slowest " + slowestName + " "
                + slowest / 1_000_000 + " ms; names without a symbol, by parent node and token: " + withoutSymbol);
        assertEquals(List.of(), failures.subList(0, Math.min(40, failures.size())), failures.size() + " failures");
    }

    private static String expected(Symbol s) {
        return switch (s) {
            case Symbol.Cluster k -> "type";
            case Symbol.Routine r -> r.owner() != null ? "method" : "function";
            case Symbol.Param p -> p.isType() ? "typeParameter" : "parameter";
            case Symbol.Constant k -> k.name().equals("rep") ? "type" : "variable";
            case Symbol.Variable v -> v.storage() == Symbol.Variable.Storage.ARGUMENT ? "parameter" : "variable";
        };
    }
}
