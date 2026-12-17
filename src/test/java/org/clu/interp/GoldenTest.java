package org.clu.interp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

import org.clu.LanguageOptions;
import org.clu.testing.TestData;
import org.clu.source.SourceText;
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
 * {@code golden-solutions/} and {@code golden64-solutions/}. Programs that consist of several
 * units ({@code src.clu} and the library units {@code lib/*.clu}) are in {@code golden-units/}
 * and {@code golden64-units/}.
 *
 * <p>The file {@code golden-pass.txt} ({@code golden64-pass.txt}) lists the cases that pass. A
 * listed case that fails fails the test; a case that passes without being listed is reported.
 * Running with {@code -Dclu.golden.update=true} rewrites the list in the source tree; the list may
 * only grow. Cases that took the reference implementation three seconds or more (in either set)
 * are skipped unless {@code -Dclu.golden.slow=true} is given; so are, on the interpreter, the
 * cases listed in {@code golden-interp-slow.txt}, which take it 30 seconds or more of CPU time.
 *
 * <p>The cases of a set run in parallel, each in a working directory of its own. The number of
 * cases at a time is {@code -Dclu.golden.threads=N}; the default is half the number of available
 * processors, which on most machines is the number of physical cores. The time limit of a case
 * ({@code -Dclu.golden.timeout=SECONDS}, default 60) counts the CPU time of the program's thread,
 * so it does not depend on the load of the machine; a case that does not finish within four
 * times the limit in wall-clock time also counts as a timeout.
 *
 * <p>Every set also runs on the bytecode back end, with pass lists and reports of its own
 * ({@code golden-jvm-pass.txt}, {@code target/golden-jvm-report.txt}). A case that uses a construct
 * the back end does not translate yet is reported as unsupported, with the construct.
 *
 * <p>A report of all cases is written to {@code target/golden-report.txt}
 * ({@code target/golden64-report.txt}).
 */
class GoldenTest {

    /** Name of the pristine copy of the corpus data files in the temporary directory. */
    private static final String DATA_COPY = "data";
    /**
     * The time limit of a case, which only has to catch programs that do not end: cases that run
     * at the same time slow each other down (shared cores, caches and JIT compiler threads), so
     * a program that needs 10 seconds alone may use 20 seconds of CPU time here.
     */
    private static final int TIMEOUT_SECONDS = Integer.getInteger("clu.golden.timeout", 60);
    private static final int THREADS = Math.max(1,
            Integer.getInteger("clu.golden.threads", Runtime.getRuntime().availableProcessors() / 2));
    private static final int SLOW_TIMEOUT_SECONDS = 1800;
    /**
     * A case may take this many times its time limit in wall-clock time; the limit itself is CPU
     * time of the program's thread, so that it does not depend on how many cases run at once.
     */
    private static final int WALL_FACTOR = 4;
    private static final int POLL_MILLIS = 50;
    private static final ThreadMXBean CPU = ManagementFactory.getThreadMXBean();
    /** A case is slow if the reference implementation needed at least this long for it. */
    private static final double SLOW_SECONDS = 3.0;
    /**
     * The cases that are slow on the interpreter although the reference implementation is fast:
     * they take it 30 seconds of CPU time or more, too close to the time limit when other cases
     * run at the same time.
     */
    private static final Path INTERP_SLOW = Path.of("src", "test", "resources", "golden-interp-slow.txt");

    private record Case(String name, Path dir, boolean slow) {
    }

    /**
     * A set of golden cases: a directory of the test data, the options to run it with and the
     * back end. Each back end has a pass list of its own.
     */
    private record Suite(String name, LanguageOptions options, ProgramRunner.Backend backend) {

        Suite(String name, LanguageOptions options) {
            this(name, options, ProgramRunner.Backend.INTERP);
        }

        Path dir() {
            return TestData.root().resolve(name);
        }

        /** The name of the pass list and the report, without extension. */
        String label() {
            return name + backend.suffix();
        }

        Path passList() {
            return Path.of("src", "test", "resources", label() + "-pass.txt");
        }

        /** The name of the report, without extension. */
        String reportLabel() {
            return name + backend.reportSuffix();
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

    /** The names in a list of cases: one per line, without blank lines and {@code #} comments. */
    private static Set<String> listed(Path list) throws IOException {
        Set<String> names = new TreeSet<>();
        for (String line : Files.readAllLines(list)) {
            if (!line.isBlank() && !line.startsWith("#")) {
                names.add(line.trim());
            }
        }
        return names;
    }

    /** A number from the {@code case.json} of a case. */
    static double number(Path dir, String key) throws IOException {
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
    private static String check(Case c, Suite suite, Path temp, ExecutorService executor,
            Map<String, String> timing) throws IOException {
        Path directory = Files.createDirectories(temp.resolve("case-" + c.name().replace('/', '-')));
        try {
            copyFiles(temp.resolve(DATA_COPY), directory);
            Path files = c.dir().resolve("files");
            if (Files.isDirectory(files)) {
                copyFiles(files, directory);
            }
            return runCase(c, suite, directory, executor, timing);
        } finally {
            deleteTree(directory);
        }
    }

    /**
     * The CPU time a thread has used, in nanoseconds; its wall-clock age instead if the JVM does
     * not measure CPU time per thread.
     */
    private static long cpuTime(Thread t) {
        long n = CPU.isThreadCpuTimeSupported() ? CPU.getThreadCpuTime(t.threadId()) : -1;
        return n >= 0 ? n : System.nanoTime();
    }

    /** CPU and wall-clock time of a case, as written to the report. */
    private static String seconds(long cpuNanos, long wallNanos) {
        return String.format(Locale.ROOT, "cpu %.1f s, wall %.1f s", cpuNanos / 1e9, wallNanos / 1e9);
    }

    /**
     * Runs a case in the given working directory and compares the results.
     *
     * @param timing receives the CPU and wall-clock time of the program, by case name
     */
    private static String runCase(Case c, Suite suite, Path directory, ExecutorService executor,
            Map<String, String> timing) throws IOException {
        byte[] wantOut = Files.readAllBytes(c.dir().resolve("stdout.txt"));
        byte[] wantErr = Files.readAllBytes(c.dir().resolve("stderr.txt"));
        int wantStatus = (int) number(c.dir(), "exit_status");
        Path stdinFile = c.dir().resolve("stdin.txt");
        byte[] stdin = Files.exists(stdinFile) ? Files.readAllBytes(stdinFile) : new byte[0];
        Path argsFile = c.dir().resolve("args.txt");
        List<String> arguments = Files.exists(argsFile) ? Files.readAllLines(argsFile, StandardCharsets.UTF_8)
                : List.of();
        Path cwd = directory;
        // the program's thread, its CPU time when the program started (threads are reused) and
        // the CPU time the program used, once it has ended
        AtomicReference<Thread> runner = new AtomicReference<>();
        AtomicLong cpuStart = new AtomicLong();
        AtomicLong cpuUsed = new AtomicLong(-1);
        long wallStart = System.nanoTime();
        Future<ProgramRunner.Result> future = executor.submit(() -> {
            Thread self = Thread.currentThread();
            cpuStart.set(cpuTime(self));
            runner.set(self);
            try {
                return ProgramRunner.run(SourceText.read(c.dir().resolve("src.clu")), libraryUnits(c.dir()), cwd,
                        suite.options(), stdin, arguments, suite.backend());
            } finally {
                cpuUsed.set(cpuTime(self) - cpuStart.get());
            }
        });
        long limit = TimeUnit.SECONDS.toNanos(c.slow() ? SLOW_TIMEOUT_SECONDS : TIMEOUT_SECONDS);
        long wallEnd = wallStart + WALL_FACTOR * limit;
        ProgramRunner.Result r;
        try {
            while (true) {
                try {
                    r = future.get(POLL_MILLIS, TimeUnit.MILLISECONDS);
                    timing.put(c.name(), seconds(cpuUsed.get(), System.nanoTime() - wallStart));
                    break;
                } catch (TimeoutException e) {
                    Thread t = runner.get();
                    long used = t == null ? 0 : cpuTime(t) - cpuStart.get();
                    long wall = System.nanoTime() - wallStart;
                    if (used > limit || wall > WALL_FACTOR * limit) {
                        future.cancel(true);
                        timing.put(c.name(), seconds(used, wall));
                        return "timeout";
                    }
                }
            }
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            StackTraceElement[] trace = cause.getStackTrace();
            return "crash: " + cause + (trace.length > 0 ? " at " + trace[0] : "");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "interrupted";
        }
        if (r.status() == ProgramRunner.UNSUPPORTED) {
            return "unsupported: " + firstLine(r.errText()).replace("not supported by the bytecode back end yet: ", "");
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

    /** The library units of a case that consists of several units: the files {@code lib/*.clu}. */
    private static List<SourceText> libraryUnits(Path dir) throws IOException {
        Path lib = dir.resolve("lib");
        if (!Files.isDirectory(lib)) {
            return List.of();
        }
        List<Path> files;
        try (Stream<Path> entries = Files.list(lib)) {
            files = entries.filter(f -> f.getFileName().toString().endsWith(".clu")).sorted().toList();
        }
        List<SourceText> units = new ArrayList<>();
        for (Path f : files) {
            units.add(SourceText.read(f));
        }
        return units;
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

    /** Programs that consist of several units: {@code src.clu} and the library units in {@code lib/}. */
    @Test
    void goldenUnitCases(@TempDir Path temp) throws IOException {
        Suite suite = new Suite("golden-units", LanguageOptions.DEFAULT);
        assumeTrue(Files.isDirectory(suite.dir()), "no " + suite.dir());
        run(suite, temp);
    }

    @Test
    void golden64UnitCases(@TempDir Path temp) throws IOException {
        Suite suite = new Suite("golden64-units", new LanguageOptions(64));
        assumeTrue(Files.isDirectory(suite.dir()), "no " + suite.dir());
        run(suite, temp);
    }

    // ---------------------------------------------------------------- the interpreter in debug mode

    @Test
    void goldenCasesInDebugMode(@TempDir Path temp) throws IOException {
        run(new Suite("golden", LanguageOptions.DEFAULT, ProgramRunner.Backend.INTERP_DEBUG), temp);
    }

    @Test
    void golden64CasesInDebugMode(@TempDir Path temp) throws IOException {
        Suite suite = new Suite("golden64", new LanguageOptions(64), ProgramRunner.Backend.INTERP_DEBUG);
        assumeTrue(Files.isDirectory(suite.dir()), "no " + suite.dir());
        run(suite, temp);
    }

    @Test
    void goldenUnitCasesInDebugMode(@TempDir Path temp) throws IOException {
        Suite suite = new Suite("golden-units", LanguageOptions.DEFAULT, ProgramRunner.Backend.INTERP_DEBUG);
        assumeTrue(Files.isDirectory(suite.dir()), "no " + suite.dir());
        run(suite, temp);
    }

    @Test
    void golden64UnitCasesInDebugMode(@TempDir Path temp) throws IOException {
        Suite suite = new Suite("golden64-units", new LanguageOptions(64), ProgramRunner.Backend.INTERP_DEBUG);
        assumeTrue(Files.isDirectory(suite.dir()), "no " + suite.dir());
        run(suite, temp);
    }

    // ---------------------------------------------------------------- the bytecode back end

    private static void runJvm(String name, int intBits, Path temp) throws IOException {
        runJvm(name, intBits, temp, ProgramRunner.Backend.JVM);
    }

    private static void runJvm(String name, int intBits, Path temp, ProgramRunner.Backend backend)
            throws IOException {
        Suite suite = new Suite(name, new LanguageOptions(intBits), backend);
        assumeTrue(Files.isDirectory(suite.dir()), "no " + suite.dir());
        run(suite, temp);
    }

    // Separate compilation: the same cases, with every class made from its key as if a compiled
    // class named it, and with the units compiled ahead of time.

    @Test
    void goldenCasesFromKeys(@TempDir Path temp) throws IOException {
        runJvm("golden", 32, temp, ProgramRunner.Backend.JVM_KEYS);
    }

    @Test
    void golden64SolutionCasesFromKeys(@TempDir Path temp) throws IOException {
        runJvm("golden64-solutions", 64, temp, ProgramRunner.Backend.JVM_KEYS);
    }

    @Test
    void goldenUnitCasesFromKeys(@TempDir Path temp) throws IOException {
        runJvm("golden-units", 32, temp, ProgramRunner.Backend.JVM_KEYS);
    }

    @Test
    void goldenCasesCompiled(@TempDir Path temp) throws IOException {
        runJvm("golden", 32, temp, ProgramRunner.Backend.JVM_COMPILED);
    }

    @Test
    void golden64SolutionCasesCompiled(@TempDir Path temp) throws IOException {
        runJvm("golden64-solutions", 64, temp, ProgramRunner.Backend.JVM_COMPILED);
    }

    @Test
    void goldenUnitCasesCompiled(@TempDir Path temp) throws IOException {
        runJvm("golden-units", 32, temp, ProgramRunner.Backend.JVM_COMPILED);
    }

    @Test
    void golden64UnitCasesCompiled(@TempDir Path temp) throws IOException {
        runJvm("golden64-units", 64, temp, ProgramRunner.Backend.JVM_COMPILED);
    }

    @Test
    void goldenUnitCasesWithCompiledLibraries(@TempDir Path temp) throws IOException {
        runJvm("golden-units", 32, temp, ProgramRunner.Backend.JVM_LIBRARIES);
    }

    @Test
    void golden64UnitCasesWithCompiledLibraries(@TempDir Path temp) throws IOException {
        runJvm("golden64-units", 64, temp, ProgramRunner.Backend.JVM_LIBRARIES);
    }

    // Cutting large methods: the same cases, with every statement in a method of its own.

    @Test
    void goldenCasesCutEverywhere(@TempDir Path temp) throws IOException {
        runJvm("golden", 32, temp, ProgramRunner.Backend.JVM_CUT);
    }

    @Test
    void golden64SolutionCasesCutEverywhere(@TempDir Path temp) throws IOException {
        runJvm("golden64-solutions", 64, temp, ProgramRunner.Backend.JVM_CUT);
    }

    @Test
    void goldenUnitCasesCutEverywhere(@TempDir Path temp) throws IOException {
        runJvm("golden-units", 32, temp, ProgramRunner.Backend.JVM_CUT);
    }

    @Test
    void goldenCasesOnTheJvm(@TempDir Path temp) throws IOException {
        runJvm("golden", 32, temp);
    }

    @Test
    void golden64CasesOnTheJvm(@TempDir Path temp) throws IOException {
        runJvm("golden64", 64, temp);
    }

    @Test
    void goldenSolutionCasesOnTheJvm(@TempDir Path temp) throws IOException {
        runJvm("golden-solutions", 32, temp);
    }

    @Test
    void golden64SolutionCasesOnTheJvm(@TempDir Path temp) throws IOException {
        runJvm("golden64-solutions", 64, temp);
    }

    @Test
    void goldenUnitCasesOnTheJvm(@TempDir Path temp) throws IOException {
        runJvm("golden-units", 32, temp);
    }

    @Test
    void golden64UnitCasesOnTheJvm(@TempDir Path temp) throws IOException {
        runJvm("golden64-units", 64, temp);
    }

    private static void run(Suite suite, Path temp) throws IOException {
        Path passList = suite.passList();
        // the programs read their input files from the working directory
        Path data = Files.createDirectories(temp.resolve(DATA_COPY));
        copyFiles(TestData.root().resolve("corpus").resolve("data"), data);
        boolean runSlow = Boolean.getBoolean("clu.golden.slow");
        Set<String> listed = Files.exists(passList) ? listed(passList) : new TreeSet<>();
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
        Map<String, String> timing = new ConcurrentHashMap<>();
        try {
            TreeMap<String, Future<String>> pending = new TreeMap<>();
            Set<String> interpSlow = !suite.backend().isJvm() ? listed(INTERP_SLOW) : Set.of();
            for (Case found : cases(suite.dir())) {
                Case c = interpSlow.contains(found.name()) ? new Case(found.name(), found.dir(), true) : found;
                if (c.slow() && !runSlow) {
                    skipped.add(c.name());
                    continue;
                }
                pending.put(c.name(), workers.submit(() -> check(c, suite, temp, executor, timing)));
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
            report.add(name + "\t" + result + "\t" + timing.getOrDefault(name, ""));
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
        Files.write(Path.of("target", suite.reportLabel() + "-report.txt"), report);
        System.out.println(suite.reportLabel() + " cases: " + passing.size() + " of " + results.size() + " pass, "
                + skipped.size() + " slow cases skipped, " + fresh.size() + " pass without being listed");
        if (suite.backend().isJvm()) {
            // what keeps the other cases from running on the bytecode back end, most frequent first
            Map<String, Integer> reasons = new TreeMap<>();
            results.values().stream().filter(r -> r.startsWith("unsupported: "))
                    .forEach(r -> reasons.merge(r.substring("unsupported: ".length()), 1, Integer::sum));
            reasons.entrySet().stream().sorted(Map.Entry.<String, Integer>comparingByValue().reversed()).limit(12)
                    .forEach(e -> System.out.println("  " + e.getValue() + "\t" + e.getKey()));
        }
        if (Boolean.getBoolean("clu.golden.update") && regressions.isEmpty()
                && (suite.backend() == ProgramRunner.Backend.INTERP || suite.backend() == ProgramRunner.Backend.JVM)) {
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
