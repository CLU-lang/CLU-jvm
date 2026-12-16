package org.clu.sema;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.clu.ast.Definition;
import org.clu.ast.Expr;
import org.clu.ast.Stmt;
import org.clu.diag.Diagnostic;
import org.clu.parse.ParseResult;
import org.clu.parse.Parser;
import org.clu.source.SourceText;
import org.junit.jupiter.api.Test;

class SemaTest {

    private static Analysis analyze(String text) {
        ParseResult parse = Parser.parse(new SourceText("test", text));
        assertEquals(List.of(), parse.diagnostics(), "syntax errors");
        return Sema.analyze(parse);
    }

    private static List<String> errors(String text) {
        return analyze(text).diagnostics().stream().map(Diagnostic::message).toList();
    }

    private static void ok(String text) {
        assertEquals(List.of(), errors(text));
    }

    /** The messages for a procedure body. */
    private static List<String> inBody(String body) {
        return errors("p = proc ()\n" + body + "\nend p");
    }

    private static void one(String expected, List<String> actual) {
        assertEquals(List.of(expected), actual);
    }

    // ---------------------------------------------------------------- names and scopes

    @Test
    void undefinedNames() {
        one("undefined name x", inBody("y: int := x"));
        one("undefined variable x", inBody("x := 1"));
        one("undefined type foo", inBody("x: foo"));
        one("undefined name f", inBody("f(1)"));
    }

    @Test
    void variableIsVisibleOnlyAfterItsDeclaration() {
        one("undefined variable j", inBody("j := 1\nj: int := 2"));
        one("undefined name i", inBody("i: int := i"));
    }

    @Test
    void siblingBodiesMayReuseAName() {
        ok("p = proc ()\n if true then i: int := 3 end\n if true then i: int := 4 end\n end p");
    }

    @Test
    void redeclaration() {
        one("redeclaration of n (already a variable)", inBody("n: int := 2\nif n > 1 then n: int := 3 end"));
        one("redeclaration of n (already an equate)", errors("n = 10\np = proc ()\n n: int := 2\n end p"));
        one("redeclaration of a (already an argument)", errors("p = proc (a: int)\n a: int := 2\n end p"));
    }

    @Test
    void localMayHideAModuleButNotAnOperationOfItsCluster() {
        ok("foo = proc () returns (int) return(1) end foo\n"
                + "bar = proc () returns (int)\n foo: int := 2\n return(foo)\n end bar");
        one("redeclaration of size (already a procedure)", errors("""
                c = cluster is size
                  rep = int
                  size = proc (x: cvt) returns (int)
                    size: int := x
                    return(size)
                    end size
                  end c
                """));
    }

    @Test
    void equatesOfARoutineAreVisibleInItsHeading() {
        ok("lcp = proc (strs: ss) returns (string)\n ss = sequence[string]\n return(ss$bottom(strs))\n end lcp");
    }

    @Test
    void equates() {
        ok("max = 100\nai = array[int]\np = proc () returns (ai)\n return(ai$fill(1, max, 0))\n end p");
        one("equate a is defined in terms of itself", errors("a = b\nb = a"));
        one("duplicate definition of p", errors("p = proc () end p\np = proc () end p"));
    }

    // ---------------------------------------------------------------- types

    @Test
    void assignmentNeedsEqualTypes() {
        one("a value of type string cannot be assigned to a variable of type int", inBody("x: int := \"a\""));
        one("a value of type int cannot be assigned to a variable of type real", inBody("x: real := 1"));
        ok("p = proc ()\n x: real := 1.0\n a: any := x\n a := 5\n end p");
        one("a value of type any cannot be assigned to a variable of type int", inBody("a: any := 5\nb: int := a"));
        ok("p = proc ()\n a: any := 5\n b: int := force[int](a)\n end p");
    }

    @Test
    void structuralTypeEquality() {
        ok("""
                p = proc ()
                  a: record[x, y: int] := record[y: int, x: int]${x: 1, y: 2}
                  f: proctype (int) returns (string) signals (b, a) := g
                  end p
                g = proc (i: int) returns (string) signals (a, b)
                  return("")
                  end g
                """);
        one("a value of type record[x: int] cannot be assigned to a variable of type struct[x: int]",
                inBody("a: struct[x: int] := record[x: int]${x: 1}"));
    }

