package org.clu.jvm;

import java.util.List;

/** The sets of compiled units a program uses, searched in order for the classes of the program. */
public final class ClassPath {

    /** No compiled units. */
    public static final ClassPath EMPTY = new ClassPath(List.of());

    private final List<CompiledSet> sets;
    /** The classes of the library that the build compiled, searched after the sets; or {@code null}. */
    private final BundledLibrary library;

    public ClassPath(List<CompiledSet> sets) {
        this(sets, null);
    }

    private ClassPath(List<CompiledSet> sets, BundledLibrary library) {
        this.sets = List.copyOf(sets);
        this.library = library;
    }

    /** These sets, followed by the classes of the library; the same path if {@code library} is {@code null}. */
    ClassPath withLibrary(BundledLibrary library) {
        return library == null || this.library != null ? this : new ClassPath(sets, library);
    }

    public List<CompiledSet> sets() {
        return sets;
    }

    /** The bytes of a class compiled ahead of time, or {@code null}. */
    byte[] find(String className) {
        for (CompiledSet s : sets) {
            byte[] b = s.findClass(className);
            if (b != null) {
                return b;
            }
        }
        return library == null ? null : library.findClass(className);
    }

    /** The key of a class whose name is a hash of its key, from the tables of the compiled units, or {@code null}. */
    String hashedKey(String className) {
        for (CompiledSet s : sets) {
            String key = s.hashedKey(className);
            if (key != null) {
                return key;
            }
        }
        return library == null ? null : library.hashedKey(className);
    }
}
