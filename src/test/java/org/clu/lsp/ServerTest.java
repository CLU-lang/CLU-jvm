package org.clu.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ServerTest {

    static final String HELLO = """
            start_up = proc ()
                po: stream := stream$primary_output()
                stream$putl(po, "hello")
            end start_up
            """;

    static final String USES_TWICE = """
            start_up = proc ()
                po: stream := stream$primary_output()
                stream$putl(po, int$unparse(twice(21)))
            end start_up
            """;

    static final String TWICE = """
            twice = proc (n: int) returns (int)
                return (2 * n)
            end twice
            """;

    @TempDir
    Path dir;

    private Path write(String name, String text) throws IOException {
        Path p = dir.resolve(name);
        Files.createDirectories(p.getParent());
        Files.writeString(p, text, StandardCharsets.ISO_8859_1);
        return p;
    }

    private Map<String, Object> options(String... libraries) {
        return Json.object("intBits", 32, "folders",
                List.of(Json.object("uri", Uris.uri(dir), "intBits", 32, "libraries", List.of(libraries))));
    }

    private static int line(Object diagnostic) {
        Map<?, ?> range = (Map<?, ?>) ((Map<?, ?>) diagnostic).get("range");
        return ((Number) ((Map<?, ?>) range.get("start")).get("line")).intValue();
    }

    private static String message(Object diagnostic) {
        return (String) ((Map<?, ?>) diagnostic).get("message");
    }

    @Test
    void initializeAnnouncesTheServer() throws Exception {
        try (LspSession s = new LspSession()) {
            Map<?, ?> result = s.initialize(options());
            Map<?, ?> capabilities = (Map<?, ?>) result.get("capabilities");
            assertEquals(1L, ((Map<?, ?>) capabilities.get("textDocumentSync")).get("change"));
            assertEquals("clu-jvm", ((Map<?, ?>) result.get("serverInfo")).get("name"));
            assertEquals(0, s.shutdown());
        }
    }

    @Test
    void diagnosticsFollowTheText() throws Exception {
        try (LspSession s = new LspSession()) {
            s.initialize(options());
            String uri = Uris.uri(dir.resolve("main.clu"));
            s.open(uri, HELLO);
            assertEquals(List.of(), s.diagnostics(uri, 1));
            s.change(uri, 2, HELLO.replace("\"hello\"", "17"));
            List<?> d = s.diagnostics(uri, 2);
            assertEquals(1, d.size(), d.toString());
            assertEquals(2, line(d.get(0)));
            s.change(uri, 3, HELLO.replace("end start_up", ""));
            d = s.diagnostics(uri, 3);
            assertFalse(d.isEmpty());
            s.change(uri, 4, HELLO);
            assertEquals(List.of(), s.diagnostics(uri, 4));
            assertEquals(0, s.shutdown());
        }
    }

    @Test
    void positionsCountCrLfAsOneLineBreak() throws Exception {
        try (LspSession s = new LspSession()) {
            s.initialize(options());
            String uri = Uris.uri(dir.resolve("main.clu"));
            s.open(uri, HELLO.replace("\"hello\"", "17").replace("\n", "\r\n"));
            List<?> d = s.diagnostics(uri, 1);
            assertEquals(1, d.size(), d.toString());
            assertEquals(2, line(d.get(0)));
        }
    }

    @Test
    void libraryUnitsComeFromTheSettings() throws Exception {
        Path lib = write("lib/twice.clu", TWICE);
        String uri = Uris.uri(dir.resolve("main.clu"));
        try (LspSession s = new LspSession()) {
            s.initialize(options());
            s.open(uri, USES_TWICE);
            List<?> d = s.diagnostics(uri, 1);
            assertEquals(1, d.size(), d.toString());
        }
        try (LspSession s = new LspSession()) {
            s.initialize(options("lib"));
            s.open(uri, USES_TWICE);
            assertEquals(List.of(), s.diagnostics(uri, 1));
            // The text of an open library unit counts, not the file.
            String libUri = Uris.uri(lib);
            s.open(libUri, TWICE);
            assertEquals(List.of(), s.diagnostics(libUri, 1));
            s.change(libUri, 2, TWICE.replace("twice", "thrice"));
            List<?> d = s.diagnostics(uri, 1);
            assertEquals(1, d.size(), d.toString());
            s.change(libUri, 3, TWICE.replace("2 * n", "2 * \"n\""));
            d = s.diagnostics(uri, 1);
            assertTrue(d.stream().anyMatch(x -> message(x).equals("the library unit twice.clu has 1 error")), d.toString());
            assertEquals(0, s.shutdown());
        }
    }

    @Test
    void aMissingLibraryIsReported() throws Exception {
        try (LspSession s = new LspSession()) {
            s.initialize(options("nowhere"));
            String uri = Uris.uri(dir.resolve("main.clu"));
            s.open(uri, HELLO);
            List<?> d = s.diagnostics(uri, 1);
            assertEquals(1, d.size(), d.toString());
            assertTrue(message(d.get(0)).startsWith("clu.libraries: no such file: "), d.toString());
        }
    }

    @Test
    void problemsOfIncludeFilesGoToTheirOwnDocument() throws Exception {
        Path equ = write("consts.equ", "limit = 10\nbad = \"x\" +\n");
        try (LspSession s = new LspSession()) {
            s.initialize(options());
            String uri = Uris.uri(dir.resolve("main.clu"));
            s.open(uri, "# include \"consts\"\n" + HELLO);
            List<?> d = s.diagnostics(Uris.uri(equ), null);
            assertFalse(d.isEmpty());
            assertEquals(1, line(d.get(0)));
        }
    }

    @Test
    void protocolErrors() throws Exception {
        try (LspSession s = new LspSession()) {
            Map<?, ?> early = s.call("textDocument/hover", Map.of());
            assertEquals(-32002L, ((Map<?, ?>) early.get("error")).get("code"));
            s.initialize(options());
            Map<?, ?> unknown = s.call("clu/nothing", Map.of());
            assertEquals(-32601L, ((Map<?, ?>) unknown.get("error")).get("code"));
            s.send("{not json");
            Map<?, ?> parse = s.await(m -> m.containsKey("error") && m.get("id") == null);
            assertEquals(-32700L, ((Map<?, ?>) parse.get("error")).get("code"));
            // A request that is cancelled before it starts is answered with RequestCancelled.
            s.notify("$/cancelRequest", Json.object("id", 99));
            s.send(Json.write(Json.object("jsonrpc", "2.0", "id", 99, "method", "shutdown")));
            Map<?, ?> cancelled = s.await(m -> Long.valueOf(99).equals(m.get("id")));
            assertEquals(-32800L, ((Map<?, ?>) cancelled.get("error")).get("code"));
            assertEquals(0, s.shutdown());
        }
    }

    @Test
    void exitWithoutShutdownFails() throws Exception {
        try (LspSession s = new LspSession()) {
            s.initialize(options());
            s.notify("exit", null);
            assertEquals(1, s.exitStatus());
        }
    }

    @Test
    void closingADocumentClearsItsDiagnostics() throws Exception {
        try (LspSession s = new LspSession()) {
            s.initialize(options());
            String uri = Uris.uri(dir.resolve("main.clu"));
            s.open(uri, HELLO.replace("\"hello\"", "17"));
            assertEquals(1, s.diagnostics(uri, 1).size());
            s.notify("textDocument/didClose", Json.object("textDocument", Json.object("uri", uri)));
            assertEquals(List.of(), s.diagnostics(uri, null));
        }
    }
}
