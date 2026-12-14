#!/usr/bin/env python3
"""Generate the conformance tests of exceptions in tests/spec/ and tests/spec64/.

The expected output follows from the rules of the CLU Reference Manual
(MIT/LCS/TR-225, 1979) on exception handling; it is written down
here, not taken from any implementation:

  - signal ends the routine; the exception goes to the caller. No handler of
    the routine itself handles it, also not an others arm around it.
  - exit goes to a handler of the routine itself.
  - An exception goes to the innermost except statement around the invocation
    that handles its name (when arm) or has an others arm; a handler arm is not
    inside its own except statement.
  - resignal makes the named exceptions exceptions of the routine.
  - An exception that no handler of the routine handles becomes failure. The
    text of that failure is the name of the exception, as the reference
    implementation writes it; the manual does not fix the text.
  - When an invocation signals, the assignment of its result does not happen.
  - int arithmetic signals overflow and zero_divide, string$fetch bounds,
    int$parse bad_format and overflow (Appendix II).
  - A program that ends with failure writes "failure: " and the text of the
    failure to standard error; its exit status is 255 (reference
    implementation).

Each test is a directory <name>/main/ with src.clu, stdout.txt, stderr.txt and
case.json, the layout scripts/check_impl.py expects.

Usage: gen_signal_tests.py [spec_dir spec64_dir]
  (default: tests/spec and tests/spec64 next to this script)
"""
import json
import os
import sys

SOURCE = "CLU Reference Manual (MIT/LCS/TR-225, 1979), exception handling"

