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
 * Compares the bytecode back end with the interpreter on the operations of the library that
 * both invoke as methods of the runtime: the operations of arrays and sequences beyond element
 * access, the conversions of strings, the operations of streams, the bit operations, the
 * mathematical routines and {@code random}. Both back ends must give the same output, error
 * output and exit status, with 32-bit and with 64-bit {@code int}. A program that ends with a
 * failure tests one edge.
 */
class LibraryOpsTest {

    private static final String PRELUDE = """
            show_bool = proc (b: bool) returns (string)
                if b then return ("true") else return ("false") end
            end show_bool

            show_ints = proc (a: array[int]) returns (string)
                s: string := "[" || int$unparse(array[int]$low(a)) || ":"
                for x: int in array[int]$elements(a) do s := s || " " || int$unparse(x) end
                return (s || "]")
            end show_ints

            show_seq = proc (q: sequence[int]) returns (string)
                s: string := "<"
                for x: int in sequence[int]$elements(q) do s := s || " " || int$unparse(x) end
                return (s || " >")
            end show_seq

            box = cluster is make, get
                rep = int
                make = proc (n: int) returns (cvt)
                    return (n)
                end make
                get = proc (b: cvt) returns (int)
                    return (b)
                end get
            end box

            """;

    private final List<String> differences = new ArrayList<>();
    private int programs;

