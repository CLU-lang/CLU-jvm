package org.clu.interp;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Path;
import java.util.List;

import org.clu.LanguageOptions;
import org.clu.interp.ProgramRunner.Backend;
import org.clu.interp.ProgramRunner.Result;
import org.clu.source.SourceText;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Reading a variable that was declared without a value and not assigned since. A variable whose
 * objects are not primitive on the JVM signals {@code failure("uninitialized variable")}, as the
 * Reference Manual specifies; one of the types int, bool, char and real, or of a cluster
 * represented by one of them, reads as zero, as in PCLU. All back ends behave the same.
 */
class UninitializedVariableTest {

    private static final String HEADER = """
            counter = cluster is make, get
                rep = int
                make = proc (n: int) returns (cvt)
                    return (n)
                end make
                get = proc (c: cvt) returns (int)
                    return (c)
                end get
            end counter

            pair = record[a: int, b: string]

            remembered = proc (s: string) returns (string)
                own last: string
                previous: string := last
                last := s
                return (previous)
            end remembered

            """;

    private static Result run(Backend backend, String body) {
        String program = HEADER + "start_up = proc ()\n    po: stream := stream$primary_output()\n" + body
                + "end start_up\n";
        return ProgramRunner.run(new SourceText("uninit.clu", program), List.of(), Path.of("."),
                LanguageOptions.DEFAULT, new byte[0], List.of(), backend);
    }

    private static void fails(Backend backend, String out, String body) {
        Result r = run(backend, body);
        assertEquals(out, r.outText(), backend + ": " + r.errText());
        assertEquals("failure: uninitialized variable\n", r.errText(), backend.toString());
        assertEquals(255, r.status(), backend.toString());
    }

    private static void works(Backend backend, String out, String body) {
        Result r = run(backend, body);
        assertEquals(out, r.outText(), backend + ": " + r.errText());
        assertEquals("", r.errText(), backend.toString());
        assertEquals(0, r.status(), backend.toString());
    }

    @ParameterizedTest
    @EnumSource(value = Backend.class, names = { "INTERP", "JVM", "JVM_CUT", "JVM_LIBRARIES" })
    void referenceVariablesMustBeAssigned(Backend b) {
        fails(b, "", """
                    s: string
                    stream$putl(po, int$unparse(string$size(s)))
                """);
        fails(b, "", """
                    a: array[int]
                    stream$putl(po, int$unparse(array[int]$size(a)))
                """);
        fails(b, "", """
                    p: pair
                    stream$putl(po, int$unparse(p.a))
                """);
        fails(b, "", """
                    x: any
                    stream$putl(po, int$unparse(force[int](x)))
                """);
        fails(b, "", """
                    n: null
                    m: null := n
                """);
        fails(b, "", """
                    f: proctype (int) returns (int)
                    stream$putl(po, int$unparse(f(1)))
                """);
        // the read fails, not the use of the object
        fails(b, "before\n", """
                    s: string
                    stream$putl(po, "before")
                    t: string := s
                    stream$putl(po, "after")
                """);
    }

    @ParameterizedTest
    @EnumSource(value = Backend.class, names = { "INTERP", "JVM", "JVM_CUT", "JVM_LIBRARIES" })
    void theFailureCanBeHandled(Backend b) {
        works(b, "caught uninitialized variable\n", """
                    s: string
                    begin
                        stream$putl(po, s)
                    end except when failure (m: string): stream$putl(po, "caught " || m) end
                """);
    }

    @ParameterizedTest
    @EnumSource(value = Backend.class, names = { "INTERP", "JVM", "JVM_CUT", "JVM_LIBRARIES" })
    void assignedOnSomePaths(Backend b) {
        works(b, "yes\n", """
                    s: string
                    if true then s := "yes" end
                    stream$putl(po, s)
                """);
        fails(b, "", """
                    s: string
                    if false then s := "yes" end
                    stream$putl(po, s)
                """);
        // a declaration in a loop does not make the variable unassigned again
        works(b, "1:-\n2:a\n3:b\n", """
                    for i: int in int$from_to(1, 3) do
                        s: string
                        if i = 1 then
                            stream$putl(po, "1:-")
                        else
                            stream$putl(po, int$unparse(i) || ":" || s)
                        end
                        s := string$c2s(char$i2c(char$c2i('a') + i - 1))
                    end
                """);
        fails(b, "", """
                    for i: int in int$from_to(1, 3) do
                        s: string
                        stream$putl(po, s)
                    end
                """);
        // shared with the body of a for statement over an iterator
        works(b, "3\n", """
                    s: string
                    for i: int in int$from_to(1, 3) do
                        s := int$unparse(i)
                    end
                    stream$putl(po, s)
                """);
        fails(b, "", """
                    s: string
                    for i: int in int$from_to(1, 0) do
                        s := int$unparse(i)
                    end
                    stream$putl(po, s)
                """);
        fails(b, "", """
                    s: string
                    for i: int in int$from_to(1, 3) do
                        stream$putl(po, s)
                    end
                """);
    }

    @ParameterizedTest
    @EnumSource(value = Backend.class, names = { "INTERP", "JVM", "JVM_CUT", "JVM_LIBRARIES" })
    void ownVariables(Backend b) {
        fails(b, "", """
                    stream$putl(po, remembered("a"))
                """);
    }

    @ParameterizedTest
    @EnumSource(value = Backend.class, names = { "INTERP", "JVM", "JVM_CUT", "JVM_LIBRARIES" })
    void primitiveVariablesReadAsZero(Backend b) {
        works(b, "0 false 0.000000e+00 0 0\n", """
                    i: int
                    t: bool
                    r: real
                    c: char
                    k: counter
                    ts: string := "true"
                    if ~t then ts := "false" end
                    stream$putl(po, int$unparse(i) || " " || ts || " " || real$unparse(r)
                        || " " || int$unparse(char$c2i(c)) || " " || int$unparse(counter$get(k)))
                """);
    }
}
