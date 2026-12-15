package org.clu.lex;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.clu.sema.Analysis;
import org.clu.sema.Library;
import org.clu.sema.Symbol;
import org.junit.jupiter.api.Test;

/**
 * Checks that the TextMate grammar of the VS Code extension knows every reserved word of the
 * lexer and every type of the bundled library, so that the grammar cannot drift from them.
 */
class VscodeGrammarTest {

    private static final Path GRAMMAR = Path.of("vscode", "syntaxes", "clu.tmLanguage.json");

    /** The words of the case-insensitive alternatives {@code (?i:a|b|c)} in the grammar. */
    private static Set<String> grammarWords() throws IOException {
        String text = Files.readString(GRAMMAR, StandardCharsets.UTF_8);
        Set<String> words = new TreeSet<>();
        Matcher m = Pattern.compile("\\(\\?i:([a-z_|]+)\\)").matcher(text);
        while (m.find()) {
            for (String w : m.group(1).split("\\|")) {
                words.add(w);
            }
        }
        return words;
    }

    @Test
    void everyReservedWordIsInTheGrammar() throws IOException {
        Set<String> words = grammarWords();
        Set<String> missing = new TreeSet<>();
        for (TokenKind k : TokenKind.values()) {
            if (k.isReservedWord() && !words.contains(k.spelling())) {
                missing.add(k.spelling());
            }
        }
        assertEquals(Set.of(), missing, "reserved words missing in " + GRAMMAR);
    }

    @Test
    void everyLibraryTypeIsInTheGrammar() throws IOException {
        Set<String> words = grammarWords();
        Set<String> types = new TreeSet<>();
        Library library = Library.get();
        for (var units : java.util.List.of(library.specifications(), library.sources())) {
            for (Analysis a : units) {
                for (Symbol.Cluster c : a.clusters()) {
                    String name = c.name();
                    if (!name.startsWith("_") && !name.endsWith("_")) {
                        types.add(name);
                    }
                }
            }
        }
        assertTrue(types.contains("stream"), types.toString());
        Set<String> missing = new TreeSet<>(types);
        missing.removeAll(words);
        assertEquals(Set.of(), missing, "library types missing in " + GRAMMAR);
    }
}
