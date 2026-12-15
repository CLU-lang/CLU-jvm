package org.clu.lsp;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.clu.ast.Expr;
import org.clu.ast.Name;
import org.clu.ast.Node;
import org.clu.ast.NodeFinder;
import org.clu.ast.Walker;
import org.clu.diag.Diagnostic;
import org.clu.lex.TokenKind;
import org.clu.parse.ParseResult;
import org.clu.sema.Analysis;
import org.clu.sema.LibraryFiles;
import org.clu.sema.OpRef;
import org.clu.sema.Symbol;
import org.clu.source.SourceText;
import org.clu.source.Span;

/**
 * Renaming a symbol: {@code textDocument/prepareRename} and {@code textDocument/rename}.
 *
 * <p>The edit covers every occurrence of the symbol in the program of the document: the
 * document, its library units and its include files. A top-level routine or cluster of a library
 * unit is also renamed in the other programs of the workspace folder that use the library.
 *
 * <p>Instead of rules about hiding, the result is checked: every program is analyzed again with
 * the renamed texts, and every name must still denote the same declaration, every operator the
 * same operation, and the diagnostics must stay the same. If not, nothing is renamed and the
 * answer is an error that names the first difference.
 */
final class Rename {

    /** The error code of the protocol for a request that could not be done. */
    static final int REQUEST_FAILED = -32803;

    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");

    private final Workspace workspace;
    private final Features features;

    Rename(Workspace workspace, Features features) {
        this.workspace = workspace;
        this.features = features;
    }

    private static Server.ResponseError refuse(String message) {
        return new Server.ResponseError(REQUEST_FAILED, message);
    }

    // ---------------------------------------------------------------- what is renamed

    /** The symbol under the cursor and the range of its name there. */
    private record Subject(Symbol symbol, Span span, String spelling) {
    }

    /** The answer to {@code textDocument/prepareRename}. */
    Object prepare(Features.Context c, int offset) {
        Subject subject = subject(c, offset);
        return Json.object("range", c.lines().range(subject.span().start(), subject.span().end()),
                "placeholder", subject.spelling());
    }

    private Subject subject(Features.Context c, int offset) {
        if (c.result() == null) {
            throw refuse("names of the standard library cannot be renamed");
        }
        Analysis a = c.analysis();
        SourceText text = a.parse().source();
        List<Node> path = NodeFinder.path(a.parse().unit(), offset);
        if (!path.isEmpty() && path.get(path.size() - 1) instanceof Name n && a.symbol(n) == null
                && !(path.size() > 1 && path.get(path.size() - 2) instanceof Expr.Op)) {
            throw refuse("only names with a declaration can be renamed, not fields, tags or exception names");
        }
        Features.Target t = Features.target(a, offset);
        Symbol s = t == null ? null : t.routineOrSymbol();
        if (s == null) {
            throw refuse(t != null && t.op() != null
                    ? "an operator or selector cannot be renamed; rename the operation at its declaration"
                    : "there is no name here to rename");
        }
        Span span = null;
        boolean sugar = false;
        for (Features.Use u : features.uses(a, s, true)) {
            if (u.text() == text && u.span().start() <= offset && offset <= u.span().end()) {
                if (u.sugar()) {
                    sugar = true;
                } else {
                    span = u.span();
                }
            }
        }
        if (span == null) {
            throw refuse(sugar ? "an operator or selector cannot be renamed; rename the operation at its declaration"
                    : "there is no name here to rename");
        }
        if (isLibrary(c, s)) {
            throw refuse("names of the standard library cannot be renamed");
        }
        if (s instanceof Symbol.Constant k && k.name().equals("rep")) {
            throw refuse("rep cannot be renamed");
        }
        if (s instanceof Symbol.Routine r && r.owner() == null && r.name().equals("start_up")) {
            throw refuse("start_up cannot be renamed: a program starts there");
        }
        return new Subject(s, span, text.slice(span));
    }

