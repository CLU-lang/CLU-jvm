package org.clu.parse;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

import org.clu.LanguageOptions;
import org.clu.ast.BinaryOp;
import org.clu.ast.CompilationUnit;
import org.clu.ast.Definition;
import org.clu.ast.Equate;
import org.clu.ast.Expr;
import org.clu.ast.Name;
import org.clu.ast.Stmt;
import org.clu.ast.TypeSpec;
import org.clu.diag.Diagnostics;
import org.clu.lex.Lexer;
import org.clu.lex.Token;
import org.clu.lex.TokenKind;
import org.clu.source.SourceText;
import org.clu.source.Span;

/**
 * A recursive-descent parser for CLU.
 *
 * <p>The parser never fails. It reports problems as diagnostics, puts {@code Bad} nodes where it
 * could not make sense of the text and resumes at the next statement or definition, so that a
 * tree exists for every text.
 *
 * <p>The grammar is the one the PCLU compiler accepts. Points that differ from what one might
 * expect:
 * <ul>
 * <li>All infix operators associate to the left, except {@code **}. Unary {@code ~} and
 * {@code -} bind tighter than any infix operator.</li>
 * <li>A parenthesized expression cannot be followed by {@code .name}, {@code [index]} or an
 * argument list.</li>
 * <li>Equates stand at the start of a body, before its first statement; own variables stand
 * between the equates and the statements of a routine or cluster.</li>
 * <li>{@code name[...]} is a {@link Expr.BracketRef} unless a {@code $} follows; whether it is
 * an element fetch or an instantiation is not a question of syntax.</li>
 * </ul>
 */
public final class Parser {

    private final Token[] tokens;
    private final Diagnostics diagnostics;
    private final SourceText source;
    /** Start offsets of the tokens that the lexer reported as wrong, in order. */
    private final int[] lexicalErrors;
    private int pos;
    private int lastErrorPos = -1;
    /** Names of the routine and the cluster being parsed, for recovery at a missing {@code end}. */
    private String routineName = "";
    private String clusterName = "";

    private Parser(SourceText source, List<Token> all, Diagnostics diagnostics) {
        this.tokens = all.stream()
                .filter(t -> t.kind() != TokenKind.COMMENT && t.kind() != TokenKind.ERROR)
                .toArray(Token[]::new);
        this.lexicalErrors = all.stream().filter(t -> t.kind() == TokenKind.ERROR).mapToInt(Token::start).toArray();
        this.diagnostics = diagnostics;
        this.source = source;
    }

    /** Parses a source text in the reference language. */
    public static ParseResult parse(SourceText source) {
        return parse(source, LanguageOptions.DEFAULT);
    }

    /** Parses a source text. */
    public static ParseResult parse(SourceText source, LanguageOptions options) {
        Diagnostics diagnostics = new Diagnostics();
        List<Token> tokens = Lexer.lex(source, options, diagnostics);
        Parser parser = new Parser(source, tokens, diagnostics);
        CompilationUnit unit = parser.unit(source.length());
        return new ParseResult(source, tokens, unit, List.copyOf(diagnostics.all()));
    }

    /**
     * An expression parsed on its own.
     *
     * @param parse      the tokens and problems of the text; its unit has no definitions
     * @param expression the expression, a {@link Expr.Bad} if the text does not start with one
     */
    public record Expression(ParseResult parse, Expr expression) {
    }

    /** Parses a text that should be a single expression, such as one that a debugger evaluates. */
    public static Expression parseExpression(SourceText source, LanguageOptions options) {
        Diagnostics diagnostics = new Diagnostics();
        List<Token> tokens = Lexer.lex(source, options, diagnostics);
        Parser parser = new Parser(source, tokens, diagnostics);
        Expr e = parser.expression("here");
        if (!parser.at(TokenKind.EOF)) {
            parser.error("unexpected " + parser.kind().describe() + " after the expression");
        }
        CompilationUnit unit = new CompilationUnit(List.of(), new Span(0, source.length()));
        return new Expression(new ParseResult(source, tokens, unit, List.copyOf(diagnostics.all())), e);
    }

    // ---------------------------------------------------------------- token access

    private Token peek() {
        return tokens[pos];
    }

    /** The n-th token from here; {@code peek(1)} is the current token. */
    private Token peek(int n) {
        return tokens[Math.min(pos + n - 1, tokens.length - 1)];
    }

    private TokenKind kind() {
        return tokens[pos].kind();
    }

    private TokenKind kind(int n) {
        return peek(n).kind();
    }

    private boolean at(TokenKind kind) {
        return tokens[pos].kind() == kind;
    }

    private Token next() {
        Token t = tokens[pos];
        if (pos < tokens.length - 1) {
            pos++;
        }
        return t;
    }

    private boolean accept(TokenKind kind) {
        if (at(kind)) {
            next();
            return true;
        }
        return false;
    }

    /** Consumes the token if it is there; otherwise reports that it is missing. */
    private boolean expect(TokenKind kind, String context) {
        if (accept(kind)) {
            return true;
        }
        error("expected " + kind.describe() + " " + context + ", found " + peek().kind().describe());
        return false;
    }

    private int start() {
        return peek().start();
    }

    /** End of the last consumed token. */
    private int prevEnd() {
        return pos == 0 ? 0 : tokens[pos - 1].end();
    }

    /** The span from {@code start} to the end of the last consumed token. */
    private Span from(int start) {
        return new Span(start, Math.max(start, prevEnd()));
    }

    /** Reports a problem at the current token; at most one per token. */
    private void error(String message) {
        if (lastErrorPos != pos) {
            lastErrorPos = pos;
            int from = prevEnd();
            int to = peek().start();
            for (int e : lexicalErrors) {
                if (e >= from && e < to) {
                    return; // the lexer has reported what is wrong here
                }
            }
            Span at = peek().span();
            // Something is missing at the end of a line: report it there, not at the next token.
            if (message.startsWith("expected ") && pos > 0
                    && source.position(to).line() > source.position(from).line()) {
                at = Span.at(from);
            }
            diagnostics.error(at, message);
        }
    }

