package org.clu.format;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.clu.LanguageOptions;
import org.clu.ast.Definition;
import org.clu.ast.Equate;
import org.clu.ast.Stmt;
import org.clu.diag.Diagnostic;
import org.clu.lex.Token;
import org.clu.lex.TokenKind;
import org.clu.parse.ParseResult;
import org.clu.parse.Parser;
import org.clu.source.SourceText;
import org.clu.source.Span;

/**
 * Formats a CLU source text in the project layout by changing only the white space at the start
 * and the end of lines.
 *
 * <p>Line breaks and the spacing inside a line stay as they are. The indent of each line follows
 * from the syntax tree: the statements of a body are one level deeper than the line that opens the
 * construct, and the {@code end} of a construct is aligned with that line. A line that continues a
 * statement or a heading keeps its distance to the line where the statement starts, and is one
 * level deeper if it was not indented at least as far as that line. Comment lines take the indent
 * of the next line of code, unless they start in the first column.
 *
 * <p>White space between tokens has no meaning in CLU, and no token spans a line, so the program
 * cannot change. A text with a lexical or syntax error is not formatted: the tree may not reflect
 * what the author meant.
 */
public final class Formatter {

    /** The reason given when a text is not formatted. */
    public static final String SYNTAX_ERRORS = "not formatted: the text has syntax errors";

    /**
     * A replacement in the original text.
     *
     * @param start offset of the first character replaced
     * @param end   offset after the last character replaced
     * @param text  the new text
     */
    public record Edit(int start, int end, String text) {
    }

    /**
     * The outcome of formatting.
     *
     * @param text        the formatted text, or {@code null} if the text was not formatted
     * @param edits       the replacements in the original text, in order; empty if nothing changes
     * @param refusal     why the text was not formatted, or {@code null}
     * @param diagnostics the lexical and syntax problems of the original text
     */
    public record Result(String text, List<Edit> edits, String refusal, List<Diagnostic> diagnostics) {

        public boolean refused() {
            return refusal != null;
        }

        public boolean changed() {
            return !edits.isEmpty();
        }
    }

    /** How the indent of a line that starts with a given token is computed. */
    private sealed interface Rule {
    }

    /** At a fixed column. */
    private record Fixed(int column) implements Rule {
    }

    /** {@code levels} indent widths deeper than the line of the token at {@code anchor}. */
    private record Relative(int anchor, int levels) implements Rule {
    }

    /** {@code columns} columns deeper than the line of the token at {@code anchor}. */
    private record Shifted(int anchor, int columns) implements Rule {
    }

    /** {@code levels} indent widths right of the token at {@code anchor}, after that line is formatted. */
    private record Column(int anchor, int levels) implements Rule {
    }

    private final String text;
    private final int width;
    private final List<Token> tokens;
    /** Tokens that are not comments, in source order. */
    private final Token[] code;
    private final int[] codeStarts;
    private final Map<Integer, Rule> rules = new HashMap<>();
    /** Statements, headings and arms; a continuation line is indented relative to the innermost one. */
    private final List<Span> regions = new ArrayList<>();

    // Lines of the original text.
    private int[] lineStart;
    /** Offset after the last character of the line's content, before the line end. */
    private int[] contentEnd;
    /** Offset after the line end. */
    private int[] lineEnd;
    /** Offset of the first character that is not a space or tab, or {@code contentEnd} if none. */
    private int[] firstChar;
    private int lines;
    /** The new indent of each line, or -1 for a line that is left alone. */
    private int[] indent;

    private Formatter(String text, int width, List<Token> tokens) {
        this.text = text;
        this.width = width;
        this.tokens = tokens;
        this.code = tokens.stream().filter(t -> t.kind() != TokenKind.COMMENT && t.kind() != TokenKind.EOF)
                .toArray(Token[]::new);
        this.codeStarts = Arrays.stream(code).mapToInt(Token::start).toArray();
        splitLines();
    }

    /** Formats a text with the given indent width. */
    public static Result format(String text, int indentWidth) {
        return format("<text>", text, indentWidth);
    }

