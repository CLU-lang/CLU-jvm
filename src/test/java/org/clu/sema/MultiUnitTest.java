package org.clu.sema;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.clu.LanguageOptions;
import org.clu.diag.Diagnostic;
import org.clu.parse.ParseResult;
import org.clu.parse.Parser;
import org.clu.source.SourceResolver;
import org.clu.source.SourceText;
import org.junit.jupiter.api.Test;

/** Several compilation units that are analyzed together. */
class MultiUnitTest {

    private static final String PROGRAM = "prog.clu";

    /** Analyzes units given as name and text; the unit named {@code prog.clu} is the program. */
    private static Program analyze(String... namesAndTexts) {
        List<Sema.Unit> units = new ArrayList<>();
        for (int i = 0; i < namesAndTexts.length; i += 2) {
            ParseResult parse = Parser.parse(new SourceText(namesAndTexts[i], namesAndTexts[i + 1]));
            assertEquals(List.of(), parse.diagnostics(), "syntax errors in " + namesAndTexts[i]);
            units.add(new Sema.Unit(parse, namesAndTexts[i].equals(PROGRAM) ? Sema.Role.PROGRAM : Sema.Role.LIBRARY));
        }
        return Sema.analyze(units, LanguageOptions.DEFAULT, SourceResolver.NONE);
    }

    /** The messages of all units, each with the name of its unit in front. */
    private static List<String> errors(Program program) {
        List<String> messages = new ArrayList<>();
        for (Analysis a : program.units()) {
            for (Diagnostic d : a.diagnostics()) {
                messages.add(a.parse().source().name() + ": " + d.message());
            }
        }
        return messages;
    }

    private static final String COUNTER = """
            counter = cluster is create, bump
                rep = record[n: int]
                create = proc () returns (cvt)
                    return(rep${n: 0})
                    end create
                bump = proc (c: cvt) returns (int)
                    c.n := c.n + step()
                    return(c.n)
                    end bump
                end counter
            """;
    private static final String USE_COUNTER = """
            step = proc () returns (int)
                return(2)
                end step
            start_up = proc ()
                c: counter := counter$create()
                n: int := counter$bump(c)
                end start_up
            """;

    @Test
    void unitsUseEachOthersModulesInAnyOrder() {
        Program p = analyze(PROGRAM, USE_COUNTER, "counter.clu", COUNTER);
        assertEquals(List.of(), errors(p));
        assertFalse(p.hasErrors());
        assertSame(p.units().get(0), p.main());
        assertEquals(List.of(), p.missingImplementations());

        p = analyze("counter.clu", COUNTER, PROGRAM, USE_COUNTER);
        assertEquals(List.of(), errors(p));
        assertSame(p.units().get(1), p.main());
    }

    @Test
    void aClientIsCheckedAgainstTheHeadingsOfAnotherUnit() {
        Program p = analyze("counter.clu", COUNTER, PROGRAM, """
                step = proc () returns (int)
                    return(2)
                    end step
                start_up = proc ()
                    c: counter := counter$create()
                    s: string := counter$bump(c)
                    end start_up
                """);
        assertEquals(1, errors(p).size(), errors(p).toString());
        assertTrue(errors(p).get(0).startsWith("prog.clu: "), errors(p).toString());
        assertTrue(p.hasErrors());
    }

    @Test
    void aSymbolKnowsItsUnit() {
        Program p = analyze("counter.clu", COUNTER, PROGRAM, USE_COUNTER);
        assertEquals("counter.clu", p.units().get(0).clusters().get(0).unit().name());
        assertEquals("prog.clu", p.main().routines().get(0).unit().name());
    }

    @Test
    void equatesAreLocalToTheirUnit() {
        String a = "size = 3\nfirst = proc () returns (int)\n return(size)\n end first\n";
        String b = "size = \"big\"\nsecond = proc () returns (string)\n return(size)\n end second\n";
        assertEquals(List.of(), errors(analyze("a.clu", a, "b.clu", b)));

        Program p = analyze("a.clu", a, "c.clu", "third = proc () returns (int)\n return(size)\n end third\n");
        assertEquals(List.of("c.clu: undefined name size"), errors(p));
    }

