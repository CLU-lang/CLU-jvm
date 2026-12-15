package org.clu.interp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigInteger;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.clu.LanguageOptions;
import org.clu.source.SourceText;
import org.junit.jupiter.api.Test;

/**
 * Compares the bytecode back end with the interpreter on the operations of arrays, sequences,
 * records, structs, oneofs and variants that the back end translates itself, on the tagcase
 * statement and on the loops over the elements and indexes of arrays and sequences. Both back
 * ends must give the same output, error output and exit status, with 32-bit and with 64-bit
 * {@code int}. Programs that end with a failure test one edge each.
 */
class AggregateOpsTest {

    private static final String TYPES = """
            point = record[x, y: int]
            pair = struct[name: string, n: int]
            shape = oneof[circle: real, square: int, none: null]
            slot = variant[a: int, b: string]
            mixed = oneof[i: int, c: char, b: bool, s: string]

            box = cluster is make, get
                rep = int
                make = proc (n: int) returns (cvt)
                    return (n)
                end make
                get = proc (b: cvt) returns (int)
                    return (b)
                end get
            end box

            trace = proc (s: string, v: int) returns (int)
                stream$putl(stream$primary_output(), "eval " || s)
                return (v)
            end trace

            show_bool = proc (b: bool) returns (string)
                if b then return ("true") else return ("false") end
            end show_bool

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
        return TYPES + "start_up = proc ()\n    po: stream := stream$primary_output()\n" + body + "end start_up\n";
    }

    private void both(String body) {
        compare(program(body), 32);
        compare(program(body), 64);
    }

    private static final String ARRAYS = """
                a: array[int] := array[int]$[5: 10, 20, 30]
                stream$putl(po, int$unparse(array[int]$low(a)) || " " || int$unparse(array[int]$high(a))
                    || " " || int$unparse(array[int]$size(a)) || " " || show_bool(array[int]$empty(a)))
                a[6] := 21
                array[int]$addh(a, 40)
                array[int]$addl(a, 0)
                for x: int in array[int]$elements(a) do
                    if x = 21 then continue end
                    stream$puts(po, int$unparse(x) || " ")
                end
                stream$putl(po, "")
                for i: int in array[int]$indexes(a) do
                    stream$puts(po, int$unparse(i) || " ")
                    if i = 7 then break end
                end
                stream$putl(po, "")
                h: int := array[int]$remh(a)
                l: int := array[int]$reml(a)
                stream$putl(po, int$unparse(h) || " " || int$unparse(l) || " " || int$unparse(array[int]$top(a))
                    || " " || int$unparse(array[int]$bottom(a)) || " " || int$unparse(array[int]$low(a)))
                c: array[int] := array[int]$create(-3)
                array[int]$addh(c, 7)
                stream$putl(po, int$unparse(c[-3]) || " " || int$unparse(array[int]$high(c)))
                e: array[string] := array[string]$new()
                stream$putl(po, show_bool(array[string]$empty(e)) || " " || int$unparse(array[string]$high(e)))
                stream$putl(po, int$unparse(a[100])) except when bounds: stream$putl(po, "bounds fetch") end
                a[0] := 1 except when bounds: stream$putl(po, "bounds store") end
                s: string := array[string]$remh(e) except when bounds: stream$putl(po, "bounds remh") end
                s := array[string]$reml(e) except when bounds: stream$putl(po, "bounds reml") end
                s := array[string]$top(e) except when bounds: stream$putl(po, "bounds top") end
                s := array[string]$bottom(e) except when bounds: stream$putl(po, "bounds bottom") end
                rs: array[real] := array[real]$[1.5, -2.25]
                array[real]$addh(rs, rs[1] * 2.0)
                for r: real in array[real]$elements(rs) do stream$puts(po, real$unparse(r) || " ") end
                bs: array[bool] := array[bool]$[true, false]
                bs[2] := ~bs[1]
                cs: array[char] := array[char]$['x', 'y']
                array[char]$addl(cs, 'w')
                stream$putl(po, show_bool(bs[2]) || " " || string$c2s(cs[0]) || string$c2s(array[char]$remh(cs)))
                ss: array[string] := array[string]$["p", "q"]
                ss[1] := ss[1] || ss[2]
                for w: string in array[string]$elements(ss) do stream$puts(po, w || ";") end
                xs: array[box] := array[box]$[box$make(4), box$make(5)]
                array[box]$addh(xs, box$make(6))
                for b: box in array[box]$elements(xs) do stream$puts(po, int$unparse(box$get(b)) || ",") end
                stream$putl(po, int$unparse(box$get(array[box]$reml(xs))))
                nested: array[array[int]] := array[array[int]]$[array[int]$[1], array[int]$[]]
                array[int]$addh(nested[2], 9)
                stream$putl(po, int$unparse(nested[2][1] + nested[1][1]))
            """;

    @Test
    void arrays() {
        both(ARRAYS);
        assertNoDifferences();
    }

    @Test
    void sequences() {
        both("""
                    q: sequence[int] := sequence[int]$[3, 1, 4]
                    stream$putl(po, int$unparse(sequence[int]$size(q)) || " " || int$unparse(q[2]))
                    for x: int in sequence[int]$elements(q) do
                        if x = 1 then continue end
                        stream$puts(po, int$unparse(x) || " ")
                    end
                    for i: int in sequence[int]$indexes(q) do stream$puts(po, int$unparse(i) || " ") end
                    stream$putl(po, int$unparse(q[9])) except when bounds: stream$putl(po, "bounds") end
                    stream$putl(po, int$unparse(q[0])) except when bounds: stream$putl(po, "bounds 0") end
                    e: sequence[string] := sequence[string]$new()
                    stream$putl(po, int$unparse(sequence[string]$size(e)))
                    ws: sequence[string] := sequence[string]$["a", "bc"]
                    for w: string in sequence[string]$elements(ws) do stream$puts(po, w) end
                    cs: sequence[char] := sequence[char]$['k', 'l']
                    rs: sequence[real] := sequence[real]$[0.5]
                    xs: sequence[box] := sequence[box]$[box$make(8)]
                    stream$putl(po, string$c2s(cs[2]) || real$unparse(rs[1]) || int$unparse(box$get(xs[1])))
                    for b: box in sequence[box]$elements(xs) do stream$putl(po, int$unparse(box$get(b))) end
                """);
        assertNoDifferences();
    }

    @Test
    void recordsAndStructs() {
        both("""
                    p: point := point${y: trace("y", 2), x: trace("x", 1)}
                    p.x := p.x + 10
                    stream$putl(po, int$unparse(p.x) || "," || int$unparse(p.y))
                    q: point := point${x, y: trace("both", 7)}
                    point$set_y(q, point$get_x(q) * 3)
                    stream$putl(po, int$unparse(q.x) || "," || int$unparse(q.y))
                    s: pair := pair${n: 3, name: "abc"}
                    stream$putl(po, s.name || int$unparse(s.n))
                    ps: array[point] := array[point]$[p, q]
                    ps[2].x := 0
                    stream$putl(po, int$unparse(q.x))
                """);
        assertNoDifferences();
    }

    @Test
    void oneofsVariantsAndTagcase() {
        both("""
                    shapes: array[shape] := array[shape]$[shape$make_circle(1.5), shape$make_square(4),
                        shape$make_none(nil)]
                    for sh: shape in array[shape]$elements(shapes) do
                        tagcase sh
                            tag circle (r: real): stream$putl(po, "circle " || real$unparse(r))
                            tag square (n: int): stream$putl(po, "square " || int$unparse(n))
                            others: stream$putl(po, "other")
                        end
                    end
                    stream$putl(po, show_bool(shape$is_circle(shapes[1])) || show_bool(shape$is_none(shapes[1])))
                    stream$putl(po, int$unparse(shape$value_square(shapes[2])))
                    stream$putl(po, int$unparse(shape$value_square(shapes[1])))
                        except when wrong_tag: stream$putl(po, "wrong_tag") end
                    v: slot := slot$make_a(1)
                    slot$change_b(v, "x")
                    tagcase v
                        tag a (n: int): stream$putl(po, "a " || int$unparse(n))
                        tag b (t: string): stream$putl(po, "b " || t)
                    end
                    ms: sequence[mixed] := sequence[mixed]$[mixed$make_i(-5), mixed$make_c('z'),
                        mixed$make_b(true), mixed$make_s("str")]
                    for m: mixed in sequence[mixed]$elements(ms) do
                        tagcase m
                            tag i (n: int): stream$puts(po, int$unparse(n))
                            tag c (ch: char): stream$puts(po, string$c2s(ch))
                            tag b, s: stream$puts(po, "?")
                        end
                    end
                    stream$putl(po, "")
                    for m: mixed in sequence[mixed]$elements(ms) do
                        tagcase m
                            tag b (t: bool): stream$putl(po, show_bool(t))
                            others: stream$puts(po, ".")
                        end
                    end
                """);
        assertNoDifferences();
    }

    /**
     * Fetch, store and the loop over the elements of arrays whose bounds lie at the ends of the
     * range of int, with indexes on both sides of them. Both back ends share the array class,
     * so the expected results are computed here, not taken from the interpreter.
     */
    @Test
    void boundsAtTheEdges() {
        for (int bits : new int[] { 32, 64 }) {
            BigInteger max = BigInteger.TWO.pow(bits - 1).subtract(BigInteger.ONE);
            BigInteger min = max.negate().subtract(BigInteger.ONE);
            List<BigInteger> lows = List.of(min, min.add(BigInteger.ONE), BigInteger.valueOf(-1), BigInteger.ZERO,
                    BigInteger.ONE, max.subtract(BigInteger.TWO), max);
            StringBuilder p = new StringBuilder("""
                    probe = proc (a: array[int], i: int) returns (string)
                        begin
                            v: int := a[i]
                            a[i] := v + 1
                            return (int$unparse(a[i]))
                        end except when bounds: return ("!") end
                    end probe

