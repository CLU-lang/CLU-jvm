package org.clu.lex;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import org.clu.diag.Diagnostic;
import org.clu.diag.Diagnostics;
import org.clu.source.SourceText;
import org.clu.testing.TestData;
import org.junit.jupiter.api.Test;

/** Every program of the corpus that the reference compiler accepts must scan without a diagnostic. */
class CorpusLexTest {

    @Test
    void corpusScansCleanly() throws IOException {
        Set<String> rejected = TestData.rejectedByOracle();
        List<String> problems = new ArrayList<>();
        for (Path file : TestData.corpusSources()) {
            List<String> messages = scan(file);
            if (rejected.contains(TestData.caseName(file))) {
                // Both programs the reference compiler rejects contain an integer literal that
                // does not fit in 32 bits.
                assertEquals(1, messages.size(), file.toString());
                assertTrue(messages.get(0).contains("Integer value overflowed"), messages.get(0));
            } else {
                problems.addAll(messages);
            }
        }
        for (Path file : TestData.goldenSources()) {
            problems.addAll(scan(file));
        }
        assertEquals(List.of(), problems);
    }

    private static List<String> scan(Path file) throws IOException {
        SourceText source = SourceText.read(file);
        Diagnostics diagnostics = new Diagnostics();
        List<Token> tokens = Lexer.lex(source, diagnostics);
        assertEquals(TokenKind.EOF, tokens.get(tokens.size() - 1).kind());
        List<String> messages = new ArrayList<>();
        for (Diagnostic d : diagnostics.all()) {
            messages.add(d.format(source));
        }
        return messages;
    }
}
