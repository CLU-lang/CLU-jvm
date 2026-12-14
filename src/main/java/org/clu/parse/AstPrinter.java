package org.clu.parse;

import java.util.List;
import java.util.function.Consumer;

import org.clu.ast.CompilationUnit;
import org.clu.ast.Definition;
import org.clu.ast.Equate;
import org.clu.ast.Expr;
import org.clu.ast.Name;
import org.clu.ast.Stmt;
import org.clu.ast.TypeSpec;

/**
 * Prints a syntax tree as CLU source text.
 *
 * <p>The output of a tree without {@code Bad} nodes parses to an equal tree. Comments are not
 * printed, and nested infix expressions are fully parenthesized.
 */
public final class AstPrinter {

    private static final String INDENT = "    ";

    private final StringBuilder out = new StringBuilder();
    private int depth;

    private AstPrinter() {
    }

    public static String print(CompilationUnit unit) {
        AstPrinter p = new AstPrinter();
        boolean first = true;
        for (Definition d : unit.definitions()) {
            if (!first && !(d instanceof Equate)) {
                p.out.append('\n');
            }
            first = false;
            p.definition(d);
        }
        return p.out.toString();
    }

    public static String print(Expr e) {
        AstPrinter p = new AstPrinter();
        p.expr(e);
        return p.out.toString();
    }

    public static String print(TypeSpec t) {
        AstPrinter p = new AstPrinter();
        p.type(t);
        return p.out.toString();
    }

    // ---------------------------------------------------------------- helpers

    private void line(String text) {
        indent();
        out.append(text).append('\n');
    }

    private void indent() {
        out.append(INDENT.repeat(depth));
    }

    private <T> void list(List<T> items, Consumer<T> each) {
        boolean first = true;
        for (T item : items) {
            if (!first) {
                out.append(", ");
            }
            first = false;
            each.accept(item);
        }
    }

    private void names(List<Name> names) {
        list(names, n -> out.append(n.text()));
    }

    // ---------------------------------------------------------------- definitions

    private void definition(Definition d) {
        switch (d) {
            case Definition.Routine r -> routine(r);
            case Definition.Cluster c -> cluster(c);
            case Equate e -> {
                indent();
                equate(e);
                out.append('\n');
            }
            case Definition.Directive dir -> {
                out.append("# ").append(dir.name().text());
                if (dir.argument() != null) {
                    out.append(' ');
                    string(dir.argument());
                }
                out.append('\n');
            }
        }
    }

    private void routine(Definition.Routine r) {
        indent();
        out.append(r.name().text()).append(r.isIter() ? " = iter " : " = proc ");
        if (!r.parameters().isEmpty()) {
            out.append('[');
            list(r.parameters(), this::decl);
            out.append("] ");
        }
        out.append('(');
        list(r.arguments(), this::decl);
        out.append(')');
        results(r.results(), !r.isIter());
        signals(r.signals());
        where(r.where());
        out.append('\n');
        depth++;
        for (Equate e : r.equates()) {
            indent();
            equate(e);
            out.append('\n');
        }
        owns(r.owns());
        for (Stmt s : r.body()) {
            statement(s);
        }
        line("end " + r.name().text());
        depth--;
    }

    private void cluster(Definition.Cluster c) {
        indent();
        out.append(c.name().text()).append(" = cluster ");
        if (!c.parameters().isEmpty()) {
            out.append('[');
            list(c.parameters(), this::decl);
            out.append("] ");
        }
        out.append("is ");
        names(c.operations());
        where(c.where());
        out.append('\n');
        depth++;
        for (Equate e : c.equates()) {
            indent();
            equate(e);
            out.append('\n');
        }
        owns(c.owns());
        for (Definition.Routine r : c.routines()) {
            out.append('\n');
            routine(r);
        }
        line("end " + c.name().text());
        depth--;
    }

    private void owns(List<Definition.Own> owns) {
        for (Definition.Own o : owns) {
            indent();
            out.append("own ");
            list(o.decls(), this::decl);
            if (o.value() != null) {
                out.append(" := ");
                expr(o.value());
            }
            out.append('\n');
        }
    }

    private void equate(Equate e) {
        out.append(e.name().text()).append(" = ");
        if (e.typeSet() != null) {
            typeSet(e.typeSet());
        } else {
            expr(e.value());
        }
    }

    private void typeSet(Equate.TypeSet set) {
        String t = set.parameter().text();
        out.append('{').append(t).append(" | ").append(t).append(" has ");
        list(set.operations(), this::operDecl);
        for (Equate e : set.equates()) {
            out.append("; ");
            equate(e);
        }
        out.append('}');
    }

    private void operDecl(Equate.OperDecl d) {
        list(d.names(), n -> {
            out.append(n.name().text());
            if (!n.parameters().isEmpty()) {
                out.append('[');
                list(n.parameters(), this::expr);
                out.append(']');
            }
        });
        out.append(": ");
        type(d.type());
    }

