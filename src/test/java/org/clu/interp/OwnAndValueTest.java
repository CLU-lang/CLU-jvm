package org.clu.interp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.clu.LanguageOptions;
import org.clu.source.SourceText;
import org.junit.jupiter.api.Test;

/**
 * Compares the bytecode back end with the interpreter on own variables and on routines as
 * values: own variables of routines and of clusters, with and without parameters, the order in
 * which they are initialized, own variables seen through the operations of the library;
 * procedure and iterator values written in CLU or implemented in Java, with several results
 * and with exceptions. Both back ends must give the same output, error output and exit status,
 * with 32-bit and with 64-bit {@code int}.
 */
class OwnAndValueTest {

    private static final String ROUTINES = """
            trace = proc (s: string) returns (int)
                stream$putl(stream$primary_output(), "init " || s)
                return (string$size(s))
            end trace

            counter = proc () returns (int)
                own n: int := trace("counter")
                n := n + 1
                return (n)
            end counter

            tally = proc [t: type] (x: t) returns (int)
                own seen: int := 0
                seen := seen + 1
                return (seen)
            end tally

            two = proc () returns (int, string)
                return (2, "two")
            end two

            pair = proc () returns (int)
                own a: int, b: string := two()
                own c: bool
                own d: real := 1.5
                a := a + 1
                return (a + string$size(b))
            end pair

            box = cluster [t: type] is make, get, made, similar
                rep = record[v: t]
                own count: int := trace("box")
                own last: string := "none"
                make = proc (v: t) returns (cvt)
                    own calls: int := trace("make")
                    calls := calls + 1
                    count := count + 1
                    last := "make"
                    return (rep${v: v})
                end make
                get = proc (b: cvt) returns (t)
                    last := "get"
                    return (b.v)
                end get
                made = proc () returns (int, string)
                    return (count, last)
                end made
                similar = proc (a, b: cvt) returns (bool) where t has similar: proctype (t, t) returns (bool)
                    count := count + 100
                    return (t$similar(a.v, b.v))
                end similar
            end box

            numbers = iter (n: int) yields (int)
                own started: int := 0
                started := started + 1
                for i: int in int$from_to(1, n) do
                    yield(i * started)
                end
            end numbers

            failing = proc () returns (int)
                own x: int := int$div(1, 0)
                return (x)
            end failing

            square = proc (x: int) returns (int)
                return (x * x)
            end square

            halve = proc (x: int) returns (int) signals (odd(int))
                if x // 2 = 1 then signal odd(x) end
                return (x / 2)
            end halve

            divmod = proc (a, b: int) returns (int, int) signals (zero_divide)
                return (a / b, a // b) resignal zero_divide
            end divmod

            apply = proc [t: type] (f: proctype (t) returns (t), x: t) returns (t)
                return (f(x))
            end apply

            fold = proc (f: proctype (int, int) returns (int) signals (overflow), a: array[int], start: int)
                    returns (int) signals (overflow)
                r: int := start
                for x: int in array[int]$elements(a) do r := f(r, x) end
                    resignal overflow
                return (r)
            end fold

            upto = iter (n: int) yields (int) signals (negative)
                if n < 0 then signal negative end
                for i: int in int$from_to(1, n) do yield(i) end
            end upto

            count_to = iter (n: int) yields (int)
                for i: int in int$from_to(1, n) do yield(i) end
            end count_to

            pairs = iter (n: int) yields (int, string)
                for i: int in int$from_to(1, n) do yield(i, int$unparse(i)) end
            end pairs

            collect = proc (g: itertype (int) yields (int), n: int) returns (string)
                s: string := ""
                for x: int in g(n) do s := s || " " || int$unparse(x) end
                return (s)
            end collect

            first_even = proc (g: itertype (int) yields (int), n: int) returns (int) signals (none)
                for x: int in g(n) do
                    if x // 2 = 0 then return (x) end
                end
                signal none
            end first_even

            show = proc (b: bool) returns (string)
                if b then return ("true") else return ("false") end
            end show

            """;

