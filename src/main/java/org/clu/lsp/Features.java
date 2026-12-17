package org.clu.lsp;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

import org.clu.ast.Definition;
import org.clu.ast.Equate;
import org.clu.ast.Expr;
import org.clu.ast.Name;
import org.clu.ast.Node;
import org.clu.ast.NodeFinder;
import org.clu.ast.Stmt;
import org.clu.ast.TypeSpec;
import org.clu.ast.Walker;
import org.clu.parse.ParseResult;
import org.clu.sema.Analysis;
import org.clu.sema.Den;
import org.clu.sema.Library;
import org.clu.sema.OpRef;
import org.clu.sema.Symbol;
import org.clu.sema.Type;
import org.clu.source.SourceText;
import org.clu.source.Span;

/**
 * The requests of the language server about documents: outline, hover, go to definition, find
 * references and highlighting, completion ({@link Completion}), signature help
 * ({@link Signatures}), renaming ({@link Rename}), the call hierarchy ({@link CallHierarchy}),
 * semantic tokens ({@link SemanticTokens}), folding and selection ranges ({@link Ranges}),
 * document links ({@link Links}), workspace symbols ({@link WorkspaceSymbols}), and the text of
 * the modules of the bundled library.
 *
 * <p>The modules of the bundled library have no file. Their locations have URIs of the scheme
 * {@code clu-library}, such as {@code clu-library:/builtin.spc}, and the client asks for their
 * text with the request {@code clu/libraryText}.
 */
final class Features {

    /** The answer of {@link #request} to a method it does not know. */
    static final Object UNKNOWN = new Object();

    static final String LIBRARY_SCHEME = "clu-library";
    private static final String LIBRARY_PREFIX = LIBRARY_SCHEME + ":/";

    // Symbol kinds and highlight kinds of the protocol.
    private static final int CLASS = 5;
    private static final int METHOD = 6;
    private static final int FIELD = 8;
    private static final int FUNCTION = 12;
    private static final int CONSTANT = 14;
    private static final int READ = 2;
    private static final int WRITE = 3;

    private final Workspace workspace;
    private final Map<SourceText, LineMap> libraryLines = Collections.synchronizedMap(new IdentityHashMap<>());
    private final Completion completion;
    private final Signatures signatures;
    private final Rename rename;
    private final CallHierarchy calls;
    private final WorkspaceSymbols symbols;

    /** Receives warnings for the user, such as why a document was not formatted. */
    private final Consumer<String> warnings;

    Features(Workspace workspace) {
        this(workspace, message -> {
        });
    }

    Features(Workspace workspace, Consumer<String> warnings) {
        this.workspace = workspace;
        this.warnings = warnings;
        this.completion = new Completion(workspace, this);
        this.signatures = new Signatures(workspace, this);
        this.rename = new Rename(workspace, this);
        this.calls = new CallHierarchy(workspace, this, rename);
        this.symbols = new WorkspaceSymbols(workspace);
    }

    /** The capabilities for the answer to {@code initialize}. */
    static Map<String, Object> capabilities() {
        return Json.object("documentSymbolProvider", true, "hoverProvider", true, "definitionProvider", true,
                "referencesProvider", true, "documentHighlightProvider", true,
                "completionProvider", Json.object("triggerCharacters", List.of("$", ".")),
                "signatureHelpProvider", Json.object("triggerCharacters", List.of("(", ","),
                        "retriggerCharacters", List.of(")")),
                "renameProvider", Json.object("prepareProvider", true),
                "semanticTokensProvider", Json.object("legend", SemanticTokens.legend(), "full", true, "range", true),
                "documentFormattingProvider", true, "documentRangeFormattingProvider", true,
                "callHierarchyProvider", true, "foldingRangeProvider", true, "selectionRangeProvider", true,
                "documentLinkProvider", Json.object("resolveProvider", false), "workspaceSymbolProvider", true,
                "typeDefinitionProvider", true, "linkedEditingRangeProvider", true);
    }

    static boolean isLibraryUri(String uri) {
        return uri.startsWith(LIBRARY_SCHEME + ":");
    }

