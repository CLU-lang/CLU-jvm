# Notes: differences found while writing the book

Differences between clu-jvm, PCLU and the CLU Reference Manual that turned
up while the examples were checked. They are recorded here to be dealt
with later. The book mentions a difference only where it matters to the
reader (Appendix C collects those).

| Found in | Program | clu-jvm | PCLU | Reference Manual |
|---|---|---|---|---|
| Ch. 2 | `real$r2i(3.75)` | 3 (truncates) | 3 (truncates) | rounds to nearest, ties toward zero: 4 |
| Ch. 2 | `real$unparse(7.0)` | `7.000000e+00` | `7.000000e+00` | shortest literal, no exponent for integral values: `7.` |
| Ch. 2 | `real` arithmetic out of range | infinity or NaN, no signal | the same | signals `overflow` / `underflow` |
| Ch. 2 | precision of `real` | 32-bit IEEE | 32-bit IEEE | at least 7 digits |
| Ch. 3 | uninitialized `int` / `bool` variable | reads as 0 / false | the same | `failure("uninitialized variable")` |
| Ch. 3 | uninitialized `string` variable used | internal error (exit 3): `ClassCastException` (jvm backend), `NullPointerException` (interpreter) | segmentation fault | `failure("uninitialized variable")` |
| Ch. 6 | string of the failure for an unhandled exception `bounds` | `"bounds"` | `"bounds"` | `"unhandled exception: bounds"` |
| Ch. 7 | failure string when `array[T]$elements` runs past a shrunken array | `"array bounds exception"` | `"array bounds exception"` | `"unhandled exception: bounds"` (the iterator is specified as a loop over `fetch`) |
| Ch. 9 | names of the one-level array operations | `similar1`, `copy1` | `similar1`, `copy1` | printed `similarl`, `copyl` (letter l or digit 1 is not clear in the typesetting) |
| Ch. 11 | `down(x)` outside the cluster of `x` | compile error | accepted, returns the representation | allowed only inside the cluster (§10.10) |
| Ch. 12 | `where` clause listing more signals than the actual operation has | accepted | accepted | §9.1 states type inclusion as equality; §13.4 only says "the operations (and signatures)" |
| Ch. 12 | value parameter of a procedure or iterator assigned or passed as an argument (`k: int := n`) | works | the generated C code does not compile (`'n' undeclared`), on all three oracles | allowed |
| Ch. 12 | routine named like a C library function (`select`) | works | the generated C code does not compile (conflicting types for `select`) | allowed |
| Ch. 13 | integer literal below 0 or above 62 converted to `any` directly (`x: any := 80`, `array[any]$[100]`, `r${v: 80}`) | works | the generated C code does not compile (`CLU_80 undeclared`) on oracle32 and oracle64-jon; works on oracle64-oclu | allowed |
| Ch. 13 | `force` to a procedure type (`force[proctype (int) returns (string)](x)`) | works | stops at run time ("force: look out below", "test_pb: force: others") | allowed |
| Ch. 14 | `stream$gets` on a string input stream that reaches the end | returns the characters up to the end | returns them with an extra newline (`create_input("a\nb\n")`, `gets(st, "x")` gives `"a\nb\n\n"`) | the characters up to the end |
| Ch. 14 | file output before `flush` or `close`, read by another stream on the same file | not visible (buffered) | visible at once | unspecified; `flush` writes the buffer (App. III.4) |
| Ch. 3, 16 | top-level equate used by a module that stands before it in the file | works | rejected ("constructor has illegal type_spec", "Undefined ... Referencing Modules"); equates of one group may still refer to each other in any order | top-level equates are not described |
| Ch. 16 | reserved word as a field name (`record[value: int, up: link_list]`) | "extra comma at end of field list" | "extra comma at end of fieldspec_list" | a syntax error; a message that names the reserved word would help in both |
| App. B | `real$r2i(1.0e20)` | -2147483648, no signal (the library specification misspells the signal as `oveflow`) | the same (same misspelling in `basic.types`) | signals `overflow` |
| App. B | `real$parse("1.5x")` | 1.5 | 1.5 | signals `bad_format` |
| App. B | `real$power(-8.0, 0.5)`; `0.0 ** -1.0` | signals `overflow`; infinity | the same | `complex_result`; `zero_divide` |
| App. B | `real$exponent(1000.0)`, `real$mantissa(1000.0)` | 2 and 10.0 | the same | 3 and 1.0 (mantissa between 1 and 10) |
| App. B | `date_sub(date$create(1, 3, 2023, 0, 0, 0), 1, 0, 0)` | 29 February 2023 | the same (library code shared: the leap-year test in `dparse.clu` is inverted) | not in the manual |
| App. B | `date$create(31, 2, 2023, 0, 0, 0)`, `date_parse("31 June 2024")` | accepted | accepted | — |
| App. B | `link_file(old, new)`, `symlink_file(old, new)` | the link is made | always `not_possible("No such file or directory")` | not in the manual |
| App. B | `get_jcl()` after `set_argv(...)` | the new arguments, each followed by a blank | the original command line | not in the manual |
| App. B | `stream$get_name` of a file opened as `file_name$parse("w.txt")` | `w.txt` | the full path | the name of the file |
| App. B | `_local_time(0, 0)` | the date of the epoch | specified in `etc.spc` but in no library: the program cannot be linked | not in the manual |

