package org.clu.lsp;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.clu.ast.Definition;
import org.clu.ast.Equate;
import org.clu.ast.Name;
import org.clu.ast.Node;
import org.clu.ast.NodeFinder;
import org.clu.ast.Stmt;
import org.clu.ast.Walker;
import org.clu.lex.Token;
import org.clu.lex.TokenKind;
import org.clu.parse.ParseResult;
import org.clu.source.Span;

/**
 * Folding ranges and selection ranges. Both come from the syntax tree and the tokens of the
 * document alone, so they also work while the program has errors.
 *
 * <p>Folding keeps the closing {@code end} visible: a routine, cluster, {@code for},
 * {@code while} or {@code begin} folds from its first line to the line before its {@code end}.
 * An {@code if}, {@code tagcase} or {@code except} folds arm by arm, so that the lines with
 * {@code elseif}, {@code else}, {@code tag}, {@code others} and {@code when} stay visible.
 * Equates and {@code own} declarations of more than one line fold as a whole, and so do blocks
 * of two or more lines that hold only a comment.
 */
final class Ranges {

    private Ranges() {
    }

    // ---------------------------------------------------------------- folding

    /** The folding ranges of a document, sorted by their first line. */
    static List<Object> folding(ParseResult parse, LineMap lines) {
        Folds folds = new Folds(parse, lines);
        Walker.walk(parse.unit(), folds::visit);
        folds.comments();
        List<Object> result = new ArrayList<>();
        for (Map.Entry<Integer, Fold> e : folds.byStart.entrySet()) {
            Fold f = e.getValue();
            result.add(Json.object("startLine", e.getKey(), "endLine", f.end(), "kind", f.comment() ? "comment" : null));
        }
        return result;
    }

    private record Fold(int end, boolean comment) {
    }

    private static final class Folds {

        private final ParseResult parse;
        private final LineMap lines;
        private final List<Token> code = new ArrayList<>();
        final TreeMap<Integer, Fold> byStart = new TreeMap<>();

        Folds(ParseResult parse, LineMap lines) {
            this.parse = parse;
            this.lines = lines;
            for (Token t : parse.tokens()) {
                if (t.kind() != TokenKind.COMMENT && t.kind() != TokenKind.EOF) {
                    code.add(t);
                }
            }
        }

        void visit(Node n) {
            switch (n) {
                case Definition.Routine r -> whole(r.span());
                case Definition.Cluster k -> whole(k.span());
                case Stmt.For f -> whole(f.span());
                case Stmt.While w -> whole(w.span());
                case Stmt.Begin b -> whole(b.span());
                case Stmt.If i -> {
                    List<Integer> starts = new ArrayList<>();
                    for (Stmt.IfArm arm : i.arms()) {
                        starts.add(keywordLine(arm.span().start()));
                    }
                    if (i.otherwise() != null) {
                        starts.add(keywordLine(i.otherwise().span().start()));
                    }
                    arms(starts, i.span());
                }
                case Stmt.TagCase t -> {
                    List<Integer> starts = new ArrayList<>();
                    for (Stmt.TagArm arm : t.arms()) {
                        starts.add(lines.line(arm.span().start()));
                    }
                    if (t.others() != null) {
                        starts.add(keywordLine(t.others().span().start()));
                    }
                    arms(starts, t.span());
                }
                case Stmt.Except x -> {
                    List<Integer> starts = new ArrayList<>();
                    for (Stmt.Handler h : x.handlers()) {
                        starts.add(lines.line(h.span().start()));
                    }
                    if (x.others() != null) {
                        starts.add(lines.line(x.others().span().start()));
                    }
                    arms(starts, x.span());
                }
                case Equate e -> add(lines.line(e.span().start()), lastLine(e.span()), false);
                case Definition.Own o -> add(lines.line(o.span().start()), lastLine(o.span()), false);
                default -> {
                }
            }
        }

        /** A construct that ends with {@code end}: from its first line to the line before. */
        private void whole(Span span) {
            add(lines.line(span.start()), lastLine(span) - 1, false);
        }

        /** The arms of a construct, given by their first lines: each up to the next, the last up to the {@code end}. */
        private void arms(List<Integer> starts, Span span) {
            int end = lastLine(span);
            for (int i = 0; i < starts.size(); i++) {
                int next = i + 1 < starts.size() ? starts.get(i + 1) : end;
                add(starts.get(i), next - 1, false);
            }
        }

        private int lastLine(Span span) {
            return lines.line(Math.max(span.start(), span.end() - 1));
        }

        /**
         * The line of the keyword that opens an arm whose own range starts after it: {@code if},
         * {@code elseif} or {@code else} before a condition or body, {@code others:} before a body.
         */
        private int keywordLine(int offset) {
            int i = before(offset);
            if (i >= 0 && code.get(i).kind() == TokenKind.COLON) {
                i--;
            }
            if (i >= 0) {
                TokenKind k = code.get(i).kind();
                if (k == TokenKind.IF || k == TokenKind.ELSEIF || k == TokenKind.ELSE || k == TokenKind.OTHERS) {
                    return lines.line(code.get(i).start());
                }
            }
            return lines.line(offset);
        }

