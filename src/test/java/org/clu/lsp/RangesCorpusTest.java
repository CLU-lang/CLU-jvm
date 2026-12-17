package org.clu.lsp;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.clu.LanguageOptions;
import org.clu.ast.Definition;
import org.clu.ast.Name;
import org.clu.ast.Node;
import org.clu.ast.Walker;
import org.clu.parse.ParseResult;
import org.clu.parse.Parser;
import org.clu.source.SourceText;
import org.clu.testing.TestData;
import org.junit.jupiter.api.Test;

/**
 * Folding and selection ranges on every CLU source of the test data and the book examples,
 * broken ones included; and the time of a workspace symbol search over the whole test data.
 */
class RangesCorpusTest {

    private static final int POSITIONS = 40;

    private static List<Path> sources() {
        List<Path> all = new ArrayList<>();
        for (Path dir : List.of(TestData.root(), TestData.root().getParent().resolve("book").resolve("examples"))) {
            if (!Files.isDirectory(dir)) {
                continue;
            }
            try (Stream<Path> files = Files.walk(dir)) {
                files.filter(p -> p.getFileName().toString().endsWith(".clu")).sorted().forEach(all::add);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        return all;
    }

    @Test
    void foldingAndSelectionRangesAreWellFormed() throws IOException {
        List<Path> files = sources();
        assertTrue(files.size() > 1000, "too few sources: " + files.size());
        List<String> problems = new ArrayList<>();
        int folds = 0;
        int routines = 0;
        int selections = 0;
        int linked = 0;
        long[] times = new long[files.size()];
        int n = 0;
        for (Path f : files) {
            String text = new String(Files.readAllBytes(f), StandardCharsets.ISO_8859_1);
            ParseResult parse = Parser.parse(new SourceText(f.toString(), text), new LanguageOptions(32));
            LineMap lines = new LineMap(text);
            long t0 = System.nanoTime();
            List<Object> ranges = Ranges.folding(parse, lines);
            times[n++] = System.nanoTime() - t0;
            folds += ranges.size();

            // In the document, sorted, distinct first lines, nested without partial overlap.
            List<int[]> list = new ArrayList<>();
            for (Object o : ranges) {
                Map<?, ?> m = (Map<?, ?>) o;
                list.add(new int[] { (Integer) m.get("startLine"), (Integer) m.get("endLine") });
            }
            Deque<int[]> open = new ArrayDeque<>();
            int previous = -1;
            for (int[] r : list) {
                if (!(previous < r[0] && r[0] < r[1] && r[1] < lines.lineCount())) {
                    problems.add(f + ": bad range " + Arrays.toString(r));
                }
                previous = r[0];
                while (!open.isEmpty() && open.peek()[1] < r[0]) {
                    open.pop();
                }
                if (!open.isEmpty() && open.peek()[1] < r[1]) {
                    problems.add(f + ": " + Arrays.toString(r) + " overlaps " + Arrays.toString(open.peek()));
                }
                open.push(r);
            }

            // Every routine of more than two lines folds from its first line.
            if (!parse.hasErrors()) {
                List<Node> nodes = new ArrayList<>();
                Walker.walk(parse.unit(), nodes::add);
                for (Node node : nodes) {
                    if (node instanceof Definition.Routine r) {
                        int first = lines.line(r.span().start());
                        int last = lines.line(r.span().end() - 1);
                        if (last - first >= 2) {
                            routines++;
                            if (list.stream().noneMatch(x -> x[0] == first)) {
                                problems.add(f + ": routine " + r.name().text() + " at line " + first + " does not fold");
                            }
                        }
                    }
                }
            }

            // Linked editing at the heading name of every routine and cluster with an end name.
            if (!parse.hasErrors()) {
                List<Node> nodes = new ArrayList<>();
                Walker.walk(parse.unit(), nodes::add);
                for (Node node : nodes) {
                    Name heading = node instanceof Definition.Routine r ? r.name()
                            : node instanceof Definition.Cluster k ? k.name() : null;
                    Name end = node instanceof Definition.Routine r ? r.endName()
                            : node instanceof Definition.Cluster k ? k.endName() : null;
                    if (heading == null || end == null) {
                        continue;
                    }
                    String spelled = parse.source().slice(heading.span());
                    Map<String, Object> answer = Ranges.linked(parse, lines, heading.span().start());
                    if (!parse.source().slice(end.span()).equals(spelled)) {
                        continue;
                    }
                    linked++;
                    if (answer == null || ((List<?>) answer.get("ranges")).size() < 2) {
                        problems.add(f + ": no linked editing at " + spelled);
                        continue;
                    }
                    for (Object o : (List<?>) answer.get("ranges")) {
                        Map<?, ?> r = (Map<?, ?>) o;
                        String at = text.substring(lines.offset((Map<?, ?>) r.get("start")),
                                lines.offset((Map<?, ?>) r.get("end")));
                        if (!at.equals(spelled)) {
                            problems.add(f + ": linked editing of " + spelled + " covers '" + at + "'");
                        }
                    }
                }
            }

            // Selection chains: the innermost step holds the offset, each step holds the one
            // before and is larger, the outermost is the document.
            int step = Math.max(1, text.length() / POSITIONS);
            for (int offset = 0; offset <= text.length(); offset += step) {
                selections++;
                Map<?, ?> range = Ranges.selection(parse, lines, offset);
                int[] inner = null;
                int[] outer = null;
                while (range != null) {
                    Map<?, ?> r = (Map<?, ?>) range.get("range");
                    int[] s = { lines.offset((Map<?, ?>) r.get("start")), lines.offset((Map<?, ?>) r.get("end")) };
                    if (inner == null) {
                        if (!(s[0] <= offset && offset <= s[1])) {
                            problems.add(f + ": selection at " + offset + " starts with " + Arrays.toString(s));
                        }
                    } else if (!(s[0] <= inner[0] && inner[1] <= s[1] && s[1] - s[0] > inner[1] - inner[0])) {
                        problems.add(f + ": selection at " + offset + ": " + Arrays.toString(s) + " after "
                                + Arrays.toString(inner));
                    }
                    inner = s;
                    outer = s;
                    range = (Map<?, ?>) range.get("parent");
                }
                if (outer == null || outer[0] != 0 || outer[1] != text.length()) {
                    problems.add(f + ": selection at " + offset + " does not end with the document");
                }
            }
        }
        Arrays.sort(times);
        System.out.printf("ranges: %d files, %d folding ranges, %d routines, %d selections, %d linked names;"
                + " folding median %.2f ms, max %.2f ms%n", files.size(), folds, routines, selections, linked, times[times.length / 2] / 1e6,
                times[times.length - 1] / 1e6);
        assertTrue(problems.isEmpty(), () -> problems.size() + " problems, e.g.\n"
                + String.join("\n", problems.subList(0, Math.min(20, problems.size()))));
    }

    @Test
    void workspaceSymbolsOverTheTestData() {
        Workspace w = new Workspace();
        w.configure(List.of(new Workspace.Folder(TestData.root().getParent(), 32, List.of())), 32);
        Features f = new Features(w);
        long t0 = System.nanoTime();
        List<?> cold = (List<?>) f.request("workspace/symbol", Json.object("query", "sort"));
        long t1 = System.nanoTime();
        List<?> warm = (List<?>) f.request("workspace/symbol", Json.object("query", "sor"));
        long t2 = System.nanoTime();
        System.out.printf("workspace symbols: %d and %d results; cold %.0f ms, warm %.0f ms%n", cold.size(),
                warm.size(), (t1 - t0) / 1e6, (t2 - t1) / 1e6);
        assertTrue(!cold.isEmpty() && warm.size() >= cold.size());
    }
}
