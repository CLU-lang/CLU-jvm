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
 * Compares the bytecode back end with the interpreter on objects of type {@code any}: the
 * conversions to {@code any} in every place a value goes to a variable of that type, and
 * {@code force}. The conformance test {@code any_force} checks the cases PCLU translates; this
 * test also covers those it does not: multiple assignment and loop variables of type
 * {@code any}, and conversions in parameterized modules. Both back ends must give the same
 * output, error output and exit status, with 32-bit and with 64-bit {@code int}.
 */
class AnyTest {

    private static final String PRELUDE = """
            ai = array[int]
            pt = record[x, y: int]

            box = cluster [t: type] is make, get
                rep = t
                make = proc (v: t) returns (cvt)
                    return (v)
                end make
                get = proc (b: cvt) returns (t)
                    return (b)
                end get
            end box

            holder = cluster [t: type] is make, get, raw
                rep = record[v: any]
                make = proc (v: t) returns (cvt)
                    return (rep${v: v})
                end make
                get = proc (h: cvt) returns (t) signals (wrong_type)
                    return (force[t](h.v)) resignal wrong_type
                end get
                raw = proc (h: cvt) returns (any)
                    return (h.v)
                end raw
            end holder

            tryint = proc (po: stream, a: any)
                stream$puts(po, int$unparse(force[int](a)) || " ")
                    except when wrong_type: stream$puts(po, "wrong_type ")
                    end
            end tryint

            trystr = proc (po: stream, a: any)
                stream$puts(po, force[string](a) || " ")
                    except when wrong_type: stream$puts(po, "wrong_type ")
                    end
            end trystr

            pair = proc () returns (int, string)
                return (7, "seven")
            end pair

            gen = iter () yields (int, string)
                yield (1, "one")
                yield (2, "two")
            end gen

            wrap = proc [t: type] (v: t) returns (any)
                return (v)
            end wrap

            wrap2 = proc [t: type] (v: t) returns (any)
                a: any := v
                return (a)
            end wrap2

            unwrap = proc [t: type] (a: any) returns (t) signals (wrong_type)
                return (force[t](a)) resignal wrong_type
            end unwrap

            each_any = iter [t: type] (s: sequence[t]) yields (any)
                for e: any in sequence[t]$elements(s) do
                    yield (e)
                end
            end each_any

            counter = proc () returns (int)
                own last: any := 0
                n: int := force[int](last) + 1
                last := n
                return (n)
            end counter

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
    void assignmentsAndLoops() {
        both("""
                    i, s: any := pair()
                    tryint(po, i)
                    trystr(po, s)
                    a: any
                    b: string
                    a, b := pair()
                    tryint(po, a)
                    stream$putl(po, b)
                    x, y: any
                    for x, y in gen() do
                        tryint(po, x)
                        trystr(po, y)
                    end
                    tryint(po, x)
                    stream$putl(po, "")
                    for e: any in int$from_to(1, 3) do tryint(po, e) end
                    for e: any in ai$elements(ai$[4, 5]) do tryint(po, e) end
                    for e: any in sequence[string]$elements(sequence[string]$["p", "q"]) do trystr(po, e) end
                    for e: any in ai$indexes(ai$[4, 5]) do tryint(po, e) end
                    for e: any in string$chars("ab") do
                        stream$putc(po, force[char](e))
                    end
                    stream$putl(po, "")
                    it: itertype () yields (int, string) := gen
                    for u: any, v: any in it() do tryint(po, u) trystr(po, v) end
                    for u: any, v: string in it() do tryint(po, u) stream$puts(po, v) end
                    stream$putl(po, "")
                    for e: any in each_any[int](sequence[int]$[8, 9]) do tryint(po, e) end
                    for e: any in each_any[string](sequence[string]$["r"]) do tryint(po, e) trystr(po, e) end
                    stream$putl(po, "")
                    tryint(po, counter())
                    tryint(po, counter())
                    stream$putl(po, "")
                """);
        assertNoDifferences();
    }

    @Test
    void parameterizedModules() {
        both("""
                    tryint(po, wrap[int](11))
                    tryint(po, wrap[string]("s"))
                    tryint(po, wrap2[int](12))
                    tryint(po, wrap[any](wrap[int](13)))
                    stream$putl(po, "")
                    stream$putl(po, int$unparse(unwrap[int](wrap[int](21))))
                    stream$putl(po, unwrap[string](wrap[string]("u")))
                    stream$putl(po, int$unparse(unwrap[int](wrap[string]("u"))))
                        except when wrong_type: stream$putl(po, "wrong_type")
                        end
                    stream$putl(po, int$unparse(ai$size(unwrap[ai](wrap[ai](ai$[1, 2])))))
                    h: holder[int] := holder[int]$make(31)
                    stream$putl(po, int$unparse(holder[int]$get(h)))
                    tryint(po, holder[int]$raw(h))
                    trystr(po, holder[string]$raw(holder[string]$make("hs")))
                    stream$putl(po, "")
                    b: any := box[int]$make(5)
                    stream$putl(po, int$unparse(box[int]$get(force[box[int]](b))))
                    stream$putl(po, int$unparse(box[string]$size(force[box[string]](b))))
                        except when wrong_type: stream$putl(po, "wrong_type")
                        end
                    tryint(po, b)
                    stream$putl(po, "")
                """.replace("box[string]$size(force[box[string]](b))",
                "string$size(box[string]$get(force[box[string]](b)))"));
        assertNoDifferences();
    }

    @Test
    void typesAndForce() {
        both("""
                    r: any := pt${x: 1, y: 2}
                    stream$putl(po, int$unparse(force[record[y, x: int]](r).x))
                    stream$putl(po, int$unparse(force[struct[x, y: int]](r).x))
                        except when wrong_type: stream$putl(po, "struct: wrong_type")
                        end
                    o: any := oneof[a: int, b: string]$make_a(1)
                    tagcase force[oneof[b: string, a: int]](o)
                        tag a (n: int): stream$putl(po, int$unparse(n))
                        others: stream$putl(po, "other")
                    end
                    tagcase force[variant[a: int, b: string]](o)
                        tag a (n: int): stream$putl(po, int$unparse(n))
                        others: stream$putl(po, "other")
                    end
                        except when wrong_type: stream$putl(po, "variant: wrong_type")
                        end
                    p: any := pair
                    i: int, s: string := force[proctype () returns (int, string)](p)()
                    stream$putl(po, s)
                    q: any := gen
                    for i, s in force[itertype () yields (int, string)](q)() do stream$puts(po, s) end
                    stream$putl(po, "")
                    f: proctype (any) returns (string) signals (wrong_type) := force[string]
                    stream$putl(po, f("fs"))
                    g: proctype (any) returns (ai) signals (wrong_type) := force[ai]
                    stream$putl(po, int$unparse(ai$size(g(ai$[1, 2, 3]))))
                    stream$putl(po, int$unparse(ai$size(g("no"))))
                        except when wrong_type: stream$putl(po, "g: wrong_type")
                        end
                    h: proctype (any) returns (any) signals (wrong_type) := force[any]
                    tryint(po, h(41))
                    stream$putl(po, "")
                    big: any := int$parse("2147483647")
                    tryint(po, big)
                    stream$putl(po, "")
                    a: any := 2.5
                    stream$putl(po, real$unparse(force[real](a)))
                    stream$putl(po, real$unparse(force[real](3)))
                        except when wrong_type: stream$putl(po, "real: wrong_type")
                        end
                """);
        eachLine("""
                stream$putl(po, force[string](1))
                stream$putl(po, int$unparse(force[int](nil)))
                x: any := 'c' stream$putc(po, force[char](x))
                stream$putl(po, int$unparse(unwrap[int](wrap[bool](true))))
                """);
        assertNoDifferences();
    }
}
