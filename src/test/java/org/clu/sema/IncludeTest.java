package org.clu.sema;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.clu.LanguageOptions;
import org.clu.diag.Diagnostic;
import org.clu.parse.ParseResult;
import org.clu.parse.Parser;
import org.clu.source.SourceResolver;
import org.clu.source.SourceText;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class IncludeTest {

    private static final String MAIN = "# include \"consts\"\n"
            + "p = proc () returns (string)\n a: ai := ai$fill(1, width, 0)\n return(greeting)\n end p\n";

    /** A resolver over files held in memory, as an editor would supply them. */
    private static SourceResolver memory(Map<String, String> files) {
        return (from, name) -> {
            String text = files.get(name);
            if (text == null) {
                throw new NoSuchFileException(name);
            }
            return new SourceText(name + ".equ", text);
        };
    }

    private static Analysis analyze(String text, SourceResolver resolver) {
        ParseResult parse = Parser.parse(new SourceText("main.clu", text));
        assertEquals(List.of(), parse.diagnostics(), "syntax errors");
        return Sema.analyze(parse, LanguageOptions.DEFAULT, resolver);
    }

    private static List<String> formatted(Analysis a) {
        return a.diagnostics().stream().map(d -> d.format(a.parse().source())).toList();
    }

    @Test
    void equatesOfAnIncludeFileBelongToTheUnit() {
        Analysis a = analyze(MAIN, memory(Map.of("consts",
                "width = 3\ngreeting = \"hello\"\nai = array[int]\n")));
        assertEquals(List.of(), formatted(a));
        assertEquals(1, a.includes().size());
        assertEquals("consts.equ", a.includes().get(0).source().name());
    }

    @Test
    void problemsInAnIncludeFileNameThatFile() {
        Analysis a = analyze(MAIN, memory(Map.of("consts",
                "width = 3\ngreeting = nowhere\nai = array[int]\nq = proc () end q\n")));
        List<String> messages = formatted(a);
        assertEquals(List.of("consts.equ:4:1: error: an include file may contain only equates",
                "consts.equ:2:12: error: undefined name nowhere"), messages);
        for (Diagnostic d : a.diagnostics()) {
            assertSame(a.includes().get(0).source(), d.source());
        }
    }

    @Test
    void syntaxErrorsInAnIncludeFileAreReported() {
        Analysis a = analyze(MAIN, memory(Map.of("consts",
                "width = 3 +\ngreeting = \"hello\"\nai = array[int]\n")));
        assertTrue(a.hasErrors());
        assertTrue(formatted(a).get(0).startsWith("consts.equ:"), formatted(a).toString());
    }

    @Test
    void aMissingIncludeFileIsAnError() {
        Analysis a = analyze(MAIN, memory(Map.of()));
        assertEquals("main.clu:1:1: error: cannot open include file consts: no such file", formatted(a).get(0));
        assertNull(a.diagnostics().get(0).source());
    }

    @Test
    void withoutAResolverNothingCanBeIncluded() {
        Analysis a = analyze(MAIN, SourceResolver.NONE);
        assertTrue(formatted(a).get(0).contains("include files are not available"));
    }

    @Test
    void filesAreFoundNextToTheIncludingFile(@TempDir Path dir) throws IOException {
        Path sub = Files.createDirectories(dir.resolve("sub"));
        Files.writeString(sub.resolve("consts.equ"), "width = 3\ngreeting = \"hello\"\nai = array[int]\n");
        Files.writeString(sub.resolve("more.eq"), "extra = 4\n");
        Path main = sub.resolve("main.clu");
        Files.writeString(main, "# include \"more.eq\"\n" + MAIN);
        ParseResult parse = Parser.parse(SourceText.read(main));
        Analysis a = Sema.analyze(parse);
        assertEquals(List.of(), formatted(a));
        assertEquals(sub.resolve("more.eq").toAbsolutePath(), Path.of(a.includes().get(0).source().name()));
        assertEquals(sub.resolve("consts.equ").toAbsolutePath(), Path.of(a.includes().get(1).source().name()));
    }

    @Test
    void theSuffixIsAddedOnlyWhenThereIsNone() {
        SourceText from = new SourceText(Path.of("d", "main.clu").toString(), "");
        assertEquals(Path.of("d", "x.equ").toAbsolutePath(), SourceResolver.includePath(from, "x"));
        assertEquals(Path.of("d", "x.txt").toAbsolutePath(), SourceResolver.includePath(from, "x.txt"));
        assertEquals(Path.of("other", "x.equ"), SourceResolver.includePath(from, "other/x"));
        assertFalse(SourceResolver.includePath(from, "x").toString().endsWith(".equ.equ"));
    }
}