    /** Formats a text with the given indent width; {@code name} appears in the diagnostics. */
    public static Result format(String name, String text, int indentWidth) {
        if (indentWidth < 1) {
            throw new IllegalArgumentException("indent width " + indentWidth);
        }
        // The widest integers, so that a literal of a 64-bit program is not an error.
        ParseResult parsed = Parser.parse(new SourceText(name, text), new LanguageOptions(64));
        if (parsed.hasErrors()) {
            return new Result(null, List.of(), SYNTAX_ERRORS, parsed.diagnostics());
        }
        Formatter f = new Formatter(text, indentWidth, parsed.tokens());
        for (Definition d : parsed.unit().definitions()) {
            f.topLevel(d);
        }
        List<Edit> edits = f.edits();
        return new Result(apply(text, edits), List.copyOf(edits), null, parsed.diagnostics());
    }

    /** Applies edits, given in order and not overlapping, to a text. */
    public static String apply(String text, List<Edit> edits) {
        StringBuilder sb = new StringBuilder(text.length());
        int at = 0;
        for (Edit e : edits) {
            sb.append(text, at, e.start()).append(e.text());
            at = e.end();
        }
        return sb.append(text, at, text.length()).toString();
    }

    // ---------------------------------------------------------------- rules from the tree

    private void rule(int offset, Rule r) {
        rules.put(offset, r);
    }

    private void topLevel(Definition d) {
        rule(d.span().start(), new Fixed(0));
        definition(d);
    }

    private void definition(Definition d) {
        regions.add(d.span());
        switch (d) {
            case Definition.Routine r -> {
                int opener = r.span().start();
                for (Equate e : r.equates()) {
                    inner(e.span(), opener);
                }
                for (Definition.Own o : r.owns()) {
                    inner(o.span(), opener);
                }
                for (Stmt s : r.body()) {
                    statementIn(s, opener);
                }
                closer(r.span(), opener);
            }
            case Definition.Cluster c -> {
                int opener = c.span().start();
                for (Equate e : c.equates()) {
                    inner(e.span(), opener);
                }
                for (Definition.Own o : c.owns()) {
                    inner(o.span(), opener);
                }
                for (Definition.Routine r : c.routines()) {
                    rule(r.span().start(), new Relative(opener, 1));
                    definition(r);
                }
                closer(c.span(), opener);
            }
            case Equate e -> {
            }
            case Definition.Directive x -> {
            }
        }
    }

    /** An equate or own declaration one level deeper than the opener. */
    private void inner(Span span, int opener) {
        rule(span.start(), new Relative(opener, 1));
        regions.add(span);
    }

    /** The {@code end} that closes the construct with this span, aligned with the opener's line. */
    private void closer(Span span, int opener) {
        Token end = backward(TokenKind.END, span.end(), span.start());
        if (end != null) {
            rule(end.start(), new Relative(opener, 0));
        }
    }

    /**
     * The elements of a body are one level deeper than the opener's line. If the first element
     * follows the opener on its line, as in {@code when e: stmt}, the others are aligned with it.
     */
    private void body(Stmt.Body body, int opener) {
        body(body, new Relative(opener, 1));
    }

    private void body(Stmt.Body body, Rule deeper) {
        int first = !body.equates().isEmpty() ? body.equates().get(0).span().start()
                : !body.statements().isEmpty() ? body.statements().get(0).span().start() : -1;
        Rule r = first >= 0 && !startsLine(first) ? new Column(first, 0) : deeper;
        for (Equate e : body.equates()) {
            rule(e.span().start(), r);
            regions.add(e.span());
        }
        for (Stmt s : body.statements()) {
            rule(s.span().start(), r);
            statement(s);
        }
    }

    private void statementIn(Stmt s, int opener) {
        rule(s.span().start(), new Relative(opener, 1));
        statement(s);
    }