    private void errorAt(Span span, String message) {
        diagnostics.error(span, message);
    }

    private Name name(Token token) {
        return new Name(token.name(), token.span());
    }

    /** A name made from a reserved word, such as {@code array} or {@code rep}. */
    private Name keywordName(Token token) {
        return new Name(token.kind().spelling(), token.span());
    }

    /** {@code name} or {@code null}. */
    private Name optionalName() {
        return at(TokenKind.IDENT) ? name(next()) : null;
    }

    private void skipSemicolons() {
        int count = 0;
        while (at(TokenKind.SEMICOLON)) {
            if (++count == 2) {
                error("more than one ';' in a row");
            }
            next();
        }
    }

    // ---------------------------------------------------------------- lists

    /**
     * {@code item {, item}}. An item parser returns {@code null} if the current token cannot
     * start an item.
     */
    private <T> List<T> commaList(Supplier<T> item, String what) {
        List<T> list = new ArrayList<>();
        while (true) {
            T element = item.get();
            if (element == null) {
                if (kind().isReservedWord() && !what.equals("expression")) {
                    error(kind().describe() + " is a reserved word and cannot be "
                            + (what.matches("[aeio].*") ? "an " : "a ") + what);
                } else {
                    error(list.isEmpty() ? "expected " + what + ", found " + kind().describe()
                            : "extra comma at end of " + what + " list");
                }
                return list;
            }
            list.add(element);
            if (!accept(TokenKind.COMMA)) {
                return list;
            }
        }
    }

    /** {@code [item, ...]} or nothing. */
    private <T> List<T> optionalBracketList(Supplier<T> item, String what) {
        if (!accept(TokenKind.LBRACKET)) {
            return List.of();
        }
        List<T> list = commaList(item, what);
        expect(TokenKind.RBRACKET, "after " + what + " list");
        return list;
    }

    /**
     * {@code (item, ...)}.
     *
     * @param optional whether the whole list may be missing
     * @param emptyOk  whether {@code ()} is allowed
     */
    private <T> List<T> parenList(Supplier<T> item, boolean optional, boolean emptyOk, String what) {
        if (!at(TokenKind.LPAREN)) {
            if (!optional) {
                error("expected (" + what + " list), found " + kind().describe());
            }
            return List.of();
        }
        next();
        if (at(TokenKind.RPAREN)) {
            if (!emptyOk) {
                error("expected " + what);
            }
            next();
            return List.of();
        }
        List<T> list = commaList(item, what);
        expect(TokenKind.RPAREN, "after " + what + " list");
        return list;
    }

    // ---------------------------------------------------------------- definitions

    private static boolean isModuleKeyword(TokenKind kind) {
        return kind == TokenKind.PROC || kind == TokenKind.ITER || kind == TokenKind.CLUSTER;
    }

    /** Whether a definition {@code name = proc|iter|cluster} starts here. */
    private boolean atModule() {
        return at(TokenKind.IDENT) && kind(2) == TokenKind.EQ && isModuleKeyword(kind(3));
    }

    private boolean atEquate() {
        return (at(TokenKind.IDENT) || at(TokenKind.REP)) && kind(2) == TokenKind.EQ && !isModuleKeyword(kind(3));
    }

    private CompilationUnit unit(int length) {
        List<Definition> definitions = new ArrayList<>();
        while (!at(TokenKind.EOF)) {
            skipSemicolons();
            if (at(TokenKind.EOF)) {
                break;
            }
            if (at(TokenKind.SHARP)) {
                definitions.add(directive());
            } else if (atModule()) {
                routineName = "";
                clusterName = "";
                if (kind(3) == TokenKind.CLUSTER) {
                    definitions.add(cluster());
                } else {
                    definitions.add(routine());
                }
            } else if (atEquate()) {
                definitions.add(equate());
            } else {
                error("expected a procedure, iterator, cluster or equate, found " + kind().describe());
                next();
                while (!at(TokenKind.EOF) && !at(TokenKind.SHARP) && !atModule() && !atEquate()) {
                    next();
                }
            }
        }
        return new CompilationUnit(List.copyOf(definitions), new Span(0, length));
    }

    /** {@code # include "file"}, {@code # extend}, {@code # normal}, {@code # signal}. */
    private Definition directive() {
        int start = start();
        next();
        Name directiveName;
        String argument = null;
        if (at(TokenKind.IDENT)) {
            directiveName = name(next());
            switch (directiveName.text()) {
                case "include" -> {
                    if (at(TokenKind.STRING_LIT)) {
                        argument = (String) next().value();
                    } else {
                        error("expected a file name string after # include");
                    }
                }
                case "extend", "normal" -> {
                }
                default -> errorAt(directiveName.span(), "unrecognized directive '" + directiveName.text() + "'");
            }
        } else if (at(TokenKind.SIGNAL)) {
            directiveName = keywordName(next());
        } else {
            error("expected a directive after #");
            directiveName = new Name("", Span.at(prevEnd()));
        }
        return new Definition.Directive(directiveName, argument, from(start));
    }

    /** {@code name = proc|iter [parameters] (arguments) returns|yields signals where body end name} */
    private Definition.Routine routine() {
        int start = start();
        Name routine = name(next());
        next(); // =
        boolean isIter = next().kind() == TokenKind.ITER;
        List<Stmt.Decl> parameters = optionalBracketList(this::decl, "parameter");
        List<Stmt.Decl> arguments = parenList(this::decl, false, true, "argument");
        List<TypeSpec> results = results(!isIter);
        List<TypeSpec.ExceptionSpec> signals = signals();
        List<Equate.Restriction> where = where();
        Span header = from(start);
        String outerRoutine = routineName;
        routineName = routine.text();
        skipSemicolons();
        List<Equate> equates = equates();
        List<Definition.Own> owns = owns();
        List<Stmt> body = statements();
        Name endName = definitionEnd(routine);
        routineName = outerRoutine;
        return new Definition.Routine(routine, isIter, parameters, arguments, results, signals, where, equates,
                owns, body, endName, header, from(start));
    }

