package org.clu.lsp;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.clu.ast.Definition;
import org.clu.ast.Equate;
import org.clu.ast.Expr;
import org.clu.ast.Name;
import org.clu.ast.Node;
import org.clu.ast.NodeFinder;
import org.clu.ast.Stmt;
import org.clu.ast.TypeSpec;
import org.clu.ast.Walker;
import org.clu.sema.Analysis;
import org.clu.sema.Symbol;
import org.clu.sema.Type;

/**
 * Completion: what can be written at the cursor.
 *
 * <p>Text that is being typed, such as {@code x.} or {@code int$}, does not parse to anything
 * useful. So the text is analyzed again with a marker, an identifier, inserted at the cursor:
 * {@code x.marker} and {@code int$marker} parse. Where the marker ends up in the syntax tree tells
 * what to propose: the operations of a type after {@code $}, the fields of a record after
 * {@code .}, the visible names and the reserved words elsewhere. The client filters the proposals
 * by what has been typed of the word.
 */
final class Completion {

    /** The identifier inserted at the cursor. */
    static final String MARKER = "clu_completion_marker_";

    // Completion item kinds of the protocol.
    static final int METHOD = 2;
    static final int FUNCTION = 3;
    static final int FIELD = 5;
    static final int VARIABLE = 6;
    static final int CLASS = 7;
    static final int KEYWORD = 14;
    static final int CONSTANT = 21;
    static final int TYPE_PARAMETER = 25;

    /** Reserved words that can start a statement or continue one. */
    private static final List<String> STATEMENT_WORDS = List.of("if", "then", "elseif", "else", "for", "in", "do",
            "while", "tagcase", "tag", "others", "begin", "end", "return", "yield", "signal", "exit", "break",
            "continue", "except", "when", "resignal", "own");
    /** Reserved words that can stand in an expression or a type. */
    static final List<String> EXPRESSION_WORDS = List.of("true", "false", "nil", "up", "down", "force",
            "cand", "cor", "cvt", "int", "bool", "char", "real", "string", "null", "any", "type", "array",
            "sequence", "record", "struct", "oneof", "variant", "proctype", "itertype", "returns", "yields",
            "signals");
    /** Reserved words of the headings of modules. */
    private static final List<String> MODULE_WORDS = List.of("proc", "iter", "cluster", "is", "rep", "where",
            "has", "returns", "yields", "signals", "end");

    private final Workspace workspace;
    private final Features features;

    Completion(Workspace workspace, Features features) {
        this.workspace = workspace;
        this.features = features;
    }

    /** The completion list at an offset of an open document. */
    Object complete(String uri, int offset) {
        Documents.Document d = workspace.documents().get(uri);
        if (d == null) {
            return List.of();
        }
        String text = d.text();
        offset = Math.max(0, Math.min(offset, text.length()));
        if (inCommentOrLiteral(text, offset)) {
            return List.of();
        }
        String variant = text.substring(0, offset) + MARKER + text.substring(offset);
        Workspace.Result r = workspace.analyzeVariant(uri, variant);
        if (r == null) {
            return List.of();
        }
        Analysis a = r.main();
        Features.Context c = new Features.Context(uri, a, r.program().units(), null, r);
        List<Node> path = pathToMarker(a);
        Items items = new Items(c);
        if (path == null) {
            // The marker is not in the tree: the parser dropped the text around it.
            path = NodeFinder.path(a.parse().unit(), offset);
            names(items, a, path, offset, c);
            keywords(items, STATEMENT_WORDS, EXPRESSION_WORDS, MODULE_WORDS);
            return items.list();
        }
        Name name = (Name) path.get(path.size() - 1);
        Node parent = path.size() > 1 ? path.get(path.size() - 2) : null;
        Node grand = path.size() > 2 ? path.get(path.size() - 3) : null;
        switch (parent) {
            case Expr.Op op when op.name() == name -> items.add(operations(a.type(op.type()), path));
            case Expr.Get g when g.selector() == name -> items.add(fields(Features.valueType(a, g.object()), path));
            case Expr.Field f when grand instanceof Expr.RecordCons rc -> items.add(recordFields(a.type(rc.type())));
            case Stmt.TagArm arm when arm.tags().contains(name) && grand instanceof Stmt.TagCase tc ->
                    items.add(recordFields(Features.valueType(a, tc.subject())));
            case Stmt.Decl x -> {
                // a new name
            }
            case Equate x when x.name() == name -> {
                // the name of an equate
            }
            case Definition x -> {
                // the name of a module
            }
            case TypeSpec.FieldSpec x -> {
                // a field name
            }
            case TypeSpec.ExceptionSpec x -> {
                // a signal name
            }
            case Stmt.Signal x -> {
            }
            case Stmt.Exit x -> {
            }
            case Stmt.Handler x -> {
            }
            case Stmt.Resignal x -> {
            }
            case Equate.OperName x -> {
            }
            case null, default -> {
                names(items, a, path, offset, c);
                boolean inRoutine = path.stream().anyMatch(n -> n instanceof Definition.Routine);
                if (!inRoutine) {
                    keywords(items, MODULE_WORDS, EXPRESSION_WORDS);
                } else if (startsStatement(path, name)) {
                    keywords(items, STATEMENT_WORDS, EXPRESSION_WORDS);
                } else {
                    keywords(items, EXPRESSION_WORDS);
                }
            }
        }
        return items.list();
    }

