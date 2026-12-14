package org.clu.source;

import java.io.IOException;
import java.nio.file.Path;

/**
 * Finds the text of a file named in a {@code # include} directive. An editor can supply its own
 * resolver to serve unsaved buffers.
 */
@FunctionalInterface
public interface SourceResolver {

    /**
     * Returns the text of the file {@code name}, included from {@code from}.
     *
     * @throws IOException if there is no such file or it cannot be read; the message says why
     */
    SourceText resolve(SourceText from, String name) throws IOException;

    /**
     * Reads files as the reference compiler does: a name without a directory is looked up in the
     * directory of the including file, a name with a directory relative to the working
     * directory, and a name without a suffix gets the suffix {@code .equ}.
     */
    SourceResolver FILES = (from, name) -> SourceText.read(includePath(from, name));

    /** Resolves nothing: every {@code # include} is an error. */
    SourceResolver NONE = (from, name) -> {
        throw new IOException("include files are not available");
    };

    /** The path {@link #FILES} reads for {@code name} included from {@code from}. */
    static Path includePath(SourceText from, String name) {
        Path path = Path.of(name);
        Path file = path.getFileName();
        if (file != null && !file.toString().contains(".")) {
            path = path.resolveSibling(file + ".equ");
        }
        if (path.getParent() == null) {
            Path dir = Path.of(from.name()).toAbsolutePath().getParent();
            if (dir != null) {
                path = dir.resolve(path);
            }
        }
        return path;
    }
}
