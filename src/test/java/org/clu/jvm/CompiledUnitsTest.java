package org.clu.jvm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.clu.LanguageOptions;
import org.clu.parse.ParseResult;
import org.clu.parse.Parser;
import org.clu.rt.World;
import org.clu.sema.Program;
import org.clu.sema.Sema;
import org.clu.source.SourceResolver;
import org.clu.source.SourceText;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Units compiled ahead of time: when their sources are needed, and how linking finds units that do not fit. */
class CompiledUnitsTest {

    private static final LanguageOptions BITS32 = new LanguageOptions(32);

    /** A library unit: a procedure, a parameterized cluster and an iterator. */
    private static final String LIB = """
            greet = proc (who: string) returns (string)
                return ("hello " || who)
                end greet

            box = cluster [t: type] is make, get
                rep = record[value: t]
                make = proc (v: t) returns (cvt)
                    return (rep${value: v})
                    end make
                get = proc (b: cvt) returns (t)
                    return (b.value)
                    end get
                end box

            upto = iter (n: int) yields (int)
                for i: int in int$from_to(1, n) do
                    yield (i)
                    end
                end upto
            """;

    @TempDir
    Path dir;

    private Path write(String name, String text) throws IOException {
        Path file = dir.resolve(name);
        Files.createDirectories(file.getParent());
        Files.writeString(file, text, StandardCharsets.ISO_8859_1);
        return file;
    }

    private static ParseResult parse(Path file, LanguageOptions options) throws IOException {
        return Parser.parse(SourceText.read(file), options);
    }

    /** Compiles units into a directory or jar and fails if they do not compile. */
    private Path compile(String out, LanguageOptions options, List<Path> sets, Path... files) throws IOException {
        List<ParseResult> sources = new ArrayList<>();
        for (Path f : files) {
            sources.add(parse(f, options));
        }
        List<CompiledSet> open = new ArrayList<>();
        try {
            for (Path s : sets) {
                open.add(CompiledSet.open(s));
            }
            Units.Compiled c = Units.compile(sources, List.of(), open, options, SourceResolver.FILES, dir.resolve(out));
            assertEquals(List.of(), c.problems());
            assertTrue(!c.program().hasErrors());
        } finally {
            for (CompiledSet s : open) {
                s.close();
            }
        }
        return dir.resolve(out);
    }

    /** The output of a run, and how often the sources of the compiled units were analyzed. */
    private record Run(String out, List<String> problems, int sourcesAnalyzed) {
    }

    private Run run(Path program, LanguageOptions options, Path... sets) throws IOException {
        List<Sema.Unit> sources = new ArrayList<>();
        if (program != null) {
            sources.add(new Sema.Unit(parse(program, options), Sema.Role.PROGRAM));
        }
        List<CompiledSet> open = new ArrayList<>();
        try {
            for (Path s : sets) {
                open.add(CompiledSet.open(s));
            }
            Units.Linked linked = Units.link(sources, open, options, SourceResolver.FILES);
            if (!linked.problems().isEmpty()) {
                return new Run("", linked.problems(), 0);
            }
            assertTrue(!linked.front().hasErrors());
            AtomicInteger analyzed = new AtomicInteger();
            Supplier<Program> full = () -> {
                analyzed.incrementAndGet();
                return linked.full().get();
            };
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            World world = new World(new ByteArrayInputStream(new byte[0]), out, out, dir, List.of());
            int status = JvmProgram.run(linked.front(), full, linked.classPath(), world,
                    JvmProgram.Options.of(options).withVerify(true));
            assertEquals(0, status, out.toString(StandardCharsets.ISO_8859_1));
            return new Run(out.toString(StandardCharsets.ISO_8859_1), List.of(), analyzed.get());
        } finally {
            for (CompiledSet s : open) {
                s.close();
            }
        }
    }

    @Test
    void sourcesAreAnalyzedOnlyForClassesTheCompiledUnitsLack() throws IOException {
        Path lib = compile("lib", BITS32, List.of(), write("src/lib.clu", LIB));
        // Everything this program needs of the library is compiled.
        Path plain = write("plain.clu", """
                start_up = proc ()
                    stream$putl(stream$primary_output(), greet("world"))
                    end start_up
                """);
        Run r = run(plain, BITS32, lib);
        assertEquals("hello world\n", r.out());
        assertEquals(0, r.sourcesAnalyzed());
        // box[thing] and a copy of upto for the body of the loop are made from the source of the library.
        Path typed = write("typed.clu", """
                thing = cluster is make, name
                    rep = string
                    make = proc (s: string) returns (cvt)
                        return (s)
                        end make
                    name = proc (t: cvt) returns (string)
                        return (t)
                        end name
                    end thing

                start_up = proc ()
                    po: stream := stream$primary_output()
                    b: box[thing] := box[thing]$make(thing$make("boxed"))
                    stream$puts(po, thing$name(box[thing]$get(b)))
                    for i: int in upto(3) do
                        stream$puts(po, " " || int$unparse(i))
                        end
                    stream$putl(po, "")
                    end start_up
                """);
        r = run(typed, BITS32, lib);
        assertEquals("boxed 1 2 3\n", r.out());
        assertEquals(1, r.sourcesAnalyzed());
        // Compiled with its program, the loop body and the instance are compiled with the program.
        Path all = compile("all.jar", BITS32, List.of(), dir.resolve("src/lib.clu"), typed);
        r = run(null, BITS32, all);
        assertEquals("boxed 1 2 3\n", r.out());
        assertEquals(0, r.sourcesAnalyzed());
    }

