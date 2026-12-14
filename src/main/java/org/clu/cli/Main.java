package org.clu.cli;

import java.io.BufferedOutputStream;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.clu.LanguageOptions;
import org.clu.diag.Diagnostic;
import org.clu.interp.Interpreter;
import org.clu.interp.World;
import org.clu.parse.AstPrinter;
import org.clu.parse.ParseResult;
import org.clu.parse.Parser;
import org.clu.sema.Analysis;
import org.clu.sema.Sema;
import org.clu.source.SourceResolver;
import org.clu.source.SourceText;

/** Command line entry point: {@code java -jar clu-jvm.jar [options] prog.clu}. */
public final class Main {

    private static final String USAGE = """
            usage: clu [options] <source.clu> [arguments of the program]
              --check         check the program and report problems, do not run it
              --print         print the parsed program as CLU source text
              --int-bits=N    width of int: 32 (default, the reference language) or 64
            """;

    /** Exit status for a wrong command line or a file that cannot be read. */
    private static final int EXIT_USAGE = 2;
    /** Exit status for a program with errors. */
    private static final int EXIT_ERRORS = 1;
    /** Exit status if the implementation itself fails. */
    private static final int EXIT_INTERNAL = 3;
    /** The stack of the thread that runs the program; memory is committed only as it is used. */
    private static final long STACK_SIZE = 1L << 30;

    private Main() {
    }

    public static void main(String[] args) {
        PrintStream out = new PrintStream(new FileOutputStream(FileDescriptor.out), false);
        PrintStream err = new PrintStream(new FileOutputStream(FileDescriptor.err), true);
        int status = run(args, out, err);
        out.flush();
        System.exit(status);
    }

    /** Runs the command line and returns the exit status. */
    public static int run(String[] args, PrintStream out, PrintStream err) {
        boolean check = false;
        boolean print = false;
        int intBits = 32;
        String file = null;
        List<String> programArgs = new ArrayList<>();
        for (String arg : args) {
            if (file != null) {
                programArgs.add(arg);
            } else if (arg.equals("--check")) {
                check = true;
            } else if (arg.equals("--print")) {
                print = true;
            } else if (arg.equals("--int-bits=32")) {
                intBits = 32;
            } else if (arg.equals("--int-bits=64")) {
                intBits = 64;
            } else if (arg.startsWith("-")) {
                err.print(USAGE);
                return EXIT_USAGE;
            } else {
                file = arg;
            }
        }
        if (file == null) {
            err.print(USAGE);
            return EXIT_USAGE;
        }
        SourceText source;
        try {
            source = SourceText.read(Path.of(file));
        } catch (NoSuchFileException e) {
            err.println("clu: no such file: " + file);
            return EXIT_USAGE;
        } catch (IOException e) {
            err.println("clu: cannot read " + file + ": " + e.getMessage());
            return EXIT_USAGE;
        }
        LanguageOptions options = new LanguageOptions(intBits);
        ParseResult result = Parser.parse(source, options);
        for (Diagnostic d : result.diagnostics()) {
            err.println(d.format(source));
        }
        if (result.hasErrors()) {
            return EXIT_ERRORS;
        }
        if (print) {
            out.print(AstPrinter.print(result.unit()));
            return 0;
        }
        Analysis analysis = Sema.analyze(result, options, SourceResolver.FILES);
        for (Diagnostic d : analysis.diagnostics()) {
            err.println(d.format(source));
        }
        if (analysis.hasErrors()) {
            return EXIT_ERRORS;
        }
        if (check) {
            return 0;
        }
        if (!Interpreter.hasStartUp(analysis)) {
            err.println("clu: " + file + " has no procedure start_up");
            return EXIT_ERRORS;
        }
        OutputStream stdout = new BufferedOutputStream(out, 1 << 16);
        World world = new World(System.in, stdout, err, Path.of("").toAbsolutePath(), programArgs);
        Interpreter interpreter = new Interpreter(analysis, world, options);
        // A CLU program may recurse deeply, and every CLU invocation takes several Java frames.
        int[] status = { EXIT_INTERNAL };
        Throwable[] crash = { null };
        Thread thread = new Thread(null, () -> {
            try {
                status[0] = interpreter.run();
            } catch (RuntimeException | Error e) {
                crash[0] = e;
            }
        }, "clu-program", STACK_SIZE);
        thread.start();
        try {
            thread.join();
        } catch (InterruptedException e) {
            thread.interrupt();
            Thread.currentThread().interrupt();
        }
        if (crash[0] != null) {
            try {
                stdout.flush();
            } catch (IOException e) {
                // nothing more to do
            }
            err.println("clu: internal error: " + crash[0]);
            StackTraceElement[] trace = crash[0].getStackTrace();
            for (int i = 0; i < Math.min(trace.length, 8); i++) {
                err.println("    at " + trace[i]);
            }
        }
        return status[0];
    }
}
