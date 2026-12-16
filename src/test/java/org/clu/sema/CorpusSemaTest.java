package org.clu.sema;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import org.clu.diag.Diagnostic;
import org.clu.diag.Severity;
import org.clu.parse.ParseResult;
import org.clu.parse.Parser;
import org.clu.source.SourceText;
import org.clu.testing.TestData;
import org.junit.jupiter.api.Test;

/** The programs the reference compiler accepts must pass the static analysis. */
class CorpusSemaTest {

    @Test
    void goldenProgramsHaveNoErrors() throws IOException {
        List<String> problems = new ArrayList<>();
        int failing = 0;
        for (Path file : TestData.goldenSources()) {
            ParseResult parse = Parser.parse(SourceText.read(file));
            Analysis analysis = Sema.analyze(parse);
            if (analysis.hasErrors()) {
                failing++;
            }
            for (Diagnostic d : errors(analysis.diagnostics())) {
                Path p = TestData.root().relativize(file);
                problems.add(p + ":" + parse.source().position(d.span().start()) + ": " + d.message());
            }
        }
        assertEquals(List.of(), problems, failing + " programs with errors");
    }

    /**
     * The programs that have no golden output (they read standard input, use the clock and so
     * on) must pass the analysis as well. As in the oracle harness, the code blocks of a task
     * that do not define {@code start_up} are helper modules of the blocks that do.
     */
    @Test
    void programsWithoutGoldenOutputHaveNoErrors() throws IOException {
        Set<String> rejected = TestData.rejectedByOracle();
        Set<String> golden = new HashSet<>();
        for (Path file : TestData.goldenSources()) {
            golden.add(file.getParent().getParent().getFileName() + "/" + file.getParent().getFileName());
        }
        Map<Path, List<Path>> tasks = new TreeMap<>();
        for (Path file : TestData.corpusSources()) {
            tasks.computeIfAbsent(file.getParent(), k -> new ArrayList<>()).add(file);
        }
        List<String> problems = new ArrayList<>();
        int checked = 0;
        for (List<Path> files : tasks.values()) {
            StringBuilder helpers = new StringBuilder();
            List<Path> programs = new ArrayList<>();
            for (Path file : files) {
                String text = SourceText.read(file).text();
                if (text.contains("start_up")) {
                    programs.add(file);
                } else {
                    helpers.append('\n').append(text);
                }
            }
            for (Path program : programs) {
                String name = TestData.caseName(program);
                if (golden.contains(name) || rejected.contains(name)) {
                    continue;
                }
                String text = SourceText.read(program).text() + helpers;
                ParseResult parse = Parser.parse(new SourceText(name, text));
                Analysis analysis = Sema.analyze(parse);
                checked++;
                for (Diagnostic d : parse.diagnostics()) {
                    problems.add(d.format(parse.source()));
                }
                for (Diagnostic d : errors(analysis.diagnostics())) {
                    problems.add(d.format(parse.source()));
                }
            }
        }
        assertEquals(List.of(), problems, checked + " programs checked");
        assertEquals(21, checked, "programs without golden output");
    }

    /** The errors among the diagnostics; warnings are allowed, as PCLU warns too. */
    private static List<Diagnostic> errors(List<Diagnostic> diagnostics) {
        return diagnostics.stream().filter(d -> d.severity() == Severity.ERROR).toList();
    }
}