    private boolean isLibrary(Features.Context c, Symbol s) {
        if (s instanceof Symbol.Cluster k && k.isLibrary()) {
            return true;
        }
        if (s instanceof Symbol.Routine r && r.owner() != null && r.owner().isLibrary()) {
            return true;
        }
        Features.Declaration d = features.declaration(c, s);
        return d == null || Features.isLibraryText(d.text());
    }

    // ---------------------------------------------------------------- the edit

    /** The answer to {@code textDocument/rename}: a workspace edit. */
    Object rename(Features.Context c, int offset, String newName) {
        Subject subject = subject(c, offset);
        Symbol s = subject.symbol();
        String lower = newName.toLowerCase(Locale.ROOT);
        if (!IDENTIFIER.matcher(newName).matches()) {
            throw refuse("'" + newName + "' is not a name");
        }
        if (TokenKind.reserved(lower) != null) {
            throw refuse("'" + newName + "' is a reserved word");
        }
        if (lower.equals("start_up") || lower.equals("rep")) {
            throw refuse("'" + newName + "' has a special meaning");
        }
        if (newName.equals(subject.spelling())) {
            return Json.object("changes", Map.of());
        }
        Features.Declaration d = features.declaration(c, s);
        Loc declaration = new Loc(d.text().name(), d.name().span().start());

        List<Workspace.Result> programs = new ArrayList<>();
        programs.add(c.result());
        programs.addAll(otherPrograms(c, s, d));

        // The occurrences, by source text.
        Map<String, TreeSet<Integer>> starts = new TreeMap<>();
        Map<String, Place> places = new LinkedHashMap<>();
        int length = s.name().length();
        for (Workspace.Result r : programs) {
            Symbol sym = r == c.result() ? s : find(r, declaration);
            if (sym == null) {
                continue;
            }
            for (Analysis a : r.program().units()) {
                for (Features.Use u : features.uses(a, sym, true)) {
                    if (u.sugar()) {
                        LineMap lines = workspace.lines(r, u.text());
                        throw refuse(s.name() + " is used through an operator or selector at "
                                + where(u.text(), lines, u.span().start())
                                + "; renaming it would break that use");
                    }
                    add(r, u.text(), u.span(), length, s, starts, places);
                }
            }
            if (r == c.result()) {
                add(r, d.text(), d.name().span(), length, s, starts, places);
            }
        }

        // The renamed texts.
        Map<String, String> overrides = new HashMap<>();
        for (Map.Entry<String, TreeSet<Integer>> e : starts.entrySet()) {
            String old = places.get(e.getKey()).text().text();
            StringBuilder b = new StringBuilder(old.length() + 16);
            int at = 0;
            for (int start : e.getValue()) {
                b.append(old, at, start).append(newName);
                at = start + length;
            }
            b.append(old.substring(at));
            overrides.put(e.getKey(), b.toString());
        }

        // Every program must mean the same.
        Shift shift = new Shift(starts, newName.length() - length);
        for (Workspace.Result before : programs) {
            Workspace.Result after;
            try {
                after = before == c.result() ? workspace.analyzeVariant(c.uri(), overrides)
                        : workspace.analyzeFile(Path.of(before.main().parse().source().name()), overrides);
            } catch (IOException e) {
                throw refuse("cannot read " + before.main().parse().source().name() + ": " + e.getMessage());
            }
            compare(Meaning.of(before, s.name(), newName).shifted(shift), Meaning.of(after, null, null), after);
        }

        Map<String, Object> changes = new LinkedHashMap<>();
        for (Map.Entry<String, TreeSet<Integer>> e : starts.entrySet()) {
            Place p = places.get(e.getKey());
            LineMap lines = workspace.lines(p.result(), p.text());
            List<Object> edits = new ArrayList<>();
            for (int start : e.getValue()) {
                edits.add(Json.object("range", lines.range(start, start + length), "newText", newName));
            }
            changes.put(workspace.uriOf(p.result(), p.text()), edits);
        }
        return Json.object("changes", changes);
    }

