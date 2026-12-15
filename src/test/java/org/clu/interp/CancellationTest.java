package org.clu.interp;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import org.clu.LanguageOptions;
import org.clu.source.SourceText;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * A program on the bytecode back end that a test runs with checks for an interrupt stops soon
 * after its thread is interrupted, in every kind of loop. The checks run once in a few thousand
 * iterations of a loop, so each program here would run for minutes without them.
 */
class CancellationTest {

    private static final String PROGRAMS_HEAD = """
            spin = iter (n: int) yields (int)
                while true do yield (n) end
            end spin

            start_up = proc ()
                po: stream := stream$primary_output()
                stream$putl(po, "started")
            """;

    @ParameterizedTest
    @ValueSource(strings = {
            // while
            "    n: int := 0\n    while true do n := (n + 1) // 7 end\n",
            // counted loops
            "    n: int := 0\n    for i: int in int$from_to(1, 2000000000) do\n"
                    + "        for j: int in int$from_to_by(1, 2000000000, 1) do n := j // 7 end\n    end\n",
            // the elements and indexes of an array
            "    a: array[int] := array[int]$fill(1, 3000, 1)\n    n: int := 0\n"
                    + "    for x: int in array[int]$elements(a) do\n        for y: int in array[int]$indexes(a) do\n"
                    + "            for z: int in array[int]$elements(a) do n := (n + z) // 7 end\n        end\n    end\n",
            // the characters of a string
            "    s: string := \"x\"\n    for i: int in int$from_to(1, 12) do s := s || s end\n    n: int := 0\n"
                    + "    for c: char in string$chars(s) do\n        for d: char in string$chars(s) do\n"
                    + "            for e: char in string$chars(s) do n := (n + 1) // 7 end\n        end\n    end\n",
            // a loop over an iterator written in CLU
            "    n: int := 0\n    for k: int in spin(3) do n := (n + k) // 7 end\n" })
    void stopsWhenInterrupted(String body) throws InterruptedException {
        String program = PROGRAMS_HEAD + body + "end start_up\n";
        for (int bits : new int[] { 32, 64 }) {
            AtomicReference<ProgramRunner.Result> result = new AtomicReference<>();
            Thread runner = new Thread(() -> result.set(ProgramRunner.run(new SourceText("spin.clu", program),
                    List.of(), Path.of("."), new LanguageOptions(bits), new byte[0], List.of(),
                    ProgramRunner.Backend.JVM)));
            runner.setDaemon(true);
            runner.start();
            Thread.sleep(500);
            assertTrue(runner.isAlive(), bits + " bits: the program ended before it was interrupted: "
                    + (result.get() == null ? "" : result.get().errText()) + "\n" + program);
            runner.interrupt();
            runner.join(10_000);
            assertFalse(runner.isAlive(), bits + " bits: the program did not stop:\n" + program);
        }
    }
}
