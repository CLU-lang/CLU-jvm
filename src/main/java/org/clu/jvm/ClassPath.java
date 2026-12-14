package org.clu.jvm;

import java.util.List;

/** The sets of compiled units a program uses, searched in order for the classes of the program. */
public final class ClassPath {

    /** No compiled units. */
    public static final ClassPath EMPTY = new ClassPath(List.of());

    private final List<CompiledSet> sets;

    public ClassPath(List<CompiledSet> sets) {
        this.sets = List.copyOf(sets);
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
        return null;
    }

    /** The key of a class whose name is a hash of its key, from the tables of the compiled units, or {@code null}. */
    String hashedKey(String className) {
        for (CompiledSet s : sets) {
            String key = s.hashedKey(className);
            if (key != null) {
                return key;
            }
        }
        return null;
    }
}
