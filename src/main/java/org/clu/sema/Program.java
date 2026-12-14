package org.clu.sema;

import java.util.List;

/**
 * The result of the static analysis of several compilation units that were checked together:
 * a program with its library units, or a set of library units.
 */
public final class Program {

    private final List<Analysis> units;
    private final Analysis main;
    private final List<String> missing;
    private final Library library;

    Program(List<Analysis> units, Analysis main, List<String> missing, Library library) {
        this.units = List.copyOf(units);
        this.main = main;
        this.missing = List.copyOf(missing);
        this.library = library;
    }

    /** A program that consists of one unit, analyzed with the full library. */
    public static Program of(Analysis main) {
        return new Program(List.of(main), main, List.of(), main.library());
    }

    /** The form of the library the units were analyzed with. */
    public Library library() {
        return library;
    }

    /** The analyses of the units, in the order in which the units were given. */
    public List<Analysis> units() {
        return units;
    }

    /** The analysis of the program unit, or {@code null} if only library units were analyzed. */
    public Analysis main() {
        return main;
    }

    /** Whether a unit has a lexical, syntactic or semantic error. */
    public boolean hasErrors() {
        return units.stream().anyMatch(Analysis::hasErrors);
    }

    /**
     * The names of the modules that have an interface but no implementation, in alphabetical
     * order. A program with such modules can be checked but not run.
     */
    public List<String> missingImplementations() {
        return missing;
    }
}
