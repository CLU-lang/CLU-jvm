package org.clu.sema;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.clu.LanguageOptions;
import org.clu.diag.Diagnostic;
import org.clu.diag.Severity;
import org.clu.parse.ParseResult;
import org.clu.parse.Parser;
import org.clu.source.SourceResolver;
import org.clu.source.SourceText;
import org.clu.testing.TestData;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Runs the compile-time tests: {@code reject/} (wrong programs, and programs that deserve a
 * warning) and {@code accept/} (correct programs at the edges of the rules), and the same for a
 * 64-bit {@code int} in {@code reject64/} and {@code accept64/}. The reference implementation
 * agrees with every case ({@code expected.tsv}).
 *
 * <p>A line with the comment {@code % error} must get an error, a line with {@code % warn} a
 * warning, and no other line may get either. The messages are not compared.
 */
class RejectTest {

    /** The markers; searched for, since a line may hold a carriage return. */
    private static final Pattern ERROR_MARK = Pattern.compile("%\\s*error\\b");
    private static final Pattern WARN_MARK = Pattern.compile("%\\s*warn\\b");

    static Stream<Arguments> cases() throws IOException {
        Stream.Builder<Arguments> cases = Stream.builder();
        for (String set : List.of("reject", "reject64", "accept", "accept64")) {
            Path dir = TestData.root().resolve(set);
            Path expected = dir.resolve("expected.tsv");
            if (!Files.isRegularFile(expected)) {
                continue;
            }
            LanguageOptions options = set.endsWith("64") ? new LanguageOptions(64) : LanguageOptions.DEFAULT;
            List<String> lines = Files.readAllLines(expected, StandardCharsets.UTF_8);
            for (String line : lines.subList(1, lines.size())) {
                String[] f = line.split("\t", -1);
                if (f.length >= 3) {
                    cases.add(Arguments.of(set + "/" + f[0], dir.resolve(f[0]), f[1], options));
                }
            }
        }
        return cases.build();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("cases")
    void verdict(String name, Path file, String expected, LanguageOptions options) throws IOException {
        SourceText source = SourceText.read(file);
        TreeSet<Integer> wantErrors = new TreeSet<>();
        TreeSet<Integer> wantWarnings = new TreeSet<>();
        String[] lines = source.text().split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
            if (ERROR_MARK.matcher(lines[i]).find()) {
                wantErrors.add(i + 1);
            } else if (WARN_MARK.matcher(lines[i]).find()) {
                wantWarnings.add(i + 1);
            }
        }
        assertEquals(expected.equals("reject"), !wantErrors.isEmpty(), "markers disagree with expected.tsv");

        ParseResult parse = Parser.parse(source, options);
        List<Diagnostic> diagnostics = new ArrayList<>(parse.diagnostics());
        if (!parse.hasErrors()) {
            diagnostics.addAll(Sema.analyze(parse, options, SourceResolver.FILES).diagnostics());
        }
        TreeSet<Integer> errors = new TreeSet<>();
        TreeSet<Integer> warnings = new TreeSet<>();
        List<String> messages = new ArrayList<>();
        for (Diagnostic d : diagnostics) {
            SourceText in = d.source() != null ? d.source() : source;
            if (in != source) {
                continue; // reported in an included file; such cases mark the # include line
            }
            int line = in.position(d.span().start()).line();
            (d.severity() == Severity.ERROR ? errors : warnings).add(line);
            messages.add(d.format(source));
        }
        String report = String.join("\n", messages);
        assertEquals(wantErrors, errors, "lines with errors\n" + report);
        assertEquals(wantWarnings, warnings, "lines with warnings\n" + report);
    }
}
