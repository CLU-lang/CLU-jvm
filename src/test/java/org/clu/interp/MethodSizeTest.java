package org.clu.interp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.IntFunction;

import org.clu.LanguageOptions;
import org.clu.source.SourceText;
import org.junit.jupiter.api.Test;

/**
 * Compares the bytecode back end with the interpreter on programs whose routines have far more
 * code than a JVM method may have, so that the back end moves runs of statements to methods of
 * their own: every way out of such a run ({@code break}, {@code continue}, {@code return},
 * {@code signal}, {@code exit}, {@code yield}, exceptions), the variables a run assigns, also when
 * an exception leaves it, iterators and loop bodies, own variables and large displays of
 * constants. Every program also runs with every statement in a method of its own. All must give
 * the same output, error output and exit status as the interpreter, with 32-bit and with 64-bit
 * {@code int}. The back end checks that no method it generates has more than 8000 bytes of code.
 */
class MethodSizeTest {

    /** How many times the generated programs repeat their statements: far more than a method holds. */
    private static final int N = 600;

    private final List<String> differences = new ArrayList<>();
    private int programs;

    /** {@code n} copies of the statements {@code body} makes for each index, at the given indentation. */
    private static String repeat(int n, String indent, IntFunction<String> body) {
        StringBuilder b = new StringBuilder();
        for (int k = 1; k <= n; k++) {
            for (String line : body.apply(k).split("\n")) {
                if (!line.isEmpty()) {
                    b.append(indent).append(line).append('\n');
                }
            }
        }
        return b.toString();
    }

    private void compare(String program, int intBits) {
        programs++;
        LanguageOptions options = new LanguageOptions(intBits);
        ProgramRunner.Backend[] backends = { ProgramRunner.Backend.INTERP, ProgramRunner.Backend.JVM,
                ProgramRunner.Backend.JVM_CUT };
        ProgramRunner.Result a = null;
        for (ProgramRunner.Backend backend : backends) {
            ProgramRunner.Result r = ProgramRunner.run(new SourceText("test.clu", program), List.of(), Path.of("."),
                    options, new byte[0], List.of(), backend);
            if (a == null) {
                a = r;
                ProgramRunner.Result interp = a;
                assertTrue(a.status() != -1, () -> "the program does not compile: " + interp.errText());
                continue;
            }
            ProgramRunner.Result b = r;
            assertTrue(b.status() != ProgramRunner.UNSUPPORTED,
                    () -> backend + " does not support the program: " + b.errText());
            if (!a.outText().equals(b.outText()) || !a.errText().equals(b.errText()) || a.status() != b.status()) {
                differences.add(intBits + "-bit, " + backend + ":\ninterpreter: " + a.status() + " [" + a.outText()
                        + "] [" + a.errText() + "]\njvm: " + b.status() + " [" + b.outText() + "] [" + b.errText()
                        + "]");
            }
        }
    }

    private void both(String program) {
        compare(program, 32);
        compare(program, 64);
    }

    private void assertNoDifferences() {
        assertEquals("", String.join("\n----\n", differences.subList(0, Math.min(3, differences.size()))),
                differences.size() + " of " + programs + " runs differ");
    }

    /** A long start_up that assigns variables of every kind. */
    @Test
    void straightLineCode() {
        both("""
                start_up = proc ()
                    po: stream := stream$primary_output()
                    a: int := 0
                    s: string := ""
                    r: real := 0.0
                    c: char := 'a'
                    b: bool := false
                """ + repeat(N, "    ", k -> """
                a := a + %d
                if a // 7 = %d then s := s || "x" end
                r := r + 0.5
                b := ~b
                c := char$i2c(97 + a // 26)
                """.formatted(k, k % 7)) + """
                    stream$putl(po, int$unparse(a) || " " || int$unparse(string$size(s)) || " "
                        || real$unparse(r) || " " || string$c2s(c))
                    if b then stream$putl(po, "true") else stream$putl(po, "false") end
                end start_up
                """);
        assertNoDifferences();
    }

