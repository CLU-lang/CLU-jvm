package org.clu.jvm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import java.util.stream.Stream;

import org.clu.LanguageOptions;
import org.clu.diag.Diagnostic;
import org.clu.parse.ParseResult;
import org.clu.parse.Parser;
import org.clu.rt.World;
import org.clu.sema.Analysis;
import org.clu.sema.Library;
import org.clu.sema.Program;
import org.clu.sema.Sema;
import org.clu.sema.Symbol;
import org.clu.source.SourceResolver;
import org.clu.source.SourceText;
import org.clu.testing.TestData;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The library modules written in CLU as the build compiles them: the front of the library, made
 * of their interfaces, and their classes.
 */
class BundledLibraryTest {

    private static final LanguageOptions OPTIONS = LanguageOptions.DEFAULT;

    @Test
    void theBuildCompiledTheLibraryAsItIsNow() {
        assertTrue(Library.isBundled(), "the build has not compiled the library as it is now; run mvn process-classes");
        for (int bits : new int[] { 32, 64 }) {
            BundledLibrary b = BundledLibrary.forWidth(bits);
            assertNotNull(b, bits + "-bit classes");
            assertTrue(b.size() > 100, bits + "-bit classes: " + b.size());
        }
        assertNotSame(Library.get(), Library.front());
        assertTrue(Library.get().hasBodies());
        assertFalse(Library.front().hasBodies());
    }

    @Test
    void theFrontHasTheModulesOfTheFullLibraryWithTheHeadingsTheyExport() {
        List<Analysis> full = Library.get().sources();
        List<Analysis> front = Library.front().sources();
        assertEquals(full.size(), front.size());
        for (int i = 0; i < full.size(); i++) {
            assertEquals(headings(full.get(i)), headings(front.get(i)), full.get(i).parse().source().name());
            for (Symbol.Routine r : front.get(i).routines()) {
                assertTrue(r.isSpecification(), r.name());
            }
        }
    }

    private static TreeSet<String> headings(Analysis a) {
        TreeSet<String> set = new TreeSet<>();
        for (Symbol.Cluster c : a.clusters()) {
            set.add(c.name() + " " + c.params());
        }
        for (Symbol.Routine r : a.routines()) {
            if (r.owner() != null && !r.owner().exports(r.name())) {
                continue; // an interface has the operations a cluster exports
            }
            set.add((r.owner() == null ? "" : r.owner().name() + "$") + r.name() + " " + r.params() + " "
                    + r.signature());
        }
        return set;
    }

    /**
     * A program is checked against the front of the library on the JVM and against the full
     * library by the interpreter: both must find the same problems, with the same messages.
     */
    @Test
    void programsHaveTheSameDiagnosticsWithEitherFormOfTheLibrary() throws IOException {
        List<Path> files = new ArrayList<>();
        try (Stream<Path> s = Files.walk(TestData.root().resolve("reject"))) {
            s.filter(p -> p.toString().endsWith(".clu")).sorted().forEach(files::add);
        }
        files.addAll(TestData.corpusSources());
        files.addAll(TestData.goldenSources());
        int withErrors = 0;
        for (Path file : files) {
            SourceText text = new SourceText(file.toString(), Files.readString(file, StandardCharsets.ISO_8859_1));
            List<String> full = diagnostics(text, Library.get());
            assertEquals(full, diagnostics(text, Library.front()), file.toString());
            if (!full.isEmpty()) {
                withErrors++;
            }
        }
        assertTrue(files.size() > 400, "files: " + files.size());
        assertTrue(withErrors > 80, "files with diagnostics: " + withErrors);
    }

    private static List<String> diagnostics(SourceText text, Library library) {
        ParseResult parse = Parser.parse(text, OPTIONS);
        Program p = Sema.analyze(List.of(new Sema.Unit(parse, Sema.Role.PROGRAM)), OPTIONS, SourceResolver.FILES,
                library);
        List<String> list = new ArrayList<>();
        for (Analysis a : p.units()) {
            for (Diagnostic d : a.parse().diagnostics()) {
                list.add(d.format(a.parse().source()));
            }
            for (Diagnostic d : a.diagnostics()) {
                list.add(d.format(a.parse().source()));
            }
        }
        return list;
    }