    /** {@code name = cluster [parameters] is names where equates owns routines end name} */
    private Definition.Cluster cluster() {
        int start = start();
        Name cluster = name(next());
        next(); // =
        next(); // cluster
        List<Stmt.Decl> parameters = optionalBracketList(this::decl, "parameter");
        List<Name> operations = List.of();
        if (accept(TokenKind.IS)) {
            operations = commaList(this::optionalName, "operation name");
        } else {
            error("expected 'is' and the operation names of cluster " + cluster.text());
        }
        List<Equate.Restriction> where = where();
        Span header = from(start);
        clusterName = cluster.text();
        skipSemicolons();
        List<Equate> equates = equates();
        List<Definition.Own> owns = owns();
        List<Definition.Routine> routines = new ArrayList<>();
        while (true) {
            skipSemicolons();
            if (atModule()) {
                if (kind(3) == TokenKind.CLUSTER) {
                    break; // the cluster's end is missing
                }
                routines.add(routine());
            } else if (at(TokenKind.END) || at(TokenKind.EOF)) {
                break;
            } else if (atEquate()) {
                error("equates are legal only at the start of a cluster");
                equate();
            } else {
                error("expected an operation of cluster " + cluster.text() + ", found " + kind().describe());
                next();
                while (!at(TokenKind.EOF) && !at(TokenKind.END) && !atModule() && !atEquate()) {
                    next();
                }
            }
        }
        if (routines.isEmpty()) {
            error("cluster " + cluster.text() + " has no operations");
        }
        Name endName = definitionEnd(cluster);
        clusterName = "";
        return new Definition.Cluster(cluster, parameters, operations, where, equates, owns,
                List.copyOf(routines), endName, header, from(start));
    }

    /** {@code end name}; returns the name, or {@code null} if it is missing. */
    private Name definitionEnd(Name definition) {
        String what = "'end " + definition.text() + "'";
        if (!at(TokenKind.END)) {
            error("expected " + what + ", found " + kind().describe());
            return null;
        }
        Name endName = null;
        if (kind(2) == TokenKind.IDENT) {
            String found = peek(2).name();
            if (found.equals(definition.text())) {
                next();
                endName = name(next());
            } else if (found.equals(clusterName)) {
                // "end cluster_name": this routine's own end is missing.
                error("expected " + what);
            } else {
                next();
                TokenKind after = kind(2);
                if (after == TokenKind.SEMICOLON || after == TokenKind.END || after == TokenKind.IDENT
                        || after == TokenKind.EOF) {
                    error("name after 'end' does not match " + definition.text());
                    endName = name(next());
                } else {
                    error("expected the name " + definition.text() + " after 'end'");
                }
            }
        } else {
            next();
            error("expected the name " + definition.text() + " after 'end'");
        }
        skipSemicolons();
        return endName;
    }

    private List<Equate> equates() {
        List<Equate> list = new ArrayList<>();
        while (atEquate()) {
            list.add(equate());
            skipSemicolons();
        }
        return List.copyOf(list);
    }

    /** {@code name = expression} or {@code name = { typeset }}. */
    private Equate equate() {
        int start = start();
        Token t = next();
        Name equated = t.kind() == TokenKind.REP ? keywordName(t) : name(t);
        next(); // =
        Expr value = null;
        Equate.TypeSet typeSet = null;
        if (at(TokenKind.LBRACE)) {
            typeSet = typeSet();
        } else {
            value = expression("on the right side of the equate");
        }
        return new Equate(equated, value, typeSet, from(start));
    }

    private List<Definition.Own> owns() {
        List<Definition.Own> list = new ArrayList<>();
        while (at(TokenKind.OWN)) {
            list.add(own());
            skipSemicolons();
        }
        return List.copyOf(list);
    }

    /** {@code own decl, ... [:= expression]} */
    private Definition.Own own() {
        int start = start();
        next();
        List<Stmt.Decl> decls = commaList(this::decl, "declaration");
        Expr value = null;
        if (at(TokenKind.EQ)) {
            error("use of = instead of :=");
            next();
            value = expression("after :=");
        } else if (accept(TokenKind.ASSIGN)) {
            value = expression("after :=");
        } else if (decls.size() > 1) {
            error("expected the initialization of the own variables");
        }
        return new Definition.Own(decls, value, from(start));
    }

    /** {@code returns (types)} or {@code yields (types)}, or nothing. */
    private List<TypeSpec> results(boolean isProc) {
        if (at(TokenKind.RETURNS)) {
            if (!isProc) {
                error("use of returns instead of yields");
            }
        } else if (at(TokenKind.YIELDS)) {
            if (isProc) {
                error("use of yields instead of returns");
            }
        } else {
            return List.of();
        }
        next();
        return parenList(this::type, false, false, "type");
    }

    /** {@code signals (name(types), ...)}, or nothing. */
    private List<TypeSpec.ExceptionSpec> signals() {
        if (!accept(TokenKind.SIGNALS)) {
            return List.of();
        }
        return parenList(this::exceptionSpec, false, false, "exception");
    }

    private TypeSpec.ExceptionSpec exceptionSpec() {
        if (!at(TokenKind.IDENT)) {
            return null;
        }
        int start = start();
        Name exception = name(next());
        List<TypeSpec> types = parenList(this::type, true, false, "type");
        return new TypeSpec.ExceptionSpec(exception, types, from(start));
    }

    /** {@code where restriction, ...}, or nothing. */
    private List<Equate.Restriction> where() {
        if (!accept(TokenKind.WHERE)) {
            return List.of();
        }
        return commaList(this::restriction, "restriction");
    }

    /** {@code t in name}, {@code t in { typeset }} or {@code t has operations}. */
    private Equate.Restriction restriction() {
        if (!at(TokenKind.IDENT)) {
            return null;
        }
        int start = start();
        Name parameter = name(next());
        if (accept(TokenKind.IN)) {
            Name setName = null;
            Equate.TypeSet set = null;
            if (at(TokenKind.IDENT)) {
                setName = name(next());
            } else if (at(TokenKind.LBRACE)) {
                set = typeSet();
            } else {
                error("expected a type set after 'in'");
            }
            return new Equate.In(parameter, setName, set, from(start));
        }
        List<Equate.OperDecl> operations = List.of();
        if (accept(TokenKind.HAS)) {
            operations = operDecls();
        } else {
            error("expected 'in' or 'has' after " + parameter.text() + " in the where clause");
        }
        return new Equate.Has(parameter, operations, from(start));
    }