    private void compare(String program, int intBits) {
        programs++;
        LanguageOptions options = new LanguageOptions(intBits);
        ProgramRunner.Result[] r = new ProgramRunner.Result[2];
        for (ProgramRunner.Backend backend : ProgramRunner.Backend.values()) {
            r[backend.ordinal()] = ProgramRunner.run(new SourceText("test.clu", program), List.of(), Path.of("."),
                    options, "first line\nsecond\n".getBytes(java.nio.charset.StandardCharsets.ISO_8859_1),
                    List.of("alpha", "beta"), backend);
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
        return PRELUDE + "start_up = proc ()\n    po: stream := stream$primary_output()\n" + body + "end start_up\n";
    }

    private void both(String body) {
        compare(program(body), 32);
        compare(program(body), 64);
    }

    /** Each line is a program of its own that may end with a failure. */
    private void eachLine(String lines) {
        for (String line : lines.strip().split("\n")) {
            both("    " + line + "\n    stream$putl(po, \"done\")\n");
        }
    }

    @Test
    void arrays() {
        both("""
                a: array[int] := array[int]$fill(-2, 4, 7)
                stream$putl(po, show_ints(a))
                array[int]$set_low(a, 10)
                array[int]$trim(a, 11, 2)
                stream$putl(po, show_ints(a))
                array[int]$trim(a, 13, 5)
                stream$putl(po, show_ints(a))
                b: array[int] := array[int]$predict(3, 100)
                array[int]$addh(b, 1)
                stream$putl(po, show_ints(b))
                c: array[int] := array[int]$create(-5)
                stream$putl(po, show_ints(c) || int$unparse(array[int]$high(c)))
                d: array[int] := array[int]$cons(sequence[int]$[4, 5, 6])
                e: array[int] := array[int]$cons2(0, sequence[int]$[4, 5, 6])
                stream$putl(po, show_ints(d) || show_ints(e))
                f: array[int] := array[int]$copy1(e)
                f[0] := 9
                stream$putl(po, show_ints(e) || show_ints(f) || show_bool(e = f) || show_bool(e = e))
                s: array[string] := array[string]$fill(1, 2, "x")
                stream$putl(po, s[1] || s[2])
                r: array[real] := array[real]$fill(0, 2, 1.5)
                stream$putl(po, real$unparse(r[1]))
                k: array[bool] := array[bool]$fill(0, 1, true)
                stream$putl(po, show_bool(k[0]))
                h: array[char] := array[char]$fill(0, 3, 'z')
                stream$putl(po, string$ac2s(h))
                x: array[box] := array[box]$fill(1, 2, box$make(3))
                stream$putl(po, int$unparse(box$get(x[2])))
                array[int]$trim(a, 0, 1) except when bounds: stream$putl(po, "bounds") end
                array[int]$trim(a, 13, -1) except when negative_size: stream$putl(po, "negative_size") end
                z: array[int] := array[int]$fill(1, -1, 0) except when negative_size: stream$putl(po, "neg fill") end
                """);
        eachLine("""
                a: array[int] := array[int]$fill(2147483647, 2, 0)
                a: array[int] := array[int]$fill(1, 2147483647, 0)
                a: array[int] := array[int]$new() array[int]$set_low(a, 2147483647) array[int]$addh(a, 1) array[int]$addh(a, 2)
                a: array[int] := array[int]$cons2(2147483647, sequence[int]$[1, 2])
                a: array[int] := array[int]$[1, 2] array[int]$set_low(a, 2147483647)
                a: array[int] := array[int]$predict(-2147483647 - 1, -5) array[int]$addh(a, 1)
                """);
        assertNoDifferences();
    }

    @Test
    void sequences() {
        both("""
                q: sequence[int] := sequence[int]$e2s(5)
                q := sequence[int]$addh(q, 6)
                q := sequence[int]$addl(q, 4)
                stream$putl(po, show_seq(q) || show_seq(sequence[int]$cons(q)))
                stream$putl(po, show_seq(sequence[int]$subseq(q, 2, 5)) || show_seq(sequence[int]$subseq(q, 4, 0))
                    || show_seq(sequence[int]$subseq(q, 1, 3)))
                stream$putl(po, show_seq(sequence[int]$replace(q, 3, 0)) || show_seq(q))
                stream$putl(po, int$unparse(sequence[int]$bottom(q)) || int$unparse(sequence[int]$top(q)))
                stream$putl(po, show_seq(sequence[int]$remh(q)) || show_seq(sequence[int]$reml(q)))
                stream$putl(po, show_seq(sequence[int]$concat(q, q)) || show_seq(sequence[int]$fill(3, 1)))
                stream$putl(po, show_bool(sequence[int]$empty(q)) || show_bool(sequence[int]$empty(sequence[int]$new())))
                a: array[int] := sequence[int]$s2a(q)
                a[1] := 0
                stream$putl(po, show_ints(a) || show_seq(sequence[int]$a2s(a)))
                s: sequence[string] := sequence[string]$fill(2, "y")
                s := sequence[string]$addh(s, "z")
                stream$putl(po, sequence[string]$top(s) || sequence[string]$bottom(s))
                r: sequence[real] := sequence[real]$e2s(2.5)
                stream$putl(po, real$unparse(sequence[real]$top(sequence[real]$addl(r, 1.0))))
                c: sequence[char] := sequence[char]$fill(2, 'c')
                stream$putl(po, string$sc2s(c))
                b: sequence[box] := sequence[box]$e2s(box$make(8))
                stream$putl(po, int$unparse(box$get(sequence[box]$top(b))))
                e: sequence[int] := sequence[int]$new()
                x: int := sequence[int]$top(e) except when bounds: stream$putl(po, "top bounds") end
                x := sequence[int]$bottom(e) except when bounds: stream$putl(po, "bottom bounds") end
                e := sequence[int]$remh(e) except when bounds: stream$putl(po, "remh bounds") end
                e := sequence[int]$reml(e) except when bounds: stream$putl(po, "reml bounds") end
                e := sequence[int]$replace(q, 0, 1) except when bounds: stream$putl(po, "replace bounds") end
                e := sequence[int]$subseq(q, 0, 1) except when bounds: stream$putl(po, "subseq bounds") end
                e := sequence[int]$subseq(q, 5, 1) except when bounds: stream$putl(po, "subseq bounds 2") end
                e := sequence[int]$subseq(q, 2, -1) except when negative_size: stream$putl(po, "subseq neg") end
                e := sequence[int]$fill(-1, 0) except when negative_size: stream$putl(po, "fill neg") end
                """);
        assertNoDifferences();
    }

    @Test
    void strings() {
        both("""
                a: array[char] := string$s2ac("abc")
                array[char]$addh(a, 'd')
                stream$putl(po, string$ac2s(a) || int$unparse(array[char]$low(a)))
                array[char]$set_low(a, 5)
                array[char]$reml(a)
                stream$putl(po, string$ac2s(a))
                q: sequence[char] := string$s2sc("xyz")
                stream$putl(po, string$sc2s(sequence[char]$addl(q, 'w')) || string$ac2s(string$s2ac("")))
                """);
        assertNoDifferences();
    }

    @Test
    void bits() {
        both("""
                stream$putl(po, int$unparse(i_and(12, 10)) || " " || int$unparse(i_or(12, 10)) || " "
                    || int$unparse(i_xor(12, 10)) || " " || int$unparse(i_not(12)))
                stream$putl(po, int$unparse(i_shift(3, 4)) || " " || int$unparse(i_shift(-17, -2)) || " "
                    || int$unparse(i_shift(5, -100)) || " " || int$unparse(i_rotate(1, -1)))
                stream$putl(po, int$unparse(i_get(4095, 7, 4)) || " " || int$unparse(i_set(0, 7, 4, 15)) || " "
                    || show_bool(i_get1(5, 2)) || " " || int$unparse(i_set1(0, 3, true)))
                stream$putl(po, int$unparse(i_first1(1024)) || " " || int$unparse(i_first1(-1)) || " "
                    || int$unparse(i_last1(1024)))
                stream$putl(po, int$unparse(hash("hello", 97)) || " " || int$unparse(hash("", 5)) || " "
                    || int$unparse(hash("ab", 0)) || " " || int$unparse(hash_int(-1, 1000)) || " "
                    || int$unparse(hash_int(12345, -7)))
                x: int := i_shift(1, 62) except when overflow: stream$putl(po, "shift overflow") end
                x := i_shift(-1, 70) except when overflow: stream$putl(po, "shift overflow 2") end
                x := i_get(1, 0, 0) except when illegal_size: stream$putl(po, "illegal_size") end
                x := i_get(1, 64, 1) except when bounds: stream$putl(po, "get bounds") end
                x := i_set(1, 3, 5, 0) except when bounds: stream$putl(po, "set bounds") end
                b: bool := i_get1(1, -1) except when bounds: stream$putl(po, "get1 bounds") end
                x := i_set1(1, 99, false) except when bounds: stream$putl(po, "set1 bounds") end
                x := i_first1(0) except when none: stream$putl(po, "first1 none") end
                x := i_last1(0) except when none: stream$putl(po, "last1 none") end
                """);
        assertNoDifferences();
    }

    @Test
    void mathematics() {
        both("""
                stream$putl(po, real$unparse(sqrt(2.0)) || " " || real$unparse(exp(1.0)) || " "
                    || real$unparse(log(10.0)) || " " || real$unparse(sin(1.0)) || " " || real$unparse(cos(1.0))
                    || " " || real$unparse(tan(1.0)))
                r: real := sqrt(-1.0) except when complex_result: stream$putl(po, "complex_result") end
                r := exp(100.0) except when overflow: stream$putl(po, "exp overflow") end
                r := exp(-200.0) except when underflow: stream$putl(po, "exp underflow") end
                r := log(0.0) except when undefined: stream$putl(po, "log undefined") end
                r := log(-1.0) except when undefined: stream$putl(po, "log undefined 2") end
                """);
        assertNoDifferences();
    }

    @Test
    void random() {
        both("""
                for i: int in int$from_to(1, 5) do stream$puts(po, int$unparse(random$next(1000)) || " ") end
                random$reset()
                stream$puts(po, int$unparse(random$next(1000)) || " ")
                random$seed(12345)
                stream$putl(po, int$unparse(random$next(7)))
                """);
        eachLine("""
                x: int := random$next(0)
                """);
        assertNoDifferences();
    }

    @Test
    void streams() {
        both("""
                i: stream := stream$create_input("ab\\ncd\\n\\nlast")
                stream$putl(po, string$c2s(stream$peekc(i)) || string$c2s(stream$getc(i)) || "|" || stream$getl(i)
                    || "|" || int$unparse(stream$get_lineno(i)))
                stream$putl(po, stream$gets(i, "\\n") || "|" || string$c2s(stream$getc(i)) || "|" || stream$getl(i))
                stream$putl(po, stream$getl(i) || "|" || show_bool(stream$empty(i)) || show_bool(stream$pending(i)))
                s: string := stream$getl(i) except when end_of_file: stream$putl(po, "end_of_file") end
                c: char := stream$getc(i) except when end_of_file: stream$putl(po, "end_of_file c") end
                o: stream := stream$create_output()
                stream$putright(o, "ab", 5)
                stream$putleft(o, "cd", 4)
                stream$putzero(o, "-12", 6)
                stream$putspace(o, 2)
                stream$putc(o, 'x')
                stream$putl(o, "")
                stream$putl(po, stream$get_contents(o) || "|")
                stream$putright(o, "abc", 2)
                stream$putl(po, stream$get_contents(o) || "|")
                stream$putleft(o, "x", -1) except when negative_field_width: stream$putl(po, "negative_field_width") end
                stream$putl(po, show_bool(stream$can_read(i)) || show_bool(stream$can_write(i)) || show_bool(stream$can_read(o))
                    || show_bool(stream$can_write(o)) || show_bool(o = o) || show_bool(o = i)
                    || show_bool(stream$similar(o, stream$copy(o))))
                stream$close(i)
                stream$putl(po, show_bool(stream$is_closed(i)) || show_bool(stream$is_closed(o)))
                stream$putl(po, stream$getl(stream$primary_input()))
                stream$putl(po, stream$gets(stream$primary_input(), "\\n") || "|" || stream$getl(stream$primary_input()))
                e: stream := stream$error_output()
                stream$putl(e, "to error")
                stream$putl(po, show_bool(stream$is_terminal(po)) || show_bool(stream$get_input_buffered(po))
                    || show_bool(stream$get_output_buffered(po)) || show_bool(stream$get_eof_flag(po))
                    || stream$get_prompt(po) || stream$get_rescan(po))
                n: int := stream$get_line_length(po) except when no_limit: stream$putl(po, "no_limit") end
                stream$set_rescan(po, "x") except when not_possible(why: string): stream$putl(po, why) end
                stream$modify_display(po, "x") except when not_possible(why: string): stream$putl(po, why) end
                stream$set_input_buffered(stream$primary_input(), false)
                    except when not_possible(why: string): stream$putl(po, why) end
                stream$set_eof_flag(po, true) except when not_possible(why: string): stream$putl(po, why) end
                stream$putl(po, show_bool(stream$display(po, "x")))
                stream$set_prompt(po, "> ")
                stream$set_lineno(po, 4)
                stream$putl(po, show_bool(stream$equal(po, stream$primary_output())))
                """);
        assertNoDifferences();
    }

    @Test
    void environment() {
        both("""
                for a: string in sequence[string]$elements(get_argv()) do stream$puts(po, a || ",") end
                stream$putl(po, get_jcl() || "|" || working_dir() || "|")
                set_argv(sequence[string]$["x"])
                stream$putl(po, get_jcl() || int$unparse(sequence[string]$size(get_argv())))
                stream$putl(po, show_bool(connected_dir() = connected_dir()) || show_bool(user_name() = user_name())
                    || int$unparse(gc()) || int$unparse(_get_version()))
                n: int := _get_max_heap() except when not_applicable: stream$putl(po, "not_applicable") end
                _set_min_gc(5) except when not_applicable: stream$putl(po, "not_applicable 2") end
                _gc_control(0, 0) except when illegal: stream$putl(po, "illegal") end
                """);
        eachLine("""
                _exit(3)
                quit_()
                """);
        assertNoDifferences();
    }
}
