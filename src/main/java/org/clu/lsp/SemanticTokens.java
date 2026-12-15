package org.clu.lsp;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.clu.ast.Equate;
import org.clu.ast.Expr;
import org.clu.ast.Name;
import org.clu.ast.Node;
import org.clu.ast.Stmt;
import org.clu.ast.TypeSpec;
import org.clu.ast.Walker;
import org.clu.parse.ParseResult;
import org.clu.sema.Analysis;
import org.clu.sema.Den;
import org.clu.sema.Library;
import org.clu.sema.OpRef;
import org.clu.sema.Symbol;
import org.clu.source.SourceText;

/**
 * Semantic tokens: every name of a document, with a token type that says what it denotes.
 * Reserved words, literals and comments are left to the grammar of the client.
 *
 * <p>Names with a symbol take their type from the symbol. Names without one take it from where
 * they stand: selectors and record fields are properties, tags are enum members, exception
 * names are events. Names that do not resolve get no token.
 */
final class SemanticTokens {

    /** The token types, in the order of the legend. */
    enum TokenType {
        TYPE("type"), TYPE_PARAMETER("typeParameter"), PARAMETER("parameter"), VARIABLE("variable"),
        PROPERTY("property"), ENUM_MEMBER("enumMember"), EVENT("event"), FUNCTION("function"), METHOD("method");

        final String legend;

        TokenType(String legend) {
            this.legend = legend;
        }
    }

    /** The token modifiers: bit {@code i} is the {@code i}-th entry of the legend. */
    static final int DECLARATION = 1;
    static final int READONLY = 2;
    static final int STATIC = 4;
    static final int MODIFICATION = 8;
    static final int DEFAULT_LIBRARY = 16;

    private static final List<String> MODIFIERS = List.of("declaration", "readonly", "static", "modification",
            "defaultLibrary");

    /** A token: the range of a name in the source text, its type and its modifiers. */
    record Token(int start, int end, TokenType type, int modifiers) {
    }

    private SemanticTokens() {
    }

    /** The legend for the capability {@code semanticTokensProvider}. */
    static Map<String, Object> legend() {
        List<String> types = new ArrayList<>();
        for (TokenType t : TokenType.values()) {
            types.add(t.legend);
        }
        return Json.object("tokenTypes", types, "tokenModifiers", MODIFIERS);
    }

    /** The answer to {@code textDocument/semanticTokens/full} and {@code .../range}: tokens in {@code [from, to)}. */
    static Map<String, Object> encode(List<Token> tokens, LineMap lines, int from, int to) {
        List<Integer> data = new ArrayList<>();
        int line = 0;
        int character = 0;
        for (Token t : tokens) {
            if (t.end() <= from || t.start() >= to) {
                continue;
            }
            int l = lines.line(t.start());
            int c = lines.character(t.start());
            int length = lines.character(t.end()) - c;
            if (lines.line(t.end()) != l || length <= 0) {
                continue;
            }
            data.add(l - line);
            data.add(l == line ? c - character : c);
            data.add(length);
            data.add(t.type().ordinal());
            data.add(t.modifiers());
            line = l;
            character = c;
        }
        return Json.object("data", data);
    }

    /** The tokens of the names in the analyzed unit's own text, sorted and without overlaps. */
    static List<Token> tokens(Analysis a) {
        Set<Node> included = Collections.newSetFromMap(new IdentityHashMap<>());
        for (ParseResult include : a.includes()) {
            Walker.walk(include.unit(), included::add);
        }
        Set<Name> writes = Collections.newSetFromMap(new IdentityHashMap<>());
        List<Token> tokens = new ArrayList<>();
        Set<SourceText> libraryTexts = libraryTexts();
        walk(a.parse().unit(), null, null, (n, parent, grandparent) -> {
            if (n instanceof Stmt.Assign as) {
                writes.addAll(as.targets());
            } else if (n instanceof Stmt.For f) {
                writes.addAll(f.targets());
            }
            if (!(n instanceof Name name) || name.span().length() == 0 || included.contains(name)) {
                return;
            }
            Token t = token(a, name, parent, grandparent, writes.contains(name), libraryTexts);
            if (t != null) {
                tokens.add(t);
            }
        });
        tokens.sort(Comparator.comparingInt(Token::start));
        List<Token> result = new ArrayList<>(tokens.size());
        int end = -1;
        for (Token t : tokens) {
            if (t.start() >= end) {
                result.add(t);
                end = t.end();
            }
        }
        return result;
    }

