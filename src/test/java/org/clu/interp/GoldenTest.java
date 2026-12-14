package org.clu.interp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Stream;

import org.clu.LanguageOptions;
import org.clu.testing.TestData;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Runs the golden cases: programs with the standard output, standard error and exit status that
 * the reference implementation produced.
 *
 * <p>A case may come with standard input ({@code stdin.txt}), command line arguments
 * ({@code args.txt}, one per line) and files for the working directory ({@code files/}).
 *
 * <p>There are two sets of golden cases: {@code golden/}, made by the reference implementation
 * with a 32-bit {@code int}, and {@code golden64/}, made by a 64-bit build of it; the second set
 * runs with {@code --int-bits=64} and is skipped if the test data does not contain it. The new
 * Rosetta Code solutions of the oracle harness form two more sets in the same way,
 * {@code golden-solutions/} and {@code golden64-solutions/}.
 *
 * <p>The file {@code golden-pass.txt} ({@code golden64-pass.txt}) lists the cases that pass. A
 * listed case that fails fails the test; a case that passes without being listed is reported.
 * Running with {@code -Dclu.golden.update=true} rewrites the list in the source tree; the list may
 * only grow. Cases that took the reference implementation three seconds or more (in either set)
 * are skipped unless {@code -Dclu.golden.slow=true} is given.
 *
 * <p>The cases of a set run in parallel, each in a working directory of its own. The number of
 * cases at a time is {@code -Dclu.golden.threads=N}; the default is half the number of available
 * processors, which on most machines is the number of physical cores.
 *
 * <p>A report of all cases is written to {@code target/golden-report.txt}
 * ({@code target/golden64-report.txt}).
 */
class GoldenTest {

    /** Name of the pristine copy of the corpus data files in the temporary directory. */
    private static final String DATA_COPY = "data";
    private static final int TIMEOUT_SECONDS = Integer.getInteger("clu.golden.timeout", 20);
    private static final int THREADS = Math.max(1,
            Integer.getInteger("clu.golden.threads", Runtime.getRuntime().availableProcessors() / 2));
    private static final int SLOW_TIMEOUT_SECONDS = 1800;
    /** A case is slow if the reference implementation needed at least this long for it. */
    private static final double SLOW_SECONDS = 3.0;

    private record Case(String name, Path dir, boolean slow) {
    }

    /** A set of golden cases: a directory of the test data and the options to run it with. */
    private record Suite(String name, LanguageOptions options) {

        Path dir() {
            return TestData.root().resolve(name);
        }

        Path passList() {
            return Path.of("src", "test", "resources", name + "-pass.txt");
        }
    }

    private static List<Case> cases(Path golden) throws IOException {
        List<Case> cases = new ArrayList<>();
        List<String> lines = Files.readAllLines(golden.resolve("index.tsv"));
        for (String line : lines.subList(1, lines.size())) {
            String[] f = line.split("\t", -1);
            Path dir = golden.resolve(f[0]).resolve(f[1]);
            cases.add(new Case(f[0] + "/" + f[1], dir, isSlow(golden, f[0], f[1])));
        }
        return cases;
    }

    /**
     * Whether a case is slow. The 64-bit build of the reference implementation is faster than the
     * 32-bit one, so a case also counts as slow if its 32-bit counterpart does.
     */
    private static boolean isSlow(Path golden, String task, String unit) throws IOException {
        if (number(golden.resolve(task).resolve(unit), "seconds") >= SLOW_SECONDS) {
            return true;
        }
        Path other = TestData.root().resolve("golden").resolve(task).resolve(unit);
        return !other.equals(golden.resolve(task).resolve(unit))
                && Files.isRegularFile(other.resolve("case.json"))
                && number(other, "seconds") >= SLOW_SECONDS;
    }

    /** A number from the {@code case.json} of a case. */
    private static double number(Path dir, String key) throws IOException {
        for (String line : Files.readAllLines(dir.resolve("case.json"))) {
            String t = line.trim();
            if (t.startsWith("\"" + key + "\":")) {
                return Double.parseDouble(t.substring(t.indexOf(':') + 1).replace(",", "").trim());
            }
        }
        throw new IOException("no " + key + " in " + dir);
    }

