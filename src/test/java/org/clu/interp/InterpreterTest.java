package org.clu.interp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** The behavior of running programs, case by case. */
class InterpreterTest {

    private static final String PRELUDE = """
            put = proc (s: string)
                stream$putl(stream$primary_output(), s)
                end put
            puti = proc (i: int)
                stream$putl(stream$primary_output(), int$unparse(i))
                end puti
            """;

    /** Runs a program whose start_up has the given body; returns its output. */
    private static String out(String definitions, String body) {
        ProgramRunner.Result r = ProgramRunner.run(PRELUDE + definitions + "\nstart_up = proc ()\n" + body
                + "\nend start_up\n");
        assertEquals("", r.status() == -1 ? r.errText() : "", "compile errors");
        return r.outText() + (r.status() == 0 ? "" : "[" + r.status() + "] " + r.errText());
    }

    private static String out(String body) {
        return out("", body);
    }

    // ---------------------------------------------------------------- failures

    @Test
    void unhandledExceptionEndsTheProgram() {
        assertEquals("before\n[255] failure: bounds\n", out("a: array[int] := array[int]$new()\nput(\"before\")\nputi(a[5])"));
        assertEquals("x[255] failure: my message\n", out("stream$puts(stream$primary_output(), \"x\")\nsignal failure(\"my message\")"));
    }

    @Test
    void exceptionOfAnInvokedRoutineBecomesFailure() {
        String defs = """
                p = proc () signals (foo(int))
                    signal foo(7)
                    end p
                q = proc ()
                    p()
                    end q
                ovf = proc () returns (int)
                    x: int := 2147483647
                    return(x + 1)
                    end ovf
                mid = proc () returns (int)
                    return(ovf())
                    end mid
                noret = proc (b: bool) returns (int)
                    if b then return(1) end
                    end noret
                """;
        assertEquals("q: failure(foo)\n", out(defs, """
                q() except when failure (s: string): put("q: failure(" || s || ")")
                           when foo (i: int): put("q: foo") end
                """));
        assertEquals("mid: failure(overflow)\n", out(defs, """
                puti(mid()) except when overflow: put("mid: overflow")
                                   when failure (s: string): put("mid: failure(" || s || ")") end
                """));
        assertEquals("others failure\n", out(defs, "puti(mid()) except others (n: string): put(\"others \" || n) end"));
        assertEquals("failure(no return values)\n", out(defs,
                "puti(noret(false)) except when failure (s: string): put(\"failure(\" || s || \")\") end"));
    }

    @Test
    void resignalMakesTheExceptionTheRoutinesOwn() {
        String defs = """
                p = proc () signals (foo)
                    signal foo
                    end p
                q = proc () signals (foo)
                    p() resignal foo
                    end q
                r = proc () signals (foo)
                    p()
                    end r
                """;
        assertEquals("foo\n", out(defs, "q() except when foo: put(\"foo\") end"));
        assertEquals("failure foo\n",
                out(defs, "r() except when foo: put(\"foo\") when failure (s: string): put(\"failure \" || s) end"));
    }

    @Test
    void handlerArms() {
        assertEquals("7 x\nstar\nothers bar\n", out("""
                e = proc (k: int) signals (a(int, string), b(int), bar)
                    if k = 1 then signal a(7, "x") elseif k = 2 then signal b(1) else signal bar end
                    end e
                """, """
                for k: int in int$from_to(1, 3) do
                    e(k) except when a (i: int, s: string): put(int$unparse(i) || " " || s)
                                when b (*): put("star")
                                others (n: string): put("others " || n)
                                end
                    end
                """));
    }

    @Test
    void exitIsHandledInTheSameRoutine() {
        assertEquals("done 3\n", out("""
                begin
                    for i: int in int$from_to(1, 10) do
                        if i = 3 then exit done(i) end
                        end
                    put("not reached")
                    end except when done (i: int): put("done " || int$unparse(i)) end
                """));
    }

    // ---------------------------------------------------------------- iterators

    private static final String ITERS = """
            upto = iter (n: int) yields (int)
                i: int := 1
                while i <= n do
                    yield(i)
                    i := i + 1
                    end
                end upto
            pairs = iter (n: int) yields (int, int)
                for i: int in upto(n) do
                    yield(i, i * i)
                    end
                end pairs
            guarded = iter () yields (int)
                yield(1) except when boom: put("iterator caught boom") end
                yield(2)
                end guarded
            first_even = proc (n: int) returns (int)
                for i: int in upto(n) do
                    if i // 2 = 0 then return(i) end
                    end
                return(0)
                end first_even
            """;

