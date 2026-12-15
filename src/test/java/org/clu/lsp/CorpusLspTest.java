package org.clu.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.clu.testing.TestData;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * The language server judges the test data as the compiler does: no problem in a golden source,
 * and in a compile-time test exactly the problems its markers ask for.
 */
class CorpusLspTest {

    private static final Pattern ERROR_MARK = Pattern.compile("%\\s*error\\b");
    private static final Pattern WARN_MARK = Pattern.compile("%\\s*warn\\b");

    static List<LspTesting.Source> golden() {
        return LspTesting.goldenSources();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("golden")
    void goldenSourcesHaveNoErrors(LspTesting.Source s) {
        Workspace w = LspTesting.open(s, LspTesting.read(s.file()));
        Workspace.Result r = w.result(Uris.uri(s.file()));
        Map<String, List<Map<String, Object>>> problems = Problems.of(w, r);
        List<String> errors = new ArrayList<>();
        problems.forEach((uri, list) -> list.stream().filter(d -> LspTesting.severity(d) == 1)
                .forEach(d -> errors.add(uri + ": " + d)));
        assertEquals(List.of(), errors);
    }

    static Stream<Arguments> compileTimeCases() throws IOException {
        Stream.Builder<Arguments> cases = Stream.builder();
        for (String set : List.of("reject", "reject64", "accept", "accept64")) {
            Path dir = TestData.root().resolve(set);
            Path expected = dir.resolve("expected.tsv");
            if (!Files.isRegularFile(expected)) {
                continue;
            }
            List<String> lines = Files.readAllLines(expected, StandardCharsets.UTF_8);
            for (String line : lines.subList(1, lines.size())) {
                String[] f = line.split("\t", -1);
                if (f.length >= 3) {
                    cases.add(Arguments.of(set + "/" + f[0], dir.resolve(f[0]), set.endsWith("64") ? 64 : 32));
                }
            }
        }
        return cases.build();
    }

    /**
     * The marked lines get errors and warnings. If the text parses, no other line gets one; after a
     * syntax error, the analysis goes on and may find more.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("compileTimeCases")
    void compileTimeCases(String name, Path file, int intBits) {
        String text = LspTesting.read(file);
        LspTesting.Source s = new LspTesting.Source(name, file, intBits, List.of());
        Workspace w = LspTesting.open(s, text);
        Workspace.Result r = w.result(Uris.uri(file));
        TreeSet<Integer> wantErrors = new TreeSet<>();
        TreeSet<Integer> wantWarnings = new TreeSet<>();
        String[] lines = text.split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
            if (ERROR_MARK.matcher(lines[i]).find()) {
                wantErrors.add(i);
            } else if (WARN_MARK.matcher(lines[i]).find()) {
                wantWarnings.add(i);
            }
        }
        TreeSet<Integer> errors = new TreeSet<>();
        TreeSet<Integer> warnings = new TreeSet<>();
        List<Map<String, Object>> list = Problems.of(w, r).get(Uris.uri(file));
        for (Map<String, Object> d : list) {
            (LspTesting.severity(d) == 1 ? errors : warnings).add(LspTesting.startLine(d));
        }
        if (r.main().parse().hasErrors()) {
            assertTrue(errors.containsAll(wantErrors), "lines with errors " + errors + ", wanted " + wantErrors + "\n" + list);
        } else {
            assertEquals(wantErrors, errors, "lines with errors\n" + list);
            assertEquals(wantWarnings, warnings, "lines with warnings\n" + list);
        }
    }
}
