package org.clu.interp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.MethodModel;
import java.lang.classfile.instruction.InvokeInstruction;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import org.clu.LanguageOptions;
import org.clu.source.SourceText;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * The increments of a counter that the generator adds without the overflow check
 * ({@link org.clu.ir.Counters}): which ones it proves safe, and that the others keep the check.
 * Each case is a routine {@code f} whose only addition is the increment; the test looks for
 * {@code Math.addExact} in its class and compares both back ends on the program, with 32-bit and
 * with 64-bit {@code int}, among them programs where the counter does overflow.
 */
class CounterTest {

    /**
     * Name, the number of increments that keep the overflow check, the body of {@code f}, in which
     * {@code MAX} stands for the largest int of the width.
     */
    static Stream<Arguments> cases() {
        return Stream.of(
                // every increment proven safe
                Arguments.of("elements", 0, """
                        c: int := 0
                        for v: int in array[int]$elements(a) do
                            if v = 0 then c := c + 1 end
                            end
                        """),
                Arguments.of("indexes", 0, """
                        c: int := 0
                        for i: int in array[int]$indexes(a) do
                            if a[i] > 2 then c := c + 1 end
                            end
                        """),
                Arguments.of("chars", 0, """
                        c: int := 0
                        for ch: char in string$chars(s) do
                            if ch = '.' then c := c + 1 end
                            end
                        """),
                Arguments.of("sequence", 0, """
                        c: int := 0
                        for v: int in sequence[int]$elements(sequence[int]$[1, 0, 2, 0]) do
                            if v = 0 then c := c + 1 end
                            end
                        """),
                Arguments.of("from one", 0, """
                        c: int := 0
                        for i: int in int$from_to(1, n) do
                            if i // 3 = 0 then c := c + 1 end
                            end
                        """),
                Arguments.of("start at a - 1", 0, """
                        c: int := 4
                        for i: int in int$from_to(5, n) do
                            c := c + 1
                            end
                        """),
                Arguments.of("one plus c", 0, """
                        c: int := 0
                        for v: int in array[int]$elements(a) do
                            if v > 0 then c := 1 + c end
                            end
                        """),
                Arguments.of("statements between", 0, """
                        c: int := 0
                        x: int := n * 2
                        stream$putl(stream$primary_output(), int$unparse(x))
                        for v: int in array[int]$elements(a) do
                            if v > x then c := c + 1 end
                            end
                        """),
                Arguments.of("one per path", 0, """
                        c: int := 0
                        for v: int in array[int]$elements(a) do
                            if v = 0 then c := c + 1
                            elseif v > 4 then c := c + 1
                            end
                            end
                        """),
                Arguments.of("in a nested block", 0, """
                        c: int := 0
                        for p: int in array[int]$elements(a) do
                            c := 0
                            for v: int in array[int]$elements(a) do
                                if v < p then c := c + 1 end
                                end
                            stream$putl(stream$primary_output(), int$unparse(c))
                            end
                        """),
                // some not proven
                Arguments.of("from zero", 1, """
                        c: int := 0
                        for i: int in int$from_to(0, n) do
                            c := c + 1
                            end
                        """),
                Arguments.of("start too high", 1, """
                        c: int := 5
                        for i: int in int$from_to(5, n) do
                            c := c + 1
                            end
                        """),
                Arguments.of("near the top", 1, """
                        c: int := MAX - 2
                        for i: int in int$from_to(1, 5) do
                            c := c + 1
                            end
                        """),
                Arguments.of("twice per iteration", 2, """
                        c: int := 0
                        for v: int in array[int]$elements(a) do
                            c := c + 1
                            if v = 0 then c := c + 1 end
                            end
                        """),
                Arguments.of("body and handler", 2, """
                        c: int := 0
                        for v: int in array[int]$elements(a) do
                            begin
                                c := c + 1
                                x: int := 10 / v
                                end except when zero_divide: c := c + 1 end
                            end
                        """),
                Arguments.of("nested loop", 1, """
                        c: int := 0
                        for v: int in array[int]$elements(a) do
                            for w: int in array[int]$elements(a) do
                                if v = w then c := c + 1 end
                                end
                            end
                        """),
                Arguments.of("counted in a nested loop too", 2, """
                        c: int := 0
                        for v: int in array[int]$elements(a) do
                            c := c + 1
                            for w: int in array[int]$elements(a) do
                                if v = w then c := c + 1 end
                                end
                            end
                        """),
                Arguments.of("not a constant", 1, """
                        c: int := n
                        for v: int in array[int]$elements(a) do
                            c := c + 1
                            end
                        """),
                Arguments.of("counted before the loop", 2, """
                        c: int := 0
                        c := c + 1
                        for v: int in array[int]$elements(a) do
                            c := c + 1
                            end
                        """),
                Arguments.of("while", 1, """
                        c: int := 0
                        while c < n do
                            c := c + 1
                            end
                        """),
                Arguments.of("by two", 1, """
                        c: int := 0
                        for v: int in array[int]$elements(a) do
                            c := c + 2
                            end
                        """),
                Arguments.of("assigned in the loop", 1, """
                        c: int := 0
                        for v: int in array[int]$elements(a) do
                            c := c + 1
                            if v = 0 then c := v end
                            end
                        """),
                Arguments.of("from_to_by", 1, """
                        c: int := 0
                        for i: int in int$from_to_by(1, n, 2) do
                            c := c + 1
                            end
                        """));
    }

