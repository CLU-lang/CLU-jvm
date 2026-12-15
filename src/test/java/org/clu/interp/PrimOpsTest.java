package org.clu.interp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.clu.LanguageOptions;
import org.clu.source.SourceText;
import org.junit.jupiter.api.Test;

/**
 * Compares the bytecode back end with the interpreter on the operations of {@code int},
 * {@code real}, {@code char}, {@code bool} and {@code string} that the back end translates
 * itself. Every operation is applied to values at the edges of its domain, one evaluation per
 * program where the operation can signal (an unhandled exception ends the program), and both
 * back ends must give the same output, error output and exit status.
 */
class PrimOpsTest {

    private static final String SHOW = """
            show_bool = proc (b: bool) returns (string)
                if b then return ("true") else return ("false") end
            end show_bool

            """;

    private static final List<String> INTS32 = List.of("0", "1", "-1", "7", "-7", "46341", "2147483647",
            "(-2147483647 - 1)");
    private static final List<String> INTS64 = List.of("0", "1", "-1", "7", "-7", "3037000500",
            "9223372036854775807", "(-9223372036854775807 - 1)");
    private static final List<String> REALS = List.of("0.0", "-0.0", "1.5", "-2.25", "1.0e30", "-1.0e-30", "3.0e38",
            "big * big", "big * big - big * big");
    private static final List<String> STRINGS = List.of("\"\"", "\"a\"", "\"hello\"", "\"hel\"", "\"lo\"");

    /** The programs that differ, with both results; empty if none does. */
    private final List<String> differences = new ArrayList<>();
    private int programs;

    private void compare(String program, int intBits) {
        programs++;
        LanguageOptions options = new LanguageOptions(intBits);
        ProgramRunner.Result[] r = new ProgramRunner.Result[2];
        for (ProgramRunner.Backend backend : ProgramRunner.Backend.basic()) {
            r[backend.ordinal()] = ProgramRunner.run(new SourceText("test.clu", program), List.of(), Path.of("."),
                    options, new byte[0], List.of(), backend);
        }
        ProgramRunner.Result a = r[0];
        ProgramRunner.Result b = r[1];
        assertTrue(a.status() != -1, () -> "the program does not compile: " + a.errText() + "\n" + program);
        if (!a.outText().equals(b.outText()) || !a.errText().equals(b.errText()) || a.status() != b.status()) {
            differences.add(program + "\ninterpreter: " + a.status() + " [" + a.outText() + "] [" + a.errText()
                    + "]\njvm: " + b.status() + " [" + b.outText() + "] [" + b.errText() + "]");
        }
    }

    private void assertNoDifferences() {
        assertEquals("", String.join("\n----\n", differences.subList(0, Math.min(5, differences.size()))),
                differences.size() + " of " + programs + " programs differ");
    }

    private static String program(String declarations, String output) {
        return SHOW + "start_up = proc ()\n    po: stream := stream$primary_output()\n    big: real := 3.0e38\n"
                + declarations + "    stream$putl(po, " + output + ")\nend start_up\n";
    }

    private void intOperations(int bits, List<String> values) {
        String[] binary = { "a + b", "a - b", "a * b", "a / b", "a // b", "a ** b", "int$min(a, b)",
                "int$max(a, b)" };
        String[] compare = { "a < b", "a <= b", "a >= b", "a > b", "a = b", "a ~= b" };
        String decl = "    a: int := %s\n    b: int := %s\n";
        for (String x : values) {
            for (String y : values) {
                for (String op : binary) {
                    compare(program(decl.formatted(x, y), "int$unparse(" + op + ")"), bits);
                }
                StringBuilder all = new StringBuilder();
                for (String op : compare) {
                    all.append(" || \" \" || show_bool(").append(op).append(")");
                }
                compare(program(decl.formatted(x, y), "\"\"" + all), bits);
            }
            String one = "    a: int := %s\n".formatted(x);
            for (String op : new String[] { "int$unparse(-a)", "int$unparse(int$abs(a))",
                    "real$unparse(real$i2r(a))", "int$unparse(char$c2i(char$i2c(a)))",
                    "int$unparse(int$parse(int$unparse(a)))" }) {
                compare(program(one, op), bits);
            }
        }
    }

    @Test
    void intOperationsOnThirtyTwoBits() {
        intOperations(32, INTS32);
        assertNoDifferences();
    }

    @Test
    void intOperationsOnSixtyFourBits() {
        intOperations(64, INTS64);
        assertNoDifferences();
    }

