package org.clu.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;

/**
 * The language server uses only the front end: never the interpreter, the intermediate form, the
 * code generator or the runtime, so that it stays small and can check any text.
 */
class IndependenceTest {

    private static final Pattern IMPORT = Pattern.compile("(?m)^import\\s+(?:static\\s+)?(org\\.clu\\.[a-z]+)\\.");
    private static final List<String> ALLOWED = List.of("org.clu.source", "org.clu.diag", "org.clu.lex",
            "org.clu.parse", "org.clu.ast", "org.clu.sema", "org.clu.lsp");

    @Test
    void theServerImportsOnlyTheFrontEnd() throws IOException {
        Path dir = Path.of("src", "main", "java", "org", "clu", "lsp");
        List<String> wrong = new ArrayList<>();
        try (Stream<Path> files = Files.list(dir)) {
            for (Path f : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                Matcher m = IMPORT.matcher(Files.readString(f, StandardCharsets.UTF_8));
                while (m.find()) {
                    if (!ALLOWED.contains(m.group(1)) && !m.group(1).equals("org.clu.LanguageOptions")) {
                        wrong.add(f.getFileName() + ": " + m.group(1));
                    }
                }
            }
        }
        assertEquals(List.of(), wrong);
    }
}