    private final List<String> differences = new ArrayList<>();
    private int programs;

    private void compare(String program, int intBits) {
        programs++;
        LanguageOptions options = new LanguageOptions(intBits);
        ProgramRunner.Result[] r = new ProgramRunner.Result[2];
        for (ProgramRunner.Backend backend : ProgramRunner.Backend.values()) {
            r[backend.ordinal()] = ProgramRunner.run(new SourceText("test.clu", program), List.of(), Path.of("."),
                    options, new byte[0], List.of(), backend);
        }
        ProgramRunner.Result a = r[0];
        ProgramRunner.Result b = r[1];
        assertTrue(a.status() != -1, () -> "the program does not compile: " + a.errText() + "\n" + program);
        assertTrue(b.status() != ProgramRunner.UNSUPPORTED,
                () -> "the bytecode back end does not support: " + b.errText() + "\n" + program);
        if (!a.outText().equals(b.outText()) || !a.errText().equals(b.errText()) || a.status() != b.status()) {
            differences.add(program + "\ninterpreter: " + a.status() + " [" + a.outText() + "] [" + a.errText()
                    + "]\njvm: " + b.status() + " [" + b.outText() + "] [" + b.errText() + "]");
        }
    }

    private void assertNoDifferences() {
        assertEquals("", String.join("\n----\n", differences.subList(0, Math.min(5, differences.size()))),
                differences.size() + " of " + programs + " programs differ");
    }

    private static String program(String body) {
        return ROUTINES + "start_up = proc ()\n    po: stream := stream$primary_output()\n" + body + "end start_up\n";
    }

    private void both(String body) {
        compare(program(body), 32);
        compare(program(body), 64);
    }

    @Test
    void ownVariables() {
        both("""
                    for i: int in int$from_to(1, 3) do
                        stream$putl(po, int$unparse(counter()))
                    end
                    stream$putl(po, int$unparse(tally[int](1)) || int$unparse(tally[int](2))
                        || int$unparse(tally[string]("x")) || int$unparse(tally[int](3)))
                    stream$putl(po, int$unparse(pair()) || " " || int$unparse(pair()))
                """);
        // a cluster with parameters has one set of own variables per instance; the cluster's
        // own variables are initialized before those of the routine
        both("""
                    stream$putl(po, "start")
                    b: box[int] := box[int]$make(1)
                    c: box[int] := box[int]$make(2)
                    d: box[string] := box[string]$make("x")
                    n: int, s: string := box[int]$made()
                    stream$putl(po, int$unparse(n) || " " || s)
                    stream$putl(po, int$unparse(box[int]$get(c)) || box[string]$get(d))
                    n, s := box[string]$made()
                    stream$putl(po, int$unparse(n) || " " || s)
                """);
        // own variables in an iterator and in the bodies of loops over it
        both("""
                    s: string := ""
                    for x: int in numbers(3) do
                        for y: int in numbers(2) do s := s || int$unparse(x) || int$unparse(y) || " " end
                    end
                    stream$putl(po, s)
                    stream$putl(po, int$unparse(counter()))
                """);
        // the initialization fails: the program ends with a failure
        both("""
                    stream$putl(po, "before")
                    stream$putl(po, int$unparse(failing()))
                """);
        assertNoDifferences();
    }

    @Test
    void ownVariablesThroughTheLibrary() {
        // array[box[int]]$similar invokes box[int]$similar, which changes an own variable of
        // the cluster: there is one such variable, whichever code invokes the operation
        both("""
                    a: array[box[int]] := array[box[int]]$[box[int]$make(1), box[int]$make(2)]
                    b: array[box[int]] := array[box[int]]$[box[int]$make(1), box[int]$make(2)]
                    stream$putl(po, show(array[box[int]]$similar(a, b)))
                    n: int, s: string := box[int]$made()
                    stream$putl(po, int$unparse(n) || " " || s)
                    stream$putl(po, show(box[int]$similar(box[int]$make(3), box[int]$make(4))))
                    n, s := box[int]$made()
                    stream$putl(po, int$unparse(n) || " " || s)
                """);
        assertNoDifferences();
    }