    private void where(List<Equate.Restriction> restrictions) {
        if (restrictions.isEmpty()) {
            return;
        }
        out.append(" where ");
        list(restrictions, r -> {
            out.append(r.parameter().text());
            switch (r) {
                case Equate.Has has -> {
                    out.append(" has ");
                    list(has.operations(), this::operDecl);
                }
                case Equate.In in -> {
                    out.append(" in ");
                    if (in.typeSetName() != null) {
                        out.append(in.typeSetName().text());
                    } else if (in.typeSet() != null) {
                        typeSet(in.typeSet());
                    }
                }
            }
        });
    }

    private void results(List<TypeSpec> results, boolean isProc) {
        if (!results.isEmpty()) {
            out.append(isProc ? " returns (" : " yields (");
            list(results, this::type);
            out.append(')');
        }
    }

    private void signals(List<TypeSpec.ExceptionSpec> signals) {
        if (!signals.isEmpty()) {
            out.append(" signals (");
            list(signals, s -> {
                out.append(s.name().text());
                if (!s.types().isEmpty()) {
                    out.append('(');
                    list(s.types(), this::type);
                    out.append(')');
                }
            });
            out.append(')');
        }
    }

    private void decl(Stmt.Decl d) {
        names(d.names());
        out.append(": ");
        type(d.type());
    }

    // ---------------------------------------------------------------- types

    private void type(TypeSpec t) {
        switch (t) {
            case TypeSpec.Builtin b -> out.append(b.kind().spelling());
            case TypeSpec.Named n -> {
                out.append(n.name().text());
                if (!n.parameters().isEmpty()) {
                    out.append('[');
                    list(n.parameters(), this::expr);
                    out.append(']');
                }
            }
            case TypeSpec.Selector s -> {
                out.append(s.kind().spelling());
                fieldSpecs(s.fields());
            }
            case TypeSpec.NamedSelector s -> {
                out.append(s.name().text());
                fieldSpecs(s.fields());
            }
            case TypeSpec.Apply a -> {
                out.append(a.isIter() ? "itertype (" : "proctype (");
                list(a.arguments(), this::type);
                out.append(')');
                results(a.results(), !a.isIter());
                signals(a.signals());
            }
            case TypeSpec.Bad b -> out.append("<bad type>");
        }
    }

    private void fieldSpecs(List<TypeSpec.FieldSpec> fields) {
        out.append('[');
        list(fields, f -> {
            names(f.names());
            out.append(": ");
            type(f.type());
        });
        out.append(']');
    }

    // ---------------------------------------------------------------- statements

    private void body(Stmt.Body b) {
        depth++;
        for (Equate e : b.equates()) {
            indent();
            equate(e);
            out.append('\n');
        }
        for (Stmt s : b.statements()) {
            statement(s);
        }
        depth--;
    }

    private void statement(Stmt s) {
        switch (s) {
            case Stmt.DeclStmt d -> {
                indent();
                decl(d.decl());
                out.append('\n');
            }
            case Stmt.DeclInit d -> {
                indent();
                list(d.decls(), this::decl);
                out.append(" := ");
                expr(d.value());
                out.append('\n');
            }
            case Stmt.Assign a -> {
                indent();
                names(a.targets());
                out.append(" := ");
                list(a.values(), this::expr);
                out.append('\n');
            }
            case Stmt.SugarAssign a -> {
                indent();
                expr(a.target());
                out.append(" := ");
                expr(a.value());
                out.append('\n');
            }
            case Stmt.InvokeStmt i -> {
                indent();
                expr(i.invocation());
                out.append('\n');
            }
            case Stmt.If i -> {
                boolean first = true;
                for (Stmt.IfArm arm : i.arms()) {
                    indent();
                    out.append(first ? "if " : "elseif ");
                    first = false;
                    expr(arm.test());
                    out.append(" then\n");
                    body(arm.body());
                }
                if (i.otherwise() != null) {
                    line("else");
                    body(i.otherwise());
                }
                line("end");
            }
            case Stmt.While w -> {
                indent();
                out.append("while ");
                expr(w.test());
                out.append(" do\n");
                body(w.body());
                line("end");
            }
            case Stmt.For f -> {
                indent();
                out.append("for ");
                if (!f.decls().isEmpty()) {
                    list(f.decls(), this::decl);
                    out.append(' ');
                } else if (!f.targets().isEmpty()) {
                    names(f.targets());
                    out.append(' ');
                }
                out.append("in ");
                expr(f.call());
                out.append(" do\n");
                body(f.body());
                line("end");
            }
            case Stmt.TagCase t -> {
                indent();
                out.append("tagcase ");
                expr(t.subject());
                out.append('\n');
                for (Stmt.TagArm arm : t.arms()) {
                    indent();
                    out.append("tag ");
                    names(arm.tags());
                    if (arm.variable() != null) {
                        out.append(" (");
                        decl(arm.variable());
                        out.append(')');
                    }
                    out.append(":\n");
                    body(arm.body());
                }
                if (t.others() != null) {
                    line("others:");
                    body(t.others());
                }
                line("end");
            }
            case Stmt.Return r -> valuesStatement("return", r.values());
            case Stmt.Yield y -> valuesStatement("yield", y.values());
            case Stmt.Signal g -> valuesStatement("signal " + g.name().text(), g.arguments());
            case Stmt.Exit x -> valuesStatement("exit " + x.name().text(), x.arguments());
            case Stmt.Break b -> line("break");
            case Stmt.Continue c -> line("continue");
            case Stmt.Begin b -> {
                line("begin");
                body(b.body());
                line("end");
            }
            case Stmt.Except x -> {
                statement(x.statement());
                line("except");
                for (Stmt.Handler h : x.handlers()) {
                    indent();
                    out.append("when ");
                    names(h.names());
                    if (h.anyArguments()) {
                        out.append(" (*)");
                    } else if (!h.decls().isEmpty()) {
                        out.append(" (");
                        list(h.decls(), this::decl);
                        out.append(')');
                    }
                    out.append(":\n");
                    body(h.body());
                }
                if (x.others() != null) {
                    indent();
                    out.append("others");
                    if (x.others().variable() != null) {
                        out.append(" (");
                        decl(x.others().variable());
                        out.append(')');
                    }
                    out.append(":\n");
                    body(x.others().body());
                }
                line("end");
            }
            case Stmt.Resignal r -> {
                statement(r.statement());
                indent();
                out.append("resignal ");
                names(r.names());
                out.append('\n');
            }
            case Stmt.Bad b -> line("<bad statement>");
        }
    }