MAIN = '% Exceptions: signal, exit, except, resignal, others and failure.\n\nmany = proc (k: int) returns (int) signals (none, one(int), two(string, bool), three(char, real, int))\n    if k = 0 then signal none\n    elseif k = 1 then signal one(41)\n    elseif k = 2 then signal two("two", true)\n    elseif k = 3 then signal three(\'c\', 2.5, -7)\n    end\n    return(k * 10)\n    end many\n\nshow_many = proc (po: stream, k: int)\n    stream$putl(po, "many " || int$unparse(many(k)))\n       except when none: stream$putl(po, "none")\n              when one (i: int): stream$putl(po, "one " || int$unparse(i))\n              when two (s: string, b: bool):\n                  if b then stream$putl(po, "two " || s || " true")\n                     else stream$putl(po, "two " || s || " false") end\n              when three (c: char, r: real, i: int):\n                  stream$putl(po, "three " || string$c2s(c) || " " || f_form(r, 1, 2) || " " || int$unparse(i))\n       end\n    end show_many\n\nown_signal = proc (x: int) returns (int) signals (neg(int))\n    begin\n        if x < 0 then signal neg(x) end\n        return(x)\n        end except when neg (y: int): return(100 + y)\n                   others: return(-1)\n               end\n    end own_signal\n\ninner = proc (x: int) signals (foo(int), bar)\n    if x = 1 then signal foo(x) elseif x = 2 then signal bar end\n    end inner\n\npass_on = proc (x: int) signals (foo(int), bar)\n    po: stream := stream$primary_output()\n    begin\n        inner(x) resignal foo, bar\n        end except when foo (y: int): stream$putl(po, "pass_on handled foo")\n                   others: stream$putl(po, "pass_on others")\n               end\n    stream$putl(po, "pass_on returns")\n    end pass_on\n\nfirst_vowel = proc (s: string) returns (int)\n    i: int := 0\n    begin\n        for c: char in string$chars(s) do\n            i := i + 1\n            if c = \'a\' cor c = \'e\' cor c = \'i\' cor c = \'o\' cor c = \'u\' then exit found(i) end\n            end\n        return(0)\n        end except when found (k: int): return(k) end\n    end first_vowel\n\nparse_or = proc (s: string, d: int) returns (int)\n    return(int$parse(s))\n       except when bad_format: return(d)\n              when overflow: return(-d)\n       end\n    end parse_or\n\nstrict_parse = proc (s: string) returns (int) signals (bad_format)\n    return(int$parse(s)) resignal bad_format\n    end strict_parse\n\nfails = proc (k: int) returns (int)\n    if k > 0 then signal failure("bad k " || int$unparse(k)) end\n    return(k)\n    end fails\n\nfail_inside = proc ()\n    begin\n        signal failure("from fail_inside")\n        end except others: stream$putl(stream$primary_output(), "fail_inside caught it") end\n    end fail_inside\n\nno_handler = proc ()\n    inner(1)\n    end no_handler\n\ndivmod = proc (a, b: int) returns (int, int) signals (zero)\n    if b = 0 then signal zero end\n    return(a / b, a // b)\n    end divmod\n\ncountdown = proc (n: int) signals (done(int))\n    if n = 0 then signal done(0) end\n    countdown(n - 1)\n       except when done (d: int): signal done(d + 1) end\n    end countdown\n\nstart_up = proc ()\n    po: stream := stream$primary_output()\n    for k: int in int$from_to(0, 4) do show_many(po, k) end\n    stream$putl(po, "own_signal " || int$unparse(own_signal(5)))\n    stream$putl(po, "own_signal " || int$unparse(own_signal(-5)))\n       except when neg (y: int): stream$putl(po, "start_up got neg " || int$unparse(y)) end\n    for k: int in int$from_to(0, 2) do\n        pass_on(k)\n           except when foo (y: int): stream$putl(po, "start_up got foo " || int$unparse(y))\n                  when bar: stream$putl(po, "start_up got bar")\n           end\n        end\n    stream$putl(po, "first_vowel " || int$unparse(first_vowel("xyzzy")) || " "\n                    || int$unparse(first_vowel("crwth")) || " " || int$unparse(first_vowel("strength")))\n    stream$putl(po, "parse_or " || int$unparse(parse_or("12", 7)) || " " || int$unparse(parse_or("1x", 7))\n                    || " " || int$unparse(parse_or("99999999999999999999", 7)))\n    stream$putl(po, "strict_parse " || int$unparse(strict_parse("-3")))\n    strict_parse("x3")\n       except when bad_format: stream$putl(po, "strict_parse bad_format") end\n    strict_parse("99999999999999999999")\n       except when failure (m: string): stream$putl(po, "strict_parse failure: " || m) end\n    big: int := BIG\n    least: int := -BIG - 1\n    x: int := 5\n    x := big + 1\n       except when overflow: stream$putl(po, "overflow, x is still " || int$unparse(x)) end\n    x := least - 1\n       except when overflow: stream$putl(po, "overflow, x is still " || int$unparse(x)) end\n    x := big * 2\n       except when overflow: stream$putl(po, "overflow, x is still " || int$unparse(x)) end\n    x := -least\n       except when overflow: stream$putl(po, "overflow, x is still " || int$unparse(x)) end\n    x := int$abs(least)\n       except when overflow: stream$putl(po, "overflow, x is still " || int$unparse(x)) end\n    x := least / -1\n       except when overflow: stream$putl(po, "overflow, x is still " || int$unparse(x)) end\n    x := x / 0\n       except when zero_divide: stream$putl(po, "zero_divide, x is still " || int$unparse(x)) end\n    x := x // 0\n       except when zero_divide: stream$putl(po, "zero_divide, x is still " || int$unparse(x)) end\n    s: string := "abc"\n    c: char := \'z\'\n    c := s[5]\n       except when bounds: stream$putl(po, "bounds, c is still " || string$c2s(c)) end\n    x := x + many(1)\n       except when one (i: int): stream$putl(po, "x is still " || int$unparse(x) || ", one " || int$unparse(i)) end\n    begin\n        begin\n            inner(1)\n            end except when bar: stream$putl(po, "inner bar") end\n        end except when foo (i: int): stream$putl(po, "outer foo " || int$unparse(i)) end\n    begin\n        inner(2)\n           except when bar: inner(1) end\n        end except when foo (i: int): stream$putl(po, "from the arm: foo " || int$unparse(i)) end\n    inner(1)\n       except others (nm: string): stream$putl(po, "others " || nm) end\n    inner(2)\n       except others (nm: string): stream$putl(po, "others " || nm) end\n    inner(1)\n       except when foo (*): stream$putl(po, "foo (*)") end\n    x := fails(3)\n       except when failure (m: string): stream$putl(po, "failure " || m) end\n    fail_inside()\n       except when failure (m: string): stream$putl(po, "fail_inside: failure " || m) end\n    no_handler()\n       except when failure (m: string): stream$putl(po, "no_handler: failure " || m) end\n    n: int := 0\n    while true do\n        n := n + 1\n        if n = 3 then inner(2) end\n           except when bar: break end\n        end\n    stream$putl(po, "left the loop at " || int$unparse(n))\n    for i: int in int$from_to(1, 6) do\n        if i // 2 = 0 then inner(1) end\n           except when foo (*): continue end\n        stream$puts(po, int$unparse(i) || " ")\n        end\n    stream$putl(po, "")\n    q: int := 7\n    r: int := 8\n    q, r := divmod(9, 0)\n       except when zero: stream$putl(po, "zero, q and r are still " || int$unparse(q) || " " || int$unparse(r)) end\n    q, r := divmod(9, 4)\n    stream$putl(po, "divmod " || int$unparse(q) || " " || int$unparse(r))\n    k: int := 4\n    begin\n        while many(k) > 0 do k := k - 1 end\n        end except when three (c3: char, r3: real, i3: int): stream$putl(po, "while test: three at k = " || int$unparse(k)) end\n    countdown(10)\n       except when done (d: int): stream$putl(po, "countdown done " || int$unparse(d)) end\n    begin\n        exit oops("y")\n        end except when oops (v: string): stream$putl(po, "exit oops " || v) end\n    stream$putl(po, "end")\n    end start_up\n'