    @Test
    void iteratorsYieldToTheLoopBody() {
        assertEquals("1\n2\n3\n", out(ITERS, "for i: int in upto(3) do puti(i) end"));
        assertEquals("1 1\n2 4\n3 9\n", out(ITERS,
                "for i, sq: int in pairs(3) do put(int$unparse(i) || \" \" || int$unparse(sq)) end"));
    }

    @Test
    void breakContinueAndReturnInALoopBody() {
        assertEquals("1\n2\nafter\n", out(ITERS, "for i: int in upto(10) do if i = 3 then break end puti(i) end put(\"after\")"));
        assertEquals("1\n3\n", out(ITERS, "for i: int in upto(3) do if i = 2 then continue end puti(i) end"));
        assertEquals("2\n", out(ITERS, "puti(first_even(9))"));
        assertEquals("1 1\n1 2\n2 1\n2 2\n", out(ITERS, """
                for i: int in upto(2) do
                    for j: int in upto(5) do
                        if j = 3 then break end
                        put(int$unparse(i) || " " || int$unparse(j))
                        end
                    end
                """));
    }

    @Test
    void exceptionInALoopBodyIsNotSeenByTheIterator() {
        assertEquals("caller caught boom\n", out(ITERS, """
                for i: int in guarded() do
                    if i = 1 then exit boom end
                    puti(i)
                    end except when boom: put("caller caught boom") end
                """));
    }

    @Test
    void iteratorAsAValue() {
        assertEquals("1\n2\n", out(ITERS, "it: itertype (int) yields (int) := upto\nfor i: int in it(2) do puti(i) end"));
    }

    @Test
    void builtInIterators() {
        assertEquals("5\n3\n1\n", out("for i: int in int$from_to_by(5, 1, -2) do puti(i) end"));
        assertEquals("", out("for i: int in int$from_to(5, 1) do puti(i) end"));
        assertEquals("2 b\n3 c\n", out("""
                a: array[string] := array[string]$[2: "b", "c"]
                for i: int in array[string]$indexes(a) do put(int$unparse(i) || " " || a[i]) end
                """));
        assertEquals("a\nb\n", out("for c: char in string$chars(\"ab\") do put(string$c2s(c)) end"));
        assertEquals("[255] failure: array bounds exception\n", out("""
                a: array[int] := array[int]$[1, 2, 3]
                for x: int in array[int]$elements(a) do array[int]$remh(a) end
                """).replaceFirst("^.*?\\[255\\]", "[255]"));
    }

    // ---------------------------------------------------------------- values and types

    @Test
    void recordsAreSharedStructsAreValues() {
        assertEquals("5\n1\n", out("""
                r: record[x: int] := record[x: int]${x: 1}
                r2: record[x: int] := r
                r2.x := 5
                puti(r.x)
                s: struct[x: int] := struct[x: int]${x: 1}
                s2: struct[x: int] := struct[x: int]$replace_x(s, 5)
                puti(s.x)
                """));
    }

    @Test
    void oneofAndTagcase() {
        assertEquals("some 4\nnone\n", out("t = oneof[none: null, some: int]\nshow = proc (x: t)\n"
                + "tagcase x\n tag some (i: int): put(\"some \" || int$unparse(i))\n tag none: put(\"none\")\n end\n end show",
                "show(t$make_some(4))\nshow(t$make_none(nil))"));
    }

    @Test
    void anyAndForce() {
        assertEquals("5\nwrong_type\nabc\n", out("""
                a: any := 5
                puti(force[int](a))
                put(force[string](a)) except when wrong_type: put("wrong_type") end
                a := "abc"
                put(force[string](a))
                """));
    }

    @Test
    void multipleResultsAndParallelAssignment() {
        assertEquals("3 1\n1 3\n", out("divmod = proc (a, b: int) returns (int, int)\n return(a / b, a // b)\n end divmod", """
                q, r: int := divmod(10, 3)
                put(int$unparse(q) || " " || int$unparse(r))
                q, r := r, q
                put(int$unparse(q) || " " || int$unparse(r))
                """));
    }

    @Test
    void procedureValues() {
        assertEquals("7\n12\n", out("apply = proc (f: proctype (int, int) returns (int) signals (overflow), a, b: int) returns (int)\n"
                + " return(f(a, b))\n end apply", "puti(apply(int$add, 3, 4))\nputi(apply(int$mul, 3, 4))"));
    }

