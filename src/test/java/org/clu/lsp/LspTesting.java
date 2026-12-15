package org.clu.lsp;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.clu.testing.TestData;

/** Helpers for tests of the language server on the test data. */
final class LspTesting {

    private LspTesting() {
    }

    /**
     * A golden source: its file, the width of {@code int} and the library units it needs (the
     * {@code lib/} directory next to it, if there is one).
     */
    record Source(String name, Path file, int intBits, List<Path> libraries) {
        @Override
        public String toString() {
            return name;
        }
    }

    /** All golden sources: corpus, solutions and programs of several units, with 32 and 64 bits. */
    static List<Source> goldenSources() {
        List<Source> all = new ArrayList<>();
        for (String set : List.of("golden", "golden-solutions", "golden-units", "golden64", "golden64-solutions",
                "golden64-units")) {
            Path dir = TestData.root().resolve(set);
            if (!Files.isDirectory(dir)) {
                continue;
            }
            int bits = set.startsWith("golden64") ? 64 : 32;
            try (Stream<Path> files = Files.walk(dir)) {
                for (Path f : files.filter(p -> p.getFileName().toString().equals("src.clu")).sorted().toList()) {
                    Path lib = f.resolveSibling("lib");
                    all.add(new Source(set + "/" + dir.relativize(f.getParent()).toString().replace('\\', '/'), f, bits,
                            Files.isDirectory(lib) ? List.of(lib) : List.of()));
                }
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        return all;
    }

    static String read(Path file) {
        try {
            return new String(Files.readAllBytes(file), StandardCharsets.ISO_8859_1);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** A workspace whose only folder holds a source, with the source's settings, and the source open. */
    static Workspace open(Source s, String text) {
        Workspace w = new Workspace();
        w.configure(List.of(new Workspace.Folder(s.file().getParent(), s.intBits(), s.libraries())), s.intBits());
        w.documents().put(new Documents.Document(Uris.uri(s.file()), 1, text));
        return w;
    }

    static int severity(Map<String, Object> diagnostic) {
        return ((Number) diagnostic.get("severity")).intValue();
    }

    @SuppressWarnings("unchecked")
    static int startLine(Map<String, Object> diagnostic) {
        Map<String, Object> range = (Map<String, Object>) diagnostic.get("range");
        return ((Number) ((Map<String, Object>) range.get("start")).get("line")).intValue();
    }
}