    /** {@code names: type {, names: type}}; stops before {@code , t has} and {@code , t in}. */
    private List<Equate.OperDecl> operDecls() {
        List<Equate.OperDecl> list = new ArrayList<>();
        while (true) {
            int start = start();
            List<Equate.OperName> names = commaList(this::operName, "operation name");
            TypeSpec type;
            if (accept(TokenKind.COLON)) {
                type = typeOrBad();
            } else {
                error("expected ': type' of the operation");
                type = new TypeSpec.Bad(peek().span());
            }
            list.add(new Equate.OperDecl(names, type, from(start)));
            if (!at(TokenKind.COMMA) || kind(3) == TokenKind.HAS || kind(3) == TokenKind.IN) {
                return List.copyOf(list);
            }
            next();
        }
    }

    private Equate.OperName operName() {
        if (!at(TokenKind.IDENT)) {
            return null;
        }
        int start = start();
        Name operation = name(next());
        List<Expr> parameters = optionalBracketList(this::expressionOrNull, "constant");
        return new Equate.OperName(operation, parameters, from(start));
    }

    /** <code>{t | t has operations equates}</code> */
    private Equate.TypeSet typeSet() {
        int start = start();
        next(); // {
        Name parameter = optionalName();
        if (parameter == null) {
            error("expected a name after {");
            parameter = new Name("", Span.at(prevEnd()));
        }
        if (accept(TokenKind.OR)) {
            Name second = optionalName();
            if (second == null) {
                error("expected a name after | in the type set");
            } else if (!second.text().equals(parameter.text())) {
                errorAt(second.span(), "names do not match in {" + parameter.text() + " | " + second.text() + " ...}");
            }
        } else {
            error("expected '| " + parameter.text() + " has ...' in the type set");
        }
        List<Equate.OperDecl> operations = List.of();
        if (accept(TokenKind.HAS)) {
            operations = operDecls();
        } else {
            error("expected 'has' in the type set");
        }
        skipSemicolons();
        List<Equate> equates = equates();
        expect(TokenKind.RBRACE, "at the end of the type set");
        return new Equate.TypeSet(parameter, operations, equates, from(start));
    }

    // ---------------------------------------------------------------- declarations and types

    /** {@code a, b: type}; {@code null} if no name is here. */
    private Stmt.Decl decl() {
        if (!at(TokenKind.IDENT)) {
            return null;
        }
        int start = start();
        List<Name> names = commaList(this::optionalName, "name");
        return declRest(start, names);
    }

    /** The {@code : type} of a declaration whose names have been parsed. */
    private Stmt.Decl declRest(int start, List<Name> names) {
        TypeSpec type;
        if (accept(TokenKind.COLON)) {
            type = typeOrBad();
        } else {
            error("expected ': type' in the declaration");
            type = new TypeSpec.Bad(Span.at(prevEnd()));
        }
        return new Stmt.Decl(names, type, from(start));
    }

    private TypeSpec typeOrBad() {
        TypeSpec t = type();
        if (t == null) {
            error("expected a type, found " + kind().describe());
            return new TypeSpec.Bad(Span.at(prevEnd()));
        }
        return t;
    }

    private static TypeSpec.BuiltinKind builtinKind(TokenKind kind) {
        return switch (kind) {
            case ANY -> TypeSpec.BuiltinKind.ANY;
            case BOOL -> TypeSpec.BuiltinKind.BOOL;
            case CHAR -> TypeSpec.BuiltinKind.CHAR;
            case CVT -> TypeSpec.BuiltinKind.CVT;
            case INT -> TypeSpec.BuiltinKind.INT;
            case NULL -> TypeSpec.BuiltinKind.NULL;
            case REAL -> TypeSpec.BuiltinKind.REAL;
            case STRING -> TypeSpec.BuiltinKind.STRING;
            case TYPE -> TypeSpec.BuiltinKind.TYPE;
            default -> null;
        };
    }

    private static TypeSpec.SelectorKind selectorKind(TokenKind kind) {
        return switch (kind) {
            case RECORD -> TypeSpec.SelectorKind.RECORD;
            case STRUCT -> TypeSpec.SelectorKind.STRUCT;
            case ONEOF -> TypeSpec.SelectorKind.ONEOF;
            case VARIANT -> TypeSpec.SelectorKind.VARIANT;
            default -> null;
        };
    }

    /** Whether the token is a reserved word that starts a type. */
    private static boolean startsTypeKeyword(TokenKind kind) {
        return builtinKind(kind) != null || selectorKind(kind) != null || kind == TokenKind.ARRAY
                || kind == TokenKind.SEQUENCE || kind == TokenKind.REP || kind == TokenKind.PROCTYPE
                || kind == TokenKind.ITERTYPE;
    }

    /** A type specification; {@code null} if the current token cannot start one. */
    private TypeSpec type() {
        int start = start();
        TokenKind k = kind();
        if (builtinKind(k) != null) {
            next();
            return new TypeSpec.Builtin(builtinKind(k), from(start));
        }
        if (selectorKind(k) != null) {
            next();
            List<TypeSpec.FieldSpec> fields = fieldSpecs();
            return new TypeSpec.Selector(selectorKind(k), fields, from(start));
        }
        switch (k) {
            case ARRAY, SEQUENCE -> {
                Name generator = keywordName(next());
                List<Expr> parameters = optionalBracketList(this::expressionOrNull, "constant");
                return new TypeSpec.Named(generator, parameters, from(start));
            }
            case REP -> {
                return new TypeSpec.Named(keywordName(next()), List.of(), from(start));
            }
            case PROCTYPE, ITERTYPE -> {
                next();
                boolean isIter = k == TokenKind.ITERTYPE;
                List<TypeSpec> arguments = parenList(this::type, false, true, "type");
                List<TypeSpec> results = results(!isIter);
                List<TypeSpec.ExceptionSpec> signals = signals();
                return new TypeSpec.Apply(isIter, arguments, results, signals, from(start));
            }
            case IDENT -> {
                Name typeName = name(next());
                if (at(TokenKind.LBRACKET)) {
                    if (atFieldSpecs()) {
                        return new TypeSpec.NamedSelector(typeName, fieldSpecs(), from(start));
                    }
                    List<Expr> parameters = optionalBracketList(this::expressionOrNull, "constant");
                    return new TypeSpec.Named(typeName, parameters, from(start));
                }
                return new TypeSpec.Named(typeName, List.of(), from(start));
            }
            default -> {
                return null;
            }
        }
    }

