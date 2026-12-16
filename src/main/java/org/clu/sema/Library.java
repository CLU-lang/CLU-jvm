package org.clu.sema;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Properties;

import org.clu.diag.Diagnostic;
import org.clu.LanguageOptions;
import org.clu.parse.ParseResult;
import org.clu.parse.Parser;
import org.clu.source.SourceText;

/**
 * The library: the interface specifications of the built-in types and of the routines that are
 * implemented outside of CLU, and the library modules that are written in CLU. It is read once
 * from the resources in {@code org/clu/lib}.
 *
 * <p>There are two forms of the library. The full library ({@link #get()}) analyzes the sources
 * of the library modules written in CLU, bodies included. The front of the library
 * ({@link #front()}) has only their interfaces, which the build writes to
 * {@code org/clu/lib/bundled/} together with the classes of the modules: a program that is run
 * on the JVM is checked against the interfaces, which is much faster than checking the bodies,
 * and takes the classes as they are. The two forms have distinct symbols; a program is analyzed
 * with one of them ({@link Program#library()}).
 */
public final class Library {

    private static final String DIRECTORY = "/org/clu/lib/";
    /** Where the build writes the interfaces and the classes of the library modules written in CLU. */
    public static final String BUNDLED = "org/clu/lib/bundled/";
    /** The facts of the bundled library: the hash of the library it was made from, see {@link #sourceHash()}. */
    public static final String BUNDLED_PROPERTIES = BUNDLED + "library.properties";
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
        static final Library INSTANCE = new Library(false, LanguageOptions.DEFAULT);
    }

    private static final class FrontHolder {
        static final Library INSTANCE = isBundled() ? new Library(true, LanguageOptions.DEFAULT) : Holder.INSTANCE;
    }

    private static String sourceHash;

    final Scope scope = new Scope(null, Scope.Level.LIBRARY);
    private final boolean interfaces;
    private final List<Analysis> specifications = new ArrayList<>();
    private final List<Analysis> sources = new ArrayList<>();

    /** The full library, with the bodies of the modules written in CLU. */
    public static Library get() {
        return Holder.INSTANCE;
    }

    /**
     * The front of the library: the modules written in CLU as interfaces, without bodies. If the
     * build has not written the interfaces of this library, it is the full library.
     */
    public static Library front() {
        return FrontHolder.INSTANCE;
    }

    /**
     * Whether the build has written the interfaces and the classes of the library modules
     * written in CLU, from the library as it is now.
     */
    public static boolean isBundled() {
        Properties p = bundledProperties();
        return p != null && sourceHash().equals(p.getProperty("library"));
    }

    private static Properties bundledProperties() {
        Properties p = new Properties();
        try (InputStream in = Library.class.getResourceAsStream("/" + BUNDLED_PROPERTIES)) {
            if (in == null) {
                return null;
            }
            p.load(in);
        } catch (IOException e) {
            return null;
        }
        return p;
    }

    /**
     * A hash of the names and the texts of the resources the library is read from.
     *
     * <p>In a jar file that the build made, the hash is the one the build wrote with the bundled
     * library, which it made from the same resources: reading and hashing the resources would
     * take a good part of the start of a program. In a directory of classes, where the
     * resources may have changed since the build, it is computed.
     */
    public static synchronized String sourceHash() {
        if (sourceHash == null) {
            Properties p = bundledInSameJar() ? bundledProperties() : null;
            if (p != null && p.getProperty("library") != null) {
                sourceHash = p.getProperty("library");
                return sourceHash;
            }
            try {
                MessageDigest d = MessageDigest.getInstance("SHA-256");
                for (String name : resources()) {
                    d.update(name.getBytes(StandardCharsets.UTF_8));
                    d.update((byte) 0);
                    d.update(read(name).text().getBytes(StandardCharsets.ISO_8859_1));
                    d.update((byte) 0);
                }
                sourceHash = HexFormat.of().formatHex(d.digest(), 0, 16);
            } catch (NoSuchAlgorithmException e) {
                throw new IllegalStateException(e);
            }
        }
        return sourceHash;
    }

    /** Whether this class and the bundled library are in the same jar file. */
    private static boolean bundledInSameJar() {
        java.net.URL self = Library.class.getResource("Library.class");
        java.net.URL bundled = Library.class.getResource("/" + BUNDLED_PROPERTIES);
        if (self == null || bundled == null || !self.getProtocol().equals("jar") || !bundled.getProtocol().equals("jar")) {
            return false;
        }
        String a = self.toString();
        String b = bundled.toString();
        int i = a.indexOf("!/");
        int j = b.indexOf("!/");
        return i > 0 && j > 0 && a.substring(0, i).equals(b.substring(0, j));
    }

    /** The name of the bundled interface of a library module written in CLU. */
    public static String interfaceName(String source) {
        return source.substring(0, source.length() - ".clu".length()) + ".spc";
    }

    /**
     * The full library checked with other language options. The library is checked with the
     * default options, a 32-bit {@code int}, also for a program with a 64-bit {@code int}: the
     * width enters the check only through the range of integer literals, which is the narrower
     * one at 32 bits, and the constants of the library are not folded here: the lowered
     * program computes them, with its own width. {@code LibraryWidthTest} checks that the library means the
     * same at both widths.
     */
    static Library checkedWith(LanguageOptions options) {
        return new Library(false, options);
    }

    private Library(boolean interfaces, LanguageOptions options) {
        this.interfaces = interfaces;
        List<Checker> checkers = new ArrayList<>();
        List<Analysis> all = new ArrayList<>();
        for (String name : SPECIFICATIONS) {
            Analysis a = new Analysis(Parser.parse(read(name), options));
            specifications.add(a);
            all.add(a);
            Checker c = new Checker(a, scope, true, true);
            c.options(options);
            checkers.add(c);
        }
        for (String name : SOURCES) {
            SourceText text = interfaces ? bundled(interfaceName(name)) : read(name);
            Analysis a = new Analysis(Parser.parse(text, options));
            sources.add(a);
            all.add(a);
            Checker c = new Checker(a, scope, true, interfaces);
            c.options(options);
            checkers.add(c);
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

    private static SourceText bundled(String name) {
        try (InputStream in = Library.class.getResourceAsStream("/" + BUNDLED + name)) {
            if (in == null) {
                throw new IllegalStateException("missing resource " + BUNDLED + name);
            }
            return new SourceText(name, new String(in.readAllBytes(), StandardCharsets.ISO_8859_1));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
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

    /** The names of the library modules written in CLU, among {@link #resources()}. */
    public static List<String> sourceNames() {
        return SOURCES;
    }

    /** Whether this is the full library, with the bodies of the modules written in CLU. */
    public boolean hasBodies() {
        return !interfaces;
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

    /**
     * The analyses of the library modules that are written in CLU: of their sources, or of their
     * interfaces in the front of the library.
     */
    public List<Analysis> sources() {
        return List.copyOf(sources);
    }
}