    @Test
    void anEquateHidesAModuleOfAnotherUnitButNotOfItsOwn() {
        String a = "limit = proc () returns (int)\n return(1)\n end limit\n";
        assertEquals(List.of(), errors(analyze("a.clu", a,
                "b.clu", "limit = 10\nuse = proc () returns (int)\n return(limit)\n end use\n")));
        assertEquals(List.of(), errors(analyze(
                "b.clu", "limit = 10\nuse = proc () returns (int)\n return(limit)\n end use\n", "a.clu", a)));

        assertEquals(List.of("a.clu: duplicate definition of limit"), errors(analyze("a.clu", a + "limit = 10\n")));
        assertEquals(List.of("a.clu: duplicate definition of limit"), errors(analyze("a.clu", "limit = 10\n" + a)));
    }

    @Test
    void twoUnitsCannotDefineTheSameModule() {
        String a = "twice = proc (n: int) returns (int)\n return(2 * n)\n end twice\n";
        Program p = analyze("a.clu", a, "b.clu", a);
        assertEquals(List.of("b.clu: duplicate definition of twice, also defined in a.clu"), errors(p));

        assertEquals(List.of("a.clu: duplicate definition of twice"), errors(analyze("a.clu", a + a)));
    }

    @Test
    void aModuleOfAUnitHidesALibraryModule() {
        Program p = analyze("lib.clu", "isqrt = proc (n: int) returns (string)\n return(\"mine\")\n end isqrt\n",
                PROGRAM, "start_up = proc ()\n s: string := isqrt(4)\n end start_up\n");
        assertEquals(List.of(), errors(p));
    }

    @Test
    void onlyTheProgramDefinesStartUp() {
        String startUp = "start_up = proc ()\n end start_up\n";
        Program p = analyze("lib.clu", startUp, PROGRAM, "main = proc ()\n end main\n");
        assertEquals(List.of("lib.clu: start_up can only be defined in the program, not in a library unit"),
                errors(p));
        // Without a program unit, the units are only checked.
        assertEquals(List.of(), errors(analyze("lib.clu", startUp)));
    }

    private static final String BOX = """
            box = cluster [t: type] is make where t has equal: proctype (t, t) returns (bool)
                rep = t
                make = proc (x: t) returns (cvt)
                    return(x)
                    end make
                end box
            """;
    private static final String USE_BOX = """
            plain = cluster is make
                rep = int
                make = proc () returns (cvt)
                    return(1)
                    end make
                end plain
            start_up = proc ()
                b: box[plain] := box[plain]$make(plain$make())
                end start_up
            """;

    @Test
    void requirementsOfAClusterAreCheckedInAnyOrderOfTheUnits() {
        List<String> first = errors(analyze(PROGRAM, USE_BOX, "box.clu", BOX));
        List<String> second = errors(analyze("box.clu", BOX, PROGRAM, USE_BOX));
        assertFalse(first.isEmpty(), "the missing operation equal must be reported");
        assertEquals(first, second);
        assertTrue(first.stream().allMatch(m -> m.startsWith("prog.clu: ")), first.toString());
    }

    /** The where clause of a routine holds for the types in its own heading. */
    @Test
    void aHeadingMayRelyOnTheWhereClauseOfItsRoutine() {
        String wrap = """
                wrap = proc [t: type] (b: box[t]) returns (box[t])
                            where t has equal: proctype (t, t) returns (bool)
                    return(b)
                    end wrap
                """;
        assertEquals(List.of(), errors(analyze("wrap.clu", wrap, "box.clu", BOX)));
        assertEquals(List.of(), errors(analyze("box.clu", BOX + wrap)));
        List<String> without = errors(analyze("box.clu", BOX, "wrap.clu",
                wrap.replace("\n            where t has equal: proctype (t, t) returns (bool)", "")));
        assertFalse(without.isEmpty());
        assertTrue(without.stream().allMatch(m -> m.equals("wrap.clu: type t has no operation equal, which box requires")),
                without.toString());
    }
}