    /** Answers a request, or returns {@link #UNKNOWN}. */
    Object request(String method, Map<?, ?> params) {
        return switch (method) {
            case "textDocument/documentSymbol" -> {
                Context c = context(params);
                yield c == null ? List.of() : outline(c);
            }
            case "textDocument/hover" -> {
                Context c = context(params);
                yield c == null ? null : hover(c, offset(c, params));
            }
            case "textDocument/definition" -> {
                Context c = context(params);
                yield c == null ? null : definition(c, offset(c, params));
            }
            case "textDocument/typeDefinition" -> {
                Context c = context(params);
                yield c == null ? null : typeDefinition(c, offset(c, params));
            }
            case "textDocument/linkedEditingRange" -> {
                Context c = context(params);
                yield c == null ? null : Ranges.linked(c.analysis().parse(), c.lines(), offset(c, params));
            }
            case "textDocument/references" -> {
                Context c = context(params);
                boolean declaration = params.get("context") instanceof Map<?, ?> m
                        && Boolean.TRUE.equals(m.get("includeDeclaration"));
                yield c == null ? List.of() : references(c, offset(c, params), declaration);
            }
            case "textDocument/documentHighlight" -> {
                Context c = context(params);
                yield c == null ? List.of() : highlight(c, offset(c, params));
            }
            case "textDocument/completion" -> {
                String uri = Server.string(Server.map(params.get("textDocument")).get("uri"));
                Documents.Document d = workspace.documents().get(uri);
                yield d == null || isLibraryUri(uri) ? List.of()
                        : completion.complete(uri, d.lines().offset(Server.map(params.get("position"))));
            }
            case "textDocument/signatureHelp" -> {
                Context c = isLibraryUri(Server.string(Server.map(params.get("textDocument")).get("uri"))) ? null
                        : context(params);
                yield c == null ? null : signatures.help(c, offset(c, params));
            }
            case "textDocument/prepareRename" -> {
                Context c = context(params);
                if (c == null) {
                    throw new Server.ResponseError(Rename.REQUEST_FAILED, "the document is not open");
                }
                yield rename.prepare(c, offset(c, params));
            }
            case "textDocument/rename" -> {
                Context c = context(params);
                if (c == null) {
                    throw new Server.ResponseError(Rename.REQUEST_FAILED, "the document is not open");
                }
                yield rename.rename(c, offset(c, params), Server.string(params.get("newName")));
            }
            case "textDocument/semanticTokens/full" -> {
                Context c = context(params);
                yield c == null ? Json.object("data", List.of())
                        : SemanticTokens.encode(SemanticTokens.tokens(c.analysis()), c.lines(), 0, Integer.MAX_VALUE);
            }
            case "textDocument/semanticTokens/range" -> {
                Context c = context(params);
                if (c == null) {
                    yield Json.object("data", List.of());
                }
                Map<?, ?> range = Server.map(params.get("range"));
                yield SemanticTokens.encode(SemanticTokens.tokens(c.analysis()), c.lines(),
                        c.lines().offset(Server.map(range.get("start"))), c.lines().offset(Server.map(range.get("end"))));
            }
            case "textDocument/formatting", "textDocument/rangeFormatting" -> {
                String uri = Server.string(Server.map(params.get("textDocument")).get("uri"));
                Documents.Document d = isLibraryUri(uri) ? null : workspace.documents().get(uri);
                yield d == null ? List.of()
                        : Formatting.edits(d, params, method.equals("textDocument/rangeFormatting"), warnings);
            }
            case "textDocument/prepareCallHierarchy" -> {
                Context c = context(params);
                yield c == null ? null : calls.prepare(c, offset(c, params));
            }
            case "callHierarchy/incomingCalls" -> calls.incoming(Server.map(params.get("item")));
            case "callHierarchy/outgoingCalls" -> calls.outgoing(Server.map(params.get("item")));
            case "textDocument/foldingRange" -> {
                Context c = context(params);
                yield c == null ? List.of() : Ranges.folding(c.analysis().parse(), c.lines());
            }
            case "textDocument/selectionRange" -> {
                Context c = context(params);
                List<Object> ranges = new ArrayList<>();
                if (c != null && params.get("positions") instanceof List<?> positions) {
                    for (Object p : positions) {
                        ranges.add(Ranges.selection(c.analysis().parse(), c.lines(), c.lines().offset(Server.map(p))));
                    }
                }
                yield ranges;
            }
            case "textDocument/documentLink" -> {
                Context c = context(params);
                yield c == null || c.result() == null ? List.of()
                        : Links.links(c.analysis().parse(), c.lines(), workspace.documents());
            }
            case "workspace/symbol" -> symbols.find(params.get("query") instanceof String q ? q : "");
            case "clu/libraryText" -> libraryText(Server.string(params.get("uri")));
            default -> UNKNOWN;
        };
    }