    // ---------------------------------------------------------------- where the cursor is

    /** Whether an offset is inside a comment, a string literal or a character literal. */
    static boolean inCommentOrLiteral(String text, int offset) {
        int lineStart = text.lastIndexOf('\n', Math.max(0, offset - 1)) + 1;
        if (offset == 0) {
            lineStart = 0;
        }
        char quote = 0;
        for (int i = lineStart; i < offset; i++) {
            char ch = text.charAt(i);
            if (quote != 0) {
                if (ch == '\\') {
                    i++;
                } else if (ch == quote) {
                    quote = 0;
                }
            } else if (ch == '"' || ch == '\'') {
                quote = ch;
            } else if (ch == '%') {
                return true;
            }
        }
        return quote != 0;
    }

    /** The path from the unit down to the name that holds the marker, or {@code null}. */
    private static List<Node> pathToMarker(Analysis a) {
        List<Node> path = new ArrayList<>();
        return find(a.parse().unit(), path) ? path : null;
    }

    static boolean find(Node n, List<Node> path) {
        path.add(n);
        if (n instanceof Name name && name.text().contains(MARKER)) {
            return true;
        }
        if (n.span().length() > 0 || n instanceof Name) {
            for (Node child : Walker.children(n)) {
                if (find(child, path)) {
                    return true;
                }
            }
        }
        path.remove(path.size() - 1);
        return false;
    }

    /** Whether a name is the first thing of the innermost statement around it. */
    private static boolean startsStatement(List<Node> path, Name name) {
        for (int i = path.size() - 1; i >= 0; i--) {
            if (path.get(i) instanceof Stmt s) {
                return s.span().start() == name.span().start();
            }
            if (path.get(i) instanceof Definition) {
                return true;
            }
        }
        return true;
    }

    // ---------------------------------------------------------------- proposals

    private void names(Items items, Analysis a, List<Node> path, int offset, Features.Context c) {
        for (Scopes.Visible v : Scopes.visible(a, path, offset, c.units())) {
            if (v.name().contains(MARKER)) {
                continue;
            }
            items.add(v.name(), kind(v.symbol()), v.symbol(), v.rank().ordinal());
        }
    }

    private static void keywords(Items items, List<?>... lists) {
        for (List<?> list : lists) {
            for (Object w : list) {
                items.add((String) w, KEYWORD, null, 9);
            }
        }
    }

    /**
     * A proposal for an operation or a field: its symbol if it has one, else the text of its
     * type ({@code null} if unknown).
     */
    record Member(String name, int kind, Symbol symbol, String detail) {
    }

    /**
     * The operations of a type, after {@code type$}.
     *
     * @param path the nodes around the place, from the unit down: inside a cluster, its
     *             operations that are not exported are proposed too
     */
    static List<Member> operations(Type t, List<Node> path) {
        List<Member> list = new ArrayList<>();
        switch (t) {
            case Type.ClusterType ct -> {
                boolean inside = path.contains(ct.cluster().node());
                for (Symbol.Routine r : ct.cluster().routines().values()) {
                    if (inside || ct.cluster().exports(r.name()) || ct.cluster().isLibrary()) {
                        list.add(new Member(r.name(), METHOD, r, null));
                    }
                }
            }
            case Type.SelectorType st -> {
                for (String[] op : selectorOperations(st)) {
                    list.add(new Member(op[0], METHOD, null, op[1]));
                }
            }
            case Type.ApplyType at -> {
                for (String op : List.of("equal", "similar", "copy")) {
                    list.add(new Member(op, METHOD, null, null));
                }
            }
            case Type.ParamType pt -> {
                for (Map.Entry<String, String> e : required(pt.param(), path).entrySet()) {
                    list.add(new Member(e.getKey(), METHOD, null, e.getValue()));
                }
            }
            case null, default -> {
            }
        }
        return list;
    }