        /** The index of the last code token that ends at or before an offset, or -1. */
        private int before(int offset) {
            int lo = 0;
            int hi = code.size() - 1;
            int found = -1;
            while (lo <= hi) {
                int mid = (lo + hi) >>> 1;
                if (code.get(mid).end() <= offset) {
                    found = mid;
                    lo = mid + 1;
                } else {
                    hi = mid - 1;
                }
            }
            return found;
        }

        /** Blocks of two or more consecutive lines that hold only a comment. */
        void comments() {
            int first = -1;
            int last = -1;
            int previousEnd = -1;
            for (Token t : parse.tokens()) {
                if (t.kind() == TokenKind.COMMENT) {
                    int line = lines.line(t.start());
                    boolean alone = previousEnd < 0 || lines.line(previousEnd) < line;
                    if (alone && first >= 0 && line == last + 1) {
                        last = line;
                    } else if (alone) {
                        flush(first, last);
                        first = line;
                        last = line;
                    } else {
                        flush(first, last);
                        first = -1;
                    }
                }
                if (t.kind() != TokenKind.EOF) {
                    previousEnd = t.end();
                }
            }
            flush(first, last);
        }

        private void flush(int first, int last) {
            if (first >= 0 && last > first) {
                add(first, last, true);
            }
        }

        /** Adds a range if it hides at least one line; of two with the same first line the longer stays. */
        private void add(int start, int end, boolean comment) {
            if (end <= start) {
                return;
            }
            Fold old = byStart.get(start);
            if (old == null || old.end() < end) {
                byStart.put(start, new Fold(end, comment));
            }
        }
    }

    // ---------------------------------------------------------------- linked editing

    /** A CLU name, which ends linked editing when something else is typed. */
    static final String WORD = "[A-Za-z][A-Za-z0-9_]*";

    /**
     * The places that are edited together with the name of a routine or cluster at an offset:
     * the name in the heading, the name after {@code end}, and for an operation its entry in
     * the cluster's {@code is} list, those spelled exactly as in the heading. {@code null} if
     * the offset is on none of them or there are fewer than two.
     */
    static Map<String, Object> linked(ParseResult parse, LineMap lines, int offset) {
        for (Definition d : parse.unit().definitions()) {
            Map<String, Object> found = switch (d) {
                case Definition.Routine r -> linked(parse, lines, offset, r.name(), r.endName(), List.of());
                case Definition.Cluster k -> {
                    Map<String, Object> m = linked(parse, lines, offset, k.name(), k.endName(), List.of());
                    for (Definition.Routine r : k.routines()) {
                        if (m == null) {
                            m = linked(parse, lines, offset, r.name(), r.endName(), k.operations());
                        }
                    }
                    yield m;
                }
                default -> null;
            };
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    private static Map<String, Object> linked(ParseResult parse, LineMap lines, int offset, Name heading,
            Name end, List<Name> operations) {
        String spelled = parse.source().slice(heading.span());
        if (spelled.isEmpty()) {
            return null;
        }
        List<Name> names = new ArrayList<>();
        names.add(heading);
        if (end != null) {
            names.add(end);
        }
        names.addAll(operations);
        List<Object> ranges = new ArrayList<>();
        boolean atOne = false;
        for (Name n : names) {
            if (!parse.source().slice(n.span()).equals(spelled)) {
                continue;
            }
            ranges.add(lines.range(n.span().start(), n.span().end()));
            atOne |= n.span().start() <= offset && offset <= n.span().end();
        }
        return atOne && ranges.size() >= 2 ? Json.object("ranges", ranges, "wordPattern", WORD) : null;
    }

    // ---------------------------------------------------------------- selection

    /**
     * The selection range at an offset: from the innermost syntax node (or the comment the
     * offset is in) out to the whole document, each step larger than the one before.
     */
    static Map<String, Object> selection(ParseResult parse, LineMap lines, int offset) {
        List<Span> spans = new ArrayList<>();
        for (Token t : parse.tokens()) {
            if (t.kind() == TokenKind.COMMENT && t.start() <= offset && offset <= t.end()) {
                spans.add(t.span());
                break;
            }
        }
        List<Node> path = NodeFinder.path(parse.unit(), offset);
        for (int i = path.size() - 1; i >= 0; i--) {
            spans.add(path.get(i).span());
        }
        spans.add(new Span(0, parse.source().length()));
        List<Span> steps = new ArrayList<>();
        for (Span s : spans) {
            if (steps.isEmpty()) {
                steps.add(s);
                continue;
            }
            Span inner = steps.get(steps.size() - 1);
            if (s.start() <= inner.start() && inner.end() <= s.end() && s.length() > inner.length()) {
                steps.add(s);
            }
        }
        Map<String, Object> result = null;
        for (int i = steps.size() - 1; i >= 0; i--) {
            Span s = steps.get(i);
            result = Json.object("range", lines.range(s.start(), s.end()), "parent", result);
        }
        return result;
    }
}
