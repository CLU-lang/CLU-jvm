package org.clu.book;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.clu.LanguageOptions;
import org.clu.interp.ProgramRunnerAccess;
import org.clu.lex.TokenKind;
import org.clu.sema.Analysis;
import org.clu.sema.Library;
import org.clu.sema.Symbol;
import org.clu.source.SourceText;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

/**
 * Keeps the book (directory {@code book}) in step with the implementation.
 *
 * <ul>
 * <li>The word lists of the CLU listing style in {@code book/preamble.tex} contain every reserved
 * word and every type of the bundled library, and only words of the TextMate grammar of the VS Code
 * extension, so that the book and the editor color the same words.
 * <li>Every example program of the book ({@code book/examples}) gives, run with the interpreter, the
 * output recorded next to it, which the book shows. The configuration of an example is read as
 * {@code book/tools/run_examples.py} reads it; that script also runs the examples with PCLU.
 * <li>Once the book has its appendix on the library ({@code book/chapters/appB.tex}, while it is not
 * written a placeholder that says so), every operation of every type of the bundled library is
 * described there.
 * </ul>
 */
class BookConsistencyTest {

    private static final Path BOOK = Path.of("book");
    private static final Path EXAMPLES = BOOK.resolve("examples");
    private static final Path GRAMMAR = Path.of("vscode", "syntaxes", "clu.tmLanguage.json");

    /** The words of class {@code n} of the listing style: {@code morekeywords=[n]{a,b,...}}. */
    private static Set<String> listingWords(int n) throws IOException {
        String text = Files.readString(BOOK.resolve("preamble.tex"), StandardCharsets.UTF_8);
        Matcher m = Pattern.compile("morekeywords=\\[" + n + "\\]\\{([^}]*)\\}").matcher(text);
        assertTrue(m.find(), "no word list of class " + n + " in preamble.tex");
        Set<String> words = new TreeSet<>();
        for (String w : m.group(1).split(",")) {
            if (!w.isBlank()) {
                words.add(w.strip());
            }
        }
        return words;
    }

    private static Set<String> grammarWords() throws IOException {
        String text = Files.readString(GRAMMAR, StandardCharsets.UTF_8);
        Set<String> words = new TreeSet<>();
        Matcher m = Pattern.compile("\\(\\?i:([a-z_|]+)\\)").matcher(text);
        while (m.find()) {
            words.addAll(List.of(m.group(1).split("\\|")));
        }
        return words;
    }

    /** The types of the bundled library whose names a program can use. */
    private static List<Symbol.Cluster> libraryTypes() {
        List<Symbol.Cluster> types = new ArrayList<>();
        Library library = Library.get();
        for (var units : List.of(library.specifications(), library.sources())) {
            for (Analysis a : units) {
                for (Symbol.Cluster c : a.clusters()) {
                    if (!c.name().startsWith("_") && !c.name().endsWith("_")) {
                        types.add(c);
                    }
                }
            }
        }
        return types;
    }

    @Test
    void listingStyleKnowsEveryReservedWordAndLibraryType() throws IOException {
        Set<String> keywords = listingWords(1);
        Set<String> types = listingWords(2);
        Set<String> both = new TreeSet<>(keywords);
        both.retainAll(types);
        assertEquals(Set.of(), both, "words in both classes of the listing style");

        Set<String> all = new TreeSet<>(keywords);
        all.addAll(types);
        Set<String> missing = new TreeSet<>();
        for (TokenKind k : TokenKind.values()) {
            if (k.isReservedWord() && !all.contains(k.spelling())) {
                missing.add(k.spelling());
            }
        }
        assertEquals(Set.of(), missing, "reserved words missing in the listing style");

        Set<String> libraryTypes = new TreeSet<>();
        libraryTypes().forEach(c -> libraryTypes.add(c.name()));
        libraryTypes.removeAll(types);
        assertEquals(Set.of(), libraryTypes, "library types missing in class 2 of the listing style");

        Set<String> unknown = new TreeSet<>(all);
        unknown.removeAll(grammarWords());
        assertEquals(Set.of(), unknown, "words of the listing style that the VS Code grammar does not have");
    }

    /** The lines "key: value" of {@code NAME.cfg} next to a program. */
    private static Map<String, String> config(Path program) throws IOException {
        Map<String, String> cfg = new LinkedHashMap<>();
        Path p = sibling(program, ".cfg");
        if (Files.exists(p)) {
            for (String line : Files.readAllLines(p, StandardCharsets.UTF_8)) {
                int colon = line.indexOf(':');
                if (colon > 0 && !line.stripLeading().startsWith("#")) {
                    cfg.put(line.substring(0, colon).strip(), line.substring(colon + 1).strip());
                }
            }
        }
        return cfg;
    }

    private static Path sibling(Path program, String extension) {
        String name = program.getFileName().toString();
        return program.resolveSibling(name.substring(0, name.length() - ".clu".length()) + extension);
    }