    // ---------------------------------------------------------------- context

    /**
     * What a request works on: the analysis of a document, the units whose names count for
     * references, and the line map of the document.
     */
    record Context(String uri, Analysis analysis, List<Analysis> units, LineMap lines, Workspace.Result result) {
    }

    private Context context(Map<?, ?> params) {
        return context(Server.string(Server.map(params.get("textDocument")).get("uri")));
    }

    /** The context of an open document or a module of the bundled library; {@code null} for others. */
    Context context(String uri) {
        if (isLibraryUri(uri)) {
            Analysis a = libraryAnalysis(uri);
            return a == null ? null : new Context(uri, a, libraryAnalyses(), linesOf(a.parse().source()), null);
        }
        Workspace.Result r = workspace.result(uri);
        if (r == null) {
            return null;
        }
        return new Context(uri, r.main(), r.program().units(), workspace.lines(r, r.main().parse().source()), r);
    }

    private static int offset(Context c, Map<?, ?> params) {
        return c.lines().offset(Server.map(params.get("position")));
    }

    static List<Analysis> libraryAnalyses() {
        List<Analysis> all = new ArrayList<>(Library.get().specifications());
        all.addAll(Library.get().sources());
        return all;
    }

    private static Analysis libraryAnalysis(String uri) {
        String name = libraryName(uri);
        for (Analysis a : libraryAnalyses()) {
            if (a.parse().source().name().equals(name)) {
                return a;
            }
        }
        return null;
    }

    private static String libraryName(String uri) {
        String name = uri.substring(LIBRARY_SCHEME.length() + 1);
        while (name.startsWith("/")) {
            name = name.substring(1);
        }
        return name;
    }

    static boolean isLibraryText(SourceText text) {
        for (Analysis a : libraryAnalyses()) {
            if (a.parse().source() == text) {
                return true;
            }
        }
        return false;
    }

    private Object libraryText(String uri) {
        if (!isLibraryUri(uri) || !Library.resources().contains(libraryName(uri))) {
            throw new Server.ResponseError(Server.INVALID_PARAMS, "no library module " + uri);
        }
        return Library.resourceText(libraryName(uri));
    }

    private LineMap linesOf(SourceText text) {
        return libraryLines.computeIfAbsent(text, t -> new LineMap(t.text()));
    }

    /** The URI and line map of a source text that a request came across. */
    record Place(String uri, LineMap lines) {
    }

    Place place(Context c, SourceText text) {
        if (text == c.analysis().parse().source()) {
            return new Place(c.uri(), c.lines());
        }
        if (isLibraryText(text)) {
            return new Place(LIBRARY_PREFIX + text.name(), linesOf(text));
        }
        if (c.result() != null) {
            return new Place(workspace.uriOf(c.result(), text), workspace.lines(c.result(), text));
        }
        return new Place(text.name(), linesOf(text));
    }

    Map<String, Object> location(Context c, SourceText text, Span span) {
        Place p = place(c, text);
        return Json.object("uri", p.uri(), "range", p.lines().range(span.start(), span.end()));
    }

    // ---------------------------------------------------------------- outline

    private List<Object> outline(Context c) {
        SourceText text = c.analysis().parse().source();
        List<Object> symbols = new ArrayList<>();
        for (Definition d : c.analysis().parse().unit().definitions()) {
            switch (d) {
                case Definition.Routine r -> symbols.add(routineSymbol(c, text, r, FUNCTION));
                case Definition.Cluster k -> {
                    List<Object> children = new ArrayList<>();
                    for (Equate e : k.equates()) {
                        children.add(documentSymbol(c, e.name(), e.name().text().equals("rep") ? FIELD : CONSTANT,
                                collapse(text, e.span(), e.name().text()), e.span(), List.of()));
                    }
                    for (Definition.Own own : k.owns()) {
                        for (Stmt.Decl decl : own.decls()) {
                            for (Name n : decl.names()) {
                                children.add(documentSymbol(c, n, FIELD, "own " + collapse(text, decl.type().span(), null),
                                        own.span(), List.of()));
                            }
                        }
                    }
                    for (Definition.Routine r : k.routines()) {
                        children.add(routineSymbol(c, text, r, METHOD));
                    }
                    symbols.add(documentSymbol(c, k.name(), CLASS, collapse(text, k.header(), k.name().text()), k.span(),
                            children));
                }
                case Equate e -> symbols.add(documentSymbol(c, e.name(), CONSTANT, collapse(text, e.span(), e.name().text()),
                        e.span(), List.of()));
                case Definition.Directive x -> {
                    // not a symbol
                }
            }
        }
        return symbols;
    }

