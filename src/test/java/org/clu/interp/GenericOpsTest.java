package org.clu.interp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.clu.LanguageOptions;
import org.clu.source.SourceText;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Compares the bytecode back end with the interpreter on the operations of the library that
 * invoke operations of the types of their elements or fields: {@code equal}, {@code similar},
 * {@code similar1}, {@code copy}, {@code fill_copy}, {@code print}, {@code encode} and
 * {@code decode} of arrays, sequences, records, structs, oneofs and variants, {@code print},
 * {@code encode} and {@code decode} of the basic types, and the operations of {@code istream}.
 * The elements include a cluster with operations of its own. Both back ends must give the same
 * output, error output and exit status, with 32-bit and with 64-bit {@code int}.
 */
class GenericOpsTest {

    private static final String PRELUDE = """
            show_bool = proc (b: bool) returns (string)
                if b then return ("true") else return ("false") end
            end show_bool

            nl = proc (ps: pstream)
                pstream$text(ps, "\\n")
            end nl

            box = cluster is make, get, equal, similar, copy, print, encode, decode
                rep = array[int]
                make = proc (n: int) returns (cvt)
                    return (array[int]$[n])
                end make
                get = proc (b: cvt) returns (int)
                    return (b[1])
                end get
                equal = proc (a, b: cvt) returns (bool)
                    return (a = b)
                end equal
                similar = proc (a, b: cvt) returns (bool)
                    return (a[1] = b[1])
                end similar
                copy = proc (b: cvt) returns (cvt)
                    return (array[int]$[b[1]])
                end copy
                print = proc (b: cvt, ps: pstream)
                    pstream$text(ps, "box(" || int$unparse(b[1]) || ")")
                end print
                encode = proc (b: cvt, ist: istream) signals (not_possible(string))
                    if b[1] < 0 then signal not_possible("negative box") end
                    int$encode(b[1], ist) resignal not_possible
                end encode
                decode = proc (ist: istream) returns (cvt) signals (end_of_file, not_possible(string))
                    return (array[int]$[int$decode(ist)]) resignal end_of_file, not_possible
                end decode
            end box

            point = record[x, y: int]
            pair = struct[name: string, value: real]
            shape = oneof[circle: real, dot: point, empty: null]
            cell = variant[n: int, s: string, b: box]
            ai = array[int]
            ab = array[box]
            sb = sequence[box]
            si = sequence[ai]
            rb = record[b: box, n: int]
            sbx = struct[b: box, n: int]
            so = oneof[n: int, s: string]
            vo = variant[n: int, s: string]

            """;

    @TempDir
    Path directory;

    private final List<String> differences = new ArrayList<>();
    private int programs;

