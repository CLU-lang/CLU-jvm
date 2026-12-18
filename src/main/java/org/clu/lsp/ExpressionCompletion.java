package org.clu.lsp;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;

import org.clu.LanguageOptions;
import org.clu.ast.Expr;
import org.clu.ast.Name;
import org.clu.ast.Node;
import org.clu.ast.NodeFinder;
import org.clu.sema.Analysis;
import org.clu.sema.Snippet;
import org.clu.sema.Symbol;
import org.clu.sema.Type;
import org.clu.sema.TypeArg;

/**
 * Completion in an expression that stands before a statement of a routine, as in the console of
 * a debugger. As in the editor, the text up to the cursor is checked with a marker at the cursor
 * (and the brackets that are still open closed after it), and the place of the marker tells what
 * to propose: the operations of a type after {@code $}, the fields of a value after {@code .},
 * else the names visible at the statement and the reserved words of expressions.
 */
public final class ExpressionCompletion {

    /**
     * A proposal.
     *
     * @param type   what it is, as the debug adapter protocol names it: {@code variable},
     *               {@code function}, {@code method}, {@code field}, {@code class},
     *               {@code value} or {@code keyword}
     * @param detail its type, or {@code null}
     * @param sort   the key to sort it by: nearer names first
     */
    public record Proposal(String label, String type, String detail, String sort) {
    }

    /** The statement where the expression stands. */
    public record Place(Analysis unit, Symbol.Routine routine, int offset, List<? extends Symbol> visible,
            Map<Symbol.Param, TypeArg> instance, UnaryOperator<Type> concrete, List<Analysis> units) {
    }

    private ExpressionCompletion() {
    }

    /**
     * What can be written at the cursor.
     *
     * @param text   the expression being typed
     * @param cursor the position of the cursor in {@code text}
     * @param place  where the expression stands: the unit and routine, the start of the
     *               statement (-1 before the first one), the local variables and equates visible
     *               there, the actual parameters of the instance, and how its types become those
     *               of the instance
     */
    public static List<Proposal> complete(String text, int cursor, LanguageOptions options, Place place) {
        cursor = Math.max(0, Math.min(cursor, text.length()));
        if (Completion.inCommentOrLiteral(text, cursor)) {
            return List.of();
        }
        String before = text.substring(0, cursor);
        String variant = before + Completion.MARKER + closers(before);
        Snippet s = Snippet.check(variant, options, place.unit(), place.routine(), place.visible(),
                place.instance());
        int at = place.offset() >= 0 ? place.offset() : place.routine().node().span().start();
        List<Node> around = NodeFinder.path(place.unit().parse().unit(), at);
        Map<String, Proposal> found = new LinkedHashMap<>();
        List<Node> path = new ArrayList<>();
        if (s.syntaxError() || s.expression() == null || !Completion.find(s.expression(), path)) {
            names(found, place, around, at);
            return List.copyOf(found.values());
        }
        Analysis a = s.analysis();
        Name name = (Name) path.get(path.size() - 1);
        Node parent = path.size() > 1 ? path.get(path.size() - 2) : null;
        Node grand = path.size() > 2 ? path.get(path.size() - 3) : null;
        UnaryOperator<Type> concrete = t -> t == null ? null : place.concrete().apply(t);
        switch (parent) {
            case Expr.Op op when op.name() == name ->
                    members(found, Completion.operations(concrete.apply(a.type(op.type())), around));
            case Expr.Get g when g.selector() == name ->
                    members(found, Completion.fields(concrete.apply(Features.valueType(a, g.object())), around));
            case Expr.Field f when grand instanceof Expr.RecordCons rc ->
                    members(found, Completion.recordFields(concrete.apply(a.type(rc.type()))));
            case null, default -> names(found, place, around, at);
        }
        return List.copyOf(found.values());
    }

    /** The brackets that close those still open in {@code text}, innermost first. */
    static String closers(String text) {
        StringBuilder open = new StringBuilder();
        char quote = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (quote != 0) {
                if (c == '\\') {
                    i++;
                } else if (c == quote) {
                    quote = 0;
                }
                continue;
            }
            switch (c) {
                case '"', '\'' -> quote = c;
                case '(' -> open.append(')');
                case '[' -> open.append(']');
                case '{' -> open.append('}');
                case ')', ']', '}' -> {
                    if (!open.isEmpty() && open.charAt(open.length() - 1) == c) {
                        open.setLength(open.length() - 1);
                    }
                }
                default -> {
                }
            }
        }
        return open.reverse().toString();
    }

    private static void members(Map<String, Proposal> found, List<Completion.Member> members) {
        for (Completion.Member m : members) {
            String detail = m.detail() != null ? m.detail() : detail(m.symbol(), t -> t);
            add(found, m.name(), m.kind(), detail, 0);
        }
    }

    /** The names visible at the statement, nearer ones first, and the reserved words of expressions. */
    private static void names(Map<String, Proposal> found, Place place, List<Node> around, int at) {
        for (Scopes.Visible v : Scopes.visible(place.unit(), around, at, place.units())) {
            add(found, v.name(), Completion.kind(v.symbol()), detail(v.symbol(), place.concrete()),
                    v.rank().ordinal());
        }
        for (String w : Completion.EXPRESSION_WORDS) {
            add(found, w, Completion.KEYWORD, null, 9);
        }
    }

    private static String detail(Symbol s, UnaryOperator<Type> concrete) {
        return switch (s) {
            case Symbol.Variable v -> String.valueOf(concrete.apply(v.type()));
            case Symbol.Param p -> p.isType() ? "type" : String.valueOf(concrete.apply(p.type()));
            case Symbol.Routine r -> String.valueOf(r.signature());
            case null, default -> null;
        };
    }

    private static void add(Map<String, Proposal> found, String label, int kind, String detail, int rank) {
        found.putIfAbsent(label, new Proposal(label, type(kind), detail, rank + label));
    }

    /** The type of a proposal in the debug adapter protocol for a completion item kind of the editor. */
    private static String type(int kind) {
        return switch (kind) {
            case Completion.METHOD -> "method";
            case Completion.FUNCTION -> "function";
            case Completion.FIELD -> "field";
            case Completion.VARIABLE -> "variable";
            case Completion.CLASS, Completion.TYPE_PARAMETER -> "class";
            case Completion.CONSTANT -> "value";
            default -> "keyword";
        };
    }
}