    private void statement(Stmt s) {
        regions.add(s.span());
        int start = s.span().start();
        switch (s) {
            case Stmt.If i -> {
                // With 'then' at the start of a line, 'elseif' and 'else' are aligned with it.
                Token then = forward(TokenKind.THEN, i.arms().get(0).test().span().end());
                Rule clause = startsLine(then.start()) ? new Column(then.start(), 0) : new Relative(start, 0);
                int armOpener = start;
                for (int k = 0; k < i.arms().size(); k++) {
                    Stmt.IfArm arm = i.arms().get(k);
                    regions.add(arm.span());
                    if (k > 0) {
                        Token elseif = previous(arm.span().start());
                        armOpener = elseif.start();
                        rule(armOpener, clause);
                    }
                    body(arm.body(), armOpener);
                }
                if (i.otherwise() != null) {
                    Token elseToken = backward(TokenKind.ELSE, i.otherwise().span().start() + 1, start);
                    rule(elseToken.start(), clause);
                    body(i.otherwise(), elseToken.start());
                }
                closer(s.span(), start);
            }
            case Stmt.While w -> {
                body(w.body(), start);
                closer(s.span(), start);
            }
            case Stmt.For f -> {
                body(f.body(), start);
                closer(s.span(), start);
            }
            case Stmt.Begin b -> {
                body(b.body(), start);
                closer(s.span(), start);
            }
            case Stmt.TagCase t -> {
                for (Stmt.TagArm arm : t.arms()) {
                    regions.add(arm.span());
                    rule(arm.span().start(), new Relative(start, 1));
                    body(arm.body(), arm.span().start());
                }
                if (t.others() != null) {
                    Token others = backward(TokenKind.OTHERS, t.others().span().start() + 1, start);
                    rule(others.start(), new Relative(start, 1));
                    body(t.others(), others.start());
                }
                closer(s.span(), start);
            }
            case Stmt.Except x -> {
                statement(x.statement());
                Token except = forward(TokenKind.EXCEPT, x.statement().span().end());
                rule(except.start(), clause(except.start(), start));
                int exceptLine = lineOf(except.start());
                Integer firstWhen = null;
                List<Span> arms = new ArrayList<>();
                for (Stmt.Handler h : x.handlers()) {
                    arms.add(h.span());
                }
                if (x.others() != null) {
                    arms.add(x.others().span());
                }
                if (!arms.isEmpty() && lineOf(arms.get(0).start()) == exceptLine) {
                    firstWhen = arms.get(0).start();
                }
                boolean aligned = false;
                for (Span arm : arms) {
                    regions.add(arm);
                    rule(arm.start(), firstWhen != null ? new Column(firstWhen, 0) : new Relative(except.start(), 1));
                    aligned |= firstWhen != null && startsLine(arm.start());
                }
                for (Stmt.Handler h : x.handlers()) {
                    body(h.body(), handlerBody(h.span().start(), h.body(), aligned));
                }
                if (x.others() != null) {
                    body(x.others().body(), handlerBody(x.others().span().start(), x.others().body(), aligned));
                }
                // The 'end' is aligned with the 'except' line, or with the first 'when' if the
                // author put it there, as the Reference Manual does.
                Token end = backward(TokenKind.END, s.span().end(), s.span().start());
                if (firstWhen != null && startsLine(end.start()) && oldColumn(end.start()) == oldColumn(firstWhen)) {
                    rule(end.start(), new Column(firstWhen, 0));
                } else {
                    closer(s.span(), except.start());
                }
            }
            case Stmt.Resignal r -> {
                statement(r.statement());
                Token resignal = forward(TokenKind.RESIGNAL, r.statement().span().end());
                rule(resignal.start(), clause(resignal.start(), start));
            }
            default -> {
            }
        }
    }

    /**
     * The rule for an {@code except} or {@code resignal} at the start of a line: at the indent of
     * the protected statement, or, if the author indented it deeper than the statement, as the
     * Reference Manual does, at the same distance from it.
     */
    private Rule clause(int keyword, int statement) {
        int distance = startsLine(keyword) ? oldIndent(lineOf(keyword)) - oldIndent(lineOf(statement)) : 0;
        return distance > 0 ? new Shifted(statement, distance) : new Relative(statement, 0);
    }

