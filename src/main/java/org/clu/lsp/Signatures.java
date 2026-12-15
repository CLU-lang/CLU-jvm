package org.clu.lsp;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.clu.ast.Expr;
import org.clu.ast.Name;
import org.clu.ast.Stmt;
import org.clu.ast.Walker;
import org.clu.lex.Token;
import org.clu.lex.TokenKind;
import org.clu.sema.Analysis;
import org.clu.sema.Den;
import org.clu.sema.OpRef;
import org.clu.sema.Symbol;
import org.clu.sema.Type;

/**
 * Signature help: the heading of the routine whose argument list the cursor is in, and which
 * argument the cursor is at.
 *
 * <p>The open parenthesis and the argument are found in the tokens, by going back from the cursor
 * over balanced brackets. The call is then looked up in the syntax tree. If the call is not
 * finished yet and does not parse, it is looked up in the text with a marker and a closing
 * parenthesis inserted at the cursor.
 */
final class Signatures {

    /** Reserved words and other tokens that cannot be in an argument list outside of brackets. */
    private static final Set<TokenKind> STOP = EnumSet.of(TokenKind.BEGIN, TokenKind.BREAK, TokenKind.CLUSTER,
            TokenKind.CONTINUE, TokenKind.DO, TokenKind.ELSE, TokenKind.ELSEIF, TokenKind.END, TokenKind.EXCEPT,
            TokenKind.EXIT, TokenKind.FOR, TokenKind.IF, TokenKind.IN, TokenKind.IS, TokenKind.ITER, TokenKind.OTHERS,
            TokenKind.OWN, TokenKind.PROC, TokenKind.RESIGNAL, TokenKind.RETURN, TokenKind.SIGNAL, TokenKind.TAG,
            TokenKind.TAGCASE, TokenKind.THEN, TokenKind.WHEN, TokenKind.WHERE, TokenKind.WHILE, TokenKind.YIELD,
            TokenKind.ASSIGN, TokenKind.SEMICOLON, TokenKind.COLON, TokenKind.SHARP, TokenKind.EQ);

    private final Workspace workspace;
    private final Features features;

    Signatures(Workspace workspace, Features features) {
        this.workspace = workspace;
        this.features = features;
    }

    /** The open parenthesis of a call around the cursor and the index of the argument at the cursor. */
    record OpenCall(Token before, Token paren, int argument) {
    }

    /** The signature help at an offset, or {@code null}. */
    Object help(Features.Context c, int offset) {
        String text = c.analysis().parse().source().text();
        offset = Math.max(0, Math.min(offset, text.length()));
        if (Completion.inCommentOrLiteral(text, offset)) {
            return null;
        }
        OpenCall call = openCall(c.analysis().parse().tokens(), offset);
        if (call == null) {
            return null;
        }
        Expr.Invoke invoke = invoke(c.analysis(), call);
        Map<String, Object> signature = invoke == null ? null : signature(c, invoke);
        if (signature == null) {
            // An unfinished call: the argument list runs into the lines after it.
            String variant = text.substring(0, offset) + Completion.MARKER + ")" + text.substring(offset);
            Workspace.Result r = workspace.analyzeVariant(c.uri(), variant);
            if (r == null) {
                return null;
            }
            c = new Features.Context(c.uri(), r.main(), r.program().units(), null, r);
            invoke = invoke(c.analysis(), call);
            signature = invoke == null ? null : signature(c, invoke);
            if (signature == null) {
                return null;
            }
        }
        return Json.object("signatures", List.of(signature), "activeSignature", 0,
                "activeParameter", call.argument());
    }