    private void valuesStatement(String keyword, List<Expr> values) {
        indent();
        out.append(keyword);
        if (!values.isEmpty()) {
            out.append('(');
            list(values, this::expr);
            out.append(')');
        }
        out.append('\n');
    }

    // ---------------------------------------------------------------- expressions

    /** An operand of an operator: an infix expression is parenthesized. */
    private void operand(Expr e) {
        if (e instanceof Expr.Binary) {
            out.append('(');
            expr(e);
            out.append(')');
        } else {
            expr(e);
        }
    }

    private void expr(Expr e) {
        switch (e) {
            case Expr.IntLit i -> out.append(i.value());
            case Expr.RealLit r -> out.append(r.value());
            case Expr.CharLit c -> {
                out.append('\'');
                character(c.value(), '\'');
                out.append('\'');
            }
            case Expr.StringLit s -> string(s.value());
            case Expr.BoolLit b -> out.append(b.value());
            case Expr.NilLit n -> out.append("nil");
            case Expr.Ident i -> out.append(i.name().text());
            case Expr.TypeExpr t -> type(t.type());
            case Expr.BracketRef r -> {
                out.append(r.name().text()).append('[');
                list(r.arguments(), this::expr);
                out.append(']');
            }
            case Expr.Op op -> {
                type(op.type());
                out.append('$').append(op.name().text());
                if (!op.parameters().isEmpty()) {
                    out.append('[');
                    list(op.parameters(), this::expr);
                    out.append(']');
                }
            }
            case Expr.RecordCons r -> {
                type(r.type());
                out.append("${");
                list(r.fields(), f -> {
                    names(f.names());
                    out.append(": ");
                    expr(f.value());
                });
                out.append('}');
            }
            case Expr.ArrayCons a -> {
                type(a.type());
                out.append("$[");
                if (a.low() != null) {
                    expr(a.low());
                    out.append(a.elements().isEmpty() ? ":" : ": ");
                }
                list(a.elements(), this::expr);
                out.append(']');
            }
            case Expr.Get g -> {
                expr(g.object());
                out.append('.').append(g.selector().text());
            }
            case Expr.Fetch f -> {
                expr(f.object());
                out.append('[');
                expr(f.index());
                out.append(']');
            }
            case Expr.Invoke i -> {
                expr(i.target());
                out.append('(');
                list(i.arguments(), this::expr);
                out.append(')');
            }
            case Expr.Force f -> {
                out.append("force[");
                type(f.type());
                out.append(']');
            }
            case Expr.Up u -> {
                out.append("up(");
                expr(u.operand());
                out.append(')');
            }
            case Expr.Down d -> {
                out.append("down(");
                expr(d.operand());
                out.append(')');
            }
            case Expr.Not n -> {
                out.append('~');
                operand(n.operand());
            }
            case Expr.Minus m -> {
                out.append('-');
                operand(m.operand());
            }
            case Expr.Binary b -> {
                operand(b.left());
                out.append(' ');
                if (b.negated()) {
                    out.append('~');
                }
                out.append(b.op().symbol()).append(' ');
                operand(b.right());
            }
            case Expr.Bad b -> out.append("<bad expression>");
        }
    }

    private void string(String value) {
        out.append('"');
        for (int i = 0; i < value.length(); i++) {
            character(value.charAt(i), '"');
        }
        out.append('"');
    }

    /** One character of a literal that is delimited by {@code quote}. */
    private void character(char c, char quote) {
        if (c == '\\' || c == quote) {
            out.append('\\').append(c);
        } else if (c == '\n') {
            out.append("\\n");
        } else if (c == '\t') {
            out.append("\\t");
        } else if (c < 32 || c > 126) {
            out.append('\\').append((char) ('0' + (c >> 6 & 7))).append((char) ('0' + (c >> 3 & 7)))
                    .append((char) ('0' + (c & 7)));
        } else {
            out.append(c);
        }
    }
}