    /**
     * The rule for the body of an except arm. Its elements are one level right of the arm's
     * {@code when} or {@code others} if the arms are aligned under a first {@code when} on the
     * {@code except} line, or if the author indented the body right of the {@code when}; else
     * they are one level deeper than the line of the {@code when}.
     */
    private Rule handlerBody(int arm, Stmt.Body body, boolean aligned) {
        int first = !body.equates().isEmpty() ? body.equates().get(0).span().start()
                : !body.statements().isEmpty() ? body.statements().get(0).span().start() : -1;
        boolean right = first >= 0 && startsLine(first) && oldColumn(first) > oldColumn(arm);
        return aligned || right ? new Column(arm, 1) : new Relative(arm, 1);
    }

    // ---------------------------------------------------------------- token search

    /** The index of the first code token that starts at or after {@code offset}. */
    private int indexAtOrAfter(int offset) {
        int i = Arrays.binarySearch(codeStarts, offset);
        return i >= 0 ? i : -i - 1;
    }

    /** The last code token that ends at or before {@code offset}. */
    private Token previous(int offset) {
        int i = indexAtOrAfter(offset) - 1;
        while (i >= 0 && code[i].end() > offset) {
            i--;
        }
        return code[i];
    }

    /** The last code token of a kind that starts before {@code before} and not before {@code limit}. */
    private Token backward(TokenKind kind, int before, int limit) {
        for (int i = indexAtOrAfter(before) - 1; i >= 0 && code[i].start() >= limit; i--) {
            if (code[i].kind() == kind) {
                return code[i];
            }
        }
        return null;
    }

    /** The first code token of a kind that starts at or after {@code from}. */
    private Token forward(TokenKind kind, int from) {
        for (int i = indexAtOrAfter(from); i < code.length; i++) {
            if (code[i].kind() == kind) {
                return code[i];
            }
        }
        throw new IllegalStateException("no " + kind.describe() + " after " + from);
    }

    // ---------------------------------------------------------------- lines

    private void splitLines() {
        List<int[]> list = new ArrayList<>();
        int n = text.length();
        int start = 0;
        while (true) {
            int i = start;
            while (i < n && text.charAt(i) != '\n' && text.charAt(i) != '\r') {
                i++;
            }
            int end = i;
            if (i < n) {
                end = text.charAt(i) == '\r' && i + 1 < n && text.charAt(i + 1) == '\n' ? i + 2 : i + 1;
            }
            list.add(new int[] {start, i, end});
            if (end >= n) {
                // A text that ends with a line end has no empty last line.
                break;
            }
            start = end;
        }
        lines = list.size();
        lineStart = new int[lines];
        contentEnd = new int[lines];
        lineEnd = new int[lines];
        firstChar = new int[lines];
        for (int k = 0; k < lines; k++) {
            int[] l = list.get(k);
            lineStart[k] = l[0];
            contentEnd[k] = l[1];
            lineEnd[k] = l[2];
            int c = l[0];
            while (c < l[1] && (text.charAt(c) == ' ' || text.charAt(c) == '\t')) {
                c++;
            }
            firstChar[k] = c;
        }
    }

    private int lineOf(int offset) {
        int i = Arrays.binarySearch(lineStart, offset);
        return i >= 0 ? i : -i - 2;
    }

    private boolean startsLine(int offset) {
        return firstChar[lineOf(offset)] == offset;
    }

    private boolean blank(int line) {
        return firstChar[line] == contentEnd[line];
    }

    /** Whether the leading white space holds a form feed or vertical tab, so the line is left alone. */
    private boolean untouchable(int line) {
        int c = firstChar[line];
        return c < contentEnd[line] && (text.charAt(c) == '\f' || text.charAt(c) == '\u000B');
    }

    /** The column of an offset in the original text. */
    private int oldColumn(int offset) {
        int line = lineOf(offset);
        return oldIndent(line) + offset - firstChar[line];
    }

    private int oldIndent(int line) {
        int col = 0;
        for (int c = lineStart[line]; c < firstChar[line]; c++) {
            col = text.charAt(c) == '\t' ? (col / width + 1) * width : col + 1;
        }
        return col;
    }

    // ---------------------------------------------------------------- indents

