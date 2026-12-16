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
 * code generator or the runtime, so that it stays small and can check any text. The formatter uses
 * only the syntax.
 */
class IndependenceTest {

    private static final Pattern IMPORT = Pattern.compile("(?m)^import\\s+(?:static\\s+)?(org\\.clu\\.[a-z]+)\\.");
    private static final List<String> ALLOWED = List.of("org.clu.source", "org.clu.diag", "org.clu.lex",
            "org.clu.parse", "org.clu.ast", "org.clu.sema", "org.clu.format", "org.clu.lsp");
    /** The formatter needs only the syntax, not the checker. */
    private static final List<String> FORMATTER = List.of("org.clu.source", "org.clu.diag", "org.clu.lex",
            "org.clu.parse", "org.clu.ast", "org.clu.format");

    @Test
    void theServerImportsOnlyTheFrontEnd() throws IOException {
        assertEquals(List.of(), wrongImports("lsp", ALLOWED));
    }

    @Test
    void theFormatterImportsOnlyTheSyntax() throws IOException {
        assertEquals(List.of(), wrongImports("format", FORMATTER));
    }

    private static List<String> wrongImports(String pkg, List<String> allowed) throws IOException {
        Path dir = Path.of("src", "main", "java", "org", "clu", pkg);
        List<String> wrong = new ArrayList<>();
        try (Stream<Path> files = Files.list(dir)) {
            for (Path f : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                Matcher m = IMPORT.matcher(Files.readString(f, StandardCharsets.UTF_8));
                while (m.find()) {
                    if (!allowed.contains(m.group(1)) && !m.group(1).equals("org.clu.LanguageOptions")) {
                        wrong.add(f.getFileName() + ": " + m.group(1));
                    }
                }
            }
        }
        return wrong;
    }
}
