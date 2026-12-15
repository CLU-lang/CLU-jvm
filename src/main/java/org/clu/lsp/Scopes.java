package org.clu.lsp;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.clu.ast.CompilationUnit;
import org.clu.ast.Definition;
import org.clu.ast.Equate;
import org.clu.ast.Name;
import org.clu.ast.Node;
import org.clu.ast.Stmt;
import org.clu.parse.ParseResult;
import org.clu.sema.Analysis;
import org.clu.sema.Library;
import org.clu.sema.Symbol;

/**
 * The names that can be used at a place of a source: the declarations of the enclosing blocks,
 * routine and cluster, then the modules and equates of the program, then those of the library.
 * An inner name hides an outer one with the same spelling.
 */
final class Scopes {

    /** How far away a name is declared; nearer names are listed first. */
    enum Rank {
        LOCAL, CLUSTER, PROGRAM, LIBRARY
    }

    /** A name that can be used, the symbol it denotes and where it comes from. */
    record Visible(String name, Symbol symbol, Rank rank) {
    }

    private static volatile List<Visible> library;

    private Scopes() {
    }

    /**
     * The names visible at an offset of the main unit of an analysis.
     *
     * @param path  the path of nodes from the unit down to the place ({@link org.clu.ast.NodeFinder#path})
     * @param units the units of the program, the main unit first
     */
    static List<Visible> visible(Analysis a, List<Node> path, int offset, List<Analysis> units) {
        Map<String, Visible> seen = new LinkedHashMap<>();
        Collector c = new Collector(a, seen);
        for (int i = path.size() - 1; i >= 0; i--) {
            Node n = path.get(i);
            Node child = i + 1 < path.size() ? path.get(i + 1) : null;
            switch (n) {
                case Stmt.Body b -> {
                    c.equates(b.equates(), Rank.LOCAL);
                    c.statements(b.statements(), offset, Rank.LOCAL);
                }
                case Stmt.For f when child == f.body() -> c.decls(f.decls(), Rank.LOCAL);
                case Stmt.Handler h when child == h.body() -> c.decls(h.decls(), Rank.LOCAL);
                case Stmt.OthersArm o when child == o.body() && o.variable() != null ->
                        c.decls(List.of(o.variable()), Rank.LOCAL);
                case Stmt.TagArm t when child == t.body() && t.variable() != null ->
                        c.decls(List.of(t.variable()), Rank.LOCAL);
                case Definition.Routine r -> {
                    c.statements(r.body(), offset, Rank.LOCAL);
                    c.owns(r.owns(), Rank.LOCAL);
                    c.equates(r.equates(), Rank.LOCAL);
                    c.decls(r.arguments(), Rank.LOCAL);
                    c.decls(r.parameters(), Rank.LOCAL);
                }
                case Definition.Cluster k -> {
                    for (Definition.Routine r : k.routines()) {
                        c.name(r.name(), Rank.CLUSTER);
                    }
                    c.owns(k.owns(), Rank.CLUSTER);
                    c.equates(k.equates(), Rank.CLUSTER);
                    c.decls(k.parameters(), Rank.CLUSTER);
                }
                default -> {
                }
            }
        }
        for (Analysis u : units) {
            globals(u, seen, Rank.PROGRAM);
        }
        for (Visible v : library()) {
            seen.putIfAbsent(v.name(), v);
        }
        return new ArrayList<>(seen.values());
    }

    /** The modules and equates of the library. */
    private static List<Visible> library() {
        List<Visible> l = library;
        if (l == null) {
            Map<String, Visible> seen = new LinkedHashMap<>();
            for (Analysis a : Library.get().specifications()) {
                globals(a, seen, Rank.LIBRARY);
            }
            for (Analysis a : Library.get().sources()) {
                globals(a, seen, Rank.LIBRARY);
            }
            l = List.copyOf(seen.values());
            library = l;
        }
        return l;
    }

    /** The routines, clusters and equates at the top level of a unit and of its include files. */
    private static void globals(Analysis a, Map<String, Visible> seen, Rank rank) {
        for (Symbol.Routine r : a.routines()) {
            if (r.owner() == null) {
                seen.putIfAbsent(r.name(), new Visible(r.name(), r, rank));
            }
        }
        for (Symbol.Cluster k : a.clusters()) {
            seen.putIfAbsent(k.typeName(), new Visible(k.typeName(), k, rank));
        }
        List<CompilationUnit> units = new ArrayList<>();
        units.add(a.parse().unit());
        for (ParseResult include : a.includes()) {
            units.add(include.unit());
        }
        Collector c = new Collector(a, seen);
        for (CompilationUnit u : units) {
            for (Definition d : u.definitions()) {
                if (d instanceof Equate e) {
                    c.name(e.name(), rank);
                }
            }
        }
    }

    /** Adds the declared names that have a symbol, keeping names that are already there. */
    private record Collector(Analysis a, Map<String, Visible> seen) {

        void name(Name n, Rank rank) {
            if (n == null || seen.containsKey(n.text())) {
                return;
            }
            Symbol s = a.symbol(n);
            if (s != null) {
                seen.put(n.text(), new Visible(n.text(), s, rank));
            }
        }

        void decls(List<Stmt.Decl> decls, Rank rank) {
            for (Stmt.Decl d : decls) {
                for (Name n : d.names()) {
                    name(n, rank);
                }
            }
        }

        void equates(List<Equate> equates, Rank rank) {
            for (Equate e : equates) {
                name(e.name(), rank);
            }
        }

        void owns(List<Definition.Own> owns, Rank rank) {
            for (Definition.Own o : owns) {
                decls(o.decls(), rank);
            }
        }

        /** The variables declared by the statements of a body before the offset. */
        void statements(List<Stmt> statements, int offset, Rank rank) {
            for (int i = statements.size() - 1; i >= 0; i--) {
                Stmt s = statements.get(i);
                if (s.span().start() >= offset) {
                    continue;
                }
                // A declaration can have handlers or a resignal: x: int := e except when ... end.
                while (s instanceof Stmt.Except e && (e.statement() instanceof Stmt.DeclInit
                        || e.statement() instanceof Stmt.Except || e.statement() instanceof Stmt.Resignal)
                        || s instanceof Stmt.Resignal r && (r.statement() instanceof Stmt.DeclInit
                                || r.statement() instanceof Stmt.Except || r.statement() instanceof Stmt.Resignal)) {
                    s = s instanceof Stmt.Except e ? e.statement() : ((Stmt.Resignal) s).statement();
                }
                switch (s) {
                    case Stmt.DeclStmt d -> decls(List.of(d.decl()), rank);
                    // The variables of a declaration with initialization are not visible in its value.
                    case Stmt.DeclInit d when d.span().end() >= offset -> {
                    }
                    case Stmt.DeclInit d -> decls(d.decls(), rank);
                    default -> {
                    }
                }
            }
        }
    }
}
