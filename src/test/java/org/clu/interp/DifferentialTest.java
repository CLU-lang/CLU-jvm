package org.clu.interp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.clu.LanguageOptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Runs the random programs of the differential test ({@code scripts/make_random_programs.py}
 * in the oracle harness, with the output of an oracle recorded by
 * {@code scripts/make_lib_tests.py}) and compares their output with the oracle's.
 *
 * <p>Runs only if the system property {@code clu.random} names the directory of the programs;
 * {@code clu.random.intBits} (default 32) is the width of int. Writes
 * {@code target/differential-report.txt} with the first differing line of each program.
 */
class DifferentialTest {

    private static final Pattern EXIT_STATUS = Pattern.compile("\"exit_status\":\\s*(-?\\d+)");

    @Test
    void outputAgreesWithTheOracle(@TempDir Path work) throws IOException {
        String dirName = System.getProperty("clu.random", "");
        assumeTrue(!dirName.isBlank(), "clu.random is not set");
        LanguageOptions options = new LanguageOptions(Integer.parseInt(System.getProperty("clu.random.intBits", "32")));
        List<Path> programs;
        try (Stream<Path> dirs = Files.list(Path.of(dirName))) {
            programs = dirs.map(d -> d.resolve("main")).filter(d -> Files.isRegularFile(d.resolve("stdout.txt")))
                    .sorted().toList();
        }
        List<String> report = new ArrayList<>();
        int cases = 0;
        for (Path dir : programs) {
            String expected = Files.readString(dir.resolve("stdout.txt"), StandardCharsets.ISO_8859_1);
            String expectedErr = Files.readString(dir.resolve("stderr.txt"), StandardCharsets.ISO_8859_1);
            Matcher m = EXIT_STATUS.matcher(Files.readString(dir.resolve("case.json")));
            int expectedStatus = m.find() ? Integer.parseInt(m.group(1)) : 0;
            ProgramRunner.Result r = ProgramRunner.run(dir.resolve("src.clu"), options, work, new byte[0], List.of());
            String[] want = expected.split("\n", -1);
            String[] got = r.outText().split("\n", -1);
            cases += want.length - 1;
            String name = dir.getParent().getFileName().toString();
            for (int i = 0; i < Math.max(want.length, got.length); i++) {
                String w = i < want.length ? want[i] : "<none>";
                String g = i < got.length ? got[i] : "<none>";
                if (!w.equals(g)) {
                    report.add(name + " line " + (i + 1) + ": oracle " + w + " | jvm " + g);
                }
            }
            if (!expectedErr.equals(r.errText()) || expectedStatus != r.status()) {
                report.add(name + ": stderr/status: oracle " + expectedStatus + " " + expectedErr.strip()
                        + " | jvm " + r.status() + " " + r.errText().strip());
            }
        }
        Path out = Path.of("target", "differential-report.txt");
        Files.createDirectories(out.getParent());
        Files.write(out, report, StandardCharsets.UTF_8);
        System.out.println("differential test: " + programs.size() + " programs, " + cases + " cases, "
                + report.size() + " differences, report in " + out);
        assertEquals(List.of(), report.stream().limit(30).toList());
    }
}