    private interface Visitor {
        void visit(Node node, Node parent, Node grandparent);
    }

    private static void walk(Node node, Node parent, Node grandparent, Visitor v) {
        v.visit(node, parent, grandparent);
        for (Node child : Walker.children(node)) {
            walk(child, node, parent, v);
        }
    }

    private static Token token(Analysis a, Name name, Node parent, Node grandparent, boolean write,
            Set<SourceText> libraryTexts) {
        int start = name.span().start();
        int end = name.span().end();
        Symbol s = a.symbol(name);
        if (s != null) {
            int modifiers = (name == s.declaration() ? DECLARATION : 0) | (write ? MODIFICATION : 0);
            return switch (s) {
                case Symbol.Cluster k -> new Token(start, end, TokenType.TYPE, modifiers | library(k.isLibrary()));
                case Symbol.Routine r -> new Token(start, end, r.owner() != null ? TokenType.METHOD : TokenType.FUNCTION,
                        modifiers | library(isLibrary(r, libraryTexts)));
                case Symbol.Param p -> p.isType() ? new Token(start, end, TokenType.TYPE_PARAMETER, modifiers)
                        : new Token(start, end, TokenType.PARAMETER, modifiers | READONLY);
                case Symbol.Constant k -> k.name().equals("rep") ? new Token(start, end, TokenType.TYPE, modifiers)
                        : new Token(start, end, TokenType.VARIABLE, modifiers | READONLY);
                case Symbol.Variable v -> switch (v.storage()) {
                    case ARGUMENT -> new Token(start, end, TokenType.PARAMETER, modifiers);
                    case LOCAL -> new Token(start, end, TokenType.VARIABLE, modifiers);
                    case OWN -> new Token(start, end, TokenType.VARIABLE, modifiers | STATIC);
                };
            };
        }
        TokenType type = switch (parent) {
            case Expr.Get g when g.selector() == name -> TokenType.PROPERTY;
            case Expr.Field f -> TokenType.PROPERTY;
            case TypeSpec.FieldSpec f -> grandparent instanceof TypeSpec.Selector sel
                    && (sel.kind() == TypeSpec.SelectorKind.ONEOF || sel.kind() == TypeSpec.SelectorKind.VARIANT)
                    || grandparent instanceof TypeSpec.NamedSelector named
                    && (named.name().text().equals("oneof") || named.name().text().equals("variant"))
                    ? TokenType.ENUM_MEMBER : TokenType.PROPERTY;
            case Stmt.TagArm arm -> TokenType.ENUM_MEMBER;
            case Stmt.Signal x -> TokenType.EVENT;
            case Stmt.Exit x -> TokenType.EVENT;
            case Stmt.Handler h -> TokenType.EVENT;
            case Stmt.Resignal r -> TokenType.EVENT;
            case TypeSpec.ExceptionSpec x -> TokenType.EVENT;
            case Equate.OperName o -> TokenType.METHOD;
            case Expr.Op op when a.denotation(op) instanceof Den.Routine r -> {
                OpRef ref = r.ref();
                yield ref == null ? null : TokenType.METHOD;
            }
            case TypeSpec ts when a.type(ts) != null -> TokenType.TYPE;
            case null, default -> null;
        };
        if (type == null) {
            return null;
        }
        int modifiers = 0;
        if (parent instanceof Expr.Op op && a.denotation(op) instanceof Den.Routine r && r.ref() != null
                && isLibrary(r.ref().routine(), libraryTexts)) {
            modifiers = DEFAULT_LIBRARY;
        } else if (type == TokenType.TYPE) {
            modifiers = DEFAULT_LIBRARY;
        }
        return new Token(start, end, type, modifiers);
    }

    private static int library(boolean library) {
        return library ? DEFAULT_LIBRARY : 0;
    }

    private static boolean isLibrary(Symbol.Routine r, Set<SourceText> libraryTexts) {
        if (r == null) {
            return false;
        }
        if (r.owner() != null) {
            return r.owner().isLibrary();
        }
        return r.unit() != null && libraryTexts.contains(r.unit());
    }

    private static volatile Set<SourceText> libraryTexts;

    private static Set<SourceText> libraryTexts() {
        Set<SourceText> texts = libraryTexts;
        if (texts == null) {
            texts = Collections.newSetFromMap(new IdentityHashMap<>());
            for (Analysis a : Library.get().specifications()) {
                texts.add(a.parse().source());
            }
            for (Analysis a : Library.get().sources()) {
                texts.add(a.parse().source());
            }
            libraryTexts = texts;
        }
        return texts;
    }
}