    /** The fields of a value, after {@code value.}: the names {@code f} of its operations {@code get_f}. */
    static List<Member> fields(Type t, List<Node> path) {
        List<Member> list = new ArrayList<>();
        switch (t) {
            case Type.SelectorType st when !st.isTagged() -> {
                for (Type.Field f : st.fields()) {
                    list.add(new Member(f.name(), FIELD, null, f.name() + ": " + f.type()));
                }
            }
            case Type.ClusterType ct -> {
                boolean inside = path.contains(ct.cluster().node());
                for (Symbol.Routine r : ct.cluster().routines().values()) {
                    if (r.name().startsWith("get_") && r.name().length() > 4
                            && (inside || ct.cluster().exports(r.name()) || ct.cluster().isLibrary())) {
                        list.add(new Member(r.name().substring(4), FIELD, r, null));
                    }
                }
            }
            case Type.ParamType pt -> {
                for (Map.Entry<String, String> e : required(pt.param(), path).entrySet()) {
                    if (e.getKey().startsWith("get_") && e.getKey().length() > 4) {
                        list.add(new Member(e.getKey().substring(4), FIELD, null, e.getValue()));
                    }
                }
            }
            case null, default -> {
            }
        }
        return list;
    }

    /** The field names of a selector type: in a constructor, or the tags of a {@code tagcase} arm. */
    static List<Member> recordFields(Type t) {
        List<Member> list = new ArrayList<>();
        if (t instanceof Type.SelectorType st) {
            for (Type.Field f : st.fields()) {
                list.add(new Member(f.name(), FIELD, null, f.name() + ": " + f.type()));
            }
        }
        return list;
    }

    /** The operations of a selector type, with their types: name and detail. */
    static List<String[]> selectorOperations(Type.SelectorType t) {
        List<String[]> ops = new ArrayList<>();
        String self = t.toString();
        ops.add(new String[] { "equal", "proctype (" + self + ", " + self + ") returns (bool)" });
        ops.add(new String[] { "similar", "proctype (" + self + ", " + self + ") returns (bool)" });
        ops.add(new String[] { "copy", "proctype (" + self + ") returns (" + self + ")" });
        if (t.isMutable()) {
            ops.add(new String[] { "similar1", "proctype (" + self + ", " + self + ") returns (bool)" });
            ops.add(new String[] { "copy1", "proctype (" + self + ") returns (" + self + ")" });
        }
        String struct = new Type.SelectorType(TypeSpec.SelectorKind.STRUCT, t.fields()).toString();
        String record = new Type.SelectorType(TypeSpec.SelectorKind.RECORD, t.fields()).toString();
        String oneof = new Type.SelectorType(TypeSpec.SelectorKind.ONEOF, t.fields()).toString();
        String variant = new Type.SelectorType(TypeSpec.SelectorKind.VARIANT, t.fields()).toString();
        switch (t.kind()) {
            case RECORD -> {
                ops.add(new String[] { "r_gets_r", "proctype (" + self + ", " + self + ")" });
                ops.add(new String[] { "r_gets_s", "proctype (" + self + ", " + struct + ")" });
                for (Type.Field f : t.fields()) {
                    ops.add(new String[] { "get_" + f.name(), "proctype (" + self + ") returns (" + f.type() + ")" });
                    ops.add(new String[] { "set_" + f.name(), "proctype (" + self + ", " + f.type() + ")" });
                }
            }
            case STRUCT -> {
                ops.add(new String[] { "s2r", "proctype (" + self + ") returns (" + record + ")" });
                ops.add(new String[] { "r2s", "proctype (" + record + ") returns (" + self + ")" });
                for (Type.Field f : t.fields()) {
                    ops.add(new String[] { "get_" + f.name(), "proctype (" + self + ") returns (" + f.type() + ")" });
                    ops.add(new String[] { "replace_" + f.name(),
                            "proctype (" + self + ", " + f.type() + ") returns (" + self + ")" });
                }
            }
            case ONEOF, VARIANT -> {
                boolean isVariant = t.kind() == TypeSpec.SelectorKind.VARIANT;
                if (isVariant) {
                    ops.add(new String[] { "v_gets_v", "proctype (" + self + ", " + self + ")" });
                } else {
                    ops.add(new String[] { "o2v", "proctype (" + self + ") returns (" + variant + ")" });
                    ops.add(new String[] { "v2o", "proctype (" + variant + ") returns (" + self + ")" });
                }
                for (Type.Field f : t.fields()) {
                    ops.add(new String[] { "make_" + f.name(), "proctype (" + f.type() + ") returns (" + self + ")" });
                    ops.add(new String[] { "is_" + f.name(), "proctype (" + self + ") returns (bool)" });
                    ops.add(new String[] { "value_" + f.name(),
                            "proctype (" + self + ") returns (" + f.type() + ") signals (wrong_tag)" });
                    if (isVariant) {
                        ops.add(new String[] { "change_" + f.name(), "proctype (" + self + ", " + f.type() + ")" });
                    }
                }
            }
        }
        return ops;
    }

