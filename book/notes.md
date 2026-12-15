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