    /** Copies the files of a directory into another one. */
    private static void copyFiles(Path from, Path to) throws IOException {
        try (Stream<Path> files = Files.list(from)) {
            for (Path p : (Iterable<Path>) files::iterator) {
                Files.copy(p, to.resolve(p.getFileName()), StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }

    /**
     * Deletes a directory and everything in it, as far as possible: a program that timed out may
     * still hold a file open. What is left goes with the temporary directory of the test.
     */
    private static void deleteTree(Path dir) {
        try (Stream<Path> paths = Files.walk(dir)) {
            for (Path p : (Iterable<Path>) paths.sorted(Comparator.reverseOrder())::iterator) {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException e) {
                    // left for the cleanup of the temporary directory
                }
            }
        } catch (IOException e) {
            // left for the cleanup of the temporary directory
        }
    }

    /**
     * Runs a case in a working directory of its own, which holds the data files of the corpus and
     * the files of the case; returns {@code null} if the case passes, else what is wrong.
     *
     * @param temp the directory that holds the pristine copy of the corpus data files
     */
    private static String check(Case c, LanguageOptions options, Path temp, ExecutorService executor)
            throws IOException {
        Path directory = Files.createDirectories(temp.resolve("case-" + c.name().replace('/', '-')));
        try {
            copyFiles(temp.resolve(DATA_COPY), directory);
            Path files = c.dir().resolve("files");
            if (Files.isDirectory(files)) {
                copyFiles(files, directory);
            }
            return runCase(c, options, directory, executor);
        } finally {
            deleteTree(directory);
        }
    }

    /** Runs a case in the given working directory and compares the results. */
    private static String runCase(Case c, LanguageOptions options, Path directory, ExecutorService executor)
            throws IOException {
        byte[] wantOut = Files.readAllBytes(c.dir().resolve("stdout.txt"));
        byte[] wantErr = Files.readAllBytes(c.dir().resolve("stderr.txt"));
        int wantStatus = (int) number(c.dir(), "exit_status");
        Path stdinFile = c.dir().resolve("stdin.txt");
        byte[] stdin = Files.exists(stdinFile) ? Files.readAllBytes(stdinFile) : new byte[0];
        Path argsFile = c.dir().resolve("args.txt");
        List<String> arguments = Files.exists(argsFile) ? Files.readAllLines(argsFile, StandardCharsets.UTF_8)
                : List.of();
        Path cwd = directory;
        Future<ProgramRunner.Result> future = executor
                .submit(() -> ProgramRunner.run(c.dir().resolve("src.clu"), options, cwd, stdin, arguments));
        ProgramRunner.Result r;
        try {
            r = future.get(c.slow() ? SLOW_TIMEOUT_SECONDS : TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            future.cancel(true);
            return "timeout";
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            StackTraceElement[] trace = cause.getStackTrace();
            return "crash: " + cause + (trace.length > 0 ? " at " + trace[0] : "");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "interrupted";
        }
        if (r.status() == -1) {
            return "rejected: " + firstLine(r.errText());
        }
        if (!Arrays.equals(r.out(), wantOut)) {
            return "stdout differs: " + firstDifference(new String(wantOut, StandardCharsets.ISO_8859_1), r.outText())
                    + (r.status() != wantStatus ? " [" + firstLine(r.errText()) + "]" : "");
        }
        if (r.status() != wantStatus) {
            return "exit status " + r.status() + ", expected " + wantStatus + " [" + firstLine(r.errText()) + "]";
        }
        if (!Arrays.equals(r.err(), wantErr)) {
            return "stderr differs: " + firstLine(r.errText());
        }
        return null;
    }

    private static String firstLine(String s) {
        int i = s.indexOf('\n');
        return i < 0 ? s : s.substring(0, i);
    }

    private static String firstDifference(String want, String got) {
        String[] w = want.split("\n", -1);
        String[] g = got.split("\n", -1);
        for (int i = 0; i < Math.max(w.length, g.length); i++) {
            String a = i < w.length ? w[i] : "<end>";
            String b = i < g.length ? g[i] : "<end>";
            if (!a.equals(b)) {
                return "line " + (i + 1) + ": expected '" + clip(a) + "', got '" + clip(b) + "'";
            }
        }
        return "?";
    }

    private static String clip(String s) {
        return s.length() > 70 ? s.substring(0, 70) + "..." : s;
    }

    @Test
    void goldenCases(@TempDir Path temp) throws IOException {
        run(new Suite("golden", LanguageOptions.DEFAULT), temp);
    }

    @Test
    void golden64Cases(@TempDir Path temp) throws IOException {
        Suite suite = new Suite("golden64", new LanguageOptions(64));
        assumeTrue(Files.isDirectory(suite.dir()), "no " + suite.dir());
        run(suite, temp);
    }

    @Test
    void goldenSolutionCases(@TempDir Path temp) throws IOException {
        Suite suite = new Suite("golden-solutions", LanguageOptions.DEFAULT);
        assumeTrue(Files.isDirectory(suite.dir()), "no " + suite.dir());
        run(suite, temp);
    }

    @Test
    void golden64SolutionCases(@TempDir Path temp) throws IOException {
        Suite suite = new Suite("golden64-solutions", new LanguageOptions(64));
        assumeTrue(Files.isDirectory(suite.dir()), "no " + suite.dir());
        run(suite, temp);
    }

    private static void run(Suite suite, Path temp) throws IOException {
        Path passList = suite.passList();
        // the programs read their input files from the working directory
        Path data = Files.createDirectories(temp.resolve(DATA_COPY));
        copyFiles(TestData.root().resolve("corpus").resolve("data"), data);
        boolean runSlow = Boolean.getBoolean("clu.golden.slow");
        Set<String> listed = new TreeSet<>();
        if (Files.exists(passList)) {
            for (String line : Files.readAllLines(passList)) {
                if (!line.isBlank() && !line.startsWith("#")) {
                    listed.add(line.trim());
                }
            }
        }
        TreeMap<String, String> results = new TreeMap<>();
        Set<String> skipped = new TreeSet<>();
        // Programs run on threads with a large stack; each worker waits for one program at a time,
        // so at most THREADS programs run at once, apart from ones that are being cancelled.
        ExecutorService executor = Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(null, r, "clu-program", 512L << 20);
            t.setDaemon(true);
            return t;
        });
        ExecutorService workers = Executors.newFixedThreadPool(THREADS, r -> {
            Thread t = new Thread(r, "golden-worker");
            t.setDaemon(true);
            return t;
        });
        try {
            TreeMap<String, Future<String>> pending = new TreeMap<>();
            for (Case c : cases(suite.dir())) {
                if (c.slow() && !runSlow) {
                    skipped.add(c.name());
                    continue;
                }
                pending.put(c.name(), workers.submit(() -> check(c, suite.options(), temp, executor)));
            }
            for (var e : pending.entrySet()) {
                String problem;
                try {
                    problem = e.getValue().get();
                } catch (ExecutionException x) {
                    problem = "test error: " + x.getCause();
                } catch (InterruptedException x) {
                    Thread.currentThread().interrupt();
                    throw new IOException("interrupted", x);
                }
                results.put(e.getKey(), problem == null ? "pass" : problem);
            }
        } finally {
            workers.shutdownNow();
            executor.shutdownNow();
        }
        Set<String> passing = new TreeSet<>();
        List<String> report = new ArrayList<>();
        List<String> regressions = new ArrayList<>();
        List<String> fresh = new ArrayList<>();
        results.forEach((name, result) -> {
            report.add(name + "\t" + result);
            if (result.equals("pass")) {
                passing.add(name);
                if (!listed.contains(name)) {
                    fresh.add(name);
                }
            } else if (listed.contains(name)) {
                regressions.add(name + ": " + result);
            }
        });
        Files.createDirectories(Path.of("target"));
        Files.write(Path.of("target", suite.name() + "-report.txt"), report);
        System.out.println(suite.name() + " cases: " + passing.size() + " of " + results.size() + " pass, " + skipped.size()
                + " slow cases skipped, " + fresh.size() + " pass without being listed");
        if (Boolean.getBoolean("clu.golden.update") && regressions.isEmpty()) {
            Set<String> all = new TreeSet<>(listed);
            all.addAll(passing);
            List<String> lines = new ArrayList<>();
            lines.add("# Golden cases that pass. Maintained by GoldenTest with -Dclu.golden.update=true.");
            lines.addAll(all);
            Files.write(passList, lines);
        }
        assertEquals(List.of(), regressions, "cases that are listed as passing in " + passList);
    }
}
