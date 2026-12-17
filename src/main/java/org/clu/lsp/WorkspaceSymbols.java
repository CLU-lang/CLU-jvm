package org.clu.lsp;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.clu.LanguageOptions;
import org.clu.ast.Definition;
import org.clu.ast.Equate;
import org.clu.ast.Name;
import org.clu.parse.ParseResult;
import org.clu.parse.Parser;
import org.clu.sema.LibraryFiles;
import org.clu.source.SourceText;
import org.clu.source.Span;

/**
 * Workspace symbols: the definitions of the workspace by name, for the client's symbol search.
 *
 * <p>The files searched are the {@code .clu}, {@code .spc} and {@code .equ} files under the
 * workspace folders (hidden directories, {@code target} and {@code node_modules} are skipped),
 * the library units of the folders' settings, and the open documents. An open document counts
 * with the text in the editor. The bundled library is not searched.
 *
 * <p>The symbols are the top-level routines, clusters and equates and the operations of the
 * clusters. Each file is only parsed, not analyzed, and only its symbols are kept, by the
 * file's modification time and size or the document's version.
 */
final class WorkspaceSymbols {

    /** The most symbols in one answer. */
    static final int LIMIT = 500;

    /** The most files searched. */
    static final int MAX_FILES = 20_000;

    // Symbol kinds of the protocol.
    private static final int CLASS = 5;
    private static final int METHOD = 6;
    private static final int FUNCTION = 12;
    private static final int CONSTANT = 14;

    private final Workspace workspace;
    private Map<String, Entry> cache = new HashMap<>();

    private record Symbol(String name, int kind, String container, String uri, Map<String, Object> range) {
    }

    /** The symbols of a file, with what says whether they are still current. */
    private record Entry(FileTime modified, long size, int version, String uri, List<Symbol> symbols) {
    }

    WorkspaceSymbols(Workspace workspace) {
        this.workspace = workspace;
    }

    /** The answer to {@code workspace/symbol}: {@code SymbolInformation} objects. */
    List<Object> find(String query) {
        String q = query.toLowerCase(Locale.ROOT).replaceAll("\\s+", "");
        Map<String, Entry> seen = new HashMap<>();
        List<Ranked> found = new ArrayList<>();
        for (Map.Entry<String, Object> f : files().entrySet()) {
            Entry e = entry(f.getKey(), f.getValue());
            if (e == null) {
                continue;
            }
            seen.put(f.getKey(), e);
            for (Symbol s : e.symbols()) {
                int rank = rank(s.name().toLowerCase(Locale.ROOT), q);
                if (rank >= 0) {
                    found.add(new Ranked(rank, s));
                }
            }
        }
        cache = seen;
        found.sort(Comparator.comparingInt(Ranked::rank)
                .thenComparing(r -> r.symbol().name().toLowerCase(Locale.ROOT))
                .thenComparing(r -> r.symbol().uri())
                .thenComparingInt(r -> line(r.symbol())));
        List<Object> result = new ArrayList<>();
        for (Ranked r : found.subList(0, Math.min(LIMIT, found.size()))) {
            Symbol s = r.symbol();
            result.add(Json.object("name", s.name(), "kind", s.kind(),
                    "location", Json.object("uri", s.uri(), "range", s.range()), "containerName", s.container()));
        }
        return result;
    }

    private record Ranked(int rank, Symbol symbol) {
    }

    private static int line(Symbol s) {
        return s.range().get("start") instanceof Map<?, ?> m && m.get("line") instanceof Integer i ? i : 0;
    }

    /**
     * How well a name matches a query: 0 if it starts with the query, 1 if it contains it, 2 if
     * it contains the query's characters in order, -1 if it does not match.
     */
    static int rank(String name, String query) {
        if (name.startsWith(query)) {
            return 0;
        }
        if (name.contains(query)) {
            return 1;
        }
        int i = 0;
        for (int j = 0; j < name.length() && i < query.length(); j++) {
            if (name.charAt(j) == query.charAt(i)) {
                i++;
            }
        }
        return i == query.length() ? 2 : -1;
    }

    // ---------------------------------------------------------------- files