    /** A loop whose body is far too large, with every way out of it inside the runs that move. */
    @Test
    void waysOutOfALoop() {
        String loopy = """
                loopy = proc (limit, mode: int) returns (int, string) signals (odd(int))
                    total: int := 0
                    log: string := ""
                    i: int := 0
                    begin
                        while i < limit do
                            i := i + 1
                """ + repeat(N, "            ", k -> {
            String s = "total := total + i // %d\n".formatted(k + 1);
            if (k % 60 == 0) {
                s += """
                        if mode = 1 cand i = 7 + %1$d // 60 then break end
                        if mode = 2 cand i // 3 = 0 then continue end
                        if mode = 3 cand i = 9 then return(total, log || "returned") end
                        if mode = 4 cand i = 4 then signal odd(i) end
                        if mode = 5 cand i = 6 then exit found(i, total) end
                        if mode = 6 cand i = 5 then total := i * 2147483647 * 2147483647 * 2147483647 end
                        if mode = 7 cand i = 3 then total := total / (i - 3) end
                        if mode = 8 cand i = 8 then signal failure("deep") end
                        log := log || "."
                        """.formatted(k);
            }
            return s;
        }) + """
                            log := log || "|"
                        end
                    end except when found (at, t: int): log := log || "found " || int$unparse(at) || " "
                                   || int$unparse(t)
                               when overflow: log := log || "overflow at " || int$unparse(i) || " "
                                   || int$unparse(total)
                           end
                    return(total, log)
                end loopy

                start_up = proc ()
                    po: stream := stream$primary_output()
                    for mode: int in int$from_to(0, 8) do
                        begin
                            t: int, l: string := loopy(12, mode)
                            stream$putl(po, int$unparse(mode) || ": " || int$unparse(t) || " " || l)
                        end except when odd (v: int): stream$putl(po, "odd " || int$unparse(v))
                                   when failure (why: string): stream$putl(po, "failure " || why)
                               end
                    end
                    t: int, l: string := loopy(12, 7)
                end start_up
                """;
        both(loopy);
        assertNoDifferences();
    }

    /** Iterators, loop bodies and bodies that yield, all too large. */
    @Test
    void iteratorsAndBodies() {
        String program = """
                gen = iter (n, mode: int) yields (int, string) signals (stop(int))
                    acc: int := 0
                    for i: int in int$from_to(1, n) do
                """ + repeat(N / 2, "        ", k -> {
            String s = "acc := acc + %d\n".formatted(k);
            if (k % 50 == 0) {
                s += """
                        yield(i * 1000 + %d, int$unparse(acc))
                        if mode = 1 cand i = 3 then return end
                        if mode = 2 cand i = 4 then signal stop(acc) end
                        """.formatted(k);
            }
            return s;
        }) + """
                    end
                end gen

                consume = proc (mode: int) returns (int) signals (bad(string))
                    sum: int := 0
                    seen: string := ""
                    for v: int, s: string in gen(5, mode // 3) do
                """ + repeat(N / 2, "        ", k -> {
            String s = "sum := sum + v // %d\n".formatted(k + 3);
            if (k % 50 == 0) {
                s += """
                        seen := s
                        if mode = 3 cand v > 4000 then return(sum) end
                        if mode = 4 cand v > 3000 then break end
                        if mode = 5 cand v // 2 = 0 then continue end
                        if mode = 7 cand v > 2000 then signal bad(seen) end
                        if mode = 8 cand v > 1000 then exit out(sum) end
                        """;
            }
            return s;
        }) + """
                    end except when stop (a: int): sum := sum - a
                               when out (x: int): sum := x * 2
                           end
                    return(sum)
                end consume

                outer = iter (n: int) yields (int)
                    x: int := 0
                    for v: int, s: string in gen(n, 0) do
                """ + repeat(N / 2, "        ", k -> {
            String s = "x := x + v // %d\n".formatted(k + 1);
            if (k % 50 == 0) {
                s += """
                        if (v + %d) // 7 = 0 then yield(x) end
                        if v > 4800 + %d then return end
                        """.formatted(k, k);
            }
            return s;
        }) + """
                    end
                end outer

                start_up = proc ()
                    po: stream := stream$primary_output()
                    for v: int, s: string in gen(5, 0) do stream$puts(po, int$unparse(v) || "/" || s || " ") end
                    stream$putl(po, "")
                    for v: int, s: string in gen(5, 1) do stream$puts(po, int$unparse(v) || " ") end
                    stream$putl(po, "")
                    for v: int, s: string in gen(5, 2) do stream$puts(po, int$unparse(v) || " ") end
                        except when stop (a: int): stream$putl(po, "stop " || int$unparse(a)) end
                    for mode: int in int$from_to(0, 8) do
                        stream$putl(po, int$unparse(mode) || ": " || int$unparse(consume(mode)))
                            except when bad (why: string): stream$putl(po, "bad " || why) end
                    end
                    total: int := 0
                    for y: int in outer(5) do
                        total := total + y
                        if total > 1000000 then break end
                    end
                    stream$putl(po, "outer " || int$unparse(total))
                end start_up
                """;
        both(program);
        assertNoDifferences();
    }

