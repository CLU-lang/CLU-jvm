package org.clu.interp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.clu.LanguageOptions;
import org.clu.source.SourceText;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.Parameter;
import org.junit.jupiter.params.ParameterizedClass;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * The system routines of useful.lib and lowlev.lib (environment, files, links, commands, the
 * garbage collector interface). Their results depend on the machine, so they are checked here
 * and not against the reference implementation. Every test runs on both back ends.
 */
@ParameterizedClass
@EnumSource(ProgramRunner.Backend.class)
class SystemRoutinesTest {

    @Parameter
    ProgramRunner.Backend backend;

    @TempDir
    Path dir;

    private static final String PRELUDE = """
            put = proc (s: string)
                stream$putl(stream$primary_output(), s)
                end put
            b2s = proc (b: bool) returns (string)
                if b then return("true") else return("false") end
                end b2s
            """;

    private ProgramRunner.Result run(String body, List<String> arguments) {
        String program = PRELUDE + "start_up = proc ()\n" + body + "\nend start_up\n";
        ProgramRunner.Result r = ProgramRunner.run(new SourceText("test", program), List.of(), dir,
                LanguageOptions.DEFAULT, new byte[0], arguments, backend);
        assertEquals("", r.status() == -1 ? r.errText() : "", "compile errors");
        assertTrue(r.status() != ProgramRunner.UNSUPPORTED, () -> "not supported: " + r.errText());
        return r;
    }

    private String out(String body) {
        ProgramRunner.Result r = run(body, List.of());
        return r.outText() + (r.status() == 0 ? "" : "[" + r.status() + "] " + r.errText());
    }

    @Test
    void environment() {
        String path = System.getenv("PATH");
        assumeTrue(path != null);
        assertEquals("true\nnot_found\n", out("""
                put(b2s(_environ("PATH") = _environ("PATH")))
                put(_environ("NO_SUCH_VARIABLE_FOR_CLU_TESTS"))
                   except when not_found: put("not_found") end
                """));
        String all = out("""
                n: int := 0
                found: bool := false
                for s: string in _environs() do
                    n := n + 1
                    if string$indexs("PATH=", s) = 1 then found := true end
                    end
                put(b2s(n > 0 cand found))
                """);
        assertEquals("true\n", all);
    }

    @Test
    void processAndHost() {
        assertEquals("true\ntrue\ntrue\n0\n", out("""
                put(b2s(_get_pid() > 0))
                put(b2s(~string$empty(_host_name())))
                t: int := _real_time()
                _sleep(20)
                put(b2s(_real_time() - t >= 20))
                put(int$unparse(_get_version()))
                """));
        assertEquals("32512 1\nnot_found\n", out("""
                hi, lo: int := host_address("127.0.0.1")
                put(int$unparse(hi) || " " || int$unparse(lo))
                host_address("no-such-host.invalid")
                   except when not_found: put("not_found")
                          when bad_address: put("bad_address")
                          end
                """));
    }

    @Test
    void homeDirectory() {
        assertEquals(System.getProperty("user.home") + "\nnot_found\n", out("""
                put(_home_dir(""))
                put(_home_dir("no_such_user_for_clu_tests"))
                   except when not_found: put("not_found") end
                """));
    }

    @Test
    void files() throws IOException {
        Files.writeString(dir.resolve("f.txt"), "x");
        Files.createDirectory(dir.resolve("d"));
        assertEquals("true false\nfalse true\nfalse false\n1 true\nnot_possible\n", out("""
                put(b2s(_file_exists("f.txt", 8)) || " " || b2s(_file_exists("f.txt", 4)))
                put(b2s(_file_exists("d", 8)) || " " || b2s(_file_exists("d", 4)))
                put(b2s(_file_exists("none", 8)) || " " || b2s(_file_exists("none", 4)))
                links, mode: int := _file_facts(file_name$parse("f.txt"))
                put(int$unparse(links) || " " || b2s(mode / 4096 = 8))
                _file_facts(file_name$parse("none"))
                   except when not_possible (*): put("not_possible") end
                """));
    }

