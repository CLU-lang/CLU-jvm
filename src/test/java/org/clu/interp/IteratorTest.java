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
 * Compares the bytecode back end with the interpreter on iterators written in CLU: the ways out
 * of a loop body ({@code break}, {@code continue}, {@code return}, {@code exit}, {@code signal},
 * exceptions), iterators that signal or handle exceptions, nested and recursive iterators,
 * iterators that yield from the body of a loop, and the variables a body shares with its
 * routine. Both back ends must give the same output, error output and exit status, with 32-bit
 * and with 64-bit {@code int}.
 */
class IteratorTest {

    private static final String ROUTINES = """
            count = iter (lo, hi: int) yields (int)
                i: int := lo
                while i <= hi do
                    yield(i)
                    i := i + 1
                end
            end count

            squares = iter (n: int) yields (int, string, real, char, bool)
                for i: int in count(1, n) do
                    yield(i, int$unparse(i * i), real$i2r(i) / 2.0, char$i2c(64 + i), i // 2 = 0)
                end
            end squares

            nothing = iter (n: int)
                for i: int in count(1, n) do yield end
            end nothing

            % an implicit binary tree: the children of node i are 2i and 2i+1
            walk = iter (a: array[int], i: int) yields (int)
                if i > array[int]$high(a) then return end
                for x: int in walk(a, 2 * i) do yield(x) end
                yield(a[i])
                for x: int in walk(a, 2 * i + 1) do yield(x) end
            end walk

            % recursion through a body that changes the values
            depths = iter (a: array[int], i: int, d: int) yields (int, int)
                if i > array[int]$high(a) then return end
                for x, e: int in depths(a, 2 * i, d + 1) do yield(x, e * 10) end
                yield(a[i], d)
                for x, e: int in depths(a, 2 * i + 1, d + 1) do
                    if x < 0 then return end
                    yield(x, e)
                end
            end depths

            evens = iter (n: int) yields (int) signals (bad(string))
                if n < 0 then signal bad("negative") end
                for i: int in count(1, n) do
                    if i // 2 = 0 then yield(i) end
                end
            end evens

            % the handler of the iterator must not see the exceptions of the body
            guarded = iter (n: int) yields (int) signals (stop)
                for i: int in count(1, n) do
                    yield(i)
                        except when oops: stream$putl(stream$primary_output(), "iterator saw oops") end
                    if i = 3 then signal stop end
                end
                    except when zero_divide: stream$putl(stream$primary_output(), "iterator saw zero_divide") end
            end guarded

            failing = iter (n: int) yields (int)
                for i: int in count(1, n) do yield(i) end
                x: int := n / 0
            end failing

            pairs_of = iter (n: int) yields (int, int)
                for i: int in count(1, n) do
                    for j: int in count(i, n) do
                        if j = 3 then break end
                        yield(i, j)
                    end
                end
            end pairs_of

            first_over = proc (lim: int) returns (int, string) signals (none, big(int))
                for i: int in count(1, 100) do
                    for k: int in count(i, i + 1) do
                        if k * k > lim then return(k, "k=" || int$unparse(k)) end
                        if k > 50 then signal big(k) end
                    end
                end
                signal none
            end first_over

            bag = cluster is create, add, each
                rep = array[int]
                create = proc () returns (cvt)
                    return (rep$new())
                end create
                add = proc (b: cvt, x: int)
                    rep$addh(b, x)
                end add
                each = iter (b: cvt) yields (int)
                    for x: int in rep$elements(b) do yield(x) end
                end each
            end bag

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
        for (ProgramRunner.Backend backend : ProgramRunner.Backend.basic()) {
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
    void loopsAndValues() {
        both("""
                    s: int := 0
                    for i: int in count(1, 10) do s := s + i end
                    stream$putl(po, "sum " || int$unparse(s))
                    for i: int, sq: string, r: real, c: char, e: bool in squares(4) do
                        stream$putl(po, int$unparse(i) || " " || sq || " " || real$unparse(r) || " "
                            || string$c2s(c) || " " || show(e))
                    end
                    n: int := 0
                    for in nothing(5) do n := n + 1 end
                    stream$putl(po, "nothing " || int$unparse(n))
                    i: int := -1
                    for i in count(3, 6) do
                        if i = 5 then continue end
                        stream$puts(po, int$unparse(i) || " ")
                    end
                    stream$putl(po, "i=" || int$unparse(i))
                    for i in count(7, 9) do
                        if i = 8 then break end
                    end
                    stream$putl(po, "i=" || int$unparse(i))
                    for i in count(1, 0) do end
                    stream$putl(po, "i=" || int$unparse(i))
                    t: int := 0
                    for a: int in count(1, 4) do
                        for b: int in count(a, 4) do
                            if b = 3 then continue end
                            if a = 3 then break end
                            t := t + a * b
                        end
                    end
                    stream$putl(po, "nested " || int$unparse(t))
                    for a, b: int in pairs_of(4) do stream$puts(po, int$unparse(a) || int$unparse(b) || " ") end
                    stream$putl(po, "")
                    b: bag := bag$create()
                    for x: int in count(1, 5) do bag$add(b, x * x) end
                    for x: int in bag$each(b) do stream$puts(po, int$unparse(x) || " ") end
                    stream$putl(po, "")
                """);
        assertNoDifferences();
    }

    @Test
    void recursiveIterators() {
        both("""
                    a: array[int] := array[int]$new()
                    for v: int in count(1, 12) do array[int]$addh(a, (v * 7) // 13) end
                    for x: int in walk(a, 1) do stream$puts(po, int$unparse(x) || " ") end
                    stream$putl(po, "")
                    for x: int in walk(a, 1) do
                        if x > 9 then break end
                        stream$puts(po, int$unparse(x) || " ")
                    end
                    stream$putl(po, "")
                    for x, d: int in depths(a, 1, 0) do stream$puts(po, int$unparse(x) || ":" || int$unparse(d) || " ") end
                    stream$putl(po, "")
                    a[3] := -1
                    for x, d: int in depths(a, 1, 0) do stream$puts(po, int$unparse(x) || ":" || int$unparse(d) || " ") end
                    stream$putl(po, "")
                    for x, d: int in depths(a, 1, 0) do
                        if d > 10 then break end
                        stream$puts(po, int$unparse(x) || " ")
                    end
                    stream$putl(po, "")
                """);
        assertNoDifferences();
    }

    @Test
    void exceptions() {
        both("""
                    k: int, why: string := first_over(50)
                    stream$putl(po, int$unparse(k) || " " || why)
                    k, why := first_over(100000)
                        except when none: stream$putl(po, "none")
                               when big (v: int): stream$putl(po, "big " || int$unparse(v))
                        end
                    for e: int in evens(9) do stream$puts(po, int$unparse(e) || " ") end
                    stream$putl(po, "")
                    for e: int in evens(-1) do stream$puts(po, int$unparse(e) || " ") end
                        except when bad (why2: string): stream$putl(po, "bad " || why2) end
                    seen: int := 0
                    for x: int in guarded(5) do seen := seen + x end
                        except when stop: stream$putl(po, "stop after " || int$unparse(seen)) end
                    for x: int in guarded(5) do
                        if x = 2 then exit oops end
                    end
                        except when oops: stream$putl(po, "body oops") end
                    for x: int in guarded(5) do
                        z: int := x / 0
                    end
                        except when zero_divide: stream$putl(po, "body zero_divide") end
                    for x: int in count(1, 3) do
                        begin
                            if x = 2 then exit inner(x) end
                            stream$putl(po, "x " || int$unparse(x))
                        end except when inner (v: int): stream$putl(po, "inner " || int$unparse(v)) end
                    end
                    for j: int in count(1, 3) do
                        exit found(j * 100)
                    end except when found (v: int): stream$putl(po, "found " || int$unparse(v)) end
                    big: int := 1
                    for j: int in count(1, 100) do big := big * 1000 end
                        except when overflow: stream$putl(po, "overflow, big=" || int$unparse(big)) end
                    for j: int in count(1, 3) do
                        for m: int in count(1, 3) do
                            if j * m = 4 then exit deep(j, m) end
                        end
                    end except when deep (p, q: int): stream$putl(po, "deep " || int$unparse(p) || int$unparse(q)) end
                    total: int := 0
                    for x: int in failing(4) do total := total + x end
                        except when failure (msg: string): stream$putl(po, "failure " || msg || " total "
                            || int$unparse(total)) end
                """);
        assertNoDifferences();
    }

    /**
     * A variable declared without a value before the loop and used only in the body is the
     * variable of the routine: it keeps its value from one iteration to the next.
     */
    @Test
    void variablesDeclaredBeforeTheLoop() {
        both("""
                    s: string
                    n: int
                    for j: int in count(1, 5) do
                        if j = 1 then s := "" n := 100 end
                        s := s || int$unparse(j)
                        n := n + j
                        if j = 5 then stream$putl(po, s || " " || int$unparse(n)) end
                    end
                """);
        assertNoDifferences();
    }

    /** Edges that end the program: each in a program of its own. */
    @Test
    void failures() {
        both("""
                    for x: int in failing(2) do stream$putl(po, int$unparse(x)) end
                """);
        both("""
                    for e: int in evens(-1) do stream$putl(po, int$unparse(e)) end
                """);
        both("""
                    for x: int in count(1, 3) do
                        if x = 2 then signal failure("from the body") end
                    end
                """);
        both("""
                    for x: int in guarded(5) do stream$putl(po, int$unparse(x)) end
                """);
        assertNoDifferences();
    }
}