MAIN_OUT = 'none\none 41\ntwo two true\nthree c 2.50 -7\nmany 40\nown_signal 5\nstart_up got neg -5\npass_on returns\nstart_up got foo 1\nstart_up got bar\nfirst_vowel 0 0 4\nparse_or 12 7 -7\nstrict_parse -3\nstrict_parse bad_format\nstrict_parse failure: overflow\noverflow, x is still 5\noverflow, x is still 5\noverflow, x is still 5\noverflow, x is still 5\noverflow, x is still 5\noverflow, x is still 5\nzero_divide, x is still 5\nzero_divide, x is still 5\nbounds, c is still z\nx is still 5, one 41\nouter foo 1\nfrom the arm: foo 1\nothers foo\nothers bar\nfoo (*)\nfailure bad k 3\nfail_inside: failure from fail_inside\nno_handler: failure foo\nleft the loop at 3\n1 3 5 \nzero, q and r are still 7 8\ndivmod 2 1\nwhile test: three at k = 3\ncountdown done 10\nexit oops y\nend\n'

UNHANDLED = '% An exception that no handler handles ends the program with failure.\n\ninner = proc (x: int) signals (foo(int))\n    if x = 1 then signal foo(x) end\n    end inner\n\nmiddle = proc (x: int)\n    inner(x)\n    stream$putl(stream$primary_output(), "not reached")\n    end middle\n\nstart_up = proc ()\n    po: stream := stream$primary_output()\n    stream$putl(po, "before")\n    middle(0)\n    stream$putl(po, "middle(0) returned")\n    middle(1)\n    stream$putl(po, "not reached")\n    end start_up\n'

UNHANDLED_OUT = "before\nnot reached\nmiddle(0) returned\n"
UNHANDLED_ERR = "failure: foo\n"

FAILURE = '% signal failure ends the program when no caller handles it; a handler of the\n% routine itself does not handle it.\n\nstop = proc (why: string)\n    begin\n        signal failure(why)\n        end except others: stream$putl(stream$primary_output(), "not reached") end\n    end stop\n\nstart_up = proc ()\n    po: stream := stream$primary_output()\n    stream$putl(po, "before")\n    stop("the end")\n    stream$putl(po, "not reached")\n    end start_up\n'

FAILURE_OUT = "before\n"
FAILURE_ERR = "failure: the end\n"


def write_case(outdir, name, src, out, err, status, note):
    d = os.path.join(outdir, name, "main")
    os.makedirs(d, exist_ok=True)
    open(os.path.join(d, "src.clu"), "w").write(src)
    open(os.path.join(d, "stdout.txt"), "w").write(out)
    open(os.path.join(d, "stderr.txt"), "w").write(err)
    with open(os.path.join(d, "case.json"), "w") as f:
        json.dump({"test": name, "source": SOURCE, "note": note, "exit_status": status}, f, indent=1)
        f.write("\n")


def main():
    here = os.path.dirname(os.path.abspath(__file__))
    spec = sys.argv[1] if len(sys.argv) > 1 else here
    spec64 = sys.argv[2] if len(sys.argv) > 2 else os.path.join(os.path.dirname(here), "spec64")
    note = "signal, exit, except, resignal, others, failure; built-in exceptions"
    write_case(spec, "signals", MAIN.replace("BIG", str(2 ** 31 - 1)), MAIN_OUT, "", 0, note)
    write_case(spec64, "signals", MAIN.replace("BIG", str(2 ** 63 - 1)), MAIN_OUT, "", 0, note)
    write_case(spec, "signal_unhandled", UNHANDLED, UNHANDLED_OUT, UNHANDLED_ERR, 255,
               "an exception that no handler handles ends the program with failure")
    write_case(spec, "signal_failure", FAILURE, FAILURE_OUT, FAILURE_ERR, 255,
               "signal failure is not handled by a handler of the routine itself")


if __name__ == "__main__":
    main()