The row on uninitialized `string` variables is a fault of clu-jvm: an internal error is never the right
answer. It should at least signal `failure("uninitialized variable")`, as the
Reference Manual specifies; the book does not depend on it (it only says
that a program may crash). Program:

```
start_up = proc ()
    po: stream := stream$primary_output()
    s: string
    stream$putl(po, int$unparse(string$size(s)))
    end start_up
```

The two Ch. 13 rows and the `gets` row of Ch. 14 are faults of PCLU. The literal
row: `x: any := 62` compiles, `x: any := 63` and `x: any := -1` do not; the
generated C code refers to a constant `CLU_63` that the run-time library does
not define. Converting a variable (`n: int := 80`, `x: any := n`) works.

The `link_file` row of App. B is a fault of PCLU: `code/libasm/Opt/link_file.c`
(and `symlink_file.c`) pass `oname.ref`, the CLU string object, to `link(2)`
where the characters of the string are needed. The `date_sub` row is a fault
of the library procedure itself, which both implementations share: it uses
29 days for February unless the year is divisible by 100
(`if year//4 ~= 0 cor year//100 ~= 0 then adj := lm2d end`).

## Corrected

These differences were found while writing the book and have since been
corrected; the book describes the corrected behavior.

| Found in | Program | Was | Corrected in |
|---|---|---|---|
| Ch. 10 | constructor with grouped selectors, `r${a, b: e}` | clu-jvm evaluated `e` once, so both components shared one object | clu-jvm: one evaluation per selector, in the order of the text (spec case `record_constructor`) |
| Ch. 10 | `copy` of a record with a component of type `any` | internal error in clu-jvm | clu-jvm: a compile error, as in PCLU; `equal`, `similar`, `copy` and `similar1` of records, structs, oneofs and variants require the operations of the component types (reject cases `params/*_any.clu`) |
| Ch. 10 | type of `v2o` | an operation of the variant type in clu-jvm | clu-jvm: an operation of the oneof type, `O$v2o(v)` (spec case `oneof_variant`) |
| Ch. 10 | message for a variable named like an equate | "(already a equate)" | clu-jvm: "(already an equate)" |
| Ch. 14 | `stream$reset` on a stream opened on a file | no effect in clu-jvm | clu-jvm: reads the file again, or writes it from its start again over what is there, as PCLU (spec case `stream_reset`) |
| Ch. 14 | `stream$create_input(s)` for a nonempty `s` without a final newline | clu-jvm added no newline | clu-jvm: adds it (spec case `string_input`) |
| Ch. 14 | `getl` on the newline that `create_input` added | PCLU did not copy it to the scripts of the stream | PCLU patch 0022 (oracle64-jon 0021) |
| Ch. 16 | the stack of the program runs out before any exception was signaled | `NoClassDefFoundError` in clu-jvm | clu-jvm: `failure("stack overflow")` |
| App. B | `set_connected_dir("nonexistent")` | no signal in clu-jvm | clu-jvm: `not_possible` with the message of the operating system (spec case `connected_dir`) |