    @Test
    void links() throws IOException {
        Files.writeString(dir.resolve("f.txt"), "hello");
        String result = out("""
                link_file(file_name$parse("f.txt"), file_name$parse("hard.txt"))
                s: stream := stream$open(file_name$parse("hard.txt"), "read")
                put(stream$getl(s))
                stream$close(s)
                links, mode: int := _file_facts(file_name$parse("f.txt"))
                put(int$unparse(links))
                link_file(file_name$parse("f.txt"), file_name$parse("hard.txt"))
                   except when not_possible (why: string): put(why) end
                link_file(file_name$parse("none"), file_name$parse("x.txt"))
                   except when not_possible (why: string): put(why) end
                """);
        boolean unix = !System.getProperty("os.name").startsWith("Windows");
        assertEquals("hello\n" + (unix ? "2" : "1") + "\nFile exists\nNo such file or directory\n", result);
        String sym = out("""
                symlink_file(file_name$parse("f.txt"), file_name$parse("sym.txt"))
                s: stream := stream$open(file_name$parse("sym.txt"), "read")
                put(stream$getl(s))
                """);
        // creating symbolic links may need a privilege on Windows
        assumeTrue(!sym.startsWith("[255]"));
        assertEquals("hello\n", sym);
        assertTrue(Files.isSymbolicLink(dir.resolve("sym.txt")));
    }

    @Test
    void commands() {
        String result = out("""
                po: stream := stream$primary_output()
                stream$puts(po, "before ")
                unix_cmd("echo hello")
                put("after")
                """);
        assertEquals("before hello\nafter\n", result.replace("\r\n", "\n"));
    }

    @Test
    void setArgv() {
        ProgramRunner.Result r = run("""
                put(int$unparse(sequence[string]$size(get_argv())))
                set_argv(sequence[string]$["a", "b c"])
                for s: string in sequence[string]$elements(get_argv()) do put(s) end
                put(get_jcl())
                """, List.of("x"));
        assertEquals("1\na\nb c\n", r.outText().substring(0, "1\na\nb c\n".length()));
    }

    @Test
    void exitStatus() {
        ProgramRunner.Result r = run("put(\"bye\")\n_exit(3)\nput(\"not reached\")", List.of());
        assertEquals("bye\n", r.outText());
        assertEquals(3, r.status());
    }

    @Test
    void localTime() {
        java.time.LocalDateTime t = java.time.LocalDateTime.ofInstant(java.time.Instant.ofEpochSecond(1_000_000_000L),
                java.time.ZoneId.systemDefault());
        String expected = t.getDayOfMonth() + " " + t.getMonthValue() + " " + t.getYear() + "\n";
        assertEquals(expected, out("""
                d: date := _local_time(1000000000 / 65536, 1000000000 // 65536)
                put(int$unparse(d.day) || " " || int$unparse(d.month) || " " || int$unparse(d.year))
                """));
    }

    @Test
    void garbageCollectorInterface() {
        assertEquals("true\nna na na na na\nillegal illegal ok\ntrue\n", out("""
                _gc$gc()
                put(b2s(_gc$count() >= 0))
                s: string := ""
                _get_active_heap() except when not_applicable: s := s || "na" end
                _get_max_heap() except when not_applicable: s := s || " na" end
                _get_min_gc() except when not_applicable: s := s || " na" end
                _set_min_gc(0) except when not_applicable: s := s || " na" end
                _cluref_size() except when not_applicable: s := s || " na" end
                put(s)
                t: string := ""
                _gc_control(0, 0) except when illegal: t := "illegal" end
                _gc_control(16, 16) except when illegal: t := t || " illegal" end
                _gc_control(16, 15)
                put(t || " ok")
                put(b2s(_heap_size() > 0))
                """));
    }
}
