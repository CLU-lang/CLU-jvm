package org.clu.sema;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import org.clu.diag.Diagnostic;
import org.clu.parse.ParseResult;
import org.clu.parse.Parser;
import org.clu.source.SourceText;

/**
 * The library: the interface specifications of the built-in types and of the routines that are
 * implemented outside of CLU, and the library modules that are written in CLU. It is read once
 * from the resources in {@code org/clu/lib}.
 */
public final class Library {

    private static final String DIRECTORY = "/org/clu/lib/";
    /** Interface specifications: routines without bodies. */
    private static final List<String> SPECIFICATIONS = List.of("builtin.spc");
    /** Library modules written in CLU. */
    private static final List<String> SOURCES = List.of("bigint.clu", "date.clu", "file_name.clu", "file_spec.clu",
            // misc.lib of the Portable CLU compiler
            "pclu/dparse.clu", "pclu/heap.clu", "pclu/lex_scan.clu", "pclu/parse_line.clu",
            "pclu/quicksort.clu", "pclu/quick_sort.clu", "pclu/scase.clu", "pclu/split_line.clu",
            "pclu/string_lindexs.clu", "pclu/string_ops.clu", "pclu/strim.clu", "pclu/xref.clu",
            // useful.lib of the Portable CLU compiler
            "pclu/_qindexc.clu", "pclu/_time_format.clu", "pclu/array_replace.clu",
            "pclu/hex.clu", "pclu/isqrt.clu", "pclu/maybe.clu", "pclu/octal.clu",
            "pclu/open_append.clu", "pclu/open_read.clu", "pclu/open_write.clu", "pclu/pstream.clu", "pclu/run_time.clu",
            "pclu/table.clu", "pclu/time.clu", "pclu/unify_spacing.clu");

    private static final class Holder {
        static final Library INSTANCE = new Library();
    }

    final Scope scope = new Scope(null, Scope.Level.LIBRARY);
    private final List<Analysis> specifications = new ArrayList<>();
    private final List<Analysis> sources = new ArrayList<>();

    public static Library get() {
        return Holder.INSTANCE;
    }

    private Library() {
        List<Checker> checkers = new ArrayList<>();
        List<Analysis> all = new ArrayList<>();
        for (String name : SPECIFICATIONS) {
            Analysis a = new Analysis(Parser.parse(read(name)));
            specifications.add(a);
            all.add(a);
            checkers.add(new Checker(a, scope, true, true));
        }
        for (String name : SOURCES) {
            Analysis a = new Analysis(Parser.parse(read(name)));
            sources.add(a);
            all.add(a);
            checkers.add(new Checker(a, scope, true, false));
        }
        for (int i = 0; i < all.size(); i++) {
            checkers.get(i).collect(all.get(i).parse().unit());
        }
        checkers.forEach(Checker::declareParameters);
        checkers.forEach(Checker::clusterRequirements);
        checkers.forEach(Checker::signatures);
        checkers.forEach(Checker::checkBodies);
        for (int i = 0; i < all.size(); i++) {
            checkers.get(i).checkEquates(all.get(i).parse().unit());
        }
        List<String> problems = new ArrayList<>();
        for (Analysis a : all) {
            ParseResult parse = a.parse();
            for (Diagnostic d : parse.diagnostics()) {
                problems.add(d.format(parse.source()));
            }
            for (Diagnostic d : a.diagnostics()) {
                problems.add(d.format(parse.source()));
            }
        }
        if (!problems.isEmpty()) {
            throw new IllegalStateException("the library has errors:\n" + String.join("\n", problems));
        }
    }

    private static SourceText read(String name) {
        try (InputStream in = Library.class.getResourceAsStream(DIRECTORY + name)) {
            if (in == null) {
                throw new IllegalStateException("missing resource " + DIRECTORY + name);
            }
            return new SourceText(name, new String(in.readAllBytes(), StandardCharsets.ISO_8859_1));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The names of the resources the library is read from, in {@code org/clu/lib}. */
    public static List<String> resources() {
        List<String> names = new ArrayList<>(SPECIFICATIONS);
        names.addAll(SOURCES);
        return names;
    }

    /** The text of a resource of the library. */
    public static String resourceText(String name) {
        return read(name).text();
    }

    /** The library cluster with this name, or {@code null}. */
    public Symbol.Cluster cluster(String name) {
        return scope.local(name) instanceof Symbol.Cluster c ? c : null;
    }

    /** The library routine of no type with this name, or {@code null}. */
    public Symbol.Routine routine(String name) {
        return scope.local(name) instanceof Symbol.Routine r ? r : null;
    }

    /** The analyses of the interface specifications. */
    public List<Analysis> specifications() {
        return List.copyOf(specifications);
    }

    /** The analyses of the library modules that are written in CLU. */
    public List<Analysis> sources() {
        return List.copyOf(sources);
    }
}