    @Test
    void parsingInts() {
        for (int bits : new int[] { 32, 64 }) {
            for (String s : List.of("", "-", "+5", "12a", " 1", "007", "2147483647", "2147483648", "-2147483648",
                    "-2147483649", "9223372036854775807", "9223372036854775808", "-9223372036854775808",
                    "-9223372036854775809")) {
                compare(program("", "int$unparse(int$parse(\"" + s + "\"))"), bits);
            }
        }
        assertNoDifferences();
    }

    @Test
    void realOperations() {
        String[] binary = { "a + b", "a - b", "a * b", "a / b", "a ** b", "real$min(a, b)", "real$max(a, b)" };
        String[] compare = { "a < b", "a <= b", "a >= b", "a > b", "a = b", "a ~= b" };
        String decl = "    a: real := %s\n    b: real := %s\n";
        for (String x : REALS) {
            for (String y : REALS) {
                for (String op : binary) {
                    compare(program(decl.formatted(x, y), "real$unparse(" + op + ")"), 32);
                }
                StringBuilder all = new StringBuilder();
                for (String op : compare) {
                    all.append(" || \" \" || show_bool(").append(op).append(")");
                }
                compare(program(decl.formatted(x, y), "\"\"" + all), 32);
            }
            String one = "    a: real := %s\n".formatted(x);
            for (String op : new String[] { "real$unparse(-a)", "real$unparse(real$abs(a))",
                    "int$unparse(real$r2i(a))", "int$unparse(real$trunc(a))", "int$unparse(real$exponent(a))",
                    "real$unparse(real$mantissa(a))", "e_form(a, 2, 3)", "f_form(a, 3, 2)", "g_form(a, 2, 4)",
                    "real$unparse(real$parse(real$unparse(a)))" }) {
                for (int bits : new int[] { 32, 64 }) {
                    compare(program(one, op), bits);
                }
            }
        }
        assertNoDifferences();
    }

    @Test
    void conditions() {
        // the conditions of if and while are translated into jumps; NaN compares false
        String decl = "    a: real := %s\n    b: real := %s\n    i: int := %s\n";
        String[] tests = { "a < b", "~(a < b)", "a < b cand i > 0", "a >= b cor i = 0", "~(a = b cor i ~= 0)",
                "a > b cand ~(i <= 0) cor b ~= a", "true cand a <= b", "false cor a > b" };
        for (String x : REALS) {
            for (String i : List.of("0", "1")) {
                StringBuilder body = new StringBuilder(decl.formatted(x, "1.5", i));
                body.append("    s: string := \"\"\n");
                for (String t : tests) {
                    body.append("    if ").append(t).append(" then s := s || \"y\" else s := s || \"n\" end\n");
                }
                body.append("    k: int := 0\n    while a < b cand k < 3 do k := k + 1 end\n");
                compare(program(body.toString(), "s || int$unparse(k)"), 32);
            }
        }
        assertNoDifferences();
    }

    @Test
    void stringOperations() {
        String decl = "    s: string := %s\n    t: string := %s\n";
        String[] compare = { "s < t", "s <= t", "s >= t", "s > t", "s = t", "s ~= t" };
        for (String x : STRINGS) {
            for (String y : STRINGS) {
                StringBuilder all = new StringBuilder();
                for (String op : compare) {
                    all.append(" || \" \" || show_bool(").append(op).append(")");
                }
                compare(program(decl.formatted(x, y), "\"\"" + all), 32);
                compare(program(decl.formatted(x, y), "s || \"|\" || t || int$unparse(string$indexs(s, t))"), 32);
            }
            for (int bits : new int[] { 32, 64 }) {
                for (String i : List.of("-1", "0", "1", "2", "5", "6")) {
                    String d = decl.formatted(x, "\"\"") + "    i: int := " + i + "\n";
                    compare(program(d, "string$c2s(s[i])"), bits);
                    compare(program(d, "string$rest(s, i)"), bits);
                    for (String n : List.of("-1", "0", "2", "9")) {
                        compare(program(d + "    n: int := " + n + "\n", "string$substr(s, i, n)"), bits);
                    }
                }
                String d = decl.formatted(x, "\"\"");
                compare(program(d, "int$unparse(string$size(s)) || show_bool(string$empty(s))"), bits);
                compare(program(d, "int$unparse(string$indexc('l', s)) || string$append(s, 'x')"), bits);
                StringBuilder chars = new StringBuilder(d + "    r: string := \"\"\n");
                chars.append("    for c: char in string$chars(s) do\n");
                chars.append("        if c = 'l' then continue end\n        r := string$append(r, c)\n");
                chars.append("        if c = 'o' then break end\n    end\n");
                compare(program(chars.toString(), "r"), bits);
            }
        }
        assertNoDifferences();
    }

