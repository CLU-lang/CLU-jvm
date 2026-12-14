package org.clu.jvm;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.stream.Stream;

import org.clu.LanguageOptions;
import org.clu.ir.Ir;
import org.clu.sema.Analysis;
import org.clu.sema.InterfaceWriter;
import org.clu.sema.Library;
import org.clu.sema.Program;
import org.clu.sema.Sema;
import org.clu.sema.Symbol;
import org.clu.source.SourceResolver;

/**
 * The library modules written in CLU as the build compiles them: their interfaces, of which the
 * front of the library is made ({@link Library#front()}), and their classes for each width of
 * {@code int}. The classes are those of the modules without parameters and what they need; an
 * instance of a parameterized module, and the copy of an iterator for a loop over it, are
 * generated when a program needs them, from the sources of the library.
 *
 * <pre>
 * org/clu/lib/bundled/library.properties   library: the hash of the library sources ({@link Library#sourceHash()})
 *                                          abi: the conventions of the code ({@link Units#abi()})
 * org/clu/lib/bundled/NAME.spc             the interface of the module NAME.clu
 * org/clu/lib/bundled/BITS/index           the classes for a BITS-bit int, one name per line, and
 *                                          "name key" for each name that is a hash of its key
 * org/clu/lib/bundled/BITS/clu/i/NAME.class
 * </pre>
 *
 * <p>The build runs {@link #main} after compiling the Java sources ({@code mvn process-classes}).
 */
public final class BundledLibrary {

    private static final int[] WIDTHS = { 32, 64 };
    private static final Map<Integer, BundledLibrary> CACHE = new HashMap<>();

    private final String directory;
    private final java.util.Set<String> classes;
    /** The key of each name of a class that the classes name which is a hash of the key. */
    private final Map<String, String> hashed;

    private BundledLibrary(String directory, java.util.Set<String> classes, Map<String, String> hashed) {
        this.directory = directory;
        this.classes = classes;
        this.hashed = hashed;
    }

    /**
     * The classes of the library for an {@code int} of {@code bits} bits, or {@code null} if the
     * build did not compile them from the library and with the generator as they are now.
     */
    static synchronized BundledLibrary forWidth(int bits) {
        if (CACHE.containsKey(bits)) {
            return CACHE.get(bits);
        }
        BundledLibrary library = null;
        Properties p = properties();
        if (p != null && Library.sourceHash().equals(p.getProperty("library"))
                && Units.abi().equals(p.getProperty("abi"))) {
            String dir = Library.BUNDLED + bits + "/";
            byte[] index = resource(dir + "index");
            if (index != null) {
                java.util.Set<String> classes = new java.util.HashSet<>();
                Map<String, String> hashed = new HashMap<>();
                for (String line : new String(index, StandardCharsets.ISO_8859_1).split("\n")) {
                    int blank = line.indexOf(' ');
                    if (blank > 0) {
                        hashed.put(line.substring(0, blank), line.substring(blank + 1));
                    } else if (!line.isEmpty()) {
                        classes.add(line);
                    }
                }
                library = new BundledLibrary(dir, classes, hashed);
            }
        }
        CACHE.put(bits, library);
        return library;
    }

    private static Properties properties() {
        byte[] bytes = resource(Library.BUNDLED_PROPERTIES);
        if (bytes == null) {
            return null;
        }
        Properties p = new Properties();
        try {
            p.load(new java.io.ByteArrayInputStream(bytes));
        } catch (IOException e) {
            return null;
        }
        return p;
    }

    private static byte[] resource(String path) {
        try (InputStream in = BundledLibrary.class.getResourceAsStream("/" + path)) {
            return in == null ? null : in.readAllBytes();
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read the resource " + path, e);
        }
    }

    /** Whether the library has a class. */
    boolean has(String className) {
        return classes.contains(className);
    }

    /** The bytes of a class of the library, or {@code null}. */
    byte[] findClass(String className) {
        if (!classes.contains(className)) {
            return null;
        }
        byte[] bytes = resource(directory + className.replace('.', '/') + ".class");
        if (bytes == null) {
            throw new IllegalStateException("the class " + className + " of the library is missing");
        }
        return bytes;
    }

