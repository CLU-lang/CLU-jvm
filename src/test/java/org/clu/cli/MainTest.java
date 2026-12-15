package org.clu.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The command line with several units. */
class MainTest {

    private static final String PROGRAM = """
            step = proc () returns (int)
                return(2)
                end step
            start_up = proc ()
                po: stream := stream$primary_output()
                stream$putl(po, int$unparse(twice(step())) || " " || name())
                end start_up
            """;
    private static final String TWICE = "twice = proc (n: int) returns (int)\n    return(n * step())\n    end twice\n";
    private static final String NAME = "name = proc () returns (string)\n    return(\"lib\")\n    end name\n";

    @TempDir
    Path dir;
    private String out;
    private String err;

    @BeforeEach
    void files() throws IOException {
        Files.createDirectories(dir.resolve("lib"));
        Files.writeString(dir.resolve("prog.clu"), PROGRAM);
        Files.writeString(dir.resolve("lib/twice.clu"), TWICE);
        Files.writeString(dir.resolve("lib/name.clu"), NAME);
        Files.writeString(dir.resolve("lib/notes.txt"), "not a unit");
    }

    /** Runs the command line; {@code @} at the start of an argument stands for the directory. */
    private int run(String... args) {
        String[] actual = new String[args.length];
        for (int i = 0; i < args.length; i++) {
            actual[i] = args[i].replace("@", dir.toString() + "/");
        }
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        ByteArrayOutputStream e = new ByteArrayOutputStream();
        int status = Main.run(actual, new PrintStream(o, true, StandardCharsets.ISO_8859_1),
                new PrintStream(e, true, StandardCharsets.ISO_8859_1));
        out = o.toString(StandardCharsets.ISO_8859_1);
        err = e.toString(StandardCharsets.ISO_8859_1).replace("\r\n", "\n");
        return status;
    }

    @Test
    void aDirectoryOfLibraryUnits() {
        assertEquals(0, run("--lib", "@lib", "@prog.clu"), err);
        assertEquals("4 lib\n", out);
        assertEquals("", err);
    }

    @Test
    void libraryUnitsOneByOneAndTheProgramAmongThem() {
        assertEquals(0, run("--lib=@lib/twice.clu", "--lib", "@lib/name.clu", "@prog.clu"), err);
        assertEquals("4 lib\n", out);
        // The program is in a directory of units; a unit that is named twice counts once.
        assertEquals(0, run("--lib", "@", "--lib", "@lib", "--lib", "@lib/name.clu", "@prog.clu"), err);
        assertEquals("4 lib\n", out);
    }

    @Test
    void withoutItsLibraryUnitsTheProgramHasErrors() {
        assertEquals(1, run("@prog.clu"));
        assertTrue(err.contains("undefined name twice"), err);
    }

    @Test
    void anErrorInALibraryUnitNamesItsFile() throws IOException {
        Files.writeString(dir.resolve("lib/name.clu"), NAME.replace("\"lib\"", "7"));
        assertEquals(1, run("--check", "--lib", "@lib", "@prog.clu"));
        assertTrue(err.matches("(?s).*name\\.clu:2:\\d+: error: .*"), err);
        assertEquals("", out);
    }

    @Test
    void wrongLibraryPaths() {
        assertEquals(2, run("--lib", "@nowhere", "@prog.clu"));
        assertTrue(err.startsWith("clu: no such file: "), err);
        assertEquals(2, run("--lib", "@lib/notes.txt", "@prog.clu"));
        assertTrue(err.startsWith("clu: not a .clu or .spc file: "), err);
        assertEquals(2, run("--lib"));
        assertTrue(err.startsWith("usage: "), err);
    }

    @Test
    void interfacesCanBeWrittenAndUsedForChecking() throws IOException {
        assertEquals(0, run("--interface", "@lib/twice.clu", "--lib", "@prog.clu", "--lib=@lib/name.clu"), err);
        assertTrue(out.startsWith("% CLU interface 1\n% int-bits: 32\n% interface-hash: sha256:"), out);
        assertTrue(out.endsWith("\ntwice = proc (n: int) returns (int)\n    end twice\n"), out);
        Files.createDirectories(dir.resolve("spc"));
        Files.writeString(dir.resolve("spc/twice.spc"), out);

        assertEquals(0, run("--check", "--lib", "@spc", "--lib", "@lib/name.clu", "@prog.clu"), err);
        assertEquals(1, run("--lib", "@spc", "--lib", "@lib/name.clu", "@prog.clu"));
        assertEquals("clu: no implementation for: twice\n", err);
        assertEquals("", out);
        // With the implementation, the interface is only compared with it.
        assertEquals(0, run("--lib", "@spc", "--lib", "@lib", "@prog.clu"), err);
        assertEquals("4 lib\n", out);
        assertEquals(1, run("--int-bits=64", "--check", "--lib", "@spc", "--lib", "@lib", "@prog.clu"));
        assertTrue(err.contains("twice.spc:2:1: error: this interface is for a 32-bit int"), err);
    }

    @Test
    void unitsCompiledAheadOfTime() {
        // The library units use step of the program, so they are compiled with its source.
        assertEquals(0, run("--compile", "@libs", "--lib", "@prog.clu", "@lib/twice.clu", "@lib/name.clu"), err);
        assertEquals("", err);
        assertEquals(0, run("--backend=jvm", "--lib", "@libs", "@prog.clu"), err);
        assertEquals("4 lib\n", out);
        assertEquals(0, run("--lib", "@libs", "@prog.clu"), err);
        assertEquals("4 lib\n", out);
        // The interpreter runs the sources of the compiled units.
        assertEquals(0, run("--backend=interp", "--lib", "@libs", "@prog.clu"), err);
        assertEquals("4 lib\n", out);
        assertEquals(0, run("--check", "--lib", "@libs", "@prog.clu"), err);
        assertEquals("", out);

        assertEquals(0, run("--compile", "@prog.jar", "@prog.clu", "@lib/twice.clu", "@lib/name.clu"), err);
        assertEquals(0, run("--backend=jvm", "@prog.jar"), err);
        assertEquals("4 lib\n", out);
        assertEquals(1, run("--backend=jvm", "--int-bits=64", "@prog.jar"));
        assertTrue(err.startsWith("clu: the unit "), err);
        assertTrue(err.contains(" was compiled for a 32-bit int, but the program uses a 64-bit int"), err);
    }

    @Test
    void compilingNeedsUnitsAndAPlaceForThem() {
        assertEquals(2, run("--compile", "@out"));
        assertTrue(err.startsWith("usage: "), err);
        assertEquals(2, run("--compile", "@out", "--check", "@prog.clu"));
        // A directory with other files is not replaced.
        assertEquals(1, run("--compile", "@lib", "@lib/name.clu"));
        assertTrue(err.contains("the directory is not empty and holds no compiled units"), err);
        assertTrue(Files.exists(dir.resolve("lib/notes.txt")));
        // A unit with errors is reported and not written.
        assertEquals(1, run("--compile", "@out", "@lib/twice.clu"));
        assertTrue(err.contains("undefined name step"), err);
        assertTrue(!Files.exists(dir.resolve("out")));
    }

    @Test
    void anInterfaceNeedsAUnitWithoutErrors() {
        assertEquals(1, run("--interface", "@lib/twice.clu"));
        assertTrue(err.contains("undefined name step"), err);
        assertEquals("", out);
        assertEquals(2, run("--interface", "@lib/twice.clu", "@prog.clu"));
        assertEquals(2, run("--check", "--interface", "@lib/twice.clu"));
    }
}
