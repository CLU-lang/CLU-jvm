package org.clu.lsp;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import org.clu.ast.Definition;
import org.clu.ast.Expr;
import org.clu.ast.Name;
import org.clu.ast.Node;
import org.clu.ast.NodeFinder;
import org.clu.ast.Walker;
import org.clu.sema.Analysis;
import org.clu.sema.Den;
import org.clu.sema.Symbol;
import org.junit.jupiter.api.Test;

/**
 * Completion and signature help over a sample of the golden sources: whether the proposals hold
 * what the source really has at the place.
 *
 * <p>For completion, the rest of the line is deleted from the start of a name, as if the name was
 * about to be typed, and completion is asked for there; the name must be among the proposals.
 * Names are operations after {@code type$}, fields after {@code value.}, and names in expressions
 * and types. For signature help, the rest of the line is deleted from the start of an argument of
 * a call; the help must name the routine and the argument.
 */
class CompletionCorpusTest {

    /** Every n-th place is tried. */
    private static final int COMPLETION_STEP = 40;
    private static final int SIGNATURE_STEP = 20;
    private static final double REQUIRED = 0.99;

    private record Place(LspTesting.Source source, String text, int offset, String expected, String where,
            int argument) {
    }

    @Test
    void proposalsHoldTheNameThatIsWritten() throws Exception {
        List<Place> completions = new ArrayList<>();
        List<Place> signatures = new ArrayList<>();
        int[] counter = { 0, 0 };
        for (LspTesting.Source s : LspTesting.goldenSources()) {
            String text = LspTesting.read(s.file());
            Workspace w = LspTesting.open(s, text);
            Analysis a = w.result(Uris.uri(s.file())).main();
            Walker.walk(a.parse().unit(), n -> {
                if (n instanceof Name name && name.span().length() > 0) {
                    String where = completionPlace(a, name);
                    if (where != null && counter[0]++ % COMPLETION_STEP == 0) {
                        completions.add(new Place(s, cut(text, name.span().start()), name.span().start(), name.text(),
                                where, -1));
                    }
                } else if (n instanceof Expr.Invoke inv && a.denotation(inv.target()) instanceof Den.Routine r) {
                    for (int i = 0; i < inv.arguments().size(); i++) {
                        if (counter[1]++ % SIGNATURE_STEP == 0) {
                            int at = inv.arguments().get(i).span().start();
                            signatures.add(new Place(s, cut(text, at), at, r.ref().toString() + "(", "call", i));
                        }
                    }
                }
            });
        }
        Map<String, Integer> missed = Collections.synchronizedMap(new TreeMap<>());
        Map<String, Integer> tried = Collections.synchronizedMap(new TreeMap<>());
        List<String> examples = Collections.synchronizedList(new ArrayList<>());
        AtomicLong slowest = new AtomicLong();
        AtomicInteger good = new AtomicInteger();
        List<Place> all = new ArrayList<>(completions);
        all.addAll(signatures);
        int threads = Math.max(1, Runtime.getRuntime().availableProcessors() / 2);
        ForkJoinPool pool = new ForkJoinPool(threads);
        try {
            pool.submit(() -> all.parallelStream().forEach(p -> {
                Workspace w = LspTesting.open(p.source(), p.text());
                Features f = new Features(w);
                String uri = Uris.uri(p.source().file());
                Map<String, Object> params = Json.object("textDocument", Json.object("uri", uri), "position",
                        w.documents().get(uri).lines().position(p.offset()));
                long start = System.nanoTime();
                boolean ok;
                if (p.argument() < 0) {
                    Object items = f.request("textDocument/completion", params);
                    ok = ((List<?>) items).stream().anyMatch(i -> p.expected().equals(((Map<?, ?>) i).get("label")));
                } else {
                    Object h = f.request("textDocument/signatureHelp", params);
                    ok = h instanceof Map<?, ?> m && ((Number) m.get("activeParameter")).intValue() == p.argument()
                            && ((String) ((Map<?, ?>) ((List<?>) m.get("signatures")).get(0)).get("label"))
                                    .startsWith(p.expected());
                }
                slowest.accumulateAndGet((System.nanoTime() - start) / 1_000_000, Math::max);
                tried.merge(p.where(), 1, Integer::sum);
                if (ok) {
                    good.incrementAndGet();
                } else {
                    missed.merge(p.where(), 1, Integer::sum);
                    if (examples.size() < 30) {
                        LineMap lines = new LineMap(p.text());
                        examples.add(p.source() + ":" + (lines.line(p.offset()) + 1) + " " + p.where() + " "
                                + p.expected());
                    }
                }
            })).get();
        } finally {
            pool.shutdown();
        }
        double rate = (double) good.get() / all.size();
        System.out.printf("completion corpus: %d places (%d completion, %d signature), %.2f%% found, slowest %d ms;"
                + " tried %s; missed %s%n", all.size(), completions.size(), signatures.size(), 100 * rate,
                slowest.get(), tried, missed);
        examples.forEach(e -> System.out.println("  missed: " + e));
        assertTrue(rate >= REQUIRED, String.format("%.2f%% found; missed %s; %s", 100 * rate, missed, examples));
    }

    /** The text with the rest of the line deleted from an offset. */
    private static String cut(String text, int offset) {
        int end = text.indexOf('\n', offset);
        return text.substring(0, offset) + (end < 0 ? "" : text.substring(end));
    }

    /** What kind of place a name is at for completion, or {@code null} if it is not tried. */
    private static String completionPlace(Analysis a, Name name) {
        Symbol s = a.symbol(name);
        List<Node> path = NodeFinder.path(a.parse().unit(), name.span().start());
        Node parent = path.size() > 1 ? path.get(path.size() - 2) : null;
        if (path.isEmpty() || path.get(path.size() - 1) != name) {
            return null;
        }
        return switch (parent) {
            case Expr.Op op when op.name() == name -> a.operation(op) != null || a.denotation(op) instanceof Den.Routine
                    ? "operation" : null;
            case Expr.Get g when g.selector() == name -> a.operation(g) != null ? "field" : null;
            case Definition d -> null;
            case null -> null;
            default -> s != null && s.declaration() != name ? "name" : null;
        };
    }
}
