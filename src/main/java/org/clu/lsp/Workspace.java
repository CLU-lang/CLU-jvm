package org.clu.lsp;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.clu.LanguageOptions;
import org.clu.ast.Definition;
import org.clu.parse.ParseResult;
import org.clu.parse.Parser;
import org.clu.sema.Analysis;
import org.clu.sema.LibraryFiles;
import org.clu.sema.Program;
import org.clu.sema.Sema;
import org.clu.source.SourceResolver;
import org.clu.source.SourceText;

/**
 * The open documents and the analyses of their programs. For an open document, the program is the
 * document itself and the library units its folder names in the setting {@code clu.libraries}.
 *
 * <p>Not thread-safe: the server uses it from its worker thread only.
 */
final class Workspace {

    /** The settings of a workspace folder: the width of {@code int} and the library units. */
    record Folder(Path path, int intBits, List<Path> libraries) {
    }

    /**
     * The analysis of the program of an open document.
     *
     * @param uri       the document
     * @param version   the version of the document that was analyzed
     * @param program   the program: the document first, then its library units
     * @param problems  problems with the settings, such as a library that does not exist
     * @param files     the keys ({@link Uris#key}) of the files the analysis read: library units
     *                  and include files
     */
    record Result(String uri, int version, Program program, List<String> problems, Set<String> files) {
        Analysis main() {
            return program.units().get(0);
        }
    }

    private final Documents documents = new Documents();
    private final Map<String, Result> results = new HashMap<>();
    private final Map<String, DiskText> disk = new HashMap<>();
    private final Map<String, CachedParse> parses = new HashMap<>();
    private List<Folder> folders = List.of();
    private int defaultIntBits = 32;

    private record DiskText(FileTime modified, long size, SourceText text) {
    }

    private record CachedParse(String text, int intBits, ParseResult parse) {
    }

    Documents documents() {
        return documents;
    }

    void configure(List<Folder> folders, int defaultIntBits) {
        this.folders = List.copyOf(folders);
        this.defaultIntBits = defaultIntBits;
        results.clear();
    }

    /** The workspace folders with their settings. */
    List<Folder> folders() {
        return folders;
    }

    /** The width of {@code int} for a file outside every workspace folder. */
    int defaultIntBits() {
        return defaultIntBits;
    }

    /** The folder a file belongs to: the innermost workspace folder that contains it, or {@code null}. */
    Folder folderOf(Path file) {
        Folder best = null;
        if (file != null) {
            for (Folder f : folders) {
                if (file.startsWith(f.path()) && (best == null || f.path().getNameCount() > best.path().getNameCount())) {
                    best = f;
                }
            }
        }
        return best;
    }

    /**
     * The current analysis of an open document, made now if the document changed; {@code null}
     * if it is not open or is a module of the bundled library, which is analyzed with the library.
     */
    Result result(String uri) {
        Documents.Document d = documents.get(uri);
        if (d == null || Features.isLibraryUri(uri)) {
            return null;
        }
        Result r = results.get(uri);
        if (r == null || r.version() != d.version()) {
            r = analyze(d);
            results.put(uri, r);
        }
        return r;
    }

    /** Forgets the analyses that read a file, so that they are made again when asked for. */
    Set<String> invalidate(Path file) {
        Set<String> uris = new LinkedHashSet<>();
        if (file != null) {
            String key = Uris.key(file);
            for (Result r : List.copyOf(results.values())) {
                if (r.files().contains(key)) {
                    results.remove(r.uri());
                    uris.add(r.uri());
                }
            }
        }
        return uris;
    }

    /**
     * The analysis of another text in place of an open document, with the document's settings
     * and library units: the text with a marker for completion. It is not kept. {@code null} if
     * the document is not open or is a module of the bundled library.
     */
    Result analyzeVariant(String uri, String text) {
        Documents.Document d = documents.get(uri);
        if (d == null || Features.isLibraryUri(uri)) {
            return null;
        }
        return analyze(d.uri(), d.path(), -1, text, Map.of());
    }

    /**
     * The analysis of the program of an open document with other texts in place of some of its
     * files: the document, its library units or its include files. {@code overrides} maps the
     * name of a source text (the file's path, or the URI of a document without a file) to the
     * text to use. It is not kept. {@code null} if the document is not open or is a module of
     * the bundled library.
     */
    Result analyzeVariant(String uri, Map<String, String> overrides) {
        Documents.Document d = documents.get(uri);
        if (d == null || Features.isLibraryUri(uri)) {
            return null;
        }
        String name = d.path() != null ? d.path().toString() : uri;
        return analyze(d.uri(), d.path(), -1, overrides.getOrDefault(name, d.text()), overrides);
    }

    /**
     * The analysis of the program of a file that need not be open, with other texts in place of
     * some of its files as in {@link #analyzeVariant(String, Map)}. It is not kept.
     */
    Result analyzeFile(Path file, Map<String, String> overrides) throws IOException {
        String text = overrides.containsKey(file.toString()) ? overrides.get(file.toString())
                : text(file, Map.of()).text();
        return analyze(documents.uriOf(file), file, -1, text, overrides);
    }

    void forget(String uri) {
        results.remove(uri);
    }

    /** The open documents whose analysis reads a file. */
    Set<String> readers(Path file) {
        Set<String> uris = new LinkedHashSet<>();
        if (file != null) {
            String key = Uris.key(file);
            for (Result r : results.values()) {
                if (r.files().contains(key)) {
                    uris.add(r.uri());
                }
            }
        }
        return uris;
    }

