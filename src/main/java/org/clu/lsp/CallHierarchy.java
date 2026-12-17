package org.clu.lsp;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.clu.ast.Definition;
import org.clu.ast.Equate;
import org.clu.ast.Name;
import org.clu.ast.Node;
import org.clu.ast.Walker;
import org.clu.parse.ParseResult;
import org.clu.sema.Analysis;
import org.clu.sema.OpRef;
import org.clu.sema.Symbol;
import org.clu.source.SourceText;
import org.clu.source.Span;

/**
 * The call hierarchy: the callers of a routine (incoming calls) and the routines it calls
 * (outgoing calls).
 *
 * <p>A call is a use of a routine as the checker records it: its name, {@code T$op}, or an
 * operator or selector that stands for an operation of a cluster. A routine passed as a value
 * counts as a call too. Calls through procedure variables and through the operations of type
 * parameters have no known routine and are not shown. Outgoing calls leave out the routines of
 * the built-in types ({@code builtin.spc}), which would bury the others.
 *
 * <p>Callers are looked for in every unit of the program. If the routine is declared in a
 * library unit of the workspace folder, they are also looked for in the other programs of the
 * folder that use that unit. A use outside any routine, in an equate or {@code own} declaration
 * of a cluster, is a call from the cluster; one in an equate outside clusters is a call from the
 * equate, such as a table of routines.
 *
 * <p>An item carries the place of its declaration and the URI of the document the hierarchy was
 * asked for ({@code data}); the follow-up requests find the routine again by these.
 */
final class CallHierarchy {

    // Symbol kinds of the protocol.
    private static final int CLASS = 5;
    private static final int METHOD = 6;
    private static final int FUNCTION = 12;
    private static final int CONSTANT = 14;

    /** The longest detail of an equate; a longer one is cut. */
    private static final int DETAIL = 60;

    /** The specification of the built-in types. */
    private static final String BUILTIN = "builtin.spc";

    private final Workspace workspace;
    private final Features features;
    private final Rename rename;

    CallHierarchy(Workspace workspace, Features features, Rename rename) {
        this.workspace = workspace;
        this.features = features;
        this.rename = rename;
    }

    /** A routine, cluster or equate and the analysis whose names declare it. */
    private record Found(Symbol symbol, Analysis analysis) {
    }

    /** An item resolved again: the context it was made in and its routine. */
    private record Resolved(Features.Context context, Found found) {
    }

    /** The calls from one caller or to one callee: the item and the ranges by offset. */
    private record Calls(Map<String, Object> item, String uri, int offset, TreeMap<Integer, Object> ranges) {
    }

    // ---------------------------------------------------------------- prepare

    /** The item of the routine at an offset, or of the innermost routine around it. */
    Object prepare(Features.Context c, int offset) {
        Symbol s = routineAt(c.analysis(), offset);
        Map<String, Object> item = s == null ? null : item(c, s);
        return item == null ? null : List.of(item);
    }

    private static Symbol routineAt(Analysis a, int offset) {
        Features.Target t = Features.target(a, offset);
        Symbol s = t == null ? null : t.routineOrSymbol();
        if (s instanceof Symbol.Routine) {
            return s;
        }
        for (Definition d : a.parse().unit().definitions()) {
            switch (d) {
                case Definition.Routine r when inside(r.span(), offset) -> {
                    return a.symbol(r.name()) instanceof Symbol.Routine x ? x : null;
                }
                case Definition.Cluster k when inside(k.span(), offset) -> {
                    for (Definition.Routine r : k.routines()) {
                        if (inside(r.span(), offset)) {
                            return a.symbol(r.name()) instanceof Symbol.Routine x ? x : null;
                        }
                    }
                    return null;
                }
                default -> {
                    // not a routine
                }
            }
        }
        return null;
    }

    private static boolean inside(Span span, int offset) {
        return span.start() <= offset && offset <= span.end();
    }

    // ---------------------------------------------------------------- items

    /** The item of a routine, cluster or equate, or {@code null} if its declaration is not found. */
    private Map<String, Object> item(Features.Context c, Symbol s) {
        Features.Declaration d = features.declaration(c, s);
        if (d == null) {
            return null;
        }
        String name;
        int kind;
        Span header;
        Span span;
        switch (s) {
            case Symbol.Routine r -> {
                name = r.owner() == null ? r.name() : r.owner().typeName() + "$" + r.name();
                kind = r.owner() == null ? FUNCTION : METHOD;
                header = r.node().header();
                span = r.node().span();
            }
            case Symbol.Cluster k -> {
                name = k.typeName();
                kind = CLASS;
                header = k.node().header();
                span = k.node().span();
            }
            case Symbol.Constant k -> {
                name = k.name();
                kind = CONSTANT;
                header = k.node().span();
                span = k.node().span();
            }
            default -> {
                return null;
            }
        }
        Features.Place p = features.place(c, d.text());
        Span selection = d.name().span();
        Span range = span.to(selection);
        String detail = Features.collapse(d.text(), header, s.name());
        if (detail.length() > DETAIL) {
            detail = detail.substring(0, DETAIL - 3) + "...";
        }
        return Json.object("name", name, "kind", kind, "detail", detail,
                "uri", p.uri(), "range", p.lines().range(range.start(), range.end()),
                "selectionRange", p.lines().range(selection.start(), selection.end()),
                "data", Json.object("origin", c.uri(), "text", d.text().name(), "offset", selection.start()));
    }

