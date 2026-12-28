package org.clu.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import org.clu.LanguageOptions;
import org.clu.ast.Name;
import org.clu.ast.Stmt;
import org.clu.ast.TypeSpec;
import org.clu.ast.Walker;
import org.clu.interp.ProgramRunnerAccess;
import org.clu.sema.Analysis;
import org.clu.sema.Symbol;
import org.clu.source.SourceText;
import org.clu.testing.TestData;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Renaming over a sample of the golden sources, checked by running the programs.
 *
 * <p>Every n-th declaration of the main units is renamed to a fresh name. The rename must succeed,
 * unless the symbol cannot be renamed by design ({@code start_up}, {@code rep}, operations used
 * through operators or selectors), and the renamed program must print the same as the original
 * when the interpreter runs it. A smaller sample renames to the name of another symbol of the
 * same unit: then the rename must be refused, or the program must still print the same. The
 * rename of an operation that a where clause requires may be refused by the check, since the
 * other types passed for the parameter keep the old name.
 *
 * <p>Every n-th field or tag name in a type of the main units is renamed as well, and so is
 * every when arm that catches only exits. A field rename may be refused when the type is
 * written more than once, or by the check; the refusals are counted and printed.
 *
 * <p>The check does not trust the server's own check: it compares what the programs do.
 */
class RenameCorpusTest {

    /** Every n-th declaration is renamed to a fresh name. */
    private static final int STEP = 6;
    /** Every n-th of those is also renamed to the name of another symbol. */
    private static final int CLASH_STEP = 3;
    /** Cases that took the reference implementation longer are left out. */
    private static final double MAX_SECONDS = 0.3;
    private static final int TIMEOUT_SECONDS = 60;

    @TempDir
    Path temp;

    /** Every n-th field or tag name in a type is renamed. */
    private static final int FIELD_STEP = 3;

    /** What is renamed: a declared name, a field or tag, or an exit with its when arm. */
    private enum Kind {
        NAME, FIELD, EXIT
    }

    private record Rename(String newName, int offset, boolean clash, Kind kind) {
        Rename(String newName, int offset, boolean clash) {
            this(newName, offset, clash, Kind.NAME);
        }
    }

    private record Job(LspTesting.Source source, String text, List<Rename> renames) {
    }