    // ---------------------------------------------------------------- clusters and parameters

    private static final String STACK = """
            stack = cluster [t: type] is new, push, pop, size
                rep = array[t]
                own created: int := 0
                new = proc () returns (cvt)
                    created := created + 1
                    return(rep$new())
                    end new
                push = proc (s: cvt, x: t)
                    rep$addh(s, x)
                    end push
                pop = proc (s: cvt) returns (t) signals (empty)
                    return(rep$remh(s)) except when bounds: signal empty end
                    end pop
                size = proc (s: cvt) returns (int)
                    return(rep$size(s) * 100 + created)
                    end size
                end stack
            counter = proc () returns (int)
                own n: int := 10
                n := n + 1
                return(n)
                end counter
            largest = proc [t: type] (a, b: t) returns (t) where t has lt: proctype (t, t) returns (bool)
                if a < b then return(b) end
                return(a)
                end largest
            """;

    @Test
    void clusterWithTypeParameter() {
        assertEquals("b\na\nempty\n", out(STACK, """
                s: stack[string] := stack[string]$new()
                stack[string]$push(s, "a")
                stack[string]$push(s, "b")
                put(stack[string]$pop(s))
                put(stack[string]$pop(s))
                put(stack[string]$pop(s)) except when empty: put("empty") end
                """));
    }

    @Test
    void ownVariablesBelongToTheInstance() {
        assertEquals("202\n1\n11\n12\n", out(STACK, """
                a: stack[int] := stack[int]$new()
                b: stack[int] := stack[int]$new()
                c: stack[string] := stack[string]$new()
                stack[int]$push(a, 1)
                stack[int]$push(a, 2)
                puti(stack[int]$size(a))
                puti(stack[string]$size(c))
                puti(counter())
                puti(counter())
                """));
    }

    @Test
    void parameterizedProcedure() {
        assertEquals("7\nb\n", out(STACK, "puti(largest[int](3, 7))\nput(largest[string](\"a\", \"b\"))"));
    }

    // ---------------------------------------------------------------- built-in types

    @Test
    void intArithmetic() {
        assertEquals("-4 1\n4 1\noverflow\nzero_divide\n1024\n", out("""
                put(int$unparse(-7 / 2) || " " || int$unparse(-7 // 2))
                put(int$unparse(-7 / -2) || " " || int$unparse(-7 // -2))
                x: int := 2147483647
                puti(x + 1) except when overflow: put("overflow") end
                puti(x / 0) except when zero_divide: put("zero_divide") end
                puti(2 ** 10)
                """));
    }

    @Test
    void strings() {
        assertEquals("3\nbc\nc\n2\n0\nbounds\nabcd\n", out("""
                s: string := "abc"
                puti(string$size(s))
                put(string$substr(s, 2, 10))
                put(string$rest(s, 3))
                puti(string$indexs("bc", s))
                puti(string$indexc('z', s))
                put(string$c2s(s[4])) except when bounds: put("bounds") end
                put(s || "d")
                """));
    }

    @Test
    void arrays() {
        assertEquals("0 2 3\n30\n2 2\nbounds\n", out("""
                a: array[int] := array[int]$[0: 10, 20, 30]
                put(int$unparse(array[int]$low(a)) || " " || int$unparse(array[int]$high(a)) || " " || int$unparse(array[int]$size(a)))
                puti(array[int]$remh(a))
                array[int]$addl(a, 5)
                array[int]$set_low(a, 1)
                array[int]$reml(a)
                put(int$unparse(array[int]$low(a)) || " " || int$unparse(array[int]$size(a)))
                puti(a[0]) except when bounds: put("bounds") end
                """));
    }

    @Test
    void realsHaveSinglePrecisionAndSevenDigitConstants() {
        assertEquals("3.333333e-01\n0.3333333130\n0.3333333430\n1.677722e+07\n2\n", out("""
                put(real$unparse(1.0 / 3.0))
                put(f_form(1.0 / 3.0, 2, 10))
                one: real := 1.0
                put(f_form(one / 3.0, 2, 10))
                put(real$unparse(16777216.0 + one))
                puti(real$r2i(2.9))
                """));
    }

    @Test
    void randomNumbersFollowTheReference() {
        assertEquals("379134\n365477\n", out("puti(random$next(1000000))\nputi(random$next(1000000))"));
    }