    private Map<String, Object> routineSymbol(Context c, SourceText text, Definition.Routine r, int kind) {
        return documentSymbol(c, r.name(), kind, collapse(text, r.header(), r.name().text()), r.span(), List.of());
    }

    private static Map<String, Object> documentSymbol(Context c, Name name, int kind, String detail, Span span,
            List<Object> children) {
        Span range = span.to(name.span());
        return Json.object("name", c.analysis().parse().source().slice(name.span()), "detail", detail, "kind", kind,
                "range", c.lines().range(range.start(), range.end()),
                "selectionRange", c.lines().range(name.span().start(), name.span().end()),
                "children", children.isEmpty() ? null : children);
    }

    /**
     * The text of a range on one line: comments removed and runs of blanks and line breaks
     * collapsed to one space. If {@code name} is given, a leading {@code name =} is left out.
     */
    static String collapse(SourceText text, Span span, String name) {
        int end = Math.min(span.end(), text.length());
        String s = text.text().substring(Math.min(span.start(), end), end);
        s = s.replaceAll("%[^\n]*", "").replaceAll("\\s+", " ").trim();
        if (name != null && s.toLowerCase(java.util.Locale.ROOT).startsWith(name)) {
            String rest = s.substring(name.length()).trim();
            if (rest.startsWith("=")) {
                return rest.substring(1).trim();
            }
        }
        return s;
    }

    // ---------------------------------------------------------------- targets

    /**
     * What is at an offset: a symbol, an operation, a type, or only the type of an expression.
     *
     * @param symbol the symbol, or {@code null}
     * @param op     the operation as it is used here, or {@code null}
     * @param span   the range of the thing at the offset
     * @param type   the type of the expression or type specification, or {@code null}
     */
    record Target(Symbol symbol, OpRef op, Span span, Type type) {
        Symbol routineOrSymbol() {
            return symbol != null ? symbol : op != null ? op.routine() : null;
        }
    }

    static Target target(Analysis a, int offset) {
        List<Node> path = NodeFinder.path(a.parse().unit(), offset);
        for (int i = path.size() - 1; i >= 0; i--) {
            Node n = path.get(i);
            Node parent = i > 0 ? path.get(i - 1) : null;
            switch (n) {
                case Name name -> {
                    Symbol s = a.symbol(name);
                    if (s != null) {
                        return new Target(s, parent instanceof Expr.Op op ? routineRef(a, op) : null, name.span(),
                                parent instanceof Expr e ? valueType(a, e) : null);
                    }
                    if (parent instanceof Expr.Op op) {
                        OpRef ref = routineRef(a, op);
                        return ref == null ? null : new Target(ref.routine(), ref, name.span(), null);
                    }
                    if (parent instanceof Expr.Get g && g.selector() == name) {
                        OpRef ref = a.operation(g);
                        return new Target(null, ref, name.span(), valueType(a, g));
                    }
                    if (parent instanceof Stmt.SugarAssign sa) {
                        OpRef ref = a.operation(sa);
                        return ref == null ? null : new Target(null, ref, name.span(), null);
                    }
                    if (parent instanceof TypeSpec) {
                        continue;
                    }
                    return null;
                }
                case Expr.Binary b when b.opSpan().start() <= offset && offset <= b.opSpan().end() -> {
                    OpRef ref = a.operation(b);
                    return ref == null ? null : new Target(null, ref, b.opSpan(), valueType(a, b));
                }
                case Expr.Not x when offset <= x.span().start() + 1 -> {
                    return operator(a, x, new Span(x.span().start(), x.span().start() + 1));
                }
                case Expr.Minus x when offset <= x.span().start() + 1 -> {
                    return operator(a, x, new Span(x.span().start(), x.span().start() + 1));
                }
                case Expr.Fetch f -> {
                    return operator(a, f, f.span());
                }
                case Expr.BracketRef br when a.object(br) != null -> {
                    return operator(a, br, br.span());
                }
                case Stmt.SugarAssign sa -> {
                    OpRef ref = a.operation(sa);
                    return ref == null ? null : new Target(null, ref, sa.span(), null);
                }
                case TypeSpec ts -> {
                    Type t = a.type(ts);
                    if (t == null) {
                        continue;
                    }
                    Symbol s = t instanceof Type.ClusterType ct ? ct.cluster() : null;
                    return new Target(s, null, ts.span(), t);
                }
                case Expr e -> {
                    Type t = valueType(a, e);
                    if (t != null) {
                        return new Target(null, null, e.span(), t);
                    }
                }
                default -> {
                    if (n instanceof Stmt || n instanceof Definition) {
                        return null;
                    }
                }
            }
        }
        return null;
    }

