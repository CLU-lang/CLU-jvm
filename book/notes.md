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
| Ch. 10 | constructor with grouped selectors, `r${a, b: e}` | evaluates `e` once; both components share the object | evaluates `e` once per selector | one evaluation per selector (§10.6.3) |
| Ch. 10 | `copy` of a record with a component of type `any` | internal error (`IllegalStateException: type any has no operations`) | compile error "type 'any' has no operations" | the operation does not exist |
| Ch. 10 | type of `v2o` | operation of the variant type: `V$v2o(v)`; `O$v2o(v)` is rejected | operation of the oneof type: `O$v2o(v)` | operation of the oneof type (App. II.11) |
| Ch. 10 | message for a variable named like an equate | "redeclaration of p (already a equate)" (article) | "redeclaration of 'p'" | |
| Ch. 11 | `down(x)` outside the cluster of `x` | compile error | accepted, returns the representation | allowed only inside the cluster (§10.10) |
| Ch. 12 | `where` clause listing more signals than the actual operation has | accepted | accepted | §9.1 states type inclusion as equality; §13.4 only says "the operations (and signatures)" |
| Ch. 12 | value parameter of a procedure or iterator assigned or passed as an argument (`k: int := n`) | works | the generated C code does not compile (`'n' undeclared`), on all three oracles | allowed |
| Ch. 12 | routine named like a C library function (`select`) | works | the generated C code does not compile (conflicting types for `select`) | allowed |
| Ch. 13 | integer literal below 0 or above 62 converted to `any` directly (`x: any := 80`, `array[any]$[100]`, `r${v: 80}`) | works | the generated C code does not compile (`CLU_80 undeclared`) on oracle32 and oracle64-jon; works on oracle64-oclu | allowed |
| Ch. 13 | `force` to a procedure type (`force[proctype (int) returns (string)](x)`) | works | stops at run time ("force: look out below", "test_pb: force: others") | allowed |
| Ch. 14 | `stream$reset` on a stream opened on a file | no effect: reading continues where it was | reads the file again from the start | starts over at the first character (App. III.4) |
| Ch. 14 | `stream$create_input(s)` for a non-empty `s` without a final newline | no newline added | a newline added | a newline is added (App. III.5) |
| Ch. 14 | `stream$gets` on a string input stream that reaches the end | returns the characters up to the end | returns them with an extra newline (`create_input("a\nb\n")`, `gets(st, "x")` gives `"a\nb\n\n"`) | the characters up to the end |
| Ch. 14 | file output before `flush` or `close`, read by another stream on the same file | not visible (buffered) | visible at once | unspecified; `flush` writes the buffer (App. III.4) |
| Ch. 3, 16 | top-level equate used by a module that stands before it in the file | works | rejected ("constructor has illegal type_spec", "Undefined ... Referencing Modules"); equates of one group may still refer to each other in any order | top-level equates are not described |
| Ch. 16 | the stack of the program runs out (deep recursion) before any exception was signaled | `clu: internal error: java.lang.NoClassDefFoundError: Could not initialize class org.clu.rt.CluSignal` instead of `failure: stack overflow` | segmentation fault (already at about 100000 levels of a small recursive interpreter) | unspecified |
| Ch. 16 | reserved word as a field name (`record[value: int, up: link_list]`) | "extra comma at end of field list" | "extra comma at end of fieldspec_list" | a syntax error; a message that names the reserved word would help in both |
| App. B | `real$r2i(1.0e20)` | -2147483648, no signal (the library specification misspells the signal as `oveflow`) | the same (same misspelling in `basic.types`) | signals `overflow` |
| App. B | `real$parse("1.5x")` | 1.5 | 1.5 | signals `bad_format` |
| App. B | `real$power(-8.0, 0.5)`; `0.0 ** -1.0` | signals `overflow`; infinity | the same | `complex_result`; `zero_divide` |
| App. B | `real$exponent(1000.0)`, `real$mantissa(1000.0)` | 2 and 10.0 | the same | 3 and 1.0 (mantissa between 1 and 10) |
| App. B | `date_sub(date$create(1, 3, 2023, 0, 0, 0), 1, 0, 0)` | 29 February 2023 | the same (library code shared: the leap-year test in `dparse.clu` is inverted) | not in the manual |
| App. B | `date$create(31, 2, 2023, 0, 0, 0)`, `date_parse("31 June 2024")` | accepted | accepted | — |
| App. B | `link_file(old, new)`, `symlink_file(old, new)` | the link is made | always `not_possible("No such file or directory")` | not in the manual |
| App. B | `set_connected_dir("nonexistent")` | no signal | `not_possible` | not in the manual |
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

The first two Ch. 10 rows and the `v2o` row are faults of clu-jvm. The
grouped constructor matters in practice: `node${k: k, v: v, left, right:
create()}` gives a node whose two subtrees are one object. The book's
examples avoid grouping with expressions that create objects. Program:

```
pr = record[a, b: array[int]]
start_up = proc ()
    r: pr := pr${a, b: array[int]$new()}
    array[int]$addh(r.a, 1)
    stream$putl(stream$primary_output(), int$unparse(array[int]$size(r.b)))
    end start_up
```

prints 1 on clu-jvm and 0 on PCLU.

The `reset` and `create_input` rows of Ch. 14 are faults of clu-jvm.
`CluStream.reset` handles string streams only. Programs:

```
start_up = proc ()
    po: stream := stream$primary_output()
    fn: file_name := file_name$parse("r.txt")
    out: stream := stream$open(fn, "write")
    stream$putl(out, "first")
    stream$putl(out, "second")
    stream$close(out)
    inp: stream := stream$open(fn, "read")
    stream$getl(inp)
    stream$reset(inp)
    stream$putl(po, stream$getl(inp))
    end start_up
```

prints `second` on clu-jvm and `first` on PCLU.

```
start_up = proc ()
    po: stream := stream$primary_output()
    s: stream := stream$create_input("ab")
    while true do
        stream$putl(po, int$unparse(char$c2i(stream$getc(s))))
        end
        except when end_of_file: end
    end start_up
```

prints 97 98 on clu-jvm and 97 98 10 on PCLU.

The two Ch. 13 rows and the `gets` row of Ch. 14 are faults of PCLU. The literal
row: `x: any := 62` compiles, `x: any := 63` and `x: any := -1` do not; the
generated C code refers to a constant `CLU_63` that the run-time library does
not define. Converting a variable (`n: int := 80`, `x: any := n`) works.

The stack row of Ch. 16: `examples/ch16/tiny.clu` with the input

```
def down(n) = if n = 0 then 0 else down(n - 1);
print down(30000000);
```

ends with the internal error on clu-jvm (JVM backend, about 12 s). The class
`CluSignal` is first initialized in the handler for `StackOverflowError`,
with the stack still almost full, and its initialization fails. With
`down(1000000)` clu-jvm prints 0; PCLU already crashes with `down(100000)`.

The `link_file` row of App. B is a fault of PCLU: `code/libasm/Opt/link_file.c`
(and `symlink_file.c`) pass `oname.ref`, the CLU string object, to `link(2)`
where the characters of the string are needed. The `date_sub` row is a fault
of the library procedure itself, which both implementations share: it uses
29 days for February unless the year is divisible by 100
(`if year//4 ~= 0 cor year//100 ~= 0 then adj := lm2d end`). The
`set_connected_dir` row is a fault of clu-jvm.