    @Test
    void renamedProgramsPrintTheSame() throws Exception {
        List<Job> jobs = new ArrayList<>();
        int[] counter = { 0, 0, 0, 0 };
        for (LspTesting.Source s : LspTesting.goldenSources()) {
            Path dir = s.file().getParent();
            if (Files.isDirectory(dir.resolve("files")) || seconds(dir) > MAX_SECONDS) {
                continue;
            }
            String text = LspTesting.read(s.file());
            Workspace w = LspTesting.open(s, text);
            Analysis a = w.result(Uris.uri(s.file())).main();
            List<Name> declarations = new ArrayList<>();
            Walker.walk(a.parse().unit(), n -> {
                if (n instanceof Name name && name.span().length() > 0) {
                    Symbol sym = a.symbol(name);
                    if (sym != null && sym.declaration() == name) {
                        declarations.add(name);
                    }
                }
            });
            declarations.sort(Comparator.comparingInt(n -> n.span().start()));
            List<Rename> renames = new ArrayList<>();
            for (int i = 0; i < declarations.size(); i++) {
                if (counter[0]++ % STEP != 0) {
                    continue;
                }
                Name n = declarations.get(i);
                String fresh = "zq_" + counter[0];
                if (!text.toLowerCase(Locale.ROOT).contains(fresh)) {
                    renames.add(new Rename(fresh, n.span().start(), false));
                }
                if (counter[1]++ % CLASH_STEP == 0) {
                    for (int j = 1; j < declarations.size(); j++) {
                        Name other = declarations.get((i + j) % declarations.size());
                        if (!other.text().equals(n.text())) {
                            renames.add(new Rename(other.text(), n.span().start(), true));
                            break;
                        }
                    }
                }
            }
            labels(a, text, counter, renames);
            if (!renames.isEmpty()) {
                jobs.add(new Job(s, text, renames));
            }
        }

        Map<String, Integer> outcomes = Collections.synchronizedMap(new TreeMap<>());
        List<String> failures = Collections.synchronizedList(new ArrayList<>());
        AtomicInteger renamed = new AtomicInteger();
        int threads = Math.max(1, Runtime.getRuntime().availableProcessors() / 2);
        ForkJoinPool pool = new ForkJoinPool(threads);
        ExecutorService runner = Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(null, r, "clu-rename-run", 512L << 20);
            t.setDaemon(true);
            return t;
        });
        try {
            pool.submit(() -> jobs.parallelStream().forEach(job -> check(job, outcomes, failures, renamed, runner)))
                    .get();
        } finally {
            pool.shutdown();
            runner.shutdownNow();
        }
        System.out.println("rename corpus: " + jobs.size() + " programs, " + renamed.get() + " renames run; outcomes "
                + outcomes);
        checkRefusals.stream().sorted().limit(20).forEach(x -> System.out.println("  refused by the check: " + x));
        assertTrue(renamed.get() > 100, "too few renames were run: " + renamed.get());
        assertEquals(List.of(), failures.subList(0, Math.min(30, failures.size())), failures.size() + " failures");
    }

    private final List<String> checkRefusals = Collections.synchronizedList(new ArrayList<>());

    /**
     * The fields and tags (every n-th, to a fresh name, and every third of those also to another
     * field of the same type) and the when arms that catch only exits, of the main unit.
     */
    private static void labels(Analysis a, String text, int[] counter, List<Rename> renames) {
        List<List<Name>> types = new ArrayList<>();
        List<Name> arms = new ArrayList<>();
        Walker.walk(a.parse().unit(), n -> {
            switch (n) {
                case TypeSpec.Selector s -> types.add(names(s.fields()));
                case TypeSpec.NamedSelector s -> types.add(names(s.fields()));
                case Stmt.Except x -> x.handlers().forEach(h -> h.names().forEach(name -> {
                    List<Object> sources = a.exceptionSources(name);
                    if (!sources.isEmpty() && sources.stream().allMatch(o -> o instanceof Stmt.Exit)) {
                        arms.add(name);
                    }
                }));
                default -> {
                }
            }
        });
        for (List<Name> fields : types) {
            for (Name f : fields) {
                if (counter[2]++ % FIELD_STEP != 0) {
                    continue;
                }
                String fresh = "zf_" + counter[2];
                if (!text.toLowerCase(Locale.ROOT).contains(fresh)) {
                    renames.add(new Rename(fresh, f.span().start(), false, Kind.FIELD));
                }
                if (counter[3]++ % CLASH_STEP == 0) {
                    fields.stream().filter(o -> !o.text().equals(f.text())).findFirst()
                            .ifPresent(o -> renames.add(new Rename(o.text(), f.span().start(), true, Kind.FIELD)));
                }
            }
        }
        for (Name arm : arms) {
            String fresh = "zx_" + counter[2]++;
            if (!text.toLowerCase(Locale.ROOT).contains(fresh)) {
                renames.add(new Rename(fresh, arm.span().start(), false, Kind.EXIT));
            }
        }
    }

    private static List<Name> names(List<TypeSpec.FieldSpec> fields) {
        List<Name> names = new ArrayList<>();
        fields.forEach(f -> names.addAll(f.names()));
        return names;
    }

    private void check(Job job, Map<String, Integer> outcomes, List<String> failures, AtomicInteger renamed,
            ExecutorService runner) {
        LspTesting.Source s = job.source();
        Path cwd;
        try {
            cwd = Files.createTempDirectory(temp, "case");
            copy(TestData.root().resolve("corpus").resolve("data"), cwd);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        Map<Path, String> originals = files(s, job.text());
        Output before = run(s, originals, cwd, runner);
        if (before == null) {
            outcomes.merge("original did not finish", 1, Integer::sum);
            return;
        }
        for (Rename r : job.renames()) {
            Workspace w = LspTesting.open(s, job.text());
            Features f = new Features(w);
            String uri = Uris.uri(s.file());
            LineMap lines = w.documents().get(uri).lines();
            String place = s.name() + ":" + (lines.line(r.offset()) + 1) + " "
                    + job.text().substring(r.offset(), job.text().indexOf('\n', r.offset()) < 0 ? job.text().length()
                            : Math.min(job.text().indexOf('\n', r.offset()), r.offset() + 40))
                    + " -> " + r.newName();
            Map<?, ?> edit;
            try {
                edit = (Map<?, ?>) f.request("textDocument/rename", Json.object("textDocument", Json.object("uri", uri),
                        "position", lines.position(r.offset()), "newName", r.newName()));
            } catch (Server.ResponseError e) {
                String why = e.getMessage();
                if (r.kind() == Kind.FIELD && !r.clash()
                        && (why.contains("more than one place") || why.contains("not written in this program"))) {
                    outcomes.merge("field refused by design", 1, Integer::sum);
                } else if (r.kind() == Kind.FIELD && !r.clash() && why.startsWith("after the rename")) {
                    outcomes.merge("field refused by the check", 1, Integer::sum);
                    checkRefusals.add(place + ": " + why);
                } else if (r.kind() == Kind.NAME && !r.clash() && why.startsWith("after the rename")
                        && why.matches("(?s).*has no operation \\w+, which .* requires.*")) {
                    // An operation that a where clause of a generic routine or cluster requires:
                    // the other types that the program passes for the parameter keep the old name.
                    outcomes.merge("operation required by a where clause, refused by the check", 1, Integer::sum);
                    checkRefusals.add(place + ": " + why);
                } else if (r.clash()) {
                    outcomes.merge("clash refused", 1, Integer::sum);
                } else if (why.contains("start_up") || why.contains("rep cannot") || why.contains("operator or selector")) {
                    outcomes.merge("refused by design", 1, Integer::sum);
                } else {
                    outcomes.merge("refused", 1, Integer::sum);
                    failures.add(place + ": refused: " + why);
                }
                continue;
            }
            Map<Path, String> texts = new LinkedHashMap<>(originals);
            for (Map.Entry<?, ?> e : ((Map<?, ?>) edit.get("changes")).entrySet()) {
                Path p = Uris.path((String) e.getKey());
                String old = texts.get(p);
                if (old == null) {
                    failures.add(place + ": edit of a file outside the program: " + p);
                    old = "";
                }
                texts.put(p, apply(old, (List<?>) e.getValue()));
            }
            renamed.incrementAndGet();
            Output after = run(s, texts, cwd, runner);
            if (before.equals(after)) {
                String kind = r.kind() == Kind.NAME ? "" : r.kind().name().toLowerCase(Locale.ROOT) + " ";
                outcomes.merge(kind + (r.clash() ? "clash renamed, same output" : "renamed, same output"), 1,
                        Integer::sum);
            } else {
                outcomes.merge("different output", 1, Integer::sum);
                failures.add(place + ": the renamed program prints something else: "
                        + (after == null ? "it did not finish" : after.describe(before)));
            }
        }
    }

    /** The files of a source's program: the source, then its library units. */
    private static Map<Path, String> files(LspTesting.Source s, String text) {
        Map<Path, String> files = new LinkedHashMap<>();
        files.put(s.file(), text);
        for (Path lib : s.libraries()) {
            try (Stream<Path> entries = Files.list(lib)) {
                for (Path p : entries.filter(f -> f.getFileName().toString().endsWith(".clu")).sorted().toList()) {
                    files.put(p, LspTesting.read(p));
                }
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        return files;
    }

    private static String apply(String text, List<?> edits) {
        LineMap lines = new LineMap(text);
        List<int[]> ranges = new ArrayList<>();
        List<String> news = new ArrayList<>();
        for (Object o : edits) {
            Map<?, ?> e = (Map<?, ?>) o;
            Map<?, ?> range = (Map<?, ?>) e.get("range");
            ranges.add(new int[] { lines.offset((Map<?, ?>) range.get("start")),
                    lines.offset((Map<?, ?>) range.get("end")), news.size() });
            news.add((String) e.get("newText"));
        }
        ranges.sort(Comparator.comparingInt((int[] x) -> x[0]).reversed());
        StringBuilder b = new StringBuilder(text);
        for (int[] r : ranges) {
            b.replace(r[0], r[1], news.get(r[2]));
        }
        return b.toString();
    }

    /** What a program did. */
    private record Output(int status, byte[] out, byte[] err) {
        @Override
        public boolean equals(Object o) {
            return o instanceof Output x && x.status == status && Arrays.equals(x.out, out) && Arrays.equals(x.err, err);
        }

        @Override
        public int hashCode() {
            return Arrays.hashCode(out);
        }

        String describe(Output expected) {
            if (status != expected.status()) {
                return "status " + status + " instead of " + expected.status() + ": "
                        + new String(err, StandardCharsets.ISO_8859_1).lines().findFirst().orElse("");
            }
            return Arrays.equals(out, expected.out()) ? "standard error differs" : "standard output differs";
        }
    }

    /** Runs a program with the interpreter; {@code null} if it did not finish in time. */
    private static Output run(LspTesting.Source s, Map<Path, String> texts, Path cwd, ExecutorService runner) {
        Path dir = s.file().getParent();
        try {
            Path stdinFile = dir.resolve("stdin.txt");
            byte[] stdin = Files.exists(stdinFile) ? Files.readAllBytes(stdinFile) : new byte[0];
            Path argsFile = dir.resolve("args.txt");
            List<String> arguments = Files.exists(argsFile) ? Files.readAllLines(argsFile, StandardCharsets.UTF_8)
                    : List.of();
            List<SourceText> sources = new ArrayList<>();
            for (Map.Entry<Path, String> e : texts.entrySet()) {
                sources.add(new SourceText(e.getKey().toString(), e.getValue()));
            }
            Future<Output> f = runner.submit(() -> {
                var r = ProgramRunnerAccess.run(sources.get(0), sources.subList(1, sources.size()), cwd,
                        new LanguageOptions(s.intBits()), stdin, arguments);
                return new Output(r.status(), r.out(), r.err());
            });
            try {
                return f.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
            } catch (java.util.concurrent.TimeoutException e) {
                f.cancel(true);
                return null;
            }
        } catch (Exception e) {
            throw new RuntimeException(s.name() + ": " + e, e);
        }
    }

    private static double seconds(Path dir) {
        try {
            for (String line : Files.readAllLines(dir.resolve("case.json"))) {
                String t = line.trim();
                if (t.startsWith("\"seconds\":")) {
                    return Double.parseDouble(t.substring(t.indexOf(':') + 1).replace(",", "").trim());
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return 0;
    }

    private static void copy(Path from, Path to) throws IOException {
        if (!Files.isDirectory(from)) {
            return;
        }
        try (Stream<Path> files = Files.walk(from)) {
            for (Path p : files.toList()) {
                Path target = to.resolve(from.relativize(p).toString());
                if (Files.isDirectory(p)) {
                    Files.createDirectories(target);
                } else {
                    Files.copy(p, target);
                }
            }
        }
    }
}
