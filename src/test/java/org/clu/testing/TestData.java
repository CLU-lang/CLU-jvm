package org.clu.testing;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;

/** Locates the test data copied from the oracle harness. */
public final class TestData {

    private TestData() {
    }

    /** Root of the test data: system property {@code clu.testdata}, else {@code ./testdata}. */
    public static Path root() {
        return Path.of(System.getProperty("clu.testdata", "testdata")).toAbsolutePath().normalize();
    }

    /** All CLU source files of the Rosetta Code corpus, sorted by path. */
    public static List<Path> corpusSources() {
        return sources(root().resolve("corpus").resolve("rosetta"));
    }

    /** The source files of all golden cases ({@code golden/<task>/<unit>/src.clu}), sorted. */
    public static List<Path> goldenSources() {
        return sources(root().resolve("golden"));
    }

    /**
     * The corpus programs that the reference compiler rejects, as {@code <task>/<unit>}, for
     * example {@code Digital_root/prog1}.
     */
    public static Set<String> rejectedByOracle() {
        Set<String> rejected = new TreeSet<>();
        try {
            for (String line : Files.readAllLines(root().resolve("golden").resolve("excluded.tsv"))) {
                String[] fields = line.split("\t");
                if (fields.length == 3 && fields[2].equals("does not compile")) {
                    rejected.add(fields[0] + "/" + fields[1]);
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return rejected;
    }

    /** {@code <task>/<unit>} of a corpus program, for example {@code Digital_root/prog1}. */
    public static String caseName(Path corpusSource) {
        String file = corpusSource.getFileName().toString();
        return corpusSource.getParent().getFileName() + "/" + file.substring(0, file.length() - ".clu".length());
    }

    private static List<Path> sources(Path dir) {
        try (Stream<Path> files = Files.walk(dir)) {
            return files.filter(p -> p.getFileName().toString().endsWith(".clu")).sorted().toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