    /** The key of a class of the library whose name is a hash of its key, or {@code null}. */
    String hashedKey(String className) {
        return hashed.get(className);
    }

    /** The number of classes. */
    int size() {
        return classes.size();
    }

    // ---------------------------------------------------------------- the build

    /**
     * Writes the interfaces and the classes of the library modules written in CLU below a
     * directory of classes.
     *
     * @param args the directory of the compiled classes, {@code target/classes}
     */
    public static void main(String[] args) throws IOException {
        if (args.length != 1) {
            System.err.println("usage: BundledLibrary CLASSES-DIRECTORY");
            System.exit(2);
        }
        Path root = Path.of(args[0]).resolve(Library.BUNDLED);
        delete(root);
        Files.createDirectories(root);
        List<Analysis> sources = Library.get().sources();
        List<String> names = Library.sourceNames();
        for (int i = 0; i < names.size(); i++) {
            put(root.resolve(Library.interfaceName(names.get(i))),
                    InterfaceWriter.write(sources.get(i), LanguageOptions.DEFAULT, true).getBytes(StandardCharsets.ISO_8859_1));
        }
        StringBuilder counts = new StringBuilder();
        for (int bits : WIDTHS) {
            Map<String, String> keys = new java.util.TreeMap<>();
            Map<String, byte[]> classes = compile(new LanguageOptions(bits), keys);
            StringBuilder index = new StringBuilder();
            for (Map.Entry<String, byte[]> c : classes.entrySet()) {
                put(root.resolve(bits + "/" + c.getKey().replace('.', '/') + ".class"), c.getValue());
                index.append(c.getKey()).append('\n');
            }
            for (Map.Entry<String, String> k : keys.entrySet()) {
                if (Names.isHashed(k.getKey())) {
                    index.append(k.getKey()).append(' ').append(k.getValue()).append('\n');
                }
            }
            put(root.resolve(bits + "/index"), index.toString().getBytes(StandardCharsets.ISO_8859_1));
            counts.append(bits).append("-bit: ").append(classes.size()).append(" classes; ");
        }
        // Written last: a library whose build stopped half way is not taken.
        String properties = "library=" + Library.sourceHash() + "\nabi=" + Units.abi() + "\n";
        put(root.resolve("library.properties"), properties.getBytes(StandardCharsets.ISO_8859_1));
        System.out.println("bundled library: " + sources.size() + " interfaces; " + counts);
    }

    /** Generates the classes of the modules without parameters, and the classes they need. */
    private static Map<String, byte[]> compile(LanguageOptions options, Map<String, String> keys) {
        Program program = Sema.analyze(List.of(), options, SourceResolver.FILES, Library.get());
        JvmProgram jvm = new JvmProgram(program, null, ClassPath.EMPTY, null,
                JvmProgram.Options.of(options).withVerify(true).withDecode(false).withBundled(false));
        Realm front = jvm.front();
        for (Analysis a : program.library().sources()) {
            for (Symbol.Routine r : a.routines()) {
                if (!r.isIter() && r.params().isEmpty() && (r.owner() == null || r.owner().params().isEmpty())) {
                    front.classFor(new Ir.Instance(r, List.of(), List.of()));
                }
            }
        }
        Map<String, byte[]> classes = Units.closure(jvm, spec -> true);
        keys.putAll(jvm.keys());
        return classes;
    }

    private static void put(Path file, byte[] bytes) throws IOException {
        Files.createDirectories(file.getParent());
        try (OutputStream o = Files.newOutputStream(file)) {
            o.write(bytes);
        }
    }

    private static void delete(Path dir) throws IOException {
        if (Files.exists(dir)) {
            try (Stream<Path> s = Files.walk(dir)) {
                for (Path f : s.sorted(Comparator.reverseOrder()).toList()) {
                    Files.delete(f);
                }
            }
        }
    }
}