    /** At {@code [}: whether {@code name {, name} :} follows, the start of a field list. */
    private boolean atFieldSpecs() {
        int i = 2;
        while (true) {
            if (kind(i) != TokenKind.IDENT) {
                return false;
            }
            TokenKind after = kind(i + 1);
            if (after == TokenKind.COLON) {
                return true;
            } else if (after != TokenKind.COMMA) {
                return false;
            }
            i += 2;
        }
    }

    /** {@code [a, b: type, c: type]} */
    private List<TypeSpec.FieldSpec> fieldSpecs() {
        if (!accept(TokenKind.LBRACKET)) {
            error("expected [field list]");
            return List.of();
        }
        List<TypeSpec.FieldSpec> fields = commaList(this::fieldSpec, "field");
        expect(TokenKind.RBRACKET, "after field list");
        return fields;
    }

    private TypeSpec.FieldSpec fieldSpec() {
        if (!at(TokenKind.IDENT)) {
            return null;
        }
        int start = start();
        List<Name> names = commaList(this::optionalName, "name");
        TypeSpec type;
        if (accept(TokenKind.COLON)) {
            type = typeOrBad();
        } else {
            error("expected ': type' in the field");
            type = new TypeSpec.Bad(Span.at(prevEnd()));
        }
        return new TypeSpec.FieldSpec(names, type, from(start));
    }

    // ---------------------------------------------------------------- statements

    /** Whether the current token can start a statement. */
    private boolean startsStatement() {
        TokenKind k = kind();
        return switch (k) {
            case IF, FOR, TAGCASE, WHILE, RETURN, YIELD, SIGNAL, EXIT, BREAK, CONTINUE, BEGIN, OWN, EXCEPT -> true;
            case IDENT -> !atModule();
            default -> startsExpression(k);
        };
    }

    private static boolean startsExpression(TokenKind k) {
        return switch (k) {
            case IDENT, INT_LIT, REAL_LIT, CHAR_LIT, STRING_LIT, NIL, TRUE, FALSE, FORCE, UP, DOWN, LPAREN, NOT,
                    SUB -> true;
            default -> startsTypeKeyword(k);
        };
    }

    /** Whether the current token ends every body it could be in. */
    private boolean endsBody() {
        return switch (kind()) {
            case END, ELSE, ELSEIF, TAG, WHEN, OTHERS, EOF, RETURNS, YIELDS, WHERE, IS, HAS, PROC, ITER, CLUSTER,
                    SHARP -> true;
            case IDENT -> atModule();
            default -> false;
        };
    }

    /** {@code {statement [;]}} up to a token that ends the body. */
    private List<Stmt> statements() {
        List<Stmt> list = new ArrayList<>();
        while (true) {
            skipSemicolons();
            if (startsStatement()) {
                list.add(statement());
            } else if (endsBody()) {
                return List.copyOf(list);
            } else {
                int start = start();
                error("expected a statement, found " + kind().describe());
                next();
                while (!startsStatement() && !endsBody() && !at(TokenKind.SEMICOLON)) {
                    next();
                }
                list.add(new Stmt.Bad(from(start)));
            }
        }
    }

    private Stmt.Body body() {
        int start = start();
        List<Equate> equates = equates();
        List<Stmt> statements = statements();
        return new Stmt.Body(equates, statements, from(start));
    }

    /** {@code : body} */
    private Stmt.Body colonBody(String context) {
        expect(TokenKind.COLON, context);
        return body();
    }

    /**
     * Consumes the {@code end} of a statement. An {@code end} that is followed by the name of
     * the routine or cluster being parsed ends that definition; the statement's own {@code end}
     * is then missing.
     */
    private void end(String what) {
        if (!at(TokenKind.END)) {
            error("expected 'end' of " + what + ", found " + kind().describe());
            return;
        }
        if (kind(2) == TokenKind.IDENT) {
            String following = peek(2).name();
            if (following.equals(routineName) || following.equals(clusterName)) {
                TokenKind after = kind(3);
                if (after == TokenKind.SEMICOLON || after == TokenKind.IDENT || after == TokenKind.EOF
                        || after == TokenKind.END) {
                    error("expected 'end' of " + what);
                    return;
                }
            }
        }
        next();
    }

