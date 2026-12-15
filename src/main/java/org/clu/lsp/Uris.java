package org.clu.lsp;

import java.net.URI;
import java.nio.file.Path;
import java.util.Locale;

/** Conversions between document URIs of the protocol and file paths. */
final class Uris {

    private static final boolean WINDOWS = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows");

    private Uris() {
    }

    /** The path of a {@code file:} URI, or {@code null} for any other URI or a malformed one. */
    static Path path(String uri) {
        try {
            URI u = URI.create(uri);
            if (!"file".equalsIgnoreCase(u.getScheme())) {
                return null;
            }
            return Path.of(u).toAbsolutePath().normalize();
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** The {@code file:} URI of a path. */
    static String uri(Path path) {
        return path.toAbsolutePath().normalize().toUri().toString();
    }

    /** A key under which two spellings of the same path are equal, such as {@code d:} and {@code D:} on Windows. */
    static String key(Path path) {
        String s = path.toAbsolutePath().normalize().toString();
        return WINDOWS ? s.toLowerCase(Locale.ROOT) : s;
    }
}