    /**
     * Goes back from the cursor to the unmatched open parenthesis of a call, counting the commas
     * between them; {@code null} if the cursor is not in the argument list of a call.
     */
    static OpenCall openCall(List<Token> tokens, int offset) {
        int i = tokens.size() - 1;
        while (i >= 0 && tokens.get(i).span().end() > offset) {
            i--;
        }
        int depth = 0;
        int commas = 0;
        for (; i >= 0; i--) {
            Token t = tokens.get(i);
            switch (t.kind()) {
                case COMMENT, EOF -> {
                }
                case RPAREN, RBRACKET, RBRACE -> depth++;
                case LBRACKET, LBRACE -> {
                    if (depth == 0) {
                        return null;
                    }
                    depth--;
                }
                case LPAREN -> {
                    if (depth > 0) {
                        depth--;
                        continue;
                    }
                    Token before = i > 0 ? tokens.get(i - 1) : null;
                    if (before != null && (before.kind() == TokenKind.IDENT || before.kind() == TokenKind.RBRACKET
                            || before.kind() == TokenKind.RPAREN)) {
                        return new OpenCall(before, t, commas);
                    }
                    // Parentheses that group an expression, which has no commas: the call is further out.
                    commas = 0;
                }
                case COMMA -> {
                    if (depth == 0) {
                        commas++;
                    }
                }
                default -> {
                    if (depth == 0 && STOP.contains(t.kind())) {
                        return null;
                    }
                }
            }
        }
        return null;
    }

    /** The call whose target ends with the token before the open parenthesis. */
    private static Expr.Invoke invoke(Analysis a, OpenCall call) {
        Expr.Invoke[] found = { null };
        int end = call.before().span().end();
        Walker.walk(a.parse().unit(), n -> {
            if (n instanceof Expr.Invoke inv && inv.target().span().end() == end
                    && inv.span().end() > call.paren().span().start()) {
                found[0] = inv;
            }
        });
        return found[0];
    }

    /** The signature of what a call calls, or {@code null} if it is not a routine. */
    private Map<String, Object> signature(Features.Context c, Expr.Invoke invoke) {
        Analysis a = c.analysis();
        String name;
        Type.ApplyType type;
        Symbol.Routine routine = null;
        if (a.denotation(invoke.target()) instanceof Den.Routine r) {
            OpRef ref = r.ref();
            name = ref.toString();
            type = ref.type() instanceof Type.ApplyType at ? at : null;
            routine = ref.routine();
        } else if (Features.valueType(a, invoke.target()) instanceof Type.ApplyType at) {
            org.clu.source.Span target = invoke.target().span();
            name = a.parse().source().text().substring(target.start(), target.end()).replaceAll("\\s+", " ");
            type = at;
        } else {
            return null;
        }
        if (type == null) {
            return null;
        }
        List<String> names = new ArrayList<>();
        if (routine != null && routine.node() != null) {
            for (Stmt.Decl d : routine.node().arguments()) {
                for (Name n : d.names()) {
                    names.add(n.text());
                }
            }
        }
        if (names.size() != type.args().size()) {
            names.clear();
        }
        StringBuilder label = new StringBuilder(name).append('(');
        List<Object> parameters = new ArrayList<>();
        for (int i = 0; i < type.args().size(); i++) {
            if (i > 0) {
                label.append(", ");
            }
            int start = label.length();
            if (!names.isEmpty()) {
                label.append(names.get(i)).append(": ");
            }
            label.append(type.args().get(i));
            parameters.add(Json.object("label", List.of(start, label.length())));
        }
        label.append(')');
        if (!type.results().isEmpty()) {
            label.append(type.isIter() ? " yields (" : " returns (").append(join(type.results())).append(')');
        }
        if (!type.signals().isEmpty()) {
            List<String> signals = new ArrayList<>();
            for (Type.Signal s : type.signals()) {
                signals.add(s.types().isEmpty() ? s.name() : s.name() + "(" + join(s.types()) + ")");
            }
            label.append(" signals (").append(String.join(", ", signals)).append(')');
        }
        Map<String, Object> signature = new LinkedHashMap<>();
        signature.put("label", label.toString());
        if (routine != null) {
            String doc = features.documentation(c, routine);
            if (!doc.isEmpty()) {
                signature.put("documentation", Json.object("kind", "markdown", "value", doc));
            }
        }
        signature.put("parameters", parameters);
        return signature;
    }

    private static String join(List<Type> types) {
        List<String> parts = new ArrayList<>();
        for (Type t : types) {
            parts.add(t.toString());
        }
        return String.join(", ", parts);
    }
}
