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
                        cases.add(Arguments.of(set + "/" + test.getFileName(), test.resolve("main"), options));
                    }
                }
            }
        }
        return cases.build();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("cases")
    void spec(String name, Path dir, LanguageOptions options, @TempDir Path work) throws IOException {
        assumeTrue(Files.isDirectory(dir), "no " + dir);
        ProgramRunner.Result r = ProgramRunner.run(dir.resolve("src.clu"), options, work, new byte[0], List.of());
        assertEquals("", r.status() == -1 ? r.errText() : "", "compile errors");
        assertEquals(Files.readString(dir.resolve("stdout.txt"), StandardCharsets.ISO_8859_1), r.outText());
        assertEquals(Files.readString(dir.resolve("stderr.txt"), StandardCharsets.ISO_8859_1), r.errText());
        assertEquals(0, r.status());
    }
}
