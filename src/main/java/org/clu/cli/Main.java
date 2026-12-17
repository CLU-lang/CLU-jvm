package org.clu.cli;

import java.io.BufferedOutputStream;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import java.util.function.Supplier;

import org.clu.LanguageOptions;
import org.clu.dap.DebugServer;
import org.clu.diag.Diagnostic;
import org.clu.format.Formatter;
import org.clu.interp.Interpreter;
import org.clu.ir.Unsupported;
import org.clu.jvm.CompiledSet;
import org.clu.jvm.JvmProgram;
import org.clu.jvm.Units;
import org.clu.lsp.Server;
import org.clu.parse.AstPrinter;
import org.clu.parse.ParseResult;
import org.clu.parse.Parser;
import org.clu.rt.CluSignal;
import org.clu.rt.World;
import org.clu.sema.Analysis;
import org.clu.sema.InterfaceWriter;
import org.clu.sema.Library;
import org.clu.sema.LibraryFiles;
import org.clu.sema.Program;
import org.clu.sema.Sema;
import org.clu.source.SourceResolver;
import org.clu.source.SourceText;

/** Command line entry point: {@code java -jar clu-jvm.jar [options] prog.clu}. */
public final class Main {

    private static final String USAGE = """
            usage: clu [options] <source.clu> [arguments of the program]
                   clu [options] <compiled program: a directory or .jar> [arguments of the program]
                   clu [options] --compile <out> <unit.clu>...
                   clu [options] --interface <unit.clu>
                   clu --format [--check] <source.clu>
                   clu --lsp
                   clu --dap | --dap-connect=PORT:TOKEN
              --check           check the program and report problems, do not run it
              --print           print the parsed program as CLU source text
              --int-bits=N      width of int: 32 (default, the reference language) or 64
              --backend=NAME    how the program runs: jvm (default), translated to JVM
                                classes, or interp, the interpreter
              --lib PATH        a library unit that the program uses: a .clu file, a .spc
                                file (headings only), a directory with such files, or a
                                directory or .jar file of compiled units; may be given
                                several times
              --compile OUT     compile the units and write them to OUT, a directory or a
                                .jar file; the --lib units are used but not written
              --interface FILE  print the interface of the unit FILE as the text of a
                                .spc file; the library units are used to check it
              --format          print the source file in the project layout: only the
                                indentation changes; with --check, print nothing and
                                exit with 1 if the file is not in that layout
              --lsp             run the language server on stdin and stdout
              --dap             run the debugger on stdin and stdout; the program's
                                output goes to the client
              --dap-connect=PORT:TOKEN
                                run the debugger over a connection to the port PORT of
                                this computer, which first gets the line TOKEN; the
                                program uses the standard streams
            """;

    /** Exit status for a wrong command line or a file that cannot be read. */
    private static final int EXIT_USAGE = 2;
    /** Exit status for a program with errors. */
    private static final int EXIT_ERRORS = 1;
    /** Exit status if the implementation itself fails. */
    private static final int EXIT_INTERNAL = 3;
    /**
     * The stack of the thread that runs the program; memory is committed only as it is used.
     * The system property {@code clu.stackSize} (bytes) changes it, for tests only.
     */
    private static final long STACK_SIZE = Long.getLong("clu.stackSize", 1L << 30);

    private Main() {
    }

    public static void main(String[] args) {
        if (args.length == 1 && args[0].equals("--lsp")) {
            // The protocol owns stdout; anything printed by mistake goes to stderr.
            OutputStream protocol = new FileOutputStream(FileDescriptor.out);
            System.setOut(System.err);
            System.exit(Server.run(System.in, protocol, System.err));
        }
        if (args.length == 1 && args[0].equals("--dap")) {
            OutputStream protocol = new FileOutputStream(FileDescriptor.out);
            System.setOut(System.err);
            System.exit(DebugServer.run(System.in, protocol, System.err, false, () -> Runtime.getRuntime().halt(0)));
        }
        if (args.length == 1 && args[0].startsWith("--dap-connect=")) {
            System.exit(connect(args[0].substring("--dap-connect=".length())));
        }
        PrintStream out = new PrintStream(new FileOutputStream(FileDescriptor.out), false);
        PrintStream err = new PrintStream(new FileOutputStream(FileDescriptor.err), true);
        int status = run(args, out, err);
        out.flush();
        System.exit(status);
    }