    @Test
    void stringStreams() {
        assertEquals("  7|007|x  |\nline 1\nline 2\n", out("""
                s: stream := stream$create_output()
                stream$putright(s, "7", 3)
                stream$puts(s, "|")
                stream$putzero(s, "7", 3)
                stream$puts(s, "|")
                stream$putleft(s, "x", 3)
                stream$puts(s, "|")
                put(stream$get_contents(s))
                i: stream := stream$create_input("line 1\\nline 2")
                while true do put(stream$getl(i)) end except when end_of_file: end
                """));
    }

    @Test
    void libraryClustersWrittenInClu() {
        assertEquals("1267650600228229401496703205376\n25 December 2021\ntar\n", out("""
                put(bigint$unparse(bigint$i2bi(2) ** bigint$i2bi(100)))
                put(date$unparse_date(date$create(25, 12, 2021, 0, 0, 0)))
                put(file_name$parse("http://example.com/download.tar.gz").suffix)
                """));
    }

    /*
     * The reference implementation does not implement sqrt, exp and sin (see pclu-notes.md), so
     * these tests compare with the single precision results, not with the reference.
     */
    @Test
    void mathRoutines() {
        assertEquals("1.414214e+00\n2.000000e+00\n0.000000e+00\ncomplex_result\n", out("""
                put(real$unparse(sqrt(2.0)))
                put(real$unparse(sqrt(4.0)))
                put(real$unparse(sqrt(0.0)))
                put(real$unparse(sqrt(-1.0))) except when complex_result: put("complex_result") end
                """));
        assertEquals("2.718282e+00\n1.000000e+00\noverflow\nunderflow\n", out("""
                put(real$unparse(exp(1.0)))
                put(real$unparse(exp(0.0)))
                put(real$unparse(exp(100.0))) except when overflow: put("overflow") end
                put(real$unparse(exp(-200.0))) except when underflow: put("underflow") end
                """));
        assertEquals("8.414710e-01\n5.403023e-01\n1.557408e+00\n0.000000e+00\n", out("""
                put(real$unparse(sin(1.0)))
                put(real$unparse(cos(1.0)))
                put(real$unparse(tan(1.0)))
                put(real$unparse(sin(0.0)))
                """));
    }

    @Test
    void quitEndsTheProgramNormally() {
        assertEquals("a\n", out("put(\"a\")\nquit_()\nput(\"b\")"));
        assertEquals("a\n", out("put(\"a\")\nbegin quit_() end except others: put(\"caught\") end\nput(\"b\")"));
    }

    @Test
    void workingDirectory() {
        String defs = """
                b2s = proc (b: bool) returns (string)
                    if b then return("true") else return("false") end
                    end b2s
                """;
        assertEquals("[]\ntrue\ntrue\n[]\n", out(defs, """
                put("[" || working_dir() || "]")
                c: string := connected_dir()
                put(b2s(string$size(c) > 1 cand c[string$size(c)] = '/'))
                set_working_dir("sub/dir")
                put(b2s(working_dir() = c || "sub/dir/"))
                set_working_dir("")
                put("[" || working_dir() || "]")
                """));
    }

    /** Real literals in equates of an include file are read from that file's text. */
    @Test
    void realEquatesFromAnIncludeFile(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir)
            throws java.io.IOException {
        java.nio.file.Files.writeString(dir.resolve("c.equ"), """
                half = 0.5
                big_one = 12345.678
                sum = half + big_one
                """);
        java.nio.file.Path prog = dir.resolve("prog.clu");
        java.nio.file.Files.writeString(prog, """
                # include "c"
                twice = 2.0 * half
                start_up = proc ()
                    po: stream := stream$primary_output()
                    x: real := half
                    stream$putl(po, real$unparse(x) || " " || real$unparse(big_one) || " "
                                    || real$unparse(sum) || " " || real$unparse(twice))
                    end start_up
                """);
        ProgramRunner.Result r = ProgramRunner.run(prog, dir, new byte[0], java.util.List.of());
        // Output of the reference implementation.
        assertEquals("5.000000e-01 1.234568e+04 1.234618e+04 1.000000e+00\n", r.outText() + r.errText());
    }