    @Test
    void procedureValues() {
        both("""
                    f: proctype (int) returns (int) := square
                    stream$putl(po, int$unparse(f(7)) || " " || int$unparse(apply[int](square, 5)))
                    stream$putl(po, int$unparse(fold(int$add, array[int]$[1, 2, 3, 4], 0))
                        || " " || int$unparse(fold(int$mul, array[int]$[1, 2, 3, 4], 1)))
                    g: proctype (string, string) returns (string) := string$concat
                    stream$putl(po, g("ab", "cd"))
                    stream$putl(po, show(f = square) || show(int$add = int$add) || show(int$add = int$sub))
                    h: proctype () returns (int) := counter
                    stream$putl(po, int$unparse(h()) || int$unparse(counter()) || int$unparse(h()))
                    ps: array[proctype (int) returns (int) signals (overflow)] :=
                        array[proctype (int) returns (int) signals (overflow)]$[int$minus, int$abs]
                    for p: proctype (int) returns (int) signals (overflow)
                            in array[proctype (int) returns (int) signals (overflow)]$elements(ps) do
                        stream$putl(po, int$unparse(p(6)))
                    end
                """);
        // several results and exceptions through procedure values
        both("""
                    d: proctype (int, int) returns (int, int) signals (zero_divide) := divmod
                    q, r: int := d(17, 5)
                    stream$putl(po, int$unparse(q) || " " || int$unparse(r))
                    q, r := d(1, 0)
                        except when zero_divide: stream$putl(po, "zero_divide") end
                    h: proctype (int) returns (int) signals (odd(int)) := halve
                    stream$putl(po, int$unparse(h(10)))
                    stream$putl(po, int$unparse(h(7)))
                        except when odd(x: int): stream$putl(po, "odd " || int$unparse(x)) end
                    v: proctype (int, int) returns (int) signals (zero_divide, overflow) := int$div
                    stream$putl(po, int$unparse(v(7, 0)))
                        except when zero_divide: stream$putl(po, "div by zero") end
                    m: proctype (int, int) returns (int) signals (overflow) := int$mul
                    stream$putl(po, int$unparse(m(1000000, 1000000000)))
                        except when overflow: stream$putl(po, "overflow") end
                    stream$putl(po, int$unparse(h(5)))
                """);
        assertNoDifferences();
    }

    @Test
    void iteratorValues() {
        both("""
                    stream$putl(po, collect(count_to, 4) || " |" || collect(numbers, 3) || " |" || collect(numbers, 2))
                    g: itertype (int, int) yields (int) := int$from_to
                    s: string := ""
                    for x: int in g(3, 6) do s := s || int$unparse(x) end
                    e: itertype (string) yields (char) := string$chars
                    for c: char in e("abc") do s := s || string$c2s(c) end
                    a: itertype (array[int]) yields (int) := array[int]$elements
                    for x: int in a(array[int]$[7, 8]) do s := s || int$unparse(x) end
                    stream$putl(po, s)
                    p: itertype (int) yields (int, string) := pairs
                    for i: int, t: string in p(3) do
                        if i = 2 then continue end
                        stream$putl(po, t)
                    end
                    stream$putl(po, int$unparse(first_even(count_to, 5)))
                    stream$putl(po, int$unparse(first_even(count_to, 1)))
                        except when none: stream$putl(po, "none") end
                    u: itertype (int) yields (int) signals (negative) := upto
                    for x: int in u(-1) do stream$putl(po, "never") end
                        except when negative: stream$putl(po, "negative") end
                    for x: int in u(5) do
                        if x = 3 then break end
                        stream$putl(po, int$unparse(int$div(12, x - 2)))
                    end
                        except when zero_divide: stream$putl(po, "zero_divide") end
                    for x: int in u(5) do
                        if x = 4 then exit stop(x) end
                    end
                        except when stop(y: int): stream$putl(po, "stop " || int$unparse(y)) end
                """);
        assertNoDifferences();
    }
}