    @Test
    void aProgramTakesTheClassesOfTheLibraryWithoutAnalyzingItsSources() {
        String program = """
                start_up = proc ()
                    po: stream := stream$primary_output()
                    two: bigint := bigint$i2bi(2)
                    stream$putl(po, bigint$unparse(bigint$power(two, bigint$i2bi(100))))
                    stream$putl(po, int$unparse(isqrt(1000000)))
                    end start_up
                """;
        for (int bits : new int[] { 32, 64 }) {
            Run r = run(program, new LanguageOptions(bits));
            assertEquals("1267650600228229401496703205376\n1000\n", r.out(), bits + "-bit");
            assertEquals(0, r.fullAnalyses(), bits + "-bit");
        }
    }

    @Test
    void anInstanceForTheTypesOfAProgramIsGeneratedFromTheSourcesOfTheLibrary() {
        String program = """
                point = record[x, y: int]

                by_x = proc (a, b: point) returns (bool)
                    return (a.x < b.x)
                    end by_x

                start_up = proc ()
                    po: stream := stream$primary_output()
                    ps: array[point] := array[point]$[point${x: 3, y: 1}, point${x: 1, y: 2}, point${x: 2, y: 3}]
                    quicksort[point](ps, array[point]$low(ps), array[point]$high(ps), by_x)
                    for p: point in array[point]$elements(ps) do
                        stream$putl(po, int$unparse(p.x) || "," || int$unparse(p.y))
                        end
                    end start_up
                """;
        for (int bits : new int[] { 32, 64 }) {
            Run r = run(program, new LanguageOptions(bits));
            assertEquals("1,2\n2,3\n3,1\n", r.out(), bits + "-bit");
            assertEquals(1, r.fullAnalyses(), bits + "-bit");
        }
    }

    private record Run(String out, int fullAnalyses) {
    }

    private static Run run(String program, LanguageOptions options) {
        SourceText text = new SourceText("prog.clu", program);
        Units.Linked linked = Units.link(List.of(new Sema.Unit(Parser.parse(text, options), Sema.Role.PROGRAM)),
                List.of(), options, SourceResolver.FILES, Library.front());
        assertTrue(linked.problems().isEmpty(), linked.problems().toString());
        assertFalse(linked.front().hasErrors());
        AtomicInteger analyses = new AtomicInteger();
        Supplier<Program> full = () -> {
            analyses.incrementAndGet();
            return linked.full().get();
        };
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        World world = new World(new ByteArrayInputStream(new byte[0]), out, new ByteArrayOutputStream(),
                Path.of(""), List.of());
        int status = JvmProgram.run(linked.front(), full, linked.classPath(), world,
                JvmProgram.Options.of(options).withVerify(true));
        assertEquals(0, status);
        return new Run(out.toString(StandardCharsets.ISO_8859_1), analyses.get());
    }

    @Test
    void compiledUnitsLeaveTheClassesOfTheLibraryToTheLibrary(@TempDir Path dir) throws IOException {
        String unit = """
                big_square = proc (n: int) returns (string)
                    b: bigint := bigint$i2bi(n)
                    return (bigint$unparse(b * b))
                    end big_square
                """;
        ParseResult parse = Parser.parse(new SourceText("square.clu", unit), OPTIONS);
        Path out = dir.resolve("out");
        Units.Compiled c = Units.compile(List.of(parse), List.of(), List.of(), OPTIONS, SourceResolver.FILES, out);
        assertTrue(c.problems().isEmpty(), c.problems().toString());
        BundledLibrary library = BundledLibrary.forWidth(32);
        List<String> classes = new ArrayList<>();
        try (Stream<Path> s = Files.walk(out.resolve("clu"))) {
            s.filter(p -> p.toString().endsWith(".class")).forEach(p -> {
                String name = out.relativize(p).toString().replace('\\', '/').replace('/', '.');
                classes.add(name.substring(0, name.length() - ".class".length()));
            });
        }
        assertFalse(classes.isEmpty());
        for (String name : classes) {
            assertFalse(library.has(name), name + " is a class of the library");
        }
        assertTrue(classes.stream().anyMatch(n -> n.contains("big_square")), classes.toString());
    }
}