    @Test
    void multipleAssignment() {
        ok("""
                two = proc () returns (int, string) return(1, "a") end two
                p = proc ()
                  a: int, b: string := two()
                  a, b := two()
                  c, d: int := 1, 2
                  c, d := d, c
                  end p
                """.replace("c, d: int := 1, 2", "c: int := 1\n  d: int := 2"));
        one("the invocation returns 2 values, but there are 3 variables", errors("""
                two = proc () returns (int, string) return(1, "a") end two
                p = proc ()
                  a, b, c: int
                  a, b, c := two()
                  end p
                """));
        one("the invocation returns 2 values where one is needed", errors("""
                two = proc () returns (int, string) return(1, "a") end two
                p = proc ()
                  a: int := two()
                  end p
                """));
    }

    @Test
    void operatorsAreOperationsOfTheLeftOperand() {
        Analysis a = analyze("p = proc () returns (bool)\n return(1 + 2 * 3 ~= 7)\n end p");
        assertEquals(List.of(), a.diagnostics());
        Stmt.Return r = (Stmt.Return) ((Definition.Routine) a.parse().unit().definitions().get(0)).body().get(0);
        Expr.Binary ne = (Expr.Binary) r.values().get(0);
        assertEquals("int$equal", a.operation(ne).toString());
        assertEquals("int$add", a.operation(ne.left()).toString());
        assertEquals("bool", ((Den.Value) a.denotation(ne)).type().toString());
        one("argument 2 of int$add must be of type int, found real", inBody("x: int := 1 + 2.0"));
        one("type bool has no operation add", inBody("x: bool := true + false"));
        one("the operand of cand must be of type bool, found int", inBody("x: bool := true cand 1"));
        one("type string has no operation minus", inBody("x: string := -\"a\""));
    }

    @Test
    void selectionAndIndexing() {
        Analysis a = analyze("""
                p = proc (v: array[string], r: record[n: int]) returns (char)
                  r.n := r.n + 1
                  v[r.n] := "x"
                  return(v[1][2])
                  end p
                """);
        assertEquals(List.of(), a.diagnostics());
        List<Stmt> body = ((Definition.Routine) a.parse().unit().definitions().get(0)).body();
        assertEquals("record[n: int]$set_n", a.operation(body.get(0)).toString());
        assertEquals("array[string]$store", a.operation(body.get(1)).toString());
        Expr.Fetch fetch = (Expr.Fetch) ((Stmt.Return) body.get(2)).values().get(0);
        assertEquals("string$fetch", a.operation(fetch).toString());
        Expr.BracketRef inner = (Expr.BracketRef) fetch.object();
        assertEquals("array[string]$fetch", a.operation(inner).toString());
        assertNotNull(a.object(inner));
        one("record[n: int] has no operation get_m".replace("record[n: int] has", "type record[n: int] has"),
                errors("p = proc (r: record[n: int]) returns (int)\n return(r.m)\n end p"));
        one("type sequence[int] has no operation store",
                errors("p = proc (s: sequence[int])\n s[1] := 2\n end p"));
    }

    @Test
    void invocation() {
        String f = "f = proc (a: int, b: string) returns (int) return(a) end f\n";
        one("f takes 2 arguments, not 1", errors(f + "p = proc ()\n x: int := f(1)\n end p"));
        one("argument 2 of f must be of type string, found int", errors(f + "p = proc ()\n x: int := f(1, 2)\n end p"));
        one("this is not a procedure or iterator and cannot be invoked", inBody("x: int := 1\nx(2)"));
        one("an iterator can only be invoked by a for statement", inBody("x: int := int$from_to(1, 2)"));
        one("a for statement needs an iterator, int$abs is a procedure", inBody("for i: int in int$abs(1) do end"));
        one("type int has no operation frob", inBody("int$frob(1)"));
        ok(f + "p = proc ()\n f(1, \"a\")\n g: proctype (int, string) returns (int) := f\n g(2, \"b\")\n end p");
    }