    /**
     * The name of a file stream is the full name of the file, as in the reference implementation:
     * absolute, with {@code .}, {@code ..} and repeated slashes resolved.
     */
    @Test
    void streamNameIsTheFullName(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir)
            throws java.io.IOException {
        java.nio.file.Files.createDirectory(dir.resolve("sub"));
        java.nio.file.Path prog = dir.resolve("prog.clu");
        java.nio.file.Files.writeString(prog, """
                start_up = proc ()
                    po: stream := stream$primary_output()
                    for s: string in sequence[string]$elements(sequence[string]$["w.txt", "./sub/../w.txt",
                                                                                "sub//x.txt"]) do
                        st: stream := stream$open(file_name$parse(s), "write")
                        stream$putl(po, file_name$unparse(stream$get_name(st)))
                        stream$close(st)
                    end
                end start_up
                """);
        ProgramRunner.Result r = ProgramRunner.run(prog, dir, new byte[0], java.util.List.of());
        String base = dir.toAbsolutePath().normalize().toString().replace('\\', '/');
        assertEquals(base + "/w.txt\n" + base + "/w.txt\n" + base + "/sub/x.txt\n", r.outText() + r.errText());
    }

    @Test
    void commandLine() {
        ProgramRunner.Result r = ProgramRunner.run(new org.clu.source.SourceText("test", PRELUDE + """
                start_up = proc ()
                    put("[" || get_jcl() || "]")
                    end start_up
                """), java.nio.file.Path.of("."), org.clu.LanguageOptions.DEFAULT, new byte[0],
                java.util.List.of("a", "b c"));
        assertEquals("[a b c ]\n", r.outText());
    }

    // ---------------------------------------------------------------- several units
    // The expected outputs are those of the reference implementation.

    @Test
    void aProgramUsesAClusterAndAnIteratorOfALibraryUnit() {
        String program = """
                step = proc () returns (int)
                    return(2)
                    end step
                start_up = proc ()
                    po: stream := stream$primary_output()
                    c: counter := counter$create()
                    for i: int in upto(4) do
                        stream$puts(po, int$unparse(i) || ":" || int$unparse(counter$bump(c)) || " ")
                        end except when too_big(n: int): stream$puts(po, "too big " || int$unparse(n)) end
                    stream$putl(po, "")
                    end start_up
                """;
        String library = """
                counter = cluster is create, bump
                    rep = record[n: int]
                    create = proc () returns (cvt)
                        return(rep${n: 0})
                        end create
                    bump = proc (c: cvt) returns (int) signals (too_big(int))
                        c.n := c.n + step()
                        if c.n > 5 then signal too_big(c.n) end
                        return(c.n)
                        end bump
                    end counter
                upto = iter (n: int) yields (int)
                    for i: int in int$from_to(1, n) do yield(i * step()) end
                    end upto
                """;
        ProgramRunner.Result r = ProgramRunner.runUnits("prog.clu", program, "counter.clu", library);
        assertEquals("2:2 4:4 too big 6\n", r.outText() + r.errText());
        assertEquals(0, r.status());
    }

    /** Own variables exist once for each instantiation, whichever unit uses it. */
    @Test
    void ownVariablesOfAnInstantiationAreSharedByAllUnits() {
        ProgramRunner.Result r = ProgramRunner.runUnits("prog.clu", """
                start_up = proc ()
                    po: stream := stream$primary_output()
                    tick[int]()
                    tick[int]()
                    stream$putl(po, int$unparse(tick[int]()) || " " || int$unparse(tick[bool]()) || " "
                                    || int$unparse(other()))
                    end start_up
                """, "tick.clu", """
                tick = proc [t: type] () returns (int)
                    own n: int := 0
                    n := n + 1
                    return (n)
                    end tick
                """, "other.clu", """
                other = proc () returns (int)
                    return (tick[int]())
                    end other
                """);
        assertEquals("3 1 4\n", r.outText() + r.errText());
    }

    @Test
    void polymorphicRecursionAcrossUnits() {
        ProgramRunner.Result r = ProgramRunner.runUnits("prog.clu", """
                start_up = proc ()
                    stream$putl(stream$primary_output(), int$unparse(depth[int](5)))
                    end start_up
                """, "depth.clu", """
                depth = proc [t: type] (n: int) returns (int)
                    if n = 0 then return (0) end
                    return (1 + depth[array[t]](n - 1))
                    end depth
                """);
        assertEquals("5\n", r.outText() + r.errText());
    }

    @Test
    void errorsOfALibraryUnitNameTheUnit() {
        ProgramRunner.Result r = ProgramRunner.runUnits("prog.clu", "start_up = proc ()\n end start_up\n",
                "lib.clu", "f = proc () returns (int)\n return(\"no\")\n end f\n");
        assertEquals(-1, r.status());
        assertTrue(r.errText().startsWith("lib.clu:2:"), r.errText());
    }
}
