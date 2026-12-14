package org.clu.interp;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import org.clu.LanguageOptions;
import org.clu.diag.Diagnostic;
import org.clu.ir.Unsupported;
import org.clu.jvm.JvmProgram;
import org.clu.parse.ParseResult;
import org.clu.parse.Parser;
import org.clu.rt.World;
import org.clu.sema.Analysis;
import org.clu.sema.Sema;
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
        JVM;

        /** The suffix of the names of pass lists and reports of this back end. */
        String suffix() {
            return this == INTERP ? "" : "-jvm";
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
        List<Sema.Unit> units = new java.util.ArrayList<>();
        units.add(new Sema.Unit(Parser.parse(source, options), Sema.Role.PROGRAM));
        for (SourceText library : libraries) {
            units.add(new Sema.Unit(Parser.parse(library, options), Sema.Role.LIBRARY));
        }
        org.clu.sema.Program analysis = Sema.analyze(units, options, org.clu.source.SourceResolver.FILES);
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
        if (backend == Backend.JVM) {
            try {
                status = JvmProgram.run(analysis, world, JvmProgram.Options.of(options).withVerify(true));
            } catch (Unsupported e) {
                return new Result(UNSUPPORTED, out.toByteArray(),
                        e.getMessage().getBytes(java.nio.charset.StandardCharsets.ISO_8859_1));
            }
        } else {
            status = new Interpreter(analysis, world, options).run();
        }
        return new Result(status, out.toByteArray(), err.toByteArray());
    }
}