                    count = proc (a: array[int]) returns (int)
                        n: int := 0
                        for x: int in array[int]$elements(a) do n := n + x end
                        return (n)
                    end count

                    start_up = proc ()
                        po: stream := stream$primary_output()
                    """);
            StringBuilder expected = new StringBuilder();
            for (BigInteger low : lows) {
                for (int size : new int[] { 0, 1, 3 }) {
                    BigInteger high = low.add(BigInteger.valueOf(size - 1));
                    if (high.compareTo(max) > 0) {
                        continue;
                    }
                    // fill with no elements at the least int is a failure, as in PCLU: create
                    p.append(size == 0 ? "    a := array[int]$create(" + literal(low, min) + ")\n"
                            : "    a := array[int]$fill(" + literal(low, min) + ", " + size + ", 7)\n");
                    p.append("    stream$puts(po, int$unparse(count(a)))\n");
                    expected.append(7 * size);
                    List<BigInteger> indexes = new ArrayList<>(List.of(min, min.add(BigInteger.ONE),
                            BigInteger.valueOf(-1), BigInteger.ZERO, BigInteger.ONE, max.subtract(BigInteger.ONE), max,
                            low.subtract(BigInteger.ONE), low, high, high.add(BigInteger.ONE)));
                    for (BigInteger i : indexes) {
                        if (i.compareTo(min) < 0 || i.compareTo(max) > 0) {
                            continue;
                        }
                        p.append("    stream$puts(po, \" \" || probe(a, ").append(literal(i, min)).append("))\n");
                        boolean in = i.compareTo(low) >= 0 && i.compareTo(high) <= 0;
                        expected.append(' ').append(in ? "8" : "!");
                        // a store made the element 8; put it back
                        if (in) {
                            p.append("    a[").append(literal(i, min)).append("] := 7\n");
                        }
                    }
                    p.append("    stream$putl(po, \"\")\n");
                    expected.append('\n');
                }
            }
            p.insert(p.indexOf("    po: stream"), "    a: array[int]\n");
            p.append("end start_up\n");
            String program = p.toString();
            for (ProgramRunner.Backend backend : ProgramRunner.Backend.basic()) {
                ProgramRunner.Result r = ProgramRunner.run(new SourceText("test.clu", program), List.of(), Path.of("."),
                        new LanguageOptions(bits), new byte[0], List.of(), backend);
                assertEquals(expected.toString(), r.outText(), backend + ", " + bits + " bits: " + r.errText());
            }
        }
    }

    /** An int literal, with the least int written as an expression. */
    private static String literal(BigInteger v, BigInteger min) {
        return v.equals(min) ? "(" + min.add(BigInteger.ONE) + " - 1)" : v.signum() < 0 ? "(" + v + ")" : v.toString();
    }

    /** Edges that end the program: each in a program of its own. */
    @Test
    void failures() {
        both("""
                    a: array[int] := array[int]$[1, 2, 3]
                    for x: int in array[int]$elements(a) do
                        stream$putl(po, int$unparse(x))
                        n: int := array[int]$remh(a)
                    end
                """);
        both("""
                    a: array[int] := array[int]$[1, 2]
                    stream$putl(po, int$unparse(a[3]))
                """);
        both("""
                    s: shape := shape$make_square(1)
                    stream$putl(po, real$unparse(shape$value_circle(s)))
                """);
        both("""
                    e: array[point] := array[point]$new()
                    p: point := array[point]$remh(e)
                """);
        String[][] edges = { { "2147483647", "(-2147483647 - 1)" },
                { "9223372036854775807", "(-9223372036854775807 - 1)" } };
        for (int w = 0; w < 2; w++) {
            int bits = w == 0 ? 32 : 64;
            String max = edges[w][0];
            String min = edges[w][1];
            compare(program("    a: array[int] := array[int]$[" + max + ": 1]\n"
                    + "    stream$putl(po, int$unparse(array[int]$high(a)))\n"
                    + "    b: array[int] := array[int]$[" + max + ": 1, 2]\n"), bits);
            compare(program("    a: array[int] := array[int]$create(" + max + ")\n"
                    + "    array[int]$addh(a, 1)\n    stream$putl(po, \"one\")\n    array[int]$addh(a, 2)\n"), bits);
            compare(program("    a: array[string] := array[string]$create(" + min + ")\n"
                    + "    stream$putl(po, int$unparse(array[string]$high(a)))\n"
                    + "    array[string]$addh(a, \"x\")\n    stream$putl(po, \"one\")\n"
                    + "    array[string]$addl(a, \"y\")\n"), bits);
            compare(program("    a: array[int] := array[int]$create(" + min + " + 1)\n"
                    + "    array[int]$addl(a, 1)\n    stream$putl(po, int$unparse(array[int]$low(a)))\n"
                    + "    array[int]$addl(a, 2)\n"), bits);
        }
        assertNoDifferences();
    }
}