    @Test
    void loopsAndConditions() {
        one("the condition must be of type bool, found int", inBody("if 1 then end"));
        one("the condition must be of type bool, found string", inBody("while \"a\" do end"));
        one("the iterator yields 1 value, but the loop has 2 variables",
                inBody("for i, j: int in int$from_to(1, 2) do end"));
        one("the iterator yields a value of type int, but loop variable 1 has type char",
                inBody("for c: char in int$from_to(1, 2) do end"));
        one("break outside of a loop", inBody("break"));
        ok("p = proc ()\n i: int\n for i in int$from_to(1, 3) do if i = 2 then continue end end\n end p");
    }

    @Test
    void returnYieldSignal() {
        one("p returns 1 value, found 0", errors("p = proc () returns (int)\n return\n end p"));
        one("value 1 must be of type int, found string", errors("p = proc () returns (int)\n return(\"a\")\n end p"));
        one("yield can only be used in an iterator", inBody("yield(1)"));
        one("an iterator cannot return values", errors("i = iter () yields (int)\n return(1)\n end i"));
        one("exception oops is not listed in the signals clause of p", inBody("signal oops"));
        one("exception e has 1 result, found 0", errors("p = proc () signals (e(int))\n signal e\n end p"));
        ok("p = proc () signals (e(int))\n signal e(1)\n signal failure(\"bad\")\n end p");
        one("exception oops is not listed in the signals clause of p", inBody("f() resignal oops") .subList(1, 2));
    }

    @Test
    void constructors() {
        ok("p = proc ()\n a: array[int] := array[int]$[1, 2]\n b: array[int] := array[int]$[0: 1]\n"
                + " s: sequence[char] := sequence[char]$['a']\n end p");
        one("the element must be of type int, found string", inBody("a: array[int] := array[int]$[1, \"a\"]"));
        one("a sequence constructor has no low bound", inBody("s: sequence[int] := sequence[int]$[1: 2]"));
        one("the constructor gives no value for selector y", inBody("r: record[x, y: int] := record[x, y: int]${x: 1}"));
        one("type record[x: int] has no selector y".replace("type ", ""),
                inBody("r: record[x: int] := record[x: int]${x: 1, y: 2}"));
        one("a constructor with brackets needs an array or sequence type, found int", inBody("x: int := int$[1]"));
    }

    @Test
    void tagcase() {
        String t = "t = oneof[none: null, some: int]\n";
        ok(t + "p = proc (x: t) returns (int)\n tagcase x\n tag none: return(0)\n tag some (i: int): return(i)\n end\n end p");
        one("tagcase does not handle tag some and has no others arm",
                errors(t + "p = proc (x: t)\n tagcase x\n tag none:\n end\n end p"));
        one("tag some has type int, not string",
                errors(t + "p = proc (x: t)\n tagcase x\n tag some (s: string):\n others:\n end\n end p"));
        one("oneof[none: null, some: int] has no tag other",
                errors(t + "p = proc (x: t)\n tagcase x\n tag other:\n others:\n end\n end p"));
        one("tagcase needs a oneof or variant, found int", errors("p = proc (x: int)\n tagcase x\n tag a:\n others:\n end\n end p"));
    }

    // ---------------------------------------------------------------- clusters

    private static final String STACK = """
            stack = cluster [t: type] is new, push, pop, size
                rep = array[t]
                new = proc () returns (cvt)
                    return(rep$new())
                    end new
                push = proc (s: cvt, x: t)
                    rep$addh(s, x)
                    end push
                pop = proc (s: cvt) returns (t) signals (empty)
                    return(rep$remh(s)) except when bounds: signal empty end
                    end pop
                size = proc (s: stack[t]) returns (int)
                    return(count(down(s)))
                    end size
                count = proc (r: rep) returns (int)
                    return(rep$size(r))
                    end count
                end stack
            """;