    private static Target operator(Analysis a, Expr e, Span span) {
        OpRef ref = a.operation(e);
        return ref == null ? null : new Target(null, ref, span, valueType(a, e));
    }

    private static OpRef routineRef(Analysis a, Expr.Op op) {
        return a.denotation(op) instanceof Den.Routine r ? r.ref() : null;
    }

    /** The type of the value of an expression, or {@code null}. */
    static Type valueType(Analysis a, Expr e) {
        return switch (a.denotation(e)) {
            case Den.Value v -> v.type();
            case Den.Var v -> v.variable().type();
            case Den.ParamValue p -> p.param().type();
            case Den.Routine r -> r.ref().type();
            case null, default -> null;
        };
    }

    // ---------------------------------------------------------------- declarations

    /** A declaration: the name that declares a symbol and the source text it is in. */
    record Declaration(SourceText text, Name name) {
    }

    Declaration declaration(Context c, Symbol s) {
        Name name = s.declaration();
        if (name == null) {
            return null;
        }
        if (s instanceof Symbol.Constant k && k.source() != null) {
            return new Declaration(k.source(), name);
        }
        List<Analysis> candidates = new ArrayList<>(c.units());
        candidates.addAll(libraryAnalyses());
        for (Analysis a : candidates) {
            if (a.symbol(name) == s) {
                SourceText text = textOfName(a, name);
                return new Declaration(text, name);
            }
        }
        return null;
    }

    /** The source text a name of an analysis was parsed from: the unit's own text or an include file. */
    private static SourceText textOfName(Analysis a, Name name) {
        for (ParseResult include : a.includes()) {
            if (contains(include.unit(), name)) {
                return include.source();
            }
        }
        return a.parse().source();
    }

    private static boolean contains(Node root, Node wanted) {
        boolean[] found = { false };
        Walker.walk(root, n -> found[0] |= n == wanted);
        return found[0];
    }

    // ---------------------------------------------------------------- hover

    private Object hover(Context c, int offset) {
        Target t = target(c.analysis(), offset);
        if (t == null) {
            return null;
        }
        StringBuilder b = new StringBuilder();
        Symbol s = t.routineOrSymbol();
        String code = s != null ? describe(c, s) : null;
        if (t.op() != null && (s == null || t.op().owner() != null || !t.op().typeArgs().isEmpty())) {
            String used = t.op() + ": " + t.op().type();
            code = code == null ? used : code + "\n" + used;
        }
        if (code == null && t.type() != null) {
            code = t.type().toString();
        }
        if (code == null) {
            return null;
        }
        b.append("```clu\n").append(code).append("\n```");
        if (s != null) {
            String kind = kindOf(s);
            if (kind != null) {
                b.append("\n\n").append(kind);
            }
            Declaration d = declaration(c, s);
            if (d != null) {
                String doc = comments(d.text(), d.name().span().start());
                if (!doc.isEmpty()) {
                    b.append("\n\n").append(doc);
                }
            }
        }
        return Json.object("contents", Json.object("kind", "markdown", "value", b.toString()),
                "range", c.lines().range(t.span().start(), t.span().end()));
    }

