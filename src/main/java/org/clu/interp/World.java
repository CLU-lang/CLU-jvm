package org.clu.interp;

import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.clu.rt.CluStream;

/**
 * What a running program can see of its environment: the standard streams, the working
 * directory and the command line.
 */
public final class World {

    final CluStream input;
    final CluStream output;
    final CluStream error;
    final Path directory;
    /** The command line arguments of the program; set_argv replaces them. */
    List<String> arguments;
    /**
     * The working directory set by {@code set_working_dir}, with a trailing slash; empty if the
     * program has not set one.
     */
    String workingDir = "";
    /** Streams on files that the program has opened. */
    final List<CluStream> files = new ArrayList<>();

    /**
     * @param in        standard input
     * @param out       standard output; it should be buffered
     * @param err       standard error
     * @param directory the directory that relative file names refer to
     * @param arguments the command line arguments of the program
     */
    public World(InputStream in, OutputStream out, OutputStream err, Path directory, List<String> arguments) {
        // the names the reference implementation gives the standard streams
        this.input = CluStream.reading("/dev/p", in);
        this.output = CluStream.writing("/dev/p", out);
        this.error = CluStream.writing("/dev/e", err);
        this.directory = directory;
        this.arguments = List.copyOf(arguments);
    }

    /** The file a file name of the program refers to. */
    Path resolve(String fileName) {
        return workingDir.isEmpty() ? directory.resolve(fileName) : Path.of(workingDir).resolve(fileName);
    }

    boolean isStandard(CluStream s) {
        return s == input || s == output || s == error;
    }

    /** The streams that are open: the standard ones and the files the program has opened. */
    List<CluStream> openStreams() {
        List<CluStream> open = new ArrayList<>();
        for (CluStream s : List.of(input, output, error)) {
            if (!s.isClosed()) {
                open.add(s);
            }
        }
        for (CluStream s : files) {
            if (!s.isClosed()) {
                open.add(s);
            }
        }
        return open;
    }

    /** Flushes all open streams, removes their scripts and closes the files. */
    void closeAll() {
        List<CluStream> open = openStreams();
        for (CluStream s : open) {
            try {
                s.flush();
            } catch (RuntimeException e) {
                // as the reference implementation, ignore streams that cannot be flushed
            }
        }
        for (CluStream s : open) {
            s.unscript();
        }
        for (CluStream s : open) {
            if (isStandard(s)) {
                continue;
            }
            try {
                s.close(false);
            } catch (RuntimeException e) {
                s.abort();
            }
        }
    }

    /** Flushes everything the program has written. */
    void flush() {
        for (CluStream s : files) {
            try {
                s.flush();
            } catch (RuntimeException e) {
                // the stream is gone; nothing to save
            }
        }
        output.flush();
        error.flush();
    }
}