    private Stmt statement() {
        int start = start();
        Stmt s;
        switch (kind()) {
            case IF -> s = ifStatement();
            case FOR -> s = forStatement();
            case TAGCASE -> s = tagcaseStatement();
            case WHILE -> {
                next();
                Expr test = expression("after 'while'");
                Stmt.Body body = doBody();
                s = new Stmt.While(test, body, from(start));
            }
            case RETURN -> {
                next();
                s = new Stmt.Return(parenList(this::expressionOrNull, true, false, "expression"), from(start));
            }
            case YIELD -> {
                next();
                s = new Stmt.Yield(parenList(this::expressionOrNull, true, false, "expression"), from(start));
            }
            case SIGNAL, EXIT -> {
                boolean isSignal = next().kind() == TokenKind.SIGNAL;
                Name condition = optionalName();
                if (condition == null) {
                    error("expected the name of an exception");
                    s = new Stmt.Bad(from(start));
                } else {
                    List<Expr> arguments = parenList(this::expressionOrNull, true, false, "expression");
                    s = isSignal ? new Stmt.Signal(condition, arguments, from(start))
                            : new Stmt.Exit(condition, arguments, from(start));
                }
            }
            case BREAK -> {
                next();
                s = new Stmt.Break(from(start));
            }
            case CONTINUE -> {
                next();
                s = new Stmt.Continue(from(start));
            }
            case BEGIN -> {
                next();
                Stmt.Body body = body();
                end("the begin statement");
                s = new Stmt.Begin(body, from(start));
            }
            case OWN -> {
                error("own variables must be declared before the first statement of the routine");
                own();
                s = new Stmt.Bad(from(start));
            }
            case EXCEPT -> {
                error("'except' is not attached to a statement");
                s = new Stmt.Bad(Span.at(start));
            }
            case IDENT -> {
                TokenKind second = kind(2);
                if (second == TokenKind.COMMA || second == TokenKind.ASSIGN || second == TokenKind.COLON
                        || second == TokenKind.EQ) {
                    s = declarationOrAssignment();
                } else {
                    s = expressionStatement();
                }
            }
            default -> {
                if (at(TokenKind.LPAREN) || at(TokenKind.NOT) || at(TokenKind.SUB)) {
                    error("an operator or ( cannot start a statement");
                }
                s = expressionStatement();
            }
        }
        return exceptClauses(start, s);
    }

    /** {@code if e then body {elseif e then body} [else body] end} */
    private Stmt ifStatement() {
        int start = start();
        next();
        List<Stmt.IfArm> arms = new ArrayList<>();
        Stmt.Body otherwise = null;
        while (true) {
            int armStart = start();
            Expr test = expression("as the condition");
            expect(TokenKind.THEN, "in the if statement");
            Stmt.Body body = body();
            arms.add(new Stmt.IfArm(test, body, from(armStart)));
            if (accept(TokenKind.ELSEIF)) {
                continue;
            }
            if (accept(TokenKind.ELSE)) {
                otherwise = body();
            }
            break;
        }
        end("the if statement");
        return new Stmt.If(List.copyOf(arms), otherwise, from(start));
    }

    /** {@code for [variables] in invocation do body end} */
    private Stmt forStatement() {
        int start = start();
        next();
        List<Stmt.Decl> decls = List.of();
        List<Name> targets = List.of();
        if (!at(TokenKind.IN)) {
            int varStart = start();
            List<Name> names = commaList(this::optionalName, "name");
            if (at(TokenKind.COLON)) {
                decls = new ArrayList<>();
                decls.add(declRest(varStart, names));
                if (accept(TokenKind.COMMA)) {
                    decls.addAll(commaList(this::decl, "declaration"));
                }
                decls = List.copyOf(decls);
            } else {
                targets = names;
            }
        }
        if (at(TokenKind.ASSIGN)) {
            error("use of := instead of 'in'");
            next();
        } else {
            expect(TokenKind.IN, "in the for statement");
        }
        Expr call = expression("after 'in'");
        if (!(call instanceof Expr.Invoke) && !(call instanceof Expr.Bad)) {
            errorAt(call.span(), "expression is not an invocation");
        }
        Stmt.Body body = doBody();
        return new Stmt.For(decls, targets, call, body, from(start));
    }

    /** {@code do body end} */
    private Stmt.Body doBody() {
        expect(TokenKind.DO, "before the loop body");
        Stmt.Body body = body();
        end("the loop");
        return body;
    }

    /** {@code tagcase e {tag names [(x: t)]: body} [others: body] end} */
    private Stmt tagcaseStatement() {
        int start = start();
        next();
        Expr subject = expression("after 'tagcase'");
        if (at(TokenKind.IN)) {
            error("use of 'in' after the tagcase expression");
            next();
        }
        List<Stmt.TagArm> arms = new ArrayList<>();
        while (at(TokenKind.TAG)) {
            int armStart = start();
            next();
            List<Name> tags = commaList(this::optionalName, "tag name");
            Stmt.Decl variable = parenDecl();
            Stmt.Body body = colonBody("after the tag list");
            arms.add(new Stmt.TagArm(tags, variable, body, from(armStart)));
        }
        if (arms.isEmpty()) {
            error("expected a tag arm, found " + kind().describe());
        }
        Stmt.Body others = null;
        if (accept(TokenKind.OTHERS)) {
            others = colonBody("after 'others'");
        }
        end("the tagcase statement");
        return new Stmt.TagCase(subject, List.copyOf(arms), others, from(start));
    }

    /** {@code (name: type)} or nothing. */
    private Stmt.Decl parenDecl() {
        if (!accept(TokenKind.LPAREN)) {
            return null;
        }
        Stmt.Decl d = decl();
        if (d == null) {
            error("expected a declaration, found " + kind().describe());
        } else if (d.names().size() > 1) {
            errorAt(d.span(), "more than one name declared");
        }
        expect(TokenKind.RPAREN, "after the declaration");
        return d;
    }

    /**
     * A statement that starts with {@code name ,}, {@code name :=}, {@code name :} or
     * {@code name =}: a declaration, a declaration with initialization or an assignment.
     */
    private Stmt declarationOrAssignment() {
        int start = start();
        List<Name> names = commaList(this::optionalName, "name");
        List<Stmt.Decl> decls = null;
        if (at(TokenKind.COLON)) {
            decls = new ArrayList<>();
            decls.add(declRest(start, names));
            if (accept(TokenKind.COMMA)) {
                decls.addAll(commaList(this::decl, "declaration"));
            }
        }
        boolean assigns = false;
        if (at(TokenKind.EQ)) {
            error("use of = instead of := (an equate must precede the statements of its body)");
            next();
            assigns = true;
        } else if (accept(TokenKind.ASSIGN)) {
            assigns = true;
        }
        if (assigns) {
            List<Expr> values = commaList(this::expressionOrNull, "expression");
            if (decls == null) {
                return new Stmt.Assign(names, values, from(start));
            }
            Expr value;
            if (values.size() == 1) {
                value = values.get(0);
            } else {
                if (values.size() > 1) {
                    errorAt(values.get(1).span(),
                            "only one expression is allowed after := in a declaration of several variables");
                }
                value = new Expr.Bad(Span.at(prevEnd()));
            }
            return new Stmt.DeclInit(List.copyOf(decls), value, from(start));
        }
        if (decls == null) {
            error("expected ':=' or ': type' after the names");
            return new Stmt.Bad(from(start));
        }
        if (decls.size() == 1) {
            return new Stmt.DeclStmt(decls.get(0), from(start));
        }
        error("expected ':=' and an invocation after the declarations");
        return new Stmt.DeclInit(List.copyOf(decls), new Expr.Bad(Span.at(prevEnd())), from(start));
    }

