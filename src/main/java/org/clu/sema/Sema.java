package org.clu.sema;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.clu.LanguageOptions;
import org.clu.diag.Diagnostic;
import org.clu.parse.ParseResult;
import org.clu.source.SourceResolver;
import org.clu.source.Span;

/** The static analysis: name resolution and type checking. */
public final class Sema {

    /** What a compilation unit is in the set of units that are analyzed together. */
    public enum Role {
        /** The program: the unit that defines {@code start_up}. */
        PROGRAM,
        /** A library unit: modules with their implementations. */
        LIBRARY,
        /**
         * An interface unit: the headings of modules, without bodies. If another unit implements
         * a module, the interface must agree with the implementation.
         */
        INTERFACE
    }

    /** A parsed compilation unit and its role. */
    public record Unit(ParseResult parse, Role role) {
    }

    private Sema() {
    }

    /**
     * Analyzes a parsed source text. The analysis works on any tree, also on one with syntax
     * errors; what could not be parsed is skipped.
     */
    public static Analysis analyze(ParseResult parse) {
        return analyze(parse, LanguageOptions.DEFAULT, SourceResolver.FILES);
    }

    /**
     * Analyzes a parsed source text whose {@code # include} directives are resolved with
     * {@code resolver}; the included files are parsed with {@code options}.
     */
    public static Analysis analyze(ParseResult parse, LanguageOptions options, SourceResolver resolver) {
        return analyze(List.of(new Unit(parse, Role.PROGRAM)), options, resolver).main();
    }

    /**
     * Analyzes compilation units together. The modules of all units share one name space, so a
     * unit can use the modules of every other unit, whatever the order of the units; the
     * top-level equates of a unit are visible only in that unit. A module of a unit hides a
     * module of the bundled library with the same name. If there is a program unit, only it may
     * define {@code start_up}.
     *
     * <p>A module that has only an interface is listed in {@link Program#missingImplementations()}.
     *
     * @param units at most one of them is the program
     */
    public static Program analyze(List<Unit> units, LanguageOptions options, SourceResolver resolver) {
        return analyze(units, options, resolver, Library.get());
    }

    /**
     * Analyzes compilation units together, like {@link #analyze(List, LanguageOptions, SourceResolver)},
     * with a given form of the library: the full library, or its front, which has the library
     * modules written in CLU without their bodies.
     */
    public static Program analyze(List<Unit> units, LanguageOptions options, SourceResolver resolver,
            Library library) {
        Scope global = new Scope(library.scope, Scope.Level.GLOBAL);
        List<Analysis> analyses = new ArrayList<>();
        List<Checker> checkers = new ArrayList<>();
        Analysis main = null;
        for (Unit unit : units) {
            Analysis analysis = new Analysis(unit.parse());
            analysis.library = library;
            if (unit.role() == Role.PROGRAM) {
                if (main != null) {
                    throw new IllegalArgumentException("more than one program unit");
                }
                main = analysis;
            }
            Checker checker = new Checker(analysis, global, false, unit.role() == Role.INTERFACE);
            checker.allowIncludes(unit.parse().source(), resolver, options);
            analyses.add(analysis);
            checkers.add(checker);
            if (unit.role() == Role.INTERFACE) {
                checkWidth(analysis, options);
            }
        }
        // Implementations first: an interface unit must know which of its modules have one.
        for (boolean interfaces : new boolean[] { false, true }) {
            for (int i = 0; i < units.size(); i++) {
                if ((units.get(i).role() == Role.INTERFACE) == interfaces) {
                    checkers.get(i).collect(units.get(i).parse().unit());
                    if (main != null && units.get(i).role() != Role.PROGRAM) {
                        checkers.get(i).forbidStartUp();
                    }
                }
            }
        }
        checkers.forEach(Checker::declareParameters);
        checkers.forEach(Checker::clusterRequirements);
        checkers.forEach(Checker::signatures);
        checkers.forEach(Checker::conformance);
        checkers.forEach(Checker::checkBodies);
        for (int i = 0; i < units.size(); i++) {
            checkers.get(i).checkEquates(units.get(i).parse().unit());
        }
        List<String> missing = new ArrayList<>();
        checkers.forEach(c -> missing.addAll(c.unimplemented()));
        missing.sort(null);
        return new Program(analyses, main, missing, library);
    }

    private static final Pattern WIDTH = Pattern.compile("(?m)^%[ \\t]*int-bits:[ \\t]*(\\d+)[ \\t]*\\r?$");

    /**
     * An interface that was written for one width of {@code int} cannot be used with the other:
     * reports a header line {@code % int-bits: N} that disagrees with the options.
     */
    private static void checkWidth(Analysis analysis, LanguageOptions options) {
        Matcher m = WIDTH.matcher(analysis.parse().source().text());
        if (m.find() && !m.group(1).equals(String.valueOf(options.intBits()))) {
            analysis.diagnostics.add(Diagnostic.error(new Span(m.start(), m.end()), "this interface is for a "
                    + m.group(1) + "-bit int, but the program is checked with a " + options.intBits() + "-bit int"));
        }
    }
}