    /** Finds the routine of an item again; {@code null} if it is gone. */
    private Resolved resolve(Map<?, ?> item) {
        if (!(item.get("data") instanceof Map<?, ?> data) || !(data.get("origin") instanceof String origin)
                || !(data.get("text") instanceof String text) || !(data.get("offset") instanceof Number offset)) {
            return null;
        }
        Features.Context c = context(origin);
        if (c == null) {
            return null;
        }
        Found f = find(c, text, offset.intValue());
        return f == null ? null : new Resolved(c, f);
    }

    /** The context of a document; the program of a file that is not open is analyzed for it. */
    private Features.Context context(String uri) {
        Features.Context c = features.context(uri);
        if (c != null || Features.isLibraryUri(uri)) {
            return c;
        }
        Path p = Uris.path(uri);
        if (p == null || !Files.isRegularFile(p)) {
            return null;
        }
        try {
            return context(workspace.analyzeFile(p, Map.of()));
        } catch (IOException e) {
            return null;
        }
    }

    private Features.Context context(Workspace.Result r) {
        return new Features.Context(r.uri(), r.main(), r.program().units(),
                workspace.lines(r, r.main().parse().source()), r);
    }

    /**
     * The routine, cluster or equate declared at a place of a source text, in a context's units or
     * the library.
     */
    private static Found find(Features.Context c, String text, int offset) {
        List<Analysis> candidates = new ArrayList<>(c.units());
        for (Analysis a : Features.libraryAnalyses()) {
            if (!candidates.contains(a)) {
                candidates.add(a);
            }
        }
        for (Analysis a : candidates) {
            Map<Name, SourceText> texts = null;
            for (Map.Entry<Name, Symbol> e : a.names().entrySet()) {
                Name n = e.getKey();
                Symbol s = e.getValue();
                if (n != s.declaration() || n.span().start() != offset
                        || !(s instanceof Symbol.Routine || s instanceof Symbol.Cluster
                                || s instanceof Symbol.Constant)) {
                    continue;
                }
                if (texts == null) {
                    texts = Rename.texts(a);
                }
                SourceText t = texts.get(n);
                if (t != null && t.name().equals(text)) {
                    return new Found(s, a);
                }
            }
        }
        return null;
    }

    // ---------------------------------------------------------------- incoming

    /** The callers of the routine of an item, with the ranges of the calls in each. */
    Object incoming(Map<?, ?> item) {
        Resolved r = resolve(item);
        if (r == null || !(r.found().symbol() instanceof Symbol.Routine routine)) {
            return List.of();
        }
        Features.Context c = r.context();
        Features.Declaration d = features.declaration(c, routine);
        if (d == null) {
            return List.of();
        }
        List<Features.Context> programs = new ArrayList<>();
        programs.add(c);
        if (c.result() != null) {
            for (Workspace.Result other : rename.otherPrograms(c, routine, d)) {
                programs.add(context(other));
            }
        }
        Set<String> notCalls = notCalls(routine, d.text());
        Map<String, Calls> callers = new LinkedHashMap<>();
        for (Features.Context pc : programs) {
            Symbol.Routine sym = routine;
            if (pc != c) {
                Found f = find(pc, d.text().name(), d.name().span().start());
                if (f == null || !(f.symbol() instanceof Symbol.Routine x)) {
                    continue;
                }
                sym = x;
            }
            for (Analysis a : pc.units()) {
                for (Features.Use u : features.uses(a, sym, false)) {
                    if (notCalls.contains(u.text().name() + ":" + u.span().start())) {
                        continue;
                    }
                    Symbol caller = enclosing(a, u.text(), u.span().start());
                    Map<String, Object> from = caller == null ? null : item(pc, caller);
                    if (from == null) {
                        continue;
                    }
                    Calls calls = calls(callers, from);
                    Features.Place p = features.place(pc, u.text());
                    calls.ranges().putIfAbsent(u.span().start(), p.lines().range(u.span().start(), u.span().end()));
                }
            }
        }
        return answer(callers, "from", false);
    }

    /**
     * The names that refer to a routine without calling it: the name after its {@code end} and
     * its name in the list of operations of its cluster, as {@code text:offset}.
     */
    private static Set<String> notCalls(Symbol.Routine r, SourceText text) {
        Set<String> places = new HashSet<>();
        if (r.node().endName() != null) {
            places.add(text.name() + ":" + r.node().endName().span().start());
        }
        if (r.owner() != null) {
            for (Name n : r.owner().node().operations()) {
                places.add(text.name() + ":" + n.span().start());
            }
        }
        return places;
    }