    // ---------------------------------------------------------------- analysis

    private Result analyze(Documents.Document d) {
        return analyze(d.uri(), d.path(), d.version(), d.text(), Map.of());
    }

    private Result analyze(String uri, Path path, int version, String text, Map<String, String> overrides) {
        Folder folder = folderOf(path);
        int intBits = folder != null ? folder.intBits() : defaultIntBits;
        LanguageOptions options = new LanguageOptions(intBits);
        String name = path != null ? path.toString() : uri;
        ParseResult main = Parser.parse(new SourceText(name, text), options);
        Sema.Role role = name.endsWith(".spc") ? Sema.Role.INTERFACE
                : definesStartUp(main) ? Sema.Role.PROGRAM : Sema.Role.LIBRARY;
        List<Sema.Unit> units = new ArrayList<>();
        units.add(new Sema.Unit(main, role));
        List<String> problems = new ArrayList<>();
        Set<String> files = new LinkedHashSet<>();
        if (folder != null) {
            List<Path> sources = new ArrayList<>();
            for (Path p : folder.libraries()) {
                if (LibraryFiles.isCompiledSet(p)) {
                    problems.add("clu.libraries: " + p + " holds compiled units, which the editor cannot check against");
                } else {
                    sources.add(p);
                }
            }
            List<Path> libraryFiles = List.of();
            try {
                libraryFiles = LibraryFiles.expand(sources, path != null ? List.of(path) : List.of());
            } catch (IOException e) {
                problems.add("clu.libraries: " + e.getMessage());
            }
            for (Path p : libraryFiles) {
                files.add(Uris.key(p));
                try {
                    units.add(new Sema.Unit(parse(p, options, overrides), LibraryFiles.role(p)));
                } catch (IOException e) {
                    problems.add("clu.libraries: cannot read " + p + ": " + e.getMessage());
                }
            }
        }
        SourceResolver resolver = (from, include) -> {
            Path p;
            try {
                p = SourceResolver.includePath(from, include);
            } catch (RuntimeException e) {
                throw new IOException("no such file");
            }
            files.add(Uris.key(p));
            return text(p, overrides);
        };
        Program program = Sema.analyze(units, options, resolver);
        return new Result(uri, version, program, Collections.unmodifiableList(problems),
                Collections.unmodifiableSet(files));
    }

    private static boolean definesStartUp(ParseResult parse) {
        for (Definition def : parse.unit().definitions()) {
            if (def instanceof Definition.Routine r && r.name().text().equals("start_up")) {
                return true;
            }
        }
        return false;
    }

    /** The parse of a library unit: of the text in the editor if it is open, else of the file. */
    private ParseResult parse(Path file, LanguageOptions options, Map<String, String> overrides)
            throws IOException {
        if (overrides.containsKey(file.toString())) {
            return Parser.parse(text(file, overrides), options);
        }
        SourceText text = text(file, overrides);
        String key = Uris.key(file);
        CachedParse c = parses.get(key);
        if (c != null && c.intBits() == options.intBits() && c.text().equals(text.text())) {
            return c.parse();
        }
        ParseResult p = Parser.parse(text, options);
        parses.put(key, new CachedParse(text.text(), options.intBits(), p));
        return p;
    }

    /** The text of a file: the text in the editor if it is open, else the file read as the compiler reads it. */
    private SourceText text(Path file, Map<String, String> overrides) throws IOException {
        String override = overrides.get(file.toString());
        if (override != null) {
            return new SourceText(file.toString(), override);
        }
        Documents.Document d = documents.at(file);
        if (d != null) {
            return new SourceText(file.toString(), d.text());
        }
        String key = Uris.key(file);
        FileTime modified = Files.getLastModifiedTime(file);
        long size = Files.size(file);
        DiskText t = disk.get(key);
        if (t == null || !t.modified().equals(modified) || t.size() != size) {
            t = new DiskText(modified, size, SourceText.read(file));
            disk.put(key, t);
        }
        return t.text();
    }

    // ---------------------------------------------------------------- positions

    private final Map<SourceText, LineMap> lineMaps = Collections.synchronizedMap(new IdentityHashMap<>());

    /** The line map of a source text of an analysis: of the open document if it is one. */
    LineMap lines(Result r, SourceText text) {
        if (text == r.main().parse().source() && documents.get(r.uri()) != null) {
            return documents.get(r.uri()).lines();
        }
        Documents.Document d = documentOf(text);
        if (d != null && d.text().equals(text.text())) {
            return d.lines();
        }
        if (lineMaps.size() > 4096) {
            lineMaps.clear();
        }
        return lineMaps.computeIfAbsent(text, t -> new LineMap(t.text()));
    }

    /** The URI of a source text of an analysis. */
    String uriOf(Result r, SourceText text) {
        if (text == r.main().parse().source()) {
            return r.uri();
        }
        Path p = pathOf(text);
        return p != null ? documents.uriOf(p) : text.name();
    }

    private Documents.Document documentOf(SourceText text) {
        Path p = pathOf(text);
        return p != null ? documents.at(p) : null;
    }

    private static Path pathOf(SourceText text) {
        try {
            Path p = Path.of(text.name());
            return p.isAbsolute() ? p : null;
        } catch (RuntimeException e) {
            return null;
        }
    }
}