    /** A source text with occurrences and the analysis it was found in. */
    private record Place(Workspace.Result result, SourceText text) {
    }

    private static void add(Workspace.Result r, SourceText text, Span span, int length, Symbol s,
            Map<String, TreeSet<Integer>> starts, Map<String, Place> places) {
        if (span.length() != length || !text.slice(span).equalsIgnoreCase(s.name())) {
            throw refuse("the occurrence of " + s.name() + " at offset " + span.start() + " of " + text.name()
                    + " is spelled differently and cannot be renamed");
        }
        places.putIfAbsent(text.name(), new Place(r, text));
        starts.computeIfAbsent(text.name(), k -> new TreeSet<>()).add(span.start());
    }

    /** The symbol of a program that is declared at a place. */
    private static Symbol find(Workspace.Result r, Loc declaration) {
        for (Analysis a : r.program().units()) {
            Map<Name, SourceText> texts = texts(a);
            for (Map.Entry<Name, Symbol> e : a.names().entrySet()) {
                Name n = e.getKey();
                if (n == e.getValue().declaration()
                        && declaration.equals(new Loc(texts.get(n).name(), n.span().start()))) {
                    return e.getValue();
                }
            }
        }
        return null;
    }

    // ---------------------------------------------------------------- other programs

    /**
     * The programs of other files in the workspace folder that use the library unit that declares
     * a top-level routine or cluster (or an operation of such a cluster).
     */
    private List<Workspace.Result> otherPrograms(Features.Context c, Symbol s, Features.Declaration d) {
        Symbol top = s instanceof Symbol.Routine r && r.owner() != null ? r.owner() : s;
        if (!(top instanceof Symbol.Cluster || top instanceof Symbol.Routine) || top.unit() == null) {
            return List.of();
        }
        Path declared = pathOf(top.unit());
        Path main = pathOf(c.analysis().parse().source());
        Workspace.Folder folder = declared == null ? null : workspace.folderOf(declared);
        if (folder == null) {
            return List.of();
        }
        List<Path> libraries;
        try {
            List<Path> sources = new ArrayList<>();
            for (Path p : folder.libraries()) {
                if (!LibraryFiles.isCompiledSet(p)) {
                    sources.add(p);
                }
            }
            libraries = LibraryFiles.expand(sources, List.of());
        } catch (IOException e) {
            return List.of();
        }
        if (libraries.stream().noneMatch(p -> LibraryFiles.isSame(p, declared))) {
            return List.of();
        }
        Pattern word = Pattern.compile("(?i)(?<![A-Za-z0-9_])" + Pattern.quote(s.name()) + "(?![A-Za-z0-9_])");
        List<Workspace.Result> programs = new ArrayList<>();
        try (Stream<Path> files = Files.walk(folder.path())) {
            for (Path p : files.filter(f -> f.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".clu"))
                    .filter(Files::isRegularFile).sorted().toList()) {
                if (main != null && LibraryFiles.isSame(p, main)
                        || libraries.stream().anyMatch(l -> LibraryFiles.isSame(l, p))) {
                    continue;
                }
                Documents.Document open = workspace.documents().at(p);
                String text = open != null ? open.text() : new String(Files.readAllBytes(p), StandardCharsets.ISO_8859_1);
                if (!word.matcher(text).find()) {
                    continue;
                }
                Workspace.Result r = workspace.analyzeFile(p, Map.of());
                for (Analysis a : r.program().units()) {
                    if (a.parse().source().name().equals(top.unit().name())) {
                        programs.add(r);
                        break;
                    }
                }
            }
        } catch (IOException | UncheckedIOException e) {
            throw refuse("cannot read the programs of " + folder.path() + " that use " + declared.getFileName()
                    + ": " + e.getMessage());
        }
        return programs;
    }

    private static Path pathOf(SourceText text) {
        try {
            Path p = Path.of(text.name());
            return p.isAbsolute() ? p : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    // ---------------------------------------------------------------- meaning

    /** A place in a source text, by the text's name. */
    record Loc(String text, int offset) {
    }

    /** What an operator or other piece of sugar stands for: the node's range and kind. */
    record OpLoc(Loc loc, Loc end, String node) {
    }

    /** A diagnostic at a place; {@code loc} is {@code null} for messages about the whole program. */
    record Message(Loc loc, String message) {
    }

    /** The offsets of the renamed occurrences, by text, and the change of length of each. */
    private record Shift(Map<String, TreeSet<Integer>> starts, int delta) {
        Loc apply(Loc loc) {
            if (loc == null) {
                return null;
            }
            TreeSet<Integer> s = starts.get(loc.text());
            return s == null ? loc : new Loc(loc.text(), loc.offset() + delta * s.headSet(loc.offset(), false).size());
        }

        Object apply(Object target) {
            return target instanceof Loc l ? apply(l) : target;
        }
    }

    /**
     * What a program means, as far as renaming can change it: the declaration every name denotes
     * (a {@link Loc}, or a description for one outside the program), the operation behind every
     * operator, and the diagnostics.
     */
    record Meaning(Map<Loc, Object> names, Map<OpLoc, Object> operations, Set<Message> messages) {

        static Meaning of(Workspace.Result r, String oldName, String newName) {
            Map<Name, SourceText> texts = new IdentityHashMap<>();
            Map<Node, SourceText> nodes = new IdentityHashMap<>();
            for (Analysis a : r.program().units()) {
                texts.putAll(texts(a));
                for (ParseResult include : a.includes()) {
                    Walker.walk(include.unit(), n -> nodes.put(n, include.source()));
                }
            }
            Map<Loc, Object> names = new HashMap<>();
            Map<OpLoc, Object> operations = new HashMap<>();
            Set<Message> messages = new HashSet<>();
            Pattern old = oldName == null ? null
                    : Pattern.compile("(?i)(?<![A-Za-z0-9_])" + Pattern.quote(oldName) + "(?![A-Za-z0-9_])");
            for (Analysis a : r.program().units()) {
                SourceText own = a.parse().source();
                for (Map.Entry<Name, Symbol> e : a.names().entrySet()) {
                    Name n = e.getKey();
                    names.put(new Loc(texts.getOrDefault(n, own).name(), n.span().start()), target(e.getValue(), texts));
                }
                for (Map.Entry<Node, OpRef> e : a.operations().entrySet()) {
                    Node n = e.getKey();
                    String text = nodes.getOrDefault(n, own).name();
                    operations.put(new OpLoc(new Loc(text, n.span().start()), new Loc(text, n.span().end()),
                            n.getClass().getSimpleName()), target(e.getValue().routine(), texts));
                }
                for (Diagnostic d : a.diagnostics()) {
                    SourceText t = d.source() != null ? d.source() : own;
                    messages.add(new Message(new Loc(t.name(), d.span().start()), rename(d.message(), old, newName)));
                }
            }
            for (String m : r.program().missingImplementations()) {
                messages.add(new Message(null, rename(m, old, newName)));
            }
            return new Meaning(names, operations, messages);
        }

        private static String rename(String message, Pattern old, String newName) {
            return old == null ? message : old.matcher(message).replaceAll(Matcher.quoteReplacement(newName));
        }

        private static Object target(Symbol s, Map<Name, SourceText> texts) {
            if (s == null) {
                return null;
            }
            SourceText t = s.declaration() == null ? null : texts.get(s.declaration());
            if (t != null) {
                return new Loc(t.name(), s.declaration().span().start());
            }
            String owner = s instanceof Symbol.Routine r && r.owner() != null ? r.owner().typeName() + "$" : "";
            return s.kind() + " " + owner + s.name();
        }

        Meaning shifted(Shift shift) {
            Map<Loc, Object> n = new HashMap<>();
            names.forEach((k, v) -> n.put(shift.apply(k), shift.apply(v)));
            Map<OpLoc, Object> o = new HashMap<>();
            operations.forEach((k, v) -> o.put(new OpLoc(shift.apply(k.loc()), shift.apply(k.end()), k.node()),
                    shift.apply(v)));
            Set<Message> m = new HashSet<>();
            for (Message x : messages) {
                m.add(new Message(shift.apply(x.loc()), x.message()));
            }
            return new Meaning(n, o, m);
        }
    }

    /** The source text of every name of a unit: the unit's own text or an include file. */
    private static Map<Name, SourceText> texts(Analysis a) {
        Map<Name, SourceText> texts = new IdentityHashMap<>();
        Walker.walk(a.parse().unit(), n -> {
            if (n instanceof Name name) {
                texts.put(name, a.parse().source());
            }
        });
        for (ParseResult include : a.includes()) {
            Walker.walk(include.unit(), n -> {
                if (n instanceof Name name) {
                    texts.put(name, include.source());
                }
            });
        }
        return texts;
    }

    /** Refuses the rename with the first difference between the expected and the actual meaning. */
    private void compare(Meaning expected, Meaning actual, Workspace.Result after) {
        Map<String, SourceText> texts = new HashMap<>();
        for (Analysis a : after.program().units()) {
            texts.put(a.parse().source().name(), a.parse().source());
            for (ParseResult include : a.includes()) {
                texts.put(include.source().name(), include.source());
            }
        }
        for (Message m : actual.messages()) {
            if (!expected.messages().contains(m)) {
                throw refuse("after the rename, there would be a new problem"
                        + (m.loc() == null ? "" : " at " + where(texts, after, m.loc())) + ": " + m.message());
            }
        }
        for (Message m : expected.messages()) {
            if (!actual.messages().contains(m)) {
                throw refuse("after the rename, a problem would go away"
                        + (m.loc() == null ? "" : " at " + where(texts, after, m.loc()))
                        + ", so the program would mean something else: " + m.message());
            }
        }
        List<Loc> changed = new ArrayList<>();
        for (Map.Entry<Loc, Object> e : expected.names().entrySet()) {
            if (!Objects.equals(e.getValue(), actual.names().get(e.getKey()))) {
                changed.add(e.getKey());
            }
        }
        for (Loc l : actual.names().keySet()) {
            if (!expected.names().containsKey(l)) {
                changed.add(l);
            }
        }
        if (!changed.isEmpty()) {
            changed.sort((x, y) -> x.text().equals(y.text()) ? Integer.compare(x.offset(), y.offset())
                    : x.text().compareTo(y.text()));
            Loc l = changed.get(0);
            Object target = actual.names().get(l);
            String what = target instanceof Loc t ? "the declaration at " + where(texts, after, t)
                    : target != null ? "the " + target : "nothing";
            throw refuse("after the rename, the name at " + where(texts, after, l) + " would refer to " + what);
        }
        for (Map.Entry<OpLoc, Object> e : expected.operations().entrySet()) {
            if (!Objects.equals(e.getValue(), actual.operations().get(e.getKey()))) {
                throw refuse("after the rename, the operator at " + where(texts, after, e.getKey().loc())
                        + " would stand for another operation");
            }
        }
    }

    private String where(Map<String, SourceText> texts, Workspace.Result r, Loc loc) {
        SourceText t = texts.get(loc.text());
        if (t == null) {
            return loc.text();
        }
        return where(t, new LineMap(t.text()), loc.offset());
    }

    private static String where(SourceText text, LineMap lines, int offset) {
        String name = text.name();
        int slash = Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\'));
        return name.substring(slash + 1) + ":" + (lines.line(offset) + 1) + ":" + (lines.character(offset) + 1);
    }
}
