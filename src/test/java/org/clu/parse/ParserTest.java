package org.clu.parse;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.clu.ast.Definition;
import org.clu.ast.Equate;
import org.clu.ast.Expr;
import org.clu.ast.Stmt;
import org.clu.ast.TypeSpec;
import org.clu.diag.Diagnostic;
import org.clu.source.SourceText;
import org.clu.source.Span;
import org.junit.jupiter.api.Test;

class ParserTest {

    private static ParseResult parse(String text) {
        return Parser.parse(new SourceText("test", text));
    }

    private static ParseResult clean(String text) {
        ParseResult result = parse(text);
        assertEquals(List.of(), result.diagnostics().stream().map(d -> d.format(result.source())).toList());
        return result;
    }

    /** Parses an expression and prints it back, fully parenthesized. */
    private static String expr(String text) {
        ParseResult result = clean("x = " + text);
        return AstPrinter.print(((Equate) result.unit().definitions().get(0)).value());
    }

    private static List<Stmt> statements(String text) {
        ParseResult result = clean("p = proc ()\n" + text + "\nend p");
        return ((Definition.Routine) result.unit().definitions().get(0)).body();
    }

    private static List<String> messages(String text) {
        return parse(text).diagnostics().stream().map(Diagnostic::message).toList();
    }

    // ---------------------------------------------------------------- expressions

    @Test
    void infixOperatorsAssociateToTheLeft() {
        assertEquals("(a - b) - c", expr("a - b - c"));
        assertEquals("(a / b) * c", expr("a / b * c"));
        assertEquals("(a < b) = c", expr("a < b = c"));
    }

    @Test
    void powerAssociatesToTheRight() {
        assertEquals("a ** (b ** c)", expr("a ** b ** c"));
        assertEquals("(a * (b ** c)) * d", expr("a * b ** c * d"));
    }

    @Test
    void precedenceLevels() {
        assertEquals("(a cand b) cor (c & d)", expr("a cand b cor c & d"));
        assertEquals("(a | b) cor c", expr("a | b cor c"));
        assertEquals("(a + (b * c)) < (d || e)", expr("a + b * c < d || e"));
        assertEquals("(a // b) + c", expr("a // b + c"));
        assertEquals("(a = b) cand (c ~= d)", expr("a = b cand c ~= d"));
    }

    @Test
    void unaryOperatorsBindTightest() {
        assertEquals("-a ** b", expr("-a ** b"));
        assertEquals("~a cand b", expr("~a cand b"));
        assertEquals("~(a = b)", expr("~(a = b)"));
        assertEquals("a - -b", expr("a - -b"));
        assertEquals("-a.b[c]", expr("-a.b[c]"));
    }

    @Test
    void negatedComparisons() {
        assertEquals("a ~< b", expr("a ~< b"));
        assertEquals("a ~<= b", expr("a ~<= b"));
        assertEquals("a ~> b", expr("a ~> b"));
        assertEquals("a ~>= b", expr("a ~>= b"));
    }

    @Test
    void primaries() {
        assertEquals("int$unparse(a[i].x)", expr("int$unparse(a[i].x)"));
        assertEquals("array[int]$[1: 2, 3]", expr("array[int]$[1: 2, 3]"));
        assertEquals("ai$[]", expr("ai$[]"));
        assertEquals("ai$[5:]", expr("ai$[5:]"));
        assertEquals("point${x, y: 0, z: 1}", expr("point${x, y: 0, z: 1}"));
        assertEquals("force[int](x)", expr("force[int](x)"));
        assertEquals("up(down(x))", expr("up(down(x))"));
        assertEquals("sort[int](a)", expr("sort[int](a)"));
        assertEquals("table[string, int]$create(10)", expr("table[string, int]$create(10)"));
        assertEquals("'\\''", expr("'\\''"));
        assertEquals("\"a\\\"b\\n\\377\"", expr("\"a\\\"b\\n\\377\""));
        assertEquals("proctype (int) returns (int) signals (e(string), f)",
                expr("proctype (int) returns (int) signals (e(string), f)"));
    }

    @Test
    void bracketAfterNameIsNotResolvedBySyntax() {
        ParseResult result = clean("x = a[i]\ny = t[int]$f\nz = f(x)[i]");
        assertInstanceOf(Expr.BracketRef.class, ((Equate) result.unit().definitions().get(0)).value());
        assertInstanceOf(Expr.Op.class, ((Equate) result.unit().definitions().get(1)).value());
        assertInstanceOf(Expr.Fetch.class, ((Equate) result.unit().definitions().get(2)).value());
    }

