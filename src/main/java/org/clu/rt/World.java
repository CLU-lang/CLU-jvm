package org.clu.rt;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;

/**
 * What a running program can see of its environment: the standard streams, the working
 * directory and the command line, and the state of the library that belongs to one program,
 * such as the generator of {@code random}. Both back ends use it; the operations of the library
 * that need it take it as their first argument.
 */
public final class World {

    public final CluStream input;
    public final CluStream output;
    public final CluStream error;
    /** The directory that relative file names refer to. */
    public final Path directory;
    /** The command line arguments of the program; set_argv replaces them. */
    public List<String> arguments;

    /** The command line arguments the program was started with, for get_jcl. */
    public final List<String> commandLine;
    /**
     * The working directory set by {@code set_working_dir}, with a trailing slash; empty if the
     * program has not set one.
     */
    public String workingDir = "";
    /** Streams on files that the program has opened. */
    public final List<CluStream> files = new ArrayList<>();

    /** The state of {@code random}: the generator of the reference implementation, two 32-bit words. */
    int randomHi = RANDOM_HI;
    int randomLo = RANDOM_LO;
    static final int RANDOM_HI = 0xbfc896df;
    static final int RANDOM_LO = 0x6ab8724a;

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
        this.commandLine = this.arguments;
    }

    /** The file a file name of the program refers to. */
    public Path resolve(String fileName) {
        return workingDir.isEmpty() ? directory.resolve(fileName) : Path.of(workingDir).resolve(fileName);
    }

    /**
     * The full name of a file as the reference implementation gives it for a stream: absolute,
     * with {@code .}, {@code ..} and repeated slashes resolved.
     */
    public String fullName(String fileName) {
        return resolve(fileName).toAbsolutePath().normalize().toString().replace('\\', '/');
    }

    public boolean isStandard(CluStream s) {
        return s == input || s == output || s == error;
    }

    /** The streams that are open: the standard ones and the files the program has opened. */
    public List<CluStream> openStreams() {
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
    public void closeAll() {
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
    public void flush() {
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

    /**
     * Opens a stream on a file: {@code mode} is {@code read}, {@code write} or {@code append}.
     *
     * @throws CluSignal {@code not_possible} if the file cannot be opened
     */
    public CluStream open(String fileName, String mode) {
        Path path = resolve(fileName);
        String name = fullName(fileName);
        try {
            CluStream s;
            switch (mode) {
                case "read" -> s = CluStream.readingFile(name, path);
                case "write" -> s = CluStream.writingFile(name, java.nio.channels.FileChannel.open(path,
                        StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE));
                case "append" -> {
                    OutputStream out = Files.newOutputStream(path, StandardOpenOption.CREATE,
                            StandardOpenOption.APPEND);
                    s = CluStream.writing(name, new java.io.BufferedOutputStream(out));
                }
                default -> throw new CluSignal("not_possible", "bad access mode");
            }
            files.add(s);
            return s;
        } catch (IOException e) {
            throw new CluSignal("not_possible", "No such file or directory");
        }
    }

    /** The directory the program runs in, with a trailing slash. */
    public String connectedDir() {
        String d = directory.toAbsolutePath().normalize().toString().replace('\\', '/');
        return d.endsWith("/") ? d : d + "/";
    }

    /**
     * Connects to the directory {@code s}, which must exist.
     *
     * @throws CluSignal {@code not_possible} if there is no such directory
     */
    public void setConnectedDir(String s) {
        if (!s.isEmpty()) {
            String base = workingDir.isEmpty() ? connectedDir() : workingDir;
            Path p = s.startsWith("/") ? Path.of(s) : Path.of(base).resolve(s);
            if (!Files.exists(p)) {
                throw new CluSignal("not_possible", "No such file or directory");
            }
            if (!Files.isDirectory(p)) {
                throw new CluSignal("not_possible", "Not a directory");
            }
        }
        setWorkingDir(s);
    }

    /** Sets the working directory; the empty string returns to the connected directory. */
    public void setWorkingDir(String s) {
        if (s.isEmpty()) {
            workingDir = "";
            return;
        }
        String base = workingDir.isEmpty() ? connectedDir() : workingDir;
        Path p = s.startsWith("/") ? Path.of(s) : Path.of(base).resolve(s);
        String d = p.normalize().toString().replace('\\', '/');
        workingDir = d.endsWith("/") ? d : d + "/";
    }
}
