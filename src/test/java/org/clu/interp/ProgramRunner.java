package org.clu.interp;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.clu.LanguageOptions;
import org.clu.diag.Diagnostic;
import org.clu.ir.Unsupported;
import org.clu.jvm.CompiledSet;
import org.clu.jvm.JvmProgram;
import org.clu.jvm.Units;
import org.clu.parse.ParseResult;
import org.clu.parse.Parser;
import org.clu.rt.World;
import org.clu.sema.Analysis;
import org.clu.sema.Library;
import org.clu.sema.Sema;
import org.clu.source.SourceResolver;
import org.clu.source.SourceText;

/** Runs a CLU program in this JVM and captures what it writes. */
final class ProgramRunner {

    /**
     * @param status the exit status, or -1 if the program has errors
     * @param out    standard output
     * @param err    standard error, or the error messages of the compiler
     */
    record Result(int status, byte[] out, byte[] err) {

        String outText() {
            return new String(out, java.nio.charset.StandardCharsets.ISO_8859_1);
        }

        String errText() {
            return new String(err, java.nio.charset.StandardCharsets.ISO_8859_1);
        }
    }

    /** How a program runs. */
    enum Backend {
        /** The tree-walking interpreter. */
        INTERP,
        /** Translated to JVM classes; every generated class goes through the verifier. */
        JVM,
        /** As {@link #JVM}, but every class is made from its key alone, as for a compiled class. */
        JVM_KEYS,
        /** As {@link #JVM}, with the library units compiled ahead of time and the program from source. */
        JVM_LIBRARIES,
        /** As {@link #JVM}, with all units, the program among them, compiled ahead of time. */
        JVM_COMPILED,
        /**
         * As {@link #JVM}, with every statement in a method of its own, to test cutting large
         * methods; the classes of the library are made from its sources, so they are cut too.
         */
        JVM_CUT,
        /**
         * The interpreter in debug mode, as under the debugger, with a hook that looks at every
         * statement and at the stack but never pauses; it uses the pass lists of the interpreter.
         */
        INTERP_DEBUG;

        /** The suffix of the names of the pass lists of this back end. */
        String suffix() {
            return isJvm() ? "-jvm" : "";
        }

        /** The suffix of the names of the reports of this back end. */
        String reportSuffix() {
            return switch (this) {
                case INTERP -> "";
                case INTERP_DEBUG -> "-debug";
                case JVM -> "-jvm";
                case JVM_KEYS -> "-jvm-keys";
                case JVM_LIBRARIES -> "-jvm-libraries";
                case JVM_COMPILED -> "-jvm-compiled";
                case JVM_CUT -> "-jvm-cut";
            };
        }

        boolean isJvm() {
            return this != INTERP && this != INTERP_DEBUG;
        }

        /** The interpreter and the bytecode back end, which the differential tests compare. */
        static List<Backend> basic() {
            return List.of(INTERP, JVM);
        }
    }

    /**
     * A debugger that never pauses: it checks at every statement that the stack is consistent,
     * as a debugger would read it.
     */
    private static final class Watcher implements Debugging {
        private long steps;

        @Override
        public void step(Activation top, String signal) {
            if (top.offset() < 0 || top.isLibrary() || top.source().position(top.offset()).line() < 1) {
                throw new IllegalStateException("a bad statement in " + top.name());
            }
            if ((++steps & 1023) == 0) {
                for (Activation a = top; a != null; a = a.caller()) {
                    if (a.caller() != null && a.caller().depth() != a.depth() - 1) {
                        throw new IllegalStateException("a bad stack at " + a.name());
                    }
                    a.name();
                }
            }
        }

        @Override
        public void failure(Activation top, org.clu.rt.CluSignal failure) {
            if (top == null || !failure.isFailure()) {
                throw new IllegalStateException("a bad failure report");
            }
        }
    }

    /** The exit status of a result if the bytecode back end does not translate the program yet. */
    static final int UNSUPPORTED = -2;

    private ProgramRunner() {
    }

    static Result run(Path file, Path directory, byte[] stdin, List<String> arguments) throws IOException {
        return run(file, LanguageOptions.DEFAULT, directory, stdin, arguments);
    }

    static Result run(Path file, LanguageOptions options, Path directory, byte[] stdin, List<String> arguments)
            throws IOException {
        return run(SourceText.read(file), directory, options, stdin, arguments);
    }

    static Result run(String program) {
        return run(new SourceText("test", program), Path.of("."), LanguageOptions.DEFAULT, new byte[0], List.of());
    }

    static Result run(SourceText source, Path directory, LanguageOptions options, byte[] stdin,
            List<String> arguments) {
        return run(source, List.of(), directory, options, stdin, arguments);
    }

    /** Runs a program made of several units, given as name and text; the first unit is the program. */
    static Result runUnits(String... namesAndTexts) {
        List<SourceText> units = new java.util.ArrayList<>();
        for (int i = 0; i < namesAndTexts.length; i += 2) {
            units.add(new SourceText(namesAndTexts[i], namesAndTexts[i + 1]));
        }
        return run(units.get(0), units.subList(1, units.size()), Path.of("."), LanguageOptions.DEFAULT, new byte[0],
                List.of());
    }

    /** Runs a program with its library units. */
    static Result run(SourceText source, List<SourceText> libraries, Path directory, LanguageOptions options,
            byte[] stdin, List<String> arguments) {
        return run(source, libraries, directory, options, stdin, arguments, Backend.INTERP);
    }