    private void computeIndents() {
        Map<Integer, Token> byStart = new HashMap<>();
        for (Token t : tokens) {
            byStart.put(t.start(), t);
        }
        indent = new int[lines];
        Arrays.fill(indent, -1);
        // Lines of code first: every anchor lies on an earlier line of code.
        for (int line = 0; line < lines; line++) {
            if (blank(line) || untouchable(line)) {
                continue;
            }
            Token first = byStart.get(firstChar[line]);
            if (first == null || first.kind() == TokenKind.COMMENT) {
                continue;
            }
            indent[line] = codeIndent(line, first);
        }
        // Then comment lines: the indent of the next line of code, unless they start in the first
        // column, as commented-out code and markers often do.
        int next = 0;
        boolean nextIsEnd = false;
        for (int line = lines - 1; line >= 0; line--) {
            if (blank(line) || untouchable(line)) {
                continue;
            }
            Token first = byStart.get(firstChar[line]);
            if (first != null && first.kind() != TokenKind.COMMENT) {
                next = indent[line];
                nextIsEnd = first.kind() == TokenKind.END;
            } else if (firstChar[line] == lineStart[line]) {
                indent[line] = 0; // a comment in the first column stays there
            } else {
                indent[line] = nextIsEnd ? next + width : next;
            }
        }
    }

    private int codeIndent(int line, Token first) {
        Rule r = rules.get(first.start());
        if (r != null) {
            return switch (r) {
                case Fixed f -> f.column();
                case Relative rel -> indent[lineOf(rel.anchor())] + rel.levels() * width;
                case Shifted sh -> indent[lineOf(sh.anchor())] + sh.columns();
                case Column col -> newColumn(col.anchor()) + col.levels() * width;
            };
        }
        // A continuation line: keep its distance to the line where its statement starts.
        Span region = null;
        for (Span s : regions) {
            if (s.start() < first.start() && first.start() < s.end() && lineOf(s.start()) < line
                    && (region == null || s.length() < region.length())) {
                region = s;
            }
        }
        if (region == null) {
            return oldIndent(line);
        }
        int startLine = lineOf(region.start());
        int base = indent[startLine];
        int oldBase = oldIndent(startLine);
        int old = oldIndent(line);
        return old >= oldBase ? base + old - oldBase : base + width;
    }

    /** The column of the token at {@code offset} once its line has its new indent. */
    private int newColumn(int offset) {
        int line = lineOf(offset);
        int col = indent[line] >= 0 ? indent[line] : oldIndent(line);
        for (int c = firstChar[line]; c < offset; c++) {
            col++;
        }
        return col;
    }

    // ---------------------------------------------------------------- edits

    private List<Edit> edits() {
        computeIndents();
        List<Edit> edits = new ArrayList<>();
        int last = lines - 1;
        while (last >= 0 && blank(last)) {
            last--;
        }
        for (int line = 0; line <= last; line++) {
            int end = contentEnd[line];
            while (end > firstChar[line] && (text.charAt(end - 1) == ' ' || text.charAt(end - 1) == '\t')) {
                end--;
            }
            String content = text.substring(firstChar[line], end);
            String wanted;
            if (blank(line)) {
                wanted = "";
            } else if (untouchable(line)) {
                wanted = text.substring(lineStart[line], end);
            } else {
                wanted = " ".repeat(indent[line]) + content;
            }
            if (!wanted.equals(text.substring(lineStart[line], contentEnd[line]))) {
                edits.add(new Edit(lineStart[line], contentEnd[line], wanted));
            }
        }
        // The text ends with exactly one line end after the last line that is not blank.
        if (last >= 0) {
            String ending = text.substring(contentEnd[last], lineEnd[last]);
            if (ending.isEmpty()) {
                ending = firstLineEnd();
            }
            if (!text.substring(contentEnd[last]).equals(ending)) {
                edits.add(new Edit(contentEnd[last], text.length(), ending));
            }
        } else if (!text.isEmpty()) {
            edits.add(new Edit(0, text.length(), ""));
        }
        return edits;
    }

    private String firstLineEnd() {
        for (int line = 0; line < lines; line++) {
            if (lineEnd[line] > contentEnd[line]) {
                return text.substring(contentEnd[line], lineEnd[line]);
            }
        }
        return "\n";
    }
}