    /** The doc comment of a symbol: the comment lines above its declaration, as Markdown; empty if none. */
    String documentation(Context c, Symbol s) {
        Declaration d = declaration(c, s);
        return d == null ? "" : comments(d.text(), d.name().span().start());
    }

    /** The code that describes a symbol: a declaration, a heading or an equate. */
    String describe(Context c, Symbol s) {
        Declaration d = declaration(c, s);
        return switch (s) {
            case Symbol.Variable v -> v.name() + ": " + v.type();
            case Symbol.Param p -> p.name() + ": " + p.type();
            case Symbol.Routine r -> {
                String prefix = r.owner() != null ? r.owner().typeName() + "$" : "";
                String heading = d != null ? collapse(d.text(), r.node().header(), r.name()) : null;
                yield heading != null ? prefix + r.name() + " = " + heading
                        : prefix + r.name() + ": " + r.signature();
            }
            case Symbol.Cluster k -> {
                String heading = d != null ? collapse(d.text(), k.node().header(), k.name()) : "cluster";
                yield k.typeName() + " = " + heading;
            }
            case Symbol.Constant k -> {
                String text = d != null ? collapse(d.text(), k.node().span(), null) : k.name();
                yield text;
            }
        };
    }

    private static String kindOf(Symbol s) {
        return switch (s) {
            case Symbol.Variable v -> v.kind();
            case Symbol.Param p -> p.owner() != null ? "parameter of " + p.owner().name() : "parameter";
            case Symbol.Routine r -> r.owner() != null ? "operation of " + r.owner().typeName() : null;
            case Symbol.Cluster k -> k.isLibrary() ? "library type" : null;
            case Symbol.Constant k -> "equate";
        };
    }

    /**
     * The comment lines directly above the line of an offset, without their {@code %}, as
     * paragraphs of Markdown; empty if there are none.
     */
    static String comments(SourceText text, int offset) {
        String t = text.text();
        int lineStart = t.lastIndexOf('\n', Math.max(0, Math.min(offset, t.length()) - 1)) + 1;
        List<String> lines = new ArrayList<>();
        int end = lineStart - 1;
        while (end > 0) {
            int start = t.lastIndexOf('\n', end - 1) + 1;
            String line = t.substring(start, end).strip();
            if (!line.startsWith("%")) {
                break;
            }
            lines.add(0, line.replaceFirst("^%+\\s?", ""));
            end = start - 1;
        }
        return String.join("\n", lines).strip();
    }

    // ---------------------------------------------------------------- definition

    private Object definition(Context c, int offset) {
        Target t = target(c.analysis(), offset);
        Symbol s = t == null ? null : t.routineOrSymbol();
        if (s == null) {
            return null;
        }
        Declaration d = declaration(c, s);
        return d == null ? null : location(c, d.text(), d.name().span());
    }

    // ---------------------------------------------------------------- type definition

    /**
     * The declarations of the type at an offset: of the program's own clusters and type
     * parameters in it (the outer type first, then the types inside it), and of the equates
     * that name a selector type in it; failing those, the outer type, which may be a built-in
     * one. {@code null} where there is no type, or for a routine.
     */
    private Object typeDefinition(Context c, int offset) {
        Analysis a = c.analysis();
        Target t = target(a, offset);
        if (t == null || t.symbol() instanceof Symbol.Routine) {
            return null;
        }
        Type type = t.type();
        if (type == null && t.symbol() != null) {
            type = switch (t.symbol()) {
                case Symbol.Variable v -> v.type();
                case Symbol.Param p -> p.isType() ? new Type.ParamType(p) : p.type();
                case Symbol.Constant k -> constantType(c, k);
                case Symbol.Cluster k -> new Type.ClusterType(k, List.of());
                default -> null;
            };
        }
        if (type == Type.CVT) {
            return repOf(c, a, offset);
        }
        if (type == null || type instanceof Type.Special) {
            return null;
        }
        Map<String, Map<String, Object>> found = new LinkedHashMap<>();
        typeLocations(c, type, found, 0);
        if (found.isEmpty() && type instanceof Type.ClusterType ct) {
            Declaration d = declaration(c, ct.cluster());
            if (d != null) {
                Map<String, Object> l = location(c, d.text(), d.name().span());
                found.put(Json.write(l), l);
            }
        }
        return found.isEmpty() ? null : new ArrayList<>(found.values());
    }