    /** Runs a program with its library units on the given back end. */
    static Result run(SourceText source, List<SourceText> libraries, Path directory, LanguageOptions options,
            byte[] stdin, List<String> arguments, Backend backend) {
        return run(source, libraries, directory, options, stdin, arguments, backend, null);
    }

    /**
     * Runs a program with its library units on the given back end; on the JVM, writes the class
     * files it loads to {@code dump} unless that is {@code null}.
     */
    static Result run(SourceText source, List<SourceText> libraries, Path directory, LanguageOptions options,
            byte[] stdin, List<String> arguments, Backend backend, Path dump) {
        List<Sema.Unit> units = new java.util.ArrayList<>();
        units.add(new Sema.Unit(Parser.parse(source, options), Sema.Role.PROGRAM));
        for (SourceText library : libraries) {
            units.add(new Sema.Unit(Parser.parse(library, options), Sema.Role.LIBRARY));
        }
        // On the JVM a program is checked against the front of the library, as the command line
        // does; the test of the keys generates the classes of the library from its sources.
        Units.Linked linked = backend.isJvm() && backend != Backend.JVM_KEYS
                ? Units.link(units, List.of(), options, SourceResolver.FILES, Library.front())
                : null;
        org.clu.sema.Program analysis = linked != null ? linked.front()
                : Sema.analyze(units, options, org.clu.source.SourceResolver.FILES);
        if (analysis.hasErrors() || !Interpreter.hasStartUp(analysis)) {
            StringBuilder messages = new StringBuilder();
            for (Analysis a : analysis.units()) {
                SourceText text = a.parse().source();
                for (Diagnostic d : a.parse().diagnostics()) {
                    messages.append(d.format(text)).append('\n');
                }
                for (Diagnostic d : a.diagnostics()) {
                    messages.append(d.format(text)).append('\n');
                }
            }
            if (messages.isEmpty()) {
                messages.append("no procedure start_up\n");
            }
            return new Result(-1, new byte[0], messages.toString().getBytes(java.nio.charset.StandardCharsets.ISO_8859_1));
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        World world = new World(new ByteArrayInputStream(stdin), out, err, directory, arguments);
        int status;
        if (backend.isJvm()) {
            JvmProgram.Options jvm = JvmProgram.Options.of(options).withCancellable(true).withVerify(true)
                    .withDecode(backend == Backend.JVM_KEYS)
                    .withBundled(backend != Backend.JVM_KEYS && backend != Backend.JVM_CUT)
                    .withCutEvery(backend == Backend.JVM_CUT);
            if (dump != null) {
                jvm = jvm.withDump(dump);
            }
            try {
                if (backend == Backend.JVM_LIBRARIES && units.size() > 1 || backend == Backend.JVM_COMPILED) {
                    status = runCompiled(units, backend == Backend.JVM_COMPILED, options, world, jvm);
                } else if (linked != null) {
                    status = JvmProgram.run(linked.front(), linked.full(), linked.classPath(), world, jvm);
                } else {
                    status = JvmProgram.run(analysis, world, jvm);
                }
            } catch (Unsupported e) {
                return new Result(UNSUPPORTED, out.toByteArray(),
                        e.getMessage().getBytes(java.nio.charset.StandardCharsets.ISO_8859_1));
            }
        } else {
            status = new Interpreter(analysis, world, options,
                    backend == Backend.INTERP_DEBUG ? new Watcher() : null).run();
        }
        return new Result(status, out.toByteArray(), err.toByteArray());
    }

    /**
     * Compiles units ahead of time into a temporary directory and runs the program with them:
     * the library units only, with the program as their source, or all units.
     */
    private static int runCompiled(List<Sema.Unit> units, boolean all, LanguageOptions options, World world,
            JvmProgram.Options jvm) {
        Path dir = null;
        try {
            dir = Files.createTempDirectory("clu-compiled");
            List<ParseResult> compile = new java.util.ArrayList<>();
            List<Sema.Unit> uses = new java.util.ArrayList<>();
            for (Sema.Unit u : units) {
                if (all || u.role() != Sema.Role.PROGRAM) {
                    compile.add(u.parse());
                } else {
                    uses.add(u);
                }
            }
            Units.Compiled c = Units.compile(compile, uses, List.of(), options, SourceResolver.FILES, dir);
            if (!c.problems().isEmpty() || c.program().hasErrors()) {
                throw new IllegalStateException("the units do not compile: " + c.problems());
            }
            try (CompiledSet set = CompiledSet.open(dir)) {
                Units.Linked linked = Units.link(all ? List.of() : uses, List.of(set), options, SourceResolver.FILES,
                        Library.front());
                if (!linked.problems().isEmpty() || linked.front().hasErrors()) {
                    throw new IllegalStateException("the units do not link: " + linked.problems());
                }
                return JvmProgram.run(linked.front(), linked.full(), linked.classPath(), world, jvm);
            }
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        } finally {
            if (dir != null) {
                try (java.util.stream.Stream<Path> s = Files.walk(dir)) {
                    s.sorted(java.util.Comparator.reverseOrder()).forEach(f -> f.toFile().delete());
                } catch (IOException e) {
                    // a temporary directory that stays behind
                }
            }
        }
    }
}
