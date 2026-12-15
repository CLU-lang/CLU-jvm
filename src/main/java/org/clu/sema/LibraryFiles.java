package org.clu.sema;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/**
 * The library units named on a command line with {@code --lib} or in the settings of an editor:
 * which files they stand for and what role each file has. The command line and the language
 * server use this class, so that both treat the same list of names alike.
 */
public final class LibraryFiles {

    /** The entry that marks a directory or jar file as a set of compiled units. */
    public static final String COMPILED_UNITS_ENTRY = "META-INF/clu/units";

    private LibraryFiles() {
    }

    /**
     * Whether a path names a set of compiled units: a directory with the entry
     * {@link #COMPILED_UNITS_ENTRY}, or a jar file. Such a set has no source text.
     */
    public static boolean isCompiledSet(Path path) {
        if (Files.isDirectory(path)) {
            return Files.isRegularFile(path.resolve(COMPILED_UNITS_ENTRY));
        }
        return path.getFileName() != null && path.getFileName().toString().endsWith(".jar");
    }

    /** Whether a file is a source unit: a {@code .clu} or a {@code .spc} file. */
    public static boolean isUnit(Path file) {
        Path name = file.getFileName();
        return name != null && (name.toString().endsWith(".clu") || name.toString().endsWith(".spc"));
    }

    /** The role of a library unit: a {@code .spc} file is an interface, any other file a library unit. */
    public static Sema.Role role(Path file) {
        return file.toString().endsWith(".spc") ? Sema.Role.INTERFACE : Sema.Role.LIBRARY;
    }

    /**
     * The source files that library names stand for, in order and without duplicates: a file
     * stands for itself, a directory for its {@code .clu} and {@code .spc} files in the order of
     * their names. Sets of compiled units must have been taken out before.
     *
     * @param paths    the names
     * @param excluded files that are not library units even if a name covers them, such as the
     *                 program itself
     * @throws IOException if a name is not a source unit or a directory, or cannot be read; the
     *                     message says which
     */
    public static List<Path> expand(List<Path> paths, List<Path> excluded) throws IOException {
        List<Path> files = new ArrayList<>();
        for (Path path : paths) {
            List<Path> found = new ArrayList<>();
            if (Files.isDirectory(path)) {
                try (Stream<Path> entries = Files.list(path)) {
                    entries.filter(f -> isUnit(f) && Files.isRegularFile(f)).sorted().forEach(found::add);
                } catch (IOException e) {
                    throw new IOException("cannot read " + path + ": " + e.getMessage(), e);
                }
            } else if (!Files.exists(path)) {
                throw new IOException("no such file: " + path);
            } else if (!isUnit(path)) {
                throw new IOException("not a .clu or .spc file: " + path);
            } else {
                found.add(path);
            }
            for (Path f : found) {
                if (excluded.stream().noneMatch(g -> isSame(f, g)) && files.stream().noneMatch(g -> isSame(f, g))) {
                    files.add(f);
                }
            }
        }
        return files;
    }

    /** Whether two paths name the same file. */
    public static boolean isSame(Path a, Path b) {
        try {
            return Files.isSameFile(a, b);
        } catch (IOException e) {
            return a.toAbsolutePath().normalize().equals(b.toAbsolutePath().normalize());
        }
    }
}
