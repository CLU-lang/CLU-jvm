package org.clu.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Workspace symbols over a folder with programs, a library directory and an outside library. */
class WorkspaceSymbolsTest {

    @TempDir
    Path dir;

    @TempDir
    Path outside;

    private Workspace workspace;
    private Features features;

    private static final String MAIN = """
            square = proc (n: int) returns (int)
                return(n * n)
                end square
            start_up = proc ()
                end start_up
            """;

    @BeforeEach
    void setUp() throws IOException {
        Files.writeString(dir.resolve("main.clu"), MAIN);
        Path lib = Files.createDirectories(dir.resolve("lib"));
        Files.writeString(lib.resolve("shapes.clu"), """
                shape = cluster is create, area
                    rep = int
                    create = proc (n: int) returns (cvt)
                        return(n)
                        end create
                    area = proc (s: cvt) returns (int)
                        return(s)
                        end area
                    end shape
                limit = 100
                """);
        Files.writeString(Files.createDirectories(dir.resolve("target")).resolve("x.clu"),
                "squash = proc ()\n    end squash\n");
        Files.writeString(Files.createDirectories(dir.resolve(".hidden")).resolve("y.clu"),
                "squid = proc ()\n    end squid\n");
        Files.writeString(outside.resolve("util.clu"), "sq_root = proc (x: real) returns (real)\n    return(x)\n    end sq_root\n");
        workspace = new Workspace();
        workspace.configure(List.of(new Workspace.Folder(dir, 32, List.of(outside))), 32);
        features = new Features(workspace);
    }

    /** The symbols for a query as {@code name/kind/container/file:line}. */
    private List<String> find(String query) {
        List<String> result = new ArrayList<>();
        for (Object o : (List<?>) Json.parse(Json.write(features.request("workspace/symbol",
                Json.object("query", query))))) {
            Map<?, ?> m = (Map<?, ?>) o;
            Map<?, ?> location = (Map<?, ?>) m.get("location");
            Map<?, ?> start = (Map<?, ?>) ((Map<?, ?>) location.get("range")).get("start");
            result.add(m.get("name") + "/" + ((Number) m.get("kind")).intValue() + "/" + m.get("containerName") + "/"
                    + Uris.path((String) location.get("uri")).getFileName() + ":" + ((Number) start.get("line")).intValue());
        }
        return result;
    }

    @Test
    void prefixBeforeSubsequenceAndSkippedDirectories() {
        assertEquals(List.of("sq_root/12/null/util.clu:0", "square/12/null/main.clu:0"), find("sq"));
        assertEquals(List.of("square/12/null/main.clu:0"), find("sqre"));
        assertEquals(List.of("square/12/null/main.clu:0"), find("SQUA"));
    }

    @Test
    void operationsHaveTheirCluster() {
        assertEquals(List.of("area/6/shape/shapes.clu:5"), find("area"));
        assertEquals(List.of("shape/5/null/shapes.clu:0"), find("shape"));
        assertEquals(List.of("limit/14/null/shapes.clu:9"), find("limit"));
    }

    @Test
    void anEmptyQueryFindsEverything() {
        assertEquals(7, find("").size());
    }

    @Test
    void anOpenDocumentCountsWithItsText() {
        String uri = Uris.uri(dir.resolve("main.clu"));
        workspace.documents().put(new Documents.Document(uri, 2, MAIN.replace("square", "squared")));
        assertEquals(List.of("squared/12/null/main.clu:0"), find("squ"));
    }

    @Test
    void aChangedFileIsReadAgain() throws IOException {
        assertEquals(List.of(), find("perimeter"));
        Path shapes = dir.resolve("lib").resolve("shapes.clu");
        Files.writeString(shapes, Files.readString(shapes).replace("area", "perimeter"));
        Files.setLastModifiedTime(shapes, FileTime.fromMillis(System.currentTimeMillis() + 10_000));
        assertEquals(List.of("perimeter/6/shape/shapes.clu:5"), find("perimeter"));
        assertTrue(find("area").isEmpty());
    }

    @Test
    void rank() {
        assertEquals(0, WorkspaceSymbols.rank("square", "sq"));
        assertEquals(1, WorkspaceSymbols.rank("my_square", "square"));
        assertEquals(2, WorkspaceSymbols.rank("square", "sqe"));
        assertEquals(-1, WorkspaceSymbols.rank("square", "qs"));
    }
}