    /**
     * The operations a type parameter is required to have by the {@code where} clauses of the
     * modules around the place: name and the text of its type.
     */
    private static Map<String, String> required(Symbol.Param p, List<Node> path) {
        Map<String, String> ops = new LinkedHashMap<>();
        for (Node n : path) {
            List<Equate.Restriction> where = switch (n) {
                case Definition.Routine r -> r.where();
                case Definition.Cluster k -> k.where();
                default -> List.of();
            };
            for (Equate.Restriction restriction : where) {
                List<Equate.OperDecl> decls = switch (restriction) {
                    case Equate.Has h when h.parameter().text().equals(p.name()) -> h.operations();
                    case Equate.In in when in.parameter().text().equals(p.name()) && in.typeSet() != null ->
                            in.typeSet().operations();
                    default -> List.of();
                };
                for (Equate.OperDecl d : decls) {
                    for (Equate.OperName name : d.names()) {
                        ops.putIfAbsent(name.name().text(), null);
                    }
                }
            }
        }
        return ops;
    }

    static int kind(Symbol s) {
        return switch (s) {
            case Symbol.Variable v -> VARIABLE;
            case Symbol.Param p -> p.isType() ? TYPE_PARAMETER : VARIABLE;
            case Symbol.Routine r -> r.owner() != null ? METHOD : FUNCTION;
            case Symbol.Cluster k -> CLASS;
            case Symbol.Constant k -> CONSTANT;
        };
    }

    /** The proposals, one for each label; the first one for a label wins. */
    private final class Items {
        private final Features.Context c;
        private final Map<String, Map<String, Object>> byLabel = new LinkedHashMap<>();

        Items(Features.Context c) {
            this.c = c;
        }

        void add(String label, int kind, Symbol s, int rank) {
            if (byLabel.containsKey(label)) {
                return;
            }
            Map<String, Object> item = item(label, kind, rank);
            if (s != null) {
                String detail = features.describe(c, s);
                if (detail != null) {
                    item.put("detail", detail);
                }
                String doc = features.documentation(c, s);
                if (!doc.isEmpty()) {
                    item.put("documentation", Json.object("kind", "markdown", "value", doc));
                }
            }
            byLabel.put(label, item);
        }

        void add(List<Member> members) {
            for (Member m : members) {
                if (m.symbol() != null) {
                    add(m.name(), m.kind(), m.symbol(), 0);
                } else {
                    addText(m.name(), m.kind(), m.detail(), 0);
                }
            }
        }

        void addText(String label, int kind, String detail, int rank) {
            if (byLabel.containsKey(label)) {
                return;
            }
            Map<String, Object> item = item(label, kind, rank);
            if (detail != null) {
                item.put("detail", detail);
            }
            byLabel.put(label, item);
        }

        private static Map<String, Object> item(String label, int kind, int rank) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("label", label);
            item.put("kind", kind);
            item.put("sortText", rank + label);
            return item;
        }

        List<Object> list() {
            return new ArrayList<>(byLabel.values());
        }
    }
}