    /** {@code --dap-connect=PORT:TOKEN}: the debugger over a connection that the client listens on. */
    private static int connect(String portAndToken) {
        int colon = portAndToken.indexOf(':');
        int port;
        try {
            port = Integer.parseInt(colon < 0 ? portAndToken : portAndToken.substring(0, colon));
        } catch (NumberFormatException e) {
            System.err.print(USAGE);
            return EXIT_USAGE;
        }
        String token = colon < 0 ? "" : portAndToken.substring(colon + 1);
        try (Socket socket = new Socket(InetAddress.getLoopbackAddress(), port)) {
            OutputStream out = socket.getOutputStream();
            out.write((token + "\n").getBytes(StandardCharsets.US_ASCII));
            out.flush();
            PrintStream log = new PrintStream(OutputStream.nullOutputStream());
            return DebugServer.run(socket.getInputStream(), out, log, true, () -> Runtime.getRuntime().halt(0));
        } catch (IOException e) {
            System.err.println("clu: cannot connect to the debugger client: " + e.getMessage());
            return EXIT_USAGE;
        }
    }

    /** Runs the command line and returns the exit status. */
    public static int run(String[] args, PrintStream out, PrintStream err) {
        return run(args, out, err, null);
    }

    /** A checked program, ready for the interpreter. */
    public record Prepared(Program program, LanguageOptions options, List<String> programArgs) {
    }

    /**
     * Checks the program of a command line of the form {@code [--int-bits=N] [--lib X]...
     * file.clu [arguments]} and hands it to {@code debugger}, which runs it on the interpreter.
     * Diagnostics go to {@code err}.
     *
     * @return the exit status of a program with errors or of a wrong command line, else what
     *         {@code debugger} returns
     */
    public static int prepare(String[] args, PrintStream err, Function<Prepared, Integer> debugger) {
        for (String arg : args) {
            if (arg.equals("--check") || arg.equals("--print") || arg.equals("--format")
                    || arg.startsWith("--compile") || arg.startsWith("--interface")) {
                err.print(USAGE);
                return EXIT_USAGE;
            }
            if (!arg.startsWith("-")) {
                break;
            }
        }
        return run(args, err, err, debugger);
    }

