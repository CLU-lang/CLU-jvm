package org.clu.sema;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.io.IOException;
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
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Runs the compile-time tests for programs of several units in {@code units-reject/}. A case is
 * a directory with the program {@code src.clu} and the units in {@code lib/}: {@code *.clu} are
 * library units, {@code *.spc} are interfaces. Every line with the comment {@code % error} must
 * get an error, and no other line; the messages are not compared.
 *
 * <p>The reference implementation accepts some of the cases ({@code expected.tsv}); they are
 * described in {@code README.md} there.
 */
class UnitRejectTest {

    /** The marker; searched for, since a line may hold a carriage return. */
    private static final Pattern ERROR_MARK = Pattern.compile("%\\s*error\\b");

    static Stream<Path> cases() throws IOException {
        Path dir = TestData.root().resolve("units-reject");
        if (!Files.isDirectory(dir)) {
            return Stream.empty();
        }
        try (Stream<Path> entries = Files.list(dir)) {
            return entries.filter(d -> Files.isRegularFile(d.resolve("src.clu"))).sorted().toList().stream();
        }
    }

    @ParameterizedTest
    @MethodSource("cases")
    void verdict(Path dir) throws IOException {
        List<Path> files = new ArrayList<>();
        files.add(dir.resolve("src.clu"));
        if (Files.isDirectory(dir.resolve("lib"))) {
            try (Stream<Path> entries = Files.list(dir.resolve("lib"))) {
                entries.filter(f -> f.toString().endsWith(".clu") || f.toString().endsWith(".spc")).sorted()
                        .forEach(files::add);
            }
        }
        List<Sema.Unit> units = new ArrayList<>();
        TreeSet<String> want = new TreeSet<>();
        for (Path file : files) {
            SourceText source = SourceText.read(file);
            String name = dir.relativize(file).toString().replace('\\', '/');
            String[] lines = source.text().split("\n", -1);
            for (int i = 0; i < lines.length; i++) {
                if (ERROR_MARK.matcher(lines[i]).find()) {
                    want.add(name + ":" + (i + 1));
                }
            }
            ParseResult parse = Parser.parse(source);
            assertEquals(List.of(), parse.diagnostics(), "syntax errors in " + name);
            units.add(new Sema.Unit(parse, units.isEmpty() ? Sema.Role.PROGRAM
                    : name.endsWith(".spc") ? Sema.Role.INTERFACE : Sema.Role.LIBRARY));
        }
        assertFalse(want.isEmpty(), "the case marks no line with % error");

        Program program = Sema.analyze(units, LanguageOptions.DEFAULT, SourceResolver.FILES);
        TreeSet<String> got = new TreeSet<>();
        List<String> messages = new ArrayList<>();
        for (int i = 0; i < files.size(); i++) {
            Analysis analysis = program.units().get(i);
            SourceText source = analysis.parse().source();
            String name = dir.relativize(files.get(i)).toString().replace('\\', '/');
            for (Diagnostic d : analysis.diagnostics()) {
                if (d.severity() == Severity.ERROR) {
                    got.add(name + ":" + source.position(d.span().start()).line());
                }
                messages.add(d.format(source));
            }
        }
        assertEquals(want, got, String.join("\n", messages));
    }
}