    /**
     * The innermost routine, or else the cluster or equate, whose definition in a text of an
     * analysis contains an offset.
     */
    private static Symbol enclosing(Analysis a, SourceText text, int offset) {
        ParseResult unit = null;
        if (text == a.parse().source()) {
            unit = a.parse();
        } else {
            for (ParseResult include : a.includes()) {
                if (include.source() == text) {
                    unit = include;
                }
            }
        }
        if (unit == null) {
            return null;
        }
        for (Definition d : unit.unit().definitions()) {
            switch (d) {
                case Definition.Routine r when r.span().contains(offset) -> {
                    return a.symbol(r.name());
                }
                case Definition.Cluster k when k.span().contains(offset) -> {
                    for (Definition.Routine r : k.routines()) {
                        if (r.span().contains(offset)) {
                            return a.symbol(r.name());
                        }
                    }
                    return a.symbol(k.name());
                }
                case Equate e when e.span().contains(offset) -> {
                    return a.symbol(e.name());
                }
                default -> {
                    // no calls outside definitions
                }
            }
        }
        return null;
    }

    // ---------------------------------------------------------------- outgoing

    /** The routines that the routine of an item calls, with the ranges of the calls. */
    Object outgoing(Map<?, ?> item) {
        Resolved r = resolve(item);
        if (r == null) {
            return List.of();
        }
        Features.Context c = r.context();
        Analysis a = r.found().analysis();
        Symbol s = r.found().symbol();
        Node node;
        List<Span> skipped = new ArrayList<>();
        Set<Name> names = Collections.newSetFromMap(new IdentityHashMap<>());
        names.add(s.declaration());
        switch (s) {
            case Symbol.Routine x -> {
                node = x.node();
                names.add(x.node().endName());
            }
            case Symbol.Cluster k -> {
                node = k.node();
                names.add(k.node().endName());
                names.addAll(k.node().operations());
                k.node().routines().forEach(x -> skipped.add(x.span()));
            }
            case Symbol.Constant k -> node = k.node();
            default -> {
                return List.of();
            }
        }
        SourceText text = Rename.texts(a).get(s.declaration());
        if (text == null) {
            return List.of();
        }
        Features.Place p = features.place(c, text);
        Map<Symbol, Boolean> builtin = new IdentityHashMap<>();
        Map<String, Calls> callees = new LinkedHashMap<>();
        Walker.walk(node, n -> {
            Symbol.Routine target = null;
            Span at = null;
            if (n instanceof Name name && !names.contains(name) && a.symbol(name) instanceof Symbol.Routine t) {
                target = t;
                at = name.span();
            } else if (a.operations().get(n) instanceof OpRef op && op.routine() != null) {
                target = op.routine();
                at = Features.operatorSpan(n);
            }
            if (target == null || skipped.stream().anyMatch(span -> span.contains(n.span().start()))) {
                return;
            }
            if (builtin.computeIfAbsent(target, t -> isBuiltin(c, t))) {
                return;
            }
            Map<String, Object> to = item(c, target);
            if (to == null) {
                return;
            }
            calls(callees, to).ranges().putIfAbsent(at.start(), p.lines().range(at.start(), at.end()));
        });
        return answer(callees, "to", true);
    }

    private boolean isBuiltin(Features.Context c, Symbol s) {
        Features.Declaration d = features.declaration(c, s);
        return d != null && d.text().name().equals(BUILTIN) && Features.isLibraryText(d.text());
    }

    // ---------------------------------------------------------------- answers

    /** The entry for an item, made on first use; items are the same if their places are. */
    @SuppressWarnings("unchecked")
    private static Calls calls(Map<String, Calls> all, Map<String, Object> item) {
        String uri = (String) item.get("uri");
        Map<String, Object> data = (Map<String, Object>) item.get("data");
        String key = uri + "#" + Json.write(item.get("selectionRange"));
        return all.computeIfAbsent(key,
                k -> new Calls(item, uri, ((Number) data.get("offset")).intValue(), new TreeMap<>()));
    }

    /**
     * The entries, each as {@code {key: item, fromRanges: [...]}}: sorted by the place of the item,
     * or by the first call if {@code byCall}.
     */
    private static List<Object> answer(Map<String, Calls> all, String key, boolean byCall) {
        List<Calls> sorted = new ArrayList<>(all.values());
        sorted.sort(byCall ? Comparator.comparingInt((Calls c) -> c.ranges().firstKey())
                : Comparator.comparing(Calls::uri).thenComparingInt(Calls::offset));
        List<Object> out = new ArrayList<>();
        for (Calls calls : sorted) {
            out.add(Json.object(key, calls.item(), "fromRanges", new ArrayList<>(calls.ranges().values())));
        }
        return out;
    }
}