    @Test
    void typesAsExpressions() {
        ParseResult result = clean("t = record[a, b: int, c: array[string]]\nu = oneof[none: null, some: t]");
        Expr.TypeExpr t = (Expr.TypeExpr) ((Equate) result.unit().definitions().get(0)).value();
        TypeSpec.Selector record = (TypeSpec.Selector) t.type();
        assertEquals(TypeSpec.SelectorKind.RECORD, record.kind());
        assertEquals(2, record.fields().size());
        assertEquals(2, record.fields().get(0).names().size());
    }

    @Test
    void parenthesizedExpressionCannotBeSelected() {
        assertFalse(messages("x = (a + b).c").isEmpty());
    }

    // ---------------------------------------------------------------- statements

    @Test
    void declarationsAndAssignments() {
        List<Stmt> s = statements("a: int\nb, c: int := f()\nd: int, e: string := f()\na, b := b, a\n"
                + "r.x := 1\nv[i] := 2\ng(a)");
        assertInstanceOf(Stmt.DeclStmt.class, s.get(0));
        assertEquals(7, s.size());
        assertInstanceOf(Stmt.DeclInit.class, s.get(2));
        assertEquals(2, ((Stmt.DeclInit) s.get(2)).decls().size());
        assertEquals(2, ((Stmt.Assign) s.get(3)).values().size());
        assertInstanceOf(Expr.Get.class, ((Stmt.SugarAssign) s.get(4)).target());
        assertInstanceOf(Expr.BracketRef.class, ((Stmt.SugarAssign) s.get(5)).target());
        assertInstanceOf(Stmt.InvokeStmt.class, s.get(6));
    }

    @Test
    void controlStatements() {
        List<Stmt> s = statements("""
                if a then b() elseif c then d() else e() end
                while a do break; continue end
                for i: int in int$from_to(1, 10) do f(i) end
                for i, j in pairs() do end
                for in forever() do end
                begin x: int := 1 end
                tagcase v tag a, b (n: int): f(n) tag c: others: g() end
                return(1, 2)
                """);
        Stmt.If i = (Stmt.If) s.get(0);
        assertEquals(2, i.arms().size());
        assertNotNull(i.otherwise());
        assertEquals(2, ((Stmt.While) s.get(1)).body().statements().size());
        assertEquals(1, ((Stmt.For) s.get(2)).decls().size());
        assertEquals(2, ((Stmt.For) s.get(3)).targets().size());
        assertTrue(((Stmt.For) s.get(4)).decls().isEmpty() && ((Stmt.For) s.get(4)).targets().isEmpty());
        Stmt.TagCase t = (Stmt.TagCase) s.get(6);
        assertEquals(2, t.arms().size());
        assertNotNull(t.arms().get(0).variable());
        assertNull(t.arms().get(1).variable());
        assertNotNull(t.others());
        assertEquals(2, ((Stmt.Return) s.get(7)).values().size());
    }

    @Test
    void exceptAndResignalAttachToTheStatementBefore() {
        List<Stmt> s = statements("""
                x := f()
                   except when a, b (n: int): g(n)
                          when c (*):
                          others (name: string): h(name)
                          end
                   resignal overflow
                y := 1; except when d: end
                """);
        assertEquals(2, s.size());
        Stmt.Resignal r = (Stmt.Resignal) s.get(0);
        Stmt.Except x = (Stmt.Except) r.statement();
        assertInstanceOf(Stmt.Assign.class, x.statement());
        assertEquals(2, x.handlers().size());
        assertTrue(x.handlers().get(1).anyArguments());
        assertNotNull(x.others().variable());
        assertInstanceOf(Stmt.Except.class, s.get(1));
    }

    @Test
    void severalVariablesTakeOneExpression() {
        assertEquals(List.of("only one expression is allowed after := in a declaration of several variables"),
                messages("p = proc ()\n  b, c: int := 1, 2\n  end p"));
    }

    @Test
    void equatesPrecedeStatements() {
        ParseResult result = clean("p = proc ()\n  n = 10\n  own k: int := 0\n  k := k + n\n  end p");
        Definition.Routine p = (Definition.Routine) result.unit().definitions().get(0);
        assertEquals(1, p.equates().size());
        assertEquals(1, p.owns().size());
        assertEquals(1, p.body().size());
        assertFalse(messages("p = proc ()\n  k: int := 0\n  n = 10\n  end p").isEmpty());
    }

    // ---------------------------------------------------------------- definitions

    @Test
    void routineHeading() {
        ParseResult result = clean("""
                search = iter [t, u: type] (a: array[t], x, y: u) yields (int, t) signals (not_found, bad(string))
                            where t has equal: proctype (t, t) returns (bool), lt: proctype (t, t) returns (bool),
                                  u in numeric
                    end search
                """);
        Definition.Routine r = (Definition.Routine) result.unit().definitions().get(0);
        assertTrue(r.isIter());
        assertEquals("search", r.name().text());
        assertEquals(1, r.parameters().size());
        assertEquals(2, r.arguments().size());
        assertEquals(2, r.results().size());
        assertEquals(2, r.signals().size());
        assertEquals(2, r.where().size());
        assertEquals(2, ((Equate.Has) r.where().get(0)).operations().size());
        assertEquals("numeric", ((Equate.In) r.where().get(1)).typeSetName().text());
        assertEquals("search", r.endName().text());
    }