    /** {@code resignal}, failures and exceptions nobody handles, from code that moved. */
    @Test
    void signalsAndFailures() {
        String program = """
                check = proc (r, mode: int) returns (int) signals (neg(int))
                    if mode = 3 cand r > 500 then signal neg(r) end
                    return(r + 1)
                end check

                fails = proc (mode: int) returns (int) signals (neg(int))
                    r: int := 0
                    begin
                """ + repeat(N, "        ", k -> {
            String s = "r := check(r, mode)\n";
            if (k % 60 == 0) {
                s += """
                        if mode = 1 cand r > 300 then signal failure("deep failure") end
                        if mode = 2 cand r > 200 then r := r / 0 end
                        """;
            }
            return s;
        }) + """
                    end resignal neg
                    return(r)
                end fails

                start_up = proc ()
                    po: stream := stream$primary_output()
                    for mode: int in int$from_to(0, 3) do
                        stream$putl(po, int$unparse(mode) || ": " || int$unparse(fails(mode)))
                            except when neg (v: int): stream$putl(po, "neg " || int$unparse(v))
                                   when failure (why: string): stream$putl(po, "failure " || why)
                            end
                    end
                    stream$putl(po, int$unparse(fails(2)))
                end start_up
                """;
        both(program);
        assertNoDifferences();
    }

    /** Own variables whose initialization is too large for one method. */
    @Test
    void ownVariables() {
        String program = """
                owner = proc () returns (int, string)
                """ + repeat(N, "    ", k -> "own v%d: int := %d * 3\nown s%d: string := \"s\" || int$unparse(%d)\n"
                        .formatted(k, k, k, k)) + """
                    own total: int := 0
                    total := total + v1 + v%d
                    return(total, s1 || s%d)
                end owner

                start_up = proc ()
                    po: stream := stream$primary_output()
                    for i: int in int$from_to(1, 3) do
                        t: int, s: string := owner()
                        stream$putl(po, int$unparse(t) || " " || s)
                    end
                end start_up
                """.formatted(N, N);
        both(program);
        assertNoDifferences();
    }

    /** Arms of {@code tagcase}, {@code if} and handlers, each too large, inside loops. */
    @Test
    void armsInLoops() {
        String program = """
                ot = oneof[n: int, s: string]

                arms = proc (v: ot) returns (int)
                    r: int := 0
                    for j: int in int$from_to(1, 3) do
                        tagcase v
                            tag n (x: int):
                """ + repeat(N / 2, "                ", k -> "r := r + x // %d\n".formatted(k + 1)
                        + (k % 75 == 0 ? "if j = 2 then continue end\n" : "")) + """
                            tag s (y: string):
                """ + repeat(N / 2, "                ", k -> "r := r + string$size(y) * %d\n".formatted(k)
                        + (k % 75 == 0 ? "if j = 2 then break end\n" : "")) + """
                        end
                        begin
                            z: int := r / (j - 2)
                        end except when zero_divide:
                """ + repeat(N / 2, "                ", k -> "r := r - %d\n".formatted(k)) + """
                                   end
                    end
                    return(r)
                end arms

                start_up = proc ()
                    po: stream := stream$primary_output()
                    stream$putl(po, int$unparse(arms(ot$make_n(5))))
                    stream$putl(po, int$unparse(arms(ot$make_s("abc"))))
                end start_up
                """;
        both(program);
        assertNoDifferences();
    }

