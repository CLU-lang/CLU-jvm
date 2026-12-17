package org.clu.format;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import org.clu.LanguageOptions;
import org.clu.ast.Definition;
import org.clu.ast.Node;
import org.clu.ast.Stmt;
import org.clu.ast.Walker;
import org.clu.lex.Token;
import org.clu.lex.TokenKind;
import org.clu.parse.ParseResult;
import org.clu.parse.Parser;
import org.clu.source.SourceText;
import org.clu.source.Span;
import org.clu.testing.TestData;
import org.junit.jupiter.api.Test;

/**
 * Formats every CLU source of the test data and the book examples, and checks that the program
 * stays the same token for token, that formatting again changes nothing, and that every
 * {@code end} at the start of a line is aligned with the line that opens its construct, or, for an
 * except statement, with a first {@code when} on the {@code except} line.
 */
class FormatCorpusTest {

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
    void formattingKeepsTheProgramAndAlignsEveryEnd() throws IOException {
        List<Path> files = sources();
        assertTrue(files.size() > 1000, "too few sources: " + files.size());
        List<String> problems = new ArrayList<>();
        int refused = 0;
        int changedFiles = 0;
        int changedLines = 0;
        for (Path f : files) {
            String text = new String(Files.readAllBytes(f), StandardCharsets.ISO_8859_1);
            Formatter.Result r = Formatter.format(text, 4);
            if (r.refused()) {
                refused++;
                continue;
            }
            String name = TestData.root().getParent().relativize(f).toString().replace('\\', '/');
            ParseResult before = parse(text);
            ParseResult after = parse(r.text());
            if (after.hasErrors()) {
                problems.add(name + ": errors after formatting: " + after.diagnostics());
                continue;
            }
            if (!tokens(before).equals(tokens(after))) {
                problems.add(name + ": the tokens differ");
            }
            if (Formatter.format(r.text(), 4).changed()) {
                problems.add(name + ": formatting again changes the text");
            }
            String misaligned = misalignedEnd(after);
            if (misaligned != null) {
                problems.add(name + ": " + misaligned);
            }
            if (r.changed()) {
                changedFiles++;
                String[] a = text.split("\r\n|\r|\n", -1);
                String[] b = r.text().split("\r\n|\r|\n", -1);
                for (int i = 0; i < Math.min(a.length, b.length); i++) {
                    if (!a[i].stripTrailing().equals(b[i]) && !a[i].isBlank()) {
                        changedLines++;
                    }
                }
            }
        }
        System.out.printf("format corpus: %d files, %d not formatted (syntax errors), %d changed, %d lines re-indented%n",
                files.size(), refused, changedFiles, changedLines);
        assertEquals(List.of(), problems);
    }

    private static ParseResult parse(String text) {
        return Parser.parse(new SourceText("t", text), new LanguageOptions(64));
    }

    /** The tokens as kind, value and, for a comment, its text without trailing white space. */
    private static List<String> tokens(ParseResult p) {
        String text = p.source().text();
        List<String> list = new ArrayList<>();
        for (Token t : p.tokens()) {
            if (t.kind() == TokenKind.EOF) {
                continue;
            }
            String value = t.kind() == TokenKind.COMMENT
                    ? text.substring(t.start(), t.end()).stripTrailing()
                    : String.valueOf(t.value());
            list.add(t.kind() + " " + value);
        }
        return list;
    }

    /**
     * The first {@code end} at the start of a line that is not aligned with the line of its
     * opener: the first token of the construct, or the {@code except} of an except statement.
     */
    private static String misalignedEnd(ParseResult p) {
        String text = p.source().text();
        List<Token> code = p.tokens().stream().filter(t -> t.kind() != TokenKind.COMMENT).toList();
        List<String> found = new ArrayList<>();
        Walker.walk(p.unit(), (Node n) -> {
            if (!found.isEmpty()) {
                return;
            }
            Span span;
            int opener;
            int alternative = -1; // a column the end may have instead
            switch (n) {
                case Definition.Routine r -> {
                    span = r.span();
                    opener = span.start();
                }
                case Definition.Cluster c -> {
                    span = c.span();
                    opener = span.start();
                }
                case Stmt.If s -> {
                    span = s.span();
                    opener = span.start();
                }
                case Stmt.While s -> {
                    span = s.span();
                    opener = span.start();
                }
                case Stmt.For s -> {
                    span = s.span();
                    opener = span.start();
                }
                case Stmt.Begin s -> {
                    span = s.span();
                    opener = span.start();
                }
                case Stmt.TagCase s -> {
                    span = s.span();
                    opener = span.start();
                }
                case Stmt.Except s -> {
                    span = s.span();
                    opener = code.stream().filter(t -> t.kind() == TokenKind.EXCEPT
                            && t.start() >= s.statement().span().end()).findFirst().orElseThrow().start();
                    // In the layout of the Reference Manual, the end is under a first 'when' on
                    // the except line.
                    int arm = !s.handlers().isEmpty() ? s.handlers().get(0).span().start()
                            : s.others() != null ? s.others().span().start() : -1;
                    if (arm >= 0 && lineStart(text, arm) == lineStart(text, opener)) {
                        alternative = arm - lineStart(text, arm);
                    }
                }
                default -> {
                    return;
                }
            }
            Token end = null;
            for (Token t : code) {
                if (t.kind() == TokenKind.END && t.start() >= span.start() && t.end() <= span.end()) {
                    end = t;
                }
            }
            if (end != null && lineStart(text, end.start()) + indent(text, end.start()) == end.start()
                    && indent(text, end.start()) != indent(text, opener) && indent(text, end.start()) != alternative) {
                found.add("end at offset " + end.start() + " is not aligned with its opener at " + opener);
            }
        });
        return found.isEmpty() ? null : found.get(0);
    }

    private static int lineStart(String text, int offset) {
        int i = offset;
        while (i > 0 && text.charAt(i - 1) != '\n' && text.charAt(i - 1) != '\r') {
            i--;
        }
        return i;
    }

    /** The number of spaces at the start of the line of an offset. */
    private static int indent(String text, int offset) {
        int i = lineStart(text, offset);
        int n = 0;
        while (i + n < text.length() && text.charAt(i + n) == ' ') {
            n++;
        }
        return n;
    }
}
