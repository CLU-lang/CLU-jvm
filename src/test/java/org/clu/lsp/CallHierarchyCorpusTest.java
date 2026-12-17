package org.clu.lsp;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

import org.clu.ast.Definition;
import org.clu.ast.Name;
import org.clu.sema.Analysis;
import org.junit.jupiter.api.Test;

/**
 * The call hierarchy over every golden source. For every routine of the main unit:
 * <ul>
 * <li>prepare at its name gives it;</li>
 * <li>the ranges of its incoming calls are its references, without the declaration, the name after
 * {@code end} and the name in the operation list of its cluster;</li>
 * <li>each of its outgoing calls is an incoming call of the callee from it, with the same
 * ranges.</li>
 * </ul>
 * The test also prints the time the requests take.
 */
class CallHierarchyCorpusTest {

    @Test
    void incomingCallsAreTheReferencesAndOutgoingCallsTheirMirror() {
        List<String> failures = new ArrayList<>();
        List<Long> times = new ArrayList<>();
        int routines = 0;
        int outgoing = 0;
        for (LspTesting.Source s : LspTesting.goldenSources()) {
            String text = LspTesting.read(s.file());
            Workspace w = LspTesting.open(s, text);
            String uri = Uris.uri(s.file());
            Analysis a = w.result(uri).main();
            Features f = new Features(w);
            LineMap lines = w.documents().get(uri).lines();
            Map<String, Object> doc = Json.object("uri", uri);
            Map<String, List<?>> incomingCache = new HashMap<>();

            for (Definition d : a.parse().unit().definitions()) {
                List<Definition.Routine> rs = new ArrayList<>();
                List<Name> operations = List.of();
                if (d instanceof Definition.Routine r) {
                    rs.add(r);
                } else if (d instanceof Definition.Cluster k) {
                    rs.addAll(k.routines());
                    operations = k.operations();
                }
                for (Definition.Routine r : rs) {
                    routines++;
                    Map<String, Object> params = Json.object("textDocument", doc, "position",
                            lines.position(r.name().span().start()));
                    Object prepared = f.request("textDocument/prepareCallHierarchy", params);
                    if (!(Json.parse(Json.write(prepared)) instanceof List<?> items) || items.size() != 1
                            || !(items.get(0) instanceof Map<?, ?> item)
                            || !((String) item.get("name")).endsWith(r.name().text())) {
                        failures.add(s.name() + ": prepare at " + r.name().text() + " gives " + Json.write(prepared));
                        continue;
                    }

                    // Incoming calls against the references.
                    TreeSet<String> references = new TreeSet<>();
                    for (Object o : (List<?>) f.request("textDocument/references",
                            Json.object("textDocument", doc, "position", lines.position(r.name().span().start()),
                                    "context", Json.object("includeDeclaration", false)))) {
                        Map<?, ?> loc = (Map<?, ?>) o;
                        references.add(loc.get("uri") + " " + Json.write(loc.get("range")));
                    }
                    if (r.endName() != null) {
                        references.remove(place(uri, lines, r.endName()));
                    }
                    for (Name n : operations) {
                        references.remove(place(uri, lines, n));
                    }
                    long t0 = System.nanoTime();
                    List<?> incoming = calls(f, "callHierarchy/incomingCalls", item);
                    times.add(System.nanoTime() - t0);
                    TreeSet<String> called = new TreeSet<>();
                    for (Object o : incoming) {
                        Map<?, ?> call = (Map<?, ?>) o;
                        String from = (String) ((Map<?, ?>) call.get("from")).get("uri");
                        for (Object range : (List<?>) call.get("fromRanges")) {
                            called.add(from + " " + Json.write(range));
                        }
                    }
                    if (!references.equals(called)) {
                        TreeSet<String> missing = new TreeSet<>(references);
                        missing.removeAll(called);
                        TreeSet<String> extra = new TreeSet<>(called);
                        extra.removeAll(references);
                        failures.add(s.name() + ": " + r.name().text() + ": incoming calls miss " + missing
                                + " and have more " + extra);
                    }

                    // Outgoing calls mirrored by incoming calls.
                    t0 = System.nanoTime();
                    List<?> out = calls(f, "callHierarchy/outgoingCalls", item);
                    times.add(System.nanoTime() - t0);
                    for (Object o : out) {
                        outgoing++;
                        Map<?, ?> call = (Map<?, ?>) o;
                        Map<?, ?> to = (Map<?, ?>) call.get("to");
                        List<?> back = incomingCache.computeIfAbsent(Json.write(to.get("data")),
                                k -> calls(f, "callHierarchy/incomingCalls", to));
                        Object ranges = null;
                        for (Object b : back) {
                            Map<?, ?> from = (Map<?, ?>) ((Map<?, ?>) b).get("from");
                            if (from.get("uri").equals(item.get("uri"))
                                    && from.get("selectionRange").equals(item.get("selectionRange"))) {
                                ranges = ((Map<?, ?>) b).get("fromRanges");
                            }
                        }
                        if (!call.get("fromRanges").equals(ranges)) {
                            failures.add(s.name() + ": " + r.name().text() + " calls " + to.get("name") + " at "
                                    + Json.write(call.get("fromRanges")) + ", but its incoming calls give "
                                    + Json.write(ranges));
                        }
                    }
                }
            }
        }
        Collections.sort(times);
        System.out.printf("call hierarchy: %d routines, %d outgoing entries; requests: median %.2f ms, "
                + "99%% %.2f ms, max %.2f ms%n", routines, outgoing, times.get(times.size() / 2) / 1e6,
                times.get(times.size() * 99 / 100) / 1e6, times.get(times.size() - 1) / 1e6);
        failures.stream().limit(40).forEach(System.out::println);
        assertTrue(routines > 1000, "only " + routines + " routines");
        assertTrue(failures.isEmpty(), () -> failures.size() + " failures, the first: " + failures.get(0));
    }

    private static String place(String uri, LineMap lines, Name n) {
        return uri + " " + Json.write(lines.range(n.span().start(), n.span().end()));
    }

    private static List<?> calls(Features f, String method, Map<?, ?> item) {
        return (List<?>) Json.parse(Json.write(f.request(method, Json.object("item", item))));
    }
}
