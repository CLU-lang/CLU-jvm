package org.clu.interp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import org.clu.LanguageOptions;
import org.clu.testing.TestData;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Runs the conformance tests: {@code spec/} and {@code spec64/}, whose expected output was
 * computed from the definitions in the CLU Reference Manual, and {@code lib/} and {@code lib64/},
 * the tests of the libraries, whose expected output comes from the reference implementation.
 * The sets ending in 64 are for a 64-bit {@code int}. A test runs in an empty directory.
 *
 * <p>Every test runs on the interpreter and on the bytecode back end; on the latter, a test that
 * uses something the back end does not support yet is skipped. A test whose {@code case.json}
 * says {@code "needs": "symbolic links"} is skipped where the process may not make them (on
 * Windows, without administrator rights or developer mode).
 */
class SpecTest {

    static Stream<Arguments> cases() throws IOException {
        Stream.Builder<Arguments> cases = Stream.builder();
        for (String set : List.of("spec", "spec64", "lib", "lib64")) {
            Path dir = TestData.root().resolve(set);
            if (!Files.isDirectory(dir)) {
                continue;
            }
            LanguageOptions options = set.endsWith("64") ? new LanguageOptions(64) : LanguageOptions.DEFAULT;
            try (Stream<Path> tests = Files.list(dir)) {
                for (Path test : tests.sorted().toList()) {
                    if (Files.isRegularFile(test.resolve("main").resolve("src.clu"))) {
                        for (ProgramRunner.Backend backend : ProgramRunner.Backend.basic()) {
                            cases.add(Arguments.of(set + "/" + test.getFileName() + backend.suffix(),
                                    test.resolve("main"), options, backend));
                        }
                    }
                }
            }
        }
        return cases.build();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("cases")
    void spec(String name, Path dir, LanguageOptions options, ProgramRunner.Backend backend, @TempDir Path work)
            throws IOException {
        assumeTrue(Files.isDirectory(dir), "no " + dir);
        if (Files.readString(dir.resolve("case.json")).contains("\"needs\": \"symbolic links\"")) {
            assumeTrue(symbolicLinksAllowed(work), "this process may not make symbolic links");
        }
        ProgramRunner.Result r = ProgramRunner.run(org.clu.source.SourceText.read(dir.resolve("src.clu")), List.of(),
                work, options, new byte[0], List.of(), backend);
        assumeTrue(r.status() != ProgramRunner.UNSUPPORTED, () -> "the bytecode back end: " + r.errText());
        assertEquals("", r.status() == -1 ? r.errText() : "", "compile errors");
        assertEquals(Files.readString(dir.resolve("stdout.txt"), StandardCharsets.ISO_8859_1), r.outText());
        assertEquals(Files.readString(dir.resolve("stderr.txt"), StandardCharsets.ISO_8859_1), r.errText());
        assertEquals((int) GoldenTest.number(dir, "exit_status"), r.status());
    }

    /** Whether this process may make a symbolic link in {@code dir}. */
    private static boolean symbolicLinksAllowed(Path dir) {
        Path link = dir.resolve("symlink-probe");
        try {
            Files.createSymbolicLink(link, dir.resolve("absent"));
            Files.delete(link);
            return true;
        } catch (IOException | UnsupportedOperationException e) {
            return false;
        }
    }
}
