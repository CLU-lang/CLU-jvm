package org.clu.jvm;

import java.io.Closeable;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import org.clu.source.SourceText;

/**
 * A directory or jar file of units compiled ahead of time ({@code clu --compile}): the classes of
 * the units and, for each unit, its interface, its source and what it was compiled with.
 *
 * <pre>
 * META-INF/clu/units                  the names of the units, one per line
 * META-INF/clu/hashed                 "class key" for each class whose name is a hash of its key
 * META-INF/clu/UNIT/unit.properties   the facts of the unit (see {@link CompiledUnit})
 * META-INF/clu/UNIT/interface.spc     its interface, with the representations of its clusters
 * META-INF/clu/UNIT/source/FILE       its source
 * META-INF/clu/UNIT/include/N         the files it includes, named in unit.properties
 * clu/i/NAME.class                    the classes
 * </pre>
 */
public final class CompiledSet implements Closeable {

    static final String META = "META-INF/clu/";
    static final String UNITS = META + "units";
    static final String HASHED = META + "hashed";

    private final Path location;
    private final Path root;
    private final FileSystem zip;
    private List<CompiledUnit> units;
    private Map<String, String> hashed;

    private CompiledSet(Path location, Path root, FileSystem zip) {
        this.location = location;
        this.root = root;
        this.zip = zip;
    }

    /** Whether a path is a set of compiled units: a jar file, or a directory with a list of units. */
    public static boolean isCompiledSet(Path path) {
        if (Files.isDirectory(path)) {
            return Files.isRegularFile(path.resolve(UNITS));
        }
        return path.getFileName() != null && path.getFileName().toString().endsWith(".jar");
    }

    /** Opens a set of compiled units. */
    public static CompiledSet open(Path path) throws IOException {
        if (Files.isDirectory(path)) {
            if (!Files.isRegularFile(path.resolve(UNITS))) {
                throw new IOException(path + " is not a directory of compiled units");
            }
            return new CompiledSet(path, path, null);
        }
        if (!Files.isRegularFile(path)) {
            throw new NoSuchFileException(path.toString());
        }
        FileSystem fs = FileSystems.newFileSystem(path);
        Path root = fs.getPath("/");
        if (!Files.isRegularFile(root.resolve(UNITS))) {
            fs.close();
            throw new IOException(path + " has no compiled units");
        }
        return new CompiledSet(path, root, fs);
    }

    /** Where the set is, for messages. */
    public Path location() {
        return location;
    }

    /** The units of the set. */
    public List<CompiledUnit> units() {
        if (units == null) {
            List<CompiledUnit> list = new ArrayList<>();
            for (String name : lines(UNITS)) {
                if (!name.isBlank()) {
                    list.add(readUnit(name.strip()));
                }
            }
            units = List.copyOf(list);
        }
        return units;
    }

    private CompiledUnit readUnit(String name) {
        String dir = META + name + "/";
        Properties p = new Properties();
        try (var in = Files.newInputStream(root.resolve(dir + "unit.properties"))) {
            p.load(in);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read the unit " + name + " of " + location, e);
        }
        String source = p.getProperty("source", name + ".clu");
        Map<String, String> includes = new java.util.LinkedHashMap<>();
        int count = Integer.parseInt(p.getProperty("include.count", "0"));
        for (int i = 1; i <= count; i++) {
            includes.put(p.getProperty("include." + i), dir + "include/" + i);
        }
        return new CompiledUnit(this, name, p, dir + "interface.spc", dir + "source/" + source, includes);
    }

    /** The text of a file of the set, as ISO 8859-1 like all CLU sources. */
    String text(String path) {
        try {
            return new String(Files.readAllBytes(root.resolve(path)), StandardCharsets.ISO_8859_1);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read " + path + " of " + location, e);
        }
    }

    /** A file of the set as a source text whose name says where it is. */
    SourceText source(String path) {
        return new SourceText(location + "!/" + path, text(path));
    }

    private List<String> lines(String path) {
        return text(path).lines().toList();
    }

    /** The bytes of a class of the set, or {@code null}. */
    byte[] findClass(String className) {
        Path file = root.resolve(className.replace('.', '/') + ".class");
        if (!Files.isRegularFile(file)) {
            return null;
        }
        try {
            return Files.readAllBytes(file);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read " + file + " of " + location, e);
        }
    }

    /** The key of a class whose name is a hash of its key, or {@code null}. */
    String hashedKey(String className) {
        if (hashed == null) {
            Map<String, String> map = new HashMap<>();
            if (Files.isRegularFile(root.resolve(HASHED))) {
                for (String line : lines(HASHED)) {
                    int blank = line.indexOf(' ');
                    if (blank > 0) {
                        map.put(line.substring(0, blank), line.substring(blank + 1));
                    }
                }
            }
            hashed = map;
        }
        return hashed.get(className);
    }

    @Override
    public void close() throws IOException {
        if (zip != null) {
            zip.close();
        }
    }

    @Override
    public String toString() {
        return location.toString();
    }
}