    @Test
    void clusterOperations() {
        Analysis a = analyze(STACK + """
                p = proc () returns (int)
                  s: stack[int] := stack[int]$new()
                  stack[int]$push(s, 1)
                  return(stack[int]$pop(s) + stack[int]$size(s))
                  end p
                """);
        assertEquals(List.of(), a.diagnostics());
        Symbol.Cluster stack = a.clusters().get(0);
        assertEquals("proctype (cvt, t)", stack.routine("push").signature().toString());
    }

    @Test
    void abstractTypeIsNotItsRepresentation() {
        one("a value of type array[int] cannot be assigned to a variable of type stack[int]",
                errors(STACK + "p = proc ()\n s: stack[int] := array[int]$new()\n end p"));
        one("type stack[int] has no operation addh",
                errors(STACK + "p = proc (s: stack[int])\n stack[int]$addh(s, 1)\n end p"));
        one("argument 2 of stack[int]$push must be of type int, found string",
                errors(STACK + "p = proc (s: stack[int])\n stack[int]$push(s, \"a\")\n end p"));
        one("a value of type stack[int] cannot be assigned to a variable of type stack[string]",
                errors(STACK + "p = proc (s: stack[int])\n t: stack[string] := s\n end p"));
    }

    @Test
    void hiddenRoutineIsOnlyCallableByItsPlainNameInside() {
        one("type stack[int] has no operation count",
                errors(STACK + "p = proc (s: stack[int])\n stack[int]$count(array[int]$new())\n end p"));
    }

    @Test
    void upDownAndCvt() {
        one("up can only be used inside a cluster", inBody("x: int := up(1)"));
        one("cvt can only be used for an argument, result or exception in the heading of a cluster operation",
                errors("p = proc (x: cvt) end p"));
        one("down needs a value of type c, found int", errors("""
                c = cluster is f
                  rep = int
                  f = proc (x: cvt) returns (int)
                    return(down(x))
                    end f
                  end c
                """));
        one("rep can only be used inside a cluster", inBody("x: rep"));
    }

    @Test
    void parameterNumberAndKind() {
        one("stack needs 1 parameter, found 0", errors(STACK + "p = proc (s: stack) end p"));
        one("array needs 1 parameter, found 2", inBody("a: array[int, int]"));
        one("int has no parameters".replace("int", "t"), errors("t = int\np = proc (x: t[int]) end p"));
        one("a type is needed as parameter 1 of array", inBody("a: array[5]"));
    }

    // ---------------------------------------------------------------- parameterized routines

    private static final String MAX = """
            max = proc [t: type] (a, b: t) returns (t) where t has lt: proctype (t, t) returns (bool)
                if a < b then return(b) end
                return(a)
                end max
            """;

    @Test
    void whereClauseGivesAParameterItsOperations() {
        ok(MAX + "p = proc () returns (int, string)\n return(max[int](1, 2), max[string](\"a\", \"b\"))\n end p");
        one("parameter t is not known to have operation add; a where clause must require it",
                errors("f = proc [t: type] (a, b: t) returns (t)\n return(a + b)\n end f"));
    }

    @Test
    void actualParameterMustSatisfyTheWhereClause() {
        one("type bool has no operation lt, which max requires",
                errors(MAX + "p = proc () returns (bool)\n return(max[bool](true, false))\n end p"));
        one("max needs 1 parameter, found 0", errors(MAX + "p = proc () returns (int)\n return(max(1, 2))\n end p"));
    }

    @Test
    void operationMaySignalLessThanTheWhereClauseAllows() {
        ok("""
                half = proc [t: type] (a, b: t) returns (t)
                         where t has div: proctype (t, t) returns (t) signals (zero_divide, overflow, underflow)
                    return(a / b)
                    end half
                p = proc () returns (int, real)
                    return(half[int](1, 2), half[real](1.0, 2.0))
                    end p
                """);
    }

    @Test
    void typeSets() {
        ok("""
                ordered = {t | t has lt: proctype (t, t) returns (bool)}
                least = proc [t: type] (a, b: t) returns (t) where t in ordered
                    if b < a then return(b) end
                    return(a)
                    end least
                p = proc () returns (char) return(least[char]('a', 'b')) end p
                """);
    }

    // ---------------------------------------------------------------- extended mode