    private static int run(String[] args, PrintStream out, PrintStream err, Function<Prepared, Integer> debugger) {
        if (List.of(args).contains("--format")) {
            return format(args, out, err);
        }
        boolean check = false;
        boolean print = false;
        int intBits = 32;
        boolean jvm = true;
        String file = null;
        String interfaceOf = null;
        String compileTo = null;
        List<String> libraries = new ArrayList<>();
        List<String> compileFiles = new ArrayList<>();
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
            } else if (arg.startsWith("--compile=")) {
                compileTo = arg.substring("--compile=".length());
            } else if (arg.equals("--compile") && i + 1 < args.length) {
                compileTo = args[++i];
            } else if (arg.startsWith("-")) {
                err.print(USAGE);
                return EXIT_USAGE;
            } else if (compileTo != null) {
                compileFiles.add(arg);
            } else {
                file = arg;
            }
        }
        boolean usage = compileTo != null
                ? compileFiles.isEmpty() || interfaceOf != null || check || print
                : (file == null) == (interfaceOf == null) || interfaceOf != null && (check || print);
        if (usage) {
            err.print(USAGE);
            return EXIT_USAGE;
        }
        LanguageOptions options = new LanguageOptions(intBits);
        List<CompiledSet> sets = new ArrayList<>();
        try {
            return run(new Request(check, print, jvm && debugger == null, file, interfaceOf, compileTo, libraries,
                    compileFiles, programArgs, options, debugger), sets, out, err);
        } catch (UsageException e) {
            err.println("clu: " + e.getMessage());
            return EXIT_USAGE;
        } finally {
            for (CompiledSet set : sets) {
                try {
                    set.close();
                } catch (IOException e) {
                    // nothing more to do
                }
            }
        }
    }

    /** What the command line asks for. */
    private record Request(boolean check, boolean print, boolean jvm, String file, String interfaceOf,
            String compileTo, List<String> libraries, List<String> compileFiles, List<String> programArgs,
            LanguageOptions options, Function<Prepared, Integer> debugger) {
    }

    private static int run(Request rq, List<CompiledSet> sets, PrintStream out, PrintStream err) throws UsageException {
        LanguageOptions options = rq.options();
        // The first unit is the program, or the unit whose interface is wanted.
        List<Sema.Unit> units = new ArrayList<>();
        List<ParseResult> toCompile = new ArrayList<>();
        Path first = null;
        boolean compiledProgram = false; // whether the program is given as a compiled unit
        if (rq.compileTo() != null) {
            for (String f : rq.compileFiles()) {
                toCompile.add(Parser.parse(read(Path.of(f)), options));
            }
        } else {
            first = Path.of(rq.file() != null ? rq.file() : rq.interfaceOf());
            if (rq.file() != null && CompiledSet.isCompiledSet(first)) {
                sets.add(open(first));
                compiledProgram = true;
                first = null;
            } else {
                units.add(new Sema.Unit(Parser.parse(read(first), options),
                        rq.file() != null ? Sema.Role.PROGRAM : Sema.Role.LIBRARY));
            }
        }
        List<String> sourceLibraries = new ArrayList<>();
        for (String name : rq.libraries()) {
            Path path = Path.of(name);
            if (CompiledSet.isCompiledSet(path)) {
                sets.add(open(path));
            } else {
                sourceLibraries.add(name);
            }
        }
        List<Path> excluded = new ArrayList<>();
        if (first != null) {
            excluded.add(first);
        }
        rq.compileFiles().forEach(f -> excluded.add(Path.of(f)));
        for (Path library : libraryFiles(sourceLibraries, excluded)) {
            units.add(new Sema.Unit(Parser.parse(read(library), options), LibraryFiles.role(library)));
        }
        boolean errors = false;
        List<ParseResult> parsed = new ArrayList<>(toCompile);
        units.forEach(u -> parsed.add(u.parse()));
        for (ParseResult p : parsed) {
            for (Diagnostic d : p.diagnostics()) {
                err.println(d.format(p.source()));
            }
            errors |= p.hasErrors();
        }
        if (errors) {
            return EXIT_ERRORS;
        }
        if (rq.print()) {
            if (units.isEmpty() || units.get(0).role() != Sema.Role.PROGRAM) {
                err.println("clu: --print needs the source of the program");
                return EXIT_USAGE;
            }
            out.print(AstPrinter.print(units.get(0).parse().unit()));
            return 0;
        }
        if (rq.compileTo() != null) {
            Units.Compiled c = Units.compile(toCompile, units, sets, options, SourceResolver.FILES,
                    Path.of(rq.compileTo()));
            c.problems().forEach(p -> err.println("clu: " + p));
            if (c.program() != null && c.problems().isEmpty()) {
                report(c.program(), err);
            }
            return c.program() == null || c.program().hasErrors() || !c.problems().isEmpty() ? EXIT_ERRORS : 0;
        }
        Program program;
        Supplier<Program> full;
        Units.Linked linked = null;
        if (sets.isEmpty() && !rq.jvm()) {
            program = Sema.analyze(units, options, SourceResolver.FILES);
            full = () -> program;
        } else {
            // On the JVM the program is checked against the interfaces of the library modules
            // written in CLU, whose classes the build compiled; the interpreter runs their sources.
            linked = Units.link(units, sets, options, SourceResolver.FILES, rq.jvm() ? Library.front() : Library.get());
            program = linked.front();
            full = linked.full();
        }
        // Units that do not fit together cause errors in the analysis, which would only confuse.
        if (linked != null && !linked.problems().isEmpty()) {
            linked.problems().forEach(p -> err.println("clu: " + p));
            return EXIT_ERRORS;
        }
        report(program, err);
        if (program.hasErrors()) {
            return EXIT_ERRORS;
        }
        if (rq.interfaceOf() != null) {
            out.print(InterfaceWriter.write(program.units().get(0), options));
            return 0;
        }
        if (rq.check()) {
            return 0;
        }
        if (!compiledProgram && !Interpreter.hasStartUp(program)) {
            err.println("clu: " + rq.file() + " has no procedure start_up");
            return EXIT_ERRORS;
        }
        List<String> missing = linked != null ? linked.missing() : program.missingImplementations();
        if (!missing.isEmpty()) {
            err.println("clu: no implementation for: " + String.join(", ", missing));
            return EXIT_ERRORS;
        }
        if (rq.debugger() != null) {
            return rq.debugger().apply(new Prepared(full.get(), options, rq.programArgs()));
        }
        OutputStream stdout = new BufferedOutputStream(out, 1 << 16);
        World world = new World(System.in, stdout, err, Path.of("").toAbsolutePath(), rq.programArgs());
        Units.Linked link = linked;
        boolean onJvm = rq.jvm();
        // A CLU program may recurse deeply, and every CLU invocation takes several Java frames.
        int[] status = { EXIT_INTERNAL };
        Throwable[] crash = { null };
        CluSignal.preload();
        Thread thread = new Thread(null, () -> {
            try {
                JvmProgram.Options jvmOptions = JvmProgram.Options.of(options);
                if (!onJvm) {
                    status[0] = new Interpreter(full.get(), world, options).run();
                } else if (link == null) {
                    status[0] = JvmProgram.run(program, world, jvmOptions);
                } else {
                    status[0] = JvmProgram.run(program, full, link.classPath(), world, jvmOptions);
                }
            } catch (Unsupported e) {
                err.println("clu: " + e.getMessage() + "; --backend=interp runs the program on the interpreter");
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

    /** Writes the diagnostics of the analysis of the units. */
    private static void report(Program program, PrintStream err) {
        for (Analysis analysis : program.units()) {
            for (Diagnostic d : analysis.diagnostics()) {
                err.println(d.format(analysis.parse().source()));
            }
        }
    }

    private static CompiledSet open(Path path) throws UsageException {
        try {
            return CompiledSet.open(path);
        } catch (NoSuchFileException e) {
            throw new UsageException("no such file: " + path);
        } catch (IOException | RuntimeException e) {
            throw new UsageException("cannot read " + path + ": " + e.getMessage());
        }
    }

    /** A problem with the command line or with a file that is named there. */
    private static final class UsageException extends Exception {
        private static final long serialVersionUID = 1L;

        UsageException(String message) {
            super(message);
        }
    }

    /** {@code clu --format [--check] file}: prints the file in the project layout. */
    private static int format(String[] args, PrintStream out, PrintStream err) {
        boolean check = false;
        String file = null;
        for (String arg : args) {
            if (arg.equals("--check")) {
                check = true;
            } else if (!arg.equals("--format")) {
                if (arg.startsWith("-") || file != null) {
                    err.print(USAGE);
                    return EXIT_USAGE;
                }
                file = arg;
            }
        }
        if (file == null) {
            err.print(USAGE);
            return EXIT_USAGE;
        }
        SourceText source;
        try {
            source = read(Path.of(file));
        } catch (UsageException e) {
            err.println("clu: " + e.getMessage());
            return EXIT_USAGE;
        }
        Formatter.Result r = Formatter.format(source.name(), source.text(), 4);
        if (r.refused()) {
            for (Diagnostic d : r.diagnostics()) {
                err.println(d.format(source));
            }
            err.println(file + ": " + r.refusal());
            return EXIT_ERRORS;
        }
        if (check) {
            if (r.changed()) {
                err.println(file + ": not formatted");
                return EXIT_ERRORS;
            }
            return 0;
        }
        out.print(r.text());
        return 0;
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
     * names. A file is taken once, and the {@code excluded} files are left out, so that the
     * program can be in a directory of library units.
     */
    private static List<Path> libraryFiles(List<String> paths, List<Path> excluded) throws UsageException {
        try {
            return LibraryFiles.expand(paths.stream().map(Path::of).toList(), excluded);
        } catch (IOException e) {
            throw new UsageException(e.getMessage());
        }
    }
}