    /** The type an equate names, or the type of its value. */
    private static Type constantType(Context c, Symbol.Constant k) {
        if (k.node().value() == null) {
            return null;
        }
        for (Analysis u : c.units()) {
            switch (u.denotation(k.node().value())) {
                case Den.TypeDen d -> {
                    return d.type();
                }
                case Den.Value v -> {
                    return v.type();
                }
                case null, default -> {
                }
            }
        }
        return null;
    }

    /** For {@code cvt}: the {@code rep} equate of the cluster around the offset. */
    private Object repOf(Context c, Analysis a, int offset) {
        for (Node n : NodeFinder.path(a.parse().unit(), offset)) {
            if (n instanceof Definition.Cluster k) {
                for (Equate e : k.equates()) {
                    if (e.name().text().equals("rep")) {
                        return List.of(location(c, textOfName(a, e.name()), e.name().span()));
                    }
                }
            }
        }
        return null;
    }

    private void typeLocations(Context c, Type type, Map<String, Map<String, Object>> found, int depth) {
        if (depth > 16) {
            return;
        }
        switch (type) {
            case Type.ClusterType ct -> {
                Declaration d = declaration(c, ct.cluster());
                if (d != null && !isBuiltin(d)) {
                    add(found, location(c, d.text(), d.name().span()));
                }
                for (Object arg : ct.args()) {
                    if (arg instanceof Type inner) {
                        typeLocations(c, inner, found, depth + 1);
                    }
                }
            }
            case Type.ParamType p -> {
                Declaration d = declaration(c, p.param());
                if (d != null) {
                    add(found, location(c, d.text(), d.name().span()));
                }
            }
            case Type.SelectorType st -> {
                for (Analysis u : c.units()) {
                    List<ParseResult> parses = new ArrayList<>(List.of(u.parse()));
                    parses.addAll(u.includes());
                    for (ParseResult p : parses) {
                        Walker.walk(p.unit(), n -> {
                            if (n instanceof Equate e && e.value() != null
                                    && u.denotation(e.value()) instanceof Den.TypeDen d && st.equals(d.type())) {
                                add(found, location(c, p.source(), e.name().span()));
                            }
                        });
                    }
                }
                for (Type.Field f : st.fields()) {
                    typeLocations(c, f.type(), found, depth + 1);
                }
            }
            case Type.ApplyType at -> {
                for (Type inner : at.args()) {
                    typeLocations(c, inner, found, depth + 1);
                }
                for (Type inner : at.results()) {
                    typeLocations(c, inner, found, depth + 1);
                }
            }
            default -> {
            }
        }
    }

    private static void add(Map<String, Map<String, Object>> found, Map<String, Object> location) {
        found.putIfAbsent(Json.write(location), location);
    }

    /** Whether a declaration is one of the built-in types or procedures ({@code builtin.spc}). */
    static boolean isBuiltin(Declaration d) {
        return d.text().name().equals("builtin.spc") && isLibraryText(d.text());
    }

    // ---------------------------------------------------------------- references

    /**
     * A use of a symbol: where it is, whether it gives the symbol a value, and whether it is a
     * piece of sugar (an operator or selector) instead of the symbol's name.
     */
    record Use(SourceText text, Span span, boolean write, boolean sugar) {
    }

    List<Use> uses(Analysis a, Symbol s, boolean declaration) {
        List<Use> uses = new ArrayList<>();
        Set<Name> writes = Collections.newSetFromMap(new IdentityHashMap<>());
        Walker.walk(a.parse().unit(), n -> {
            if (n instanceof Stmt.Assign as) {
                writes.addAll(as.targets());
            } else if (n instanceof Stmt.For f) {
                writes.addAll(f.targets());
            }
        });
        for (Map.Entry<Name, Symbol> e : a.names().entrySet()) {
            if (e.getValue() != s) {
                continue;
            }
            Name n = e.getKey();
            boolean isDeclaration = n == s.declaration();
            if (isDeclaration && !declaration) {
                continue;
            }
            uses.add(new Use(textOfName(a, n), n.span(), isDeclaration || writes.contains(n), false));
        }
        if (s instanceof Symbol.Routine) {
            for (Map.Entry<Node, OpRef> e : a.operations().entrySet()) {
                if (e.getValue().routine() == s) {
                    uses.add(new Use(a.parse().source(), operatorSpan(e.getKey()), false, true));
                }
            }
        }
        return uses;
    }