    /** An invocation, or {@code primary.name := e} or {@code primary[i] := e}. */
    private Stmt expressionStatement() {
        int start = start();
        Expr e = expression("as a statement");
        if (accept(TokenKind.ASSIGN)) {
            Expr value = expression("after :=");
            return new Stmt.SugarAssign(e, value, from(start));
        }
        if (e instanceof Expr.Bad) {
            return new Stmt.Bad(from(start));
        }
        if (!(e instanceof Expr.Invoke)) {
            errorAt(e.span(), "expression used as a statement");
        }
        return new Stmt.InvokeStmt(e, from(start));
    }

    /** {@code {[;] except arms end | [;] resignal names}} after a statement. */
    private Stmt exceptClauses(int start, Stmt s) {
        while (true) {
            skipSemicolons();
            if (accept(TokenKind.RESIGNAL)) {
                List<Name> names = commaList(this::optionalName, "exception name");
                s = new Stmt.Resignal(s, names, from(start));
            } else if (accept(TokenKind.EXCEPT)) {
                List<Stmt.Handler> handlers = new ArrayList<>();
                while (at(TokenKind.WHEN)) {
                    handlers.add(handler());
                }
                Stmt.OthersArm others = null;
                if (at(TokenKind.OTHERS)) {
                    int armStart = start();
                    next();
                    Stmt.Decl variable = parenDecl();
                    Stmt.Body body = colonBody("after 'others'");
                    others = new Stmt.OthersArm(variable, body, from(armStart));
                }
                end("the except statement");
                s = new Stmt.Except(s, List.copyOf(handlers), others, from(start));
            } else {
                return s;
            }
        }
    }

    /** {@code when names [(decls) | (*)]: body} */
    private Stmt.Handler handler() {
        int start = start();
        next();
        List<Name> names = commaList(this::optionalName, "exception name");
        boolean anyArguments = false;
        List<Stmt.Decl> decls = List.of();
        if (accept(TokenKind.LPAREN)) {
            if (accept(TokenKind.MUL)) {
                anyArguments = true;
            } else {
                decls = commaList(this::decl, "declaration");
            }
            expect(TokenKind.RPAREN, "in the when arm");
        }
        Stmt.Body body = colonBody("after the exception names");
        return new Stmt.Handler(names, anyArguments, decls, body, from(start));
    }

    // ---------------------------------------------------------------- expressions

    /** An expression; reports its absence and returns a {@link Expr.Bad}. */
    private Expr expression(String context) {
        Expr e = expressionOrNull();
        if (e == null) {
            error("expected an expression " + context + ", found " + kind().describe());
            return new Expr.Bad(Span.at(prevEnd()));
        }
        return e;
    }

    /** An expression; {@code null} if the current token cannot start one. */
    private Expr expressionOrNull() {
        return binary(0);
    }

    private static BinaryOp binaryOp(TokenKind kind) {
        return switch (kind) {
            case POWER -> BinaryOp.POWER;
            case MOD -> BinaryOp.MOD;
            case DIV -> BinaryOp.DIV;
            case MUL -> BinaryOp.MUL;
            case CONCAT -> BinaryOp.CONCAT;
            case ADD -> BinaryOp.ADD;
            case SUB -> BinaryOp.SUB;
            case LT, NOT_LT -> BinaryOp.LT;
            case LE, NOT_LE -> BinaryOp.LE;
            case GT, NOT_GT -> BinaryOp.GT;
            case GE, NOT_GE -> BinaryOp.GE;
            case EQ, NOT_EQ -> BinaryOp.EQ;
            case AND -> BinaryOp.AND;
            case OR -> BinaryOp.OR;
            case CAND -> BinaryOp.CAND;
            case COR -> BinaryOp.COR;
            default -> null;
        };
    }

    private static boolean isNegated(TokenKind kind) {
        return kind == TokenKind.NOT_LT || kind == TokenKind.NOT_LE || kind == TokenKind.NOT_GT
                || kind == TokenKind.NOT_GE || kind == TokenKind.NOT_EQ;
    }

    /** Operators that bind tighter than {@code level}. */
    private Expr binary(int level) {
        Expr left = primary();
        if (left == null) {
            return null;
        }
        while (true) {
            BinaryOp op = binaryOp(kind());
            if (op == null) {
                return left;
            }
            int precedence = op.precedence();
            if (precedence <= level && precedence != BinaryOp.MAX_PRECEDENCE) {
                return left;
            }
            Token operator = next();
            Expr right = binary(precedence);
            if (right == null) {
                error("expected an expression after " + operator.kind().describe());
                right = new Expr.Bad(Span.at(prevEnd()));
            }
            left = new Expr.Binary(op, isNegated(operator.kind()), left, right, operator.span(),
                    left.span().to(right.span()));
        }
    }

