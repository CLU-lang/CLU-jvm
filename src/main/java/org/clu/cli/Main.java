package org.clu.cli;

import java.io.BufferedOutputStream;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import org.clu.LanguageOptions;
import org.clu.diag.Diagnostic;
import org.clu.interp.Interpreter;
import org.clu.interp.World;
import org.clu.parse.AstPrinter;
import org.clu.parse.Parser;
import org.clu.sema.Analysis;
import org.clu.sema.InterfaceWriter;
import org.clu.sema.Program;
import org.clu.ir.Unsupported;
import org.clu.jvm.JvmProgram;
import org.clu.sema.Sema;
import org.clu.source.SourceResolver;
import org.clu.source.SourceText;

/** Command line entry point: {@code java -jar clu-jvm.jar [options] prog.clu}. */
public final class Main {

    private static final String USAGE = """
            usage: clu [options] <source.clu> [arguments of the program]
                   clu [options] --interface <unit.clu>
              --check           check the program and report problems, do not run it
              --print           print the parsed program as CLU source text
              --int-bits=N      width of int: 32 (default, the reference language) or 64
              --backend=NAME    how the program runs: interp (default), the interpreter,
                                or jvm, translated to JVM classes (incomplete)
              --lib PATH        a library unit that the program uses: a .clu file, a .spc
                                file (headings only), or a directory with such files;
                                may be given several times
              --interface FILE  print the interface of the unit FILE as the text of a
                                .spc file; the library units are used to check it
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
        boolean jvm = false;
        String file = null;
        String interfaceOf = null;
        List<String> libraries = new ArrayList<>();
        List<String> programArgs = new ArrayList<>();
        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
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
            } else if (arg.equals("--backend=interp")) {
                jvm = false;
            } else if (arg.equals("--backend=jvm")) {
                jvm = true;
            } else if (arg.startsWith("--lib=")) {
                libraries.add(arg.substring("--lib=".length()));
            } else if (arg.equals("--lib") && i + 1 < args.length) {
                libraries.add(args[++i]);
            } else if (arg.startsWith("--interface=")) {
                interfaceOf = arg.substring("--interface=".length());
            } else if (arg.equals("--interface") && i + 1 < args.length) {
                interfaceOf = args[++i];
            } else if (arg.startsWith("-")) {
                err.print(USAGE);
                return EXIT_USAGE;
            } else {
                file = arg;
            }
        }
        if ((file == null) == (interfaceOf == null) || interfaceOf != null && (check || print)) {
            err.print(USAGE);
            return EXIT_USAGE;
        }
        LanguageOptions options = new LanguageOptions(intBits);

        // The first unit is the program, or the unit whose interface is wanted.
        List<Sema.Unit> units = new ArrayList<>();
        try {
            Path first = Path.of(file != null ? file : interfaceOf);
            units.add(new Sema.Unit(Parser.parse(read(first), options),
                    file != null ? Sema.Role.PROGRAM : Sema.Role.LIBRARY));
            for (Path library : libraryFiles(libraries, first)) {
                units.add(new Sema.Unit(Parser.parse(read(library), options),
                        library.toString().endsWith(".spc") ? Sema.Role.INTERFACE : Sema.Role.LIBRARY));
            }
        } catch (UsageException e) {
            err.println("clu: " + e.getMessage());
            return EXIT_USAGE;
        }
        boolean errors = false;
        for (Sema.Unit unit : units) {
            for (Diagnostic d : unit.parse().diagnostics()) {
                err.println(d.format(unit.parse().source()));
            }
            errors |= unit.parse().hasErrors();
        }
        if (errors) {
            return EXIT_ERRORS;
        }
        if (print) {
            out.print(AstPrinter.print(units.get(0).parse().unit()));
            return 0;
        }
        Program program = Sema.analyze(units, options, SourceResolver.FILES);
        for (Analysis analysis : program.units()) {
            for (Diagnostic d : analysis.diagnostics()) {
                err.println(d.format(analysis.parse().source()));
            }
        }
        if (program.hasErrors()) {
            return EXIT_ERRORS;
        }
        if (interfaceOf != null) {
            out.print(InterfaceWriter.write(program.units().get(0), options));
            return 0;
        }
        if (check) {
            return 0;
        }
        if (!Interpreter.hasStartUp(program)) {
            err.println("clu: " + file + " has no procedure start_up");
            return EXIT_ERRORS;
        }
        if (!program.missingImplementations().isEmpty()) {
            err.println("clu: no implementation for: " + String.join(", ", program.missingImplementations()));
            return EXIT_ERRORS;
        }
        OutputStream stdout = new BufferedOutputStream(out, 1 << 16);
        World world = new World(System.in, stdout, err, Path.of("").toAbsolutePath(), programArgs);
        boolean onJvm = jvm;
        // A CLU program may recurse deeply, and every CLU invocation takes several Java frames.
        int[] status = { EXIT_INTERNAL };
        Throwable[] crash = { null };
        Thread thread = new Thread(null, () -> {
            try {
                status[0] = onJvm ? JvmProgram.run(program, world, JvmProgram.Options.of(options))
                        : new Interpreter(program, world, options).run();
            } catch (Unsupported e) {
                err.println("clu: " + e.getMessage());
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

    /** A problem with the command line or with a file that is named there. */
    private static final class UsageException extends Exception {
        private static final long serialVersionUID = 1L;

        UsageException(String message) {
            super(message);
        }
    }

    private static SourceText read(Path file) throws UsageException {
        try {
            return SourceText.read(file);
        } catch (NoSuchFileException e) {
            throw new UsageException("no such file: " + file);
        } catch (IOException e) {
            throw new UsageException("cannot read " + file + ": " + e.getMessage());
        }
    }

    /**
     * The files of the library units: each path is a {@code .clu} or {@code .spc} file, or a
     * directory, which stands for the files of these two kinds in it, in the order of their
     * names. A file is taken once, and {@code first} is left out, so that the program can be in
     * a directory of library units.
     */
    private static List<Path> libraryFiles(List<String> paths, Path first) throws UsageException {
        List<Path> files = new ArrayList<>();
        for (String name : paths) {
            Path path = Path.of(name);
            List<Path> found = new ArrayList<>();
            if (Files.isDirectory(path)) {
                try (Stream<Path> entries = Files.list(path)) {
                    entries.filter(f -> isUnit(f) && Files.isRegularFile(f)).sorted().forEach(found::add);
                } catch (IOException e) {
                    throw new UsageException("cannot read " + name + ": " + e.getMessage());
                }
            } else if (!Files.exists(path)) {
                throw new UsageException("no such file: " + name);
            } else if (!isUnit(path)) {
                throw new UsageException("not a .clu or .spc file: " + name);
            } else {
                found.add(path);
            }
            for (Path f : found) {
                if (!isSame(f, first) && files.stream().noneMatch(g -> isSame(f, g))) {
                    files.add(f);
                }
            }
        }
        return files;
    }

    private static boolean isUnit(Path file) {
        String name = file.getFileName().toString();
        return name.endsWith(".clu") || name.endsWith(".spc");
    }

    private static boolean isSame(Path a, Path b) {
        try {
            return Files.isSameFile(a, b);
        } catch (IOException e) {
            return a.toAbsolutePath().normalize().equals(b.toAbsolutePath().normalize());
        }
    }
}
