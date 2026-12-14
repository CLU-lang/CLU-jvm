package org.clu.interp;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Path;
import java.util.List;

import org.clu.LanguageOptions;
import org.clu.source.SourceText;
import org.junit.jupiter.api.Test;

/**
 * Programs that exercise the bytecode back end at its edges. Each runs on the back end and on
 * the interpreter; both must give the expected output and exit status.
 */
class JvmBackendTest {

    private static final String HEAD = """
            start_up = proc ()
                po: stream := stream$primary_output()
            """;

    /** Runs a program on both back ends and checks that both give this output and status. */
    private static void check(String program, int intBits, String expected, int status) {
        LanguageOptions options = new LanguageOptions(intBits);
        for (ProgramRunner.Backend backend : ProgramRunner.Backend.values()) {
            ProgramRunner.Result r = ProgramRunner.run(new SourceText("test.clu", program), List.of(), Path.of("."),
                    options, new byte[0], List.of(), backend);
            assertEquals(expected, r.outText(), backend + ": output; " + r.errText());
            assertEquals(status, r.status(), backend + ": exit status; " + r.errText());
        }
    }

    private static void check(String program, String expected) {
        check(program, 32, expected, 0);
    }

    @Test
    void countedLoopsStopAtTheLargestInt() {
        String program = HEAD + """
                    n: int := 0
                    for i: int in int$from_to(2147483645, 2147483647) do
                        n := n + 1
                    end
                    stream$putl(po, int$unparse(n))
                    for i: int in int$from_to_by(2147483640, 2147483647, 4) do
                        stream$puts(po, int$unparse(i) || " ")
                    end
                    stream$putl(po, "")
                    lowest: int := -2147483647 - 1
                    for i: int in int$from_to_by(-2147483643, lowest, -3) do
                        stream$puts(po, int$unparse(i) || " ")
                    end
                    stream$putl(po, "")
                    end start_up
                """;
        check(program, "3\n2147483640 2147483644 \n-2147483643 -2147483646 \n");
    }

    @Test
    void countedLoopsOnSixtyFourBits() {
        String program = HEAD + """
                    for i: int in int$from_to(9223372036854775806, 9223372036854775807) do
                        stream$puts(po, int$unparse(i) || " ")
                    end
                    stream$putl(po, "")
                    for i: int in int$from_to_by(9223372036854775800, 9223372036854775807, 5) do
                        stream$puts(po, int$unparse(i) || " ")
                    end
                    stream$putl(po, "")
                    end start_up
                """;
        check(program, 64, "9223372036854775806 9223372036854775807 \n9223372036854775800 9223372036854775805 \n", 0);
    }

    @Test
    void theBodyDoesNotChangeTheIteration() {
        String program = HEAD + """
                    for i: int in int$from_to_by(10, 1, -3) do
                        stream$puts(po, int$unparse(i) || " ")
                        i := 100
                    end
                    for i: int in int$from_to(5, 4) do
                        stream$puts(po, "never")
                    end
                    stream$putl(po, "")
                    end start_up
                """;
        check(program, "10 7 4 1 \n");
    }

    @Test
    void breakAndContinue() {
        String program = HEAD + """
                    i: int := 0
                    while true do
                        i := i + 1
                        if i // 2 = 0 then continue end
                        if i > 7 then break end
                        for k: int in int$from_to(1, 10) do
                            if k > 2 then break end
                            if k = 1 then continue end
                            stream$puts(po, int$unparse(i) || "." || int$unparse(k) || " ")
                        end
                    end
                    stream$putl(po, "")
                    end start_up
                """;
        check(program, "1.2 3.2 5.2 7.2 \n");
    }

    @Test
    void severalResultsSurviveRecursion() {
        String program = HEAD + """
                    a, b: int := pair(5)
                    stream$putl(po, int$unparse(a) || " " || int$unparse(b))
                    x, y, z: string := three()
                    stream$putl(po, x || y || z)
                    end start_up

                pair = proc (n: int) returns (int, int)
                    if n = 0 then return (0, 0) end
                    % the second value is computed by a call that sets the result fields itself
                    p, q: int := pair(n - 1)
                    return (n, n + q + second(n - 1))
                    end pair

                second = proc (n: int) returns (int)
                    p, q: int := pair(n)
                    return (q)
                    end second

                three = proc () returns (string, string, string)
                    return ("a", "b", "c")
                    end three
                """;
        check(program, "5 57\nabc\n");
    }

    @Test
    void aRoutineWithoutReturnFails() {
        String program = HEAD + """
                    stream$putl(po, int$unparse(f(1)))
                    end start_up

                f = proc (n: int) returns (int)
                    if n > 1 then return (n) end
                    end f
                """;
        check(program, 32, "", 255);
    }

    @Test
    void unhandledExceptionsOfOperationsBecomeFailures() {
        String program = HEAD + """
                    stream$putl(po, "before")
                    stream$putl(po, int$unparse(int$parse("x")))
                    end start_up
                """;
        check(program, 32, "before\n", 255);
    }

    @Test
    void constantsAndConditions() {
        String program = """
                big = 2147483647
                half = 0.5
                start_up = proc ()
                    po: stream := stream$primary_output()
                    r: real := half * 3.0
                    c: char := 'x'
                    zero: int := 0
                    b: bool := big > 0 cand c = 'x' cor 1 / zero = 1
                    if ~b then stream$putl(po, "wrong") end
                    stream$putl(po, real$unparse(r) || " " || string$c2s(c))
                    stream$putl(po, int$unparse(big))
                    end start_up
                """;
        check(program, "1.500000e+00 x\n2147483647\n");
    }
}
