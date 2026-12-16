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
| Ch. 12 | value parameter of a procedure, iterator or cluster operation assigned, passed as an argument or returned (`k: int := n`, `return (n)`) | works | the generated C code does not compile (`'n' undeclared`), on all three oracles; `n + 0` works | allowed |
| Ch. 12 | negative integer as an actual parameter (`times[-2](3)`, `box[-3]`) | works | the generated C code does not compile: the C names of the instance contain the value (`times_of_-2_ops`), on all three oracles | allowed |
| Ch. 12 | routine named like a C library function (`select`) | works | the generated C code does not compile (conflicting types for `select`) | allowed |
| Ch. 13 | `force` to a procedure type (`force[proctype (int) returns (string)](x)`) | works | stops at run time ("force: look out below", "test_pb: force: others") | allowed |
| Ch. 14 | file output before `flush` or `close`, read by another stream on the same file | not visible (buffered) | visible at once | unspecified; `flush` writes the buffer (App. III.4) |
| Ch. 3, 16 | top-level equate used by a module that stands before it in the file | works | rejected ("constructor has illegal type_spec", "Undefined ... Referencing Modules"); equates of one group may still refer to each other in any order | top-level equates are not described |
| Ch. 16 | reserved word as a field name (`record[value: int, up: link_list]`) | "'up' is a reserved word and cannot be a field" | "extra comma at end of fieldspec_list" | a syntax error; PCLU's message does not name the reserved word |
| App. B | `date$create(31, 2, 2023, 0, 0, 0)`, `date_parse("31 June 2024")` | accepted | accepted | — |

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

The Ch. 13 row is a fault of PCLU.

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
| Ch. 14 | `stream$gets` at the end of a string stream whose string ends with a newline | PCLU returned an extra newline (`"a\nb\n\n"`) | PCLU patch 0023 (oracle64-jon 0022); spec case `string_gets_end` |
| Ch. 16 | reserved word as a field name | clu-jvm: "extra comma at end of field list" | clu-jvm names the word: "'up' is a reserved word and cannot be a field" |
| App. B | `real$r2i(1.0e20)`, `real$trunc(-1.0e20)` | the least int, no signal; the specification spelled the signal `oveflow` | both: `overflow`; PCLU patch 0027 (oracle64-jon 0026); spec case `real_signals` |
| App. B | `real$parse("1.5x")`, `" 1.5"`, `"inf"`, `"1e50"`, `"1e-50"` | 1.5, 1.5, inf (PCLU), inf, 0.0 | both: `bad_format` for anything but a whole real literal, `overflow`, `underflow`; same patch |
| App. B | `real$power(-8.0, 0.5)`; `0.0 ** -1.0` | `overflow`; infinity | both: `complex_result`; `zero_divide`; same patch |
| App. B | `real$exponent(1000.0)`, `real$mantissa(1000.0)` | 2 and 10.0 | both: 3 and 1.0; same patch |
| App. B | `date_sub(date$create(1, 3, 2023, 0, 0, 0), 1, 0, 0)` | 29 February 2023 (inverted leap-year test in `dparse.clu`) | both: the Gregorian rule; PCLU patch 0024 (oracle64-jon 0023); spec case `date_sub_leap` |
| App. B | `date_sub(date$create(29, 2, 2024, 0, 0, 0), 0, 0, 1)` | 29 February 2023 (the day was not checked when only years were subtracted) | both: 1 March 2023, as for months; PCLU patch 0028 (oracle64-jon 0027); spec case `date_sub_leap` |
| App. B | `link_file(old, new)`, `symlink_file(old, new)` | PCLU: always `not_possible("No such file or directory")` | PCLU patch 0025 (oracle64-jon 0024; OpenCLU's `link_file` also tested the result the wrong way round); spec cases `link_file`, `symlink_file` |
| App. B | `_local_time(0, 0)` | PCLU: in no library, the program could not be compiled | PCLU patch 0026 (oracle64-jon 0025): in `lowlev.lib`; spec case `local_time` |
| App. B | `get_jcl()` after `set_argv(...)` | clu-jvm returned the new arguments | clu-jvm: the original command line, as PCLU; spec case `jcl_after_set_argv` |
| App. B | `stream$get_name` of a file opened as `file_name$parse("w.txt")` | clu-jvm: `w.txt` | clu-jvm: the full path, as PCLU |
| Ch. 13 | integer literal converted to `any` directly (`x: any := 80`, `x: any := -1`, `array[any]$[100]`, `r${v: 80}`); large actual parameter (`times[100](3)`) | PCLU (oracle32, oracle64-jon): the generated C code did not compile (`CLU_80 undeclared`) | PCLU patch 0029 (oracle64-jon 0028), as OpenCLU's commit 8388319; spec case `int_literal_args` |
