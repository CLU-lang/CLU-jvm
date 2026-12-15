package org.clu.interp;

import java.nio.file.Path;
import java.util.List;

import org.clu.LanguageOptions;
import org.clu.source.SourceText;

/** Running programs with the interpreter, for tests in other packages. */
public final class ProgramRunnerAccess {

    private ProgramRunnerAccess() {
    }

    /** What a program did: its exit status and what it wrote. */
    public record Result(int status, byte[] out, byte[] err) {
    }

    /** Runs a program of a main unit and library units with the interpreter. */
    public static Result run(SourceText source, List<SourceText> libraries, Path directory, LanguageOptions options,
            byte[] stdin, List<String> arguments) {
        ProgramRunner.Result r = ProgramRunner.run(source, libraries, directory, options, stdin, arguments,
                ProgramRunner.Backend.INTERP);
        return new Result(r.status(), r.out(), r.err());
    }
}