    /**
     * The exceptions of the operations, handled inside the program: each operation is in a
     * routine of its own that returns its result or {@code !} and the name of the exception, so
     * one program covers all values.
     */
    @Test
    void handledExceptions() {
        String[][] ops = {
                { "add", "int$unparse(a + b)" }, { "sub", "int$unparse(a - b)" }, { "mul", "int$unparse(a * b)" },
                { "div", "int$unparse(a / b)" }, { "mod", "int$unparse(a // b)" }, { "pow", "int$unparse(a ** b)" },
                { "neg", "int$unparse(-a)" }, { "abs", "int$unparse(int$abs(a))" },
                { "chr", "string$c2s(char$i2c(a))" }, { "parse", "int$unparse(int$parse(int$unparse(a) || \"0\"))" },
                { "fetch", "string$c2s(\"hello\"[b])" }, { "rest", "string$rest(\"hello\", b)" },
                { "substr", "string$substr(\"hello\", b, a)" }, { "real", "int$unparse(real$r2i(real$i2r(a) * 1.0e30))" },
                { "rdiv", "real$unparse(real$i2r(a) / real$i2r(b))" },
                // division by constants, which the back end computes without a call
                { "div1", "int$unparse(a / 1)" }, { "mod1", "int$unparse(a // 1)" },
                { "div2", "int$unparse(a / 2)" }, { "mod2", "int$unparse(a // 2)" },
                { "div7", "int$unparse(a / 7)" }, { "mod7", "int$unparse(a // 7)" },
                { "divp", "int$unparse(a / 2**14)" }, { "modp", "int$unparse(a // 2**14)" },
                { "divh", "int$unparse(a / 1073741824)" }, { "modh", "int$unparse(a // 1073741825)" },
                { "divn", "int$unparse(a / -8)" }, { "modn", "int$unparse(a // -8)" },
                { "div0", "int$unparse(a / 0)" }, { "mod0", "int$unparse(a // (1 - 1))" } };
        for (int bits : new int[] { 32, 64 }) {
            StringBuilder p = new StringBuilder();
            StringBuilder show = new StringBuilder(
                    "show = proc (po: stream, a, b: int)\n    stream$puts(po, int$unparse(a) || \" \" || int$unparse(b))\n");
            for (String[] op : ops) {
                p.append("op_").append(op[0]).append(" = proc (a, b: int) returns (string)\n");
                p.append("    return (").append(op[1]).append(")\n");
                p.append("        except others (nm: string): return (\"!\" || nm) end\n");
                p.append("end op_").append(op[0]).append("\n\n");
                show.append("    stream$puts(po, \" \" || op_").append(op[0]).append("(a, b))\n");
            }
            show.append("    stream$putl(po, \"\")\nend show\n\n");
            p.append(show).append("start_up = proc ()\n    po: stream := stream$primary_output()\n");
            List<String> values = bits == 32 ? INTS32 : INTS64;
            for (String x : values) {
                for (String y : values) {
                    p.append("    show(po, ").append(x).append(", ").append(y).append(")\n");
                }
            }
            p.append("end start_up\n");
            compare(p.toString(), bits);
        }
        assertNoDifferences();
    }

    @Test
    void charOperations() {
        for (int bits : new int[] { 32, 64 }) {
            for (String i : List.of("-1", "0", "65", "255", "256")) {
                compare(program("    i: int := " + i + "\n", "int$unparse(char$c2i(char$i2c(i)))"), bits);
            }
        }
        String decl = "    c: char := %s\n    d: char := %s\n";
        for (String x : List.of("'a'", "'b'", "'\\000'", "'\\377'")) {
            for (String y : List.of("'a'", "'\\377'")) {
                compare(program(decl.formatted(x, y), "show_bool(c < d) || show_bool(c <= d) || show_bool(c >= d)"
                        + " || show_bool(c > d) || show_bool(c = d) || show_bool(c ~= d)"), 32);
            }
        }
        for (String x : List.of("true", "false")) {
            for (String y : List.of("true", "false")) {
                String d = "    p: bool := %s\n    q: bool := %s\n".formatted(x, y);
                compare(program(d, "show_bool(p & q) || show_bool(p | q) || show_bool(~p) || show_bool(p = q)"
                        + " || show_bool(p ~= q)"), 32);
            }
        }
        assertNoDifferences();
    }
}