    private static String program(String body, int intBits) {
        String max = intBits == 64 ? "9223372036854775807" : "2147483647";
        return "f = proc (a: array[int], s: string, n: int) returns (int)\n"
                + body.replace("MAX", max).indent(4)
                + "    return (c)\n"
                + "    end f\n"
                + "start_up = proc ()\n"
                + "    po: stream := stream$primary_output()\n"
                + "    stream$putl(po, int$unparse(f(array[int]$[3, 0, 5, 0, 7], \"a.b.c\", 10)))\n"
                + "    end start_up\n";
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("cases")
    void counter(String name, int checked, String body, @TempDir Path dump) {
        for (int bits : new int[] {32, 64}) {
            String program = program(body, bits);
            LanguageOptions options = new LanguageOptions(bits);
            ProgramRunner.Result interp = ProgramRunner.run(new SourceText("test.clu", program), List.of(),
                    Path.of("."), options, new byte[0], List.of(), ProgramRunner.Backend.INTERP);
            assertTrue(interp.status() != -1, () -> "does not compile: " + interp.errText());
            Path dir = dump.resolve("b" + bits);
            ProgramRunner.Result jvm = ProgramRunner.run(new SourceText("test.clu", program), List.of(),
                    Path.of("."), options, new byte[0], List.of(), ProgramRunner.Backend.JVM, dir);
            String where = name + ", " + bits + "-bit int";
            assertEquals(interp.outText(), jvm.outText(), where + ": output");
            assertEquals(interp.errText(), jvm.errText(), where + ": error output");
            assertEquals(interp.status(), jvm.status(), where + ": exit status");
            assertEquals(checked, addExactCalls(dir), where + ": increments f checks for overflow");
        }
    }

    /** The invocations of {@code Math.addExact} in the method {@code f} of the dumped class of {@code f}. */
    private static long addExactCalls(Path dir) {
        try (Stream<Path> files = Files.walk(dir)) {
            Path file = files.filter(p -> p.getFileName().toString().equals("u$2ef.class")).findFirst()
                    .orElseThrow(() -> new AssertionError("no class for f in " + dir));
            ClassModel cm = ClassFile.of().parse(file);
            MethodModel f = cm.methods().stream().filter(m -> m.methodName().equalsString("f")).findFirst()
                    .orElseThrow();
            return f.code().orElseThrow().elementStream()
                    .filter(e -> e instanceof InvokeInstruction i && i.owner().asInternalName().equals("java/lang/Math")
                            && i.name().equalsString("addExact")).count();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