    /** Large displays of constants, of every kind of element. */
    @Test
    void largeDisplays() {
        StringBuilder ints = new StringBuilder();
        StringBuilder reals = new StringBuilder();
        StringBuilder chars = new StringBuilder();
        StringBuilder bools = new StringBuilder();
        StringBuilder strings = new StringBuilder();
        String[] odd = { "", "a:b", "12:x", "q\\\"q", "line\\n", "tab\\t", "back\\\\", "7", "," };
        for (int k = 0; k < 300; k++) {
            String sep = k == 0 ? "" : ", ";
            ints.append(sep).append(k * k + 7);
            reals.append(sep).append(k / 4).append('.').append(k % 4 * 25);
            chars.append(sep).append(k % 3 == 0 ? "'\\n'" : k % 3 == 1 ? "'\\''" : "'" + (char) ('a' + k % 26) + "'");
            bools.append(sep).append(k % 3 == 0 ? "true" : "false");
            strings.append(sep).append('"').append(odd[k % odd.length]).append(k).append('"');
        }
        String program = """
                start_up = proc ()
                    po: stream := stream$primary_output()
                    qi: sequence[int] := sequence[int]$[%s]
                    qr: sequence[real] := sequence[real]$[%s]
                    qc: sequence[char] := sequence[char]$[%s]
                    qb: sequence[bool] := sequence[bool]$[%s]
                    qs: sequence[string] := sequence[string]$[%s]
                    ai: array[int] := array[int]$[-3: %s]
                    as: array[string] := array[string]$[%s]
                    si: int := 0
                    for x: int in sequence[int]$elements(qi) do si := si + x end
                    sr: real := 0.0
                    for x: real in sequence[real]$elements(qr) do sr := sr + x end
                    n: int := 0
                    for c: char in sequence[char]$elements(qc) do n := n + char$c2i(c) end
                    t: int := 0
                    for b: bool in sequence[bool]$elements(qb) do if b then t := t + 1 end end
                    all: string := ""
                    for s: string in sequence[string]$elements(qs) do all := all || s end
                    stream$putl(po, int$unparse(si) || " " || real$unparse(sr) || " " || int$unparse(n) || " "
                        || int$unparse(t))
                    stream$putl(po, all)
                    array[int]$addh(ai, 1)
                    stream$putl(po, int$unparse(array[int]$low(ai)) || " " || int$unparse(array[int]$high(ai)) || " "
                        || int$unparse(ai[-3]) || " " || int$unparse(ai[296]))
                    stream$putl(po, as[1] || as[300] || int$unparse(array[string]$size(as)))
                end start_up
                """.formatted(ints, reals, chars, bools, strings, ints, strings);
        both(program);
        StringBuilder big = new StringBuilder();
        for (int k = 0; k < 300; k++) {
            big.append(k == 0 ? "" : ", ").append(5_000_000_000L + (long) k * k * 1_000_003L);
        }
        compare("""
                start_up = proc ()
                    po: stream := stream$primary_output()
                    q: sequence[int] := sequence[int]$[%s]
                    s: int := 0
                    for x: int in sequence[int]$elements(q) do s := s + x // 1000 end
                    stream$putl(po, int$unparse(s) || " " || int$unparse(q[300]))
                end start_up
                """.formatted(big), 64);
        assertNoDifferences();
    }

    /**
     * A variable declared before a loop that occurs only in a run that moved, inside the loop,
     * keeps its value from one iteration to the next.
     */
    @Test
    void variablesOfRunsInLoops() {
        both("""
                count = iter (n: int) yields (int)
                    for i: int in int$from_to(1, n) do yield(i) end
                end count

                start_up = proc ()
                    po: stream := stream$primary_output()
                    i: int := 0
                    memo: int
                    r: real
                    s: string
                    while i < 5 do
                        i := i + 1
                        if true then
                            if i = 1 then memo := 10 end
                            memo := memo + i
                            if i = 5 then stream$putl(po, "while " || int$unparse(memo)) end
                        end
                    end
                    for j: int in int$from_to(1, 5) do
                        if true then
                            if j = 1 then r := 0.5 end
                            r := r + 1.0
                            if j = 5 then stream$putl(po, "for " || real$unparse(r)) end
                        end
                    end
                    for j: int in count(5) do
                        if true then
                            if j = 1 then s := "" end
                            s := s || int$unparse(j)
                            if j = 5 then stream$putl(po, "iter " || s) end
                        end
                    end
                end start_up
                """);
        assertNoDifferences();
    }

    /** One statement too large for a method, with no statements inside it: reported, not cut. */
    @Test
    void aStatementTooLarge() {
        StringBuilder elements = new StringBuilder();
        for (int k = 0; k < 3000; k++) {
            elements.append(k == 0 ? "" : ", ").append("int$unparse(").append(k).append(")");
        }
        String program = """
                start_up = proc ()
                    q: sequence[string] := sequence[string]$[%s]
                    stream$putl(stream$primary_output(), q[3000])
                end start_up
                """.formatted(elements);
        ProgramRunner.Result r = ProgramRunner.run(new SourceText("test.clu", program), List.of(), Path.of("."),
                new LanguageOptions(32), new byte[0], List.of(), ProgramRunner.Backend.JVM);
        assertEquals(ProgramRunner.UNSUPPORTED, r.status(), r.errText());
        assertTrue(r.errText().contains("none of its statements can go to a method of its own"), r.errText());
    }
}
