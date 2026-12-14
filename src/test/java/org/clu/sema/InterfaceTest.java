package org.clu.sema;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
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

/** The interfaces of units: writing them, reading them as units, comparing them with implementations. */
class InterfaceTest {

    /** Analyzes units given as name and text: {@code prog.clu} is the program, {@code *.spc} are interfaces. */
    private static Program analyze(LanguageOptions options, String... namesAndTexts) {
        List<Sema.Unit> units = new ArrayList<>();
        for (int i = 0; i < namesAndTexts.length; i += 2) {
            String name = namesAndTexts[i];
            ParseResult parse = Parser.parse(new SourceText(name, namesAndTexts[i + 1]), options);
            assertEquals(List.of(), parse.diagnostics(), "syntax errors in " + name);
            units.add(new Sema.Unit(parse, name.equals("prog.clu") ? Sema.Role.PROGRAM
                    : name.endsWith(".spc") ? Sema.Role.INTERFACE : Sema.Role.LIBRARY));
        }
        return Sema.analyze(units, options, SourceResolver.NONE);
    }

    private static Program analyze(String... namesAndTexts) {
        return analyze(LanguageOptions.DEFAULT, namesAndTexts);
    }

    private static List<String> errors(Program program) {
        List<String> messages = new ArrayList<>();
        for (Analysis a : program.units()) {
            for (Diagnostic d : a.diagnostics()) {
                messages.add(a.parse().source().name() + ": " + d.message());
            }
        }
        return messages;
    }

    private static String interfaceOf(String text) {
        Program p = analyze("unit.clu", text);
        assertEquals(List.of(), errors(p));
        return InterfaceWriter.write(p.units().get(0), LanguageOptions.DEFAULT);
    }

    private static String hashOf(String text) {
        Program p = analyze("unit.clu", text);
        assertEquals(List.of(), errors(p));
        return InterfaceWriter.hash(p.units().get(0));
    }

    private static final String BOX = """
            pair = record[first, second: int]
            box = cluster [t: type] is make, get, pairs, same where t has equal: proctype (t, t) returns (bool)
                rep = record[value: t, n: int]
                make = proc (x: t) returns (cvt)
                    return(rep${value: x, n: 0})
                    end make
                get = proc (b: cvt) returns (t) signals (empty, odd(string, int))
                    return(b.value)
                    end get
                same = proc [u: type] (b: cvt, x: u) returns (bool)
                            where u has similar: proctype (u, u) returns (bool)
                    return(hidden(up(b)))
                    end same
                hidden = proc (b: box[t]) returns (bool)
                    return(true)
                    end hidden
                pairs = iter (b: box[t], p: pair) yields (pair, array[t])
                    yield(p, array[t]$[])
                    end pairs
                end box
            twice = proc (n: int) returns (int)
                return(2 * n)
                end twice
            """;
    private static final String USE_BOX = """
            start_up = proc ()
                b: box[int] := box[int]$make(twice(3))
                n: int := box[int]$get(b)
                    except when empty: when odd(s: string, i: int): end
                end start_up
            """;

    @Test
    void theInterfaceHasHeadingsOfExportedOperationsWithExpandedEquates() {
        String text = interfaceOf(BOX);
        String body = text.substring(text.indexOf("\n\n") + 2);
        assertEquals("""
                box = cluster [t: type] is make, get, pairs, same
                            where t has equal: proctype (t, t) returns (bool)
                    rep = any
                    make = proc (x: t) returns (cvt)
                        end make
                    get = proc (b: cvt) returns (t) signals (empty, odd(string, int))
                        end get
                    pairs = iter (b: box[t], p: record[first: int, second: int]) yields (record[first: int, second: int], array[t])
                        end pairs
                    same = proc [u: type] (b: cvt, x: u) returns (bool)
                                where u has similar: proctype (u, u) returns (bool)
                        end same
                    end box

                twice = proc (n: int) returns (int)
                    end twice
                """, body);
        String[] header = text.substring(0, text.indexOf("\n\n")).split("\n");
        assertEquals("% CLU interface 1", header[0]);
        assertEquals("% int-bits: 32", header[1]);
        assertTrue(header[2].matches("% interface-hash: sha256:[0-9a-f]{64}"), header[2]);
    }

    @Test
    void anInterfaceReadAsAUnitGivesTheSameInterface() {
        String text = interfaceOf(BOX);
        Program p = analyze("box.spc", text);
        assertEquals(List.of(), errors(p));
        assertEquals(text, InterfaceWriter.write(p.units().get(0), LanguageOptions.DEFAULT));
    }

    @Test
    void aClientIsCheckedAgainstAnInterface() {
        String text = interfaceOf(BOX);
        Program p = analyze("prog.clu", USE_BOX, "box.spc", text);
        assertEquals(List.of(), errors(p));
        assertEquals(List.of("box", "twice"), p.missingImplementations());

        p = analyze("prog.clu", USE_BOX.replace("twice(3)", "twice(\"3\")"), "box.spc", text);
        assertEquals(1, errors(p).size(), errors(p).toString());
        assertTrue(errors(p).get(0).startsWith("prog.clu: argument 1 of twice"), errors(p).toString());

        // An operation that is not exported is not in the interface.
        p = analyze("prog.clu", USE_BOX.replace("n: int := box[int]$get(b)", "n: bool := box[int]$hidden(b)"),
                "box.spc", text);
        assertEquals(1, errors(p).size(), errors(p).toString());
    }

