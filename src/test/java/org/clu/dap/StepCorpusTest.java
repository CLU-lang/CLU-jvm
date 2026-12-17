package org.clu.dap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.clu.lsp.Json;
import org.clu.testing.TestData;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Steps through programs of the corpus: from the first statement with Step Into, at most
 * {@link #STEPS} times, and at every stop reads the stack, the scopes of the top frames and one
 * level of the children of every variable. Then the program runs to its end and must print
 * what the golden case expects.
 */
class StepCorpusTest {

    private static final int CASES = 30;
    private static final int STEPS = 250;
    private static final int FRAMES = 3;

    @TempDir
    Path temp;

    @Test
    void stepThroughGoldenCases() throws IOException {
        Path golden = TestData.root().resolve("golden");
        List<String> rows = Files.readAllLines(golden.resolve("index.tsv"));
        List<Path> chosen = new ArrayList<>();
        int seen = 0;
        for (String row : rows.subList(1, rows.size())) {
            String[] f = row.split("\t", -1);
            Path dir = golden.resolve(f[0]).resolve(f[1]);
            if (!"0".equals(f[2]) || Files.exists(dir.resolve("files"))) {
                continue;
            }
            String text = Files.readString(dir.resolve("src.clu"), StandardCharsets.ISO_8859_1);
            if (text.contains("primary_input") || text.contains(".txt") || text.contains("file_name")
                    || text.contains("_get_") || text.contains("random") || text.contains("now")) {
                continue;
            }
            String json = Files.readString(dir.resolve("case.json"));
            if (!json.contains("\"seconds\": 0.0")) {
                continue;
            }
            if (seen++ % 5 == 0) {
                chosen.add(dir);
            }
            if (chosen.size() == CASES) {
                break;
            }
        }
        assertTrue(chosen.size() >= 20, "only " + chosen.size() + " cases");
        int stops = 0;
        for (Path dir : chosen) {
            stops += stepThrough(dir);
        }
        System.out.println("stepped through " + chosen.size() + " golden cases, " + stops + " stops");
    }

    private int stepThrough(Path dir) throws IOException {
        Path work = Files.createDirectories(temp.resolve(dir.getParent().getFileName().toString()));
        Path file = work.resolve("prog.clu");
        Files.copy(dir.resolve("src.clu"), file);
        String expected = Files.readString(dir.resolve("stdout.txt"), StandardCharsets.UTF_8);
        int stops = 0;
        try (DapSession s = new DapSession()) {
            s.request("initialize", Json.object("adapterID", "clu"));
            s.request("launch", Json.object("program", file.toString(), "stopOnEntry", true));
            s.event("initialized");
            s.request("setExceptionBreakpoints", Json.object("filters", List.of()));
            s.request("configurationDone", null);
            while (true) {
                Map<?, ?> m = s.await(e -> "event".equals(e.get("type"))
                        && ("stopped".equals(e.get("event")) || "terminated".equals(e.get("event"))));
                if ("terminated".equals(m.get("event"))) {
                    break;
                }
                stops++;
                inspect(s, dir);
                s.request(stops < STEPS ? "stepIn" : "continue", Json.object("threadId", 1));
            }
            assertEquals(expected, s.stdout(), dir.toString());
        }
        return stops;
    }

    private static void inspect(DapSession s, Path dir) throws IOException {
        List<?> frames = (List<?>) s.request("stackTrace", Json.object("threadId", 1)).get("stackFrames");
        assertTrue(!frames.isEmpty(), dir.toString());
        for (int i = 0; i < Math.min(FRAMES, frames.size()); i++) {
            Object id = ((Map<?, ?>) frames.get(i)).get("id");
            for (Object scope : (List<?>) s.request("scopes", Json.object("frameId", id)).get("scopes")) {
                Object ref = ((Map<?, ?>) scope).get("variablesReference");
                for (Object v : (List<?>) s.request("variables", Json.object("variablesReference", ref))
                        .get("variables")) {
                    Map<?, ?> var = (Map<?, ?>) v;
                    assertTrue(var.get("value") instanceof String, dir + ": " + var);
                    Object child = var.get("variablesReference");
                    if (child instanceof Number n && n.intValue() > 0) {
                        s.request("variables", Json.object("variablesReference", child, "start", 0, "count", 20));
                    }
                }
            }
        }
    }
}