    private static List<String> words(Map<String, String> cfg, String key) {
        String v = cfg.getOrDefault(key, "").strip();
        return v.isEmpty() ? List.of() : List.of(v.split("\\s+"));
    }

    /** The example programs: every {@code .clu} file that no example names as a library unit. */
    private static List<Path> examples() throws IOException {
        List<Path> programs;
        try (Stream<Path> s = Files.walk(EXAMPLES)) {
            programs = s.filter(p -> p.toString().endsWith(".clu")).sorted(Comparator.naturalOrder()).toList();
        }
        Set<Path> units = new HashSet<>();
        for (Path p : programs) {
            for (String lib : words(config(p), "lib")) {
                units.add(p.resolveSibling(lib + ".clu"));
            }
        }
        return programs.stream().filter(p -> !units.contains(p)).toList();
    }

    @TestFactory
    Stream<DynamicTest> examplesGiveTheRecordedOutput() throws IOException {
        Assumptions.assumeTrue(Files.isDirectory(EXAMPLES), "no examples");
        return examples().stream()
                .map(p -> DynamicTest.dynamicTest(EXAMPLES.relativize(p).toString(), () -> checkExample(p)));
    }

    /**
     * The text of an example file, named by its absolute path so that its {@code # include}
     * directives find the equate files next to it; {@link #checkExample} removes the directory
     * from the messages again.
     */
    private static SourceText source(Path file) throws IOException {
        return new SourceText(file.toAbsolutePath().toString(),
                new String(Files.readAllBytes(file), StandardCharsets.ISO_8859_1));
    }

    private static void checkExample(Path program) throws IOException {
        Map<String, String> cfg = config(program);
        if (!words(cfg, "run").isEmpty() && !words(cfg, "run").contains("clu-jvm")) {
            return;
        }
        List<SourceText> libraries = new ArrayList<>();
        for (String lib : words(cfg, "lib")) {
            libraries.add(source(program.resolveSibling(lib + ".clu")));
        }
        LanguageOptions options = "64".equals(cfg.get("int-bits")) ? new LanguageOptions(64) : LanguageOptions.DEFAULT;
        Path in = sibling(program, ".in");
        byte[] stdin = Files.exists(in) ? Files.readAllBytes(in) : new byte[0];

        // A program that reads files runs in a directory of its own with copies of them.
        Path directory = program.getParent();
        Path temporary = null;
        if (cfg.containsKey("files")) {
            temporary = Files.createTempDirectory("book-run-");
            for (String f : words(cfg, "files")) {
                Files.copy(program.resolveSibling(f), temporary.resolve(f));
            }
            directory = temporary;
        }
        ProgramRunnerAccess.Result r;
        try {
            r = ProgramRunnerAccess.run(source(program), libraries, directory, options, stdin, words(cfg, "args"));
        } finally {
            if (temporary != null) {
                try (Stream<Path> s = Files.walk(temporary)) {
                    for (Path p : s.sorted(Comparator.reverseOrder()).toList()) {
                        Files.deleteIfExists(p);
                    }
                }
            }
        }
        String prefix = program.toAbsolutePath().getParent() + java.io.File.separator;
        String out = new String(r.out(), StandardCharsets.ISO_8859_1).replace("\r\n", "\n").replace(prefix, "");
        String err = new String(r.err(), StandardCharsets.ISO_8859_1).replace("\r\n", "\n").replace(prefix, "");
        String expect = cfg.getOrDefault("expect", "");
        String shown;
        switch (expect) {
            case "compile-error" -> {
                assertEquals(-1, r.status(), "the program compiles\n" + out + err);
                shown = err;
            }
            case "runtime-error" -> {
                assertTrue(r.status() > 0, "the program did not fail (status " + r.status() + ")\n" + out + err);
                shown = out + err;
            }
            default -> {
                assertEquals(0, r.status(), "exit status\n" + out + err);
                shown = out + err;
            }
        }
        Path recorded = sibling(program, ".out");
        assertTrue(Files.exists(recorded), "no recorded output " + recorded);
        assertEquals(new String(Files.readAllBytes(recorded), StandardCharsets.ISO_8859_1), shown);
    }

    @Test
    void libraryAppendixDescribesEveryOperation() throws IOException {
        Path appendix = BOOK.resolve("chapters").resolve("appB.tex");
        Assumptions.assumeTrue(Files.exists(appendix), "no library appendix yet");
        String text = Files.readString(appendix, StandardCharsets.UTF_8);
        Assumptions.assumeFalse(text.contains("This chapter is not written yet."), "library appendix not written yet");
        Set<String> missing = new TreeSet<>();
        for (Symbol.Cluster c : libraryTypes()) {
            for (String op : c.routines().keySet()) {
                if (!text.contains(c.name() + "$" + op)) {
                    missing.add(c.name() + "$" + op);
                }
            }
        }
        assertEquals(Set.of(), missing, "library operations not described in " + appendix);
    }
}