    private void compare(String program, int intBits) {
        programs++;
        LanguageOptions options = new LanguageOptions(intBits);
        ProgramRunner.Result[] r = new ProgramRunner.Result[2];
        for (ProgramRunner.Backend backend : ProgramRunner.Backend.values()) {
            r[backend.ordinal()] = ProgramRunner.run(new SourceText("test.clu", program), List.of(), directory,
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
        return PRELUDE + "start_up = proc ()\n    po: stream := stream$primary_output()\n"
                + "    ps: pstream := pstream$create(po, 6, 8)\n" + body + "end start_up\n";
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
    void print() {
        both("""
                ai$print(ai$[3: 1, 2, 3], ps) nl(ps)
                ai$print(ai$new(), ps) nl(ps)
                ai$print(ai$fill(-4, 12, 7), ps) nl(ps)
                array[ai]$print(array[ai]$[ai$[1], ai$[], ai$[0: 5, 6]], ps) nl(ps)
                array[array[array[array[array[array[array[int]]]]]]]$print(
                    array[array[array[array[array[array[array[int]]]]]]]$[
                    array[array[array[array[array[array[int]]]]]]$[array[array[array[array[array[int]]]]]$[
                    array[array[array[array[int]]]]$[array[array[array[int]]]$[array[array[int]]$[
                    array[int]$[1, 2]]]]]]], ps) nl(ps)
                sequence[string]$print(sequence[string]$["a\\nb", "\\"q\\"", "x\\\\y", ""], ps) nl(ps)
                sequence[int]$print(sequence[int]$[], ps) nl(ps)
                sequence[box]$print(sequence[box]$[box$make(1), box$make(-2)], ps) nl(ps)
                point$print(point${x: 1, y: -2}, ps) nl(ps)
                pair$print(pair${name: "n", value: 2.5}, ps) nl(ps)
                record[a, b, c, d, e, f, g, h, i, j: int]$print(record[a, b, c, d, e, f, g, h, i, j: int]${
                    a: 1, b: 2, c: 3, d: 4, e: 5, f: 6, g: 7, h: 8, i: 9, j: 10}, ps) nl(ps)
                shape$print(shape$make_circle(1.0), ps) nl(ps)
                shape$print(shape$make_dot(point${x: 0, y: 0}), ps) nl(ps)
                shape$print(shape$make_empty(nil), ps) nl(ps)
                cell$print(cell$make_b(box$make(4)), ps) nl(ps)
                null$print(nil, ps) bool$print(false, ps) int$print(-2147483647 - 1, ps) real$print(-0.5, ps) nl(ps)
                for i: int in int$from_to(0, 255) do char$print(char$i2c(i), ps) end nl(ps)
                s: string := ""
                for i: int in int$from_to(0, 255) do s := s || string$c2s(char$i2c(i)) end
                string$print(s, ps) nl(ps)
                string$print(string$substr(s, 40, 100), ps) nl(ps)
                stream$print(po, ps) nl(ps)
                stream$print(stream$create_input("x"), ps) nl(ps)
                stream$print(stream$create_output(), ps) nl(ps)
                wide: pstream := pstream$create(po, 2, 3)
                array[ai]$print(array[ai]$[ai$[1, 2, 3, 4], ai$[5], ai$[6], ai$[7]], wide) nl(wide)
                point$print(point${x: 1, y: 2}, wide) nl(wide)
                string$print("abcdefghijklmnopqrstuvwxyzabcdefghijklmnopqrstuvwxyz0123456789", wide) nl(wide)
                """);
        assertNoDifferences();
    }

    @Test
    void equalSimilarCopy() {
        both("""
                a: ab := ab$[box$make(1), box$make(2)]
                b: ab := ab$copy(a)
                stream$putl(po, show_bool(a = b) || show_bool(ab$similar(a, b)) || show_bool(ab$similar1(a, b)))
                b[1] := a[1]
                stream$putl(po, show_bool(ab$similar1(a, b)) || show_bool(ab$similar1(a, ab$copy1(a))))
                ab$set_low(b, 0)
                stream$putl(po, show_bool(ab$similar(a, b)))
                x: ai := ai$[1, 2]
                y: ai := ai$copy(x)
                y[1] := 5
                stream$putl(po, int$unparse(x[1]) || int$unparse(y[1]) || show_bool(ai$similar(x, ai$[1, 2])))
                stream$putl(po, show_bool(ai$similar(ai$[1, 2], ai$[0: 1, 2])) || show_bool(ai$similar(ai$[], ai$[])))
                f: ab := ab$fill_copy(-1, 3, box$make(9))
                stream$putl(po, int$unparse(ab$low(f)) || int$unparse(ab$size(f)) || show_bool(f[0] = f[1])
                    || show_bool(box$similar(f[0], f[1])))
                g: ai := ai$fill_copy(5, 0, 1)
                stream$putl(po, int$unparse(ai$size(g)) || int$unparse(ai$low(g)))
                q: sb := sb$[box$make(1), box$make(2)]
                r: sb := sb$copy(q)
                stream$putl(po, show_bool(q = r) || show_bool(sb$similar(q, r)) || show_bool(q = sb$[q[1], q[2]]))
                stream$putl(po, show_bool(sb$similar(q, sb$[box$make(1)])) || show_bool(sb$equal(sb$[], sb$[])))
                t: sb := sb$fill_copy(2, box$make(3))
                stream$putl(po, int$unparse(sb$size(t)) || show_bool(t[1] = t[2]) || show_bool(sb$similar(t, sb$[box$make(3), box$make(3)])))
                u: si := si$[ai$[1], ai$[2, 3]]
                v: si := si$copy(u)
                v[2][1] := 7
                stream$putl(po, int$unparse(u[2][1]) || int$unparse(v[2][1]) || show_bool(si$similar(u, si$copy(u))))
                p: point := point${x: 1, y: 2}
                p2: point := point$copy(p)
                stream$putl(po, show_bool(p = p2) || show_bool(point$similar(p, p2)) || show_bool(point$similar1(p, p2)))
                p2.y := 3
                stream$putl(po, show_bool(point$similar(p, p2)) || int$unparse(p.y))
                rr: rb := rb${b: box$make(1), n: 2}
                rc: rb := rb$copy(rr)
                stream$putl(po, show_bool(rb$similar(rr, rc)) || show_bool(rb$similar1(rr, rc))
                    || show_bool(rb$similar1(rr, rb$copy1(rr))))
                sv: sbx := sbx${b: box$make(1), n: 2}
                stream$putl(po, show_bool(sv = sbx${b: sv.b, n: 2}) || show_bool(sv = sbx$copy(sv))
                    || show_bool(sbx$similar(sv, sbx$copy(sv))))
                sv2: sbx := sbx$replace_n(sv, 5)
                stream$putl(po, int$unparse(sv2.n) || int$unparse(sv.n) || show_bool(sv2.b = sv.b))
                rs: rb := sbx$s2r(sv)
                sv3: sbx := sbx$r2s(rs)
                stream$putl(po, show_bool(sv3 = sv))
                rb$r_gets_r(rc, rr)
                stream$putl(po, show_bool(rc.b = rr.b))
                rb$r_gets_s(rc, sv2)
                stream$putl(po, int$unparse(rc.n))
                o1: shape := shape$make_dot(p)
                o2: shape := shape$copy(o1)
                stream$putl(po, show_bool(o1 = o2) || show_bool(shape$similar(o1, o2)) || show_bool(o1 = shape$make_dot(p))
                    || show_bool(shape$make_circle(1.0) = shape$make_circle(1.0))
                    || show_bool(shape$make_circle(1.0) = shape$make_empty(nil)))
                c1: cell := cell$make_b(box$make(5))
                c2: cell := cell$copy(c1)
                stream$putl(po, show_bool(c1 = c2) || show_bool(cell$similar(c1, c2)) || show_bool(cell$similar1(c1, c2))
                    || show_bool(cell$similar1(c1, cell$copy1(c1))) || show_bool(c1 = c1))
                cell$v_gets_v(c2, cell$make_n(3))
                stream$putl(po, show_bool(cell$is_n(c2)) || int$unparse(cell$value_n(c2)))
                ov: vo := so$o2v(so$make_s("t"))
                stream$putl(po, vo$value_s(ov) || show_bool(vo$v2o(ov) = so$make_s("t")))
                f1: proctype (int) returns (string) := int$unparse
                stream$putl(po, show_bool(f1 = int$unparse) || show_bool(proctype (int) returns (string)$similar(f1, f1))
                    || f1(4) || proctype (int) returns (string)$copy(f1)(5))
                n1: null := null$copy(nil)
                stream$putl(po, show_bool(n1 = nil) || show_bool(null$similar(nil, nil)))
                """);
        eachLine("""
                a: array[int] := array[int]$fill_copy(2147483647, 2, 0)
                a: array[int] := array[int]$fill_copy(1, -1, 0)
                a: sequence[box] := sequence[box]$fill_copy(-1, box$make(1))
                """);
        assertNoDifferences();
    }

    @Test
    void encodeDecode() {
        both("""
                ist: istream := istream$open(file_name$parse("data.bin"), "write")
                stream$putl(po, show_bool(istream$can_read(ist)) || show_bool(istream$can_write(ist))
                    || show_bool(istream$is_closed(ist)) || show_bool(ist = istream$copy(ist))
                    || show_bool(istream$similar(ist, ist)) || file_name$unparse(istream$get_name(ist)))
                null$encode(nil, ist)
                bool$encode(true, ist)
                int$encode(-2147483647 - 1, ist)
                char$encode('\\377', ist)
                real$encode(-1.5e10, ist)
                string$encode("two\\nlines", ist)
                array[int]$encode(array[int]$[-3: 1, 2, 3], ist)
                array[box]$encode(array[box]$[box$make(4)], ist)
                sequence[array[char]]$encode(sequence[array[char]]$[array[char]$['a'], array[char]$[]], ist)
                point$encode(point${x: 5, y: 6}, ist)
                pair$encode(pair${name: "pi", value: 3.14}, ist)
                shape$encode(shape$make_dot(point${x: 7, y: 8}), ist)
                shape$encode(shape$make_empty(nil), ist)
                cell$encode(cell$make_b(box$make(9)), ist)
                array[box]$encode(array[box]$[box$make(1), box$make(-1)], ist)
                    except when not_possible (why: string): stream$putl(po, "encode: " || why) end
                istream$flush(ist)
                istream$close(ist)
                stream$putl(po, show_bool(istream$is_closed(ist)))
                ist := istream$open(file_name$parse("data.bin"), "read")
                stream$putl(po, show_bool(istream$can_read(ist)) || show_bool(istream$empty(ist)))
                null$print(null$decode(ist), ps)
                bool$print(bool$decode(ist), ps)
                int$print(int$decode(ist), ps)
                char$print(char$decode(ist), ps)
                real$print(real$decode(ist), ps)
                string$print(string$decode(ist), ps) nl(ps)
                array[int]$print(array[int]$decode(ist), ps) nl(ps)
                array[box]$print(array[box]$decode(ist), ps) nl(ps)
                sequence[array[char]]$print(sequence[array[char]]$decode(ist), ps) nl(ps)
                point$print(point$decode(ist), ps) nl(ps)
                pair$print(pair$decode(ist), ps) nl(ps)
                shape$print(shape$decode(ist), ps) nl(ps)
                shape$print(shape$decode(ist), ps) nl(ps)
                cell$print(cell$decode(ist), ps) nl(ps)
                begin
                    array[box]$print(array[box]$decode(ist), ps) nl(ps)
                    end except when not_possible (why: string): stream$putl(po, "decode: " || why)
                               when end_of_file: stream$putl(po, "decode: end_of_file")
                               end
                stream$putl(po, show_bool(istream$empty(ist)))
                istream$reset(ist)
                stream$putl(po, show_bool(istream$empty(ist)))
                b: bool := bool$decode(ist) except when not_possible (why: string): stream$putl(po, "bool: " || why) end
                b := bool$decode(ist) except when not_possible (why: string): stream$putl(po, "bool: " || why) end
                i: int := int$decode(ist)
                c: char := char$decode(ist) except when not_possible (why: string): stream$putl(po, "char: " || why) end
                shape$decode(ist) except when not_possible (why: string): stream$putl(po, "shape: " || why) end
                istream$reset(ist)
                point$decode(ist) except when not_possible (why: string): stream$putl(po, "point: " || why) end
                istream$abort(ist)
                stream$putl(po, show_bool(istream$is_closed(ist)))
                ist := istream$open(file_name$parse("data.bin"), "read")
                for k: int in int$from_to(1, 20) do
                    int$decode(ist)
                    end except when end_of_file: stream$putl(po, "end_of_file")
                                when not_possible (why: string): stream$putl(po, "int: " || why)
                                end
                istream$set_date(ist)
                    except when not_possible (why: string): stream$putl(po, "set_date: " || why) end
                istream$close(ist)
                ist := istream$open(file_name$parse("missing/none.bin"), "read")
                    except when not_possible (why: string): stream$putl(po, "open: " || why) end
                ist := istream$open(file_name$parse("data.bin"), "update")
                    except when not_possible (why: string): stream$putl(po, "open: " || why) end
                w: istream := istream$open(file_name$parse("data.bin"), "append")
                array[int]$encode(array[int]$[], w)
                istream$close(w)
                int$encode(1, w) except when not_possible (why: string): stream$putl(po, "closed: " || why) end
                r: istream := istream$open(file_name$parse("data.bin"), "read")
                int$encode(1, r) except when not_possible (why: string): stream$putl(po, "read only: " || why) end
                """);
        both("""
                ist: istream := istream$open(file_name$parse("wide.bin"), "write")
                n: int := int$parse("4294967296") except when overflow, bad_format: n := 7 end
                int$encode(n, ist)
                array[int]$encode(array[int]$[2147483647: 1], ist)
                sequence[int]$encode(sequence[int]$[1, 2], ist)
                istream$close(ist)
                ist := istream$open(file_name$parse("wide.bin"), "read")
                begin
                    int$print(int$decode(ist), ps) nl(ps)
                    end except when not_possible (why: string): stream$putl(po, "int: " || why) end
                begin
                    array[int]$print(array[int]$decode(ist), ps) nl(ps)
                    end except when not_possible (why: string): stream$putl(po, "array: " || why) end
                sequence[int]$print(sequence[int]$decode(ist), ps) nl(ps)
                """);
        assertNoDifferences();
    }
}