    /** The range of an operator or other sugar that stands for an operation. */
    static Span operatorSpan(Node n) {
        return switch (n) {
            case Expr.Binary b -> b.opSpan();
            case Expr.Not x -> new Span(x.span().start(), x.span().start() + 1);
            case Expr.Minus x -> new Span(x.span().start(), x.span().start() + 1);
            case Expr.Get g -> g.selector().span();
            case Stmt.SugarAssign sa when sa.target() instanceof Expr.Get g -> g.selector().span();
            case Stmt.SugarAssign sa -> sa.target().span();
            default -> n.span();
        };
    }

    private Object references(Context c, int offset, boolean declaration) {
        Labels.Occurrence label = Labels.at(c.analysis(), offset);
        if (label != null) {
            return labelReferences(c, label, declaration);
        }
        Target t = target(c.analysis(), offset);
        Symbol s = t == null ? null : t.routineOrSymbol();
        if (s == null) {
            return List.of();
        }
        Map<String, Object> seen = new LinkedHashMap<>();
        for (Analysis a : c.units()) {
            for (Use u : uses(a, s, declaration)) {
                Map<String, Object> loc = location(c, u.text(), u.span());
                seen.putIfAbsent(Json.write(loc), loc);
            }
        }
        if (declaration) {
            Declaration d = declaration(c, s);
            if (d != null) {
                Map<String, Object> loc = location(c, d.text(), d.name().span());
                seen.putIfAbsent(Json.write(loc), loc);
            }
        }
        return new ArrayList<>(seen.values());
    }

    private Object highlight(Context c, int offset) {
        Labels.Occurrence label = Labels.at(c.analysis(), offset);
        if (label != null) {
            return labelHighlights(c, label);
        }
        Target t = target(c.analysis(), offset);
        Symbol s = t == null ? null : t.routineOrSymbol();
        if (s == null) {
            return List.of();
        }
        SourceText text = c.analysis().parse().source();
        Set<String> seen = new LinkedHashSet<>();
        List<Object> highlights = new ArrayList<>();
        for (Use u : uses(c.analysis(), s, true)) {
            if (u.text() != text || !seen.add(u.span().start() + ":" + u.span().end())) {
                continue;
            }
            highlights.add(Json.object("range", c.lines().range(u.span().start(), u.span().end()),
                    "kind", u.write() ? WRITE : READ));
        }
        return highlights;
    }

    // ---------------------------------------------------------------- fields, tags and exceptions

    /**
     * The references of a field, tag or exception name: the occurrences in every unit of the
     * program that belong together with it, and the headings in the bundled library of the
     * routines whose exception it is.
     */
    private Object labelReferences(Context c, Labels.Occurrence label, boolean declaration) {
        List<Labels.Occurrence> found = new ArrayList<>();
        for (Analysis a : c.units()) {
            found.addAll(Labels.matching(a, label));
        }
        Set<String> modules = Labels.modules(label);
        if (!modules.isEmpty()) {
            for (Analysis a : libraryAnalyses()) {
                if (a.routines().stream().anyMatch(r -> modules.contains(r.name()))
                        || a.clusters().stream().anyMatch(k -> modules.contains(k.name()))) {
                    found.addAll(Labels.matching(a, label));
                }
            }
        }
        Map<String, Object> seen = new LinkedHashMap<>();
        for (Labels.Occurrence o : found) {
            if (o.declaration() && !declaration) {
                continue;
            }
            Map<String, Object> loc = location(c, o.text(), o.span());
            seen.putIfAbsent(Json.write(loc), loc);
        }
        return new ArrayList<>(seen.values());
    }

    private Object labelHighlights(Context c, Labels.Occurrence label) {
        SourceText text = c.analysis().parse().source();
        Set<String> seen = new LinkedHashSet<>();
        List<Object> highlights = new ArrayList<>();
        for (Labels.Occurrence o : Labels.matching(c.analysis(), label)) {
            if (o.text() != text || !seen.add(o.span().start() + ":" + o.span().end())) {
                continue;
            }
            highlights.add(Json.object("range", c.lines().range(o.span().start(), o.span().end()),
                    "kind", o.write() ? WRITE : READ));
        }
        return highlights;
    }
}