    /** The files to search, by key: an open document or the path of a file. */
    private Map<String, Object> files() {
        Map<String, Object> files = new LinkedHashMap<>();
        for (Workspace.Folder folder : workspace.folders()) {
            walk(folder.path(), files);
            List<Path> sources = new ArrayList<>();
            for (Path p : folder.libraries()) {
                if (!LibraryFiles.isCompiledSet(p) && Files.exists(p)) {
                    sources.add(p);
                }
            }
            try {
                for (Path p : LibraryFiles.expand(sources, List.of())) {
                    add(p, files);
                }
            } catch (IOException e) {
                // a bad library path is reported with the diagnostics of the documents
            }
        }
        for (Documents.Document d : workspace.documents().all()) {
            if (Features.isLibraryUri(d.uri())) {
                continue;
            }
            String key = d.path() != null ? Uris.key(d.path()) : d.uri();
            files.put(key, d);
        }
        return files;
    }

    private void walk(Path root, Map<String, Object> files) {
        if (!Files.isDirectory(root)) {
            return;
        }
        try {
            Files.walkFileTree(root, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                    String name = dir.getFileName() == null ? "" : dir.getFileName().toString();
                    if (!dir.equals(root) && (name.startsWith(".") || name.equals("target") || name.equals("node_modules"))) {
                        return FileVisitResult.SKIP_SUBTREE;
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    if (attrs.isRegularFile()) {
                        add(file, files);
                    }
                    return files.size() >= MAX_FILES ? FileVisitResult.TERMINATE : FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path file, IOException e) {
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            // search what was found
        }
    }

    private static void add(Path file, Map<String, Object> files) {
        String name = file.getFileName() == null ? "" : file.getFileName().toString().toLowerCase(Locale.ROOT);
        if (name.endsWith(".clu") || name.endsWith(".spc") || name.endsWith(".equ")) {
            files.putIfAbsent(Uris.key(file), file.toAbsolutePath().normalize());
        }
    }

    // ---------------------------------------------------------------- symbols

    /** The symbols of a file, from the cache if they are current; {@code null} if it cannot be read. */
    private Entry entry(String key, Object file) {
        Entry old = cache.get(key);
        if (file instanceof Documents.Document d) {
            if (old != null && old.version() == d.version() && old.modified() == null && old.uri().equals(d.uri())) {
                return old;
            }
            String name = d.path() != null ? d.path().toString() : d.uri();
            return new Entry(null, 0, d.version(), d.uri(),
                    symbols(new SourceText(name, d.text()), d.lines(), d.uri(), d.path()));
        }
        Path p = (Path) file;
        try {
            FileTime modified = Files.getLastModifiedTime(p);
            long size = Files.size(p);
            if (old != null && modified.equals(old.modified()) && size == old.size()) {
                return old;
            }
            SourceText text = SourceText.read(p);
            String uri = workspace.documents().uriOf(p);
            return new Entry(modified, size, -1, uri, symbols(text, new LineMap(text.text()), uri, p));
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private List<Symbol> symbols(SourceText text, LineMap lines, String uri, Path path) {
        Workspace.Folder folder = workspace.folderOf(path);
        int bits = folder != null ? folder.intBits() : workspace.defaultIntBits();
        ParseResult parse = Parser.parse(text, new LanguageOptions(bits));
        List<Symbol> symbols = new ArrayList<>();
        for (Definition d : parse.unit().definitions()) {
            switch (d) {
                case Definition.Routine r -> add(symbols, text, lines, uri, r.name(), FUNCTION, null, r.span());
                case Definition.Cluster k -> {
                    add(symbols, text, lines, uri, k.name(), CLASS, null, k.span());
                    String container = text.slice(k.name().span());
                    for (Definition.Routine r : k.routines()) {
                        add(symbols, text, lines, uri, r.name(), METHOD, container, r.span());
                    }
                }
                case Equate e -> add(symbols, text, lines, uri, e.name(), CONSTANT, null, e.span());
                case Definition.Directive x -> {
                    // not a symbol
                }
            }
        }
        return symbols;
    }

    private static void add(List<Symbol> symbols, SourceText text, LineMap lines, String uri, Name name, int kind,
            String container, Span span) {
        String spelled = text.slice(name.span());
        if (spelled.isEmpty()) {
            return;
        }
        Span range = span.to(name.span());
        symbols.add(new Symbol(spelled, kind, container, uri, lines.range(range.start(), range.end())));
    }
}
