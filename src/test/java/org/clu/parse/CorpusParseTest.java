package org.clu.parse;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import org.clu.diag.Diagnostic;
import org.clu.source.SourceText;
import org.clu.testing.AstShape;
import org.clu.testing.TestData;
import org.junit.jupiter.api.Test;

/** Parses every program of the corpus. */
class CorpusParseTest {

    /**
     * A task whose code blocks are statement fragments ({@code p: point := ...} at the top
     * level), not compilation units.
     */
    private static final String FRAGMENTS = "Compound_data_type/";

    private static List<Path> accepted() {
        Set<String> rejected = TestData.rejectedByOracle();
        List<Path> files = new ArrayList<>();
        for (Path file : TestData.corpusSources()) {
            String name = TestData.caseName(file);
            if (!rejected.contains(name) && !name.startsWith(FRAGMENTS)) {
                files.add(file);
            }
        }
        files.addAll(TestData.goldenSources());
        return files;
    }

    /** Every program the reference compiler accepts parses without a diagnostic. */
    @Test
    void corpusParsesCleanly() throws IOException {
        List<String> problems = new ArrayList<>();
        for (Path file : accepted()) {
            ParseResult result = Parser.parse(SourceText.read(file));
            for (Diagnostic d : result.diagnostics()) {
                problems.add(d.format(result.source()));
            }
        }
        assertEquals(List.of(), problems);
    }

    @Test
    void fragmentsAreRejectedButYieldATree() throws IOException {
        int fragments = 0;
        for (Path file : TestData.corpusSources()) {
            if (TestData.caseName(file).startsWith(FRAGMENTS)) {
                ParseResult result = Parser.parse(SourceText.read(file));
                assertTrue(result.hasErrors(), file.toString());
                fragments++;
            }
        }
        assertEquals(5, fragments);
    }

    /** Printing a tree and parsing the output gives a tree of the same structure. */
    @Test
    void printedCorpusParsesToTheSameTree() throws IOException {
        int definitions = 0;
        for (Path file : accepted()) {
            ParseResult first = Parser.parse(SourceText.read(file));
            String printed = AstPrinter.print(first.unit());
            ParseResult second = Parser.parse(new SourceText(file + " (printed)", printed));
            List<String> problems = second.diagnostics().stream().map(d -> d.format(second.source())).toList();
            assertEquals(List.of(), problems, printed);
            assertEquals(AstShape.of(first.unit()), AstShape.of(second.unit()), file.toString());
            assertEquals(printed, AstPrinter.print(second.unit()), file.toString());
            definitions += first.unit().definitions().size();
        }
        assertTrue(definitions > 500, "definitions parsed: " + definitions);
    }

    /** The parser survives arbitrary damage: every prefix of a program yields a tree. */
    @Test
    void truncatedProgramsDoNotBreakTheParser() throws IOException {
        List<Path> files = accepted();
        for (int i = 0; i < files.size(); i += 10) {
            String text = SourceText.read(files.get(i)).text();
            for (int cut = 0; cut < text.length(); cut += 7) {
                ParseResult result = Parser.parse(new SourceText("cut", text.substring(0, cut)));
                assertEquals(cut, result.unit().span().end());
            }
        }
    }
}
