package org.clu.lsp;

import java.nio.file.Path;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/** The documents that are open in the editor, with the text the editor has. */
final class Documents {

    /** An open document. {@code path} is {@code null} unless the URI is a {@code file:} URI. */
    record Document(String uri, int version, String text, Path path, LineMap lines) {
        Document(String uri, int version, String text) {
            this(uri, version, text, Uris.path(uri), new LineMap(text));
        }
    }

    private final Map<String, Document> byUri = new LinkedHashMap<>();
    private final Map<String, Document> byPath = new HashMap<>();

    void put(Document d) {
        Document old = byUri.put(d.uri(), d);
        if (old != null && old.path() != null) {
            byPath.remove(Uris.key(old.path()));
        }
        if (d.path() != null) {
            byPath.put(Uris.key(d.path()), d);
        }
    }

    Document remove(String uri) {
        Document d = byUri.remove(uri);
        if (d != null && d.path() != null) {
            byPath.remove(Uris.key(d.path()));
        }
        return d;
    }

    Document get(String uri) {
        return byUri.get(uri);
    }

    /** The open document of a file, or {@code null}. */
    Document at(Path path) {
        return byPath.get(Uris.key(path));
    }

    Collection<Document> all() {
        return byUri.values();
    }

    /** The URI under which a file is known: that of its open document, else its {@code file:} URI. */
    String uriOf(Path path) {
        Document d = at(path);
        return d != null ? d.uri() : Uris.uri(path);
    }
}