    @Test
    void anImplementationTakesThePlaceOfItsInterface() {
        String text = interfaceOf(BOX);
        for (boolean interfaceFirst : new boolean[] { true, false }) {
            Program p = interfaceFirst ? analyze("box.spc", text, "prog.clu", USE_BOX, "box.clu", BOX)
                    : analyze("box.clu", BOX, "prog.clu", USE_BOX, "box.spc", text);
            assertEquals(List.of(), errors(p));
            assertEquals(List.of(), p.missingImplementations());
        }
    }

    @Test
    void anInterfaceMustAgreeWithItsImplementation() {
        String text = interfaceOf(BOX);
        String message = "box.spc: the interface of box does not match its implementation in box.clu: ";
        assertEquals(List.of(message + "operation get: its type is proctype (box[t]) returns (t) signals (empty, odd(string, int))"),
                errors(analyze("box.clu", BOX, "box.spc", text.replace("signals (empty, odd(string, int))", "signals (empty)"))));
        assertEquals(List.of(message + "it exports get, make, pairs, same"),
                errors(analyze("box.clu", BOX, "box.spc", text.replace("is make, get, pairs, same", "is make, get, pairs"))));
        // The interface uses box[t] itself, so the missing requirement is reported as well.
        assertEquals(List.of("box.spc: type t has no operation equal, which box requires",
                message + "the where clauses differ"),
                errors(analyze("box.clu", BOX, "box.spc", text.replace("where t has equal:", "where t has similar:"))));
        assertEquals(List.of(message + "operation same: the parameters differ"),
                errors(analyze("box.clu", BOX, "box.spc", text.replace("same = proc [u: type]", "same = proc [u, v: type]"))));
        assertEquals(List.of(message + "operation same: the where clauses differ"),
                errors(analyze("box.clu", BOX, "box.spc", text.replace("where u has similar:", "where u has equal:"))));
        assertEquals(List.of("box.spc: the interface of twice does not match its implementation in box.clu: "
                + "it is a procedure"),
                errors(analyze("box.clu", BOX, "box.spc", text.replace("twice = proc (n: int) returns (int)",
                        "twice = iter (n: int) yields (int)"))));
        // The names of the type and of its parameters may be written in another way.
        assertEquals(List.of(), errors(analyze("box.clu", BOX, "box.spc",
                text.replace("make = proc (x: t) returns (cvt)", "make = proc (value: t) returns (box[t])"))));
    }

    @Test
    void theHashDependsOnlyOnTheInterface() {
        String hash = hashOf(BOX);
        assertEquals(hash, hashOf(BOX.replace("return(2 * n)", "return(n + n)")));
        assertEquals(hash, hashOf(BOX.replace("twice = proc (n: int)", "twice = proc (k: int)").replace("2 * n", "2 * k")));
        assertEquals(hash, hashOf(BOX.replace("rep = record[value: t, n: int]", "rep = record[n: int, value: t, x: bool]")
                .replace("rep${value: x, n: 0}", "rep${value: x, n: 0, x: true}")));
        int at = BOX.indexOf("twice = proc");
        assertEquals(hash, hashOf(BOX.substring(at) + BOX.substring(0, at)));

        assertNotEquals(hash, hashOf(BOX.replace("twice = proc (n: int) returns (int)", "twice = proc (n: int) returns (real)")
                .replace("return(2 * n)", "return(2.0)")));
        assertNotEquals(hash, hashOf(BOX.replace("is make, get, pairs, same", "is make, get, pairs, same, hidden")));
        assertNotEquals(hash, hashOf(BOX.replace("pair = record[first, second: int]", "pair = record[first, second: real]")));
    }

    @Test
    void anInterfaceForAnotherWidthOfIntIsRejected() {
        String text = interfaceOf(BOX);
        Program p = analyze(new LanguageOptions(64), "prog.clu", USE_BOX, "box.spc", text);
        assertEquals(List.of("box.spc: this interface is for a 32-bit int, but the program is checked with a 64-bit int"),
                errors(p));
    }

    @Test
    void aHandWrittenInterfaceNeedsNoHeaderAndNoRep() {
        Program p = analyze("prog.clu", """
                start_up = proc ()
                    c: counter := counter$create()
                    n: int := counter$bump(c)
                    end start_up
                """, "counter.spc", """
                counter = cluster is create, bump
                    create = proc () returns (cvt)
                        end create
                    bump = proc (c: cvt) returns (int)
                        end bump
                    end counter
                """);
        assertEquals(List.of(), errors(p));
        assertEquals(List.of("counter"), p.missingImplementations());
    }

    @Test
    void twoInterfacesOfOneModuleAreDuplicates() {
        String spc = "f = proc () returns (int)\n end f\n";
        assertEquals(List.of("b.spc: duplicate definition of f, also defined in a.spc"),
                errors(analyze("a.spc", spc, "b.spc", spc)));
    }
}