    @Test
    void linkingFindsUnitsThatDoNotFit() throws IOException {
        Path lib = compile("lib", BITS32, List.of(), write("src/lib.clu", LIB));
        Path prog = write("prog.clu", """
                start_up = proc ()
                    stream$putl(stream$primary_output(), greet("you"))
                    end start_up
                """);
        Path compiled = compile("prog.jar", BITS32, List.of(lib), prog);
        assertEquals("hello you\n", run(null, BITS32, compiled, lib).out());

        // The program was compiled with the library, which is not there.
        Run r = run(null, BITS32, compiled);
        assertEquals(List.of("the unit prog in " + compiled
                + " was compiled with the unit lib, which the program does not have"), r.problems());

        // The interface of the library changed since.
        Path changed = compile("changed", BITS32, List.of(), write("src-new/lib.clu", LIB.replace(
                "greet = proc (who: string) returns (string)", "greet = proc (who: string) returns (string) signals (empty)")));
        r = run(null, BITS32, compiled, changed);
        assertEquals(List.of("the unit prog in " + compiled + " was compiled with another interface of the unit lib ("
                + changed + "); compile prog again"), r.problems());

        // A body that changes and an interface that does not are fine.
        Path body = compile("body", BITS32, List.of(), write("src-body/lib.clu", LIB.replace("\"hello \"", "\"hi \"")));
        assertEquals("hi you\n", run(null, BITS32, compiled, body).out());

        // Another width of int.
        Path wide = compile("wide", new LanguageOptions(64), List.of(), write("src-wide/lib.clu", LIB));
        r = run(prog, BITS32, wide);
        assertEquals(List.of("the unit lib in " + wide
                + " was compiled for a 64-bit int, but the program uses a 32-bit int"), r.problems());

        // Two units with one name.
        r = run(prog, BITS32, lib, body);
        assertEquals(List.of("two units named lib: in " + body + " and in " + lib), r.problems());
        r = run(write("lib.clu", "start_up = proc ()\n    end start_up\n"), BITS32, lib);
        assertTrue(r.problems().get(0).startsWith("two units named lib: in " + lib + " and in "), r.problems().toString());

        // Two programs.
        r = run(write("other.clu", "start_up = proc ()\n    end start_up\n"), BITS32, compiled, lib);
        assertEquals(List.of("more than one program: the unit prog in " + compiled + " defines start_up too"),
                r.problems());
    }

    @Test
    void unitsOfAnotherVersionAreRejected() throws IOException {
        Path lib = compile("lib", BITS32, List.of(), write("src/lib.clu", LIB));
        Path props = lib.resolve("META-INF/clu/lib/unit.properties");
        Files.writeString(props, Files.readString(props).replaceAll("(?m)^abi=.*$", "abi=code0-lib0"));
        Run r = run(write("prog.clu", "start_up = proc ()\n    end start_up\n"), BITS32, lib);
        assertEquals(List.of("the unit lib in " + lib + " was compiled by another version of this implementation;"
                + " compile it again"), r.problems());
    }

    @Test
    void aCompiledSetKeepsTheSourceAndItsIncludeFiles() throws IOException {
        write("src/sizes.equ", "size = 3\n");
        Path unit = write("src/table.clu", """
                # include "sizes"
                limit = proc () returns (int)
                    return (size * 2)
                    end limit

                count = proc [t: type] (a: array[t]) returns (int)
                    return (array[t]$size(a) + size)
                    end count
                """);
        Path lib = compile("lib", BITS32, List.of(), unit);
        try (CompiledSet set = CompiledSet.open(lib)) {
            CompiledUnit cu = set.units().get(0);
            assertEquals("table", cu.name());
            assertEquals(Files.readString(unit), cu.source().text());
            assertEquals("size = 3\n", cu.include("sizes").text());
            assertTrue(cu.interfaceText().text().contains("limit = proc () returns (int)"));
            assertEquals(Units.abi(), cu.abi());
            assertEquals(32, cu.intBits());
        }
        // The include file is not needed any more: count[bool] is made from the stored source,
        // which finds the stored copy.
        Files.delete(dir.resolve("src/sizes.equ"));
        Path prog = write("prog.clu", """
                start_up = proc ()
                    po: stream := stream$primary_output()
                    stream$putl(po, int$unparse(limit()) || " " || int$unparse(count[bool](array[bool]$[true])))
                    end start_up
                """);
        Run r = run(prog, BITS32, lib);
        assertEquals("6 4\n", r.out());
        assertEquals(1, r.sourcesAnalyzed());
    }
}
