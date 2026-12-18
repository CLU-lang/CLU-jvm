package org.clu.dap;

import java.util.List;
import java.util.TreeMap;

import org.clu.ast.Definition;
import org.clu.ast.Stmt;
import org.clu.sema.Analysis;
import org.clu.sema.Symbol;
import org.clu.source.SourceText;

/**
 * The lines of a unit where the interpreter in debug mode reports a statement: the lines where
 * a breakpoint can stop. They follow the rules of the interpreter: a declaration without a
 * value and the statements {@code begin}, {@code except} and {@code resignal} report nothing of
 * their own, a {@code while} statement and an {@code elseif} arm report their test.
 */
final class Lines {

    private final Analysis analysis;
    private final SourceText source;
    /** The lines with statements, with the start of the first statement on each. */
    private final TreeMap<Integer, Integer> lines = new TreeMap<>();

    Lines(Analysis analysis) {
        this.analysis = analysis;
        this.source = analysis.parse().source();
        for (Definition d : analysis.parse().unit().definitions()) {
            switch (d) {
                case Definition.Routine r -> statements(r.body());
                case Definition.Cluster c -> c.routines().forEach(r -> statements(r.body()));
                default -> {
                }
            }
        }
    }

    SourceText source() {
        return source;
    }

    Analysis analysis() {
        return analysis;
    }

    /** The first line at or after {@code line} with a statement, or -1. */
    int resolve(int line) {
        Integer l = lines.ceilingKey(line);
        return l == null ? -1 : l;
    }

    /** The start of the first statement on a line with statements. */
    int offset(int line) {
        return lines.get(line);
    }

    /**
     * The start of the first statement that a routine of this unit reports when it is entered,
     * or -1 if it reports none.
     */
    int first(Symbol.Routine r) {
        int start = r.node().span().start();
        int end = r.node().span().end();
        int first = -1;
        for (int offset : lines.subMap(source.position(start).line(), true, source.position(end).line(), true)
                .values()) {
            if (offset >= start && offset < end && (first < 0 || offset < first)) {
                first = offset;
            }
        }
        return first;
    }

    /** The routine whose body contains {@code offset}, or {@code null}. */
    Symbol.Routine routineAt(int offset) {
        for (Symbol.Routine r : analysis.routines()) {
            if (r.node().span().contains(offset)) {
                return r;
            }
        }
        return null;
    }

    private void add(int offset) {
        lines.merge(source.position(offset).line(), offset, Math::min);
    }

    private void statements(List<Stmt> statements) {
        for (Stmt s : statements) {
            statement(s);
        }
    }

    private void body(Stmt.Body body) {
        if (body != null) {
            statements(body.statements());
        }
    }

    private void statement(Stmt s) {
        switch (s) {
            case Stmt.DeclStmt d -> {
            }
            case Stmt.Begin b -> body(b.body());
            case Stmt.Except x -> {
                statement(x.statement());
                x.handlers().forEach(h -> body(h.body()));
                if (x.others() != null) {
                    body(x.others().body());
                }
            }
            case Stmt.Resignal r -> statement(r.statement());
            case Stmt.If i -> {
                add(s.span().start());
                for (int k = 0; k < i.arms().size(); k++) {
                    if (k > 0) {
                        add(i.arms().get(k).span().start());
                    }
                    body(i.arms().get(k).body());
                }
                body(i.otherwise());
            }
            case Stmt.While w -> {
                add(s.span().start());
                body(w.body());
            }
            case Stmt.For f -> {
                add(s.span().start());
                body(f.body());
            }
            case Stmt.TagCase t -> {
                add(s.span().start());
                t.arms().forEach(a -> body(a.body()));
                body(t.others());
            }
            case Stmt.Bad b -> {
            }
            default -> add(s.span().start());
        }
    }
}