    /** A primary with all its selectors, indexes and argument lists, or a unary operation. */
    private Expr primary() {
        int start = start();
        Expr e;
        TokenKind k = kind();
        switch (k) {
            case IDENT -> e = identPrimary(name(next()));
            case INT_LIT -> {
                Token t = next();
                e = t.value() == null ? new Expr.Bad(t.span()) : new Expr.IntLit((Long) t.value(), t.span());
            }
            case REAL_LIT -> {
                Token t = next();
                e = t.value() == null ? new Expr.Bad(t.span()) : new Expr.RealLit((Double) t.value(), t.span());
            }
            case CHAR_LIT -> {
                Token t = next();
                e = new Expr.CharLit((Character) t.value(), t.span());
            }
            case STRING_LIT -> {
                Token t = next();
                e = new Expr.StringLit((String) t.value(), t.span());
            }
            case NIL -> e = new Expr.NilLit(next().span());
            case TRUE -> e = new Expr.BoolLit(true, next().span());
            case FALSE -> e = new Expr.BoolLit(false, next().span());
            case FORCE -> {
                next();
                TypeSpec t;
                if (accept(TokenKind.LBRACKET)) {
                    t = typeOrBad();
                    expect(TokenKind.RBRACKET, "in force[type]");
                } else {
                    error("expected [type] after 'force'");
                    t = new TypeSpec.Bad(Span.at(prevEnd()));
                }
                e = new Expr.Force(t, from(start));
            }
            case UP -> {
                next();
                Expr operand = parenthesized();
                e = new Expr.Up(operand, from(start));
            }
            case DOWN -> {
                next();
                Expr operand = parenthesized();
                e = new Expr.Down(operand, from(start));
            }
            case LPAREN -> {
                return parenthesized();
            }
            case NOT -> {
                next();
                return new Expr.Not(unaryOperand(), from(start));
            }
            case SUB -> {
                next();
                return new Expr.Minus(unaryOperand(), from(start));
            }
            default -> {
                if (startsTypeKeyword(k)) {
                    e = typePrimary(start, type());
                } else if (binaryOp(k) != null) {
                    error("expected an expression before " + k.describe());
                    return new Expr.Bad(Span.at(start));
                } else {
                    return null;
                }
            }
        }
        return postfix(start, e);
    }

    private Expr unaryOperand() {
        Expr operand = primary();
        if (operand == null) {
            error("expected an expression after the unary operator");
            return new Expr.Bad(Span.at(prevEnd()));
        }
        return operand;
    }

    /** {@code (expression)} */
    private Expr parenthesized() {
        if (!accept(TokenKind.LPAREN)) {
            error("expected (expression)");
            return new Expr.Bad(Span.at(prevEnd()));
        }
        Expr e = expression("after (");
        expect(TokenKind.RPAREN, "after the expression");
        return e;
    }

    /** What follows an identifier that starts a primary. */
    private Expr identPrimary(Name identifier) {
        int start = identifier.span().start();
        if (at(TokenKind.LBRACKET)) {
            if (atFieldSpecs()) {
                return typePrimary(start, new TypeSpec.NamedSelector(identifier, fieldSpecs(), from(start)));
            }
            List<Expr> arguments = optionalBracketList(this::expressionOrNull, "expression");
            if (at(TokenKind.DOLLAR)) {
                return typePrimary(start, new TypeSpec.Named(identifier, arguments, from(start)));
            }
            return new Expr.BracketRef(identifier, arguments, from(start));
        }
        if (at(TokenKind.DOLLAR)) {
            return typePrimary(start, new TypeSpec.Named(identifier, List.of(), identifier.span()));
        }
        return new Expr.Ident(identifier, identifier.span());
    }

    /** A type, possibly followed by {@code $name}, <code>${fields}</code> or {@code $[elements]}. */
    private Expr typePrimary(int start, TypeSpec type) {
        if (!accept(TokenKind.DOLLAR)) {
            return new Expr.TypeExpr(type, type.span());
        }
        if (accept(TokenKind.LBRACE)) {
            List<Expr.Field> fields = commaList(this::field, "field");
            expect(TokenKind.RBRACE, "at the end of the constructor");
            return new Expr.RecordCons(type, fields, from(start));
        }
        if (accept(TokenKind.LBRACKET)) {
            return arrayConstructor(start, type);
        }
        if (at(TokenKind.IDENT)) {
            Name operation = name(next());
            List<Expr> parameters = optionalBracketList(this::expressionOrNull, "constant");
            return new Expr.Op(type, operation, parameters, from(start));
        }
        error("expected an operation name or a constructor after $");
        return new Expr.Bad(from(start));
    }

    /** {@code names: expression} in a record constructor. */
    private Expr.Field field() {
        if (!at(TokenKind.IDENT)) {
            return null;
        }
        int start = start();
        List<Name> names = commaList(this::optionalName, "name");
        Expr value;
        if (accept(TokenKind.COLON)) {
            value = expression("as the field value");
        } else {
            error("expected ': expression' in the field of the constructor");
            value = new Expr.Bad(Span.at(prevEnd()));
        }
        return new Expr.Field(names, value, from(start));
    }

    /** The rest of {@code type$[low: e, ...]}; the {@code [} has been consumed. */
    private Expr arrayConstructor(int start, TypeSpec type) {
        if (accept(TokenKind.RBRACKET)) {
            return new Expr.ArrayCons(type, null, List.of(), from(start));
        }
        Expr first = expression("in the constructor");
        Expr low = null;
        List<Expr> elements;
        if (accept(TokenKind.COLON)) {
            low = first;
            elements = at(TokenKind.RBRACKET) ? List.of() : commaList(this::expressionOrNull, "expression");
        } else if (accept(TokenKind.COMMA)) {
            elements = new ArrayList<>();
            elements.add(first);
            elements.addAll(commaList(this::expressionOrNull, "expression"));
            elements = List.copyOf(elements);
        } else {
            elements = List.of(first);
        }
        expect(TokenKind.RBRACKET, "at the end of the constructor");
        return new Expr.ArrayCons(type, low, elements, from(start));
    }

    /** {@code {.name | [index] | (arguments)}} */
    private Expr postfix(int start, Expr e) {
        while (true) {
            if (at(TokenKind.PERIOD)) {
                next();
                Name selector = optionalName();
                if (selector == null) {
                    error("expected a name after '.'");
                } else {
                    e = new Expr.Get(e, selector, from(start));
                }
            } else if (at(TokenKind.LBRACKET)) {
                next();
                Expr index = expression("as the index");
                expect(TokenKind.RBRACKET, "after the index");
                e = new Expr.Fetch(e, index, from(start));
            } else if (at(TokenKind.LPAREN)) {
                List<Expr> arguments = parenList(this::expressionOrNull, false, true, "expression");
                e = new Expr.Invoke(e, arguments, from(start));
            } else {
                return e;
            }
        }
    }
}