    @Test
    void cluster() {
        ParseResult result = clean("""
                stack = cluster [t: type] is new, push, pop
                    rep = array[t]
                    own count: int := 0
                    new = proc () returns (cvt)
                        return(rep$new())
                        end new
                    push = proc (s: cvt, x: t)
                        rep$addh(s, x)
                        end push
                    pop = proc (s: cvt) returns (t) signals (empty)
                        return(rep$remh(s)) except when bounds: signal empty end
                        end pop
                    end stack
                numeric = {t | t has add: proctype (t, t) returns (t); z = int}
                """);
        Definition.Cluster c = (Definition.Cluster) result.unit().definitions().get(0);
        assertEquals(List.of("new", "push", "pop"), c.operations().stream().map(n -> n.text()).toList());
        assertEquals("rep", c.equates().get(0).name().text());
        assertEquals(1, c.owns().size());
        assertEquals(3, c.routines().size());
        Equate numeric = (Equate) result.unit().definitions().get(1);
        assertEquals(1, numeric.typeSet().operations().size());
        assertEquals(1, numeric.typeSet().equates().size());
    }

    @Test
    void namesAreCaseInsensitiveAndKeepTheirSpan() {
        ParseResult result = clean("Start_Up = PROC ()\n  END start_up");
        Definition.Routine r = (Definition.Routine) result.unit().definitions().get(0);
        assertEquals("start_up", r.name().text());
        assertEquals("Start_Up", result.source().slice(r.name().span()));
        assertEquals(new Span(0, 18), r.header());
        assertEquals(new Span(0, 33), r.span());
    }

    @Test
    void commentsStayInTheTokenList() {
        ParseResult result = clean("% heading\np = proc () % trailing\n  end p");
        assertEquals(2, result.tokens().stream().filter(t -> t.kind() == org.clu.lex.TokenKind.COMMENT).count());
    }

    // ---------------------------------------------------------------- recovery

    @Test
    void errorInOneStatementDoesNotHideTheNext() {
        ParseResult result = parse("p = proc ()\n  x := )\n  y := 2\n  end p\nq = proc ()\n  end q");
        assertEquals(1, result.diagnostics().size());
        assertEquals(2, result.unit().definitions().size());
        Definition.Routine p = (Definition.Routine) result.unit().definitions().get(0);
        assertInstanceOf(Stmt.Assign.class, p.body().get(p.body().size() - 1));
    }

    @Test
    void missingEndOfStatementIsReportedOnce() {
        ParseResult result = parse("p = proc ()\n  if a then b()\n  end p\nq = proc ()\n  end q");
        assertEquals(List.of("expected 'end' of the if statement"), messages(result.source().text()));
        assertEquals(2, result.unit().definitions().size());
    }

    @Test
    void missingEndOfRoutineInCluster() {
        ParseResult result = parse("c = cluster is f, g\n  f = proc ()\n  g = proc ()\n    end g\n  end c");
        assertEquals(1, result.diagnostics().size());
        Definition.Cluster c = (Definition.Cluster) result.unit().definitions().get(0);
        assertEquals(2, c.routines().size());
        assertNull(c.routines().get(0).endName());
    }

    @Test
    void garbageBetweenDefinitions() {
        ParseResult result = parse("p = proc ()\n  end p\n) ) what\nq = proc ()\n  end q");
        assertEquals(1, result.diagnostics().size());
        assertEquals(2, result.unit().definitions().size());
    }

    @Test
    void commonMistakes() {
        assertEquals(List.of("use of := instead of 'in'"),
                messages("p = proc ()\n for i: int := f() do end\n end p"));
        assertEquals(List.of("name after 'end' does not match p"), messages("p = proc ()\n end q"));
        assertEquals(List.of("'except' is not attached to a statement"),
                messages("p = proc ()\n except when a: end\n end p"));
        assertEquals(List.of("expression used as a statement"), messages("p = proc ()\n a + b\n end p"));
    }

    @Test
    void reservedWordWhereANameIsExpected() {
        assertEquals(List.of("'up' is a reserved word and cannot be a field"),
                messages("t = record[value: int, up: int]"));
        assertEquals(List.of("'up' is a reserved word and cannot be a field"), messages("t = record[up: int]"));
        assertEquals(List.of("'end' is a reserved word and cannot be a name"),
                messages("p = proc ()\n a, end: int := 1, 2\n end p").subList(0, 1));
    }
}