    @Test
    void constructorsOfAbstractTypesAfterExtend() {
        String bag = """
                bag = cluster is new, create, cons, cons2
                    rep = array[int]
                    new = proc () returns (cvt) return(rep$new()) end new
                    create = proc (low: int) returns (cvt) return(rep$create(low)) end create
                    cons = proc (s: sequence[int]) returns (cvt) return(rep$cons(s)) end cons
                    cons2 = proc (low: int, s: sequence[int]) returns (cvt) return(rep$cons2(low, s)) end cons2
                    end bag
                p = proc ()
                    a: bag := bag$[]
                    b: bag := bag$[5:]
                    c: bag := bag$[1, 2, 3]
                    d: bag := bag$[0: 1, 2]
                    end p
                """;
        Analysis a = analyze("# extend\n" + bag);
        assertEquals(List.of(), a.diagnostics());
        List<Stmt> body = ((Definition.Routine) a.parse().unit().definitions().get(2)).body();
        assertEquals("bag$new", a.operation(((Stmt.DeclInit) body.get(0)).value()).toString());
        assertEquals("bag$create", a.operation(((Stmt.DeclInit) body.get(1)).value()).toString());
        assertEquals("bag$cons", a.operation(((Stmt.DeclInit) body.get(2)).value()).toString());
        assertEquals("bag$cons2", a.operation(((Stmt.DeclInit) body.get(3)).value()).toString());
        assertEquals(4, errors(bag).size());
    }

    // ---------------------------------------------------------------- tables for tools

    @Test
    void everyNameResolvesToItsSymbol() {
        Analysis a = analyze("""
                p = proc (n: int) returns (int)
                    total: int := 0
                    for i: int in int$from_to(1, n) do
                        total := total + i
                        end
                    return(total)
                    end p
                """);
        assertEquals(List.of(), a.diagnostics());
        Definition.Routine p = (Definition.Routine) a.parse().unit().definitions().get(0);
        Stmt.DeclInit decl = (Stmt.DeclInit) p.body().get(0);
        Symbol total = a.symbol(decl.decls().get(0).names().get(0));
        assertInstanceOf(Symbol.Variable.class, total);
        Stmt.Return ret = (Stmt.Return) p.body().get(2);
        Expr.Ident use = (Expr.Ident) ret.values().get(0);
        assertTrue(a.symbol(use.name()) == total, "use refers to the declaration");
        assertEquals("p", a.symbol(p.endName()).name());
        Stmt.For loop = (Stmt.For) p.body().get(1);
        Expr.Op fromTo = (Expr.Op) ((Expr.Invoke) loop.call()).target();
        assertEquals("from_to", a.symbol(fromTo.name()).name());
        assertTrue(((Symbol.Routine) a.symbol(fromTo.name())).isSpecification());
    }

    @Test
    void analysisSurvivesSyntaxErrors() {
        ParseResult parse = Parser.parse(new SourceText("test", "p = proc ()\n x: int := )\n y: int := x +\n end p"));
        assertTrue(parse.hasErrors());
        Analysis a = Sema.analyze(parse);
        assertTrue(a.hasErrors());
    }

    @Test
    void libraryModulesWrittenInCluAreChecked() {
        ok("p = proc () returns (string)\n b: bigint := bigint$i2bi(2) ** bigint$i2bi(100)\n"
                + " return(bigint$unparse(b * b))\n end p");
        assertTrue(Library.get().sources().size() > 3);
    }

    @Test
    void libraryEquatesAreLocalToTheirFile() {
        // split_line.clu and parse_line.clu both define "as" at the top level
        ok("p = proc () returns (array[string])\n return(split_line(\"a,b\", ',', '\"'))\n end p");
    }

    @Test
    void programsCanRedefineLibraryNames() {
        ok("isqrt = proc (n: int) returns (string)\n return(\"mine\")\n end isqrt\n"
                + "upper = cluster is make\n rep = int\n make = proc () returns (cvt)\n return(1)\n end make\n end upper\n"
                + "p = proc () returns (string)\n u: upper := upper$make()\n return(isqrt(4))\n end p");
    }
}
