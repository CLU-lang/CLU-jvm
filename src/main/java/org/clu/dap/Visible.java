package org.clu.dap;

import java.util.ArrayList;
import java.util.List;

import org.clu.ast.Definition;
import org.clu.ast.Equate;
import org.clu.ast.Name;
import org.clu.ast.Stmt;
import org.clu.sema.Analysis;
import org.clu.sema.Symbol;

/** The variables that a paused routine can see at a statement. */
final class Visible {

    /** A variable with the name it is declared with. */
    record Variable(String name, Symbol.Variable symbol) {
    }

    private final Analysis analysis;
    private final List<Variable> found = new ArrayList<>();
    /** The equates of the enclosing blocks. */
    private final List<Symbol.Constant> equates = new ArrayList<>();

    private Visible(Analysis analysis) {
        this.analysis = analysis;
    }

    /**
     * The arguments of the routine and the local variables visible at the statement that starts
     * at {@code offset}, in the order of their declarations: those declared in an enclosing
     * block before the statement, and those of an enclosing {@code for} statement, handler or
     * tagcase arm. With {@code offset} -1, only the arguments.
     */
    static List<Variable> locals(Analysis analysis, Definition.Routine routine, int offset) {
        Visible v = new Visible(analysis);
        v.decls(routine.arguments());
        if (offset >= 0) {
            v.statements(routine.body(), offset);
        }
        return v.found;
    }

    /**
     * What an expression sees at the statement that starts at {@code offset}, besides what the
     * routine sees everywhere: the local variables of {@link #locals} and the equates of the
     * enclosing blocks.
     */
    static List<Symbol> symbols(Analysis analysis, Definition.Routine routine, int offset) {
        Visible v = new Visible(analysis);
        if (offset >= 0) {
            v.statements(routine.body(), offset);
        }
        List<Symbol> list = new ArrayList<>(v.equates);
        for (Variable x : v.found) {
            list.add(x.symbol());
        }
        return list;
    }

    /** The own variables of the routine and then those of its cluster. */
    static List<Variable> owns(Analysis analysis, Definition.Routine routine, Definition.Cluster cluster) {
        Visible v = new Visible(analysis);
        v.owns(routine.owns());
        if (cluster != null) {
            v.owns(cluster.owns());
        }
        return v.found;
    }

    private void owns(List<Definition.Own> owns) {
        for (Definition.Own o : owns) {
            decls(o.decls());
        }
    }

    private void decls(List<Stmt.Decl> decls) {
        for (Stmt.Decl d : decls) {
            decl(d);
        }
    }

    private void decl(Stmt.Decl d) {
        if (d == null) {
            return;
        }
        for (Name n : d.names()) {
            if (analysis.symbol(n) instanceof Symbol.Variable v) {
                found.add(new Variable(n.text(), v));
            }
        }
    }

    private void statements(List<Stmt> statements, int offset) {
        for (Stmt s : statements) {
            if (s.span().start() >= offset && !s.span().contains(offset)) {
                return;
            }
            if (s.span().contains(offset)) {
                inside(s, offset);
                return;
            }
            declared(s);
        }
    }

    private void body(Stmt.Body body, int offset) {
        if (body != null && body.span().contains(offset)) {
            for (Equate e : body.equates()) {
                if (analysis.symbol(e.name()) instanceof Symbol.Constant k) {
                    equates.add(k);
                }
            }
            statements(body.statements(), offset);
        }
    }

    private static boolean contains(Stmt.Body body, int offset) {
        return body != null && body.span().contains(offset);
    }

    /** The variables that a statement declares for the statements after it. */
    private void declared(Stmt s) {
        switch (s) {
            case Stmt.DeclStmt d -> decl(d.decl());
            case Stmt.DeclInit d -> decls(d.decls());
            case Stmt.Except x -> declared(x.statement());
            case Stmt.Resignal r -> declared(r.statement());
            default -> {
            }
        }
    }

    /** Descends into the statement that contains {@code offset}. */
    private void inside(Stmt s, int offset) {
        switch (s) {
            case Stmt.If i -> {
                for (Stmt.IfArm arm : i.arms()) {
                    body(arm.body(), offset);
                }
                body(i.otherwise(), offset);
            }
            case Stmt.While w -> body(w.body(), offset);
            case Stmt.For f -> {
                if (contains(f.body(), offset)) {
                    decls(f.decls());
                    body(f.body(), offset);
                }
            }
            case Stmt.TagCase t -> {
                for (Stmt.TagArm arm : t.arms()) {
                    if (contains(arm.body(), offset)) {
                        decl(arm.variable());
                        body(arm.body(), offset);
                    }
                }
                body(t.others(), offset);
            }
            case Stmt.Begin b -> body(b.body(), offset);
            case Stmt.Except x -> {
                if (x.statement().span().contains(offset)) {
                    inside(x.statement(), offset);
                    return;
                }
                for (Stmt.Handler h : x.handlers()) {
                    if (contains(h.body(), offset)) {
                        decls(h.decls());
                        body(h.body(), offset);
                    }
                }
                if (x.others() != null && contains(x.others().body(), offset)) {
                    decl(x.others().variable());
                    body(x.others().body(), offset);
                }
            }
            case Stmt.Resignal r -> inside(r.statement(), offset);
            default -> {
            }
        }
    }
}
